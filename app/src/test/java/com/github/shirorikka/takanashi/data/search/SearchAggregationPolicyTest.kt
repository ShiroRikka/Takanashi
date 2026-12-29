package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchAggregationPolicyTest {

    private fun source(id: String) = PlaySource(ruleId = id, name = id, api = "https://$id.example.test/api")

    private fun movie(title: String, vodId: String = "v", episodes: Int = 1) = SearchMovie(
        title = title,
        posterUrl = null,
        vodId = vodId,
        episodeCount = episodes,
    )

    @Test
    fun defaultEntryOnlyChoosesEntriesWithVodIdAndFallsBackWhenNoneHasDetail() {
        val a = source("a"); val b = source("b"); val c = source("c")
        val card = SearchAggregation.aggregate(
            listOf(
                SourceSearchResult(a, listOf(movie("片", vodId = "", episodes = 99))),
                SourceSearchResult(b, listOf(movie("片", vodId = "b1", episodes = 5))),
                SourceSearchResult(c, listOf(movie("片", vodId = "c1", episodes = 8))),
            ),
            sourceOrder = listOf(a, b, c),
        ).single()
        assertEquals(c, card.defaultEntry.source)

        val noneDetail = SearchAggregation.aggregate(
            listOf(
                SourceSearchResult(a, listOf(movie("片", vodId = "", episodes = 3))),
                SourceSearchResult(b, listOf(movie("片", vodId = "", episodes = 9))),
            ),
            sourceOrder = listOf(a, b),
        ).single()
        assertEquals(b, noneDetail.defaultEntry.source)
        assertTrue(noneDetail.openTarget().candidates.isEmpty())
    }

    @Test
    fun openEntryFallsBackToDefaultWhenFilteredEntryHasNoVodIdAndOpenTargetCarriesPosterCandidates() {
        val a = source("a"); val b = source("b"); val c = source("c")
        val posterA = "https://img.example.test/a.jpg"
        val posterB = "https://img.example.test/b.jpg"
        val card = SearchAggregation.aggregate(
            listOf(
                SourceSearchResult(a, listOf(SearchMovie("片", posterA, vodId = "a1", episodeCount = 9))),
                SourceSearchResult(b, listOf(SearchMovie("片", posterB, vodId = "b1", episodeCount = 4))),
                SourceSearchResult(c, listOf(SearchMovie("片", posterB, vodId = "", episodeCount = 20))),
            ),
            sourceOrder = listOf(a, b, c),
        ).single()

        assertEquals(a, card.openEntry(null).source)
        assertEquals(a, card.openEntry(c).source)
        assertEquals(b, card.openEntry(b).source)

        val target = card.openTarget(c)
        assertEquals(a, target.entry.source)
        assertEquals(listOf("b1"), target.candidates.map { it.vodId })
        assertEquals(listOf(posterA, posterB), target.posterCandidates)
        assertEquals(listOf(posterA, posterB), card.posterCandidates)
    }

    @Test
    fun exactMatchKeepsCardWhenAnySourceTitleMatchesQuery() {
        val a = source("a"); val b = source("b")
        val card = AggregatedMovie(
            key = "k",
            title = "别的名字",
            posterUrl = null,
            year = null,
            remarks = null,
            episodeCount = 1,
            sources = listOf(
                AggregatedSource(a, movie("别的名字", vodId = "a1")),
                AggregatedSource(b, movie("目标 影片", vodId = "b1")),
            ),
        )
        val filtered = SearchRelevance.sortAndFilter(
            listOf(card),
            query = "目标",
            exactMatch = true,
            currentYear = 2026,
        )
        assertEquals(listOf(card), filtered)
        val filteredNone = SearchRelevance.sortAndFilter(
            listOf(card),
            query = "不存在",
            exactMatch = true,
            currentYear = 2026,
        )
        assertTrue(filteredNone.isEmpty())
        assertFalse(
            SearchRelevance.sortAndFilter(
                listOf(card),
                query = "不存在",
                exactMatch = false,
                currentYear = 2026,
            ).isEmpty(),
        )
    }

    @Test
    fun exactMatchUsesEnhancedTitleNormalization() {
        val a = source("a")
        val card = AggregatedMovie(
            key = "k",
            title = "Spider-Man",
            posterUrl = null,
            year = null,
            remarks = null,
            episodeCount = 1,
            sources = listOf(AggregatedSource(a, movie("Spider-Man", vodId = "a1"))),
        )
        // 规整后 "spiderman"：连字符/大小写/全角差异不再影响匹配
        assertEquals(
            listOf(card),
            SearchRelevance.sortAndFilter(listOf(card), query = "spider man", exactMatch = true, currentYear = 2026),
        )
        assertEquals(
            listOf(card),
            SearchRelevance.sortAndFilter(listOf(card), query = "ＳＰＩＤＥＲ－ＭＡＮ", exactMatch = true, currentYear = 2026),
        )
        assertTrue(
            SearchRelevance.sortAndFilter(listOf(card), query = "1/2", exactMatch = true, currentYear = 2026).isEmpty(),
        )
    }

    @Test
    fun blankOrPurePunctuationQueryKeepsAllCardsWhenExactMatchIsOn() {
        val a = source("a")
        val card = AggregatedMovie(
            key = "k",
            title = "无关影片",
            posterUrl = null,
            year = null,
            remarks = null,
            episodeCount = 1,
            sources = listOf(AggregatedSource(a, movie("无关影片", vodId = "a1"))),
        )
        for (query in listOf("", "  ", "？！", "--")) {
            assertEquals(
                "query=$query",
                listOf(card),
                SearchRelevance.sortAndFilter(listOf(card), query = query, exactMatch = true, currentYear = 2026),
            )
        }
    }

    @Test
    fun purePunctuationTitlesAreDroppedFromAggregation() {
        val a = source("a"); val b = source("b")
        val cards = SearchAggregation.aggregate(
            listOf(
                SourceSearchResult(a, listOf(movie("？！", vodId = "a1"), movie("--", vodId = "a2"))),
                SourceSearchResult(b, listOf(movie("影片", vodId = "b1"))),
            ),
            sourceOrder = listOf(a, b),
        )
        assertEquals(listOf("影片"), cards.map { it.title })
        assertEquals(1, cards.single().sourceCount)
    }

    @Test
    fun aggregatedCardDisplayTitleStaysOriginalTrimmedNotNormalized() {
        val a = source("a"); val b = source("b")
        val card = SearchAggregation.aggregate(
            listOf(
                SourceSearchResult(a, listOf(SearchMovie("  Spider-Man  ", null, vodId = "a1", episodeCount = 1))),
                SourceSearchResult(b, listOf(SearchMovie("Spider Man", null, vodId = "b1", episodeCount = 1))),
            ),
            sourceOrder = listOf(a, b),
        ).single()
        assertEquals(2, card.sourceCount)
        // 展示仍用原文（去首尾空白），不展示规整结果
        assertEquals("Spider-Man", card.title)
    }
}
