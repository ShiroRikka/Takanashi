package com.github.shirorikka.takanashi.data.update

/**
 * 应用更新下载状态（跨会话持久化用可序列化字段表示，见 [AppUpdateStore]）。
 *
 * 状态迁移规则（[DownloadStatePolicy]）：
 * `Idle → Downloading → Completed | Failed | Cancelled`，
 * `Failed / Cancelled → Downloading`（重试 / 重新下载）。
 */
sealed interface AppUpdateDownloadState {
    /** 当前状态关联的版本号；[Idle] 为 null。 */
    val versionName: String?

    /** 尚未开始或已清理下载。 */
    data object Idle : AppUpdateDownloadState {
        override val versionName: String? get() = null
    }

    /** 正在后台下载：显示进度与「取消」。 */
    data class Downloading(
        override val versionName: String,
        val fileName: String,
        val bytesDownloaded: Long,
        val totalBytes: Long,
    ) : AppUpdateDownloadState

    /** 下载完成且通过完整性校验：显示「安装更新」。 */
    data class Completed(
        override val versionName: String,
        val filePath: String,
        val sha256: String,
        val sizeBytes: Long,
    ) : AppUpdateDownloadState

    /** 下载失败：显示错误与「重试」。 */
    data class Failed(
        override val versionName: String,
        val message: String,
    ) : AppUpdateDownloadState

    /** 用户取消下载：可重新开始下载。 */
    data class Cancelled(
        override val versionName: String,
    ) : AppUpdateDownloadState
}
