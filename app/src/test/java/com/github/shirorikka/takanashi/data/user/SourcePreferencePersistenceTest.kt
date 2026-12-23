package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放源启用状态与排序偏好（issue #27）的持久化契约：
 * - 默认空偏好不写进 JSON（旧数据/旧版本兼容）；
 * - 禁用源与源顺序跨重启保留，且与其他用户偏好互不覆盖；
 * - 旧 JSON 缺字段时读为默认（全部启用、配置顺序）；null 回退默认，类型损坏按整份数据损坏宽容回退。
 */
class SourcePreferencePersistenceTest {

    @Test
    fun sourcePreferencesDefaultToEmptyAndAreOmittedFromStoredJson() = runTest {
        val defaults = UserData()
        assertTrue(defaults.enabledBySourceApi.isEmpty())
        assertTrue(defaults.sourceOrder.isEmpty())

        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)
        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
    }

    @Test
    fun disabledSourceAndSourceOrderSurviveRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update {
            it.copy(
                enabledBySourceApi = mapOf("https://b.example/api" to false),
                sourceOrder = listOf("https://c.example/api", "https://a.example/api"),
            )
        }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertNotNull(raw)
        assertTrue("raw=$raw", raw!!.contains("\"enabledBySourceApi\":{\"https://b.example/api\":false}"))
        assertTrue(
            "raw=$raw",
            raw.contains("\"sourceOrder\":[\"https://c.example/api\",\"https://a.example/api\"]"),
        )

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(mapOf("https://b.example/api" to false), reopened.enabledBySourceApi)
        assertEquals(listOf("https://c.example/api", "https://a.example/api"), reopened.sourceOrder)
    }

    @Test
    fun sourcePreferencesArePersistedAlongsideOtherPreferences() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 1.5f) }
        store.update { it.copy(exactMatchEnabled = false) }
        store.update {
            it.copy(
                enabledBySourceApi = mapOf("https://a.example/api" to false),
                sourceOrder = listOf("https://b.example/api", "https://a.example/api"),
            )
        }
        // 其他偏好的后续更新不会覆盖源偏好
        store.update { it.copy(themeMode = ThemeMode.Light) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(ThemeMode.Light, reopened.themeMode)
        assertEquals(1.5f, reopened.playerSpeed)
        assertEquals(false, reopened.exactMatchEnabled)
        assertEquals(mapOf("https://a.example/api" to false), reopened.enabledBySourceApi)
        assertEquals(listOf("https://b.example/api", "https://a.example/api"), reopened.sourceOrder)
    }

    @Test
    fun legacyJsonWithoutSourcePreferencesReadsDefaults() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to """{"themeMode":"Light"}"""),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertEquals(ThemeMode.Light, data.themeMode)
        assertTrue(data.enabledBySourceApi.isEmpty())
        assertTrue(data.sourceOrder.isEmpty())
    }

    @Test
    fun nullSourcePreferencesCoerceToDefaultWhileWrongTypesFallBackToDefaults() = runTest {
        val nullPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","enabledBySourceApi":null,"sourceOrder":null}""",
            ),
        )
        val nullData = SharedPrefsUserDataStore(nullPrefs).read()
        assertEquals(ThemeMode.Dark, nullData.themeMode)
        assertTrue(nullData.enabledBySourceApi.isEmpty())
        assertTrue(nullData.sourceOrder.isEmpty())

        val corruptValues = listOf(
            """{"themeMode":"Dark","enabledBySourceApi":[]}""",
            """{"themeMode":"Dark","enabledBySourceApi":{"a":"yes"}}""",
            """{"themeMode":"Dark","sourceOrder":"a,b"}""",
            """{"themeMode":"Dark","sourceOrder":[1,2]}""",
        )
        for (raw in corruptValues) {
            val prefs = FakeSharedPreferences(
                mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to raw),
            )
            assertEquals("raw=$raw", UserData(), SharedPrefsUserDataStore(prefs).read())
        }
    }

    @Test
    fun malformedJsonFallsBackToDefaultsAndNextUpdateHealsStorage() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to "{broken"),
        )
        val store = SharedPrefsUserDataStore(prefs)

        val read = store.read()
        assertTrue(read.enabledBySourceApi.isEmpty())
        assertTrue(read.sourceOrder.isEmpty())

        store.update {
            it.copy(
                enabledBySourceApi = mapOf("https://a.example/api" to false),
                sourceOrder = listOf("https://a.example/api"),
            )
        }
        val healed = SharedPrefsUserDataStore(prefs).read()
        assertEquals(mapOf("https://a.example/api" to false), healed.enabledBySourceApi)
        assertEquals(listOf("https://a.example/api"), healed.sourceOrder)
    }

    @Test
    fun sanitizedRemovesBlankKeysAndDuplicateOrBlankOrderEntries() {
        val dirty = UserData(
            enabledBySourceApi = mapOf("" to false, "  " to false, "https://a.example/api" to false),
            sourceOrder = listOf("", "https://a.example/api", "https://b.example/api", "https://a.example/api"),
        )

        val clean = dirty.sanitized()

        assertEquals(mapOf("https://a.example/api" to false), clean.enabledBySourceApi)
        assertEquals(listOf("https://a.example/api", "https://b.example/api"), clean.sourceOrder)
        // 已规范的数据不再变化
        assertEquals(clean, clean.sanitized())
    }

    @Test
    fun inMemoryStoreKeepsSourcePreferencesAcrossUpdates() = runTest {
        val store = InMemoryUserDataStore(
            UserData(
                enabledBySourceApi = mapOf("https://a.example/api" to false),
                sourceOrder = listOf("https://b.example/api", "https://a.example/api"),
            ),
        )

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        val reopened = store.read()
        assertEquals(mapOf("https://a.example/api" to false), reopened.enabledBySourceApi)
        assertEquals(listOf("https://b.example/api", "https://a.example/api"), reopened.sourceOrder)
        assertNull(reopened.enabledBySourceApi["https://unknown.example/api"])
    }
}
