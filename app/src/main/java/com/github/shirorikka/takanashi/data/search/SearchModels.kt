package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource

/**
 * 搜索结果中的一部影片（某播放源返回的一条可播放条目，见 GLOSSARY.md「影片」）。
 *
 * 所有条目都至少有一个可播放分集（0 集条目在解析阶段已过滤）。
 *
 * @param title 片名（`vod_name`，非空）。
 * @param posterUrl 规整后的封面绝对地址；缺失/非法时为 null（UI 显示占位图）。
 * @param vodId 采集站的影片 ID（CMS `vod_id`，数字/字符串统一为字符串）；缺失时为空串，此时无法进入详情页。
 * @param year 四位年份（`vod_year`，如 `"2026"`）；缺失或非法时为 null。
 * @param remarks 备注（`vod_remarks`，如 `"更新至204集"`）；缺失/空白时为 null。
 * @param episodeCount 可播集数：可播放线路（不含 `/share/` 播放页地址）中的最多集数；
 *   全部线路都是无法播放的线路时为 0。
 * @param hasPlayableLines 是否存在至少一条可播放线路；false 表示该条目只有 `/share/`
 *   播放页线路（无法播放的条目），不参与聚合卡片/默认源/候选源，仅供来源标注。
 */
data class SearchMovie(
    val title: String,
    val posterUrl: String?,
    val vodId: String = "",
    val year: String? = null,
    val remarks: String? = null,
    val episodeCount: Int = 0,
    val hasPlayableLines: Boolean = true,
) {
    /** 有 `vod_id` 才能拉取详情。 */
    val hasDetail: Boolean get() = vodId.isNotBlank()
}

/** 单源失败的原因分类（见 issue #21）：失败源可见，并按类别展示与重试。 */
enum class SourceFailureReason {
    /** 单源查询超过超时阈值。 */
    Timeout,

    /** 播放源返回非 2xx HTTP 状态码（如 403/404/5xx）。 */
    HttpError,

    /** 响应无法解析为合法 JSON（主契约与旧契约回退均不可解析）。 */
    ParseError,

    /** 其他传输/网络错误（连接失败、读取中断等）。 */
    NetworkError,
}

/**
 * 响应整体不是合法 JSON（不可解析）时由解析层抛出，归类为 [SourceFailureReason.ParseError]。
 * 可解析但结构不匹配（根不是对象、缺 `list`）按既有宽容契约视为成功空结果，不算失败。
 */
class SourceParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * 单个播放源的搜索结果：成功时有影片列表且 [failureReason] 为 null；
 * 失败时无影片且带原因分类 [SourceFailureReason]。[failed] 由 [failureReason] 推导，
 * 不允许出现"标记失败却没有原因"或"成功却带原因"的不一致状态。
 *
 * @param pageCount 第 1 页解析出的 `pagecount`（旧契约回退源为 1，失败源为 0）。
 * @param loadedPages 已加载到的页码游标：首屏完成后为 `min(pageCount, 3)`（不是 1）；
 *   每次加载更多推进到本批末页（失败页不重试）。默认值与 [pageCount] 让既有构造点不可再加载。
 */
data class SourceSearchResult(
    val source: PlaySource,
    val movies: List<SearchMovie>,
    val failureReason: SourceFailureReason? = null,
    val pageCount: Int = 1,
    val loadedPages: Int = 1,
) {
    /** 该源本次查询失败（超时/HTTP 错误/无法解析/网络错误）。 */
    val failed: Boolean get() = failureReason != null

    /** 该源是否仍可被用户主动「加载更多」（非失败且 `loadedPages < min(pageCount, 10)`）。 */
    val canLoadMore: Boolean
        get() = !failed && loadedPages < minOf(pageCount, SearchRepository.LOAD_MORE_MAX_PAGES)

    companion object {
        /** 该源查询失败：无影片并携带失败原因；分页游标为 0 / 0。 */
        fun failed(source: PlaySource, reason: SourceFailureReason) =
            SourceSearchResult(
                source = source,
                movies = emptyList(),
                failureReason = reason,
                pageCount = 0,
                loadedPages = 0,
            )
    }
}

/**
 * 把「加载更多」新增的影片合并进已加载列表：按 `vod_id.trim()` 非空的条目去重，
 * 先到先留（已加载条目优先，不覆盖已加载条目字段）；空 `vod_id` 条目全部保留。
 * 用于首屏已加载结果与加载更多增量之间的跨批合并（见 `docs/specs/cms-source-handling.md` §1.4）。
 */
fun mergeLoadedMovies(
    existing: List<SearchMovie>,
    added: List<SearchMovie>,
): List<SearchMovie> {
    val seenIds = HashSet<String>()
    val merged = ArrayList<SearchMovie>(existing.size + added.size)
    for (movie in existing + added) {
        val id = movie.vodId.trim()
        if (id.isNotEmpty() && !seenIds.add(id)) continue
        merged += movie
    }
    return merged
}

/**
 * 一次搜索的聚合快照（见 GLOSSARY.md「搜索结果」）：
 * 对全部播放源并发查询，随各源返回逐步更新。
 *
 * @param groups 已返回（成功或失败）的播放源结果，按首返回先后排列；后续页合并只原位
 *   替换该源条目，不改变其他源顺序。
 * @param completed 已返回第 1 页（成功或失败）的播放源数量；后续页增量合并不改变该值。
 * @param total 本次查询的源总数。
 */
data class SearchAggregate(
    val groups: List<SourceSearchResult>,
    val completed: Int,
    val total: Int,
) {
    /** 全部源第 1 页已返回（成功或失败）；部分源的后续页可能仍在合入。 */
    val finished: Boolean get() = completed >= total

    /** 本次查询失败的源结果（用于"失败 N"汇总面板）。 */
    val failedGroups: List<SourceSearchResult> get() = groups.filter { it.failed }

    /**
     * 是否还有可加载的下一页（底部「加载更多」footer 的出现条件）：
     * 未过滤 → 任一非失败源仍可加载；选中 [sourceFilter] → 只看选中源是否仍可加载
     * （加载行为本身仍对全部可加载的非失败源 fan-out）。
     */
    fun canLoadMore(sourceFilter: PlaySource? = null): Boolean = groups.any { group ->
        !group.failed &&
            (sourceFilter == null || group.source == sourceFilter) &&
            group.canLoadMore
    }

    /**
     * 用新的单源结果原位替换该源在快照中的条目（单源重试成功后刷新聚合/排序/过滤输入）：
     * 其他源结果、顺序与进度字段保持不变；快照中不存在该源时原样返回。
     */
    fun withSourceResult(result: SourceSearchResult): SearchAggregate {
        if (groups.none { it.source == result.source }) return this
        return copy(groups = groups.map { if (it.source == result.source) result else it })
    }
}
