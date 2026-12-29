package com.github.shirorikka.takanashi.ui.search

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.search.AggregatedMovie
import com.github.shirorikka.takanashi.data.search.SearchAggregate
import com.github.shirorikka.takanashi.data.search.SearchAggregation
import com.github.shirorikka.takanashi.data.search.SearchMovie
import com.github.shirorikka.takanashi.data.search.SearchRelevance
import com.github.shirorikka.takanashi.data.search.SearchRepository
import com.github.shirorikka.takanashi.data.search.SourceSearchResult
import com.github.shirorikka.takanashi.data.search.mergeLoadedMovies
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.SearchHistoryEntry
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import com.github.shirorikka.takanashi.data.user.recordSearch
import com.github.shirorikka.takanashi.data.user.removeSearchKeyword
import com.github.shirorikka.takanashi.data.user.sanitizeSearchHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Year
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** 搜索页 UI 状态。 */
data class SearchUiState(
    val searching: Boolean = false,
    /**
     * 正在「加载更多」中（独立于 [searching]，避免进度条替换卡片网格）；
     * 全部源加载完成或取消后复位。
     */
    val loadingMore: Boolean = false,
    /** 最近一次搜索的聚合快照；null 表示尚未搜索过。 */
    val aggregate: SearchAggregate? = null,
    /** 按播放源过滤：选中的播放源；null 表示全部源。 */
    val sourceFilter: PlaySource? = null,
    /** 正在单源重试中的失败源（不影响其他源结果与进度）。 */
    val retryingSources: Set<PlaySource> = emptySet(),
    /** 本次搜索的播放源配置顺序（决定聚合卡片字段合并优先级与默认源并列取舍）。 */
    val sources: List<PlaySource> = emptyList(),
    /** 最近一次搜索的关键词（去首尾空白）；尚未搜索时为空串。用于相关性评分与精确匹配过滤。 */
    val keyword: String = "",
    /** 精确匹配开关（issue #23）：开启时 [visibleMovies] 只保留规整片名包含规整查询的卡片；默认开启。 */
    val exactMatchEnabled: Boolean = UserData.DEFAULT_EXACT_MATCH_ENABLED,
    /** 本次搜索用于“近 N 年”加分的基准年份。 */
    val currentYear: Int = Year.now().value,
    /**
     * 搜索历史（issue #28）：最新的有效搜索排在最前，按规整关键词去重，最多 20 条。
     * 首页“最近搜索”chips 的数据源；空列表时首页不展示该区域。
     */
    val searchHistory: List<SearchHistoryEntry> = emptyList(),
) {
    /** 当前过滤下是否还有可加载的下一页（底部「加载更多」footer 的出现条件）。 */
    val canLoadMore: Boolean
        get() = aggregate?.canLoadMore(sourceFilter) == true

    /** 当前失败源（"失败 N"汇总与展开面板的数据源）。 */
    val failedSources: List<SourceSearchResult>
        get() = aggregate?.failedGroups.orEmpty()

    /** 成功返回（非失败）但没有任何影片条目（连不可播放条目也没有）的源（"返回 0 条"，见 ADR-0004）。 */
    val emptyResultSources: List<SourceSearchResult>
        get() = aggregate?.groups
            ?.filter { !it.failed && it.movies.isEmpty() }
            .orEmpty()

    /**
     * 无法播放的源：成功返回了非空影片列表，但所有条目都只有 `/share/` 播放页线路
     * （`hasPlayableLines = false`），对方对此查询没有任何可播放影片。
     * 不参与聚合卡片/默认源/候选源，仅在搜索结果状态摘要中单独标注。
     */
    val unplayableSources: List<SourceSearchResult>
        get() = aggregate?.groups
            ?.filter { group ->
                !group.failed && group.movies.isNotEmpty() &&
                    group.movies.none { it.hasPlayableLines }
            }
            .orEmpty()

    /**
     * 疑似搜索不可用源（ADR-0004）：成功返回非空影片列表，但整页没有任何影片的规整片名
     * 包含规整关键词（例如忽略 `wd` 的采集站）。不算失败，结果仍展示，仅用于提示。
     */
    val suspectedSearchUnavailableSources: List<SourceSearchResult>
        get() {
            val normalizedQuery = SearchAggregation.normalizeTitle(keyword)
            if (normalizedQuery.isEmpty()) return emptyList()
            return aggregate?.groups
                ?.filter { group ->
                    val playableMovies = group.movies.filter { it.hasPlayableLines }
                    !group.failed && playableMovies.isNotEmpty() &&
                        playableMovies.none { movie ->
                            SearchAggregation.normalizeTitle(movie.title).contains(normalizedQuery)
                        }
                }
                .orEmpty()
        }

    /**
     * 跨源聚合后的海报卡片网格数据（issue #22）：同片多源合并为一张；
     * 选中 [sourceFilter] 时只保留含该源结果的卡片（卡片内容仍为完整合并结果）。
     * 顺序为聚合首次出现顺序，不含相关性排序与精确匹配过滤（见 [visibleMovies]）。
     */
    val aggregatedMovies: List<AggregatedMovie>
        get() = SearchAggregation.aggregate(
            groups = aggregate?.groups.orEmpty(),
            sourceOrder = sources,
            sourceFilter = sourceFilter,
        )

    /**
     * 实际展示的卡片（issue #23）：在 [aggregatedMovies] 基础上按 [keyword] 与
     * [currentYear] 做相关性评分排序（分数降序 → 年份降序 → 规整片名升序，稳定排序），
     * 并在 [exactMatchEnabled] 开启时只保留规整片名包含规整查询的条目。
     */
    val visibleMovies: List<AggregatedMovie>
        get() = SearchRelevance.sortAndFilter(
            movies = aggregatedMovies,
            query = keyword,
            exactMatch = exactMatchEnabled,
            currentYear = currentYear,
        )
}

