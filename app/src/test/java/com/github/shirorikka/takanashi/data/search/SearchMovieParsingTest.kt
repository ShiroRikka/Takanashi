package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索条目字段解析（issue #20）：`vod_id` 数字/字符串统一为字符串、`vod_year`
 * 只接受四位年份、`vod_remarks` 去空白、`vod_pic` 规整（相对源 api origin）、
 * 用共用 [com.github.shirorikka.takanashi.data.detail.parsePlayLines] 统计可播集数，
 * 并把没有任何可播放分集的 0 集条目从结果中过滤（不算源失败）。
 */
class SearchMovieParsingTest {

    private val api = "https://api.source.example/api.php/provide/vod"
    private val source = PlaySource(ruleId = api, name = "测试源", api = api)

    private fun primaryUrl(keyword: String = "x") = "$api?ac=videolist&wd=$keyword&pg=1"
    private fun legacyUrl(keyword: String = "x") = "$api?wd=$keyword"

    private fun playUrl(vararg episodes: Pair<String, String>): String =
        episodes.joinToString("#") { (name, url) -> "$name\$$url" }

    private fun page(vararg items: JsonObject): String = buildJsonObject {
        put("code", 1)
        put("list", JsonArray(items.toList()))
    }.toString()

    private fun movie(
        name: String? = "影片",
        pic: String? = null,
        id: JsonElement? = JsonPrimitive(123),
        year: JsonElement? = null,
        remarks: String? = null,
        playFrom: String? = "m3u8",
        playUrl: String? = null,
    ): JsonObject = buildJsonObject {
        if (name != null) put("vod_name", name)
        if (pic != null) put("vod_pic", pic)
        if (id != null) put("vod_id", id)
        if (year != null) put("vod_year", year)
        if (remarks != null) put("vod_remarks", remarks)
        if (playFrom != null) put("vod_play_from", playFrom)
        if (playUrl != null) put("vod_play_url", playUrl)
    }

    private suspend fun searchSingle(
        vararg items: JsonObject,
    ): Pair<SourceSearchResult, ScriptedSourceApi> {
        val scripted = ScriptedSourceApi(responses = mapOf(primaryUrl() to page(*items)))
        val result = SearchRepository(scripted).search(listOf(source), "x").toList().last().groups.single()
        return result to scripted
    }

    @Test
    fun parsesIdYearRemarksAndEpisodeCountFromEntry() = runTest {
        val numericId = movie(
            name = "凡人修仙传",
            pic = "https://pic.example/fanren.jpg",
            id = JsonPrimitive(28356),
            year = JsonPrimitive("2020"),
            remarks = " 更新至第204集 ",
            playFrom = "feifan\$\$\$ffm3u8",
            playUrl = playUrl("第01集" to "https://a/1.m3u8", "第02集" to "https://a/2.m3u8") +
                "\$\$\$" +
                playUrl(
                    "第01集" to "https://b/1.m3u8",
                    "第02集" to "https://b/2.m3u8",
                    "第03集" to "https://b/3.m3u8",
                ),
        )
        val stringId = movie(
            name = "单集电影",
            id = JsonPrimitive("9001"),
            year = JsonPrimitive("2026"),
            remarks = "   ",
            playUrl = "https://cdn.example/movie.m3u8", // 单条裸地址：视为正片 1 集
        )

        val (group, _) = searchSingle(numericId, stringId)

        assertFalse(group.failed)
        assertEquals(
            listOf(
                SearchMovie(
                    title = "凡人修仙传",
                    posterUrl = "https://pic.example/fanren.jpg",
                    vodId = "28356",
                    year = "2020",
                    remarks = "更新至第204集",
                    episodeCount = 3,
                ),
                SearchMovie(
                    title = "单集电影",
                    posterUrl = null,
                    vodId = "9001",
                    year = "2026",
                    remarks = null,
                    episodeCount = 1,
                ),
            ),
            group.movies,
        )
    }

    @Test
    fun onlyFourDigitYearsAreAccepted() = runTest {
        val (group, _) = searchSingle(
            movie(name = "正常年份", year = JsonPrimitive(" 2020 "), playUrl = "https://cdn/x.m3u8"),
            movie(name = "零年份", year = JsonPrimitive("0"), playUrl = "https://cdn/x.m3u8"),
            movie(name = "空年份", year = JsonPrimitive(""), playUrl = "https://cdn/x.m3u8"),
            movie(name = "两位年份", year = JsonPrimitive("26"), playUrl = "https://cdn/x.m3u8"),
            movie(name = "五位年份", year = JsonPrimitive("20261"), playUrl = "https://cdn/x.m3u8"),
            movie(name = "非数字年份", year = JsonPrimitive("abcd"), playUrl = "https://cdn/x.m3u8"),
            movie(name = "缺年份", playUrl = "https://cdn/x.m3u8"),
        )

        assertEquals(
            listOf("2020", null, null, null, null, null, null),
            group.movies.map { it.year },
        )
    }

    @Test
    fun entriesWithoutVodNameAreSkippedButOtherwiseGoodOnesSurvive() = runTest {
        val (group, _) = searchSingle(
            movie(name = null, playUrl = "https://cdn/1.m3u8"),
            movie(name = "   ", playUrl = "https://cdn/2.m3u8"),
            movie(name = "有片名", playUrl = "https://cdn/3.m3u8"),
        )

        assertEquals(listOf("有片名"), group.movies.map { it.title })
    }

