package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.source.HttpStatusException
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.source.SourceApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多页合并与搜索缓存（ADR-0004 / 地图 #159 / 票 #164）：
 * - 第 1 页立即发射，按 `pagecount` 并发补抓第 2..min(pagecount, 3) 页并按页码合并；
 * - 非空 `vod_id` 跨页去重（保留首次出现），空 `vod_id` 条目不合并；
 * - 后续页失败/超时忽略，不把整源标记失败；旧 `?wd=` 回退页不触发分页；
 * - `SourceSearchResult` 每次发射携带 `pageCount` / `loadedPages`（首屏后 `min(pageCount, 3)`）；
 * - `loadMore` 只请求本批未加载页，复用页级缓存，批内按页码升序去重并忽略失败页；
 * - 成功页结果按 TTL 缓存（跳搜索与重试、加载更多复用），失败不缓存。
 */
class SearchRepositoryPagingAndCacheTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")

    private fun pageUrl(api: String, keyword: String = "x", page: Int) =
        "$api?ac=videolist&wd=$keyword&pg=$page"

    private fun legacyUrl(api: String, keyword: String = "x") = "$api?wd=$keyword"

    private fun entry(
        title: String,
        id: String = title,
        pageUrl: String = "https://cdn.example/$id.m3u8",
    ) = """{"vod_name":"$title","vod_id":"$id","vod_pic":"https://pic.example/$id.jpg","vod_play_from":"m3u8","vod_play_url":"第01集${'$'}$pageUrl"}"""

    private fun page(pageCount: Int, vararg entries: String): String =
        """{"code":1,"pagecount":$pageCount,"list":[${entries.joinToString(",")}]}"""

    @Test
    fun fetchesAdditionalPagesUpToPageCountMergesByPageOrderAndDeduplicatesVodId() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                pageUrl(sourceA.api, page = 1) to page(9, entry("一", "1"), entry("二", "2"), entry("无ID一", "")),
                // 第 3 页先返回、第 2 页后返回：合并仍按页码顺序并跨页去重（重复 id "2" 只保留第 1 页条目）
                pageUrl(sourceA.api, page = 2) to page(9, entry("二重复", "2"), entry("三", "3"), entry("无ID二", "")),
                pageUrl(sourceA.api, page = 3) to page(9, entry("四", "4")),
            ),
            delaysMillis = mapOf(
                pageUrl(sourceA.api, page = 2) to 1_000L,
                pageUrl(sourceA.api, page = 3) to 100L,
            ),
        )
        val repository = SearchRepository(api)

        val snapshots = repository.search(listOf(sourceA), "x").toList()
        val final = snapshots.last().groups.single()

        assertFalse(final.failed)
        assertNull(final.failureReason)
        assertEquals(9, final.pageCount)
        assertEquals(3, final.loadedPages)
        assertTrue(final.canLoadMore)
        assertEquals(
            listOf("一", "二", "无ID一", "三", "无ID二", "四"),
            final.movies.map { it.title },
        )
        assertEquals("二", final.movies[1].title)
        // pagecount=9 被上限 3 页截断：只请求第 1、2、3 页，不请求第 4 页
        assertEquals(
            setOf(
                pageUrl(sourceA.api, page = 1),
                pageUrl(sourceA.api, page = 2),
                pageUrl(sourceA.api, page = 3),
            ),
            api.fetchedUrls.toSet(),
        )
        assertEquals(3, api.fetchedUrls.size)
        // 逐步发射：先第 1 页 3 条，随后第 3 页先到合入 1 条，最后第 2 页到达补齐
        val movieTitlesOverTime = snapshots
            .filter { it.groups.isNotEmpty() }
            .map { snapshot -> snapshot.groups.single().movies.map { movie -> movie.title } }
        assertEquals(listOf("一", "二", "无ID一"), movieTitlesOverTime.first())
        assertTrue(movieTitlesOverTime.contains(listOf("一", "二", "无ID一", "四")))
        assertEquals(listOf("一", "二", "无ID一", "三", "无ID二", "四"), movieTitlesOverTime.last())
        // 每次渐进发射（含第 2–3 页增量）都带上当前 pageCount / loadedPages，首屏后停在 min(9, 3)
        assertTrue(snapshots.drop(1).all { it.groups.single().pageCount == 9 })
        assertEquals(1, snapshots.drop(1).first().groups.single().loadedPages)
        assertEquals(3, snapshots.last().groups.single().loadedPages)
        assertTrue(snapshots.drop(1).all { it.groups.single().loadedPages in 1..3 })
        // completed 始终统计已返回第 1 页的源数，不因后续页更新增长（首帧为初始进度 0/1）
        assertEquals(0, snapshots.first().completed)
        assertTrue(snapshots.drop(1).all { it.completed == 1 && it.total == 1 })
    }

    @Test
    fun pageCountOneDoesNotFetchAdditionalPages() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                pageUrl(sourceA.api, page = 1) to page(1, entry("单片", "1")),
            ),
        )
        val repository = SearchRepository(api)

        val group = repository.search(listOf(sourceA), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertEquals(listOf("单片"), group.movies.map { it.title })
        assertEquals(1, group.pageCount)
        assertEquals(1, group.loadedPages)
        assertFalse(group.canLoadMore)
        assertEquals(listOf(pageUrl(sourceA.api, page = 1)), api.fetchedUrls)
    }

    @Test
    fun firstScreenLoadedPagesIsMinOfPageCountAndThree() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                pageUrl(sourceA.api, page = 1) to page(2, entry("一", "1")),
                pageUrl(sourceA.api, page = 2) to page(2, entry("二", "2")),
            ),
        )
        val repository = SearchRepository(api)

        val group = repository.search(listOf(sourceA), "x").toList().last().groups.single()

        assertEquals(2, group.pageCount)
        assertEquals(2, group.loadedPages)
        assertFalse(group.canLoadMore)
        assertEquals(setOf(pageUrl(sourceA.api, page = 1), pageUrl(sourceA.api, page = 2)), api.fetchedUrls.toSet())
    }

    @Test
    fun loadMoreFetchesOnlyRequestedPagesInPageOrderAndDeduplicatesWithinBatch() = runTest {
        val p4 = pageUrl(sourceA.api, page = 4)
        val p5 = pageUrl(sourceA.api, page = 5)
        val api = ScriptedSourceApi(
            responses = mapOf(
                p4 to page(9, entry("四", "4"), entry("无ID四", "")),
                p5 to page(9, entry("四重复", "4"), entry("五", "5"), entry("无ID五", "")),
            ),
            // 第 5 页先返回，合并仍按页码升序（第 4 页条目优先）
            delaysMillis = mapOf(
                p4 to 1_000L,
                p5 to 100L,
            ),
        )
        val repository = SearchRepository(api)

        val added = repository.loadMore(sourceA, "x", fromPage = 4, toPage = 5)

        assertEquals(listOf("四", "无ID四", "五", "无ID五"), added.map { it.title })
        assertEquals(setOf(p4, p5), api.fetchedUrls.toSet())
        assertEquals(2, api.fetchedUrls.size)
    }

    @Test
    fun loadMoreReusesPageCacheWithoutReRequestingCachedPages() = runTest {
        val responses = mapOf(
            pageUrl(sourceA.api, "x", page = 1) to page(5, entry("一", "1")),
            pageUrl(sourceA.api, "x", page = 2) to page(5, entry("二", "2")),
            pageUrl(sourceA.api, "x", page = 3) to page(5, entry("三", "3")),
            pageUrl(sourceA.api, "x", page = 4) to page(5, entry("四", "4")),
            pageUrl(sourceA.api, "x", page = 5) to page(5, entry("五", "5")),
        )
        var calls = 0
        val countingApi = object : SourceApi {
            override suspend fun fetch(url: String): String {
                calls++
                return responses[url] ?: throw IllegalStateException("unexpected url $url")
            }
        }
        val repository = SearchRepository(countingApi)

        val firstScreen = repository.search(listOf(sourceA), "x").toList().last().groups.single()
        assertEquals(3, firstScreen.loadedPages)
        assertEquals(3, calls) // 首屏已抓并缓存第 1–3 页

        // 请求已缓存的第 2–3 页（加载更多区间包含已缓存页）：不重发请求
        val cached = repository.loadMore(sourceA, "x", fromPage = 2, toPage = 3)
        assertEquals(listOf("二", "三"), cached.map { it.title })
        assertEquals(3, calls)

        // 未加载的第 4–5 页才发请求；再次加载同一批命中缓存不重发
        val added = repository.loadMore(sourceA, "x", fromPage = 4, toPage = 5)
        assertEquals(listOf("四", "五"), added.map { it.title })
        assertEquals(5, calls)
        val cachedAgain = repository.loadMore(sourceA, "x", fromPage = 4, toPage = 5)
        assertEquals(listOf("四", "五"), cachedAgain.map { it.title })
        assertEquals(5, calls)
    }

    @Test
    fun loadMoreIgnoresFailedPageWithoutMarkingSourceFailedAndDoesNotCacheFailure() = runTest {
        val p4 = pageUrl(sourceA.api, page = 4)
        val p5 = pageUrl(sourceA.api, page = 5)
        var p4Calls = 0
        val api = object : SourceApi {
            override suspend fun fetch(url: String): String = when (url) {
                p4 -> {
                    p4Calls++
                    throw HttpStatusException(503, url)
                }
                p5 -> page(9, entry("五", "5"))
                else -> throw IllegalStateException("unexpected url $url")
            }
        }
        val repository = SearchRepository(api)

        val added = repository.loadMore(sourceA, "x", fromPage = 4, toPage = 5)

        // 本批失败页忽略，仅保留成功页内容
        assertEquals(listOf("五"), added.map { it.title })
        assertEquals(1, p4Calls)
        // 失败页不缓存：再次请求同一页仍会真实发请求
        assertTrue(repository.loadMore(sourceA, "x", fromPage = 4, toPage = 4).isEmpty())
        assertEquals(2, p4Calls)
    }

    @Test
    fun loadMoreStopsAtTenPagesCap() = runTest {
        val responses = (1..10).associate { pg ->
            pageUrl(sourceA.api, page = pg) to page(20, entry("第${pg}页", "$pg"))
        }
        val api = ScriptedSourceApi(responses = responses)
        val repository = SearchRepository(api)

        var group = repository.search(listOf(sourceA), "x").toList().last().groups.single()
        assertEquals(20, group.pageCount)
        assertEquals(3, group.loadedPages)
        assertTrue(group.canLoadMore)

        var batches = 0
        while (group.canLoadMore) {
            val from = group.loadedPages + 1
            val to = minOf(from + SearchRepository.LOAD_MORE_PAGE_BATCH - 1, group.pageCount, SearchRepository.LOAD_MORE_MAX_PAGES)
            val added = repository.loadMore(sourceA, "x", from, to)
            group = group.copy(
                movies = mergeLoadedMovies(group.movies, added),
                loadedPages = to,
            )
            batches++
        }

        // 首屏 3 页后四批：4–5、6–7、8–9、10
        assertEquals(4, batches)
        assertEquals(10, group.loadedPages)
        assertFalse(group.canLoadMore)
        assertEquals(10, api.fetchedUrls.size)
        assertTrue(api.fetchedUrls.none { it.contains("pg=11") })
    }

    @Test
    fun laterPageFailureIsIgnoredWithoutMarkingSourceFailed() = runTest {
        val p1 = pageUrl(sourceA.api, page = 1)
        val p2 = pageUrl(sourceA.api, page = 2)
        val p3 = pageUrl(sourceA.api, page = 3)
        val api = ScriptedSourceApi(
            responses = mapOf(
                p1 to page(3, entry("一", "1")),
                p2 to "不是 JSON{{{",
                p3 to page(3, entry("三", "3")),
            ),
            failures = mapOf(
                p2 to HttpStatusException(503, p2),
            ),
        )
        val repository = SearchRepository(api)

        val group = repository.search(listOf(sourceA), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertNull(group.failureReason)
        // 第 2 页 HTTP 失败被忽略，保留第 1、3 页结果
        assertEquals(listOf("一", "三"), group.movies.map { it.title })
        // 失败页不重试：首屏游标仍推进到本批末页 min(3, 3)
        assertEquals(3, group.pageCount)
        assertEquals(3, group.loadedPages)
    }

    @Test
    fun laterPageTimeoutIsIgnoredWhileFirstPageResultSurvives() = runTest {
        val p1 = pageUrl(sourceA.api, page = 1)
        val p2 = pageUrl(sourceA.api, page = 2)
        val p3 = pageUrl(sourceA.api, page = 3)
        val api = ScriptedSourceApi(
            responses = mapOf(
                p1 to page(3, entry("一", "1")),
                p2 to page(3, entry("二", "2")),
                p3 to page(3, entry("三", "3")),
            ),
            delaysMillis = mapOf(
                p2 to 30_000L,
                p3 to 100L,
            ),
        )
        val repository = SearchRepository(api, timeoutMillis = 8_000L)

        val group = repository.search(listOf(sourceA), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertEquals(listOf("一", "三"), group.movies.map { it.title })
    }

    @Test
    fun legacyFallbackDoesNotTriggerAdditionalPagesEvenWhenPageCountIsPresent() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                pageUrl(sourceA.api, page = 1) to """{"code":1,"pagecount":5,"list":[]}""",
                legacyUrl(sourceA.api) to page(5, entry("旧契约影片", "9")),
            ),
        )
        val repository = SearchRepository(api)

        val group = repository.search(listOf(sourceA), "x").toList().last().groups.single()

        assertFalse(group.failed)
        assertEquals(listOf("旧契约影片"), group.movies.map { it.title })
        // 旧契约回退源不分页：pageCount = 1 / loadedPages = 1，不可加载更多
        assertEquals(1, group.pageCount)
        assertEquals(1, group.loadedPages)
        assertFalse(group.canLoadMore)
        // 仅第 1 页主请求 + 旧契约回退，不请求 pg=2
        assertEquals(
            listOf(pageUrl(sourceA.api, page = 1), legacyUrl(sourceA.api)),
            api.fetchedUrls,
        )
    }

    @Test
    fun successfulPagesAreCachedWithinTtlAndRefetchedAfterExpiry() = runTest {
        val p1 = pageUrl(sourceA.api, page = 1)
        val p2 = pageUrl(sourceA.api, page = 2)
        val api = ScriptedSourceApi(
            responses = mapOf(
                p1 to page(2, entry("一", "1")),
                p2 to page(2, entry("二", "2")),
            ),
        )
        var now = 1_000L
        val repository = SearchRepository(api, nowMillis = { now }, cacheTtlMillis = 10_000L)

        val first = repository.search(listOf(sourceA), "x").toList().last().groups.single()
        assertEquals(listOf("一", "二"), first.movies.map { it.title })
        assertEquals(setOf(p1, p2), api.fetchedUrls.toSet())

        // TTL 内重复搜索：第 1 页与后续页均命中缓存，不再发起网络请求
        val requestedBefore = api.fetchedUrls.size
        now += 9_999L
        val cached = repository.search(listOf(sourceA), "x").toList().last().groups.single()
        assertEquals(listOf("一", "二"), cached.movies.map { it.title })
        assertEquals(requestedBefore, api.fetchedUrls.size)

        // 过期后重新请求
        now += 2L
        repository.search(listOf(sourceA), "x").toList()
        assertEquals(requestedBefore + 2, api.fetchedUrls.size)
    }

    @Test
    fun successfulEmptyResultIsCachedButFailureIsNot() = runTest {
        val p1 = pageUrl(sourceA.api, page = 1)
        val failingApi = object : SourceApi {
            var calls = 0
            override suspend fun fetch(url: String): String {
                calls++
                if (calls == 1) throw HttpStatusException(503, url)
                return page(1, entry("恢复影片", "1"))
            }
        }
        val repository = SearchRepository(failingApi)

        val failed = repository.querySource(sourceA, "x")
        assertTrue(failed.failed)
        val recovered = repository.querySource(sourceA, "x")
        assertFalse(recovered.failed)
        assertEquals(listOf("恢复影片"), recovered.movies.map { it.title })
        assertEquals(2, failingApi.calls)

        // 成功结果已缓存：再次查询不再请求
        val cached = repository.querySource(sourceA, "x")
        assertEquals(listOf("恢复影片"), cached.movies.map { it.title })
        assertEquals(2, failingApi.calls)

        // 成功空结果（主契约 list 为空 + 旧契约也为空）同样只缓存一次
        val emptyApi = ScriptedSourceApi(
            responses = mapOf(
                pageUrl(sourceA.api, "y", page = 1) to """{"code":1,"list":[]}""",
                legacyUrl(sourceA.api, "y") to """{"code":1,"list":[]}""",
            ),
        )
        val emptyRepository = SearchRepository(emptyApi)
        emptyRepository.search(listOf(sourceA), "y").toList()
        emptyRepository.search(listOf(sourceA), "y").toList()
        assertEquals(
            listOf(pageUrl(sourceA.api, "y", page = 1), legacyUrl(sourceA.api, "y")),
            emptyApi.fetchedUrls,
        )
    }

    @Test
    fun failedLaterPageIsNotCachedAndRetryRefetchesIt() = runTest {
        val p1 = pageUrl(sourceA.api, page = 1)
        val p2 = pageUrl(sourceA.api, page = 2)
        var p2Calls = 0
        val api = object : SourceApi {
            override suspend fun fetch(url: String): String = when (url) {
                p1 -> page(2, entry("一", "1"))
                p2 -> {
                    p2Calls++
                    if (p2Calls == 1) throw HttpStatusException(503, url)
                    page(2, entry("二", "2"))
                }
                else -> throw IllegalStateException("unexpected url $url")
            }
        }
        val repository = SearchRepository(api)

        val first = repository.search(listOf(sourceA), "x").toList().last().groups.single()
        assertEquals(listOf("一"), first.movies.map { it.title })

        // 单源重试：第 1 页命中缓存，失败的第 2 页重新请求
        val retried = repository.querySource(sourceA, "x")
        assertFalse(retried.failed)
        assertEquals(listOf("一", "二"), retried.movies.map { it.title })
        assertEquals(2, p2Calls)
    }

    @Test
    fun retryReplacesSourceGroupInPlaceWithAllPages() = runTest {
        val p1 = pageUrl(sourceA.api, page = 1)
        var attempt = 0
        val api = object : SourceApi {
            override suspend fun fetch(url: String): String = when (url) {
                p1 -> {
                    attempt++
                    if (attempt == 1) throw HttpStatusException(503, url)
                    page(2, entry("重试一", "1"))
                }
                pageUrl(sourceA.api, page = 2) -> page(2, entry("重试二", "2"))
                else -> throw IllegalStateException("unexpected url $url")
            }
        }
        val repository = SearchRepository(api)

        val failed = repository.search(listOf(sourceA), "x").toList().last().groups.single()
        assertTrue(failed.failed)

        val recovered = repository.querySource(sourceA, "x")
        assertFalse(recovered.failed)
        assertEquals(listOf("重试一", "重试二"), recovered.movies.map { it.title })
    }
}
