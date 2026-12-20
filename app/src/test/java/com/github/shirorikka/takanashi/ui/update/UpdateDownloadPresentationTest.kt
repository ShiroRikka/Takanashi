package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.ReleaseAsset
import com.github.shirorikka.takanashi.data.update.ReleaseInfo
import com.github.shirorikka.takanashi.data.update.UpToDateReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppUpdatePresentation] 下载/安装阶段展示状态测试（issue #110）：
 * 弹窗主按钮文案与可用性、进度百分比、错误文案、状态跨版本归属。
 */
class UpdateDownloadPresentationTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val apkAsset = ReleaseAsset(
        name = "Takanashi-2.0.0.apk",
        downloadUrl = "https://github.com/ShiroRikka/Takanashi/releases/download/v2.0.0/Takanashi-2.0.0.apk",
        sizeBytes = 1000L,
        contentType = "application/vnd.android.package-archive",
        digest = "sha256:$sha",
    )

    private val release = ReleaseInfo(
        tagName = "v2.0.0",
        versionName = "2.0.0",
        releaseNotes = "## 更新内容",
        publishedAt = "2026-12-20T00:00:00Z",
        htmlUrl = "https://github.com/ShiroRikka/Takanashi/releases/tag/v2.0.0",
        assets = listOf(apkAsset),
    )

    private val prompt = AppUpdatePrompt(
        release = release,
        asset = apkAsset,
        expectedSha256 = sha,
        availability = AppUpdatePromptAvailability.Downloadable,
        currentVersionCode = 1L,
        currentVersionName = "1.0.0",
    )

    @Test
    fun idleDownloadStateShowsDownloadButton() {
        val state = buildUpdateDialogState(prompt, AppUpdateDownloadState.Idle)

        assertEquals(UpdatePrimaryAction.Download, state.primaryAction)
        assertEquals("下载更新", state.primaryAction?.label)
        assertTrue(state.primaryAction?.enabled == true)
        assertNull(state.downloadError)
        assertNull(state.progressPercent)
    }

    @Test
    fun downloadingStateShowsProgressCancelAndPercent() {
        val state = buildUpdateDialogState(
            prompt,
            AppUpdateDownloadState.Downloading(
                versionName = "2.0.0",
                fileName = "Takanashi-2.0.0.apk",
                bytesDownloaded = 500L,
                totalBytes = 1000L,
            ),
        )

        assertEquals(UpdatePrimaryAction.Cancel, state.primaryAction)
        assertEquals("取消", state.primaryAction?.label)
        assertTrue(state.primaryAction?.enabled == true)
        assertEquals(50, state.progressPercent)
        assertNull(state.downloadError)
        assertTrue(state.showDownloadButton)
    }

    @Test
    fun downloadingStateWithUnknownTotalShowsIndeterminateProgress() {
        val state = buildUpdateDialogState(
            prompt,
            AppUpdateDownloadState.Downloading("2.0.0", "Takanashi-2.0.0.apk", 500L, 0L),
        )

        assertEquals(UpdatePrimaryAction.Cancel, state.primaryAction)
        assertNull(state.progressPercent)
    }

    @Test
    fun completedStateShowsInstallButton() {
        val state = buildUpdateDialogState(
            prompt,
            AppUpdateDownloadState.Completed("2.0.0", "/cache/app_update/Takanashi-2.0.0.apk", sha, 1000L),
        )

        assertEquals(UpdatePrimaryAction.Install, state.primaryAction)
        assertEquals("安装更新", state.primaryAction?.label)
        assertTrue(state.primaryAction?.enabled == true)
        assertNull(state.downloadError)
        assertNull(state.progressPercent)
    }

    @Test
    fun failedStateShowsRetryButtonAndErrorMessage() {
        val state = buildUpdateDialogState(
            prompt,
            AppUpdateDownloadState.Failed("2.0.0", "安装包完整性校验失败"),
        )

        assertEquals(UpdatePrimaryAction.Retry, state.primaryAction)
        assertEquals("重试", state.primaryAction?.label)
        assertTrue(state.primaryAction?.enabled == true)
        assertEquals("安装包完整性校验失败", state.downloadError)
    }

    @Test
    fun cancelledStateAllowsRedownload() {
        val state = buildUpdateDialogState(prompt, AppUpdateDownloadState.Cancelled("2.0.0"))

        assertEquals(UpdatePrimaryAction.Download, state.primaryAction)
        assertEquals("下载更新", state.primaryAction?.label)
        assertNull(state.downloadError)
    }

    @Test
    fun downloadStateForAnotherVersionIsIgnoredInDialog() {
        val other = AppUpdateDownloadState.Completed(
            versionName = "1.9.0",
            filePath = "/cache/app_update/Takanashi-1.9.0.apk",
            sha256 = sha,
            sizeBytes = 1000L,
        )
        val state = buildUpdateDialogState(prompt, other)

        assertEquals(UpdatePrimaryAction.Download, state.primaryAction)
        assertEquals(UpdatePrimaryAction.Download, buildUpdateDialogState(prompt, AppUpdateDownloadState.Idle).primaryAction)
    }

    @Test
    fun completedDownloadForPromptVersionIsInstallableEvenWithoutAssetInPrompt() {
        val completed = AppUpdateDownloadState.Completed("2.0.0", "/cache/app_update/app.apk", sha, 1000L)
        val state = buildUpdateDialogState(prompt, completed)

        assertEquals(UpdatePrimaryAction.Install, state.primaryAction)
    }

    @Test
    fun nonDownloadablePromptHasNoPrimaryActionRegardlessOfDownloadState() {
        val noDigest = prompt.copy(
            availability = AppUpdatePromptAvailability.MissingDigest,
            expectedSha256 = null,
        )
        val state = buildUpdateDialogState(
            noDigest,
            AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 10L, 100L),
        )

        assertNull(state.primaryAction)
        assertFalse(state.showDownloadButton)
        assertEquals("当前网络无法应用内更新", state.availabilityHint)
    }

    @Test
    fun downloadStateSummaryDescribesProgressCompletedFailedCancelled() {
        val downloading = AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 250L, 1000L)
        assertEquals("正在下载 25%", updateDownloadSummary(downloading))
        assertEquals("正在下载…", updateDownloadSummary(downloading.copy(totalBytes = 0L)))
        assertEquals("下载完成，可安装", updateDownloadSummary(AppUpdateDownloadState.Completed("2.0.0", "/tmp/a.apk", sha, 10L)))
        assertEquals("下载失败：网络错误", updateDownloadSummary(AppUpdateDownloadState.Failed("2.0.0", "网络错误")))
        assertEquals("已取消下载", updateDownloadSummary(AppUpdateDownloadState.Cancelled("2.0.0")))
        assertNull(updateDownloadSummary(AppUpdateDownloadState.Idle))
    }

    @Test
    fun completedDownloadForOlderVersionIsNotShownAsCurrentPromptInstall() {
        val state = buildUpdateDialogState(
            prompt,
            AppUpdateDownloadState.Completed("1.9.0", "/cache/app_update/old.apk", sha, 10L),
        )
        assertEquals(UpdatePrimaryAction.Download, state.primaryAction)
    }
}
