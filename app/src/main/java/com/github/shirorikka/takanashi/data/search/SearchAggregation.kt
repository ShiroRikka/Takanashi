package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource

/**
 * 聚合卡片里的一个源条目：某播放源返回的那条影片（同一张卡片中每个源最多一条）。
 */
data class AggregatedSource(
    val source: PlaySource,
    val movie: SearchMovie,
) {
    /** 转成带到详情页/收藏用的源候选。 */
    fun toCandidate(): MovieSourceCandidate = MovieSourceCandidate(
        source = source,
        vodId = movie.vodId,
        episodeCount = movie.episodeCount,
        title = movie.title,
        posterUrl = movie.posterUrl,
        year = movie.year,
        remarks = movie.remarks,
    )
}

/**
 * 点击聚合卡片进入详情时交接的同片其他源候选（issue #26/#29）：
 * 携带源、vodId、集数与展示字段，详情页据此切换源，收藏据此记录来源。
 */
data class MovieSourceCandidate(
    val source: PlaySource,
    val vodId: String,
    val episodeCount: Int,
    val title: String,
    val posterUrl: String?,
    val year: String?,
    val remarks: String?,
)

/**
 * 点击聚合卡片要打开的详情目标：[entry] 是当前过滤下选中的主源条目，
 * [candidates] 是同片其余可用源（按播放源配置顺序，供详情页切换源）。
 */
data class MovieOpenTarget(
    val entry: AggregatedSource,
    val candidates: List<MovieSourceCandidate>,
    val posterCandidates: List<String> = emptyList(),
)

/**
 * 跨源聚合后的一张影片卡片（issue #22）：同一部影片（规整片名 + 年份相同）
 * 的多个源结果合并为一张卡片；无年份条目会并入同规整片名的每张有年份卡片
 * （没有有年份子卡时单独成无年份卡，见 ADR-0004）。
 *
 * @param key 聚合键（见 [SearchAggregation.aggregationKey]）。
 * @param title 规整片名中首个非空条目的展示片名（去首尾空白）。
 * @param posterUrl 首个非空封面（按配置顺序），也是 [posterCandidates] 的首项。
 * @param year 首个非空年份（按配置顺序）；无年份卡与独立无年份卡为 null。
 * @param remarks 首个非空备注（按配置顺序）。
 * @param episodeCount 各源中的最大集数。
 * @param sources 参与聚合的源条目，按播放源配置顺序排列，每源最多一条。
 */
data class AggregatedMovie(
    val key: String,
    val title: String,
    val posterUrl: String?,
    val year: String?,
    val remarks: String?,
    val episodeCount: Int,
    val sources: List<AggregatedSource>,
) {
    init {
        require(sources.isNotEmpty()) { "聚合卡片至少包含一个源条目" }
    }

    /** 卡片角标“N 个源”：参与聚合的播放源数量。 */
    val sourceCount: Int get() = sources.size

    /**
     * 默认源条目：只在有 `vod_id`（[SearchMovie.hasDetail]）的条目中选集数最多者，
     * 并列取配置顺序靠前者；整卡没有可打开条目时退回旧规则（全部条目中集数最多）。
     */
    val defaultEntry: AggregatedSource
        get() {
            val playableEntries = sources.filter { it.movie.hasPlayableLines }
            val detailEntries = playableEntries.filter { it.movie.hasDetail }
            val candidates = detailEntries.ifEmpty { playableEntries }
            return candidates.reduce { best, candidate ->
                if (candidate.movie.episodeCount > best.movie.episodeCount) candidate else best
            }
        }

    /** 默认源的播放源。 */
    val defaultSource: PlaySource get() = defaultEntry.source

    /**
     * 封面候选（ADR-0004）：参与本卡片各源的非空 `posterUrl` 去重后按配置顺序排列；
     * 首个与 [posterUrl] 相同，加载失败时 PosterImage 依次回退。
     */
    val posterCandidates: List<String>
        get() = sources.mapNotNull { it.movie.posterUrl?.takeIf(String::isNotBlank) }.distinct()

    /**
     * 当前过滤下点击卡片打开的条目：过滤到某源且本卡片含该源结果时用该源条目，
     * 否则（未过滤或该源无结果）用默认源条目。
     */
    fun openEntry(sourceFilter: PlaySource? = null): AggregatedSource {
        if (sourceFilter != null) {
            sources.firstOrNull {
                it.source == sourceFilter && it.movie.hasDetail && it.movie.hasPlayableLines
            }?.let { return it }
        }
        return defaultEntry
    }

    /**
     * 点击卡片打开详情的交接目标：主源为 [openEntry]，候选为同片其余有 `vod_id`
     * 可进入详情的源（按配置顺序）。
     */
    fun openTarget(sourceFilter: PlaySource? = null): MovieOpenTarget {
        val entry = openEntry(sourceFilter)
        return MovieOpenTarget(
            entry = entry,
            candidates = sources
                .filter { it.source != entry.source && it.movie.hasDetail && it.movie.hasPlayableLines }
                .map { it.toCandidate() },
            posterCandidates = posterCandidates,
        )
    }
}

