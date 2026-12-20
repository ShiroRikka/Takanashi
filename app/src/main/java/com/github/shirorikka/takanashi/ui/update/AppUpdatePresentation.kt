package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.DownloadStatePolicy
import com.github.shirorikka.takanashi.data.update.ReleaseNotesBlock
import com.github.shirorikka.takanashi.data.update.ReleaseNotesParser
import com.github.shirorikka.takanashi.data.update.ReleaseVersionPolicy

/**
 * 更新弹窗的纯展示状态（无 Android 依赖，可在 JVM 上单测）。
 *
 * @property title 弹窗标题，如“发现新版本 v2.0.0”
 * @property versionTransition 版本过渡文案，如“当前版本 v1.0.0 → 新版本 v2.0.0”
 * @property notes 解析后的更新说明块；空表示 Release 没有更新说明
 * @property availabilityHint 不可下载时的提示（无 APK 资产 / 无直连 digest），可下载时为 null
 * @property showDownloadButton 是否显示主按钮「下载更新」
 */
data class UpdateDialogState(
    val title: String,
    val versionTransition: String,
    val notes: List<ReleaseNotesBlock>,
    val availabilityHint: String?,
    val showDownloadButton: Boolean,
    val primaryAction: UpdatePrimaryAction? = null,
    val progressPercent: Int? = null,
    val downloadError: String? = null,
)

/** 弹窗主按钮的动作：下载中显示「取消」，完成后「安装更新」，失败后「重试」。 */
enum class UpdatePrimaryAction(val label: String) {
    Download("下载更新"),
    Cancel("取消"),
    Install("安装更新"),
    Retry("重试");

    val enabled: Boolean get() = true
}

/** 由控制器给出的 [AppUpdatePrompt] 与下载状态推导弹窗展示状态；[prompt] 为 null 时返回 null。 */
fun updateDialogState(
    prompt: AppUpdatePrompt?,
    downloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
): UpdateDialogState? = prompt?.let { buildUpdateDialogState(it, downloadState) }

/**
 * 由 [AppUpdatePrompt] 与当前下载状态推导弹窗展示状态：标题、版本过渡、解析后的更新说明、
 * 主按钮动作与进度/错误提示。不可下载时主按钮为 null（不显示下载入口）；
 * 下载状态仅在其版本与弹窗版本一致时生效。
 */
fun buildUpdateDialogState(
    prompt: AppUpdatePrompt,
    downloadState: AppUpdateDownloadState = AppUpdateDownloadState.Idle,
): UpdateDialogState {
    val newVersion = displayVersion(prompt.release.versionName)
    val currentVersion = displayVersion(prompt.currentVersionName)
    val transition = if (currentVersion.isEmpty()) {
        "新版本 $newVersion"
    } else {
        "当前版本 $currentVersion → 新版本 $newVersion"
    }
    val hint = when (prompt.availability) {
        AppUpdatePromptAvailability.Downloadable -> null
        AppUpdatePromptAvailability.NoApkAsset -> prompt.message
        AppUpdatePromptAvailability.MissingDigest -> prompt.message
    }
    if (!prompt.canDownload) {
        return UpdateDialogState(
            title = "发现新版本 $newVersion",
            versionTransition = transition,
            notes = ReleaseNotesParser.parse(prompt.release.releaseNotes),
            availabilityHint = hint,
            showDownloadButton = false,
            primaryAction = null,
            progressPercent = null,
            downloadError = null,
        )
    }
    val effective = downloadState.takeIf { state ->
        state.versionName == prompt.release.versionName.trim()
    } ?: AppUpdateDownloadState.Idle
    val primaryAction = when (effective) {
        AppUpdateDownloadState.Idle, is AppUpdateDownloadState.Cancelled -> UpdatePrimaryAction.Download
        is AppUpdateDownloadState.Downloading -> UpdatePrimaryAction.Cancel
        is AppUpdateDownloadState.Completed -> UpdatePrimaryAction.Install
        is AppUpdateDownloadState.Failed -> UpdatePrimaryAction.Retry
    }
    val progressPercent = (effective as? AppUpdateDownloadState.Downloading)?.let { downloading ->
        DownloadStatePolicy.progressPercent(downloading.bytesDownloaded, downloading.totalBytes)
    }
    val downloadError = (effective as? AppUpdateDownloadState.Failed)?.message
    return UpdateDialogState(
        title = "发现新版本 $newVersion",
        versionTransition = transition,
        notes = ReleaseNotesParser.parse(prompt.release.releaseNotes),
        availabilityHint = hint,
        showDownloadButton = true,
        primaryAction = primaryAction,
        progressPercent = progressPercent,
        downloadError = downloadError,
    )
}

