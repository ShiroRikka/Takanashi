package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 相关性评分（issue #23）纯函数测试：
 * 规整片名/查询（§1.7：全角转半角、ASCII 小写、删全部空白与显式标点闭集）后
 * 完全匹配 100 / 前缀匹配 80 / 包含 60 / 编辑距离相似度 20–40；
 * 年份近 5 年 +10、近 10 年 +5、近 20 年 +2（取最高一档、不叠加）。
 */
class SearchRelevanceTest {

    @Test
    fun exactPrefixContainsAndFuzzyScoresFollowTheSpec() {
        // 完全匹配：规整后片名 == 规整后查询
        assertEquals(100, SearchRelevance.score("凡人修仙传", null, "凡人修仙传", 2026))
        assertEquals(80, SearchRelevance.score("凡人修仙传之仙界篇", null, "凡人修仙传", 2026))
        assertEquals(60, SearchRelevance.score("新凡人修仙传", null, "凡人修仙传", 2026))
        assertEquals(60, SearchRelevance.score("abc xyz", null, "xyz", 2026))
    }

    @Test
    fun scoreNormalizesTitleAndQueryBeforeMatching() {
        // 全角转半角、ASCII 字母小写、删空白/显式标点后命中完全匹配
        assertEquals(100, SearchRelevance.score("  ＡＢＣ　Movie  ", null, "abc movie", 2026))
        assertEquals(100, SearchRelevance.score("Movie (2024)", null, "ＭＯＶＩＥ （２０２４）", 2026))
        assertEquals(100, SearchRelevance.score("Spider-Man", null, "spider man", 2026))
        assertEquals(100, SearchRelevance.score("Re:Zero", null, "Ｒｅ：ＺＥＲＯ", 2026))
        assertEquals(80, SearchRelevance.score("The Matrix", null, "the mat", 2026))
        assertEquals(60, SearchRelevance.score("影片 ＡＢＣ", null, "abc", 2026))
        // 保留符号参与匹配："1/2" 不因规整变成 "12"
        assertEquals(80, SearchRelevance.score("1/2", null, "1", 2026))
        // "12" vs "1/2"：编辑距离 1 / 最长 3，相似度 2/3 → 20 + round(20 * 2/3) = 33
        assertEquals(33, SearchRelevance.score("12", null, "1/2", 2026))
    }

    @Test
    fun editDistanceIsLevenshteinOverCharacters() {
        assertEquals(0, SearchRelevance.editDistance("", ""))
        assertEquals(3, SearchRelevance.editDistance("kitten", "sitting"))
        assertEquals(1, SearchRelevance.editDistance("凡人修仙传", "凡人修仙转"))
        assertEquals(2, SearchRelevance.editDistance("凡人外传", "凡人修仙传"))
        assertEquals(4, SearchRelevance.editDistance("abcd", "wxyz"))
    }

    @Test
    fun fuzzyScoreMapsEditDistanceSimilarityInto20To40() {
        // kitten/sitting：距离 3，最长 7，相似度 4/7≈0.5714 → 20 + round(11.43) = 31
        assertEquals(31, SearchRelevance.score("kitten", null, "sitting", 2026))
        // abcdef/abcdeg：距离 1，最长 6，相似度 5/6≈0.8333 → 20 + round(16.67) = 37
        assertEquals(37, SearchRelevance.score("abcdef", null, "abcdeg", 2026))
        // abc/abcd：距离 1，最长 4，相似度 0.75 → 20 + 15 = 35
        assertEquals(35, SearchRelevance.score("abc", null, "abcd", 2026))
        // 完全不同：相似度 0 → 下限 20
        assertEquals(20, SearchRelevance.score("abcd", null, "wxyz", 2026))
        // 仅差 1 个字符的 100 字长片名：相似度 0.99 → 20 + round(19.8) = 40（上限）
        val longTitle = "a".repeat(99) + "b"
        val longQuery = "a".repeat(100)
        assertEquals(40, SearchRelevance.score(longTitle, null, longQuery, 2026))
    }

