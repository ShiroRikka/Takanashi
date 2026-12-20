package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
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
)

/** 由控制器给出的 [AppUpdatePrompt] 推导弹窗展示状态；[prompt] 为 null 时返回 null（不显示弹窗）。 */
fun updateDialogState(prompt: AppUpdatePrompt?): UpdateDialogState? =
    prompt?.let(::buildUpdateDialogState)

/** 由 [AppUpdatePrompt] 推导弹窗展示状态：标题、版本过渡、解析后的更新说明与下载按钮可见性。 */
fun buildUpdateDialogState(prompt: AppUpdatePrompt): UpdateDialogState {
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
    return UpdateDialogState(
        title = "发现新版本 $newVersion",
        versionTransition = transition,
        notes = ReleaseNotesParser.parse(prompt.release.releaseNotes),
        availabilityHint = hint,
        showDownloadButton = prompt.canDownload,
    )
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
