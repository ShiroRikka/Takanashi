package com.github.shirorikka.takanashi.data.search

import java.time.Year
import kotlin.math.roundToInt

/**
 * 相关性评分纯函数层（issue #23）。
 *
 * 片名与查询先经 [SearchAggregation.normalizeTitle] 规整为 **规整片名**（全角转半角、
 * ASCII 字母小写、删除全部空白与显式标点闭集，见 `docs/specs/cms-source-handling.md` §1.7），
 * 再按以下规则得到基础分：
 * - 完全匹配（规整片名 == 规整查询）：[SCORE_EXACT_MATCH]（100）；
 * - 前缀匹配（规整片名以规整查询开头）：[SCORE_PREFIX_MATCH]（80）；
 * - 包含匹配（规整片名包含规整查询）：[SCORE_CONTAINS_MATCH]（60）；
 * - 其余按编辑距离相似度 `1 - 距离 / 较长串长度` 映射到 [SCORE_FUZZY_MIN]..[SCORE_FUZZY_MAX]
 *   （20–40）：`20 + round(20 * 相似度)`，并夹在上下限内。
 *
 * 年份加分（[yearBonus]）：以 [currentYear] 为基准，
 * - 近 5 年（`currentYear - year` 为 0..5，含今年）：+10；
 * - 近 10 年（6..10 年前）：+5；
 * - 近 20 年（11..20 年前）：+2；
 * - 更早、未来年份、缺失或非数字年份：+0。
 * 只取满足条件的最高一档，不叠加。总分 = 基础分 + 年份加分。
 */
object SearchRelevance {

    const val SCORE_EXACT_MATCH = 100
    const val SCORE_PREFIX_MATCH = 80
    const val SCORE_CONTAINS_MATCH = 60
    const val SCORE_FUZZY_MIN = 20
    const val SCORE_FUZZY_MAX = 40

    const val BONUS_WITHIN_5_YEARS = 10
    const val BONUS_WITHIN_10_YEARS = 5
    const val BONUS_WITHIN_20_YEARS = 2

    /**
     * 一部影片的相关性总分：规整后的文本匹配基础分 + 年份近远加分。
     * 规整后片名或查询为空时没有文本分（基础分 0），仅按年份加分。
     */
    fun score(
        title: String,
        year: String?,
        query: String,
        currentYear: Int = Year.now().value,
    ): Int = textScore(title, query) + yearBonus(year, currentYear)

    private fun textScore(title: String, query: String): Int {
        val normalizedTitle = SearchAggregation.normalizeTitle(title)
        val normalizedQuery = SearchAggregation.normalizeTitle(query)
        if (normalizedTitle.isEmpty() || normalizedQuery.isEmpty()) return 0
        return when {
            normalizedTitle == normalizedQuery -> SCORE_EXACT_MATCH
            normalizedTitle.startsWith(normalizedQuery) -> SCORE_PREFIX_MATCH
            normalizedTitle.contains(normalizedQuery) -> SCORE_CONTAINS_MATCH
            else -> fuzzyScore(normalizedTitle, normalizedQuery)
        }
    }

    /** 编辑距离相似度映射到 [SCORE_FUZZY_MIN]..[SCORE_FUZZY_MAX] 并夹紧。 */
    private fun fuzzyScore(normalizedTitle: String, normalizedQuery: String): Int {
        val maxLength = maxOf(normalizedTitle.length, normalizedQuery.length)
        val distance = editDistance(normalizedTitle, normalizedQuery)
        val similarity = 1.0 - distance.toDouble() / maxLength
        val raw = SCORE_FUZZY_MIN + ((SCORE_FUZZY_MAX - SCORE_FUZZY_MIN) * similarity).roundToInt()
        return raw.coerceIn(SCORE_FUZZY_MIN, SCORE_FUZZY_MAX)
    }

    /** 年份加分：只取满足条件的最高一档，不叠加；缺失/非法/未来年份为 0。 */
    private fun yearBonus(year: String?, currentYear: Int): Int {
        val parsed = SearchAggregation.normalizeYear(year)?.toIntOrNull() ?: return 0
        val yearsAgo = currentYear - parsed
        return when {
            yearsAgo in 0..5 -> BONUS_WITHIN_5_YEARS
            yearsAgo in 6..10 -> BONUS_WITHIN_10_YEARS
            yearsAgo in 11..20 -> BONUS_WITHIN_20_YEARS
            else -> 0
        }
    }

    /**
     * 对聚合卡片做精确匹配过滤与相关性排序，返回新列表（不修改入参）：
     * - [exactMatch] 为 true 时只保留规整片名包含规整 [query] 的卡片；规整查询为空时全部保留；
     *   为 false 时保留全部卡片；
     * - 排序：总分降序 → 年份降序（缺失/非法年份排在最后）→ 规整片名升序；
     *   仍并列时保持入参相对顺序（稳定排序）。
     */
    fun sortAndFilter(
        movies: List<AggregatedMovie>,
        query: String,
        exactMatch: Boolean,
        currentYear: Int = Year.now().value,
    ): List<AggregatedMovie> {
        val normalizedQuery = SearchAggregation.normalizeTitle(query)
        val filtered = if (exactMatch && normalizedQuery.isNotEmpty()) {
            movies.filter { card ->
                card.sources.any { source ->
                    SearchAggregation.normalizeTitle(source.movie.title).contains(normalizedQuery)
                }
            }
        } else {
            movies
        }
        return filtered.sortedWith { a, b ->
            val scoreDiff = score(b.title, b.year, query, currentYear) -
                score(a.title, a.year, query, currentYear)
            if (scoreDiff != 0) {
                scoreDiff
            } else {
                val yearDiff = compareYearsDescending(a.year, b.year)
                if (yearDiff != 0) {
                    yearDiff
                } else {
                    SearchAggregation.normalizeTitle(a.title)
                        .compareTo(SearchAggregation.normalizeTitle(b.title))
                }
            }
        }
    }

    /** 年份降序比较：缺失或非法年份视为最低，排在所有有效年份之后。 */
    private fun compareYearsDescending(a: String?, b: String?): Int {
        val yearA = parseYear(a)
        val yearB = parseYear(b)
        return when {
            yearA == null && yearB == null -> 0
            yearA == null -> 1
            yearB == null -> -1
            else -> yearB.compareTo(yearA)
        }
    }

    private fun parseYear(year: String?): Int? =
        SearchAggregation.normalizeYear(year)?.toIntOrNull()

    /** 经典 Levenshtein 编辑距离（插入、删除、替换各计 1）。 */
    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    previous[j - 1] + substitution,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }
}