/** 下载状态的一行摘要文案（下载进度 / 下载完成 / 下载失败 / 已取消）；空闲返回 null。 */
fun updateDownloadSummary(state: AppUpdateDownloadState): String? = when (state) {
    AppUpdateDownloadState.Idle -> null
    is AppUpdateDownloadState.Downloading -> {
        val percent = DownloadStatePolicy.progressPercent(state.bytesDownloaded, state.totalBytes)
        if (percent != null) "正在下载 $percent%" else "正在下载…"
    }
    is AppUpdateDownloadState.Completed -> "下载完成，可安装"
    is AppUpdateDownloadState.Failed -> "下载失败：${state.message}"
    is AppUpdateDownloadState.Cancelled -> "已取消下载"
}

/** 更新说明的渲染行：标题 / 无序列表项 / 有序列表项（带从 1 起的序号）/ 分隔线 / 段落。 */
sealed interface UpdateNoteLine {
    data class Heading(val text: String, val level: Int) : UpdateNoteLine

    data class Bullet(val text: String) : UpdateNoteLine

    data class Ordered(val number: Int, val text: String) : UpdateNoteLine

    data object Divider : UpdateNoteLine

    data class Paragraph(val text: String) : UpdateNoteLine
}

/**
 * 把解析后的更新说明块映射为渲染行：连续有序列表项从 1 递增编号，
 * 遇到任何非有序块（标题 / 无序项 / 分隔线 / 段落）重置编号。
 */
fun updateNoteLines(blocks: List<ReleaseNotesBlock>): List<UpdateNoteLine> {
    var orderedNumber = 0
    return blocks.map { block ->
        when (block) {
            is ReleaseNotesBlock.Heading -> {
                orderedNumber = 0
                UpdateNoteLine.Heading(block.text, block.level)
            }
            is ReleaseNotesBlock.ListItem -> if (block.ordered) {
                orderedNumber += 1
                UpdateNoteLine.Ordered(orderedNumber, block.text)
            } else {
                orderedNumber = 0
                UpdateNoteLine.Bullet(block.text)
            }
            ReleaseNotesBlock.Divider -> {
                orderedNumber = 0
                UpdateNoteLine.Divider
            }
            is ReleaseNotesBlock.Paragraph -> {
                orderedNumber = 0
                UpdateNoteLine.Paragraph(block.text)
            }
        }
    }
}

/** 版本号展示形态：归一化 `v` 前缀并统一为 `vX.Y.Z`；空串保持为空。 */
private fun displayVersion(version: String): String {
    val normalized = ReleaseVersionPolicy.normalizeVersion(version)
    return if (normalized.isEmpty()) "" else "v$normalized"
}

/** 「我的」页「检查更新」行的反馈展示模型。 */
data class UpdateCheckFeedback(
    val text: String,
    val isError: Boolean,
)

/**
 * 手动检查的反馈文案映射：检查中 → “检查中…”；结果 → 结果自身的文案
 * （已是最新 / 发现新版本 vX.Y.Z / 失败原因）；尚未检查时为 null（不显示反馈）。
 */
fun updateCheckFeedback(
    checking: Boolean,
    feedback: AppUpdateCheckResult?,
): UpdateCheckFeedback? {
    if (checking) return UpdateCheckFeedback(text = "检查中…", isError = false)
    if (feedback == null) return null
    return UpdateCheckFeedback(
        text = feedback.message,
        isError = feedback is AppUpdateCheckResult.Failure,
    )
}
