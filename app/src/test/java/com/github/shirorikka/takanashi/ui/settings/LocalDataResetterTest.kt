package com.github.shirorikka.takanashi.ui.settings

import com.github.shirorikka.takanashi.data.rule.InstalledRule
import com.github.shirorikka.takanashi.data.rule.SharedPrefsRuleStore
import com.github.shirorikka.takanashi.data.update.AppUpdateDownloadState
import com.github.shirorikka.takanashi.data.update.SharedPrefsAppUpdateStore
import com.github.shirorikka.takanashi.data.user.FakeSharedPreferences
import com.github.shirorikka.takanashi.data.user.Favorite
import com.github.shirorikka.takanashi.data.user.PlayRecord
import com.github.shirorikka.takanashi.data.user.SearchHistoryEntry
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.data.user.ThemeMode
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.ui.rules.shouldShowOnboarding
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LocalDataResetter] 行为测试（规格 docs/specs/local-data-reset.md §2）：
 * 执行顺序、三份 SharedPreferences 整文件清空与回引导判据、目录清理、失败归并与幂等可重试。
 */
class LocalDataResetterTest {

    private fun TestScope.resetter(
        userPrefs: FakeSharedPreferences,
        rulePrefs: FakeSharedPreferences,
        updatePrefs: FakeSharedPreferences,
        stopCast: () -> Unit = {},
        cancelUpdateDownload: suspend () -> Unit = {},
        clearUpdateFiles: suspend () -> Unit = {},
        events: MutableList<String>? = null,
    ): LocalDataResetter = LocalDataResetter(
        userPrefs = userPrefs,
        rulePrefs = rulePrefs,
        updatePrefs = updatePrefs,
        stopCast = {
            events?.add("stopCast")
            stopCast()
        },
        cancelUpdateDownload = {
            events?.add("cancelUpdateDownload")
            cancelUpdateDownload()
        },
        clearUpdateFiles = {
            events?.add("clearUpdateFiles")
            clearUpdateFiles()
        },
        ioDispatcher = UnconfinedTestDispatcher(testScheduler),
    )

