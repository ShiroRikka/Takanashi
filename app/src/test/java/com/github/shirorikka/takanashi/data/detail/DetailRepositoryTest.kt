package com.github.shirorikka.takanashi.data.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/**
 * [DetailRepository] 的 seam 测试：唯一测试边界是 [ScriptedSourceApi]。
 * fake 喂入真实抓取的详情 JSON 形态（含缺字段、多线路、脏数据、404/超时）。
 *
 * 详情协议（实测 issue #9 第 5 节）：主请求 `ac=videolist&ids=<id>`，校验返回
 * 首条目 `vod_id` 与请求 id 一致；空结果/校验失败/异常时回退一次
 * `ac=detail&ids=<id>` 并再次校验；仍失败则抛 [DetailFetchException]。
 * 预期 URL 按协议独立写出，不复用生产代码构造。
 */
class DetailRepositoryTest {

    private val source = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")

    private val movieId = "42"

    private fun separator(api: String) = if (api.contains('?')) "&" else "?"

    private fun primaryUrl(id: String = movieId, api: String = source.api) =
        "$api${separator(api)}ac=videolist&ids=$id"

    private fun fallbackUrl(id: String = movieId, api: String = source.api) =
        "$api${separator(api)}ac=detail&ids=$id"

    private val dollar = "$"

    private fun detailResponse(
        name: String = "测试影片",
        pic: String? = "https://pic.example/p.jpg",
        content: String? = "剧情简介",
        playFrom: String? = null,
        playUrl: String? = "线路1${dollar}第01集${dollar}https://a/1.m3u8",
        vodId: String? = movieId,
        numericVodId: Boolean = true,
        year: String? = null,
        category: String? = null,
        remarks: String? = null,
        director: String? = null,
        actor: String? = null,
        area: String? = null,
        language: String? = null,
        pubdate: String? = null,
        rawFields: Map<String, String> = emptyMap(),
        code: Int = 1,
    ): String {
        val fields = buildList {
            vodId?.let {
                val raw = if (numericVodId && it.toLongOrNull() != null) it else "\"$it\""
                add("\"vod_id\":$raw")
            }
            add("\"vod_name\":\"$name\"")
            pic?.let { add("\"vod_pic\":\"$it\"") }
            content?.let { add("\"vod_content\":\"$it\"") }
            year?.let { add("\"vod_year\":\"$it\"") }
            category?.let { add("\"type_name\":\"$it\"") }
            remarks?.let { add("\"vod_remarks\":\"$it\"") }
            director?.let { add("\"vod_director\":\"$it\"") }
            actor?.let { add("\"vod_actor\":\"$it\"") }
            area?.let { add("\"vod_area\":\"$it\"") }
            language?.let { add("\"vod_lang\":\"$it\"") }
            pubdate?.let { add("\"vod_pubdate\":\"$it\"") }
            rawFields.forEach { (key, raw) -> add("\"$key\":$raw") }
            playFrom?.let { add("\"vod_play_from\":\"$it\"") }
            playUrl?.let { add("\"vod_play_url\":\"$it\"") }
        }
        return """{"code":$code,"list":[{${fields.joinToString(",")}}]}"""
    }

