package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 收藏（issue #29）的持久化契约：
 * - 默认空列表且默认值不写进 JSON（旧数据/旧版本兼容）；
 * - 字段（标题、封面、年份、备注、保存时间）往返不丢；
 * - 按保存时间倒序；同键去重、缺少键的坏条目被忽略；同片不同源各自独立；
 * - 个别条目损坏（形状不对/缺字段）被跳过且不影响其他偏好；整个 JSON 损坏时宽容回退默认，
 *   下一次写入覆盖坏数据恢复可用。
 */
class FavoritePersistenceTest {

    private fun favorite(
        ruleId: String = "https://a.example/api.php/provide/vod",
        vodId: String = "1",
        title: String = "测试影片",
        posterUrl: String? = "https://img.example/1.jpg",
        year: String? = "2024",
        remarks: String? = "更新至10集",
        savedAtMillis: Long = 100L,
    ) = Favorite(
        ruleId = ruleId,
        vodId = vodId,
        title = title,
        posterUrl = posterUrl,
        year = year,
        remarks = remarks,
        savedAtMillis = savedAtMillis,
    )

    @Test
    fun favoritesDefaultToEmptyAndAreOmittedFromStoredJson() = runTest {
        assertEquals(emptyList<Favorite>(), UserData().favorites)
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertTrue(SharedPrefsUserDataStore(prefs).read().favorites.isEmpty())
    }

    @Test
    fun favoritesRoundTripThroughSharedPreferencesAcrossReopen() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)
        val older = favorite(vodId = "1", title = "旧收藏", savedAtMillis = 100L)
        val newer = favorite(
            ruleId = "https://b.example/api.php/provide/vod",
            vodId = "2",
            title = "新收藏",
            posterUrl = null,
            year = null,
            remarks = null,
            savedAtMillis = 300L,
        )

        store.update { it.copy(favorites = listOf(older, newer)) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(listOf(newer, older), reopened.favorites)
        assertEquals(ThemeMode.System, reopened.themeMode)

        // 再更新其他偏好不会丢收藏
        store.update { it.copy(themeMode = ThemeMode.Dark) }
        val afterOtherUpdate = SharedPrefsUserDataStore(prefs).read()
        assertEquals(ThemeMode.Dark, afterOtherUpdate.themeMode)
        assertEquals(listOf(newer, older), afterOtherUpdate.favorites)
    }

    @Test
    fun favoritesAreSortedNewestFirstKeepingStoredOrderOnEqualTimes() = runTest {
        val first = favorite(vodId = "1", savedAtMillis = 100L)
        val tieFirst = favorite(vodId = "2", savedAtMillis = 200L)
        val tieSecond = favorite(vodId = "3", savedAtMillis = 200L)
        val store = InMemoryUserDataStore()

        val saved = store.update { it.copy(favorites = listOf(first, tieFirst, tieSecond)) }

        assertEquals(listOf(tieFirst, tieSecond, first), saved.favorites)
    }

    @Test
    fun duplicateKeysCollapseToTheLastStoredEntry() = runTest {
        val stale = favorite(vodId = "1", title = "旧标题", savedAtMillis = 100L)
        val latest = favorite(vodId = "1", title = "新标题", savedAtMillis = 500L)
        val otherSource = favorite(
            ruleId = "https://b.example/api.php/provide/vod",
            vodId = "1",
            title = "另一源",
            savedAtMillis = 300L,
        )
        val store = InMemoryUserDataStore()

        val saved = store.update { it.copy(favorites = listOf(stale, latest, otherSource)) }

        assertEquals(listOf(latest, otherSource), saved.favorites)
    }

    @Test
    fun sameVodIdOnDifferentSourcesStayIndependent() = runTest {
        val onA = favorite(ruleId = "https://a.example/api.php/provide/vod", savedAtMillis = 100L)
        val onB = favorite(ruleId = "https://b.example/api.php/provide/vod", savedAtMillis = 200L)
        val store = InMemoryUserDataStore()

        val saved = store.update { it.copy(favorites = listOf(onA, onB)) }

        assertEquals(listOf(onB, onA), saved.favorites)
    }

    @Test
    fun favoritesWithBlankKeyFieldsAreIgnored() = runTest {
        val valid = favorite(savedAtMillis = 100L)
        val blankApi = favorite(ruleId = "", vodId = "9", savedAtMillis = 200L)
        val blankVod = favorite(
            ruleId = "https://c.example/api.php/provide/vod",
            vodId = " ",
            savedAtMillis = 300L,
        )
        val store = InMemoryUserDataStore()

        val saved = store.update { it.copy(favorites = listOf(blankApi, valid, blankVod)) }

        assertEquals(listOf(valid), saved.favorites)
    }

    @Test
    fun malformedFavoriteEntriesAreSkippedWhileValidOnesAndOtherDataSurvive() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","favorites":["vod-1",{"vodId":"x"},{"sourceApi":"https://a.example/api.php/provide/vod","vodId":"1","title":"有效","savedAtMillis":50}]}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertEquals(ThemeMode.Dark, data.themeMode)
        assertEquals(
            listOf(favorite(title = "有效", posterUrl = null, year = null, remarks = null, savedAtMillis = 50L)),
            data.favorites,
        )
    }

    @Test
    fun wrongShapeFavoritesFieldReadsAsEmptyWithoutLosingOtherPreferences() = runTest {
        for (raw in listOf("\"oops\"", "42", "{\"a\":1}", "true", "null")) {
            val prefs = FakeSharedPreferences(
                mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to """{"themeMode":"Dark","favorites":$raw}"""),
            )

            val data = SharedPrefsUserDataStore(prefs).read()

            assertEquals("raw=$raw", ThemeMode.Dark, data.themeMode)
            assertTrue("raw=$raw", data.favorites.isEmpty())
        }
    }

    @Test
    fun corruptWholeJsonFallsBackToEmptyFavoritesAndNextUpdateHealsStorage() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to """{"themeMode":"Dark","favorites":[{"vodId":"""),
        )
        val store = SharedPrefsUserDataStore(prefs)

        assertTrue(store.read().favorites.isEmpty())

        val fav = favorite(savedAtMillis = 700L)
        store.update { it.copy(favorites = listOf(fav)) }

        assertEquals(listOf(fav), SharedPrefsUserDataStore(prefs).read().favorites)
    }
}
