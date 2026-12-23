package com.github.shirorikka.takanashi.ui.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.search.SearchAggregate
import com.github.shirorikka.takanashi.data.search.SearchMovie
import com.github.shirorikka.takanashi.data.search.SourceFailureReason
import com.github.shirorikka.takanashi.data.search.SourceSearchResult
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 搜索状态中的非失败源分类（ADR-0004）：成功但返回 0 条的空结果源，与
 * 返回非空列表但整页 0 条命中关键词的疑似搜索不可用源；失败源不归入这两类。
 */
class SearchUiStateSourceStatusTest {

    private val okSource = PlaySource(ruleId = "https://ok.example/api.php/provide/vod", name = "正常源", api = "https://ok.example/api.php/provide/vod")
    private val emptySource = PlaySource(ruleId = "https://empty.example/api.php/provide/vod", name = "空源", api = "https://empty.example/api.php/provide/vod")
    private val suspiciousSource = PlaySource(ruleId = "https://sus.example/api.php/provide/vod", name = "疑似源", api = "https://sus.example/api.php/provide/vod")
    private val failedSource = PlaySource(ruleId = "https://fail.example/api.php/provide/vod", name = "失败源", api = "https://fail.example/api.php/provide/vod")
    private val unplayableSource = PlaySource(ruleId = "https://share.example/api.php/provide/vod", name = "无法播放源", api = "https://share.example/api.php/provide/vod")

    private fun movie(title: String) = SearchMovie(title = title, posterUrl = null, episodeCount = 1)

    private fun state(query: String = "凡人") = SearchUiState(
        keyword = query,
        aggregate = SearchAggregate(
            groups = listOf(
                SourceSearchResult(okSource, listOf(movie("凡人修仙传"), movie("其他影片"))),
                SourceSearchResult(emptySource, emptyList()),
                SourceSearchResult(suspiciousSource, listOf(movie("完全无关的影片"), movie("Another Show"))),
                SourceSearchResult.failed(failedSource, SourceFailureReason.Timeout),
            ),
            completed = 4,
            total = 4,
        ),
    )

    @Test
    fun emptyResultSourcesExcludeFailedAndNonEmptyGroups() {
        assertEquals(
            listOf(emptySource),
            state().emptyResultSources.map { it.source },
        )
    }

    @Test
    fun suspectedSourcesHaveNonEmptyMoviesWithNoKeywordMatchInAnyTitle() {
        assertEquals(
            listOf(suspiciousSource),
            state().suspectedSearchUnavailableSources.map { it.source },
        )
    }

    @Test
    fun keywordMatchUsesNormalizedTitleAndQuery() {
        val fullWidth = SearchUiState(
            keyword = "ＡＢＣ",
            aggregate = SearchAggregate(
                groups = listOf(
                    SourceSearchResult(okSource, listOf(movie("abc 2"))),
                    SourceSearchResult(suspiciousSource, listOf(movie("xyz"))),
                ),
                completed = 2,
                total = 2,
            ),
        )

        assertEquals(
            listOf(suspiciousSource),
            fullWidth.suspectedSearchUnavailableSources.map { it.source },
        )
    }

    @Test
    fun unplayableSourcesAreNonFailedGroupsWithOnlyUnplayableMovies() {
        val state = SearchUiState(
            keyword = "凡人",
            aggregate = SearchAggregate(
                groups = listOf(
                    SourceSearchResult(okSource, listOf(movie("凡人修仙传"))),
                    SourceSearchResult(
                        unplayableSource,
                        listOf(
                            SearchMovie(
                                title = "凡人修仙传",
                                posterUrl = null,
                                episodeCount = 0,
                                hasPlayableLines = false,
                            ),
                        ),
                    ),
                    SourceSearchResult.failed(failedSource, SourceFailureReason.Timeout),
                ),
                completed = 3,
                total = 3,
            ),
        )

        assertEquals(listOf(unplayableSource), state.unplayableSources.map { it.source })
        // 含无法播放条目的源不算空结果源，也不进入聚合卡片
        assertEquals(emptyList<PlaySource>(), state.emptyResultSources.map { it.source })
        assertEquals(listOf(okSource), state.aggregatedMovies.flatMap { card -> card.sources.map { it.source } })
    }

    @Test
    fun blankKeywordDoesNotClassifyAnySourceAsSuspicious() {
        val blank = SearchUiState(
            keyword = "  ",
            aggregate = SearchAggregate(
                groups = listOf(SourceSearchResult(suspiciousSource, listOf(movie("无关")))),
                completed = 1,
                total = 1,
            ),
        )

        assertEquals(emptyList<SourceSearchResult>(), blank.suspectedSearchUnavailableSources)
    }
}
