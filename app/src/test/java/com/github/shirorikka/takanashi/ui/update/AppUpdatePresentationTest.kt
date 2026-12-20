package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateFailureReason
import com.github.shirorikka.takanashi.data.update.AppUpdateChecker
import com.github.shirorikka.takanashi.data.update.ReleaseAsset
import com.github.shirorikka.takanashi.data.update.ReleaseInfo
import com.github.shirorikka.takanashi.data.update.ReleaseNotesBlock
import com.github.shirorikka.takanashi.data.update.UpToDateReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppUpdatePresentation] 纯函数测试（issue #109）：更新弹窗状态推导与「我的」页手动检查反馈文案。
 */
class AppUpdatePresentationTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val apkAsset = ReleaseAsset(
        name = "Takanashi-2.0.0.apk",
        downloadUrl = "https://github.com/ShiroRikka/Takanashi/releases/download/v2.0.0/Takanashi-2.0.0.apk",
        sizeBytes = 12_345_678L,
        contentType = "application/vnd.android.package-archive",
        digest = "sha256:$sha",
    )

    private fun release(
        versionName: String = "2.0.0",
        releaseNotes: String = "## 更新内容\n- 修复问题\n1. 新功能\n---\n普通说明",
    ): ReleaseInfo = ReleaseInfo(
        tagName = "v$versionName",
        versionName = versionName,
        releaseNotes = releaseNotes,
        publishedAt = "2026-12-20T00:00:00Z",
        htmlUrl = "https://github.com/ShiroRikka/Takanashi/releases/tag/v$versionName",
        assets = listOf(apkAsset),
    )

    private fun prompt(
        versionName: String = "2.0.0",
        availability: AppUpdatePromptAvailability = AppUpdatePromptAvailability.Downloadable,
        currentVersionName: String = "1.0.0",
        releaseNotes: String = "## 更新内容\n- 修复问题\n1. 新功能\n---\n普通说明",
        asset: ReleaseAsset? = apkAsset,
        expectedSha256: String? = sha,
    ): AppUpdatePrompt = AppUpdatePrompt(
        release = release(versionName, releaseNotes),
        asset = asset,
        expectedSha256 = expectedSha256,
        availability = availability,
        currentVersionCode = 1L,
        currentVersionName = currentVersionName,
    )

    @Test
    fun downloadablePromptBuildsTitleTransitionParsedNotesAndDownloadButton() {
        val state = buildUpdateDialogState(prompt())

        assertEquals("发现新版本 v2.0.0", state.title)
        assertEquals("当前版本 v1.0.0 → 新版本 v2.0.0", state.versionTransition)
        assertEquals(
            listOf(
                ReleaseNotesBlock.Heading("更新内容", level = 2),
                ReleaseNotesBlock.ListItem("修复问题", ordered = false),
                ReleaseNotesBlock.ListItem("新功能", ordered = true),
                ReleaseNotesBlock.Divider,
                ReleaseNotesBlock.Paragraph("普通说明"),
            ),
            state.notes,
        )
        assertNull(state.availabilityHint)
        assertEquals(UpdatePrimaryAction.Download, state.primaryAction)
    }

    @Test
    fun noApkAssetPromptShowsHintAndHidesDownloadButton() {
        val state = buildUpdateDialogState(
            prompt(
                availability = AppUpdatePromptAvailability.NoApkAsset,
                asset = null,
                expectedSha256 = null,
            ),
        )

        assertEquals("发现新版本 v2.0.0", state.title)
        assertEquals("该版本暂无安装包", state.availabilityHint)
        assertNull(state.primaryAction)
        assertEquals(5, state.notes.size)
    }

    @Test
    fun missingDigestPromptShowsHintAndHidesDownloadButton() {
        val state = buildUpdateDialogState(
            prompt(
                availability = AppUpdatePromptAvailability.MissingDigest,
                expectedSha256 = null,
            ),
        )

        assertEquals("当前网络无法应用内更新", state.availabilityHint)
        assertNull(state.primaryAction)
    }

    @Test
    fun blankCurrentVersionTransitionOnlyShowsNewVersion() {
        val state = buildUpdateDialogState(prompt(currentVersionName = ""))

        assertEquals("发现新版本 v2.0.0", state.title)
        assertEquals("新版本 v2.0.0", state.versionTransition)
    }

    @Test
    fun versionPrefixIsNormalizedInTitleAndTransition() {
        val state = buildUpdateDialogState(
            prompt(versionName = "v2.1.0", currentVersionName = "v1.0.0"),
        )

        assertEquals("发现新版本 v2.1.0", state.title)
        assertEquals("当前版本 v1.0.0 → 新版本 v2.1.0", state.versionTransition)
    }

    @Test
    fun emptyReleaseNotesYieldEmptyBlockList() {
        val state = buildUpdateDialogState(prompt(releaseNotes = "   \n\n"))

        assertTrue(state.notes.isEmpty())
    }

    @Test
    fun noPromptMeansNoDialogState() {
        assertNull(updateDialogState(null))
    }

    @Test
    fun noteLinesNumberConsecutiveOrderedItemsAndResetOnOtherBlocks() {
        val lines = updateNoteLines(
            listOf(
                ReleaseNotesBlock.Heading("更新内容", level = 2),
                ReleaseNotesBlock.ListItem("第一步", ordered = true),
                ReleaseNotesBlock.ListItem("第二步", ordered = true),
                ReleaseNotesBlock.ListItem("无序项", ordered = false),
                ReleaseNotesBlock.ListItem("重新开始", ordered = true),
                ReleaseNotesBlock.Divider,
                ReleaseNotesBlock.Paragraph("段落"),
                ReleaseNotesBlock.ListItem("又一个有序项", ordered = true),
            ),
        )

        assertEquals(
            listOf(
                UpdateNoteLine.Heading("更新内容", level = 2),
                UpdateNoteLine.Ordered(1, "第一步"),
                UpdateNoteLine.Ordered(2, "第二步"),
                UpdateNoteLine.Bullet("无序项"),
                UpdateNoteLine.Ordered(1, "重新开始"),
                UpdateNoteLine.Divider,
                UpdateNoteLine.Paragraph("段落"),
                UpdateNoteLine.Ordered(1, "又一个有序项"),
            ),
            lines,
        )
    }

    @Test
    fun feedbackIsNullBeforeAnyManualCheck() {
        assertNull(updateCheckFeedback(checking = false, feedback = null))
    }

    @Test
    fun feedbackShowsCheckingWhileManualCheckRuns() {
        val feedback = updateCheckFeedback(checking = true, feedback = null)

        assertEquals("检查中…", feedback?.text)
        assertFalse(feedback?.isError == true)
    }

    @Test
    fun feedbackMapsUpToDateResults() {
        val latest = updateCheckFeedback(
            checking = false,
            feedback = AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest),
        )
        val noRelease = updateCheckFeedback(
            checking = false,
            feedback = AppUpdateCheckResult.UpToDate(UpToDateReason.NoRelease),
        )

        assertEquals("已是最新版本", latest?.text)
        assertFalse(latest?.isError == true)
        assertEquals("暂无正式版本，已是最新", noRelease?.text)
        assertFalse(noRelease?.isError == true)
    }

    @Test
    fun feedbackMapsUpdateAvailableToNewVersionMessage() {
        val feedback = updateCheckFeedback(
            checking = false,
            feedback = AppUpdateCheckResult.UpdateAvailable(
                release = release(),
                asset = apkAsset,
                expectedSha256 = sha,
            ),
        )

        assertEquals("发现新版本 v2.0.0", feedback?.text)
        assertFalse(feedback?.isError == true)
    }

    @Test
    fun feedbackMapsFailureResultsAsErrorsWithReasonMessage() {
        val network = updateCheckFeedback(
            checking = false,
            feedback = AppUpdateCheckResult.Failure(AppUpdateFailureReason.Network),
        )
        val noApk = updateCheckFeedback(
            checking = false,
            feedback = AppUpdateCheckResult.Failure(
                AppUpdateFailureReason.NoApkAsset,
                release = release(),
            ),
        )
        val missingDigest = updateCheckFeedback(
            checking = false,
            feedback = AppUpdateCheckResult.Failure(
                AppUpdateFailureReason.MissingDigest,
                release = release(),
            ),
        )

        assertEquals(AppUpdateChecker.MESSAGE_NETWORK_FAILURE, network?.text)
        assertTrue(network?.isError == true)
        assertEquals(AppUpdateChecker.MESSAGE_NO_APK, noApk?.text)
        assertTrue(noApk?.isError == true)
        assertEquals(AppUpdateChecker.MESSAGE_UNVERIFIABLE, missingDigest?.text)
        assertTrue(missingDigest?.isError == true)
    }
}
