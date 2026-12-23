package com.github.shirorikka.takanashi.data.user

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放记录（issue #34）在 [UserDataStore] 中的持久化与清洗：
 * - 唯一键（源 api + vodId）：单影片只保留一条记录，写入新记录替换旧记录；
 * - 记录随其他用户偏好一起读写、互不覆盖，重启（重新打开存储）后仍在；
 * - 默认空列表不写进 JSON（兼容旧数据与既有精确 JSON 断言）；
 * - 旧版本 JSON 首次读取时一次性清空旧播放记录并写入当前版本标记，收藏/搜索历史/设置保留，
 *   之后新保存的播放记录正常持久化且重启后仍在；
 * - 损坏 JSON / 非法字段值宽容回退默认；缺键/负值/重复键/超量记录被清洗。
 */
class PlayRecordPersistenceTest {

    private fun record(
        ruleId: String = "https://api.example.com",
        vodId: String = "vod-1",
        title: String = "影片A",
        lineIndex: Int = 0,
        lineName: String = "线路1",
        episodeIndex: Int = 0,
        episodeName: String = "第01集",
        positionMs: Long = 120_000L,
        durationMs: Long = 3_600_000L,
        completed: Boolean = false,
        updatedAtMillis: Long = 100L,
    ) = PlayRecord(
        ruleId = ruleId,
        vodId = vodId,
        title = title,
        posterUrl = "https://img.example.com/$vodId.jpg",
        year = "2024",
        remarks = "更新至10集",
        lineIndex = lineIndex,
        lineName = lineName,
        episodeIndex = episodeIndex,
        episodeName = episodeName,
        positionMs = positionMs,
        durationMs = durationMs,
        completed = completed,
        updatedAtMillis = updatedAtMillis,
    )

    // ---- 存取与唯一键 ----

