package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheck
import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloader
import com.github.shirorikka.takanashi.data.update.AppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.AppUpdateStore
import com.github.shirorikka.takanashi.data.update.DownloadEvent
import com.github.shirorikka.takanashi.data.update.DownloadRequest
import com.github.shirorikka.takanashi.data.update.InMemoryAppUpdateStore
import com.github.shirorikka.takanashi.data.update.ReleaseAsset
import com.github.shirorikka.takanashi.data.update.ReleaseInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppUpdateController.cancelAndAwaitSettled]（「清除全部本地数据」清空 `takanashi_update` 前
 * 取消并等待下载收尾）行为测试：取消事件先落盘再更新状态、无在途下载时幂等、取消不响应时超时失败。
 */
class AppUpdateCancelAndAwaitTest {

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

    private class ScriptedDownloader : AppUpdateDownloader {
        private val shared = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 64)
        override val events: Flow<DownloadEvent> = shared
        val enqueued = mutableListOf<DownloadRequest>()
        var cancelCalls = 0
        var cancelAndAwaitCalls = 0
        var pendingWork = false
        var emitCancelledOnCancelAndAwait = true

        override fun enqueue(request: DownloadRequest) {
            enqueued += request
            pendingWork = true
        }

        override fun cancel() {
            cancelCalls += 1
            pendingWork = false
        }

        override suspend fun cancelAndAwait() {
            cancelAndAwaitCalls += 1
            cancel()
            if (emitCancelledOnCancelAndAwait) {
                // 模拟 WorkManager 唯一任务取消后事件流发出的取消事件
                shared.emit(DownloadEvent.Cancelled(enqueued.lastOrNull()?.versionName.orEmpty()))
            }
        }

        override suspend fun hasPendingWork(): Boolean = pendingWork

        suspend fun emit(event: DownloadEvent) {
            shared.emit(event)
        }
    }

    private inner class ScriptedChecker : AppUpdateCheck {
        override suspend fun check(currentVersionCode: Long, currentVersionName: String): AppUpdateCheckResult =
            AppUpdateCheckResult.UpdateAvailable(
                release = release,
                asset = apkAsset,
                expectedSha256 = sha,
            )
    }

    private class RecordingStore(
        private val delegate: InMemoryAppUpdateStore = InMemoryAppUpdateStore(),
    ) : AppUpdateStore by delegate {
        val savedStates = mutableListOf<AppUpdateDownloadState>()

        override suspend fun saveDownloadState(state: AppUpdateDownloadState) {
            savedStates += state
            delegate.saveDownloadState(state)
        }
    }

    private fun TestScope.downloadingController(
        downloader: ScriptedDownloader,
        store: AppUpdateStore = InMemoryAppUpdateStore(),
    ): AppUpdateController {
        val controller = AppUpdateController(
            checker = ScriptedChecker(),
            store = store,
            currentVersionCode = { 1L },
            currentVersionName = { "1.0.0" },
            downloader = downloader,
            installer = AppUpdateInstaller.NoOp,
            autoCheckGate = AutoCheckGate(),
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()
        return controller
    }

    @Test
    fun cancelAndAwaitSettledCancelsWorkAndPersistsCancelledBeforeStateLeavesDownloading() = runTest {
        val downloader = ScriptedDownloader()
        val store = RecordingStore()
        val controller = downloadingController(downloader, store)
        assertTrue(controller.state.value.download is AppUpdateDownloadState.Downloading)

        // 模拟 WorkManager 取消完成：发出取消事件
        downloader.emit(DownloadEvent.Cancelled("2.0.0"))
        advanceUntilIdle()

        // 状态离开「下载中」时，取消状态已经写入存储（清除 prefs 时不会被晚到的写入覆盖）
        val settled = controller.state.first { it.download !is AppUpdateDownloadState.Downloading }
        assertEquals(AppUpdateDownloadState.Cancelled("2.0.0"), settled.download)
        assertEquals(AppUpdateDownloadState.Cancelled("2.0.0"), store.loadDownloadState())
        assertEquals(
            listOf(AppUpdateDownloadState.Downloading("2.0.0", "Takanashi-2.0.0.apk", 0L, 1000L), AppUpdateDownloadState.Cancelled("2.0.0")),
            store.savedStates.takeLast(2),
        )
    }

    @Test
    fun cancelAndAwaitSettledInvokesDownloaderCancelAndAwait() = runTest {
        val downloader = ScriptedDownloader()
        val controller = downloadingController(downloader)

        controller.cancelAndAwaitSettled()

        assertEquals(1, downloader.cancelAndAwaitCalls)
        assertEquals(1, downloader.cancelCalls)
    }

    @Test
    fun cancelAndAwaitSettledIsIdempotentWhenNoDownloadInProgress() = runTest {
        val downloader = ScriptedDownloader()
        val store = InMemoryAppUpdateStore()
        val controller = AppUpdateController(
            checker = ScriptedChecker(),
            store = store,
            currentVersionCode = { 1L },
            currentVersionName = { "1.0.0" },
            downloader = downloader,
            installer = AppUpdateInstaller.NoOp,
            autoCheckGate = AutoCheckGate(),
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start()
        advanceUntilIdle()
        assertEquals(AppUpdateDownloadState.Idle, controller.state.value.download)

        controller.cancelAndAwaitSettled()

        assertEquals(1, downloader.cancelAndAwaitCalls)
        assertEquals(AppUpdateDownloadState.Idle, store.loadDownloadState())
    }

    @Test
    fun cancelAndAwaitSettledTimesOutWhenCancelEventNeverArrives() = runTest {
        val downloader = ScriptedDownloader().apply {
            emitCancelledOnCancelAndAwait = false
        }
        val controller = downloadingController(downloader)

        var timedOut = false
        try {
            // 没有取消事件：等待超时后抛错，由「清除全部本地数据」归入失败步骤（不冷重启）
            controller.cancelAndAwaitSettled()
        } catch (_: IllegalStateException) {
            timedOut = true
        }

        assertTrue(timedOut)
        assertTrue(controller.state.value.download is AppUpdateDownloadState.Downloading)
    }

    @Test
    fun cancelAndAwaitSettledWaitsForPersistOfCancelBeforeReturning() = runTest {
        val downloader = ScriptedDownloader()
        // 存储写入耗时（模拟真实 IO）：状态必须在写入完成后才离开「下载中」，等待方因此等到落盘完成
        val slowStore = object : AppUpdateStore by InMemoryAppUpdateStore() {
            var savedCancelled = false
            override suspend fun saveDownloadState(state: AppUpdateDownloadState) {
                kotlinx.coroutines.delay(100)
                savedCancelled = state is AppUpdateDownloadState.Cancelled
            }
        }
        val controller = downloadingController(downloader, slowStore)

        controller.cancelAndAwaitSettled()

        assertTrue(slowStore.savedCancelled)
        assertFalse(controller.state.value.download is AppUpdateDownloadState.Downloading)
    }
}
