package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 精确匹配开关偏好（issue #23）的持久化契约：
 * - 默认开启，且默认值不写进 JSON（旧数据/旧版本兼容）；
 * - 关闭后持久化为 `"exactMatchEnabled":false`，重启后保持关闭；再次开启后恢复省略默认值；
 * - 与其他偏好互不覆盖；旧 JSON 缺字段时读为开启；null/类型损坏宽容回退，不崩溃。
 */
class ExactMatchPreferenceTest {

    @Test
    fun exactMatchDefaultsToEnabled() = runTest {
        assertEquals(true, UserData().exactMatchEnabled)
        assertEquals(true, UserData.DEFAULT_EXACT_MATCH_ENABLED)
        assertEquals(true, InMemoryUserDataStore().read().exactMatchEnabled)
        assertEquals(true, SharedPrefsUserDataStore(FakeSharedPreferences()).read().exactMatchEnabled)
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
        assertTrue(SharedPrefsUserDataStore(prefs).read().exactMatchEnabled)
    }

    @Test
    fun disabledExactMatchIsEncodedAndRestoredAfterRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(exactMatchEnabled = false) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertTrue("raw=$raw", raw != null && raw.contains("\"exactMatchEnabled\":false"))
        assertFalse(SharedPrefsUserDataStore(prefs).read().exactMatchEnabled)
        assertEquals(ThemeMode.System, SharedPrefsUserDataStore(prefs).read().themeMode)
    }

    @Test
    fun reEnablingExactMatchRestoresDefaultJsonAndReadsEnabled() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(exactMatchEnabled = false) }
        store.update { it.copy(exactMatchEnabled = true) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertEquals("""{"themeMode":"System","userDataVersion":1}""", raw)
        assertTrue(SharedPrefsUserDataStore(prefs).read().exactMatchEnabled)
    }

    @Test
    fun exactMatchIsPersistedAlongsideOtherPreferences() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 1.5f) }
        store.update { it.copy(exactMatchEnabled = false) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(ThemeMode.Dark, reopened.themeMode)
        assertEquals(1.5f, reopened.playerSpeed)
        assertFalse(reopened.exactMatchEnabled)

        // 其他偏好后续更新不会把精确匹配开关覆盖回默认值
        store.update { it.copy(playerSpeed = 0.75f) }
        assertFalse(SharedPrefsUserDataStore(prefs).read().exactMatchEnabled)
    }

    @Test
    fun legacyJsonWithoutExactMatchFieldReadsEnabled() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Light","playerSpeed":1.5}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertTrue(data.exactMatchEnabled)
        assertEquals(ThemeMode.Light, data.themeMode)
        assertEquals(1.5f, data.playerSpeed)
    }

    @Test
    fun nullExactMatchCoercesToDefaultWhileWrongTypeFallsBackToDefaults() = runTest {
        val nullPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","exactMatchEnabled":null}""",
            ),
        )
        val nullData = SharedPrefsUserDataStore(nullPrefs).read()
        assertEquals(ThemeMode.Dark, nullData.themeMode)
        assertTrue(nullData.exactMatchEnabled)

        for (invalid in listOf("\"yes\"", "1", "[]", "{}")) {
            val prefs = FakeSharedPreferences(
                mapOf(
                    SharedPrefsUserDataStore.KEY_USER_DATA to
                        """{"themeMode":"Dark","exactMatchEnabled":$invalid}""",
                ),
            )
            assertEquals("invalid=$invalid", UserData(), SharedPrefsUserDataStore(prefs).read())
        }
    }

    @Test
    fun inMemoryStoreKeepsExactMatchToggleAcrossUpdates() = runTest {
        val store = InMemoryUserDataStore(UserData(exactMatchEnabled = false))
        assertFalse(store.read().exactMatchEnabled)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        assertFalse(store.read().exactMatchEnabled)
        assertEquals(ThemeMode.Dark, store.read().themeMode)

        store.update { it.copy(exactMatchEnabled = true) }
        assertTrue(store.read().exactMatchEnabled)
        assertEquals(ThemeMode.Dark, store.read().themeMode)
    }
}
