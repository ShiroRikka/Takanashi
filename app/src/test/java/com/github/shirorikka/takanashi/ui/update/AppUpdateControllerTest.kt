package com.github.shirorikka.takanashi.ui.update

import com.github.shirorikka.takanashi.data.update.AppUpdateCheck
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.AppUpdateCheckResult
import com.github.shirorikka.takanashi.data.update.AppUpdateFailureReason
import com.github.shirorikka.takanashi.data.update.AppUpdateStore
import com.github.shirorikka.takanashi.data.update.InMemoryAppUpdateStore
import com.github.shirorikka.takanashi.data.update.ReleaseAsset
import com.github.shirorikka.takanashi.data.update.ReleaseInfo
import com.github.shirorikka.takanashi.data.update.UpToDateReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AppUpdateController] 行为测试：持久化开关、自动检查门控、手动检查反馈、
 * 跳过版本状态机与开始下载清除跳过记录。
 */
class AppUpdateControllerTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

    private val apkAsset = ReleaseAsset(
        name = "Takanashi-2.0.0.apk",
        downloadUrl = "https://github.com/ShiroRikka/Takanashi/releases/download/v2.0.0/Takanashi-2.0.0.apk",
        sizeBytes = 12345678L,
        contentType = "application/vnd.android.package-archive",
        digest = "sha256:$sha",
    )

    private fun release(versionName: String = "2.0.0"): ReleaseInfo = ReleaseInfo(
        tagName = "v$versionName",
        versionName = versionName,
        releaseNotes = "## 更新内容\n- 修复问题",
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

    private class ScriptedChecker(
        vararg results: AppUpdateCheckResult,
    ) : AppUpdateCheck {
        val queue = ArrayDeque(results.toList())
        val calls = mutableListOf<Pair<Long, String>>()
        var failWith: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun check(currentVersionCode: Long, currentVersionName: String): AppUpdateCheckResult {
            calls += currentVersionCode to currentVersionName
            gate?.await()
            failWith?.let { throw it }
            return queue.removeFirstOrNull() ?: AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest)
        }
    }

    private fun TestScope.controller(
        store: AppUpdateStore = InMemoryAppUpdateStore(),
        checker: AppUpdateCheck = ScriptedChecker(),
        versionCode: Long = 1L,
        versionName: String = "1.0.0",
        onboardingInProgress: () -> Boolean = { false },
        autoCheckGate: AutoCheckGate = AutoCheckGate(),
    ): AppUpdateController = AppUpdateController(
        checker = checker,
        store = store,
        currentVersionCode = { versionCode },
        currentVersionName = { versionName },
        isOnboardingInProgress = onboardingInProgress,
        autoCheckGate = autoCheckGate,
        scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
    )

    @Test
    fun startLoadsPersistedAutoCheckAndSkippedVersion() = runTest {
        val store = InMemoryAppUpdateStore(
            initialAutoCheckEnabled = false,
            initialSkippedVersion = "1.5.0",
        )
        val controller = controller(store)

        controller.start()
        advanceUntilIdle()

        val state = controller.state.value
        assertTrue(state.loaded)
        assertFalse(state.autoCheckEnabled)
        assertEquals("1.5.0", state.skippedVersion)
        assertEquals("1.0.0", state.currentVersionName)
        assertEquals(1L, state.currentVersionCode)
    }

    @Test
    fun autoCheckDefaultsToEnabledOnEmptyStore() = runTest {
        val controller = controller(InMemoryAppUpdateStore())

        controller.start()
        advanceUntilIdle()

        assertTrue(controller.state.value.autoCheckEnabled)
        assertNull(controller.state.value.skippedVersion)
    }

    @Test
    fun togglingAutoCheckPersistsAcrossRestart() = runTest {
        val store = InMemoryAppUpdateStore()
        val controller = controller(store)
        controller.start()
        advanceUntilIdle()

        controller.setAutoCheckEnabled(false)
        advanceUntilIdle()
        assertFalse(controller.state.value.autoCheckEnabled)
        assertFalse(store.loadAutoCheckEnabled())

        val restarted = controller(store)
        restarted.start()
        advanceUntilIdle()
        assertFalse(restarted.state.value.autoCheckEnabled)

        restarted.setAutoCheckEnabled(true)
        advanceUntilIdle()
        assertTrue(store.loadAutoCheckEnabled())
    }

    @Test
    fun failedPersistDoesNotCrashOrUndoAutoCheckToggle() = runTest {
        val failingStore = object : AppUpdateStore {
            override suspend fun loadAutoCheckEnabled(): Boolean = true
            override suspend fun saveAutoCheckEnabled(enabled: Boolean) {
                throw IllegalStateException("disk full")
            }
            override suspend fun loadSkippedVersion(): String? = null
            override suspend fun saveSkippedVersion(version: String?) {
                throw IllegalStateException("disk full")
            }
            override suspend fun loadDownloadState(): AppUpdateDownloadState = AppUpdateDownloadState.Idle
            override suspend fun saveDownloadState(state: AppUpdateDownloadState) {
                throw IllegalStateException("disk full")
            }
        }
        val controller = controller(failingStore)
        controller.start()
        advanceUntilIdle()

        controller.setAutoCheckEnabled(false)
        advanceUntilIdle()

        assertFalse(controller.state.value.autoCheckEnabled)
    }

    @Test
    fun manualCheckShowsCheckingThenUpToDateFeedbackWithoutPrompt() = runTest {
        val checker = ScriptedChecker(AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest))
        checker.gate = CompletableDeferred()
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        assertTrue(controller.state.value.checking)
        assertNull(controller.state.value.feedback)

        checker.gate!!.complete(Unit)
        advanceUntilIdle()

        val state = controller.state.value
        assertFalse(state.checking)
        assertEquals(
            AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest),
            state.feedback,
        )
        assertEquals("已是最新版本", state.feedback?.message)
        assertNull(state.prompt)
        assertEquals(listOf(1L to "1.0.0"), checker.calls)
    }

    @Test
    fun manualCheckReportsFailureFeedbackWithoutPrompt() = runTest {
        val checker = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.Network),
        )
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        val state = controller.state.value
        assertFalse(state.checking)
        val feedback = state.feedback as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.Network, feedback.reason)
        assertNull(state.prompt)
    }

    @Test
    fun manualCheckThrowingCheckerReportsFailureFeedback() = runTest {
        val checker = ScriptedChecker().apply { failWith = IllegalStateException("boom") }
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        val state = controller.state.value
        assertFalse(state.checking)
        assertTrue(state.feedback is AppUpdateCheckResult.Failure)
        assertNull(state.prompt)
    }

    @Test
    fun manualCheckShowsPromptWithReleaseAssetDigestAndVersions() = runTest {
        val checker = ScriptedChecker(updateAvailable("2.0.0"))
        val controller = controller(checker = checker, versionCode = 1L, versionName = "1.0.0")
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        val state = controller.state.value
        assertTrue(state.feedback is AppUpdateCheckResult.UpdateAvailable)
        val prompt = state.prompt!!
        assertEquals("2.0.0", prompt.release.versionName)
        assertEquals("## 更新内容\n- 修复问题", prompt.release.releaseNotes)
        assertEquals(apkAsset, prompt.asset)
        assertEquals(sha, prompt.expectedSha256)
        assertEquals(AppUpdatePromptAvailability.Downloadable, prompt.availability)
        assertTrue(prompt.canDownload)
        assertEquals("1.0.0", prompt.currentVersionName)
        assertEquals(1L, prompt.currentVersionCode)
    }

    @Test
    fun manualCheckWithoutApkAssetPromptsWithExplanationAndNoDownload() = runTest {
        val release = release("2.0.0")
        val checker = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.NoApkAsset, release = release),
        )
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        val state = controller.state.value
        assertTrue(state.feedback is AppUpdateCheckResult.Failure)
        val prompt = state.prompt!!
        assertEquals(release, prompt.release)
        assertEquals(AppUpdatePromptAvailability.NoApkAsset, prompt.availability)
        assertFalse(prompt.canDownload)
        assertNull(prompt.asset)
        assertNull(prompt.expectedSha256)
        assertEquals("该版本暂无安装包", prompt.message)
    }

    @Test
    fun manualCheckWithoutDirectDigestPromptsUnverifiableAndNoDownload() = runTest {
        val release = release("2.0.0")
        val checker = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.MissingDigest, release = release),
        )
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        val state = controller.state.value
        val prompt = state.prompt!!
        assertEquals(AppUpdatePromptAvailability.MissingDigest, prompt.availability)
        assertFalse(prompt.canDownload)
        assertEquals("当前网络无法应用内更新", prompt.message)
    }

    @Test
    fun manualCheckMirrorOnlyFailureDoesNotPrompt() = runTest {
        val checker = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.MirrorOnly, release = release("2.0.0")),
        )
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        val state = controller.state.value
        val feedback = state.feedback as AppUpdateCheckResult.Failure
        assertEquals(AppUpdateFailureReason.MirrorOnly, feedback.reason)
        assertNull(state.prompt)
    }

    @Test
    fun autoCheckRunsOncePerProcessAndIsSilentOnFailure() = runTest {
        val checker = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.Network),
            updateAvailable("2.0.0"),
        )
        val gate = AutoCheckGate()
        val controller = controller(checker = checker, autoCheckGate = gate)
        controller.start()
        advanceUntilIdle()

        controller.checkAutomatically()
        advanceUntilIdle()

        assertEquals(1, checker.calls.size)
        val state = controller.state.value
        assertNull(state.prompt)
        assertNull(state.feedback)
        assertFalse(state.checking)

        // 同一进程再次触发：不再调用检查器，也不弹窗
        controller.checkAutomatically()
        advanceUntilIdle()
        assertEquals(1, checker.calls.size)
        assertNull(controller.state.value.prompt)
    }

    @Test
    fun autoCheckGateIsSharedAcrossControllerInstancesInSameProcess() = runTest {
        val gate = AutoCheckGate()
        val checker = ScriptedChecker(updateAvailable("2.0.0"), updateAvailable("2.0.0"))
        val first = controller(checker = checker, autoCheckGate = gate)
        val second = controller(checker = checker, autoCheckGate = gate)
        first.start()
        second.start()
        advanceUntilIdle()

        first.checkAutomatically()
        advanceUntilIdle()
        second.checkAutomatically()
        advanceUntilIdle()

        assertEquals(1, checker.calls.size)
    }

    @Test
    fun autoCheckDoesNotRunWhenToggleDisabled() = runTest {
        val checker = ScriptedChecker(updateAvailable("2.0.0"))
        val store = InMemoryAppUpdateStore(initialAutoCheckEnabled = false)
        val controller = controller(store = store, checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkAutomatically()
        advanceUntilIdle()

        assertTrue(checker.calls.isEmpty())
        assertNull(controller.state.value.prompt)
        assertNull(controller.state.value.feedback)
    }

    @Test
    fun autoCheckDoesNotRunWhileOnboardingInProgress() = runTest {
        val checker = ScriptedChecker(updateAvailable("2.0.0"))
        var onboarding = true
        val controller = controller(checker = checker, onboardingInProgress = { onboarding })
        controller.start()
        advanceUntilIdle()

        controller.checkAutomatically()
        advanceUntilIdle()
        assertTrue(checker.calls.isEmpty())
        assertNull(controller.state.value.prompt)

        // 引导结束后再次触发（闸门未被占用）才执行自动检查
        onboarding = false
        controller.checkAutomatically()
        advanceUntilIdle()
        assertEquals(1, checker.calls.size)
        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)
        assertNull(controller.state.value.feedback)
    }

    @Test
    fun autoCheckPromptsOnNewVersionAndUpToDateStaysSilent() = runTest {
        val checker = ScriptedChecker(
            updateAvailable("2.0.0"),
            AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest),
        )
        val first = controller(checker = checker, autoCheckGate = AutoCheckGate())
        first.start()
        advanceUntilIdle()
        first.checkAutomatically()
        advanceUntilIdle()
        assertEquals("2.0.0", first.state.value.prompt?.release?.versionName)
        assertNull(first.state.value.feedback)

        val second = controller(checker = checker, autoCheckGate = AutoCheckGate())
        second.start()
        advanceUntilIdle()
        second.checkAutomatically()
        advanceUntilIdle()
        assertNull(second.state.value.prompt)
        assertNull(second.state.value.feedback)
    }

    @Test
    fun autoCheckIsSilentWhenNoApkAssetOrMissingDigest() = runTest {
        val noApk = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.NoApkAsset, release = release("2.0.0")),
        )
        val noApkController = controller(checker = noApk, autoCheckGate = AutoCheckGate())
        noApkController.start()
        advanceUntilIdle()
        noApkController.checkAutomatically()
        advanceUntilIdle()
        assertNull(noApkController.state.value.prompt)
        assertNull(noApkController.state.value.feedback)

        val noDigest = ScriptedChecker(
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.MissingDigest, release = release("2.0.0")),
        )
        val noDigestController = controller(checker = noDigest, autoCheckGate = AutoCheckGate())
        noDigestController.start()
        advanceUntilIdle()
        noDigestController.checkAutomatically()
        advanceUntilIdle()
        assertNull(noDigestController.state.value.prompt)
        assertNull(noDigestController.state.value.feedback)
    }

    @Test
    fun skippingPromptedVersionPersistsAndSuppressesSameVersionAutoPrompt() = runTest {
        val store = InMemoryAppUpdateStore()
        val checker = ScriptedChecker(updateAvailable("2.0.0"))
        val controller = controller(store = store, checker = checker, autoCheckGate = AutoCheckGate())
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()
        assertNotNull(controller.state.value.prompt)

        controller.skipPromptedVersion()
        advanceUntilIdle()

        assertEquals("2.0.0", controller.state.value.skippedVersion)
        assertNull(controller.state.value.prompt)
        assertEquals("2.0.0", store.loadSkippedVersion())

        // 重启后自动检查遇到同一版本不再弹窗
        val restarted = controller(
            store = store,
            checker = ScriptedChecker(updateAvailable("2.0.0")),
            autoCheckGate = AutoCheckGate(),
        )
        restarted.start()
        advanceUntilIdle()
        restarted.checkAutomatically()
        advanceUntilIdle()
        assertNull(restarted.state.value.prompt)
    }

    @Test
    fun autoCheckPromptsAgainForHigherVersionThanSkipped() = runTest {
        val store = InMemoryAppUpdateStore(initialSkippedVersion = "2.0.0")
        val checker = ScriptedChecker(updateAvailable("2.1.0"))
        val controller = controller(store = store, checker = checker, autoCheckGate = AutoCheckGate())
        controller.start()
        advanceUntilIdle()

        controller.checkAutomatically()
        advanceUntilIdle()

        assertEquals("2.1.0", controller.state.value.prompt?.release?.versionName)
        assertEquals("2.0.0", controller.state.value.skippedVersion)
    }

    @Test
    fun manualCheckIgnoresSkippedVersionAndStillPrompts() = runTest {
        val store = InMemoryAppUpdateStore(initialSkippedVersion = "2.0.0")
        val checker = ScriptedChecker(updateAvailable("2.0.0"))
        val controller = controller(store = store, checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()

        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)
        assertTrue(controller.state.value.feedback is AppUpdateCheckResult.UpdateAvailable)
    }

    @Test
    fun startingDownloadClearsSkippedVersionRecord() = runTest {
        val store = InMemoryAppUpdateStore(initialSkippedVersion = "2.0.0")
        val controller = controller(store = store, checker = ScriptedChecker(updateAvailable("2.0.0")))
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()

        controller.startDownload()
        advanceUntilIdle()

        assertNull(controller.state.value.skippedVersion)
        assertNull(store.loadSkippedVersion())

        val restarted = controller(store = store)
        restarted.start()
        advanceUntilIdle()
        assertNull(restarted.state.value.skippedVersion)
    }

    @Test
    fun dismissPromptClosesPromptWithoutChangingSkippedVersion() = runTest {
        val store = InMemoryAppUpdateStore(initialSkippedVersion = "1.9.0")
        val controller = controller(store = store, checker = ScriptedChecker(updateAvailable("2.0.0")))
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()

        controller.dismissPrompt()
        advanceUntilIdle()

        assertNull(controller.state.value.prompt)
        assertEquals("1.9.0", controller.state.value.skippedVersion)
        assertEquals("1.9.0", store.loadSkippedVersion())
    }

    @Test
    fun manualCheckUpToDateClosesStalePromptButFailureKeepsIt() = runTest {
        val checker = ScriptedChecker(
            updateAvailable("2.0.0"),
            AppUpdateCheckResult.Failure(AppUpdateFailureReason.Network),
            AppUpdateCheckResult.UpToDate(UpToDateReason.AlreadyLatest),
        )
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()
        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)

        controller.checkManually()
        advanceUntilIdle()
        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)
        assertTrue(controller.state.value.feedback is AppUpdateCheckResult.Failure)

        controller.checkManually()
        advanceUntilIdle()
        assertNull(controller.state.value.prompt)
        assertTrue(controller.state.value.feedback is AppUpdateCheckResult.UpToDate)
    }

    @Test
    fun manualCheckDoesNotConsumeAutoCheckGate() = runTest {
        val checker = ScriptedChecker(
            updateAvailable("2.0.0"),
            updateAvailable("2.0.0"),
        )
        val controller = controller(checker = checker, autoCheckGate = AutoCheckGate())
        controller.start()
        advanceUntilIdle()

        controller.checkManually()
        advanceUntilIdle()
        controller.dismissPrompt()
        controller.checkAutomatically()
        advanceUntilIdle()

        assertEquals(2, checker.calls.size)
        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)
    }

    @Test
    fun toggleMadeWhileStartupLoadIsPendingIsNotOverwritten() = runTest {
        val store = InMemoryAppUpdateStore(initialAutoCheckEnabled = true)
        val controller = controller(store = store)

        controller.setAutoCheckEnabled(false)
        controller.start()
        advanceUntilIdle()

        assertFalse(controller.state.value.autoCheckEnabled)
        assertFalse(store.loadAutoCheckEnabled())
    }

    @Test
    fun coldStartDelaysAutoCheckByDefaultAndRunsOnlyOnce() = runTest {
        val checker = ScriptedChecker(updateAvailable("2.0.0"), updateAvailable("2.0.0"))
        val controller = controller(checker = checker)
        controller.start()
        advanceUntilIdle()

        controller.onColdStart()
        advanceTimeBy(AppUpdateController.AUTO_CHECK_DELAY_MILLIS - 1)
        assertTrue(checker.calls.isEmpty())

        advanceUntilIdle()
        assertEquals(1, checker.calls.size)
        assertEquals("2.0.0", controller.state.value.prompt?.release?.versionName)

        controller.onColdStart()
        advanceUntilIdle()
        assertEquals(1, checker.calls.size)
    }

    @Test
    fun coldStartWhileOnboardingInProgressDoesNotConsumeGate() = runTest {
        val checker = ScriptedChecker(updateAvailable("2.0.0"))
        var onboarding = true
        val controller = controller(checker = checker, onboardingInProgress = { onboarding })
        controller.start()
        advanceUntilIdle()

        controller.onColdStart()
        advanceUntilIdle()
        assertTrue(checker.calls.isEmpty())

        onboarding = false
        controller.onColdStart(delayMillis = 0L)
        advanceUntilIdle()
        assertEquals(1, checker.calls.size)
    }

    @Test
    fun failedPersistOfSkipAndClearDoesNotCrashOrUndoSessionState() = runTest {
        val failingStore = object : AppUpdateStore {
            override suspend fun loadAutoCheckEnabled(): Boolean = true
            override suspend fun saveAutoCheckEnabled(enabled: Boolean) = Unit
            override suspend fun loadSkippedVersion(): String? = null
            override suspend fun saveSkippedVersion(version: String?) {
                throw IllegalStateException("disk full")
            }
            override suspend fun loadDownloadState(): AppUpdateDownloadState = AppUpdateDownloadState.Idle
            override suspend fun saveDownloadState(state: AppUpdateDownloadState) {
                throw IllegalStateException("disk full")
            }
        }
        val controller = controller(
            store = failingStore,
            checker = ScriptedChecker(updateAvailable("2.0.0"), updateAvailable("2.0.0")),
        )
        controller.start()
        advanceUntilIdle()
        controller.checkManually()
        advanceUntilIdle()

        controller.skipPromptedVersion()
        advanceUntilIdle()
        assertEquals("2.0.0", controller.state.value.skippedVersion)
        assertNull(controller.state.value.prompt)

        // 重新检查拿到弹窗后再开始下载：清除跳过记录同样不因持久化失败而崩溃或回滚
        controller.checkManually()
        advanceUntilIdle()
        controller.startDownload()
        advanceUntilIdle()
        assertNull(controller.state.value.skippedVersion)
    }
}
