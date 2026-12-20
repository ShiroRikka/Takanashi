package com.github.shirorikka.takanashi.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [DownloadStatePolicy] 纯函数测试：下载状态迁移（开始、进度、完成、失败、取消、重试）
 * 与进度百分比计算。
 */
class DownloadStatePolicyTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    @Test
    fun startedBeginsDownloadingAtZeroProgress() {
        val state = DownloadStatePolicy.started("2.0.0", "Takanashi-2.0.0.apk", totalBytes = 1000L)
        assertEquals(
            AppUpdateDownloadState.Downloading(
                versionName = "2.0.0",
                fileName = "Takanashi-2.0.0.apk",
                bytesDownloaded = 0L,
                totalBytes = 1000L,
            ),
            state,
        )
    }

    @Test
    fun progressUpdatesMatchingDownloadingStateAndClampsBytes() {
        val downloading = DownloadStatePolicy.started("2.0.0", "app.apk", totalBytes = 1000L)

        val half = DownloadStatePolicy.progress(downloading, "2.0.0", bytesDownloaded = 500L, totalBytes = 1000L)
        assertEquals(500L, (half as AppUpdateDownloadState.Downloading).bytesDownloaded)
        assertEquals(1000L, half.totalBytes)

        val over = DownloadStatePolicy.progress(downloading, "2.0.0", bytesDownloaded = 2000L, totalBytes = 1000L)
        assertEquals(1000L, (over as AppUpdateDownloadState.Downloading).bytesDownloaded)

        val negative = DownloadStatePolicy.progress(downloading, "2.0.0", bytesDownloaded = -5L, totalBytes = 1000L)
        assertEquals(0L, (negative as AppUpdateDownloadState.Downloading).bytesDownloaded)
    }

    @Test
    fun progressKeepsExistingTotalWhenUpdateHasUnknownTotal() {
        val downloading = DownloadStatePolicy.started("2.0.0", "app.apk", totalBytes = 1000L)
        val updated = DownloadStatePolicy.progress(downloading, "2.0.0", bytesDownloaded = 100L, totalBytes = 0L)
        assertEquals(1000L, (updated as AppUpdateDownloadState.Downloading).totalBytes)
    }

    @Test
    fun progressForDifferentVersionIsIgnored() {
        val downloading = DownloadStatePolicy.started("2.0.0", "app.apk", totalBytes = 1000L)
        val same = DownloadStatePolicy.progress(downloading, "2.1.0", bytesDownloaded = 500L, totalBytes = 1000L)
        assertEquals(downloading, same)
    }

    @Test
    fun progressIsIgnoredUnlessCurrentStateIsDownloading() {
        val completed = DownloadStatePolicy.completed("2.0.0", "/tmp/app.apk", sha, 1000L)
        val failed = DownloadStatePolicy.failed("2.0.0", "网络错误")
        val cancelled = DownloadStatePolicy.cancelled("2.0.0")
        val idle = AppUpdateDownloadState.Idle

        listOf(completed, failed, cancelled, idle).forEach { state ->
            assertEquals(
                state,
                DownloadStatePolicy.progress(state, "2.0.0", bytesDownloaded = 500L, totalBytes = 1000L),
            )
        }
    }

    @Test
    fun completedFailedCancelledTransitions() {
        val completed = DownloadStatePolicy.completed("2.0.0", "/cache/app.apk", sha, 1000L)
        assertEquals(
            AppUpdateDownloadState.Completed("2.0.0", "/cache/app.apk", sha, 1000L),
            completed,
        )
        assertEquals(AppUpdateDownloadState.Failed("2.0.0", "网络错误"), DownloadStatePolicy.failed("2.0.0", "网络错误"))
        assertEquals(AppUpdateDownloadState.Cancelled("2.0.0"), DownloadStatePolicy.cancelled("2.0.0"))
    }

    @Test
    fun restartingFromFailedOrCancelledStartsFreshDownloading() {
        val failed = DownloadStatePolicy.failed("2.0.0", "网络错误")
        val retried = DownloadStatePolicy.started("2.0.0", "app.apk", totalBytes = 1000L)
        assertEquals(0L, (retried as AppUpdateDownloadState.Downloading).bytesDownloaded)
        assertEquals(1000L, retried.totalBytes)
        assertEquals("2.0.0", failed.versionName)

        val cancelled = DownloadStatePolicy.cancelled("2.0.0")
        assertEquals("2.0.0", cancelled.versionName)
    }

    @Test
    fun progressFractionAndPercent() {
        assertNull(DownloadStatePolicy.progressFraction(0L, 0L))
        assertNull(DownloadStatePolicy.progressFraction(10L, 0L))
        assertEquals(0f, DownloadStatePolicy.progressFraction(0L, 1000L)!!, 0.0001f)
        assertEquals(0.5f, DownloadStatePolicy.progressFraction(500L, 1000L)!!, 0.0001f)
        assertEquals(1f, DownloadStatePolicy.progressFraction(1000L, 1000L)!!, 0.0001f)
        assertEquals(1f, DownloadStatePolicy.progressFraction(2000L, 1000L)!!, 0.0001f)

        assertNull(DownloadStatePolicy.progressPercent(10L, 0L))
        assertEquals(0, DownloadStatePolicy.progressPercent(0L, 1000L))
        assertEquals(42, DownloadStatePolicy.progressPercent(420L, 1000L))
        assertEquals(100, DownloadStatePolicy.progressPercent(2000L, 1000L))
    }

    // ---- 后台事件应用（DownloadStatePolicy.applyEvent）----

    @Test
    fun progressEventStartsDownloadingFromIdleOrCancelledOrFailed() {
        val event = DownloadEvent.Progress("2.0.0", "app.apk", 100L, 1000L)
        val expected = AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 100L, 1000L)

        assertEquals(expected, DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Idle, event))
        assertEquals(
            expected,
            DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Cancelled("2.0.0"), event),
        )
        assertEquals(
            expected,
            DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Failed("2.0.0", "err"), event),
        )
    }

    @Test
    fun progressEventWithBlankVersionAttachesToCurrentDownloadingVersion() {
        val current = AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 0L, 1000L)
        val updated = DownloadStatePolicy.applyEvent(
            current,
            DownloadEvent.Progress("", "", 300L, 0L),
        )
        assertEquals(AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 300L, 1000L), updated)

        // 没有进行中的下载时，空版本进度被忽略
        assertEquals(
            AppUpdateDownloadState.Idle,
            DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Idle, DownloadEvent.Progress("", "", 300L, 1000L)),
        )
    }

    @Test
    fun lateProgressEventDoesNotRegressCompletedState() {
        val completed = AppUpdateDownloadState.Completed("2.0.0", "/tmp/app.apk", sha, 1000L)
        val updated = DownloadStatePolicy.applyEvent(
            completed,
            DownloadEvent.Progress("2.0.0", "app.apk", 500L, 1000L),
        )
        assertEquals(completed, updated)
    }

    @Test
    fun progressEventForDifferentVersionReplacesCurrentDownloading() {
        val current = AppUpdateDownloadState.Downloading("2.0.0", "old.apk", 100L, 1000L)
        val updated = DownloadStatePolicy.applyEvent(
            current,
            DownloadEvent.Progress("2.1.0", "new.apk", 200L, 2000L),
        )
        assertEquals(AppUpdateDownloadState.Downloading("2.1.0", "new.apk", 200L, 2000L), updated)
    }

    @Test
    fun completedEventMarksCompletedAndIgnoresStaleEvents() {
        val completed = DownloadEvent.Completed("2.0.0", "/tmp/app.apk", sha, 1000L)
        val expected = AppUpdateDownloadState.Completed("2.0.0", "/tmp/app.apk", sha, 1000L)

        assertEquals(expected, DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Idle, completed))
        assertEquals(
            expected,
            DownloadStatePolicy.applyEvent(
                AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 500L, 1000L),
                completed,
            ),
        )
        assertEquals(
            expected,
            DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Failed("2.0.0", "err"), completed),
        )
        // 另一个版本正在下载时，忽略迟到完成事件
        val otherDownloading = AppUpdateDownloadState.Downloading("2.1.0", "new.apk", 100L, 2000L)
        assertEquals(otherDownloading, DownloadStatePolicy.applyEvent(otherDownloading, completed))
        // 空版本完成事件被忽略
        assertEquals(
            AppUpdateDownloadState.Idle,
            DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Idle, completed.copy(versionName = "")),
        )
    }

    @Test
    fun completedEventKeepsNewerCompletedVersionAndReplacesOlder() {
        val current = AppUpdateDownloadState.Completed("2.0.0", "/tmp/a.apk", sha, 1000L)

        // 旧版本完成事件不覆盖已完成的更高版本
        assertEquals(
            current,
            DownloadStatePolicy.applyEvent(
                current,
                DownloadEvent.Completed("1.9.0", "/tmp/old.apk", sha, 900L),
            ),
        )
        // 更高版本完成事件替换旧版本
        assertEquals(
            AppUpdateDownloadState.Completed("2.1.0", "/tmp/new.apk", sha, 1100L),
            DownloadStatePolicy.applyEvent(
                current,
                DownloadEvent.Completed("2.1.0", "/tmp/new.apk", sha, 1100L),
            ),
        )
    }

    @Test
    fun failedEventRecordsErrorWithoutOverwritingCompletedOrOtherVersionDownload() {
        val failed = DownloadEvent.Failed("2.0.0", "安装包完整性校验失败")
        assertEquals(
            AppUpdateDownloadState.Failed("2.0.0", "安装包完整性校验失败"),
            DownloadStatePolicy.applyEvent(
                AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 500L, 1000L),
                failed,
            ),
        )
        val completed = AppUpdateDownloadState.Completed("2.0.0", "/tmp/app.apk", sha, 1000L)
        assertEquals(completed, DownloadStatePolicy.applyEvent(completed, failed))

        val otherDownloading = AppUpdateDownloadState.Downloading("2.1.0", "new.apk", 100L, 2000L)
        assertEquals(otherDownloading, DownloadStatePolicy.applyEvent(otherDownloading, failed))

        // 空版本失败事件只作用于当前下载中的版本
        assertEquals(
            AppUpdateDownloadState.Failed("2.0.0", "网络错误"),
            DownloadStatePolicy.applyEvent(
                AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 500L, 1000L),
                DownloadEvent.Failed("", "网络错误"),
            ),
        )
        assertEquals(
            AppUpdateDownloadState.Idle,
            DownloadStatePolicy.applyEvent(AppUpdateDownloadState.Idle, DownloadEvent.Failed("", "网络错误")),
        )
    }

    @Test
    fun cancelledEventOnlyCancelsMatchingDownloadingState() {
        val downloading = AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 500L, 1000L)
        assertEquals(
            AppUpdateDownloadState.Cancelled("2.0.0"),
            DownloadStatePolicy.applyEvent(downloading, DownloadEvent.Cancelled("2.0.0")),
        )
        assertEquals(
            AppUpdateDownloadState.Cancelled("2.0.0"),
            DownloadStatePolicy.applyEvent(downloading, DownloadEvent.Cancelled("")),
        )
        // 其它版本下载中不受影响
        assertEquals(
            downloading,
            DownloadStatePolicy.applyEvent(downloading, DownloadEvent.Cancelled("2.1.0")),
        )
        // 已完成状态不因取消事件回退
        val completed = AppUpdateDownloadState.Completed("2.0.0", "/tmp/app.apk", sha, 1000L)
        assertEquals(completed, DownloadStatePolicy.applyEvent(completed, DownloadEvent.Cancelled("2.0.0")))
    }
}
