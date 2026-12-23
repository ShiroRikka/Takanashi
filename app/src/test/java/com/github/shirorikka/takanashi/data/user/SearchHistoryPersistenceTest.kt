package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索历史持久化契约（issue #28）：
 * - 默认空历史不写入 JSON，旧 JSON 缺字段读为空；
 * - 记录/移除/清空落盘后重启可恢复（清空后不恢复）；条目保留关键词与时间戳；
 * - 与其他用户数据字段互不覆盖；
 * - 空白/重复/超限历史在读写时被清洗；损坏的 JSON/字段类型宽容回退默认值不崩溃。
 */
class SearchHistoryPersistenceTest {

    private val entries = listOf(
        SearchHistoryEntry("凡人修仙传", 1_700_000_002_000L),
        SearchHistoryEntry("ABC", 1_700_000_001_000L),
        SearchHistoryEntry("剧集 二", 1_700_000_000_000L),
    )

    @Test
    fun defaultEmptyHistoryIsOmittedFromStoredJson() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertEquals(emptyList<SearchHistoryEntry>(), SharedPrefsUserDataStore(prefs).read().searchHistory)
    }

    @Test
    fun historyRoundTripsThroughSharedPreferencesAcrossRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(searchHistory = entries) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertTrue("raw=$raw", raw != null && raw.contains("\"searchHistory\""))
        assertEquals(entries, bindStore(prefs).read().searchHistory)
    }

    @Test
    fun clearingPersistsEmptyHistoryAndStaysClearedAfterRestart() = runTest {
        val prefs = FakeSharedPreferences()
        SharedPrefsUserDataStore(prefs).update { it.copy(searchHistory = entries) }
        assertEquals(entries, bindStore(prefs).read().searchHistory)

        SharedPrefsUserDataStore(prefs).update { it.copy(searchHistory = emptyList()) }

        val raw = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertEquals("""{"themeMode":"System","userDataVersion":1}""", raw)
        assertEquals(emptyList<SearchHistoryEntry>(), bindStore(prefs).read().searchHistory)
    }

    @Test
    fun historyIsPersistedAlongsideOtherPreferencesWithoutClobbering() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 1.5f) }
        store.update { it.copy(exactMatchEnabled = false) }
        store.update { it.copy(enabledBySourceApi = mapOf("https://a.example/api" to false)) }
        store.update { it.copy(autoNextEpisode = false) }
        store.update { it.copy(searchHistory = entries) }

        val reopened = bindStore(prefs).read()
        assertEquals(ThemeMode.Dark, reopened.themeMode)
        assertEquals(1.5f, reopened.playerSpeed)
        assertFalse(reopened.exactMatchEnabled)
        assertEquals(mapOf("https://a.example/api" to false), reopened.enabledBySourceApi)
        assertFalse(reopened.autoNextEpisode)
        assertEquals(entries, reopened.searchHistory)

        // 其他偏好后续更新不会把搜索历史覆盖回空
        store.update { it.copy(playerSpeed = 0.75f) }
        assertEquals(entries, bindStore(prefs).read().searchHistory)

        // 搜索历史后续更新不会清掉其他偏好
        store.update { it.copy(searchHistory = entries.take(1)) }
        val afterHistoryUpdate = bindStore(prefs).read()
        assertEquals(ThemeMode.Dark, afterHistoryUpdate.themeMode)
        assertFalse(afterHistoryUpdate.exactMatchEnabled)
        assertEquals(entries.take(1), afterHistoryUpdate.searchHistory)
    }

    @Test
    fun legacyJsonWithoutHistoryFieldReadsEmptyHistory() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Light","playerSpeed":1.5,"exactMatchEnabled":false}""",
            ),
        )

        val data = bindStore(prefs).read()

        assertEquals(emptyList<SearchHistoryEntry>(), data.searchHistory)
        assertEquals(ThemeMode.Light, data.themeMode)
        assertEquals(1.5f, data.playerSpeed)
    }

    @Test
    fun nullHistoryCoercesToDefaultWhileWrongTypeFallsBackToDefaults() = runTest {
        val nullPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","searchHistory":null}""",
            ),
        )
        val nullData = bindStore(nullPrefs).read()
        assertEquals(ThemeMode.Dark, nullData.themeMode)
        assertEquals(emptyList<SearchHistoryEntry>(), nullData.searchHistory)

        for (invalid in listOf("\"yes\"", "1", "{}", """[{"keyword":"ok"},"bad"]""", "[1]")) {
            val prefs = FakeSharedPreferences(
                mapOf(
                    SharedPrefsUserDataStore.KEY_USER_DATA to
                        """{"themeMode":"Dark","searchHistory":$invalid}""",
                ),
            )
            assertEquals("invalid=$invalid", UserData(), bindStore(prefs).read())
        }
    }

    @Test
    fun dirtyHistoryIsSanitizedOnWriteAndRead() = runTest {
        val dirty = listOf(
            SearchHistoryEntry("  ", 1L),
            SearchHistoryEntry(" ABC ", 2L),
            SearchHistoryEntry("abc", 3L),
            SearchHistoryEntry("其他影片", 4L),
        ) + (1..25).map { SearchHistoryEntry("条目$it", 10L + it) }
        val expected = sanitizeSearchHistory(dirty)

        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)
        store.update { it.copy(searchHistory = dirty) }

        assertEquals(20, expected.size)
        assertEquals(expected, store.read().searchHistory)
        assertEquals(expected, bindStore(prefs).read().searchHistory)

        // 绕过写入清洗直接写入脏数据，读取时仍被清洗
        val rawPrefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"searchHistory":[{"keyword":"  "},{"keyword":" 影片 ","searchedAtMillis":5},{"keyword":"影片"},{"keyword":"b","searchedAtMillis":7}]}""",
            ),
        )
        assertEquals(
            listOf(
                SearchHistoryEntry("影片", 5L),
                SearchHistoryEntry("b", 7L),
            ),
            bindStore(rawPrefs).read().searchHistory,
        )
    }

    @Test
    fun missingKeywordFieldFallsBackToDefaultUserData() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","searchHistory":[{"searchedAtMillis":1}]}""",
            ),
        )

        assertEquals(UserData(), bindStore(prefs).read())
    }

    @Test
    fun inMemoryStoreRoundTripsAndSanitizesHistory() = runTest {
        val store = InMemoryUserDataStore()

        store.update { it.copy(searchHistory = listOf(SearchHistoryEntry(" a "), SearchHistoryEntry("A"), SearchHistoryEntry("b"))) }

        assertEquals(
            listOf(SearchHistoryEntry("a"), SearchHistoryEntry("b")),
            store.read().searchHistory,
        )
        store.update { it.copy(searchHistory = emptyList()) }
        assertEquals(emptyList<SearchHistoryEntry>(), store.read().searchHistory)
    }

    private fun bindStore(prefs: FakeSharedPreferences): SharedPrefsUserDataStore =
        SharedPrefsUserDataStore(prefs)
}
