package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放倍速偏好的持久化契约：
 * - 默认 1.0 不写进 JSON（旧数据/旧版本兼容），历史 JSON 仍可读；
 * - 用户选择的倍速跨重启保留；
 * - 非法/损坏的倍速（<=0、非有限值、不在菜单内）宽容回退 1.0，不崩溃。
 */
class PlayerSpeedPreferenceTest {

    @Test
    fun defaultSpeedIsNormalAndOmittedFromStoredJson() = runTest {
        assertEquals(1.0f, UserData().playerSpeed)
        assertEquals(UserData.DEFAULT_PLAYER_SPEED, UserData().playerSpeed)

        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)
        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertEquals(1.0f, SharedPrefsUserDataStore(prefs).read().playerSpeed)
    }

    @Test
    fun selectedSpeedIsEncodedAndRestoredAfterRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(playerSpeed = 1.25f) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertTrue("raw=$raw", raw != null && raw.contains("\"playerSpeed\":1.25"))
        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(1.25f, reopened.playerSpeed)
        assertEquals(ThemeMode.System, reopened.themeMode)
    }

    @Test
    fun selectedSpeedIsPersistedAlongsideOtherPreferences() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 0.75f) }
        store.update { it.copy(playerSpeed = 1.75f) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(ThemeMode.Dark, reopened.themeMode)
        assertEquals(1.75f, reopened.playerSpeed)
    }

    @Test
    fun legacyJsonWithoutSpeedReadsNormalSpeed() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to """{"themeMode":"Light"}"""),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertEquals(ThemeMode.Light, data.themeMode)
        assertEquals(1.0f, data.playerSpeed)
    }

    @Test
    fun outOfRangeOrNonFiniteStoredSpeedsFallBackToNormal() = runTest {
        val invalid = listOf("-1.0", "0.0", "0.1", "1.1", "3.5")
        for (value in invalid) {
            val prefs = FakeSharedPreferences(
                mapOf(
                    SharedPrefsUserDataStore.KEY_USER_DATA to
                        """{"themeMode":"Dark","playerSpeed":$value}""",
                ),
            )

            val data = SharedPrefsUserDataStore(prefs).read()

            assertEquals("value=$value", 1.0f, data.playerSpeed)
            assertEquals("value=$value", ThemeMode.Dark, data.themeMode)
        }
    }

    @Test
    fun nullOrWrongTypeSpeedDoesNotCrash() = runTest {
        val nullPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","playerSpeed":null}""",
            ),
        )
        val nullData = SharedPrefsUserDataStore(nullPrefs).read()
        assertEquals(ThemeMode.Dark, nullData.themeMode)
        assertEquals(1.0f, nullData.playerSpeed)

        val wrongTypePrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","playerSpeed":"fast"}""",
            ),
        )
        // 类型损坏按整份数据损坏处理：宽容回退全部默认值，不抛异常
        assertEquals(UserData(), SharedPrefsUserDataStore(wrongTypePrefs).read())
        assertFalse(SharedPrefsUserDataStore(wrongTypePrefs).read().playerSpeed != 1.0f)
    }

    @Test
    fun updateSanitizesInvalidSpeedBeforeWriting() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        val saved = store.update { it.copy(playerSpeed = Float.NaN) }

        assertEquals(1.0f, saved.playerSpeed)
        assertEquals(1.0f, SharedPrefsUserDataStore(prefs).read().playerSpeed)
        assertEquals(
            """{"themeMode":"System","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
    }

    @Test
    fun inMemoryStoreSanitizesInvalidSpeedToo() = runTest {
        val seeded = InMemoryUserDataStore(UserData(playerSpeed = -2f))
        assertEquals(1.0f, seeded.read().playerSpeed)

        val updated = seeded.update { it.copy(playerSpeed = 9f) }
        assertEquals(1.0f, updated.playerSpeed)
        assertEquals(1.0f, seeded.read().playerSpeed)

        val valid = seeded.update { it.copy(playerSpeed = 1.5f) }
        assertEquals(1.5f, valid.playerSpeed)
        assertEquals(1.5f, seeded.read().playerSpeed)
    }
}
