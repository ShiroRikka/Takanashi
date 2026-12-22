package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 广告过滤开关（issue #142）的持久化与单一真源契约：
 * - 默认开启，且默认值不写进 JSON（旧数据/旧版本兼容）；
 * - 关闭后持久化为 `"adFilterEnabled":false`，重启后保持关闭；再次开启恢复省略默认值；
 * - 旧 JSON 缺字段时读为开启；null/类型损坏宽容回退，不崩溃；
 * - [AdFilterPreference] 初值开启，`start()` 从存储读一次且不覆盖用户已切换的值；
 * - `setEnabled` 立即更新流并异步持久化，持久化失败不撤销本次会话已生效的开关。
 */
class AdFilterPreferenceTest {

    @Test
    fun adFilterDefaultsToEnabled() = runTest {
        assertEquals(true, UserData().adFilterEnabled)
        assertEquals(true, UserData.DEFAULT_AD_FILTER_ENABLED)
        assertEquals(true, InMemoryUserDataStore().read().adFilterEnabled)
        assertEquals(true, SharedPrefsUserDataStore(FakeSharedPreferences()).read().adFilterEnabled)
        assertEquals(true, AdFilterPreference(InMemoryUserDataStore()).enabled.value)
    }

    @Test
    fun defaultEnabledValueIsOmittedFromStoredJsonForBackwardCompatibility() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark"}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertTrue(SharedPrefsUserDataStore(prefs).read().adFilterEnabled)
    }

    @Test
    fun disabledAdFilterIsEncodedAndRestoredAfterRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(adFilterEnabled = false) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertTrue("raw=$raw", raw != null && raw.contains("\"adFilterEnabled\":false"))
        assertFalse(SharedPrefsUserDataStore(prefs).read().adFilterEnabled)
        assertEquals(ThemeMode.System, SharedPrefsUserDataStore(prefs).read().themeMode)
    }

    @Test
    fun reEnablingAdFilterRestoresDefaultJsonAndReadsEnabled() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(adFilterEnabled = false) }
        store.update { it.copy(adFilterEnabled = true) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertEquals("""{"themeMode":"System"}""", raw)
        assertTrue(SharedPrefsUserDataStore(prefs).read().adFilterEnabled)
    }

    @Test
    fun adFilterIsPersistedAlongsideOtherPreferences() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 1.5f) }
        store.update { it.copy(autoNextEpisode = false) }
        store.update { it.copy(adFilterEnabled = false) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(ThemeMode.Dark, reopened.themeMode)
        assertEquals(1.5f, reopened.playerSpeed)
        assertFalse(reopened.autoNextEpisode)
        assertFalse(reopened.adFilterEnabled)

        // 其他偏好后续更新不会把广告过滤开关覆盖回默认值
        store.update { it.copy(playerSpeed = 0.75f) }
        assertFalse(SharedPrefsUserDataStore(prefs).read().adFilterEnabled)
    }

    @Test
    fun legacyJsonWithoutAdFilterFieldReadsEnabled() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Light","playerSpeed":1.5,"autoNextEpisode":false}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertTrue(data.adFilterEnabled)
        assertEquals(ThemeMode.Light, data.themeMode)
        assertEquals(1.5f, data.playerSpeed)
        assertFalse(data.autoNextEpisode)
    }

    @Test
    fun nullAdFilterCoercesToDefaultWhileWrongTypeFallsBackToDefaults() = runTest {
        val nullPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","adFilterEnabled":null}""",
            ),
        )
        val nullData = SharedPrefsUserDataStore(nullPrefs).read()
        assertEquals(ThemeMode.Dark, nullData.themeMode)
        assertTrue(nullData.adFilterEnabled)

        for (invalid in listOf("\"yes\"", "1", "[]", "{}")) {
            val prefs = FakeSharedPreferences(
                mapOf(
                    SharedPrefsUserDataStore.KEY_USER_DATA to
                        """{"themeMode":"Dark","adFilterEnabled":$invalid}""",
                ),
            )
            assertEquals("invalid=$invalid", UserData(), SharedPrefsUserDataStore(prefs).read())
        }
    }

    @Test
    fun corruptStoredDataFallsBackToEnabledPreference() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "{broken"),
        )
        val store = SharedPrefsUserDataStore(prefs, ioDispatcher = UnconfinedTestDispatcher(testScheduler))
        val preference = AdFilterPreference(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        preference.start()

        assertTrue(preference.enabled.value)
    }

    @Test
    fun startRestoresPersistedDisabledValueOnce() = runTest {
        val store = InMemoryUserDataStore(UserData(adFilterEnabled = false))
        val preference = AdFilterPreference(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        assertTrue(preference.enabled.value)
        preference.start()

        assertFalse(preference.enabled.value)
    }

    @Test
    fun setEnabledUpdatesFlowImmediatelyAndPersistsAsynchronously() = runTest {
        val store = InMemoryUserDataStore()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val preference = AdFilterPreference(store, CoroutineScope(dispatcher))
        preference.start()
        advanceUntilIdle()

        preference.setEnabled(false)
        assertFalse(preference.enabled.value)

        advanceUntilIdle()
        assertFalse(store.read().adFilterEnabled)
    }

    @Test
    fun toggleMadeWhileStartupLoadIsPendingIsNotOverwritten() = runTest {
        val store = InMemoryUserDataStore(UserData(adFilterEnabled = false))
        val dispatcher = StandardTestDispatcher(testScheduler)
        val preference = AdFilterPreference(store, CoroutineScope(dispatcher))

        preference.start()
        preference.setEnabled(true)
        assertTrue(preference.enabled.value)

        advanceUntilIdle()

        assertTrue(preference.enabled.value)
        assertTrue(store.read().adFilterEnabled)
    }

    @Test
    fun failedPersistDoesNotRevertSessionValue() = runTest {
        val failingStore = object : UserDataStore {
            override suspend fun read(): UserData = UserData()

            override suspend fun update(transform: (UserData) -> UserData): UserData =
                throw IllegalStateException("disk full")
        }
        val preference = AdFilterPreference(
            failingStore,
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        preference.start()

        preference.setEnabled(false)

        assertFalse(preference.enabled.value)
    }

    @Test
    fun enablingAgainIsVisibleImmediatelyAndPersisted() = runTest {
        val store = InMemoryUserDataStore(UserData(adFilterEnabled = false))
        val preference = AdFilterPreference(
            store,
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        preference.start()
        assertFalse(preference.enabled.value)

        preference.setEnabled(true)

        assertTrue(preference.enabled.value)
        assertTrue(store.read().adFilterEnabled)
    }
}
