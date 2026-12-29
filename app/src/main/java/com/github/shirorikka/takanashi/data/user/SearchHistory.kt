package com.github.shirorikka.takanashi.data.user

import com.github.shirorikka.takanashi.data.search.SearchAggregation
import kotlinx.serialization.Serializable

/**
 * 搜索历史条目（issue #28）：展示用户最近一次输入的关键词（去首尾空白）及搜索时间。
 *
 * @param keyword 用户输入的关键词（保留原始大小写与内部空格，仅去首尾空白）。
 * @param searchedAtMillis 发起搜索时的本地时间戳（毫秒）；仅作最新时间展示/排序依据。
 */
@Serializable
data class SearchHistoryEntry(
    val keyword: String,
    val searchedAtMillis: Long = 0L,
)

/** 搜索历史最多保留的条数；超出时丢弃最旧的条目。 */
const val SEARCH_HISTORY_LIMIT: Int = 20

/**
 * 搜索历史的关键词规整键：沿用聚合搜索的 **规整片名** 规则（见
 * `docs/specs/cms-source-handling.md` §1.7：全角转半角、ASCII 字母小写、
 * 删除全部空白与显式标点闭集），用于去重、置顶与移除时的等价判断。
 * 纯标点/纯空白关键词规整为空串，[recordSearch] 与 [removeSearchKeyword] 均忽略。
 */
fun normalizeSearchKeyword(keyword: String): String = SearchAggregation.normalizeTitle(keyword)

/**
 * 记录一次有效搜索：关键词去首尾空白；规整后为空（空白或纯标点）的关键词忽略
 * （原样返回 [history]）。
 * 已存在相同规整键的旧条目被移除，新条目使用最新输入的写法与 [nowMillis] 排到最前；
 * 结果最多保留 [SEARCH_HISTORY_LIMIT] 条。
 */
fun recordSearch(
    history: List<SearchHistoryEntry>,
    keyword: String,
    nowMillis: Long = 0L,
): List<SearchHistoryEntry> {
    val trimmed = keyword.trim()
    val key = normalizeSearchKeyword(trimmed)
    if (key.isEmpty()) return history
    val others = history.filter { normalizeSearchKeyword(it.keyword) != key }
    return (listOf(SearchHistoryEntry(keyword = trimmed, searchedAtMillis = nowMillis)) + others)
        .take(SEARCH_HISTORY_LIMIT)
}

/** 移除单条搜索历史：按规整键匹配（大小写/全半角/空白/标点差异均可命中）。 */
fun removeSearchKeyword(
    history: List<SearchHistoryEntry>,
    keyword: String,
): List<SearchHistoryEntry> {
    val key = normalizeSearchKeyword(keyword)
    if (key.isEmpty()) return history
    return history.filter { normalizeSearchKeyword(it.keyword) != key }
}

/** 清空全部搜索历史。 */
fun clearSearchHistory(): List<SearchHistoryEntry> = emptyList()

/**
 * 清洗持久化/传入的搜索历史：去除规整后为空的条目，按规整键去重保留首次出现的条目
 * （保留原写法、仅去首尾空白），并截断到 [SEARCH_HISTORY_LIMIT] 条。
 */
fun sanitizeSearchHistory(history: List<SearchHistoryEntry>): List<SearchHistoryEntry> {
    val seen = HashSet<String>()
    val result = ArrayList<SearchHistoryEntry>(minOf(history.size, SEARCH_HISTORY_LIMIT))
    for (entry in history) {
        if (result.size >= SEARCH_HISTORY_LIMIT) break
        val trimmed = entry.keyword.trim()
        val key = normalizeSearchKeyword(trimmed)
        if (key.isEmpty() || !seen.add(key)) continue
        result += entry.copy(keyword = trimmed)
    }
    return result
}