    @Test
    fun playRecordRoundTripsThroughSharedPrefsAcrossRestart() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)
        val saved = record(
            ruleId = "https://api.example.com",
            vodId = "vod-42",
            title = "三体",
            lineIndex = 1,
            lineName = "线路2",
            episodeIndex = 3,
            episodeName = "第04集",
            positionMs = 654_321L,
            durationMs = 2_700_000L,
            completed = false,
            updatedAtMillis = 1_700_000_000_000L,
        )

        store.update { it.copy(playRecords = listOf(saved)) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(listOf(saved), reopened.playRecords)
    }

    @Test
    fun inMemoryStoreRoundTripsPlayRecords() = runTest {
        val store = InMemoryUserDataStore()
        val saved = record(completed = true, positionMs = 3_600_000L)

        store.update { it.copy(playRecords = listOf(saved)) }

        assertEquals(listOf(saved), store.read().playRecords)
    }

    @Test
    fun updatingSameMovieReplacesItsRecordAndKeepsOthers() = runTest {
        val store = InMemoryUserDataStore()
        val movieA = record(ruleId = "api-a", vodId = "1", title = "A", updatedAtMillis = 10L)
        val movieB = record(ruleId = "api-b", vodId = "1", title = "B", updatedAtMillis = 20L)
        store.update { it.copy(playRecords = PlayProgress.withRecord(it.playRecords, movieA)) }
        store.update { it.copy(playRecords = PlayProgress.withRecord(it.playRecords, movieB)) }

        val aUpdated = record(
            ruleId = "api-a",
            vodId = "1",
            title = "A",
            episodeIndex = 2,
            episodeName = "第03集",
            positionMs = 30_000L,
            updatedAtMillis = 30L,
        )
        store.update { it.copy(playRecords = PlayProgress.withRecord(it.playRecords, aUpdated)) }

        val records = store.read().playRecords
        assertEquals(2, records.size)
        assertEquals(aUpdated, PlayProgress.findRecord(records, "api-a", "1"))
        assertEquals(movieB, PlayProgress.findRecord(records, "api-b", "1"))
    }

    @Test
    fun sameVodIdOnDifferentSourcesAreDistinctRecords() = runTest {
        val store = InMemoryUserDataStore()
        val fromA = record(ruleId = "api-a", vodId = "1", updatedAtMillis = 1L)
        val fromB = record(ruleId = "api-b", vodId = "1", updatedAtMillis = 2L)
        val sameSourceOtherVod = record(ruleId = "api-a", vodId = "2", updatedAtMillis = 3L)

        store.update { it.copy(playRecords = listOf(fromA, fromB, sameSourceOtherVod)) }

        val records = store.read().playRecords
        assertEquals(3, records.size)
        assertEquals(fromA, PlayProgress.findRecord(records, "api-a", "1"))
        assertEquals(fromB, PlayProgress.findRecord(records, "api-b", "1"))
        assertEquals(sameSourceOtherVod, PlayProgress.findRecord(records, "api-a", "2"))
    }

    @Test
    fun playRecordsArePersistedAlongsideOtherPreferencesWithoutOverwriting() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)
        val saved = record()

        store.update { it.copy(themeMode = ThemeMode.Dark) }
        store.update { it.copy(playerSpeed = 1.5f, autoNextEpisode = false) }
        store.update { it.copy(themeMode = ThemeMode.Light) }
        store.update { it.copy(playRecords = listOf(saved)) }

        val reopened = SharedPrefsUserDataStore(prefs).read()
        assertEquals(listOf(saved), reopened.playRecords)
        assertEquals(ThemeMode.Light, reopened.themeMode)
        assertEquals(1.5f, reopened.playerSpeed)
        assertFalse(reopened.autoNextEpisode)

        // 后续其他偏好更新不会把播放记录覆盖回空
        store.update { it.copy(autoNextEpisode = true, themeMode = ThemeMode.Dark) }
        assertEquals(listOf(saved), SharedPrefsUserDataStore(prefs).read().playRecords)
    }

    @Test
    fun defaultEmptyRecordsAreOmittedFromJsonForBackwardCompatibility() = runTest {
        val prefs = FakeSharedPreferences()
        val store = SharedPrefsUserDataStore(prefs)

        store.update { it.copy(themeMode = ThemeMode.Dark) }

        assertEquals(
            """{"themeMode":"Dark","userDataVersion":1}""",
            prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null),
        )
        assertTrue(SharedPrefsUserDataStore(prefs).read().playRecords.isEmpty())
    }

    @Test
    fun legacyJsonWithoutPlayRecordsReadsEmptyListAndKeepsOtherFields() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Light","playerSpeed":1.5,"exactMatchEnabled":false,"autoNextEpisode":false}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertTrue(data.playRecords.isEmpty())
        assertEquals(ThemeMode.Light, data.themeMode)
        assertEquals(1.5f, data.playerSpeed)
        assertFalse(data.exactMatchEnabled)
        assertFalse(data.autoNextEpisode)
    }

    @Test
    fun legacyJsonWithoutVersionMarkerClearsPlayRecordsButKeepsFavoritesHistoryAndSettings() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","playerSpeed":1.5,"exactMatchEnabled":false,"autoNextEpisode":false,"adFilterEnabled":false,"favorites":[{"sourceApi":"api-a","vodId":"1","title":"收藏影片","year":"2024","savedAtMillis":100}],"searchHistory":[{"keyword":"凡人修仙传","searchedAtMillis":200}],"playRecords":[{"sourceApi":"api-a","vodId":"1","title":"旧记录","lineIndex":1,"lineName":"线路2","episodeIndex":2,"episodeName":"第03集","positionMs":120000,"durationMs":3600000,"completed":false,"updatedAtMillis":300}]}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertTrue(data.playRecords.isEmpty())
        assertEquals(ThemeMode.Dark, data.themeMode)
        assertEquals(1.5f, data.playerSpeed)
        assertFalse(data.exactMatchEnabled)
        assertFalse(data.autoNextEpisode)
        assertFalse(data.adFilterEnabled)
        assertEquals(
            listOf(Favorite(ruleId = "api-a", vodId = "1", title = "收藏影片", year = "2024", savedAtMillis = 100L)),
            data.favorites,
        )
        assertEquals(listOf(SearchHistoryEntry("凡人修仙传", 200L)), data.searchHistory)
    }

    @Test
    fun legacyDataIsClearedOnceAndLaterPlayRecordsSurviveRepeatedReopening() = runTest {
        val legacyJson =
            """{"themeMode":"Dark","favorites":[{"sourceApi":"api-a","vodId":"1","title":"收藏影片","savedAtMillis":100}],"searchHistory":[{"keyword":"凡人修仙传","searchedAtMillis":200}],"playRecords":[{"sourceApi":"api-a","vodId":"1","title":"旧记录","positionMs":120000,"updatedAtMillis":300}]}"""
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to legacyJson),
        )

        val migrated = SharedPrefsUserDataStore(prefs).read()

        assertTrue(migrated.playRecords.isEmpty())
        assertEquals(CURRENT_USER_DATA_VERSION, migrated.userDataVersion)
        val rawAfterMigration = prefs.getString(SharedPrefsUserDataStore.KEY_USER_DATA, null)
        assertTrue(
            "raw=$rawAfterMigration",
            rawAfterMigration != null &&
                rawAfterMigration.contains("\"userDataVersion\":$CURRENT_USER_DATA_VERSION") &&
                !rawAfterMigration.contains("playRecords"),
        )

        // 任意一次更新写回的数据都携带新版本标记，其他数据保留
        val store = SharedPrefsUserDataStore(prefs)
        val afterUnrelatedUpdate = store.update { it.copy(themeMode = ThemeMode.Light) }
        assertEquals(CURRENT_USER_DATA_VERSION, afterUnrelatedUpdate.userDataVersion)
        assertEquals(ThemeMode.Light, afterUnrelatedUpdate.themeMode)
        assertEquals(1, afterUnrelatedUpdate.favorites.size)
        assertEquals(1, afterUnrelatedUpdate.searchHistory.size)

        val fresh = record(ruleId = "api-a", vodId = "2", title = "新记录", updatedAtMillis = 400L)
        store.update { it.copy(playRecords = listOf(fresh)) }

        val firstReopen = SharedPrefsUserDataStore(prefs)
        assertEquals(listOf(fresh), firstReopen.read().playRecords)
        val secondReopen = SharedPrefsUserDataStore(prefs)
        assertEquals(listOf(fresh), secondReopen.read().playRecords)
        assertEquals(CURRENT_USER_DATA_VERSION, secondReopen.read().userDataVersion)
    }

    @Test
    fun updateOnLegacyJsonDropsOldRecordsReplacesWithNewRecordAndPreservesOtherData() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"themeMode":"Dark","favorites":[{"sourceApi":"api-a","vodId":"1","title":"收藏影片","savedAtMillis":100}],"searchHistory":[{"keyword":"凡人修仙传","searchedAtMillis":200}],"playRecords":[{"sourceApi":"api-a","vodId":"1","title":"旧记录","positionMs":120000,"updatedAtMillis":300}]}""",
            ),
        )
        val store = SharedPrefsUserDataStore(prefs)
        val fresh = record(ruleId = "api-b", vodId = "2", title = "新记录", updatedAtMillis = 400L)

        val updated = store.update {
            it.copy(playRecords = PlayProgress.withRecord(it.playRecords, fresh))
        }

        assertEquals(listOf(fresh), updated.playRecords)
        assertEquals(ThemeMode.Dark, updated.themeMode)
        assertEquals(1, updated.favorites.size)
        assertEquals(1, updated.searchHistory.size)
        assertEquals(CURRENT_USER_DATA_VERSION, updated.userDataVersion)
        assertEquals(listOf(fresh), SharedPrefsUserDataStore(prefs).read().playRecords)
        assertEquals(CURRENT_USER_DATA_VERSION, SharedPrefsUserDataStore(prefs).read().userDataVersion)
    }

    // ---- 损坏/非法数据回退 ----

    @Test
    fun malformedJsonFallsBackToDefaultsWithNoRecords() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(SharedPrefsUserDataStore.KEY_USER_DATA to """{"playRecords":[{"sourceApi":"a"""),
        )

        assertEquals(UserData(), SharedPrefsUserDataStore(prefs).read())
    }

    @Test
    fun wrongRecordShapeFallsBackToDefaultsWithoutCrashing() = runTest {
        for (rawRecords in listOf("""["oops"]""", """[{"sourceApi":42}]""", """{}""", """"text"""")) {
            val prefs = FakeSharedPreferences(
                mapOf(
                    SharedPrefsUserDataStore.KEY_USER_DATA to
                        """{"themeMode":"Dark","playRecords":$rawRecords}""",
                ),
            )

            assertEquals("rawRecords=$rawRecords", UserData(), SharedPrefsUserDataStore(prefs).read())
        }
    }

    @Test
    fun nullPlayRecordsCoercesToEmptyListWhileOtherFieldsSurvive() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"userDataVersion":$CURRENT_USER_DATA_VERSION,"themeMode":"Dark","playRecords":null}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertTrue(data.playRecords.isEmpty())
        assertEquals(ThemeMode.Dark, data.themeMode)
    }

    @Test
    fun missingRecordFieldsUseDefaultsAndUnknownFutureFieldsAreIgnored() = runTest {
        val prefs = FakeSharedPreferences(
            mapOf(
                SharedPrefsUserDataStore.KEY_USER_DATA to
                    """{"userDataVersion":$CURRENT_USER_DATA_VERSION,"playRecords":[{"sourceApi":"api-a","vodId":"1","positionMs":5000,"futureField":true}]}""",
            ),
        )

        val data = SharedPrefsUserDataStore(prefs).read()

        assertEquals(1, data.playRecords.size)
        val saved = data.playRecords.single()
        assertEquals("api-a", saved.ruleId)
        assertEquals("1", saved.vodId)
        assertEquals(5_000L, saved.positionMs)
        assertEquals(0L, saved.durationMs)
        assertEquals(0, saved.episodeIndex)
        assertEquals("", saved.episodeName)
        assertFalse(saved.completed)
    }

    // ---- 清洗 ----

    @Test
    fun recordsWithBlankKeysAreDropped() {
        val valid = record(ruleId = "api-a", vodId = "1")
        val data = UserData(
            playRecords = listOf(
                record(ruleId = "", vodId = "1"),
                record(ruleId = "  ", vodId = "2"),
                record(ruleId = "api-a", vodId = ""),
                record(ruleId = "api-b", vodId = "   "),
                valid,
            ),
        ).sanitized()

        assertEquals(listOf(valid), data.playRecords)
    }

    @Test
    fun duplicateKeysAreDeduplicatedKeepingNewestUpdatedAt() {
        val older = record(ruleId = "api-a", vodId = "1", positionMs = 10_000L, updatedAtMillis = 100L)
        val newer = record(ruleId = "api-a", vodId = "1", positionMs = 20_000L, updatedAtMillis = 200L)
        val other = record(ruleId = "api-b", vodId = "1", updatedAtMillis = 150L)

        val sanitized = UserData(playRecords = listOf(older, other, newer)).sanitized()

        // 去重保留更新时间较新的一条，并保持该唯一键首次出现的位置
        assertEquals(listOf(newer, other), sanitized.playRecords)
        assertEquals(newer, PlayProgress.findRecord(sanitized.playRecords, "api-a", "1"))
    }

    @Test
    fun negativeValuesAreClampedWhenSanitizingRecords() {
        val dirty = record(
            ruleId = "  api-a  ",
            vodId = " vod-1 ",
            lineIndex = -1,
            episodeIndex = -3,
            positionMs = -500L,
            durationMs = -1L,
            updatedAtMillis = -20L,
        )

        val saved = UserData(playRecords = listOf(dirty)).sanitized().playRecords.single()

        assertEquals("api-a", saved.ruleId)
        assertEquals("vod-1", saved.vodId)
        assertEquals(0, saved.lineIndex)
        assertEquals(0, saved.episodeIndex)
        assertEquals(0L, saved.positionMs)
        assertEquals(0L, saved.durationMs)
        assertEquals(0L, saved.updatedAtMillis)
    }

    @Test
    fun positionBeyondDurationIsClampedWhenSanitizingRecords() {
        val dirty = record(positionMs = 9_999_999L, durationMs = 100_000L)

        val saved = UserData(playRecords = listOf(dirty)).sanitized().playRecords.single()

        assertEquals(100_000L, saved.positionMs)
        assertEquals(100_000L, saved.durationMs)
    }

    @Test
    fun recordLimitKeepsMostRecentlyUpdatedRecords() {
        val many = (1..(MAX_PLAY_RECORDS + 5)).map { index ->
            record(vodId = "vod-$index", updatedAtMillis = index.toLong())
        }

        val sanitized = UserData(playRecords = many).sanitized().playRecords

        assertEquals(MAX_PLAY_RECORDS, sanitized.size)
        // 最旧的 5 条被丢弃，最新的保留
        assertEquals((6..(MAX_PLAY_RECORDS + 5)).map { "vod-$it" }.toSet(), sanitized.map { it.vodId }.toSet())
        assertEquals(1, sanitized.count { it.vodId == "vod-${MAX_PLAY_RECORDS + 5}" })
    }

    @Test
    fun sanitizedUserDataIsStableAcrossRepeatedSanitization() {
        val once = UserData(
            themeMode = ThemeMode.Dark,
            playRecords = listOf(record(positionMs = 50_000L, updatedAtMillis = 5L)),
        ).sanitized()

        assertEquals(once, once.sanitized())
    }
}