    @Test
    fun nonM3u8PlayPagesCountAsPlayableEpisodes() = runTest {
        // jinyingzy 等源全是 /play/<id> HTML 地址：不能按扩展名判 0 集
        val (group, _) = searchSingle(
            movie(
                name = "金鹰影片",
                playFrom = "jinyingyun",
                playUrl = "全集完结\$https://hd.example.com/play/bW6jL74a",
            ),
        )

        assertEquals(1, group.movies.single().episodeCount)
    }

    @Test
    fun normalizesPosterAgainstSourceApiOriginAndDropsIllegalOnes() = runTest {
        val (group, _) = searchSingle(
            movie(name = "绝对地址", pic = "  https://cdn.example/a.jpg  ", playUrl = "https://cdn/1.m3u8"),
            movie(name = "协议相对", pic = "//cdn.example/b.jpg", playUrl = "https://cdn/2.m3u8"),
            movie(name = "根相对", pic = "/upload/c.jpg", playUrl = "https://cdn/3.m3u8"),
            movie(name = "路径相对", pic = "upload/d.jpg", playUrl = "https://cdn/4.m3u8"),
            movie(name = "脚本协议", pic = "javascript:alert(1)", playUrl = "https://cdn/5.m3u8"),
            movie(name = "纯空白", pic = "   ", playUrl = "https://cdn/6.m3u8"),
            movie(name = "缺失封面", playUrl = "https://cdn/7.m3u8"),
        )

        assertFalse(group.failed)
        assertEquals(
            listOf(
                "https://cdn.example/a.jpg",
                "https://cdn.example/b.jpg",
                "https://api.source.example/upload/c.jpg",
                "https://api.source.example/upload/d.jpg",
                null,
                null,
                null,
            ),
            group.movies.map { it.posterUrl },
        )
    }

    @Test
    fun relativePosterInLegacyFallbackAlsoUsesSourceApiOrigin() = runTest {
        val scripted = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to """{"code":1,"list":[]}""",
                legacyUrl() to page(
                    movie(name = "旧契约影片", pic = "/upload/legacy.jpg", playUrl = "https://cdn/1.m3u8"),
                ),
            ),
        )

        val group = SearchRepository(scripted).search(listOf(source), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertEquals("https://api.source.example/upload/legacy.jpg", group.movies.single().posterUrl)
    }

    @Test
    fun entriesWithZeroPlayableEpisodesAreFilteredOutWithoutMarkingSourceFailed() = runTest {
        val (group, scripted) = searchSingle(
            movie(name = "可播影片", playUrl = playUrl("第01集" to "https://cdn/1.m3u8")),
            movie(name = "缺播放地址"),
            movie(name = "空播放地址", playUrl = "   "),
            movie(name = "无有效集", playFrom = "m3u8", playUrl = "坏段#也坏段"),
            movie(name = "集地址为空", playUrl = "第01集\$"),
        )

        assertFalse(group.failed)
        assertEquals(listOf("可播影片"), group.movies.map { it.title })
        // 主契约已返回非空 list（只是条目被过滤）：成功空结果，不回退旧契约
        assertEquals(listOf(primaryUrl()), scripted.fetchedUrls)
    }

    @Test
    fun sourceReturningOnlyZeroEpisodeEntriesIsSuccessWithEmptyList() = runTest {
        val scripted = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to page(
                    movie(name = "零集影片一"),
                    movie(name = "零集影片二", playUrl = "坏段#也坏段"),
                ),
            ),
        )

        val group = SearchRepository(scripted).search(listOf(source), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertTrue(group.movies.isEmpty())
        assertEquals(listOf(primaryUrl()), scripted.fetchedUrls)
    }

    @Test
    fun legacyFallbackWithOnlyZeroEpisodeEntriesIsStillSuccessEmpty() = runTest {
        val scripted = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to """{"code":1,"list":[]}""",
                legacyUrl() to page(movie(name = "旧契约零集影片")),
            ),
        )

        val group = SearchRepository(scripted).search(listOf(source), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertTrue(group.movies.isEmpty())
        assertEquals(listOf(primaryUrl(), legacyUrl()), scripted.fetchedUrls)
    }

    @Test
    fun missingPlayUrlFieldsParseToNullEpisodesSoEntryIsFiltered() = runTest {
        val (group, _) = searchSingle(movie(name = "无字段影片", id = null))

        assertTrue(group.movies.isEmpty())
        assertFalse(group.failed)
    }

    @Test
    fun entryWithOnlySharePageLinesIsKeptAsUnplayable() = runTest {
        val (group, _) = searchSingle(
            movie(
                name = "仅云播影片",
                playFrom = "feifan",
                playUrl = "第01集\$https://vip.example/share/abc",
            ),
        )

        val parsed = group.movies.single()
        assertEquals("仅云播影片", parsed.title)
        assertFalse(parsed.hasPlayableLines)
        assertEquals(0, parsed.episodeCount)
    }

    @Test
    fun mixedLineWithAnyShareEpisodeIsExcludedFromPlayableEpisodeCount() = runTest {
        val (group, _) = searchSingle(
            movie(
                name = "混合线路影片",
                playFrom = "线路甲\$\$\$线路乙",
                playUrl = "第01集\$https://vip.example/play/1#第02集\$https://vip.example/share/2" +
                    "\$\$\$" +
                    "正片\$https://cdn.example/x.m3u8",
            ),
        )

        val parsed = group.movies.single()
        assertTrue(parsed.hasPlayableLines)
        assertEquals(1, parsed.episodeCount)
    }
}