/**
 * 跨源聚合的纯函数层（issue #22）：把各播放源返回的影片按「规整片名 + 年份」
 * 合并成一张张聚合卡片（见 GLOSSARY.md「搜索结果」「影片」）。
 *
 * 规整规则（见 `docs/specs/cms-source-handling.md` §1.7、`GLOSSARY.md`「规整片名」）：
 * 全角 ASCII 字符与全角空格转半角；ASCII 字母统一为小写（中文等非 ASCII 字符保持原样）；
 * 删除全部空白；删除显式标点闭集 [REMOVED_PUNCTUATION]（保留 `/ + & # % * ' " …`）；
 * 不归一季名、不做繁简转换、不剥「剧场版」与音轨后缀。
 * 规整结果只用于匹配（聚合键、评分、精确匹配、搜索历史去重），展示仍用原始 `title`。
 */
object SearchAggregation {

    /**
     * 规整片名要删除的显式标点闭集（`docs/specs/cms-source-handling.md` §1.7）：
     * - 半角 `. , : ; ! ? - _ ( ) ~`（全角形式先经 [toHalfWidth] 转成这些半角字符）；
     * - 中文/全角标点 `· ・ 、 。 「 」 『 』 《 》 〈 〉 【 】 〔 〕 — –`（[toHalfWidth] 不转换，按原字符删）。
     *
     * 为什么这些标点可以删：采集站对同一部片的分隔符、引号、破折号写法不统一
     * （`Spider-Man` / `Spider Man`、`Re:Zero` / `Re：Zero`、`「凡人」修仙传` / `凡人修仙传`），
     * 删掉才能把同一部片聚成一张卡。未列入的 `/ + & # % * ' " …` 一律保留，因为它们
     * 参与片名语义（`1/2` 与 `12`、`A&B` 与 `AB`、`C#` 与 `C`、`Don't` 与 `Dont` 不得合并）；
     * 不按 Unicode 标点类别通杀。
     */
    private val REMOVED_PUNCTUATION = Regex("[.,:;!?\\-_()~·・、。「」『』《》〈〉【】〔〕—–]")

    /**
     * 规整片名：全角 ASCII/全角空格转半角 → ASCII 字母小写 → 删除全部空白
     * → 删除 [REMOVED_PUNCTUATION] 显式标点。
     * 例：`"  ＡＢＣ　１２３  "` → `"abc123"`；`"Movie （２０２４）"` → `"movie2024"`。
     */
    fun normalizeTitle(title: String): String {
        val halfWidth = buildString(title.length) {
            title.forEach { ch -> append(toHalfWidth(ch)) }
        }
        val lowercased = buildString(halfWidth.length) {
            halfWidth.forEach { ch -> append(if (ch in 'A'..'Z') ch + ('a' - 'A') else ch) }
        }
        val withoutWhitespace = buildString(lowercased.length) {
            lowercased.forEach { ch -> if (!ch.isWhitespace()) append(ch) }
        }
        return REMOVED_PUNCTUATION.replace(withoutWhitespace, "")
    }

    /** 规整年份：全角转半角并去空白；空白视为缺失（null）。 */
    fun normalizeYear(year: String?): String? {
        val halfWidth = year?.let { raw ->
            buildString(raw.length) { raw.forEach { ch -> append(toHalfWidth(ch)) } }
        }
        return halfWidth?.trim()?.takeIf { it.isNotEmpty() }
    }

    /**
     * 聚合键：规整片名 + 规整年份；年份缺失时只按规整片名。
     * 用不会出现在片名规整结果中的 `\u0000` 分隔，避免片名与年份拼接歧义。
     */
    fun aggregationKey(title: String, year: String?): String {
        val normalizedTitle = normalizeTitle(title)
        val normalizedYear = normalizeYear(year) ?: return normalizedTitle
        return "$normalizedTitle\u0000$normalizedYear"
    }