    @Test
    fun yearBonusUsesHighestApplicableTierOnlyAndDoesNotStack() {
        val title = "影片"
        val query = "影片"

        // currentYear = 2026：0..5 年前 +10；6..10 年前 +5；11..20 年前 +2
        assertEquals(110, SearchRelevance.score(title, "2026", query, 2026))
        assertEquals(110, SearchRelevance.score(title, "2021", query, 2026))
        assertEquals(105, SearchRelevance.score(title, "2020", query, 2026))
        assertEquals(105, SearchRelevance.score(title, "2016", query, 2026))
        assertEquals(102, SearchRelevance.score(title, "2015", query, 2026))
        assertEquals(102, SearchRelevance.score(title, "2006", query, 2026))
        assertEquals(100, SearchRelevance.score(title, "2005", query, 2026))
        // 未来年份不给加分；不叠加：2026 只得 +10（不是 +10+5+2）
        assertEquals(100, SearchRelevance.score(title, "2027", query, 2026))
        assertEquals(110, SearchRelevance.score(title, "２０２６", query, 2026))
        assertEquals(110, SearchRelevance.score(title, " 2026 ", query, 2026))
    }

    @Test
    fun missingOrInvalidYearGivesNoBonus() {
        for (year in listOf(null, "", "   ", "未知", "20x4", "0", "-2024")) {
            assertEquals("year=$year", 100, SearchRelevance.score("影片", year, "影片", 2026))
        }
    }

    @Test
    fun yearBonusAppliesOnTopOfNonExactBaseScores() {
        assertEquals(90, SearchRelevance.score("凡人修仙传之仙界篇", "2024", "凡人修仙传", 2026))
        assertEquals(70, SearchRelevance.score("新凡人修仙传", "2022", "凡人修仙传", 2026))
        // disc/disk：模糊分 35（距离 1 / 最长 4 → 0.75），2024 近 5 年再 +10
        assertEquals(45, SearchRelevance.score("disc", "2024", "disk", 2026))
    }

    @Test
    fun blankOrEmptyNormalizedQueryHasNoTextScore() {
        assertEquals(0, SearchRelevance.score("影片", null, "", 2026))
        assertEquals(0, SearchRelevance.score("影片", null, "   ", 2026))
        assertEquals(0, SearchRelevance.score("影片", null, "\u3000", 2026))
    }

    @Test
    fun currentYearParameterShiftsRecencyBoundaries() {
        // 以 2030 为基准：2025 恰为 5 年前（+10），2019 为 11 年前（+2）
        assertEquals(110, SearchRelevance.score("影片", "2025", "影片", 2030))
        assertEquals(102, SearchRelevance.score("影片", "2019", "影片", 2030))
    }

    private val source = PlaySource(ruleId = "https://a.example/api.php/provide/vod", name = "源A", api = "https://a.example/api.php/provide/vod")

    private fun card(
        title: String,
        year: String? = null,
        key: String = SearchAggregation.aggregationKey(title, year),
    ): AggregatedMovie {
        val movie = SearchMovie(
            title = title,
            posterUrl = null,
            vodId = "id-$key",
            year = year,
            remarks = null,
            episodeCount = 1,
        )
        return AggregatedMovie(
            key = key,
            title = title,
            posterUrl = null,
            year = year,
            remarks = null,
            episodeCount = 1,
            sources = listOf(AggregatedSource(source, movie)),
        )
    }

    @Test
    fun sortAndFilterOrdersByScoreDescending() {
        val exactOld = card("凡人修仙传", "2020") // 100 + 5（2020 距 2026 为 6 年 → 近 10 年）
        val prefix = card("凡人修仙传记") // 80
        val contains = card("新凡人修仙传") // 60
        val fuzzy = card("烦人") // 编辑距离 1 / 最长 2 → 相似度 0.5 → 30

        val sorted = SearchRelevance.sortAndFilter(
            movies = listOf(fuzzy, contains, prefix, exactOld),
            query = "凡人",
            exactMatch = false,
            currentYear = 2026,
        )

        assertEquals(
            listOf("凡人修仙传", "凡人修仙传记", "新凡人修仙传", "烦人"),
            sorted.map { it.title },
        )
    }

