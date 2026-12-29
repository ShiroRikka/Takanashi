package com.github.shirorikka.takanashi.data.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.parsePlayLines
import com.github.shirorikka.takanashi.data.source.CmsUrls
import com.github.shirorikka.takanashi.data.source.CoverUrl
import com.github.shirorikka.takanashi.data.source.HttpStatusException
import com.github.shirorikka.takanashi.data.source.SourceApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * 聚合搜索：对全部播放源的 CMS 搜索接口并发查询，随各源返回逐步发射聚合快照。
 *
 * - 主契约 `ac=videolist` 与旧契约 `?wd=` 每次尝试各自独立 8 秒超时；
 *   主契约网络错误 / 非 2xx / 超时直接按失败分类，不回退旧契约；
 *   仅主契约成功但不可解析（含根非对象）或 `list` 缺失 / null / 空时才回退旧契约。
 * - 主契约 `list` 非空即采用（即使条目全被过滤成 0 条），属于成功空结果。
 * - 缓存键 `(规则标识, api, 关键词, 页)`，TTL 10 分钟、容量默认 500，
 *   仅成功页（含成功空结果）写入；安装 / 覆盖更新 / 删除规则时调用 [invalidateRule]。
 * - 首屏每源自动抓 `1..min(pageCount, [FIRST_SCREEN_MAX_PAGES])` 页；用户主动
 *   [loadMore] 时每次追加 [LOAD_MORE_PAGE_BATCH] 页，总上限 [LOAD_MORE_MAX_PAGES] 页。
 */