    /**
     * 把各源结果聚合成卡片列表：
     * - 失败源不参与聚合；
     * - 按 [sourceOrder]（播放源配置顺序）排列源，保证字段合并优先级与默认源并列
     *   判定不受各源返回先后影响；不在 [sourceOrder] 中的源排在最后并保持原顺序；
     * - 先按规整片名归桶，再按规整年份分子卡；同一源对同一（规整片名，年份）的重复条目
     *   只保留集数较多的一条（并列保留先出现者）；
     * - 无年份条目（ADR-0004）：同规整片名存在有年份子卡时并入每一张有年份子卡
     *   （同源冲突取集数较多者，并列优先有年份条目）；没有任何有年份子卡时单独成一张
     *   无年份卡；
     * - 卡片按首次出现顺序输出（有年份卡按该年份首次出现，无年份卡按无年份条目首次出现）；
     * - [sourceFilter] 非 null 时只保留包含该源结果的卡片（卡片内容仍为完整合并结果）。
     */
    fun aggregate(
        groups: List<SourceSearchResult>,
        sourceOrder: List<PlaySource> = emptyList(),
        sourceFilter: PlaySource? = null,
    ): List<AggregatedMovie> {
        val orderIndex = sourceOrder.withIndex().associate { (index, source) -> source to index }
        val orderedGroups = groups
            .filter { !it.failed }
            .sortedBy { orderIndex[it.source] ?: Int.MAX_VALUE }

        val buckets = LinkedHashMap<String, TitleBucket>()
        var sequence = 0
        orderedGroups.forEach { group ->
            val sourceOrderIndex = orderIndex[group.source] ?: Int.MAX_VALUE
            group.movies.forEach { movie ->
                if (!movie.hasPlayableLines) return@forEach
                val normalizedTitle = normalizeTitle(movie.title)
                if (normalizedTitle.isEmpty()) return@forEach
                val bucket = buckets.getOrPut(normalizedTitle) { TitleBucket() }
                val entry = BucketEntry(
                    source = group.source,
                    movie = movie,
                    sourceOrderIndex = sourceOrderIndex,
                    sequence = sequence,
                )
                val year = normalizeYear(movie.year)
                if (year == null) bucket.addYearless(entry) else bucket.addYear(year, entry)
                sequence++
            }
        }

        val cards = mutableListOf<Pair<Int, AggregatedMovie>>()
        buckets.forEach { (normalizedTitle, bucket) ->
            if (bucket.byYear.isNotEmpty()) {
                bucket.byYear.forEach { (year, bySource) ->
                    val merged = LinkedHashMap(bySource)
                    var firstSequence = bucket.yearFirstSequence.getValue(year)
                    bucket.yearless.forEach { (source, entry) ->
                        val existing = merged[source]
                        if (existing == null) {
                            merged[source] = entry
                            firstSequence = minOf(firstSequence, entry.sequence)
                        } else if (entry.movie.episodeCount > existing.movie.episodeCount) {
                            merged[source] = entry
                        }
                    }
                    val entries = merged.values
                        .sortedWith(compareBy({ it.sourceOrderIndex }, { it.sequence }))
                        .map { AggregatedSource(it.source, it.movie) }
                    val key = aggregationKey(normalizedTitle, year)
                    cards += firstSequence to merge(key, entries)
                }
            } else {
                val entries = bucket.yearless.values
                    .sortedWith(compareBy({ it.sourceOrderIndex }, { it.sequence }))
                    .map { AggregatedSource(it.source, it.movie) }
                cards += bucket.yearlessFirstSequence to merge(normalizedTitle, entries)
            }
        }

        return cards
            .sortedBy { it.first }
            .map { it.second }
            .filter { card -> sourceFilter == null || card.sources.any { it.source == sourceFilter } }
    }

    /** 合并同一聚合键下的各源条目：每个字段取配置顺序中首个非空值，集数取最大。 */
    private fun merge(key: String, entries: List<AggregatedSource>): AggregatedMovie {
        val sources = entries.toList()
        val title = sources.firstNotNullOfOrNull { it.movie.title.trim().takeIf(String::isNotEmpty) }
            ?: sources.first().movie.title
        return AggregatedMovie(
            key = key,
            title = title,
            posterUrl = sources.firstNotNullOfOrNull { it.movie.posterUrl?.takeIf(String::isNotBlank) },
            year = sources.firstNotNullOfOrNull { it.movie.year?.trim()?.takeIf(String::isNotEmpty) },
            remarks = sources.firstNotNullOfOrNull { it.movie.remarks?.trim()?.takeIf(String::isNotEmpty) },
            episodeCount = sources.maxOf { it.movie.episodeCount },
            sources = sources,
        )
    }

    /** 规整片名下的聚合桶：按年份分组条目（同源先去重）与无年份条目。 */
    private class TitleBucket {
        val byYear = LinkedHashMap<String, LinkedHashMap<PlaySource, BucketEntry>>()
        val yearFirstSequence = HashMap<String, Int>()
        val yearless = LinkedHashMap<PlaySource, BucketEntry>()
        var yearlessFirstSequence = Int.MAX_VALUE

        fun addYear(year: String, entry: BucketEntry) {
            val bySource = byYear.getOrPut(year) { LinkedHashMap() }
            val existing = bySource[entry.source]
            if (existing == null || entry.movie.episodeCount > existing.movie.episodeCount) {
                bySource[entry.source] = entry
            }
            yearFirstSequence.merge(year, entry.sequence, ::minOf)
        }

        fun addYearless(entry: BucketEntry) {
            val existing = yearless[entry.source]
            if (existing == null || entry.movie.episodeCount > existing.movie.episodeCount) {
                yearless[entry.source] = entry
            }
            yearlessFirstSequence = minOf(yearlessFirstSequence, entry.sequence)
        }
    }

    private data class BucketEntry(
        val source: PlaySource,
        val movie: SearchMovie,
        val sourceOrderIndex: Int,
        val sequence: Int,
    )

    /** 全角 ASCII（U+FF01..U+FF5E）与全角空格（U+3000）转对应半角字符。 */
    private fun toHalfWidth(ch: Char): Char = when {
        ch == '\u3000' -> ' '
        ch in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar()
        else -> ch
    }
}
