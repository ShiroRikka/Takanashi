package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 自动下一集开关偏好的持久化契约（issue #33）：
 * - 默认开启，且默认值不写进 JSON（旧数据/旧版本兼容）；
 * - 关闭后持久化为 `"autoNextEpisode":false`，重启后保持关闭；再次开启恢复省略默认值；
 * - 与其他偏好互不覆盖；旧 JSON 缺字段时读为开启；null/类型损坏宽容回退，不崩溃。
 */
class AutoNextEpisodePreferenceTest {

    @Test
    fun autoNextDefaultsToEnabled() = runTest {
        assertEquals(true, UserData().autoNextEpisode)
        assertEquals(true, UserData.DEFAULT_AUTO_NEXT_EPISODE)
        assertEquals(true, InMemoryUserDataStore().read().autoNextEpisode)
        assertEquals(true, SharedPrefsUserDataStore(FakeSharedPreferences()).read().autoNextEpisode)
    }

    @Test
    fun defaultEnabledValueIsOmittedFromStoredJsonForBackwardCompatibility() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertTrue(SharedPrefsUserDataStore(prefs).read().autoNextEpisode)
    }

    @Test
    fun disabledAutoNextIsEncodedAndRestoredAfterRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(autoNextEpisode = false) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertTrue("raw=$raw", raw != null && raw.contains("\"autoNextEpisode\":false"))
        assertFalse(SharedPrefsUserDataStore(prefs).read().autoNextEpisode)
        assertEquals(ThemeMode.System, SharedPrefsUserDataStore(prefs).read().themeMode)
    }

    @Test
    fun reEnablingAutoNextRestoresDefaultJsonAndReadsEnabled() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(autoNextEpisode = false) }
        store.update { it.copy(autoNextEpisode = true) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertEquals("""{"themeMode":"System","userDataVersion":1}""", raw)
        assertTrue(SharedPrefsUserDataStore(prefs).read().autoNextEpisode)
    }

    @Test
    fun autoNextIsPersistedAlongsideOtherPreferences() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 1.5f) }
        store.update { it.copy(exactMatchEnabled = false) }
        store.update { it.copy(autoNextEpisode = false) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(ThemeMode.Dark, reopened.themeMode)
        assertEquals(1.5f, reopened.playerSpeed)
        assertFalse(reopened.exactMatchEnabled)
        assertFalse(reopened.autoNextEpisode)

        // 其他偏好后续更新不会把自动下一集开关覆盖回默认值
        store.update { it.copy(playerSpeed = 0.75f) }
        assertFalse(SharedPrefsUserDataStore(prefs).read().autoNextEpisode)
    }

    @Test
    fun legacyJsonWithoutAutoNextFieldReadsEnabled() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Light","playerSpeed":1.5,"exactMatchEnabled":false}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertTrue(data.autoNextEpisode)
        assertEquals(ThemeMode.Light, data.themeMode)
        assertEquals(1.5f, data.playerSpeed)
        assertFalse(data.exactMatchEnabled)
    }

    @Test
    fun nullAutoNextCoercesToDefaultWhileWrongTypeFallsBackToDefaults() = runTest {
        val nullPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","autoNextEpisode":null}""",
            ),
        )
        val nullData = SharedPrefsUserDataStore(nullPrefs).read()
        assertEquals(ThemeMode.Dark, nullData.themeMode)
        assertTrue(nullData.autoNextEpisode)

        for (invalid in listOf("\"yes\"", "1", "[]", "{}")) {
            val prefs = FakeSharedPreferences(
                mapOf(
                    SharedPrefsUserDataStore.KEY_USER_DATA to
                        """{"themeMode":"Dark","autoNextEpisode":$invalid}""",
                ),
            )
            assertEquals("invalid=$invalid", UserData(), SharedPrefsUserDataStore(prefs).read())
        }
    }

    @Test
    fun inMemoryStoreKeepsAutoNextToggleAcrossUpdates() = runTest {
        val store = InMemoryUserDataStore(UserData(autoNextEpisode = false))
        assertFalse(store.read().autoNextEpisode)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        assertFalse(store.read().autoNextEpisode)
        assertEquals(ThemeMode.Dark, store.read().themeMode)

        store.update { it.copy(autoNextEpisode = true) }
        assertTrue(store.read().autoNextEpisode)
        assertEquals(ThemeMode.Dark, store.read().themeMode)
    }
}