    @Test
    fun parsesTitlePosterSynopsisAndLinesViaPrimaryVideolistRequest() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    playUrl = "线路1${dollar}第01集${dollar}https://a/1.m3u8#第02集${dollar}https://a/2.m3u8###" +
                        "线路2${dollar}第01集${dollar}https://b/1.m3u8",
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("测试影片", detail.title)
        assertEquals("https://pic.example/p.jpg", detail.posterUrl)
        assertEquals("剧情简介", detail.synopsis)
        assertEquals(listOf("线路1", "线路2"), detail.lines.map { it.displayName })
        assertEquals(
            listOf(
                Episode("第01集", "https://a/1.m3u8"),
                Episode("第02集", "https://a/2.m3u8"),
            ),
            detail.lines[0].episodes,
        )
        assertEquals(listOf(Episode("第01集", "https://b/1.m3u8")), detail.lines[1].episodes)
        assertTrue(detail.playable)
        assertEquals(listOf(primaryUrl()), api.fetchedUrls)
    }

    @Test
    fun parsesMetadataYearCategoryAndRemarks() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(year = " 2026 ", category = "国产动漫", remarks = "更新至204集"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("2026", detail.year)
        assertEquals("国产动漫", detail.category)
        assertEquals("更新至204集", detail.remarks)
    }

    @Test
    fun missingOrBlankMetadataIsNullNotFailures() = runTest {
        val missing = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse()),
        )
        val detailMissing = DetailRepository(missing).fetchDetail(source, movieId)
        assertNull(detailMissing.year)
        assertNull(detailMissing.category)
        assertNull(detailMissing.remarks)

        val blank = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(year = "  ", category = "", remarks = "   ")),
        )
        val detailBlank = DetailRepository(blank).fetchDetail(source, movieId)
        assertNull(detailBlank.year)
        assertNull(detailBlank.category)
        assertNull(detailBlank.remarks)
    }

    @Test
    fun parsesDirectorActorAreaLanguageAndPubdate() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    director = " 导演甲 ",
                    actor = " 演员甲 ",
                    area = " 中国大陆 ",
                    language = " 国语 ",
                    pubdate = "2024-01-01(中国大陆)",
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("导演甲", detail.director)
        assertEquals("演员甲", detail.actor)
        assertEquals("中国大陆", detail.area)
        assertEquals("国语", detail.language)
        assertEquals("2024-01-01(中国大陆)", detail.pubdate)
    }

    @Test
    fun metadataFieldsAreCleanedOfHtmlTagsEntitiesAndWhitespace() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    director = "<span>张&nbsp;&nbsp;三</span> &amp; 李四",
                    actor = "&lt;甲&gt;\n  乙\t丙",
                    area = " <b>中国</b> 大陆 ",
                    language = " 国语 &amp; 粤语 ",
                    pubdate = " 2024 ",
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("张 三 & 李四", detail.director)
        assertEquals("<甲> 乙 丙", detail.actor)
        assertEquals("中国 大陆", detail.area)
        assertEquals("国语 & 粤语", detail.language)
        assertEquals("2024", detail.pubdate)
    }

    @Test
    fun metadataUnicodeSpacesAreCompressedToSingleSpace() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(director = "张\u3000\u3000三", actor = "演员\u3000甲"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("张 三", detail.director)
        assertEquals("演员 甲", detail.actor)
    }

    @Test
    fun pubdateIsKeptAsVerbatimTextWithoutDateFormatting() = runTest {
        for (raw in listOf("2024-01-01(中国大陆)", "2024", "2024-01-01", "2024年1月")) {
            val api = ScriptedSourceApi(
                responses = mapOf(primaryUrl() to detailResponse(pubdate = raw)),
            )
            val detail = DetailRepository(api).fetchDetail(source, movieId)
            assertEquals(raw, detail.pubdate)
        }
    }

    @Test
    fun actorAndDirectorAreNotSplitAtDataLayer() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    director = "张三,李四，王五、赵六/钱七",
                    actor = "演员甲 / 演员乙,演员丙",
                    area = "中国大陆,香港 / 台湾",
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("张三,李四，王五、赵六/钱七", detail.director)
        assertEquals("演员甲 / 演员乙,演员丙", detail.actor)
        assertEquals("中国大陆,香港 / 台湾", detail.area)
    }

    @Test
    fun missingOrBlankMetadataFieldsAreNullNotFailures() = runTest {
        val missing = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse()),
        )
        val detailMissing = DetailRepository(missing).fetchDetail(source, movieId)
        assertNull(detailMissing.director)
        assertNull(detailMissing.actor)
        assertNull(detailMissing.area)
        assertNull(detailMissing.language)
        assertNull(detailMissing.pubdate)

        val blank = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    director = "  ",
                    actor = "",
                    area = "\t",
                    language = "\n",
                    pubdate = "   ",
                ),
            ),
        )
        val detailBlank = DetailRepository(blank).fetchDetail(source, movieId)
        assertNull(detailBlank.director)
        assertNull(detailBlank.actor)
        assertNull(detailBlank.area)
        assertNull(detailBlank.language)
        assertNull(detailBlank.pubdate)
    }

    @Test
    fun nullOrNonStringMetadataFieldsAreNullNotFailures() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    rawFields = mapOf(
                        "vod_director" to "null",
                        "vod_actor" to "123",
                        "vod_area" to "[\"中国大陆\"]",
                        "vod_lang" to "{\"name\":\"国语\"}",
                        "vod_pubdate" to "true",
                    ),
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("测试影片", detail.title)
        assertNull(detail.director)
        assertNull(detail.actor)
        assertNull(detail.area)
        assertNull(detail.language)
        assertNull(detail.pubdate)
    }

    @Test
    fun htmlOnlyMetadataFieldsBecomeNull() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    director = "<br/>",
                    actor = "<span>&nbsp;</span>",
                    area = "  <p></p>  ",
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertNull(detail.director)
        assertNull(detail.actor)
        assertNull(detail.area)
    }

    @Test
    fun aliasMetadataFieldNamesAreIgnored() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    rawFields = mapOf(
                        "vod_actors" to "\"演员甲\"",
                        "vod_region" to "\"中国大陆\"",
                        "vod_language" to "\"国语\"",
                        "vod_release_date" to "\"2024-01-01\"",
                        "vod_directors" to "\"导演甲\"",
                    ),
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("测试影片", detail.title)
        assertNull(detail.director)
        assertNull(detail.actor)
        assertNull(detail.area)
        assertNull(detail.language)
        assertNull(detail.pubdate)
    }

    @Test
    fun htmlInSynopsisIsStrippedToPlainText() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(content = "第一行<br/>第二行<br>第三行 &nbsp;&amp;尾"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("第一行\n第二行\n第三行 &尾", detail.synopsis)
    }

    @Test
    fun missingPosterAndSynopsisAreNullNotFailures() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(pic = null, content = null)),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertNull(detail.posterUrl)
        assertNull(detail.synopsis)
        assertEquals("测试影片", detail.title)
    }

    @Test
    fun blankPosterAndSynopsisAreNull() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(pic = "  ", content = "   ")),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertNull(detail.posterUrl)
        assertNull(detail.synopsis)
    }

    @Test
    fun posterFollowsSameNormalizationRulesAsSearch() = runTest {
        // 协议相对地址 → https
        val protocolRelative = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(pic = "//img.example/cover.jpg"),
            ),
        )
        assertEquals(
            "https://img.example/cover.jpg",
            DetailRepository(protocolRelative).fetchDetail(source, movieId).posterUrl,
        )

        // 站内相对路径 → 拼采集站 api 的源站
        val rootRelative = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(pic = "/upload/cover.jpg"),
            ),
        )
        assertEquals(
            "https://a.example/upload/cover.jpg",
            DetailRepository(rootRelative).fetchDetail(source, movieId).posterUrl,
        )

        // 不可用脏值 → null（不算失败）
        val invalid = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(pic = "javascript:alert(1)"),
            ),
        )
        val detail = DetailRepository(invalid).fetchDetail(source, movieId)
        assertNull(detail.posterUrl)
        assertEquals("测试影片", detail.title)
    }

    @Test
    fun detailWithoutPlayUrlIsNotPlayable() = runTest {
        // 线路缺失 ≠ 拉取失败：详情仍展示，但 UI 应显示"无可播放线路"
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(playUrl = null)),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("测试影片", detail.title)
        assertTrue(detail.lines.isEmpty())
        assertFalse(detail.playable)
    }

    @Test
    fun malformedPlayUrlYieldsNoLinesButDetailStillLoads() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(playUrl = "这不是可解析的地址")),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertTrue(detail.lines.isEmpty())
        assertFalse(detail.playable)
    }

    @Test
    fun bareUrlAndNonExtensionEpisodesInDetailAreListedAndPlayable() = runTest {
        // 实测 ukuapi88 裸 URL 分集，以及 jinyingzy 仅 `/play/<id>` 非 m3u8 地址
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(
                    playFrom = "ukyun${dollar}${dollar}${dollar}ukm3u8",
                    playUrl = "https://uk.example/share/1#https://uk.example/share/2${dollar}${dollar}${dollar}" +
                        "https://uk.example/play/3#https://uk.example/play/4",
                ),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertTrue(detail.playable)
        assertEquals(listOf("ukyun", "ukm3u8"), detail.lines.map { it.displayName })
        assertEquals(
            listOf(
                Episode("第1集", "https://uk.example/share/1"),
                Episode("第2集", "https://uk.example/share/2"),
            ),
            detail.lines[0].episodes,
        )
        assertEquals(
            listOf(
                Episode("第1集", "https://uk.example/play/3"),
                Episode("第2集", "https://uk.example/play/4"),
            ),
            detail.lines[1].episodes,
        )
        // 云播 /share/ 线路为无法播放线路；/play/ 线路可播放
        assertEquals(listOf("ukyun"), detail.unplayableLines.map { it.displayName })
        assertEquals(listOf("ukm3u8"), detail.playableLines.map { it.displayName })
    }

    @Test
    fun primaryEmptyListFallsBackToDetailAndVerifiesVodId() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to """{"code":1,"list":[]}""",
                fallbackUrl() to detailResponse(name = "回退影片"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("回退影片", detail.title)
        assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
    }

    @Test
    fun primaryWithMismatchedVodIdFallsBackToDetail() = runTest {
        // ac=detail 无 ids 会返回最新列表：首条 vod_id 与请求不一致时绝不能当详情展示
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(vodId = "99", name = "最新影片"),
                fallbackUrl() to detailResponse(name = "点开的影片"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("点开的影片", detail.title)
        assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
    }

    @Test
    fun primaryStringVodIdThatMatchesRequestedIdIsAccepted() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(vodId = "42", numericVodId = false),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("测试影片", detail.title)
        assertEquals(listOf(primaryUrl()), api.fetchedUrls)
    }

    @Test
    fun primaryInvalidJsonFallsBackToDetail() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to "不是 JSON{{{",
                fallbackUrl() to detailResponse(name = "回退影片"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("回退影片", detail.title)
        assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
    }

    @Test
    fun nonOneOrMissingCodeIsAcceptedWhenListAndVodIdAreValid() = runTest {
        // 部分源省略或返回变体 code：只要 list/首条目 vod_id/片名有效就接受，不回退
        val variant = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(code = 0)),
        )
        val detailVariant = DetailRepository(variant).fetchDetail(source, movieId)
        assertEquals("测试影片", detailVariant.title)
        assertEquals(listOf(primaryUrl()), variant.fetchedUrls)

        val noCode = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to
                    """{"list":[{"vod_id":42,"vod_name":"无 code 影片","vod_play_from":"m3u8","vod_play_url":"第01集${'$'}https://a/1.m3u8"}]}""",
            ),
        )
        val detailNoCode = DetailRepository(noCode).fetchDetail(source, movieId)
        assertEquals("无 code 影片", detailNoCode.title)
        assertEquals(listOf(primaryUrl()), noCode.fetchedUrls)
    }

    @Test
    fun primaryWithMissingTitleFallsBackToDetail() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(name = "   ", vodId = movieId),
                fallbackUrl() to detailResponse(name = "回退影片"),
            ),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("回退影片", detail.title)
        assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
    }

    @Test
    fun primaryNetworkFailureFallsBackToDetail() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(fallbackUrl() to detailResponse(name = "回退影片")),
            failures = mapOf(primaryUrl() to IOException("HTTP 403 for ${primaryUrl()}")),
        )

        val detail = DetailRepository(api).fetchDetail(source, movieId)

        assertEquals("回退影片", detail.title)
        assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
    }

    @Test
    fun primaryTimeoutFallsBackToDetail() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(fallbackUrl() to detailResponse(name = "回退影片")),
            delaysMillis = mapOf(primaryUrl() to 30_000L),
        )

        val detail = DetailRepository(api, timeoutMillis = 8_000L).fetchDetail(source, movieId)

        assertEquals("回退影片", detail.title)
        assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
    }

    @Test
    fun fallbackWithMismatchedVodIdIsStillAFailure() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl() to detailResponse(vodId = "99", name = "最新影片A"),
                fallbackUrl() to detailResponse(vodId = "98", name = "最新影片B"),
            ),
        )

        try {
            DetailRepository(api).fetchDetail(source, movieId)
            fail("expected failure when both responses have mismatched vod_id")
        } catch (expected: DetailFetchException) {
            assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
        }
    }

    @Test
    fun bothEmptyListsIsAFailure() = runTest {
        // 不存在的 id：两次都是 200 + list=[]，明确失败，不再无限重试
        val empty = """{"code":1,"msg":"数据列表","total":0,"list":[]}"""
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to empty, fallbackUrl() to empty),
        )

        try {
            DetailRepository(api).fetchDetail(source, movieId)
            fail("expected failure for empty detail responses")
        } catch (expected: DetailFetchException) {
            assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
        }
    }

    @Test
    fun bothRequestsFailingSurfacesAsDetailFetchException() = runTest {
        val api = ScriptedSourceApi(
            responses = emptyMap(),
            failures = mapOf(
                primaryUrl() to IOException("HTTP 500 for ${primaryUrl()}"),
                fallbackUrl() to IOException("HTTP 403 for ${fallbackUrl()}"),
            ),
        )

        try {
            DetailRepository(api).fetchDetail(source, movieId)
            fail("expected failure")
        } catch (expected: DetailFetchException) {
            assertTrue(expected.cause is IOException)
            assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
        }
    }

    @Test
    fun bothRequestsTimingOutSurfacesAsDetailFetchException() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl() to detailResponse(), fallbackUrl() to detailResponse()),
            delaysMillis = mapOf(primaryUrl() to 30_000L, fallbackUrl() to 30_000L),
        )

        try {
            DetailRepository(api, timeoutMillis = 8_000L).fetchDetail(source, movieId)
            fail("expected timeout failure")
        } catch (expected: DetailFetchException) {
            assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
        }
    }

    @Test
    fun badResponsesFailAfterTryingBothContracts() = runTest {
        // 空 list / 缺 list / 缺 vod_id / 缺片名 / 脏 JSON：两次都不可用时按失败处理
        for (bad in listOf(
            """{"code":1,"list":[]}""",
            """{"code":0,"msg":"数据为空"}""",
            """{"code":1,"list":[{"vod_pic":"https://pic.example/p.jpg"}]}""",
            """{"code":1,"list":[{"vod_id":42,"vod_name":"   "}]}""",
            """{"code":1,"list":[{"vod_id":42}]}""",
            """{"code":1,"list":[{"vod_name":"测试影片"}]}""",
            """{"code":1,"list":[{"vod_id":43,"vod_name":"别的影片"}]}""",
            """{"code":1}""",
            "不是 JSON{{{",
        )) {
            val api = ScriptedSourceApi(
                responses = mapOf(primaryUrl() to bad, fallbackUrl() to bad),
            )
            try {
                DetailRepository(api).fetchDetail(source, movieId)
                fail("expected failure for: $bad")
            } catch (expected: DetailFetchException) {
                // 预期：脏数据 = 失败，由 UI 给出重试入口
                assertEquals(listOf(primaryUrl(), fallbackUrl()), api.fetchedUrls)
            }
        }
    }

    @Test
    fun apiWithExistingQueryStringUsesAmpersand() = runTest {
        val withQuery = source.copy(api = "https://a.example/api.php/provide/vod?key=x")
        val url = primaryUrl(api = withQuery.api)
        val api = ScriptedSourceApi(responses = mapOf(url to detailResponse()))

        DetailRepository(api).fetchDetail(withQuery, movieId)

        assertEquals(listOf(url), api.fetchedUrls)
    }

    @Test
    fun packagedProxyApiMergesDetailParamsIntoEncodedInnerTarget() = runTest {
        // `?url=` 打包代理源：参数并入内层地址后再整体百分号编码（issue #9 第 2.3 节）
        val packaged = source.copy(api = "https://pz.example/?url=https://inner.example/api.php/provide/vod")
        val expected =
            "https://pz.example/?url=" +
                "https%3A%2F%2Finner.example%2Fapi.php%2Fprovide%2Fvod" +
                "%3Fac%3Dvideolist%26ids%3D42"
        val api = ScriptedSourceApi(responses = mapOf(expected to detailResponse()))

        val detail = DetailRepository(api).fetchDetail(packaged, movieId)

        assertEquals("测试影片", detail.title)
        assertEquals(listOf(expected), api.fetchedUrls)
    }

    @Test
    fun movieIdIsUrlEncodedInIdsParam() = runTest {
        val oddId = "a b&c"
        val url = primaryUrl(id = "a%20b%26c")
        val api = ScriptedSourceApi(
            responses = mapOf(url to detailResponse(vodId = oddId, numericVodId = false)),
        )

        val detail = DetailRepository(api).fetchDetail(source, oddId)

        assertEquals("测试影片", detail.title)
        assertEquals(listOf(url), api.fetchedUrls)
    }
}
