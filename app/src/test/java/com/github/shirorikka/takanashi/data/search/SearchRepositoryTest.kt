package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.source.HttpStatusException
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.source.SourceApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SearchRepository] 的 seam 测试：唯一测试边界是 [ScriptedSourceApi]（经
 * [com.github.shirorikka.takanashi.data.source.SourceApi] 接口），fake 模拟
 * 404/超时/脏 JSON/正常响应混合，断言聚合行为本身。
 *
 * 主契约为 `?ac=videolist&wd=<编码关键词>&pg=1`；主响应为空列表或不可解析时
 * 回退旧 `?wd=<编码关键词>` 契约（预期 URL 按实测协议直接给出，不复用生产代码）。
 */
class SearchRepositoryTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")
    private val sourceB = PlaySource(ruleId = "https://b.example/api.php/provide/vod", name = "源B", api = "https://b.example/api.php/provide/vod")
    private val sourceC = PlaySource(ruleId = "https://c.example/api.php/provide/vod", name = "源C", api = "https://c.example/api.php/provide/vod")

    private fun primaryUrl(api: String, encodedKeyword: String) =
        "$api?ac=videolist&wd=$encodedKeyword&pg=1"

    private fun legacyUrl(api: String, encodedKeyword: String) = "$api?wd=$encodedKeyword"

    private fun searchResponse(vararg names: String): String {
        val list = names.joinToString(",") {
            """{"vod_name":"$it","vod_pic":"https://pic.example/$it.jpg","vod_id":1,"vod_play_from":"m3u8","vod_play_url":"第01集${'$'}https://cdn.example/$it.m3u8"}"""
        }
        return """{"code":1,"msg":"数据返回成功","page":1,"pagecount":1,"limit":20,"total":0,"list":[$list]}"""
    }

    @Test
    fun queriesAllSourcesConcurrentlyAndAggregatesResultsGroupedBySource() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "matrix") to searchResponse("matrix"),
                primaryUrl(sourceB.api, "matrix") to searchResponse("matrix2", "matrix3"),
            ),
            delaysMillis = mapOf(
                primaryUrl(sourceA.api, "matrix") to 30,
                primaryUrl(sourceB.api, "matrix") to 30,
            ),
        )
        val repository = SearchRepository(api)

        val snapshots = repository.search(listOf(sourceA, sourceB), "matrix").toList()
        val final = snapshots.last()

        assertEquals(2, final.total)
        assertEquals(2, final.completed)
        assertTrue(final.finished)

        val byName = final.groups.associateBy { it.source.name }
        assertEquals(listOf("matrix"), byName.getValue("源A").movies.map { it.title })
        assertEquals(listOf("matrix2", "matrix3"), byName.getValue("源B").movies.map { it.title })

        // 中间快照体现进度感：某源先返回时 completed < total
        assertTrue(snapshots.any { !it.finished && it.completed < it.total })

        // 两源确实并发查询（fake 记录的最大在途数 > 1）
        assertEquals(2, api.maxInFlight)
    }

    @Test
    fun emitsSnapshotsWithRisingProgressAsSourcesReturn() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to searchResponse("慢源影片"),
                primaryUrl(sourceB.api, "x") to searchResponse(),
                // 主契约空列表会回退旧契约；旧契约也空则成功空结果
                legacyUrl(sourceB.api, "x") to searchResponse(),
            ),
            delaysMillis = mapOf(primaryUrl(sourceB.api, "x") to 10),
        )
        val repository = SearchRepository(api)

        val snapshots = repository.search(listOf(sourceA, sourceB), "x").toList()

        val progress = snapshots.map { it.completed }
        assertEquals(progress.sorted(), progress) // 进度单调不减
        assertTrue(snapshots.last().finished)
        assertTrue(snapshots.last().groups.all { !it.failed })
    }

    @Test
    fun intermediateSnapshotsArriveWhileSlowSourceIsStillInFlight() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to searchResponse("快源影片"),
                primaryUrl(sourceB.api, "x") to searchResponse("慢源影片"),
            ),
            delaysMillis = mapOf(primaryUrl(sourceB.api, "x") to 30_000L),
        )
        val repository = SearchRepository(api, timeoutMillis = 8_000L)

        // 快源已返回、慢源仍在途（8s 超时未到期）时，收集器必须已经看到
        // completed=1 的中间快照 —— 进度感要求快照在搜索期间实时发射，
        // 而不是等全部源结束后一次性补发
        var intermediateAtMillis: Long? = null
        val collector = launch {
            repository.search(listOf(sourceA, sourceB), "x").collect { snapshot ->
                if (!snapshot.finished && snapshot.completed == 1) {
                    intermediateAtMillis = testScheduler.currentTime
                }
            }
        }
        runCurrent()

        assertEquals(0L, intermediateAtMillis) // 快源返回瞬间（虚拟时间 0）就已发射

        collector.cancel()
    }

    @Test
    fun singleSourceFailureDoesNotBlockOthers() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to searchResponse("正常影片"),
                primaryUrl(sourceC.api, "x") to "这不是 JSON{{{",
                legacyUrl(sourceC.api, "x") to "仍然不是 JSON{{{",
            ),
            failures = mapOf(
                primaryUrl(sourceB.api, "x") to HttpStatusException(404, primaryUrl(sourceB.api, "x")),
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA, sourceB, sourceC), "x").toList().last()

        assertEquals(3, final.total)
        assertEquals(3, final.completed)
        assertTrue(final.finished)

        val byName = final.groups.associateBy { it.source.name }
        // 正常源结果照常展示
        assertEquals(listOf("正常影片"), byName.getValue("源A").movies.map { it.title })
        assertFalse(byName.getValue("源A").failed)
        assertNull(byName.getValue("源A").failureReason)
        // 404 源与脏 JSON 源各自标记失败并带原因分类，不拖垮整页
        assertTrue(byName.getValue("源B").failed)
        assertEquals(SourceFailureReason.HttpError, byName.getValue("源B").failureReason)
        assertTrue(byName.getValue("源C").failed)
        assertEquals(SourceFailureReason.ParseError, byName.getValue("源C").failureReason)
        assertEquals(emptyList<SearchMovie>(), byName.getValue("源B").movies)
        assertEquals(emptyList<SearchMovie>(), byName.getValue("源C").movies)
    }

    @Test
    fun classifiesTimeoutHttpParseAndNetworkFailuresDistinctly() = runTest {
        val timeoutSource = PlaySource(ruleId = "https://timeout.example/api.php/provide/vod", name = "超时源", api = "https://timeout.example/api.php/provide/vod")
        val httpSource = PlaySource(ruleId = "https://http.example/api.php/provide/vod", name = "HTTP错误源", api = "https://http.example/api.php/provide/vod")
        val parseSource = PlaySource(ruleId = "https://parse.example/api.php/provide/vod", name = "解析失败源", api = "https://parse.example/api.php/provide/vod")
        val networkSource = PlaySource(ruleId = "https://network.example/api.php/provide/vod", name = "网络错误源", api = "https://network.example/api.php/provide/vod")
        val okSource = PlaySource(ruleId = "https://ok.example/api.php/provide/vod", name = "正常源", api = "https://ok.example/api.php/provide/vod")
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(okSource.api, "x") to searchResponse("正常影片"),
                primaryUrl(parseSource.api, "x") to "这不是 JSON{{{",
                legacyUrl(parseSource.api, "x") to "仍然不是 JSON{{{",
            ),
            failures = mapOf(
                primaryUrl(httpSource.api, "x") to
                    HttpStatusException(503, primaryUrl(httpSource.api, "x")),
                primaryUrl(networkSource.api, "x") to java.io.IOException("connection reset"),
            ),
            delaysMillis = mapOf(primaryUrl(timeoutSource.api, "x") to 30_000L),
        )
        val repository = SearchRepository(api, timeoutMillis = 8_000L)

        val final = repository
            .search(listOf(okSource, timeoutSource, httpSource, parseSource, networkSource), "x")
            .toList()
            .last()

        val byName = final.groups.associateBy { it.source.name }
        assertFalse(byName.getValue("正常源").failed)
        assertNull(byName.getValue("正常源").failureReason)
        assertEquals(SourceFailureReason.Timeout, byName.getValue("超时源").failureReason)
        assertEquals(SourceFailureReason.HttpError, byName.getValue("HTTP错误源").failureReason)
        assertEquals(SourceFailureReason.ParseError, byName.getValue("解析失败源").failureReason)
        assertEquals(SourceFailureReason.NetworkError, byName.getValue("网络错误源").failureReason)
        assertTrue(final.groups.filter { it.failed }.all { it.movies.isEmpty() })
        assertEquals(5, final.completed)
        assertTrue(final.finished)
    }

    @Test
    fun slowSourceTimesOutWithoutBlockingOthers() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceB.api, "x") to searchResponse("快源影片"),
                legacyUrl(sourceA.api, "x") to searchResponse("不应被回退请求的影片"),
            ),
            delaysMillis = mapOf(primaryUrl(sourceA.api, "x") to 30_000L),
        )
        val repository = SearchRepository(api, timeoutMillis = 8_000L)

        val final = repository.search(listOf(sourceA, sourceB), "x").toList().last()

        assertEquals(2, final.total)
        assertTrue(final.finished)
        val byName = final.groups.associateBy { it.source.name }
        assertTrue(byName.getValue("源A").failed) // 超时 = 该源失败
        assertEquals(SourceFailureReason.Timeout, byName.getValue("源A").failureReason)
        assertEquals(listOf("快源影片"), byName.getValue("源B").movies.map { it.title })
        // 主契约超时是传输失败，不应再回退旧契约
        assertFalse(api.fetchedUrls.contains(legacyUrl(sourceA.api, "x")))
    }

    @Test
    fun allSourcesWithoutResultsYieldsEmptyAggregateNotError() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to """{"code":1,"msg":"没有任何结果","list":[]}""",
                legacyUrl(sourceA.api, "x") to """{"code":1,"msg":"没有任何结果","list":[]}""",
                primaryUrl(sourceB.api, "x") to """{"code":1,"list":[]}""",
                legacyUrl(sourceB.api, "x") to """{"code":1,"list":[]}""",
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA, sourceB), "x").toList().last()

        assertTrue(final.finished)
        assertEquals(2, final.completed)
        // 无结果 ≠ 失败：UI 据此区分"无结果提示"与错误
        assertTrue(final.groups.all { !it.failed && it.movies.isEmpty() })
    }

    @Test
    fun dirtyFieldsAreSkippedButGoodEntriesSurvive() = runTest {
        val dirty = """{"code":1,"list":[{"vod_name":"缺封面影片","vod_play_url":"https://cdn.example/a.m3u8"},{"no_name":1},"字符串条目",{"vod_name":"  "},{"vod_name":"完整影片","vod_pic":"https://pic.example/x.jpg","vod_play_url":"https://cdn.example/b.m3u8"}]}"""
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl(sourceA.api, "x") to dirty),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA), "x").toList().last()

        val group = final.groups.single()
        assertFalse(group.failed)
        assertEquals(
            listOf(
                SearchMovie("缺封面影片", null, episodeCount = 1),
                SearchMovie("完整影片", "https://pic.example/x.jpg", episodeCount = 1),
            ),
            group.movies,
        )
    }

    @Test
    fun keywordIsUrlEncodedSoSpecialCharactersDoNotCorruptTheQuery() = runTest {
        // URLEncoder.encode("a&b#c", "UTF-8") == "a%26b%23c"（独立推导的预期值）：
        // & 不能注入额外参数，# 不能截断 URL
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl(sourceA.api, "a%26b%23c") to searchResponse("影片")),
        )
        val repository = SearchRepository(api)

        repository.search(listOf(sourceA), "a&b#c").toList()

        assertEquals(
            listOf("${sourceA.api}?ac=videolist&wd=a%26b%23c&pg=1"),
            api.fetchedUrls,
        )
    }

    @Test
    fun emptyKeywordOrNoSourcesFinishesImmediatelyWithEmptyAggregate() = runTest {
        val api = ScriptedSourceApi(responses = emptyMap())
        val repository = SearchRepository(api)

        val noKeyword = repository.search(listOf(sourceA), "  ").toList().last()
        assertTrue(noKeyword.finished)
        assertTrue(noKeyword.groups.isEmpty())
        assertEquals(0, api.fetchedUrls.size) // 未发起任何请求

        val noSources = repository.search(emptyList(), "x").toList().last()
        assertTrue(noSources.finished)
    }

    @Test
    fun fallsBackToLegacyWdContractWhenPrimaryReturnsEmptyList() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to """{"code":1,"msg":"数据列表","page":"1","total":0,"list":[]}""",
                legacyUrl(sourceA.api, "x") to searchResponse("旧契约影片"),
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA), "x").toList().last()

        val group = final.groups.single()
        assertFalse(group.failed)
        assertEquals(listOf("旧契约影片"), group.movies.map { it.title })
        assertEquals(
            listOf(
                "${sourceA.api}?ac=videolist&wd=x&pg=1",
                "${sourceA.api}?wd=x",
            ),
            api.fetchedUrls,
        )
    }

    @Test
    fun fallsBackToLegacyWdContractWhenPrimaryResponseIsUnparseable() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to "<html><body>System Error</body></html>",
                legacyUrl(sourceA.api, "x") to searchResponse("旧契约影片"),
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA), "x").toList().last()

        val group = final.groups.single()
        assertFalse(group.failed)
        assertEquals(listOf("旧契约影片"), group.movies.map { it.title })
        assertEquals(
            listOf(
                "${sourceA.api}?ac=videolist&wd=x&pg=1",
                "${sourceA.api}?wd=x",
            ),
            api.fetchedUrls,
        )
    }

    @Test
    fun marksSourceFailedWhenFallbackIsAlsoUnparseable() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to "不是 JSON{{{",
                legacyUrl(sourceA.api, "x") to "仍然不是 JSON{{{",
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA), "x").toList().last()

        val group = final.groups.single()
        assertTrue(group.failed)
        assertEquals(SourceFailureReason.ParseError, group.failureReason)
        assertTrue(group.movies.isEmpty())
        // 失败源分页游标 0 / 0，不可加载更多
        assertEquals(0, group.pageCount)
        assertEquals(0, group.loadedPages)
        assertFalse(group.canLoadMore)
        assertEquals(
            listOf(
                "${sourceA.api}?ac=videolist&wd=x&pg=1",
                "${sourceA.api}?wd=x",
            ),
            api.fetchedUrls,
        )
    }

    @Test
    fun legacyEmptyResultIsSuccessNotFailure() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to """{"code":1,"list":[]}""",
                legacyUrl(sourceA.api, "x") to """{"code":1,"list":[]}""",
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA), "x").toList().last()

        val group = final.groups.single()
        assertFalse(group.failed)
        assertTrue(group.movies.isEmpty())
        assertEquals(2, api.fetchedUrls.size)
    }

    @Test
    fun networkFailureOnPrimaryDoesNotFallBackToLegacyContract() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                legacyUrl(sourceA.api, "x") to searchResponse("不应被请求的影片"),
            ),
            failures = mapOf(
                primaryUrl(sourceA.api, "x") to java.io.IOException("connection reset"),
            ),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(sourceA), "x").toList().last()

        val group = final.groups.single()
        assertTrue(group.failed)
        assertEquals(SourceFailureReason.NetworkError, group.failureReason)
        assertTrue(group.movies.isEmpty())
        assertEquals(listOf("${sourceA.api}?ac=videolist&wd=x&pg=1"), api.fetchedUrls)
    }

    @Test
    fun retryOnASingleSourceRequestsOnlyThatSourcePageOneAndRecovers() = runTest {
        val targetUrl = primaryUrl(sourceA.api, "x")
        val otherUrl = primaryUrl(sourceB.api, "x")
        var targetCalls = 0
        val api = object : SourceApi {
            val fetchedUrls = mutableListOf<String>()

            override suspend fun fetch(url: String): String {
                fetchedUrls += url
                return when (url) {
                    targetUrl -> {
                        targetCalls++
                        if (targetCalls == 1) throw HttpStatusException(503, url)
                        searchResponse("恢复影片")
                    }
                    otherUrl -> searchResponse("其他源影片")
                    else -> throw IllegalStateException("unexpected url $url")
                }
            }
        }
        val repository = SearchRepository(api)

        val initial = repository.search(listOf(sourceA, sourceB), "x").toList().last()
        val failedA = initial.groups.first { it.source == sourceA }
        assertTrue(failedA.failed)
        assertEquals(SourceFailureReason.HttpError, failedA.failureReason)
        api.fetchedUrls.clear()

        val retried = repository.querySource(sourceA, "x")

        assertFalse(retried.failed)
        assertNull(retried.failureReason)
        assertEquals(listOf("恢复影片"), retried.movies.map { it.title })
        // 重试只重新请求该源第 1 页一次，不触碰其他源
        assertEquals(listOf(targetUrl), api.fetchedUrls)
    }

    @Test
    fun retryThatStillFailsKeepsTheFailureReason() = runTest {
        val primary = primaryUrl(sourceA.api, "x")
        val api = ScriptedSourceApi(
            responses = emptyMap(),
            failures = mapOf(primary to HttpStatusException(403, primary)),
        )
        val repository = SearchRepository(api)

        val retried = repository.querySource(sourceA, "x")

        assertTrue(retried.failed)
        assertEquals(SourceFailureReason.HttpError, retried.failureReason)
        assertTrue(retried.movies.isEmpty())
        // HTTP 错误不回退旧契约：恰好只发一次该源请求
        assertEquals(listOf(primary), api.fetchedUrls)

        val again = repository.querySource(sourceA, "x")
        assertTrue(again.failed)
        assertEquals(SourceFailureReason.HttpError, again.failureReason)
        assertEquals(listOf(primary, primary), api.fetchedUrls)
    }

    @Test
    fun retryStillFailingOnUnparseableResponseReportsParseError() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                primaryUrl(sourceA.api, "x") to "不是 JSON{{{",
                legacyUrl(sourceA.api, "x") to "仍然不是 JSON{{{",
            ),
        )
        val repository = SearchRepository(api)

        val retried = repository.querySource(sourceA, "x")

        assertTrue(retried.failed)
        assertEquals(SourceFailureReason.ParseError, retried.failureReason)
        assertTrue(retried.movies.isEmpty())
        assertEquals(
            listOf(primaryUrl(sourceA.api, "x"), legacyUrl(sourceA.api, "x")),
            api.fetchedUrls,
        )
    }

    @Test
    fun retrySourceKeywordIsTrimmedAndEmptyKeywordMakesNoRequest() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(primaryUrl(sourceA.api, "x") to searchResponse("影片")),
        )
        val repository = SearchRepository(api)

        val blank = repository.querySource(sourceA, "   ")
        assertFalse(blank.failed)
        assertTrue(blank.movies.isEmpty())
        assertTrue(api.fetchedUrls.isEmpty())

        val ok = repository.querySource(sourceA, "  x  ")
        assertFalse(ok.failed)
        assertEquals(listOf("影片"), ok.movies.map { it.title })
        assertEquals(listOf(primaryUrl(sourceA.api, "x")), api.fetchedUrls)
    }

    @Test
    fun singleSourceRetryCancellationPropagatesInsteadOfBecomingFailure() = runTest {
        val api = object : SourceApi {
            override suspend fun fetch(url: String): String = kotlinx.coroutines.awaitCancellation()
        }
        val repository = SearchRepository(api)
        var result: SourceSearchResult? = null
        var cancellationCaught = false
        val job = launch {
            try {
                result = repository.querySource(sourceA, "x")
            } catch (cause: CancellationException) {
                cancellationCaught = true
                throw cause
            }
        }
        runCurrent()

        job.cancel()
        job.join()

        assertTrue(cancellationCaught)
        assertNull(result) // 取消不折算成"源失败"结果
        assertTrue(job.isCancelled)
    }

    @Test
    fun packagedProxySourceSendsParamsEncodedInsideInnerUrl() = runTest {
        val packaged = PlaySource(ruleId = "https://pz.v88.qzz.io/?url=https://api.apibdzy.com/api.php/provide/vod", name = "打包源", api = "https://pz.v88.qzz.io/?url=https://api.apibdzy.com/api.php/provide/vod")
        val expectedUrl =
            "https://pz.v88.qzz.io/?url=" +
                "https%3A%2F%2Fapi.apibdzy.com%2Fapi.php%2Fprovide%2Fvod" +
                "%3Fac%3Dvideolist%26wd%3D%25E5%2587%25A1%25E4%25BA%25BA%26pg%3D1"
        val api = ScriptedSourceApi(
            responses = mapOf(expectedUrl to searchResponse("凡人修仙传")),
        )
        val repository = SearchRepository(api)

        val final = repository.search(listOf(packaged), "凡人").toList().last()

        val group = final.groups.single()
        assertFalse(group.failed)
        assertEquals(listOf("凡人修仙传"), group.movies.map { it.title })
        assertEquals(listOf(expectedUrl), api.fetchedUrls)
    }

    @Test
    fun cancellationPropagatesToInFlightSourcesWithoutEmittingFailureSnapshots() = runTest {
        var inFlightCancelled = false
        val suspendingApi = object : SourceApi {
            override suspend fun fetch(url: String): String {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    inFlightCancelled = true
                }
            }
        }
        val repository = SearchRepository(suspendingApi)
        val snapshots = mutableListOf<SearchAggregate>()
        val job = launch {
            repository.search(listOf(sourceA, sourceB), "x").collect { snapshots += it }
        }
        runCurrent()
        assertEquals(1, snapshots.size) // 只有初始进度快照，尚无源返回

        job.cancel()
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(inFlightCancelled) // 取消传播到在途请求，而不是被吞掉或等超时
        assertEquals(1, snapshots.size) // 取消不折算成"源失败"快照
    }
}