    @Test
    fun clearAllRunsStepsInOrderAndClearsAllThreePrefs() = runTest {
        val events = mutableListOf<String>()
        val userPrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "user-json"),
        )
        val rulePrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsRuleStore.KEY_RULES to "rules-json"),
        )
        val updatePrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsAppUpdateStore.KEY_AUTO_CHECK_ENABLED to false),
        )
        var prefsUntouchedWhenCastStops = false
        var prefsUntouchedWhenCancelling = false
        var prefsClearedWhenFilesDeleted = false
        val resetter = resetter(
            userPrefs = userPrefs,
            rulePrefs = rulePrefs,
            updatePrefs = updatePrefs,
            stopCast = { prefsUntouchedWhenCastStops = userPrefs.all.isNotEmpty() },
            cancelUpdateDownload = { prefsUntouchedWhenCancelling = userPrefs.all.isNotEmpty() },
            clearUpdateFiles = {
                prefsClearedWhenFilesDeleted = userPrefs.all.isEmpty() &&
                    rulePrefs.all.isEmpty() &&
                    updatePrefs.all.isEmpty()
            },
            events = events,
        )

        val result = resetter.clearAll()

        assertEquals(LocalDataResetResult.Cleared, result)
        assertEquals(
            listOf("stopCast", "cancelUpdateDownload", "clearUpdateFiles"),
            events,
        )
        assertTrue(prefsUntouchedWhenCastStops)
        assertTrue(prefsUntouchedWhenCancelling)
        assertTrue(prefsClearedWhenFilesDeleted)
        assertTrue(userPrefs.all.isEmpty())
        assertTrue(rulePrefs.all.isEmpty())
        assertTrue(updatePrefs.all.isEmpty())
    }

    @Test
    fun clearAllEmptiesUserRulesAndUpdateStoresAndReturnsToOnboarding() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val userPrefs = FakeSharedPreferences()
        val rulePrefs = FakeSharedPreferences()
        val updatePrefs = FakeSharedPreferences()
        val userStore = SharedPrefsUserDataStore(userPrefs, ioDispatcher = dispatcher)
        userStore.update {
            it.copy(
                themeMode = ThemeMode.Dark,
                adFilterEnabled = false,
                exactMatchEnabled = false,
                onboardingCompleted = true,
                favorites = listOf(Favorite(ruleId = "r", vodId = "1", title = "影片")),
                searchHistory = listOf(SearchHistoryEntry(keyword = "关键词")),
                playRecords = listOf(PlayRecord(ruleId = "r", vodId = "1", title = "影片")),
            )
        }
        val ruleStore = SharedPrefsRuleStore(rulePrefs, ioDispatcher = dispatcher)
        ruleStore.saveRules(
            listOf(InstalledRule(id = "r", name = "规则", api = "https://a.example.test/api")),
        )
        ruleStore.saveCustomRepositoryUrl("https://repo.example.test/")
        val updateStore = SharedPrefsAppUpdateStore(updatePrefs, ioDispatcher = dispatcher)
        updateStore.saveAutoCheckEnabled(false)
        updateStore.saveSkippedVersion("2.0.0")
        updateStore.saveDownloadState(AppUpdateDownloadState.Cancelled("2.0.0"))

        val resetter = resetter(userPrefs, rulePrefs, updatePrefs)

        assertEquals(LocalDataResetResult.Cleared, resetter.clearAll())

        assertEquals(UserData(), userStore.read())
        assertTrue(ruleStore.loadRules().isEmpty())
        assertNull(ruleStore.loadCustomRepositoryUrl())
        assertTrue(updateStore.loadAutoCheckEnabled())
        assertNull(updateStore.loadSkippedVersion())
        assertEquals(AppUpdateDownloadState.Idle, updateStore.loadDownloadState())
        assertTrue(
            shouldShowOnboarding(
                installedCount = SharedPrefsRuleStore.installedCount(rulePrefs),
                onboardingCompleted = SharedPrefsUserDataStore.onboardingCompleted(userPrefs),
            ),
        )
        assertEquals(true, shouldShowOnboarding(0, false))
    }

    @Test
    fun failedStepsAreAggregatedAndRemainingStepsStillRun() = runTest {
        val userPrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "user-json"),
        )
        val rulePrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsRuleStore.KEY_RULES to "rules-json"),
            commitResult = false,
        )
        val updatePrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsAppUpdateStore.KEY_AUTO_CHECK_ENABLED to false),
        )
        var cancelCalled = false
        var filesCleared = false
        val resetter = resetter(
            userPrefs = userPrefs,
            rulePrefs = rulePrefs,
            updatePrefs = updatePrefs,
            stopCast = { throw IllegalStateException("cast stop failed") },
            cancelUpdateDownload = { cancelCalled = true },
            clearUpdateFiles = {
                filesCleared = true
                throw IllegalStateException("directory locked")
            },
        )

        val result = resetter.clearAll()

        assertEquals(
            LocalDataResetResult.Failed(
                setOf(
                    LocalDataResetStep.StopCast,
                    LocalDataResetStep.ClearPreferences,
                    LocalDataResetStep.ClearUpdateFiles,
                ),
            ),
            result,
        )
        // 失败步骤不阻断后续步骤：取消收尾、另外两份 prefs 的清空与目录清理都被尝试
        assertTrue(cancelCalled)
        assertTrue(filesCleared)
        assertTrue(userPrefs.all.isEmpty())
        assertTrue(updatePrefs.all.isEmpty())
        // 失败的那份 prefs 保留原值，便于用户重试
        assertFalse(rulePrefs.all.isEmpty())
    }

    @Test
    fun resetIsIdempotentAndRetrySucceedsAfterFailureIsResolved() = runTest {
        val userPrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "user-json"),
        )
        val rulePrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsRuleStore.KEY_RULES to "rules-json"),
            commitResult = false,
        )
        val updatePrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsAppUpdateStore.KEY_AUTO_CHECK_ENABLED to false),
        )
        val resetter = resetter(userPrefs, rulePrefs, updatePrefs)

        val first = resetter.clearAll()
        assertTrue(first is LocalDataResetResult.Failed)

        // 修复失败原因后重试：已清空的部分保持不变，整体成功
        rulePrefs.commitResult = true
        val second = resetter.clearAll()
        assertEquals(LocalDataResetResult.Cleared, second)

        // 再运行一次仍幂等成功
        val third = resetter.clearAll()
        assertEquals(LocalDataResetResult.Cleared, third)
        assertTrue(userPrefs.all.isEmpty())
        assertTrue(rulePrefs.all.isEmpty())
        assertTrue(updatePrefs.all.isEmpty())
    }

    @Test
    fun cancelledCoroutineIsNotSwallowedAsFailure() = runTest {
        val userPrefs = FakeSharedPreferences(
            initial = mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "user-json"),
        )
        val rulePrefs = FakeSharedPreferences()
        val updatePrefs = FakeSharedPreferences()
        val resetter = resetter(
            userPrefs = userPrefs,
            rulePrefs = rulePrefs,
            updatePrefs = updatePrefs,
            cancelUpdateDownload = { throw kotlinx.coroutines.CancellationException("cancelled") },
        )

        var cancelled = false
        try {
            resetter.clearAll()
        } catch (_: kotlinx.coroutines.CancellationException) {
            cancelled = true
        }

        assertTrue(cancelled)
        assertFalse(userPrefs.all.isEmpty())
    }
}
