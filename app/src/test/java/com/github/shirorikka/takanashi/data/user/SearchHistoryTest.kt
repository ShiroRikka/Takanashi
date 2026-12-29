package com.github.shirorikka.takanashi.data.user

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 搜索历史纯函数契约（issue #28）：
 * - 记录时去首尾空白并忽略空白/纯标点关键词，新搜索排在最前；
 * - 按规整关键词（见 `GLOSSARY.md`「规整片名」：全角转半角、ASCII 小写、
 *   删全部空白与显式标点闭集）去重：重复搜索移到最前、
 *   展示用户最新输入的写法与时间；
 * - 最多保留 20 条；
 * - 按规整关键词移除单条、清空全部；读取损坏数据时清洗空白/重复/超限条目。
 */
class SearchHistoryTest {

    private fun keys(history: List<SearchHistoryEntry>): List<String> = history.map { it.keyword }

    @Test
    fun recordedSearchIsTrimmedAndPrependedToHistory() {
        val existing = listOf(SearchHistoryEntry("旧关键词", 100L))

        val updated = recordSearch(existing, "  凡人修仙传  ", 200L)

        assertEquals(
            listOf(
                SearchHistoryEntry("凡人修仙传", 200L),
                SearchHistoryEntry("旧关键词", 100L),
            ),
            updated,
        )
    }

    @Test
    fun blankKeywordsAreIgnored() {
        val existing = listOf(SearchHistoryEntry("凡人修仙传", 100L))

        assertEquals(existing, recordSearch(existing, "", 200L))
        assertEquals(existing, recordSearch(existing, "   \t\n ", 200L))
        assertEquals(existing, recordSearch(existing, "\u3000\u3000", 200L))
        assertEquals(emptyList<SearchHistoryEntry>(), recordSearch(emptyList(), "   ", 1L))
    }

    @Test
    fun duplicateSearchWithDifferentCaseFullWidthOrWhitespaceMovesToFrontAndKeepsLatestInput() {
        val history = listOf(
            SearchHistoryEntry("abc", 1L),
            SearchHistoryEntry("其他影片", 2L),
            SearchHistoryEntry("a b", 3L),
        )

        // 大小写不同：认作同一关键词，移到最前并保留最新输入
        val afterCase = recordSearch(history, "ABC", 10L)
        assertEquals(listOf("ABC", "其他影片", "a b"), keys(afterCase))
        assertEquals(10L, afterCase.first().searchedAtMillis)

        // 全角写法不同：同样去重
        val afterFullWidth = recordSearch(afterCase, "ＡＢＣ", 20L)
        assertEquals(listOf("ＡＢＣ", "其他影片", "a b"), keys(afterFullWidth))

        // 空白与标点差异：同样去重（"a  b" / "a b" 规整为 "ab"）
        val afterWhitespace = recordSearch(afterFullWidth, "  a   b  ", 30L)
        assertEquals(listOf("a   b", "ＡＢＣ", "其他影片"), keys(afterWhitespace))
        assertEquals(3, afterWhitespace.size)
    }

    @Test
    fun purePunctuationKeywordsAreIgnoredAndPunctuationVariantsDedupe() {
        val existing = listOf(SearchHistoryEntry("Re:Zero", 1L))
        // 规整为空的关键词不入历史
        assertEquals(existing, recordSearch(existing, "？！", 2L))
        assertEquals(existing, recordSearch(existing, " - - ", 3L))
        assertEquals(emptyList<SearchHistoryEntry>(), recordSearch(emptyList(), "？！", 1L))
        // 标点/空白差异不同写法共用同一规整键
        assertEquals(listOf("ReZero"), keys(recordSearch(existing, "ReZero", 4L)))
        assertEquals(
            listOf("其他影片"),
            keys(removeSearchKeyword(listOf(SearchHistoryEntry("Re:Zero", 1L), SearchHistoryEntry("其他影片", 2L)), "re zero")),
        )
        // "a b" 与 "ab" 视为同一关键词（§1.7）
        assertEquals(
            listOf("ab"),
            keys(recordSearch(listOf(SearchHistoryEntry("a b", 1L)), "ab", 2L)),
        )
    }

