package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索聚合模型测试：单源结果的成功/失败不变量、单源重试后
 * 用新结果原位替换聚合快照中的该源条目（其余源与进度字段不变）、
 * 加载更多的分页游标与跨批去重纯函数 [mergeLoadedMovies]。
 */
class SearchAggregateTest {

    private val sourceA = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")
    private val sourceB = PlaySource(ruleId = "https://b.example/api.php/provide/vod", name = "源B", api = "https://b.example/api.php/provide/vod")

    private fun movie(title: String) = SearchMovie(title = title, posterUrl = null, episodeCount = 1)

    private fun movieWithId(id: String, title: String = "影片-$id", year: String? = null) =
        SearchMovie(title = title, posterUrl = null, vodId = id, year = year, episodeCount = 1)

    @Test
    fun failedResultCarriesReasonAndNoMoviesWhileSuccessHasNoReason() {
        val failed = SourceSearchResult.failed(sourceA, SourceFailureReason.Timeout)
        assertTrue(failed.failed)
        assertEquals(SourceFailureReason.Timeout, failed.failureReason)
        assertTrue(failed.movies.isEmpty())
        // 失败源分页游标 0 / 0，不可加载更多
        assertEquals(0, failed.pageCount)
        assertEquals(0, failed.loadedPages)
        assertFalse(failed.canLoadMore)

        val ok = SourceSearchResult(source = sourceA, movies = listOf(movie("影片")))
        assertFalse(ok.failed)
        assertNull(ok.failureReason)
        // 默认值让既有构造点天然不可再加载
        assertEquals(1, ok.pageCount)
        assertEquals(1, ok.loadedPages)
        assertFalse(ok.canLoadMore)
    }

    @Test
    fun canLoadMoreWithoutFilterChecksAnyNonFailedGroupUpToTenPages() {
        val doneA = SourceSearchResult(sourceA, emptyList(), pageCount = 1, loadedPages = 1)
        val doneB = SourceSearchResult(sourceB, emptyList(), pageCount = 5, loadedPages = 5)
        assertFalse(SearchAggregate(groups = listOf(doneA, doneB), completed = 2, total = 2).canLoadMore())

        val loadableB = doneB.copy(loadedPages = 3)
        assertTrue(SearchAggregate(groups = listOf(doneA, loadableB), completed = 2, total = 2).canLoadMore())

        // 总上限 10 页：pageCount 超过 10 时 loadedPages 到 10 即到底
        val capped = SourceSearchResult(sourceB, emptyList(), pageCount = 20, loadedPages = 10)
        assertFalse(SearchAggregate(groups = listOf(capped), completed = 1, total = 1).canLoadMore())
        assertTrue(
            SearchAggregate(groups = listOf(capped.copy(loadedPages = 9)), completed = 1, total = 1).canLoadMore(),
        )
    }

    @Test
    fun canLoadMoreWithSourceFilterOnlyConsidersSelectedSource() {
        val doneA = SourceSearchResult(sourceA, emptyList(), pageCount = 1, loadedPages = 1)
        val loadableB = SourceSearchResult(sourceB, emptyList(), pageCount = 5, loadedPages = 3)
        val aggregate = SearchAggregate(groups = listOf(doneA, loadableB), completed = 2, total = 2)

        assertTrue(aggregate.canLoadMore())
        assertFalse(aggregate.canLoadMore(sourceA))
        assertTrue(aggregate.canLoadMore(sourceB))

        val sourceC = PlaySource(ruleId = "https://c.example/api.php/provide/vod", name = "源C", api = "https://c.example/api.php/provide/vod")
        assertFalse(aggregate.canLoadMore(sourceC))
    }

    @Test
    fun failedSourceIsIgnoredByCanLoadMore() {
        val failed = SourceSearchResult.failed(sourceA, SourceFailureReason.HttpError)
        val doneB = SourceSearchResult(sourceB, emptyList(), pageCount = 1, loadedPages = 1)
        val aggregate = SearchAggregate(groups = listOf(failed, doneB), completed = 2, total = 2)

        assertFalse(aggregate.canLoadMore())
        assertFalse(aggregate.canLoadMore(sourceA))
    }

    @Test
    fun mergeLoadedMoviesDeduplicatesNonEmptyVodIdFirstArrivalWinsAndKeepsEmptyIds() {
        data class MergeCase(
            val name: String,
            val existing: List<SearchMovie>,
            val added: List<SearchMovie>,
            val expected: List<SearchMovie>,
        )

        val existingOld = movieWithId("1", title = "旧条目", year = "2020")
        val addedNew = movieWithId("1", title = "新条目", year = "2024")
        val emptyExisting = movieWithId("", title = "空旧")
        val emptyAdded = movieWithId("", title = "空新")
        val movie2 = movieWithId("2", title = "条目二")
        val whitespaceExisting = movieWithId(" 3 ", title = "空白ID旧")
        val whitespaceAdded = movieWithId("3", title = "空白ID新")

        val cases = listOf(
            MergeCase("同 id 跨批先到先留且不覆盖旧字段", listOf(existingOld), listOf(addedNew), listOf(existingOld)),
            MergeCase("空 vod_id 全部保留", listOf(emptyExisting), listOf(emptyAdded), listOf(emptyExisting, emptyAdded)),
            MergeCase(
                "批内同 id 去重并保留混合顺序",
                listOf(existingOld, emptyExisting),
                listOf(addedNew, movie2, emptyAdded, movieWithId("2", title = "条目二重复")),
                listOf(existingOld, emptyExisting, movie2, emptyAdded),
            ),
            MergeCase(
                "vod_id 去首尾空白后视为同一 id",
                listOf(whitespaceExisting),
                listOf(whitespaceAdded, movie2),
                listOf(whitespaceExisting, movie2),
            ),
            MergeCase("空增量保留旧列表", listOf(existingOld), emptyList(), listOf(existingOld)),
            MergeCase("空旧列表保留增量顺序", emptyList(), listOf(emptyAdded, movie2), listOf(emptyAdded, movie2)),
        )

        cases.forEach { case ->
            assertEquals(case.name, case.expected, mergeLoadedMovies(case.existing, case.added))
        }
    }

    @Test
    fun withSourceResultReplacesOnlyTheMatchingGroupInPlace() {
        val failedA = SourceSearchResult.failed(sourceA, SourceFailureReason.NetworkError)
        val okB = SourceSearchResult(source = sourceB, movies = listOf(movie("B影片")))
        val aggregate = SearchAggregate(groups = listOf(failedA, okB), completed = 2, total = 2)

        val recoveredA = SourceSearchResult(source = sourceA, movies = listOf(movie("A影片")))
        val updated = aggregate.withSourceResult(recoveredA)

        // 原位替换：顺序、其他源、进度字段都不变
        assertEquals(listOf(recoveredA, okB), updated.groups)
        assertEquals(2, updated.completed)
        assertEquals(2, updated.total)
        assertTrue(updated.finished)
        // 原快照不可变
        assertEquals(listOf(failedA, okB), aggregate.groups)
        assertEquals(listOf(failedA), aggregate.failedGroups)
        assertTrue(updated.failedGroups.isEmpty())
    }

    @Test
    fun withSourceResultKeepsUnknownSourceSnapshotUnchanged() {
        val okA = SourceSearchResult(source = sourceA, movies = listOf(movie("A影片")))
        val aggregate = SearchAggregate(groups = listOf(okA), completed = 1, total = 1)

        val unknown = SourceSearchResult(source = sourceB, movies = listOf(movie("B影片")))
        val updated = aggregate.withSourceResult(unknown)

        assertEquals(aggregate, updated)
    }
}
