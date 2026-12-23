package com.github.shirorikka.takanashi.data

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailFetchException
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.search.SearchRepository
import com.github.shirorikka.takanashi.data.search.SourceParseException
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 合成脱敏 CMS 脏响应夹具回归（仅 *.example.test 域名、全 UTF-8 文本）。 */
class CmsDirtyFixtureRegressionTest {

    private val api = "https://fixture.example.test/api.php/provide/vod"
    private val source = PlaySource(ruleId = "fixture", name = "夹具源", api = api)

    private fun fixture(name: String): String =
        requireNotNull(javaClass.classLoader?.getResource("cms/$name")) { "missing fixture $name" }
            .readText(Charsets.UTF_8)

    @Test
    fun searchFixturesMatchExpectedOutcomes() {
        val repo = SearchRepository(ScriptedSourceApi(emptyMap()))

        val normal = repo.parseMovies(fixture("search-normal.json"), api)
        assertEquals(1, normal.size)
        assertEquals("演示影片", normal.single().title)
        assertEquals("2026", normal.single().year)
        // 线路甲含 /share/ 集 → 整条无法播放；只有线路乙 1 集可播放
        assertEquals(1, normal.single().episodeCount)
        assertTrue(normal.single().hasPlayableLines)
        assertEquals("https://img.example.test/a.jpg", normal.single().posterUrl)

        val bigId = repo.parseMovies(fixture("search-big-id.json"), api)
        assertEquals("9007199254740993", bigId.single().vodId)

        assertTrue(repo.parseMovies(fixture("search-zero-episodes.json"), api).isEmpty())

        val mixed = repo.parseMovies(fixture("search-mixed-separators.json"), api).single()
        assertEquals("混合  名称", mixed.title)
        assertEquals("https://fixture.example.test/upload/p.jpg", mixed.posterUrl)
        assertEquals(2, mixed.episodeCount)

        val failures = listOf("search-html.json", "search-list-not-array.json")
        failures.forEach { name ->
            val thrown = runCatching { repo.parseMovies(fixture(name), api) }.exceptionOrNull()
            assertTrue("$name expected SourceParseException but was $thrown", thrown is SourceParseException)
        }
    }

    @Test
    fun detailFixturesMatchExpectedOutcomes() = runBlocking {
        val expectedId = "42"

        val normalData = fixture("detail-normal.json")
        val normalRepo = DetailRepository(
            ScriptedSourceApi(mapOf("$api?ac=videolist&ids=$expectedId" to normalData)),
        )
        val detail = normalRepo.fetchDetail(source, expectedId)
        assertEquals("演示影片", detail.title)
        assertTrue(detail.playable)
        assertEquals(2, detail.lines.size)
        assertEquals("线路甲", detail.lines[0].displayName)
        assertEquals("https://a.example.test/share/1", detail.lines[0].episodes.single().url)
        assertEquals("简介\n第二行", detail.synopsis?.replace("  ", " "))
        assertEquals("导演甲,导演乙", detail.director)
        assertEquals("演员甲 / 演员乙、演员丙", detail.actor)
        assertEquals("中国大陆，香港", detail.area)
        assertEquals("国语", detail.language)
        assertEquals("2024-01-01(中国大陆)", detail.pubdate)

        // id 不匹配：主请求与回退均校验失败 → DetailFetchException
        val mismatchData = fixture("detail-id-mismatch.json")
        val mismatchRepo = DetailRepository(
            ScriptedSourceApi(
                mapOf(
                    "$api?ac=videolist&ids=$expectedId" to mismatchData,
                    "$api?ac=detail&ids=$expectedId" to mismatchData,
                ),
            ),
        )
        val mismatch = runCatching { mismatchRepo.fetchDetail(source, expectedId) }.exceptionOrNull()
        assertTrue(mismatch is DetailFetchException)

        // 全不可播：详情成功但 playable=false、0 线路
        val unplayableData = fixture("detail-all-unplayable.json")
        val unplayableRepo = DetailRepository(
            ScriptedSourceApi(mapOf("$api?ac=videolist&ids=$expectedId" to unplayableData)),
        )
        val unplayable = unplayableRepo.fetchDetail(source, expectedId)
        assertFalse(unplayable.playable)
        assertTrue(unplayable.lines.isEmpty())
    }
}
