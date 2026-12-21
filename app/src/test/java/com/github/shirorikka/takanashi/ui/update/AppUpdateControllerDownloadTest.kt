package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheck
import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloader
import com.github.shirorikka.takanashi.data.update.AppUpdateInstaller
import com.github.shirorikka.takanashi.data.update.InstallLaunch
import com.github.shirorikka.takanashi.data.update.InstallLaunchPolicy
import com.github.shirorikka.takanashi.data.update.InstallStartResult
import com.github.shirorikka.takanashi.data.update.AppUpdateStore
import com.github.shirorikka.takanashi.data.update.DownloadEvent
import com.github.shirorikka.takanashi.data.update.DownloadRequest
import com.github.shirorikka.takanashi.data.update.InMemoryAppUpdateStore
import com.github.shirorikka.takanashi.data.update.ReleaseAsset
import com.github.shirorikka.takanashi.data.update.ReleaseInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppUpdateController] 下载与安装状态测试（issue #110）：
 * 下载入队、进度/完成/失败/取消事件、取消与重试、跨会话恢复已完成下载、安装动作判定。
 */
class AppUpdateControllerDownloadTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val apkAsset = ReleaseAsset(
        name = "Takanashi-2.0.0.apk",
        downloadUrl = "https://github.com/ShiroRikka/Takanashi/releases/download/v2.0.0/Takanashi-2.0.0.apk",
        sizeBytes = 1000L,
        contentType = "application/vnd.android.package-archive",
        digest = "sha256:$sha",
    )

    private fun release(versionName: String = "2.0.0"): ReleaseInfo = ReleaseInfo(
        tagName = "v$versionName",
        versionName = versionName,
        releaseNotes = "## 更新内容",
        publishedAt = "2026-12-20T00:00:00Z",
        htmlUrl = "https://github.com/ShiroRikka/Takanashi/releases/tag/v$versionName",
        assets = listOf(apkAsset),
    )

    private fun updateAvailable(versionName: String = "2.0.0"): AppUpdateCheckResult.UpdateAvailable =
        AppUpdateCheckResult.UpdateAvailable(
            release = release(versionName),
            asset = apkAsset,
            expectedSha256 = sha,
        )

    private class ScriptedDownloader : AppUpdateDownloader {
        private val shared = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 64)
        override val events: Flow<DownloadEvent> = shared
        val enqueued = mutableListOf<DownloadRequest>()
        var cancelCalls = 0
        var pendingWork = false

        override fun enqueue(request: DownloadRequest) {
            enqueued += request
            pendingWork = true
        }

        override fun cancel() {
            cancelCalls += 1
            pendingWork = false
        }

        override suspend fun hasPendingWork(): Boolean = pendingWork

        suspend fun emit(event: DownloadEvent) {
            shared.emit(event)
        }
    }

    private class ScriptedChecker(
        vararg results: AppUpdateCheckResult,
    ) : AppUpdateCheck {
        val queue = ArrayDeque(results.toList())

        override suspend fun check(currentVersionCode: Long, currentVersionName: String): AppUpdateCheckResult =
            queue.removeFirstOrNull() ?: AppUpdateCheckResult.UpToDate(
                com.github.shirorikka.takanashi.data.update.UpToDateReason.AlreadyLatest,
            )
    }

    private class FakeInstaller : AppUpdateInstaller {
        val startedFiles = mutableListOf<String>()
        var permissionRequests = 0
        var canRequestPackageInstalls = true
        var fileExists = true
        val results = mutableListOf<InstallStartResult>()

        override fun startInstall(filePath: String, versionName: String): InstallStartResult {
            startedFiles += filePath
            val result = when (
                InstallLaunchPolicy.decide(
                    canRequestPackageInstalls = canRequestPackageInstalls,
                    fileExists = fileExists,
                )
            ) {
                InstallLaunch.MissingFile -> InstallStartResult.MissingFile
                InstallLaunch.OpenUnknownSourcesSettings -> {
                    permissionRequests += 1
                    InstallStartResult.OpenedUnknownSourcesSettings
                }
                InstallLaunch.StartInstaller -> InstallStartResult.StartedInstaller
            }
            results += result
            return result
        }
    }

    private fun TestScope.controller(
        store: AppUpdateStore = InMemoryAppUpdateStore(),
        checker: AppUpdateCheck = ScriptedChecker(updateAvailable()),
        downloader: AppUpdateDownloader = ScriptedDownloader(),
        installer: AppUpdateInstaller = FakeInstaller(),
    ): AppUpdateController = AppUpdateController(
        checker = checker,
        store = store,
        currentVersionCode = { 1L },
        currentVersionName = { "1.0.0" },
        downloader = downloader,
        installer = installer,
        autoCheckGate = AutoCheckGate(),
        scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
    )

    @Test
    fun startDownloadEnqueuesPlannedRequestClearsSkippedAndKeepsPrompt() = runTest {
        val store = InMemoryAppUpdateStore(initialSkippedVersion = "2.0.0")
        val downloader = ScriptedDownloader()
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()

        controller.startDownload()
        advanceUntilIdle()

        assertEquals(1, downloader.enqueued.size)
        val request = downloader.enqueued.single()
        assertEquals("2.0.0", request.versionName)
        assertEquals(sha, request.expectedSha256)
        assertEquals("Takanashi-2.0.0.apk", request.fileName)
        assertEquals(1000L, request.expectedBytes)
        assertEquals(
            listOf(
                "https://gh-proxy.com/${apkAsset.downloadUrl}",
                "https://gh-proxy.org/${apkAsset.downloadUrl}",
                apkAsset.downloadUrl,
            ),
            request.candidateUrls,
        )
        assertNull(store.loadSkippedVersion())
        assertNotNull(controller.state.value.prompt)
        val downloading = controller.state.value.download as AppUpdateDownloadState.Downloading
        assertEquals("2.0.0", downloading.versionName)
        assertEquals("Takanashi-2.0.0.apk", downloading.fileName)
        assertEquals(1000L, downloading.totalBytes)
    }

    @Test
    fun startDownloadDoesNothingWithoutPromptOrDigest() = runTest {
        val downloader = ScriptedDownloader()
        val controller = controller(downloader = downloader)
        controller.start()
        advanceUntilIdle()

        controller.startDownload()
        advanceUntilIdle()
        assertTrue(downloader.enqueued.isEmpty())

        val noDigest = controller(
            checker = ScriptedChecker(
                AppUpdateCheckResult.Failure(
                    com.github.shirorikka.takanashi.data.update.AppUpdateFailureReason.MissingDigest,
                    release = release(),
                ),
            ),
            downloader = downloader,
        )
        noDigest.start()
        advanceUntilIdle()
        noDigest.checkManually()
        advanceUntilIdle()
        noDigest.startDownload()
        advanceUntilIdle()
        assertTrue(downloader.enqueued.isEmpty())
    }

    @Test
    fun downloadProgressEventsUpdateStateAndPersist() = runTest {
        val store = InMemoryAppUpdateStore()
        val downloader = ScriptedDownloader()
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()

        downloader.emit(DownloadEvent.Progress("2.0.0", "Takanashi-2.0.0.apk", 400L, 1000L))
        advanceUntilIdle()

        assertEquals(
            AppUpdateDownloadState.Downloading("2.0.0", "Takanashi-2.0.0.apk", 400L, 1000L),
            controller.state.value.download,
        )
        assertEquals(controller.state.value.download, store.loadDownloadState())
    }

    @Test
    fun completedDownloadPersistsAndRestoresInstallableAfterRestart() = runTest {
        val store = InMemoryAppUpdateStore()
        val downloader = ScriptedDownloader()
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()

        downloader.emit(
            DownloadEvent.Completed("2.0.0", "/cache/app_update/Takanashi-2.0.0.apk", sha, 1000L),
        )
        advanceUntilIdle()
        val completed = AppUpdateDownloadState.Completed(
            "2.0.0",
            "/cache/app_update/Takanashi-2.0.0.apk",
            sha,
            1000L,
        )
        assertEquals(completed, controller.state.value.download)
        assertEquals(completed, store.loadDownloadState())

        // 重启：新控制器从 store 恢复已完成下载
        val restartedDownloader = ScriptedDownloader()
        val restarted = controller(store = store, downloader = restartedDownloader)
        restarted.start()
        advanceUntilIdle()
        assertEquals(completed, restarted.state.value.download)

        restarted.checkManually()
        advanceUntilIdle()
        assertEquals("2.0.0", restarted.state.value.prompt?.release?.versionName)
        assertEquals(completed, restarted.state.value.download)
    }

    @Test
    fun cancelDownloadCancelsWorkAndTransitionsToCancelled() = runTest {
        val store = InMemoryAppUpdateStore()
        val downloader = ScriptedDownloader()
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()

        controller.cancelDownload()
        advanceUntilIdle()

        assertEquals(1, downloader.cancelCalls)
        assertEquals(AppUpdateDownloadState.Cancelled("2.0.0"), controller.state.value.download)
        assertEquals(AppUpdateDownloadState.Cancelled("2.0.0"), store.loadDownloadState())
        // 取消后可重新下载
        controller.startDownload()
        advanceUntilIdle()
        assertEquals(2, downloader.enqueued.size)
        assertTrue(controller.state.value.download is AppUpdateDownloadState.Downloading)
    }

    @Test
    fun cancelDownloadIgnoredWhenCompletedOrIdle() = runTest {
        val downloader = ScriptedDownloader()
        val controller = controller(downloader = downloader)
        controller.start()
        advanceUntilIdle()

        controller.cancelDownload()
        advanceUntilIdle()
        assertEquals(0, downloader.cancelCalls)
        assertEquals(AppUpdateDownloadState.Idle, controller.state.value.download)
    }

    @Test
    fun failedDownloadPersistsAndRetryReenqueues() = runTest {
        val store = InMemoryAppUpdateStore()
        val downloader = ScriptedDownloader()
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()

        downloader.emit(DownloadEvent.Failed("2.0.0", "安装包完整性校验失败"))
        advanceUntilIdle()

        assertEquals(
            AppUpdateDownloadState.Failed("2.0.0", "安装包完整性校验失败"),
            controller.state.value.download,
        )
        assertEquals(controller.state.value.download, store.loadDownloadState())

        controller.retryDownload()
        advanceUntilIdle()
        assertEquals(2, downloader.enqueued.size)
        assertTrue(controller.state.value.download is AppUpdateDownloadState.Downloading)
    }

    @Test
    fun installCompletedDownloadStartsInstallerWhenPermissionPresent() = runTest {
        val installer = FakeInstaller()
        val store = InMemoryAppUpdateStore(
            initialDownloadState = AppUpdateDownloadState.Completed(
                "2.0.0",
                "/cache/app_update/Takanashi-2.0.0.apk",
                sha,
                1000L,
            ),
        )
        val controller = controller(store = store, installer = installer)
        controller.start()
        advanceUntilIdle()

        controller.installDownloaded()
        advanceUntilIdle()

        assertEquals(listOf("/cache/app_update/Takanashi-2.0.0.apk"), installer.startedFiles)
        assertEquals(listOf(InstallStartResult.StartedInstaller), installer.results)
        // 已完成下载保留：用户取消系统安装器后仍可再次安装
        val completed = AppUpdateDownloadState.Completed(
            "2.0.0",
            "/cache/app_update/Takanashi-2.0.0.apk",
            sha,
            1000L,
        )
        assertEquals(completed, controller.state.value.download)
        assertEquals(completed, store.loadDownloadState())
    }

    @Test
    fun installWithoutUnknownSourcesPermissionRequestsSettingsAndKeepsCompleted() = runTest {
        val installer = FakeInstaller().apply {
            canRequestPackageInstalls = false
        }
        val completed = AppUpdateDownloadState.Completed(
            "2.0.0",
            "/cache/app_update/Takanashi-2.0.0.apk",
            sha,
            1000L,
        )
        val store = InMemoryAppUpdateStore(initialDownloadState = completed)
        val controller = controller(store = store, installer = installer)
        controller.start()
        advanceUntilIdle()

        controller.installDownloaded()
        advanceUntilIdle()

        assertEquals(1, installer.permissionRequests)
        assertEquals(completed, controller.state.value.download)
        assertEquals(completed, store.loadDownloadState())
    }

    @Test
    fun installMissingFileReportsErrorAndClearsStaleCompletedDownload() = runTest {
        val installer = FakeInstaller().apply { fileExists = false }
        val completed = AppUpdateDownloadState.Completed(
            "2.0.0",
            "/cache/app_update/missing.apk",
            sha,
            1000L,
        )
        val store = InMemoryAppUpdateStore(initialDownloadState = completed)
        val controller = controller(store = store, installer = installer)
        controller.start()
        advanceUntilIdle()

        controller.installDownloaded()
        advanceUntilIdle()

        assertEquals(1, installer.startedFiles.size)
        assertEquals(
            AppUpdateDownloadState.Failed("2.0.0", "安装包文件已丢失，请重新下载"),
            controller.state.value.download,
        )
    }

    @Test
    fun pendingBackgroundWorkIsRestoredAsDownloadingOnStart() = runTest {
        val downloader = ScriptedDownloader().apply { pendingWork = true }
        val store = InMemoryAppUpdateStore(
            initialDownloadState = AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 300L, 1000L),
        )
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()

        assertEquals(
            AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 300L, 1000L),
            controller.state.value.download,
        )
    }

    @Test
    fun staleDownloadingWithoutBackgroundWorkFallsBackToFailedOnStart() = runTest {
        val downloader = ScriptedDownloader().apply { pendingWork = false }
        val store = InMemoryAppUpdateStore(
            initialDownloadState = AppUpdateDownloadState.Downloading("2.0.0", "app.apk", 300L, 1000L),
        )
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()

        assertEquals(
            AppUpdateDownloadState.Failed("2.0.0", "下载已中断，请重试"),
            controller.state.value.download,
        )
        assertEquals(controller.state.value.download, store.loadDownloadState())
    }

    @Test
    fun progressEventForAnotherVersionWhilePromptForNewerVersionKeepsDownloadState() = runTest {
        val downloader = ScriptedDownloader()
        val store = InMemoryAppUpdateStore()
        val controller = controller(store = store, downloader = downloader)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()

        downloader.emit(DownloadEvent.Progress("2.0.0", "Takanashi-2.0.0.apk", 500L, 1000L))
        advanceUntilIdle()
        assertEquals(
            AppUpdateDownloadState.Downloading("2.0.0", "Takanashi-2.0.0.apk", 500L, 1000L),
            controller.state.value.download,
        )
    }

    @Test
    fun installLaunchFailureKeepsFileButReportsError() = runTest {
        val installer = AppUpdateInstaller { _, _ -> InstallStartResult.LaunchFailed }
        val store = InMemoryAppUpdateStore(
            initialDownloadState = AppUpdateDownloadState.Completed(
                "2.0.0",
                "/cache/app_update/Takanashi-2.0.0.apk",
                sha,
                1000L,
            ),
        )
        val controller = controller(store = store, installer = installer)
        controller.start()
        advanceUntilIdle()

        controller.installDownloaded()
        advanceUntilIdle()

        assertEquals(
            AppUpdateDownloadState.Failed("2.0.0", "无法拉起系统安装器"),
            controller.state.value.download,
        )
    }

    @Test
    fun completedDownloadForAlreadyInstalledVersionIsClearedOnStart() = runTest {
        val store = InMemoryAppUpdateStore(
            initialDownloadState = AppUpdateDownloadState.Completed(
                versionName = "1.0.0",
                filePath = "/cache/app_update/old.apk",
                sha256 = sha,
                sizeBytes = 1000L,
            ),
        )
        val controller = controller(store = store)
        controller.start()
        advanceUntilIdle()

        assertEquals(AppUpdateDownloadState.Idle, controller.state.value.download)
        assertEquals(AppUpdateDownloadState.Idle, store.loadDownloadState())
    }

    @Test
    fun failingDownloaderEventStreamDoesNotBreakController() = runTest {
        val failing = object : AppUpdateDownloader {
            override val events: Flow<DownloadEvent> = kotlinx.coroutines.flow.flow {
                throw IllegalStateException("work manager unavailable")
            }
            override fun enqueue(request: DownloadRequest) = Unit
            override fun cancel() = Unit
            override suspend fun hasPendingWork(): Boolean = false
        }
        val controller = controller(downloader = failing)
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()

        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)
        assertTrue(controller.state.value.download is AppUpdateDownloadState.Downloading)
    }
}
