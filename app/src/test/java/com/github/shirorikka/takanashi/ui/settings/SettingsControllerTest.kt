package com.github.shirorikka.takanashi.ui.settings

import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.FakeSharedPreferences
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.SharedPrefsUserDataStore
import com.github.shirorikka.takanashi.data.user.ThemeMode
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SettingsController] 行为测试：主题默认跟随系统、选择立即生效并跨重启保留、
 * 启动读取与用户选择竞态不覆盖新选择、损坏数据回退默认；缓存清理调用清理器并反馈结果。
 */
class SettingsControllerTest {

    private class FakeCacheCleaner(var fail: Boolean = false) : ImageCacheCleaner {
        var calls = 0

        override suspend fun clear() {
            calls++
            if (fail) throw IllegalStateException("cache locked")
        }
    }

    private fun TestScope.controller(
        store: UserDataStore,
        cleaner: ImageCacheCleaner = FakeCacheCleaner(),
        dispatcher: CoroutineDispatcher = UnconfinedTestDispatcher(testScheduler),
    ): SettingsController {
        val scope = CoroutineScope(dispatcher)
        return SettingsController(
            userDataStore = store,
            cacheCleaner = cleaner,
            scope = scope,
            adFilterPreference = AdFilterPreference(store, scope),
        )
    }

    @Test
    fun themeDefaultsToFollowSystemOnEmptyStore() = runTest {
        val controller = controller(InMemoryUserDataStore())

        assertEquals(ThemeMode.System, controller.themeMode.value)
        controller.start()
        assertEquals(ThemeMode.System, controller.themeMode.value)
    }

    @Test
    fun startRestoresPersistedTheme() = runTest {
        val store = InMemoryUserDataStore(UserData(themeMode = ThemeMode.Dark))
        val controller = controller(store)

        controller.start()

        assertEquals(ThemeMode.Dark, controller.themeMode.value)
    }

    @Test
    fun selectingThemeTakesEffectImmediatelyAndSurvivesRestart() = runTest {
        val store = InMemoryUserDataStore()
        val controller = controller(store)
        controller.start()

        controller.setThemeMode(ThemeMode.Light)
        assertEquals(ThemeMode.Light, controller.themeMode.value)

        controller.setThemeMode(ThemeMode.Dark)
        assertEquals(ThemeMode.Dark, controller.themeMode.value)

        // 模拟重启：新控制器读取同一份存储
        val restarted = controller(store)
        restarted.start()
        assertEquals(ThemeMode.Dark, restarted.themeMode.value)
    }

    @Test
    fun corruptStoredDataFallsBackToSystemAndRecoversOnSelection() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "{broken"),
        )
        val store = SharedPrefsUserDataStore(prefs, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store)

        controller.start()
        assertEquals(ThemeMode.System, controller.themeMode.value)

        controller.setThemeMode(ThemeMode.Dark)
        assertEquals(ThemeMode.Dark, controller.themeMode.value)

        val restarted = controller(store)
        restarted.start()
        assertEquals(ThemeMode.Dark, restarted.themeMode.value)
    }

    /** 冷启动读取尚未返回时用户已改主题：迟到的旧值不能覆盖用户的新选择。 */
    @Test
    fun selectionMadeWhileStartupLoadIsPendingIsNotOverwritten() = runTest {
        val store = InMemoryUserDataStore(UserData(themeMode = ThemeMode.Dark))
        val controller = controller(store, dispatcher = StandardTestDispatcher(testScheduler))

        controller.start()
        controller.setThemeMode(ThemeMode.Light)
        assertEquals(ThemeMode.Light, controller.themeMode.value)

        advanceUntilIdle()

        assertEquals(ThemeMode.Light, controller.themeMode.value)
        assertEquals(ThemeMode.Light, store.read().themeMode)
    }

    @Test
    fun failedPersistDoesNotCrashOrUndoSelection() = runTest {
        val failingStore = object : UserDataStore {
            override suspend fun read(): UserData = UserData()

            override suspend fun update(transform: (UserData) -> UserData): UserData =
                throw IllegalStateException("disk full")
        }
        val controller = controller(failingStore)

        controller.start()
        controller.setThemeMode(ThemeMode.Dark)

        assertEquals(ThemeMode.Dark, controller.themeMode.value)
    }

    @Test
    fun adFilterDelegatesToInjectedSharedPreferenceAndPersists() = runTest {
        val store = InMemoryUserDataStore()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val preference = AdFilterPreference(store, CoroutineScope(dispatcher))
        preference.start()
        val controller = SettingsController(
            userDataStore = store,
            cacheCleaner = FakeCacheCleaner(),
            scope = CoroutineScope(dispatcher),
            adFilterPreference = preference,
        )

        assertTrue(controller.adFilterEnabled.value)
        controller.setAdFilterEnabled(false)

        assertFalse(controller.adFilterEnabled.value)
        assertFalse(preference.enabled.value)
        assertFalse(store.read().adFilterEnabled)
    }

    @Test
    fun adFilterReflectsChangesMadeOnSharedPreference() = runTest {
        val store = InMemoryUserDataStore(UserData(adFilterEnabled = false))
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val preference = AdFilterPreference(store, CoroutineScope(dispatcher))
        val controller = SettingsController(
            userDataStore = store,
            cacheCleaner = FakeCacheCleaner(),
            scope = CoroutineScope(dispatcher),
            adFilterPreference = preference,
        )

        preference.start()
        assertFalse(controller.adFilterEnabled.value)

        preference.setEnabled(true)
        assertTrue(controller.adFilterEnabled.value)
    }

    @Test
    fun cacheClearCallsCleanerAndReportsSuccess() = runTest {
        val cleaner = FakeCacheCleaner()
        val controller = controller(InMemoryUserDataStore(), cleaner)

        assertNull(controller.cacheClearResult.value)
        controller.clearCache()

        assertEquals(1, cleaner.calls)
        assertEquals(CacheClearResult.Cleared, controller.cacheClearResult.value)
    }

    @Test
    fun cacheClearFailureReportsFailedWithoutCrashing() = runTest {
        val cleaner = FakeCacheCleaner(fail = true)
        val controller = controller(InMemoryUserDataStore(), cleaner)

        controller.clearCache()

        assertEquals(1, cleaner.calls)
        assertEquals(CacheClearResult.Failed, controller.cacheClearResult.value)
    }
}