    @Test
    fun repeatedSearchMovesExistingEntryToFrontWithoutDuplicating() {
        val history = listOf(
            SearchHistoryEntry("最新", 3L),
            SearchHistoryEntry("影片B", 2L),
            SearchHistoryEntry("较早", 1L),
        )

        val updated = recordSearch(history, "影片B", 4L)

        assertEquals(
            listOf(
                SearchHistoryEntry("影片B", 4L),
                SearchHistoryEntry("最新", 3L),
                SearchHistoryEntry("较早", 1L),
            ),
            updated,
        )
    }

    @Test
    fun historyKeepsAtMostTwentyEntriesDroppingOldest() {
        var history = emptyList<SearchHistoryEntry>()
        repeat(25) { index ->
            history = recordSearch(history, "关键词$index", index.toLong())
        }

        assertEquals(20, history.size)
        assertEquals("关键词24", history.first().keyword)
        assertEquals("关键词5", history.last().keyword)
        assertTrue(history.none { it.keyword == "关键词4" })
        assertTrue(history.none { it.keyword == "关键词0" })
    }

    @Test
    fun reSearchingOldEntryAtCapacityKeepsCapAndPromotesIt() {
        val history = (1..20).map { SearchHistoryEntry("关键词$it", it.toLong()) }

        val updated = recordSearch(history, "关键词1", 999L)

        assertEquals(20, updated.size)
        assertEquals(SearchHistoryEntry("关键词1", 999L), updated.first())
        assertEquals("关键词2", updated[1].keyword)
        assertTrue(updated.none { it.keyword == "关键词1" && it.searchedAtMillis != 999L })
    }

    @Test
    fun removeDropsOnlyMatchingEntryUsingNormalizedKey() {
        val history = listOf(
            SearchHistoryEntry("ABC", 3L),
            SearchHistoryEntry("其他影片", 2L),
            SearchHistoryEntry("a b", 1L),
        )

        assertEquals(listOf("其他影片", "a b"), keys(removeSearchKeyword(history, "abc")))
        assertEquals(listOf("ABC", "其他影片"), keys(removeSearchKeyword(history, "  A  B ")))
        assertEquals(keys(history), keys(removeSearchKeyword(history, "不存在")))
        assertEquals(keys(history), keys(removeSearchKeyword(history, "   ")))
    }

    @Test
    fun clearReturnsEmptyHistory() {
        val history = listOf(SearchHistoryEntry("影片", 1L))

        assertEquals(emptyList<SearchHistoryEntry>(), clearSearchHistory())
        // 清空是纯函数，不改写入参
        assertEquals(1, history.size)
    }

    @Test
    fun sanitizeDropsBlankAndDuplicatesTrimsAndCapsHistory() {
        val dirty = listOf(
            SearchHistoryEntry("  ", 1L),
            SearchHistoryEntry("  ABC  ", 2L),
            SearchHistoryEntry("abc", 3L),
            SearchHistoryEntry("a\u3000b", 4L),
            SearchHistoryEntry("a b", 5L),
            SearchHistoryEntry("\u3000", 6L),
        ) + (1..25).map { SearchHistoryEntry("条目$it", 10L + it) }

        val cleaned = sanitizeSearchHistory(dirty)

        assertEquals(20, cleaned.size)
        assertEquals(SearchHistoryEntry("ABC", 2L), cleaned[0])
        assertEquals("a\u3000b", cleaned[1].keyword)
        assertEquals(4L, cleaned[1].searchedAtMillis)
        assertTrue(cleaned.none { it.keyword.isBlank() })
        assertEquals(cleaned.size, cleaned.map { it.keyword.trim().lowercase() }.distinct().size)
    }
}
