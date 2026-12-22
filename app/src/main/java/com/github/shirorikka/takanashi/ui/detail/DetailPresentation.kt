package com.github.shirorikka.takanashi.ui.detail

import androidx.annotation.StringRes
import com.github.shirorikka.takanashi.R

/** 详情页选集网格每页集数：长剧集（100+ 集）按 50 集分段，避免一次构建整页网格。 */
const val EPISODE_PAGE_SIZE = 50

/**
 * 选集网格的一页：当前线路集列表的下标区间 `[start, end)`。
 * 页内集的全局下标仍是原列表下标，点选与高亮无需换算。
 */
data class EpisodeRange(val start: Int, val end: Int) {
    /** 本页集数。 */
    val count: Int get() = end - start
}

/**
 * 详情页元信息字段：仅保留存在且非空白的项，顺序固定为 年份、分类、备注。
 * 缺失字段直接省略，UI 不为它留空位或多余分隔符。
 */
fun detailMetadata(year: String?, category: String?, remarks: String?): List<String> =
    listOf(year, category, remarks)
        .mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }

/**
 * 「详细信息」区的一行：字段标签文案资源 + 展示层格式化后的值。
 * UI 按「标签：值」渲染并合并为一个语义节点。
 */
data class DetailInfoRow(@StringRes val labelRes: Int, val value: String)

/**
 * 详情页「详细信息」区的纯函数展示映射：
 *
 * - 行序固定：导演、主演、地区、语言、上映日期；缺失/空白字段整行省略，全缺失返回空列表；
 * - 多值字段（导演、主演、地区）按 `[,，、/]` 拆分、去空白、丢空项后用 ` / ` 连接，
 *   保留原序不去重；
 * - 语言、上映日期原样展示（仅 trim）。
 */
fun detailInfoRows(
    director: String?,
    actor: String?,
    area: String?,
    language: String?,
    pubdate: String?,
): List<DetailInfoRow> = buildList {
    multiValueText(director)?.let { add(DetailInfoRow(R.string.detail_info_director, it)) }
    multiValueText(actor)?.let { add(DetailInfoRow(R.string.detail_info_actor, it)) }
    multiValueText(area)?.let { add(DetailInfoRow(R.string.detail_info_area, it)) }
    language?.trim()?.takeIf(String::isNotEmpty)?.let { add(DetailInfoRow(R.string.detail_info_lang, it)) }
    pubdate?.trim()?.takeIf(String::isNotEmpty)?.let { add(DetailInfoRow(R.string.detail_info_pubdate, it)) }
}

/** 「详细信息」区是否应渲染：5 个字段任一有非空内容即展示，全缺失整区不渲染。 */
fun detailInfoVisible(
    director: String?,
    actor: String?,
    area: String?,
    language: String?,
    pubdate: String?,
): Boolean = detailInfoRows(director, actor, area, language, pubdate).isNotEmpty()

private val INFO_MULTI_VALUE_SEPARATOR = Regex("[,，、/]")

private fun multiValueText(raw: String?): String? =
    raw?.split(INFO_MULTI_VALUE_SEPARATOR)
        ?.map(String::trim)
        ?.filter(String::isNotEmpty)
        ?.takeIf { it.isNotEmpty() }
        ?.joinToString(" / ")

/**
 * 把 [total] 集按每页 [pageSize] 集切分为若干 [EpisodeRange]。
 *
 * 0 集返回空列表；恰好整页（如 50、100）不会产生空尾页；
 * 最后一页不满时 `end == total`。各区间连续且覆盖 `0 until total`。
 */
fun episodeRanges(total: Int, pageSize: Int = EPISODE_PAGE_SIZE): List<EpisodeRange> {
    require(pageSize > 0) { "pageSize must be positive" }
    if (total <= 0) return emptyList()
    return (0 until total step pageSize).map { start ->
        EpisodeRange(start = start, end = minOf(start + pageSize, total))
    }
}

/** 详情页当前应展示的阶段（纯函数，供页面按路由与控制器状态决定首帧内容）。 */
enum class DetailScreenPhase {
    Loading,
    Error,
    Content,
    Empty,
}

/**
 * 根据详情页路由主目标（[routeSourceApi], [routeVodId]）与控制器状态解析应展示的阶段：
 * - 路由指向的播放源已不在配置中（[sourceAvailable] 为 false）→ 错误（等待 [DetailController.failOpen]）；
 * - 状态尚未对应本路由主目标（例如刚导航到新影片，[DetailController.open] 在首帧后才执行）
 *   → 加载中，避免闪现上一部影片的详情或空态；详情内切到候选源后主源不变，仍匹配；
 * - 状态匹配后按 错误 > 内容 > 加载中 > 空态 的顺序展示。
 */
fun detailScreenPhase(
    state: DetailUiState,
    routeSourceApi: String,
    routeVodId: String,
    sourceAvailable: Boolean,
): DetailScreenPhase {
    if (!sourceAvailable) return DetailScreenPhase.Error
    if (!state.matchesRoute(routeSourceApi, routeVodId)) return DetailScreenPhase.Loading
    return when {
        state.error -> DetailScreenPhase.Error
        state.detail != null -> DetailScreenPhase.Content
        state.loading -> DetailScreenPhase.Loading
        else -> DetailScreenPhase.Empty
    }
}