class SearchRepository(
    private val sourceApi: SourceApi,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val cacheTtlMillis: Long = DEFAULT_CACHE_TTL_MILLIS,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val cacheCapacity: Int = DEFAULT_CACHE_CAPACITY,
) {

    /** 对 [sources] 并发搜索 [keyword]，逐步发射聚合快照。 */
    fun search(sources: List<PlaySource>, keyword: String): Flow<SearchAggregate> = flow {
        val trimmed = keyword.trim()
        if (sources.isEmpty() || trimmed.isEmpty()) {
            emit(
                SearchAggregate(
                    groups = emptyList(),
                    completed = sources.size,
                    total = sources.size,
                ),
            )
            return@flow
        }

        emit(SearchAggregate(groups = emptyList(), completed = 0, total = sources.size))

        val results = Channel<SourceSearchResult>(Channel.UNLIMITED)
        coroutineScope {
            val jobs = sources.map { source ->
                launch {
                    querySourceProgressive(source, trimmed).collect { result ->
                        results.send(result)
                    }
                }
            }
            launch {
                jobs.forEach { it.join() }
                results.close()
            }
            var groups = emptyList<SourceSearchResult>()
            for (result in results) {
                val index = groups.indexOfFirst { it.source == result.source }
                groups = if (index >= 0) {
                    groups.toMutableList().also { it[index] = result }
                } else {
                    groups + result
                }
                emit(
                    SearchAggregate(
                        groups = groups,
                        completed = groups.size,
                        total = sources.size,
                    ),
                )
            }
        }
    }

    /** 单源查询（单源重试入口）。 */
    suspend fun querySource(source: PlaySource, keyword: String): SourceSearchResult {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) {
            return SourceSearchResult(source = source, movies = emptyList())
        }
        return querySourceProgressive(source, trimmed).last()
    }

    /** 清除某规则标识的全部缓存页（规则安装 / 覆盖更新 / 删除后调用）。 */
    fun invalidateRule(ruleId: String) {
        cache.keys.removeIf { it.ruleId == ruleId }
    }

    private fun querySourceProgressive(
        source: PlaySource,
        trimmedKeyword: String,
    ): Flow<SourceSearchResult> = flow {
        val firstPage = try {
            loadFirstPage(source, trimmedKeyword)
        } catch (cause: TimeoutCancellationException) {
            emit(SourceSearchResult.failed(source, SourceFailureReason.Timeout))
            return@flow
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: HttpStatusException) {
            emit(SourceSearchResult.failed(source, SourceFailureReason.HttpError))
            return@flow
        } catch (cause: SourceParseException) {
            emit(SourceSearchResult.failed(source, SourceFailureReason.ParseError))
            return@flow
        } catch (cause: IOException) {
            emit(SourceSearchResult.failed(source, SourceFailureReason.NetworkError))
            return@flow
        } catch (cause: Exception) {
            emit(SourceSearchResult.failed(source, SourceFailureReason.NetworkError))
            return@flow
        }

        var currentMovies = firstPage.movies
        val pageCount = firstPage.pageCount
        var loadedPages = 1
        emit(
            SourceSearchResult(
                source = source,
                movies = currentMovies,
                pageCount = pageCount,
                loadedPages = loadedPages,
            ),
        )

        val totalPages = minOf(pageCount, FIRST_SCREEN_MAX_PAGES)
        if (!firstPage.paginated || totalPages <= 1) return@flow

        val pages = (2..totalPages).toList()
        coroutineScope {
            val updates = Channel<Pair<Int, List<SearchMovie>>>(Channel.UNLIMITED)
            val semaphore = Semaphore(EXTRA_PAGE_CONCURRENCY)
            pages.forEach { page ->
                launch {
                    val movies = loadExtraPageOrNull(source, trimmedKeyword, page, semaphore)
                    updates.send(page to movies)
                }
            }
            val received = mutableMapOf<Int, List<SearchMovie>>()
            repeat(pages.size) {
                val (page, movies) = updates.receive()
                if (movies.isNotEmpty()) received[page] = movies
                val merged = mergePages(firstPage.movies, received)
                val newLoadedPages = maxOf(loadedPages, page)
                if (merged != currentMovies || newLoadedPages != loadedPages) {
                    currentMovies = merged
                    loadedPages = newLoadedPages
                    emit(
                        SourceSearchResult(
                            source = source,
                            movies = currentMovies,
                            pageCount = pageCount,
                            loadedPages = loadedPages,
                        ),
                    )
                }
            }
            updates.close()
        }
    }

    /**
     * 加载更多：抓取 [fromPage]..[toPage] 页（调用方已按 `min(loadedPages + 2, pageCount, 10)` 截断），
     * 每源最多 [EXTRA_PAGE_CONCURRENCY] 个在途请求，按页码升序合并、批内按非空 `vod_id` 去重。
     * 沿用页级缓存（已缓存页不重发）与失败忽略（失败页不标源失败、不缓存）；
     * 不做「整批 0 条即到底」早停。返回本批增量，跨批去重由调用方经 [mergeLoadedMovies] 完成。
     */
    suspend fun loadMore(
        source: PlaySource,
        keyword: String,
        fromPage: Int,
        toPage: Int,
    ): List<SearchMovie> {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty() || fromPage > toPage) return emptyList()
        val semaphore = Semaphore(EXTRA_PAGE_CONCURRENCY)
        val byPage = coroutineScope {
            (fromPage..toPage).map { page ->
                async { page to loadExtraPageOrNull(source, trimmed, page, semaphore) }
            }.awaitAll().toMap()
        }
        return mergeLoadedMovies(emptyList(), byPage.toSortedMap().values.flatten())
    }

    private suspend fun loadFirstPage(source: PlaySource, keyword: String): CachedPage {
        val key = CacheKey(ruleId = source.ruleId, api = source.api, keyword = keyword, page = 1)
        cachedPage(key)?.let { return it }

        val primaryRaw = try {
            withTimeout(timeoutMillis) {
                sourceApi.fetch(CmsUrls.search(source.api, keyword, 1))
            }
        } catch (cause: CancellationException) {
            throw cause
        }

        val page = when (val parsed = parseSearchResponse(primaryRaw, source.api, legacy = false)) {
            is SearchParse.PrimaryAdopt -> CachedPage(
                movies = parsed.movies,
                pageCount = parsed.pageCount,
                paginated = true,
            )
            is SearchParse.Fatal -> throw SourceParseException(parsed.message, parsed.cause)
            is SearchParse.FallbackToLegacy -> {
                val legacyRaw = withTimeout(timeoutMillis) {
                    sourceApi.fetch(CmsUrls.legacySearch(source.api, keyword))
                }
                when (val legacy = parseSearchResponse(legacyRaw, source.api, legacy = true)) {
                    is SearchParse.PrimaryAdopt -> CachedPage(
                        movies = legacy.movies,
                        pageCount = 1,
                        paginated = false,
                    )
                    is SearchParse.Fatal -> throw SourceParseException(legacy.message, legacy.cause)
                    is SearchParse.FallbackToLegacy -> CachedPage(
                        movies = emptyList(),
                        pageCount = 1,
                        paginated = false,
                    )
                }
            }
        }
        putCache(key, page)
        return page
    }

    private suspend fun loadExtraPageOrNull(
        source: PlaySource,
        keyword: String,
        page: Int,
        semaphore: Semaphore,
    ): List<SearchMovie> {
        val key = CacheKey(ruleId = source.ruleId, api = source.api, keyword = keyword, page = page)
        cachedPage(key)?.let { return it.movies }
        return try {
            semaphore.withPermit {
                val raw = withTimeout(timeoutMillis) {
                    sourceApi.fetch(CmsUrls.search(source.api, keyword, page))
                }
                when (val parsed = parseSearchResponse(raw, source.api, legacy = false)) {
                    is SearchParse.PrimaryAdopt -> {
                        putCache(
                            key,
                            CachedPage(
                                movies = parsed.movies,
                                pageCount = 1,
                                paginated = false,
                                expiresAt = nowMillis() + cacheTtlMillis,
                            ),
                        )
                        parsed.movies
                    }
                    is SearchParse.FallbackToLegacy, is SearchParse.Fatal -> emptyList()
                }
            }
        } catch (cause: CancellationException) {
            if (cause is TimeoutCancellationException) emptyList() else throw cause
        } catch (cause: Exception) {
            emptyList()
        }
    }

    private fun mergePages(
        firstPage: List<SearchMovie>,
        laterPages: Map<Int, List<SearchMovie>>,
    ): List<SearchMovie> = mergeLoadedMovies(
        firstPage,
        laterPages.toSortedMap().values.flatten(),
    )

    private fun cachedPage(key: CacheKey): CachedPage? {
        if (cacheTtlMillis <= 0L) return null
        val entry = cache[key] ?: return null
        if (nowMillis() >= entry.expiresAt) {
            cache.remove(key, entry)
            return null
        }
        return entry
    }

    private fun putCache(key: CacheKey, page: CachedPage) {
        if (cacheTtlMillis <= 0L) return
        val now = nowMillis()
        cache.entries.removeIf { (_, entry) -> entry.expiresAt <= now }
        while (cache.size >= cacheCapacity) {
            val oldest = cache.entries.minByOrNull { it.value.expiresAt }?.key ?: break
            cache.remove(oldest)
        }
        cache[key] = page.copy(expiresAt = now + cacheTtlMillis)
    }

    internal fun parseMovies(raw: String, api: String): List<SearchMovie> =
        when (val parsed = parseSearchResponse(raw, api, legacy = true)) {
            is SearchParse.PrimaryAdopt -> parsed.movies
            is SearchParse.FallbackToLegacy -> emptyList()
            is SearchParse.Fatal -> throw SourceParseException(parsed.message, parsed.cause)
        }

    private sealed interface SearchParse {
        data class PrimaryAdopt(val movies: List<SearchMovie>, val pageCount: Int) : SearchParse
        data object FallbackToLegacy : SearchParse
        data class Fatal(val message: String, val cause: Throwable? = null) : SearchParse
    }

    /**
     * 解析搜索 JSON：
     * - 不可解析 / 根非对象：主契约回退旧契约；旧契约与后续页判为解析失败；
     * - 根对象且 `list` 缺失 / null / 空：主契约回退旧契约；旧契约视为成功空结果；
     * - `list` 非数组：解析失败（不回退）。
     */
    private fun parseSearchResponse(
        raw: String,
        api: String,
        legacy: Boolean,
    ): SearchParse {
        val root = try {
            json.parseToJsonElement(raw)
        } catch (cause: Exception) {
            return if (legacy) SearchParse.Fatal("Unparseable search response", cause)
            else SearchParse.FallbackToLegacy
        }
        val rootObject = root as? JsonObject
            ?: return if (legacy) SearchParse.Fatal("Root is not an object")
            else SearchParse.FallbackToLegacy
        val listElement = rootObject["list"]
        if (listElement == null || listElement is JsonNull) {
            return if (legacy) SearchParse.PrimaryAdopt(emptyList(), 1) else SearchParse.FallbackToLegacy
        }
        val list = listElement as? JsonArray
            ?: return SearchParse.Fatal("list is not an array")
        if (list.isEmpty()) {
            return if (legacy) SearchParse.PrimaryAdopt(emptyList(), 1) else SearchParse.FallbackToLegacy
        }
        val pageCount = rawString(rootObject, "pagecount")
            ?.trim()
            ?.toIntOrNull()
            ?.takeIf { it > 0 }
            ?: 1
        val movies = list.mapNotNull { element -> parseMovie(element, api) }
        return SearchParse.PrimaryAdopt(movies = movies, pageCount = if (legacy) 1 else pageCount)
    }

    private fun parseMovie(element: JsonElement, api: String): SearchMovie? {
        val item = element as? JsonObject ?: return null
        val title = rawString(item, "vod_name")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: return null
        val lines = parsePlayLines(
            playFrom = rawString(item, "vod_play_from").orEmpty(),
            playUrl = rawString(item, "vod_play_url").orEmpty(),
        )
        // 完全解析不出合法集的条目丢弃；解析到线路但全部是 /share/ 播放页的保留，
        // 标记 hasPlayableLines=false 供搜索页标注「无法播放的源」。
        if (lines.isEmpty()) return null
        val playableLines = lines.filter { it.playable }
        val episodeCount = playableLines.maxOfOrNull { it.episodes.size } ?: 0
        return SearchMovie(
            title = title,
            posterUrl = CoverUrl.normalize(rawString(item, "vod_pic"), api),
            vodId = rawString(item, "vod_id")?.trim().orEmpty(),
            year = rawString(item, "vod_year")
                ?.trim()
                ?.takeIf { YEAR_PATTERN.matches(it) },
            remarks = rawString(item, "vod_remarks")
                ?.trim()
                ?.takeIf { it.isNotEmpty() },
            episodeCount = episodeCount,
            hasPlayableLines = playableLines.isNotEmpty(),
        )
    }

    private data class CachedPage(
        val movies: List<SearchMovie>,
        val pageCount: Int,
        val paginated: Boolean,
        val expiresAt: Long = 0L,
    )

    private data class CacheKey(
        val ruleId: String,
        val api: String,
        val keyword: String,
        val page: Int,
    )

    private fun rawString(obj: JsonObject, key: String): String? =
        (obj[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content

    private val cache = ConcurrentHashMap<CacheKey, CachedPage>()

    companion object {
        /** 首屏每源自动抓取的最大页数（ADR-0005 流量立场，行为不变）。 */
        const val FIRST_SCREEN_MAX_PAGES = 3

        /** 用户每次点击「加载更多」追加的页数。 */
        const val LOAD_MORE_PAGE_BATCH = 2

        /** 每源加载更多的总页数上限（`min(pageCount, 10)`）。 */
        const val LOAD_MORE_MAX_PAGES = 10

        private val json = Json
        private val YEAR_PATTERN = Regex("\\d{4}")
        private const val DEFAULT_TIMEOUT_MILLIS = 8_000L
        private const val DEFAULT_CACHE_TTL_MILLIS = 10 * 60 * 1000L
        private const val DEFAULT_CACHE_CAPACITY = 500
        private const val EXTRA_PAGE_CONCURRENCY = 2
    }
}
