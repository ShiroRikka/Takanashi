package com.github.shirorikka.takanashi.data.update

import kotlin.math.roundToInt

/**
 * 下载状态迁移纯函数：开始、进度、完成、失败、取消、重试，以及进度百分比计算。
 *
 * 进度只在当前状态为同版本的 [AppUpdateDownloadState.Downloading] 时生效，
 * 迟到的进度回调不会覆盖已完成 / 失败 / 取消的状态。
 */
object DownloadStatePolicy {

    fun started(versionName: String, fileName: String, totalBytes: Long): AppUpdateDownloadState.Downloading =
        AppUpdateDownloadState.Downloading(
            versionName = versionName,
            fileName = fileName,
            bytesDownloaded = 0L,
            totalBytes = totalBytes.coerceAtLeast(0L),
        )

    /**
     * 更新下载进度：当前状态不是同版本的 [AppUpdateDownloadState.Downloading] 时原样返回；
     * 字节数夹在 `0..totalBytes`（totalBytes 未知时不设上限）；本次 total 未知时沿用已有 total。
     */
    fun progress(
        current: AppUpdateDownloadState,
        versionName: String,
        bytesDownloaded: Long,
        totalBytes: Long,
    ): AppUpdateDownloadState {
        val downloading = current as? AppUpdateDownloadState.Downloading ?: return current
        if (downloading.versionName != versionName) return current
        val total = if (totalBytes > 0L) totalBytes else downloading.totalBytes
        val bytes = if (total > 0L) {
            bytesDownloaded.coerceIn(0L, total)
        } else {
            bytesDownloaded.coerceAtLeast(0L)
        }
        return downloading.copy(bytesDownloaded = bytes, totalBytes = total)
    }

    fun completed(
        versionName: String,
        filePath: String,
        sha256: String,
        sizeBytes: Long,
    ): AppUpdateDownloadState.Completed = AppUpdateDownloadState.Completed(
        versionName = versionName,
        filePath = filePath,
        sha256 = sha256,
        sizeBytes = sizeBytes.coerceAtLeast(0L),
    )

    fun failed(versionName: String, message: String): AppUpdateDownloadState.Failed =
        AppUpdateDownloadState.Failed(versionName = versionName, message = message)

    fun cancelled(versionName: String): AppUpdateDownloadState.Cancelled =
        AppUpdateDownloadState.Cancelled(versionName = versionName)

    /**
     * 把后台下载事件应用到当前状态（纯函数）：
     * - 进度：已完成（同版本）不因迟到进度回退；同版本下载中更新进度；
     *   空版本号归入当前下载中的版本；其它情况开始一个新的下载中状态；
     * - 完成：覆盖进行中 / 失败 / 取消 / 空闲；同版本已完成保持完成；
     *   不同版本已完成时保留版本较新的那个；
     * - 失败：不覆盖同版本已完成状态，也不覆盖其它版本进行中的状态；
     * - 取消：不覆盖已完成状态；只取消同版本（或空版本）的进行中状态，其它保持原样。
     */
    fun applyEvent(current: AppUpdateDownloadState, event: DownloadEvent): AppUpdateDownloadState =
        when (event) {
            is DownloadEvent.Progress -> applyProgress(current, event)
            is DownloadEvent.Completed -> applyCompleted(current, event)
            is DownloadEvent.Failed -> applyFailed(current, event)
            is DownloadEvent.Cancelled -> applyCancelled(current, event)
        }

    private fun applyProgress(
        current: AppUpdateDownloadState,
        event: DownloadEvent.Progress,
    ): AppUpdateDownloadState {
        val version = event.versionName.trim()
        if (current is AppUpdateDownloadState.Downloading) {
            if (version.isEmpty() || current.versionName == version) {
                return progress(current, current.versionName, event.bytesDownloaded, event.totalBytes)
            }
            return progress(
                started(version, event.fileName, event.totalBytes),
                version,
                event.bytesDownloaded,
                event.totalBytes,
            )
        }
        if (version.isEmpty()) return current
        if (current is AppUpdateDownloadState.Completed && current.versionName == version) return current
        val fresh = started(version, event.fileName, event.totalBytes)
        return progress(fresh, version, event.bytesDownloaded, event.totalBytes)
    }

    private fun applyCompleted(
        current: AppUpdateDownloadState,
        event: DownloadEvent.Completed,
    ): AppUpdateDownloadState {
        val version = event.versionName.trim()
        if (version.isEmpty()) return current
        if (current is AppUpdateDownloadState.Downloading && current.versionName != version) return current
        if (current is AppUpdateDownloadState.Completed && current.versionName != version) {
            // isRemoteNewer(local = 事件版本, remote = 当前已完成版本) 为 true 说明当前版本更高
            if (ReleaseVersionPolicy.isRemoteNewer(version, current.versionName)) return current
        }
        return completed(version, event.filePath, event.sha256, event.sizeBytes)
    }

    private fun applyFailed(
        current: AppUpdateDownloadState,
        event: DownloadEvent.Failed,
    ): AppUpdateDownloadState {
        val version = event.versionName.trim()
        if (version.isEmpty()) {
            return if (current is AppUpdateDownloadState.Downloading) failed(current.versionName, event.message) else current
        }
        if (current is AppUpdateDownloadState.Completed && current.versionName == version) return current
        if (current is AppUpdateDownloadState.Downloading && current.versionName != version) return current
        return failed(version, event.message)
    }

    private fun applyCancelled(
        current: AppUpdateDownloadState,
        event: DownloadEvent.Cancelled,
    ): AppUpdateDownloadState {
        val version = event.versionName.trim()
        if (current !is AppUpdateDownloadState.Downloading) return current
        if (version.isEmpty() || current.versionName == version) return cancelled(current.versionName)
        return current
    }

    /** 进度比例 `0f..1f`；总大小未知（<=0）返回 null。 */
    fun progressFraction(bytesDownloaded: Long, totalBytes: Long): Float? {
        if (totalBytes <= 0L) return null
        return (bytesDownloaded.toDouble() / totalBytes.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    /** 进度百分比 `0..100`；总大小未知（<=0）返回 null。 */
    fun progressPercent(bytesDownloaded: Long, totalBytes: Long): Int? =
        progressFraction(bytesDownloaded, totalBytes)?.let { fraction ->
            (fraction * 100f).roundToInt().coerceIn(0, 100)
        }
}
