package com.github.shirorikka.takanashi.ui.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.search.SearchControllerTestSupport
import com.github.shirorikka.takanashi.data.search.SearchMovie
import com.github.shirorikka.takanashi.data.search.SearchRepository
import com.github.shirorikka.takanashi.data.search.SourceFailureReason
import com.github.shirorikka.takanashi.data.source.HttpStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [SearchController.loadMore] 测试（地图 #159 / 票 #164 / 实现票 #165）：
 * - 每源完成即原位追加（跨批去重、去空白 vod_id），`loadingMore` 独立于 `searching`；
 * - `sourceFilter` 下按钮只按选中源判定，但加载更多仍对全部可加载非失败源 fan-out；
 * - 新搜索 / 清空取消在途加载、递增代次丢弃迟到结果并复位 `loadingMore` 与游标；
 * - 失败源不参与加载更多且失败面板不变；单源重试恢复首屏 3 页口径后自动可加载；
 * - 总上限 10 页（第 4–5、6–7、8–9、10 页四批），到底后不再可加载。
 */
class SearchControllerLoadMoreTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")
    private val sourceB = PlaySource(ruleId = "https://b.example/api.php/provide/vod", name = "源B", api = "https://b.example/api.php/provide/vod")

    private val pagePattern = Regex("[?&]pg=(\\d+)")
    private val keywordPattern = Regex("[?&]wd=([^&]+)")

    private fun pageOf(url: String): Int? =
        pagePattern.find(url)?.groupValues?.get(1)?.toIntOrNull()

    private fun keywordOf(url: String): String? =
        keywordPattern.find(url)?.groupValues?.get(1)

    private fun entry(title: String, id: String = title): String =
        """{"vod_name":"$title","vod_id":"$id","vod_pic":"https://pic.example/$id.jpg","vod_play_from":"m3u8","vod_play_url":"第01集${'$'}https://cdn.example/$id.m3u8"}"""

    private fun pageJson(pageCount: Int, vararg entries: String): String =
        """{"code":1,"pagecount":$pageCount,"list":[${entries.joinToString(",")}]}"""

    private fun SearchControllerTestSupport.SwitchableSourceApi.handlePages(
        source: PlaySource,
        pages: Map<Int, String>,
    ) {
        handle(source) { url ->
            val page = pageOf(url) ?: throw IllegalStateException("unexpected legacy url $url")
            pages[page] ?: throw IllegalStateException("unexpected page $page for ${source.name}")
        }
    }

    private fun TestScope.controller(
        api: SearchControllerTestSupport.SwitchableSourceApi,
        sources: List<PlaySource>,
    ): SearchController = SearchController(
        repository = SearchRepository(api),
        sourcesProvider = { sources },
        scope = CoroutineScope(
            backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler),
        ),
        currentYearProvider = { 2026 },
        nowMillisProvider = { 1_000L },
    )

    @Test
    fun loadMoreAppendsEachSourceInPlaceAsItCompletesAndStopsAtTotalPages() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA, sourceB))
        api.handlePages(
            sourceA,
            mapOf(
                1 to pageJson(6, entry("A1", "a1"), entry("A空一", "")),
                2 to pageJson(6, entry("A2", "a2")),
                3 to pageJson(6, entry("A3", "a3")),
                4 to pageJson(6, entry("A1重复", "a1"), entry("A4", "a4"), entry("A空二", "")),
                5 to pageJson(6, entry("A5", "a5")),
                6 to pageJson(6, entry("A6", "a6")),
            ),
        )
        val gateB = CompletableDeferred<Unit>()
        api.handle(sourceB) { url ->
            val page = pageOf(url) ?: error("unexpected url $url")
            when (page) {
                1 -> pageJson(6, entry("B1", "b1"))
                2 -> pageJson(6, entry("B2", "b2"))
                3 -> pageJson(6, entry("B3", "b3"))
                4 -> {
                    gateB.await()
                    pageJson(6, entry("B4", "b4"))
                }
                5 -> {
                    gateB.await()
                    pageJson(6, entry("B5", "b5"))
                }
                6 -> pageJson(6, entry("B6", "b6"))
                else -> error("unexpected page $page")
            }
        }
        val controller = controller(api, listOf(sourceA, sourceB))

        controller.search("x")
        val afterSearch = controller.state.value
        assertFalse(afterSearch.searching)
        assertFalse(afterSearch.loadingMore)
        assertTrue(afterSearch.canLoadMore)
        assertEquals(6, api.fetchedUrls.size)
        assertEquals(6, api.fetchedUrls.toSet().size)

        controller.loadMore()
        val mid = controller.state.value
        assertTrue(mid.loadingMore)
        val aMid = mid.aggregate!!.groups.first { it.source == sourceA }
        val bMid = mid.aggregate!!.groups.first { it.source == sourceB }
        assertEquals(5, aMid.loadedPages)
        // 跨批去重：旧条目 a1 先到先留（不覆盖为「A1重复」），空 ID 新条目保留
        assertEquals(
            listOf("A1", "A空一", "A2", "A3", "A4", "A空二", "A5"),
            aMid.movies.map { it.title },
        )
        assertEquals(3, bMid.loadedPages)
        // 加载中重复点击忽略：不重复发请求
        val requestsWhileLoading = api.fetchedUrls.size
        controller.loadMore()
        assertEquals(requestsWhileLoading, api.fetchedUrls.size)

        gateB.complete(Unit)
        runCurrent()
        val afterFirstBatch = controller.state.value
        assertFalse(afterFirstBatch.loadingMore)
        assertEquals(
            listOf(sourceA, sourceB),
            afterFirstBatch.aggregate!!.groups.map { it.source },
        )
        val afterA = afterFirstBatch.aggregate!!.groups.first { it.source == sourceA }
        val afterB = afterFirstBatch.aggregate!!.groups.first { it.source == sourceB }
        assertEquals(5, afterA.loadedPages)
        assertEquals(5, afterB.loadedPages)
        assertEquals(listOf("B1", "B2", "B3", "B4", "B5"), afterB.movies.map { it.title })
        assertTrue(afterFirstBatch.canLoadMore)
        // 新片按现有聚合进入卡片网格
        assertTrue(afterFirstBatch.aggregatedMovies.any { it.title == "A4" })
        assertTrue(afterFirstBatch.aggregatedMovies.any { it.title == "B5" })

        controller.loadMore()
        val afterSecondBatch = controller.state.value
        assertFalse(afterSecondBatch.loadingMore)
        assertEquals(6, afterSecondBatch.aggregate!!.groups.first { it.source == sourceA }.loadedPages)
        assertEquals(6, afterSecondBatch.aggregate!!.groups.first { it.source == sourceB }.loadedPages)
        assertFalse(afterSecondBatch.canLoadMore)
        // 首屏 6 次 + 第 4–5 页 4 次 + 第 6 页 2 次；首屏第 2–3 页不重发
        assertEquals(12, api.fetchedUrls.size)
        assertEquals(12, api.fetchedUrls.toSet().size)

        val requestsBeforeExtraClick = api.fetchedUrls.size
        controller.loadMore()
        assertEquals(requestsBeforeExtraClick, api.fetchedUrls.size)
        assertFalse(controller.state.value.loadingMore)
    }

    @Test
    fun loadMoreUnderSourceFilterStillFansOutToAllLoadableNonFailedSources() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA, sourceB))
        val pagesA = (1..6).associateWith { pg -> pageJson(6, entry("A$pg", "a$pg")) }
        val pagesB = (1..6).associateWith { pg -> pageJson(6, entry("B$pg", "b$pg")) }
        api.handlePages(sourceA, pagesA)
        api.handlePages(sourceB, pagesB)
        val controller = controller(api, listOf(sourceA, sourceB))

        controller.search("x")
        controller.setSourceFilter(sourceA)
        val filtered = controller.state.value
        assertEquals(sourceA, filtered.sourceFilter)
        assertTrue(filtered.canLoadMore)
        val before = api.fetchedUrls.size

        controller.loadMore()

        val requested = api.fetchedUrls.drop(before)
        assertEquals(4, requested.size)
        val requestedPages = requested.map { url ->
            val source = if (url.startsWith(sourceA.api)) sourceA else sourceB
            source to pageOf(url)!!
        }.toSet()
        assertEquals(
            setOf(sourceA to 4, sourceA to 5, sourceB to 4, sourceB to 5),
            requestedPages,
        )
        val after = controller.state.value
        assertFalse(after.loadingMore)
        assertEquals(5, after.aggregate!!.groups.first { it.source == sourceA }.loadedPages)
        assertEquals(5, after.aggregate!!.groups.first { it.source == sourceB }.loadedPages)
        assertTrue(after.canLoadMore)

        controller.loadMore()
        val atEnd = controller.state.value
        assertFalse(atEnd.loadingMore)
        assertFalse(atEnd.canLoadMore)
        assertEquals(6, atEnd.aggregate!!.groups.first { it.source == sourceA }.loadedPages)
        assertEquals(6, atEnd.aggregate!!.groups.first { it.source == sourceB }.loadedPages)
    }

    @Test
    fun sourceFilterOnlyConsidersSelectedSourceForCanLoadMore() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA, sourceB))
        api.handlePages(sourceA, mapOf(1 to pageJson(1, entry("A1", "a1"))))
        api.handlePages(
            sourceB,
            (1..6).associateWith { pg -> pageJson(6, entry("B$pg", "b$pg")) },
        )
        val controller = controller(api, listOf(sourceA, sourceB))

        controller.search("x")
        assertTrue(controller.state.value.canLoadMore)
        controller.setSourceFilter(sourceA)
        val filteredA = controller.state.value
        assertEquals(sourceA, filteredA.sourceFilter)
        assertFalse(filteredA.canLoadMore)
        val beforeIgnored = api.fetchedUrls.size
        controller.loadMore()
        assertEquals(beforeIgnored, api.fetchedUrls.size)
        assertFalse(controller.state.value.loadingMore)

        controller.setSourceFilter(sourceB)
        assertTrue(controller.state.value.canLoadMore)
        val before = api.fetchedUrls.size
        controller.loadMore()
        val after = controller.state.value
        assertFalse(after.loadingMore)
        assertEquals(5, after.aggregate!!.groups.first { it.source == sourceB }.loadedPages)
        assertEquals(1, after.aggregate!!.groups.first { it.source == sourceA }.loadedPages)
        val requested = api.fetchedUrls.drop(before)
        // A 已到底不参与，只有 B 请求第 4–5 页
        assertEquals(2, requested.size)
        assertTrue(requested.all { it.startsWith(sourceB.api) })
        assertEquals(setOf(4, 5), requested.map { pageOf(it)!! }.toSet())
    }

    @Test
    fun newSearchCancelsInFlightLoadMoreAndIgnoresLateResult() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        api.handle(sourceA) { url ->
            val keyword = keywordOf(url) ?: error("unexpected url $url")
            val page = pageOf(url) ?: error("unexpected url $url")
            if (keyword == "y") {
                pageJson(1, entry("新搜索影片", "new"))
            } else {
                when (page) {
                    1 -> pageJson(9, entry("旧一", "o1"))
                    2 -> pageJson(9, entry("旧二", "o2"))
                    3 -> pageJson(9, entry("旧三", "o3"))
                    4, 5 -> {
                        try {
                            gate.await()
                        } catch (_: CancellationException) {
                            cancelled = true
                        }
                        pageJson(9, entry("迟到影片", "late-$page"))
                    }
                    else -> error("unexpected page $page")
                }
            }
        }
        val controller = controller(api, listOf(sourceA))
        controller.search("x")
        assertEquals(3, controller.state.value.aggregate!!.groups.single().loadedPages)

        controller.loadMore()
        assertTrue(controller.state.value.loadingMore)

        controller.search("y")
        assertTrue(cancelled)
        val afterNewSearch = controller.state.value
        assertFalse(afterNewSearch.searching)
        assertFalse(afterNewSearch.loadingMore)
        assertEquals("y", afterNewSearch.keyword)
        val newGroup = afterNewSearch.aggregate!!.groups.single()
        assertEquals(1, newGroup.pageCount)
        assertEquals(1, newGroup.loadedPages)
        assertEquals(listOf("新搜索影片"), newGroup.movies.map { it.title })
        assertFalse(afterNewSearch.canLoadMore)

        gate.complete(Unit)
        runCurrent()
        val after = controller.state.value
        assertFalse(after.loadingMore)
        assertEquals("y", after.keyword)
        assertEquals(listOf("新搜索影片"), after.aggregate!!.groups.single().movies.map { it.title })
    }

    @Test
    fun clearSearchCancelsInFlightLoadMoreAndResetsState() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        api.handle(sourceA) { url ->
            val page = pageOf(url) ?: error("unexpected url $url")
            when (page) {
                1 -> pageJson(9, entry("一", "o1"))
                2 -> pageJson(9, entry("二", "o2"))
                3 -> pageJson(9, entry("三", "o3"))
                4, 5 -> {
                    try {
                        gate.await()
                    } catch (_: CancellationException) {
                        cancelled = true
                    }
                    pageJson(9, entry("迟到影片", "late-$page"))
                }
                else -> error("unexpected page $page")
            }
        }
        val controller = controller(api, listOf(sourceA))
        controller.search("x")
        controller.loadMore()
        assertTrue(controller.state.value.loadingMore)

        controller.clearSearch()

        val cleared = controller.state.value
        assertTrue(cancelled)
        assertNull(cleared.aggregate)
        assertFalse(cleared.searching)
        assertFalse(cleared.loadingMore)
        assertEquals("", cleared.keyword)
        assertFalse(cleared.canLoadMore)

        gate.complete(Unit)
        runCurrent()
        val after = controller.state.value
        assertNull(after.aggregate)
        assertFalse(after.loadingMore)
        assertEquals("", after.keyword)
    }

    @Test
    fun failedSourceDoesNotParticipateInLoadMoreAndFailurePanelUnaffected() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA, sourceB))
        api.fail(sourceA, HttpStatusException(503, sourceA.api))
        api.handlePages(
            sourceB,
            (1..6).associateWith { pg -> pageJson(6, entry("B$pg", "b$pg")) },
        )
        val controller = controller(api, listOf(sourceA, sourceB))

        controller.search("x")
        val afterSearch = controller.state.value
        val failedA = afterSearch.aggregate!!.groups.first { it.source == sourceA }
        assertTrue(failedA.failed)
        assertEquals(SourceFailureReason.HttpError, failedA.failureReason)
        assertEquals(0, failedA.pageCount)
        assertEquals(0, failedA.loadedPages)
        assertTrue(afterSearch.canLoadMore)
        assertEquals(listOf(sourceA), afterSearch.failedSources.map { it.source })

        val before = api.fetchedUrls.size
        controller.loadMore()

        val after = controller.state.value
        assertFalse(after.loadingMore)
        val aAfter = after.aggregate!!.groups.first { it.source == sourceA }
        assertEquals(failedA, aAfter)
        assertTrue(aAfter.movies.isEmpty())
        assertEquals(listOf(sourceA), after.failedSources.map { it.source })
        assertEquals(5, after.aggregate!!.groups.first { it.source == sourceB }.loadedPages)
        val requested = api.fetchedUrls.drop(before)
        assertTrue(requested.all { it.startsWith(sourceB.api) })
        assertEquals(setOf(4, 5), requested.map { pageOf(it)!! }.toSet())
        assertEquals(emptyList<SearchMovie>(), aAfter.movies)
    }

    @Test
    fun loadMoreIgnoredGuardsDoNotRequestPages() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        val gate = CompletableDeferred<Unit>()
        var firstPageStarted = false
        api.handle(sourceA) { url ->
            val page = pageOf(url) ?: error("unexpected url $url")
            if (page == 1 && !firstPageStarted) {
                firstPageStarted = true
                gate.await()
            }
            pageJson(1, entry("片$page", "m$page"))
        }
        val controller = controller(api, listOf(sourceA))

        controller.loadMore() // 尚未搜索
        assertFalse(controller.state.value.loadingMore)
        assertTrue(api.fetchedUrls.isEmpty())

        controller.search("x")
        val searching = controller.state.value
        assertTrue(searching.searching)
        assertFalse(searching.loadingMore)
        controller.loadMore() // 搜索中忽略
        assertFalse(controller.state.value.loadingMore)
        assertEquals(1, api.fetchedUrls.size)

        gate.complete(Unit)
        runCurrent()
        val done = controller.state.value
        assertFalse(done.searching)
        assertFalse(done.canLoadMore) // pageCount = 1，到底
        val before = api.fetchedUrls.size
        controller.loadMore() // 无可加载源忽略
        assertEquals(before, api.fetchedUrls.size)
        assertFalse(controller.state.value.loadingMore)
    }

    @Test
    fun retryRestoredSourceUsesFirstScreenCursorAndBecomesLoadable() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA, sourceB))
        var aAttempt = 0
        api.handle(sourceA) { url ->
            val page = pageOf(url) ?: error("unexpected url $url")
            if (page == 1 && aAttempt == 0) {
                aAttempt++
                throw HttpStatusException(503, url)
            }
            pageJson(6, entry("A$page", "a$page"))
        }
        api.handlePages(sourceB, mapOf(1 to pageJson(1, entry("B1", "b1"))))
        val controller = controller(api, listOf(sourceA, sourceB))

        controller.search("x")
        assertFalse(controller.state.value.canLoadMore)
        assertTrue(controller.state.value.aggregate!!.groups.first { it.source == sourceA }.failed)

        controller.retrySource(sourceA)
        val afterRetry = controller.state.value
        assertFalse(afterRetry.searching)
        val recovered = afterRetry.aggregate!!.groups.first { it.source == sourceA }
        assertFalse(recovered.failed)
        assertEquals(6, recovered.pageCount)
        assertEquals(3, recovered.loadedPages)
        assertTrue(afterRetry.canLoadMore)

        controller.loadMore()
        val afterLoadMore = controller.state.value
        assertFalse(afterLoadMore.loadingMore)
        assertEquals(5, afterLoadMore.aggregate!!.groups.first { it.source == sourceA }.loadedPages)
        assertEquals(
            listOf("B1"),
            afterLoadMore.aggregate!!.groups.first { it.source == sourceB }.movies.map { it.title },
        )
    }

    @Test
    fun loadMoreStopsAtTenPageCapInFourBatches() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        api.handle(sourceA) { url ->
            val page = pageOf(url) ?: error("unexpected url $url")
            pageJson(20, entry("第${page}页", "p$page"))
        }
        val controller = controller(api, listOf(sourceA))

        controller.search("x")
        assertEquals(3, controller.state.value.aggregate!!.groups.single().loadedPages)
        assertEquals(listOf(1, 2, 3), api.fetchedUrls.map { pageOf(it)!! })

        val expectedBatches = listOf(listOf(4, 5), listOf(6, 7), listOf(8, 9), listOf(10))
        expectedBatches.forEachIndexed { index, expectedPages ->
            val before = api.fetchedUrls.size
            controller.loadMore()
            val state = controller.state.value
            assertFalse(state.loadingMore)
            val group = state.aggregate!!.groups.single()
            assertEquals(expectedPages.last(), group.loadedPages)
            assertEquals(expectedPages, api.fetchedUrls.drop(before).map { pageOf(it)!! })
            assertEquals(index != expectedBatches.lastIndex, state.canLoadMore)
        }
        assertFalse(controller.state.value.aggregate!!.canLoadMore())
        val before = api.fetchedUrls.size
        controller.loadMore()
        assertEquals(before, api.fetchedUrls.size)
    }

    @Test
    fun newCardsAreInsertedByExistingRelevanceOrderWithStableKeys() = runTest {
        val api = SearchControllerTestSupport.SwitchableSourceApi(listOf(sourceA))
        api.handlePages(
            sourceA,
            mapOf(
                1 to pageJson(4, entry("凡人修仙传", "a1")),
                2 to pageJson(4, entry("填充二", "f2")),
                3 to pageJson(4, entry("填充三", "f3")),
                4 to pageJson(4, entry("凡人", "exact")),
            ),
        )
        val controller = controller(api, listOf(sourceA))

        controller.search("凡人")
        val before = controller.state.value
        assertEquals(listOf("凡人修仙传"), before.visibleMovies.map { it.title })
        val existingKey = before.visibleMovies.single().key

        controller.loadMore()

        val after = controller.state.value
        assertFalse(after.loadingMore)
        // 新卡片按现有相关性排序插入（完全匹配 100 > 前缀匹配 80）
        assertEquals(listOf("凡人", "凡人修仙传"), after.visibleMovies.map { it.title })
        assertEquals(existingKey, after.visibleMovies.first { it.title == "凡人修仙传" }.key)
    }
}