/**
 * 搜索页 UI 状态持有者：把用户动作（发起搜索、按源过滤、单源重试、一键全部重试、切换精确匹配）翻译成
 * [SearchRepository] / [UserDataStore] 调用，并暴露可观察状态。播放源列表经 [sourcesProvider]
 * 从已加载的播放源配置实时读取。
 *
 * @param scope 控制器与应用同生命周期（进程级），无需取消；测试可注入确定性的调度器。
 * @param userDataStore 精确匹配开关与搜索历史的持久化存储（默认内存实现，仅测试/预览用）；
 *   生产由 MainActivity 注入全应用共享的 [UserDataStore]，并在启动时调用 [start]。
 * @param currentYearProvider 相关性评分“近 N 年”加分的基准年份，默认当前年份。
 * @param nowMillisProvider 搜索历史时间戳来源，默认系统当前时间；测试可注入固定时钟。
 */
class SearchController(
    private val repository: SearchRepository,
    private val sourcesProvider: () -> List<PlaySource>,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val userDataStore: UserDataStore = InMemoryUserDataStore(),
    private val currentYearProvider: () -> Int = { Year.now().value },
    private val nowMillisProvider: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(SearchUiState())
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var loadMoreJob: Job? = null
    private val retryJobs = ConcurrentHashMap<PlaySource, Job>()
    private val persistMutex = Mutex()

    /** 当前搜索代次：新搜索使旧搜索/旧重试的结果全部失效。 */
    private val searchGeneration = AtomicLong(0)

    private var started = false
    private var userChoseExactMatch = false
    private var searchHistoryTouched = false

    /**
     * 冷启动读取已保存的精确匹配开关与搜索历史；读取完成前按默认开启与空历史展示。
     * 重复调用无副作用；读取失败时保持默认。
     * 读取期间用户已做的选择/历史变更优先，迟到的旧值不会覆盖。
     */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            val stored = try {
                userDataStore.read()
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                UserData()
            }
            // 读取期间用户已手动切换/搜索：迟到的旧值不能覆盖新状态
            val applyExactMatch = !userChoseExactMatch
            val applyHistory = !searchHistoryTouched
            if (applyExactMatch || applyHistory) {
                _state.update { state ->
                    var next = state
                    if (applyExactMatch) next = next.copy(exactMatchEnabled = stored.exactMatchEnabled)
                    if (applyHistory) {
                        next = next.copy(searchHistory = sanitizeSearchHistory(stored.searchHistory))
                    }
                    next
                }
            }
        }
    }

    /**
     * 切换精确匹配开关：立即生效并异步持久化到 [UserDataStore]。
     * 持久化按调用顺序串行执行且总是写回最新选择；写入失败不撤销本次会话已生效的选择。
     */
    fun setExactMatchEnabled(enabled: Boolean) {
        userChoseExactMatch = true
        _state.update { it.copy(exactMatchEnabled = enabled) }
        scope.launch {
            persistMutex.withLock {
                // 快速连续切换时只写回最新选择，避免较早的写入晚到覆盖新值
                val desired = _state.value.exactMatchEnabled
                try {
                    userDataStore.update { it.copy(exactMatchEnabled = desired) }
                } catch (cause: CancellationException) {
                    throw cause
                } catch (cause: Exception) {
                    // 持久化失败不撤销本次会话已生效的选择；下次启动回退到上次成功保存的值
                }
            }
        }
    }

    /**
     * 移除单条搜索历史（按规整关键词匹配，大小写/全半角/空白差异均可命中）并异步持久化。
     * 立即从状态移除；持久化失败不恢复本次会话的移除。
     */
    fun removeSearchHistory(keyword: String) {
        updateHistory { history -> removeSearchKeyword(history, keyword) }
    }

    /**
     * 清空全部搜索历史并异步持久化；立即生效，重启后不恢复。
     * 持久化失败不撤销本次会话的清空。
     */
    fun clearSearchHistory() {
        updateHistory { emptyList() }
    }

    /**
     * 对当前配置的全部播放源并发搜索 [keyword]；重复搜索取消上一次（含在途加载更多）。
     * 新搜索立即清空过滤与失败/重试状态，并展示"已返回 0/N 源"的进度快照；
     * 精确匹配开关沿用当前用户选择，关键词更新为新查询。
     * 非空关键词即视为有效搜索：立即写入搜索历史（规整去重、重复搜索置顶、最多 20 条）
     * 并异步持久化。
     */
    fun search(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        val sources = sourcesProvider()
        val token = searchGeneration.incrementAndGet()
        searchJob?.cancel()
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        val previous = _state.value
        loadMoreJob?.cancel()
        loadMoreJob = null
        val updatedHistory = recordSearch(previous.searchHistory, trimmed, nowMillisProvider())
        searchHistoryTouched = true
        _state.value = previous.copy(
            searching = true,
            loadingMore = false,
            aggregate = SearchAggregate(
                groups = emptyList(),
                completed = 0,
                total = sources.size,
            ),
            sourceFilter = null,
            retryingSources = emptySet(),
            sources = sources,
            keyword = trimmed,
            currentYear = currentYearProvider(),
            searchHistory = updatedHistory,
        )
        persistHistory()
        searchJob = scope.launch {
            val aggregate = repository.search(sources, trimmed)
            // 收集到最后一个快照；中间快照用于进度展示
            aggregate.collect { snapshot ->
                _state.update { state ->
                    if (token != searchGeneration.get()) state
                    else state.copy(aggregate = snapshot)
                }
            }
            _state.update { state ->
                if (token != searchGeneration.get()) state
                else state.copy(searching = false)
            }
        }
    }

    /**
     * 清空当前搜索结果并返回搜索首页：取消在途搜索、单源重试与加载更多，递增代次使迟到结果失效；
     * 清除聚合快照（含失败源）、关键词、播放源过滤、重试状态、加载更多与搜索中标记。
     * 保留搜索历史、精确匹配偏好与播放源列表，不触发历史写盘。
     */
    fun clearSearch() {
        searchGeneration.incrementAndGet()
        searchJob?.cancel()
        searchJob = null
        loadMoreJob?.cancel()
        loadMoreJob = null
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        _state.update { state ->
            state.copy(
                searching = false,
                loadingMore = false,
                aggregate = null,
                sourceFilter = null,
                retryingSources = emptySet(),
                keyword = "",
            )
        }
    }

    /**
     * 加载更多：对当前快照中全部可加载的非失败源并发追加下一批页
     * （每源 [SearchRepository.LOAD_MORE_PAGE_BATCH] 页，总上限 [SearchRepository.LOAD_MORE_MAX_PAGES] 页）。
     * 选中 [SearchUiState.sourceFilter] 时仍对全部可加载的非失败源 fan-out（保持聚合语义与各源页码对齐），
     * 是否可点只由 [SearchUiState.canLoadMore]（过滤时只看选中源）决定。
     *
     * 每源完成即原位替换该源结果（`movies = mergeLoadedMovies(旧, 增量)`，`loadedPages` 推进到本批末页，
     * 失败页不重试）；单源意外失败只保留原状态；全部完成或取消后复位 [SearchUiState.loadingMore]。
     * 忽略：尚未搜索 / 搜索中 / 加载更多中 / 当前过滤下无可加载源。
     * 新搜索 / [clearSearch] 取消在途加载并递增代次，迟到结果被丢弃。
     */
    fun loadMore() {
        val current = _state.value
        if (current.searching || current.loadingMore) return
        if (!current.canLoadMore) return
        val aggregate = current.aggregate ?: return
        val keyword = current.keyword
        if (keyword.isBlank()) return
        val loadable = aggregate.groups.filter { it.canLoadMore }
        if (loadable.isEmpty()) return
        val token = searchGeneration.get()
        _state.update { it.copy(loadingMore = true) }
        val job = scope.launch {
            try {
                coroutineScope {
                    loadable.forEach { group ->
                        launch {
                            val fromPage = group.loadedPages + 1
                            val toPage = minOf(
                                group.loadedPages + SearchRepository.LOAD_MORE_PAGE_BATCH,
                                group.pageCount,
                                SearchRepository.LOAD_MORE_MAX_PAGES,
                            )
                            val added = try {
                                repository.loadMore(group.source, keyword, fromPage, toPage)
                            } catch (cause: CancellationException) {
                                throw cause
                            } catch (cause: Exception) {
                                // 单源意外失败只保留原状态，不影响其他源与失败面板
                                null
                            }
                            if (added != null) {
                                applyLoadMoreResult(group.source, added, toPage, token)
                            }
                        }
                    }
                }
            } finally {
                _state.update { state ->
                    if (token != searchGeneration.get()) state
                    else state.copy(loadingMore = false)
                }
            }
        }
        loadMoreJob = job
        job.invokeOnCompletion { if (loadMoreJob === job) loadMoreJob = null }
    }

    /** 把加载更多增量合并进当前快照的该源条目并原位替换（代次已过期时忽略）。 */
    private fun applyLoadMoreResult(
        source: PlaySource,
        added: List<SearchMovie>,
        toPage: Int,
        token: Long,
    ) {
        _state.update { state ->
            if (token != searchGeneration.get()) return@update state
            val aggregate = state.aggregate ?: return@update state
            val existing = aggregate.groups.firstOrNull { it.source == source && !it.failed }
                ?: return@update state
            val updated = existing.copy(
                movies = mergeLoadedMovies(existing.movies, added),
                loadedPages = maxOf(existing.loadedPages, toPage),
            )
            state.copy(aggregate = aggregate.withSourceResult(updated))
        }
    }

    /**
     * 单源重试：只重新请求该失败源的第 1 页（关键词沿用本次搜索），不触碰其他源的
     * 结果与进度。成功后用该源新结果原位替换聚合快照中的条目并刷新过滤有效性；
     * 仍失败则保留失败标记（可能更新原因）；重试在途时该源进入 [SearchUiState.retryingSources]。
     *
     * 忽略：尚未搜索、搜索进行中、该源不在当前失败列表、或该源已在重试中。
     * 新搜索会取消所有在途重试并使其迟到结果失效。
     */
    fun retrySource(source: PlaySource) {
        val current = _state.value
        if (current.searching) return
        val aggregate = current.aggregate ?: return
        if (aggregate.groups.none { it.source == source && it.failed }) return
        if (source in current.retryingSources) return
        val keyword = current.keyword
        if (keyword.isBlank()) return
        val token = searchGeneration.get()
        _state.update { it.copy(retryingSources = it.retryingSources + source) }
        val job = scope.launch {
            val result = repository.querySource(source, keyword)
            applyRetryResult(source, result, token)
        }
        retryJobs[source] = job
        job.invokeOnCompletion { retryJobs.remove(source, job) }
    }

    /**
     * 一键重试全部失败源：对当前聚合快照中的每个失败源逐个走与 [retrySource] 相同的路径
     * （同一代次 token、同一结果合并逻辑；已在重试中的源跳过，重复调用不叠加请求）。
     *
     * 忽略：尚未搜索、搜索进行中、当前没有失败源。
     * 新搜索会取消所有在途重试并使其迟到结果失效（与 [retrySource] 一致）。
     */
    fun retryAllFailed() {
        val current = _state.value
        if (current.searching) return
        val aggregate = current.aggregate ?: return
        val failedSources = aggregate.failedGroups.map { it.source }
        if (failedSources.isEmpty()) return
        failedSources.forEach { source ->
            if (source !in _state.value.retryingSources) retrySource(source)
        }
    }

    /** 按播放源过滤结果；传 null 恢复全部源。失败或无结果的源不可选，源不在当前可过滤结果中时自动恢复全部。 */
    fun setSourceFilter(source: PlaySource?) {
        _state.update { state ->
            val valid = source != null &&
                state.aggregate?.groups?.any {
                    !it.failed && it.movies.isNotEmpty() && it.source == source
                } == true
            state.copy(sourceFilter = if (valid) source else null)
        }
    }

    /** 把单源重试结果合并进当前快照；代次已过期（期间发起过新搜索）时直接忽略。 */
    private fun applyRetryResult(source: PlaySource, result: SourceSearchResult, token: Long) {
        _state.update { state ->
            if (token != searchGeneration.get()) return@update state
            val aggregate = state.aggregate ?: return@update state.copy(
                retryingSources = state.retryingSources - source,
            )
            val updated = aggregate.withSourceResult(result)
            val filter = state.sourceFilter?.takeIf { selected ->
                updated.groups.any { !it.failed && it.movies.isNotEmpty() && it.source == selected }
            }
            state.copy(
                aggregate = updated,
                sourceFilter = filter,
                retryingSources = state.retryingSources - source,
            )
        }
    }

    /** 立即更新会话内搜索历史并持久化；用于移除单条与清空。 */
    private fun updateHistory(transform: (List<SearchHistoryEntry>) -> List<SearchHistoryEntry>) {
        searchHistoryTouched = true
        _state.update { state ->
            state.copy(searchHistory = sanitizeSearchHistory(transform(state.searchHistory)))
        }
        persistHistory()
    }

    /**
     * 异步持久化搜索历史：按调用顺序串行执行，且总是写回当前最新历史，
     * 避免较早的写入晚到覆盖后续搜索结果；写入失败不撤销本次会话的历史。
     */
    private fun persistHistory() {
        scope.launch {
            persistMutex.withLock {
                val desired = _state.value.searchHistory
                try {
                    userDataStore.update { current -> current.copy(searchHistory = desired) }
                } catch (cause: CancellationException) {
                    throw cause
                } catch (cause: Exception) {
                    // 持久化失败不撤销本次会话的历史；下次启动回退到上次成功保存的值
                }
            }
        }
    }
}