    @Test
    fun tiesSortByYearDescendingThenNormalizedTitleAscending() {
        val abc2024 = card("abc", "2024") // 前缀 80 + 近 5 年 10 = 90
        val abe2024 = card("abe", "2024") // 90
        val abd2025 = card("abd", "2025") // 90
        val abc2022 = card("abc", "2022") // 90

        val sorted = SearchRelevance.sortAndFilter(
            movies = listOf(abc2024, abe2024, abd2025, abc2022),
            query = "ab",
            exactMatch = false,
            currentYear = 2026,
        )

        // 同分：年份降序（2025 → 2024 → 2022）；2024 内标题升序（abc → abe）
        assertEquals(
            listOf("abd" to "2025", "abc" to "2024", "abe" to "2024", "abc" to "2022"),
            sorted.map { it.title to it.year },
        )
    }

    @Test
    fun titleTieBreakIsCaseInsensitiveViaNormalization() {
        val upper = card("Abd", "2024") // 规整为 "abd"
        val lower = card("abc", "2024") // 规整为 "abc"

        val sorted = SearchRelevance.sortAndFilter(
            movies = listOf(upper, lower),
            query = "ab",
            exactMatch = false,
            currentYear = 2026,
        )

        assertEquals(listOf("abc", "Abd"), sorted.map { it.title })
    }

    @Test
    fun fullTieKeepsInputOrderForStableSorting() {
        val first = card("影片", "2024", key = "k1")
        val second = card("影片", "2024", key = "k2")

        val sorted = SearchRelevance.sortAndFilter(
            movies = listOf(first, second),
            query = "影片",
            exactMatch = false,
            currentYear = 2026,
        )
        assertEquals(listOf("k1", "k2"), sorted.map { it.key })

        val reversed = SearchRelevance.sortAndFilter(
            movies = listOf(second, first),
            query = "影片",
            exactMatch = false,
            currentYear = 2026,
        )
        assertEquals(listOf("k2", "k1"), reversed.map { it.key })
    }

    @Test
    fun missingOrInvalidYearSortsLowestAndKeepsRelativeOrder() {
        val missing = card("影片", null)
        val unknown = card("影片", "未知")
        val old = card("影片", "2020") // 80 + 5 = 85
        val recent = card("影片", "2026") // 80 + 10 = 90

        val sorted = SearchRelevance.sortAndFilter(
            movies = listOf(missing, unknown, old, recent),
            query = "影",
            exactMatch = true,
            currentYear = 2026,
        )

        assertEquals(listOf("2026", "2020", null, "未知"), sorted.map { it.year })
    }

    @Test
    fun exactMatchKeepsOnlyCardsContainingNormalizedQueryAndOffShowsAll() {
        val exact = card("凡人修仙传", "2020") // 100 + 5 = 105
        val contains = card("新凡人修仙传", "2024") // 60 + 10 = 70
        val similar = card("凡人外传", "2024") // 模糊 33 + 10 = 43
        val unrelated = card("其他影片", "2025") // 模糊 20 + 10 = 30
        val all = listOf(unrelated, similar, contains, exact)

        val on = SearchRelevance.sortAndFilter(
            movies = all,
            query = "  凡人修仙传 ",
            exactMatch = true,
            currentYear = 2026,
        )
        assertEquals(listOf("凡人修仙传", "新凡人修仙传"), on.map { it.title })

        val off = SearchRelevance.sortAndFilter(
            movies = all,
            query = "  凡人修仙传 ",
            exactMatch = false,
            currentYear = 2026,
        )
        assertEquals(
            listOf("凡人修仙传", "新凡人修仙传", "凡人外传", "其他影片"),
            off.map { it.title },
        )
    }

    @Test
    fun exactMatchComparesNormalizedFullWidthAndCase() {
        val kept = card("abc 影片", "2024")
        val dropped = card("xyz 影片", "2024")

        val on = SearchRelevance.sortAndFilter(
            movies = listOf(dropped, kept),
            query = "ＡＢＣ",
            exactMatch = true,
            currentYear = 2026,
        )

        assertEquals(listOf("abc 影片"), on.map { it.title })
    }

    @Test
    fun blankQueryKeepsAllCardsEvenWhenExactMatchIsOn() {
        val old = card("旧片", "2024")
        val recent = card("新片", "2026")

        val on = SearchRelevance.sortAndFilter(
            movies = listOf(old, recent),
            query = "  ",
            exactMatch = true,
            currentYear = 2026,
        )

        // 无文本分时按年份降序
        assertEquals(listOf("新片", "旧片"), on.map { it.title })
    }
}
