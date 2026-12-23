package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.detail.MovieDetail
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.detail.defaultLineIndex
import com.github.shirorikka.takanashi.data.search.MovieSourceCandidate
import com.github.shirorikka.takanashi.data.source.PlaybackUrls
import com.github.shirorikka.takanashi.data.speed.LineSpeedState
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import com.github.shirorikka.takanashi.data.speed.SpeedTestFailure
import com.github.shirorikka.takanashi.data.speed.SpeedTestToolbarState
import com.github.shirorikka.takanashi.data.speed.speedTestToolbarState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicLong

/** 详情页可切换的一个播放源。 */
data class DetailSourceOption(
    val source: PlaySource,
    val vodId: String,
    val episodeCount: Int? = null,
    val isPrimary: Boolean = false,
)

/** 源详情加载状态：每个候选播放源独立记录。 */
sealed interface SourceDetailState {
    data object Loading : SourceDetailState
    data class Loaded(val detail: MovieDetail) : SourceDetailState
    data object Failed : SourceDetailState
}

/**
 * 平铺线路列表中的一项（跨播放源）：
 * [option] 所属播放源条目、[lineIndex] 该源详情内的线路下标、[line] 线路本体。
 */
data class DetailLineItem(
    val option: DetailSourceOption,
    val lineIndex: Int,
    val line: PlayLine,
) {
    /** 稳定键：规则标识 + vodId + 线路下标。 */
    val key: String get() = "${option.key}\u0000$lineIndex"

    /** 列表展示名：`源名 · 线路展示名`（合并线路的展示名按源内顺序用 `|` 连接别名）。 */
    val displayName: String get() = "${option.source.name} · ${line.displayName}"

    /** 可播放线路（不含任何 `/share/` 播放页地址）。 */
    val playable: Boolean get() = line.playable

    /** 该线路第 0 集经 [PlaybackUrls.resolve] 后的测速 URL；无集为空串。 */
    val resolvedUrl: String
        get() = line.episodes.firstOrNull()?.url?.let(PlaybackUrls::resolve).orEmpty()
}

/** 播放源条目的稳定详情缓存键（规则标识 + NUL + vodId）。 */
val DetailSourceOption.key: String get() = sourceKey(source.ruleId, vodId)

/**
 * 详情页 UI 状态。
 *
 * @param posterCandidates 从聚合卡片带入的封面候选（切源不清空；新开影片重置）。
 * @param sourceStates 每个候选播放源各自的详情加载状态（`open` 即全部并发拉取）。
 * @param lineSpeedResults 线路测速结果，按 `PlaybackUrls.resolve` 后的完整 URL 存储：
 *   同一 URL 的所有线路行共享结果；切源/选线/选集保留。
 * @param speedTestActive 是否有测速轮次正在进行。
 * @param speedTestCanceled 本轮测速是否已被取消（用户点「取消测速」或离开详情路由中断；
 *   取消后本轮按已结束处理，不显示最快标记）。
 */
data class DetailUiState(
    val loading: Boolean = false,
    val detail: MovieDetail? = null,
    val error: Boolean = false,
    val selectedLineIndex: Int = 0,
    val selectedEpisodeIndex: Int? = null,
    val candidates: List<MovieSourceCandidate> = emptyList(),
    val posterCandidates: List<String> = emptyList(),
    val sources: List<DetailSourceOption> = emptyList(),
    val selectedSource: PlaySource? = null,
    val selectedVodId: String? = null,
    val sourceStates: Map<String, SourceDetailState> = emptyMap(),
    val lineSpeedResults: Map<String, LineSpeedState> = emptyMap(),
    val speedTestActive: Boolean = false,
    val speedTestCanceled: Boolean = false,
) {
    /** 全部已加载源的全部线路平铺（按播放源配置顺序 → 源内线路顺序，含无法播放线路）。 */
    val allLines: List<DetailLineItem>
        get() = sources.flatMap { option ->
            val detail = (sourceStates[option.key] as? SourceDetailState.Loaded)?.detail
                ?: return@flatMap emptyList()
            detail.lines.mapIndexed { index, line -> DetailLineItem(option, index, line) }
        }

    /** 可播放线路平铺列表（主列表展示、参与测速与最快评选）。 */
    val playableLines: List<DetailLineItem>
        get() = allLines.filter { it.playable }

    /** 无法播放的线路（含 `/share/` 播放页地址）：底部折叠区置灰展示、不参与测速。 */
    val unplayableLines: List<DetailLineItem>
        get() = allLines.filter { !it.playable }

    /** 当前待测的唯一 URL 列表（对可播放线路第 0 集 resolve 后去重，忽略空 URL）。 */
    val speedTestUrls: List<String>
        get() = playableLines.map { it.resolvedUrl }.filter { it.isNotBlank() }.distinct()

    /** 工具条状态（主按钮文案、唯一 URL 进度、最快 URL）。 */
    val speedTestToolbar: SpeedTestToolbarState
        get() = speedTestToolbarState(
            targetUrls = speedTestUrls,
            results = lineSpeedResults,
            testing = speedTestActive,
            canceled = speedTestCanceled,
        )

    /** 当前线路；无可播放线路时为 null。 */
    val selectedLine: PlayLine?
        get() = detail?.lines?.getOrNull(selectedLineIndex)?.takeIf { it.playable && it.episodes.isNotEmpty() }

    /** 当前选中平铺项（按选中源 + 选中线路下标匹配）。 */
    val selectedLineItem: DetailLineItem?
        get() {
            val option = selectedSourceOption ?: return null
            val line = detail?.lines?.getOrNull(selectedLineIndex) ?: return null
            return DetailLineItem(option, selectedLineIndex, line)
        }

    /** 当前选中源与影片 id 组成的详情主键；尚未选中源或影片时为 null。 */
    val detailKey: String?
        get() {
            val ruleId = selectedSource?.ruleId ?: return null
            val vodId = selectedVodId ?: return null
            return sourceKey(ruleId, vodId)
        }

    /** 当前选中的源条目。 */
    val selectedSourceOption: DetailSourceOption?
        get() = sources.firstOrNull { it.matches(selectedSource, selectedVodId) }

    /** 是否存在可切换的其他源。 */
    val canSwitchSource: Boolean get() = sources.size > 1

    /** 当前是否正在展示 [source] 上 [vodId] 的影片。 */
    fun isShowing(source: PlaySource, vodId: String): Boolean =
        selectedSource?.ruleId == source.ruleId && selectedVodId == vodId

    /** 指定源条目的加载状态；未列出时视为加载中。 */
    fun sourceState(option: DetailSourceOption): SourceDetailState =
        sourceStates[option.key] ?: SourceDetailState.Loading

    /** 是否正在展示路由主目标影片。 */
    fun matchesRoute(ruleId: String, vodId: String): Boolean {
        val primary = sources.firstOrNull { it.isPrimary } ?: return false
        return primary.source.ruleId == ruleId && primary.vodId == vodId
    }

    /**
     * 有效封面候选：非空详情封面 + 卡片封面候选，按序去重；
     * 详情封面缺失时直接使用卡片候选。
     */
    val effectivePosterCandidates: List<String>
        get() {
            val detailPoster = detail?.posterUrl?.trim()?.takeIf(String::isNotEmpty)
            return (listOfNotNull(detailPoster) + posterCandidates)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
        }
}

/** 源条目是否匹配给定播放源与影片 id（按规则标识 + vodId 判定）。 */
fun DetailSourceOption.matches(source: PlaySource?, vodId: String?): Boolean =
    source != null && this.source.ruleId == source.ruleId && this.vodId == vodId

/**
 * 详情页状态持有者。缓存键与候选匹配统一按 `(规则标识, vodId)`；
 * `open` 并发拉取主源与全部候选源详情；平铺线路派生可播放/无法播放列表；
 * 线路测速结果按 resolve 后 URL 存储（同址共享）。
 */
class DetailController(
    private val repository: DetailRepository,
    private val speedTestRunner: LineSpeedTestRunner,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    private val sourceJobs = mutableMapOf<String, Job>()
    private val sourceLoadPermits = Semaphore(SOURCE_DETAIL_CONCURRENCY)
    private var loadGeneration = 0L

    private var speedTestJob: Job? = null

    // 测速轮次代号：主线程的取消/重开与 scope（默认 Dispatchers.Default）里的
    // 渐进回调跨线程比较，使用 AtomicLong 保证可见性与取消后旧轮次绝不回写新状态。
    private val speedTestGeneration = AtomicLong(0)

    fun open(
        source: PlaySource,
        movieId: String,
        candidates: List<MovieSourceCandidate> = emptyList(),
        posterCandidates: List<String> = emptyList(),
    ) {
        cancelSourceJobs()
        clearSpeedTest()
        val generation = ++loadGeneration
        val options = buildList {
            add(DetailSourceOption(source = source, vodId = movieId, isPrimary = true))
            candidates.forEach { candidate ->
                val alreadyListed = any { it.matches(candidate.source, candidate.vodId) }
                if (!alreadyListed) {
                    add(
                        DetailSourceOption(
                            source = candidate.source,
                            vodId = candidate.vodId,
                            episodeCount = candidate.episodeCount,
                        ),
                    )
                }
            }
        }
        _state.value = DetailUiState(
            loading = true,
            candidates = candidates,
            posterCandidates = posterCandidates.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
            sources = options,
            selectedSource = source,
            selectedVodId = movieId,
            sourceStates = options.associate { it.key to SourceDetailState.Loading },
        )
        options.forEach { option -> startSourceLoad(option, generation) }
    }

    fun failOpen() {
        cancelSourceJobs()
        clearSpeedTest()
        ++loadGeneration
        _state.value = DetailUiState(error = true)
    }

    fun selectSource(option: DetailSourceOption) = selectSource(option.source, option.vodId)

    /**
     * 切换当前选中播放源：
     * - 已加载：展示其详情并默认选中默认线路与第 0 集；
     * - 加载中：选中该源并等待在途请求；
     * - 失败：选中该源、标记加载中并重新拉取（失败 chip 可点击重试）；
     * 不清空也不取消在途测速（跨源测速结果按 URL 保留）。
     */
    fun selectSource(source: PlaySource, vodId: String) {
        val current = _state.value
        val option = current.sources.firstOrNull { it.matches(source, vodId) } ?: return
        if (current.isShowing(source, vodId)) {
            if (current.sourceState(option) is SourceDetailState.Failed) retrySource(option)
            return
        }

        when (val status = current.sourceState(option)) {
            is SourceDetailState.Loaded -> {
                val detail = status.detail
                val lineIndex = defaultLineIndex(detail.lines)
                _state.update { state ->
                    state.copy(
                        loading = false,
                        error = false,
                        detail = detail,
                        selectedSource = option.source,
                        selectedVodId = option.vodId,
                        selectedLineIndex = lineIndex,
                        selectedEpisodeIndex = firstEpisodeIndex(detail, lineIndex),
                    )
                }
            }
            SourceDetailState.Loading -> {
                _state.update { state ->
                    state.copy(
                        loading = true,
                        error = false,
                        detail = null,
                        selectedSource = option.source,
                        selectedVodId = option.vodId,
                        selectedLineIndex = 0,
                        selectedEpisodeIndex = null,
                    )
                }
            }
            SourceDetailState.Failed -> {
                _state.update { state ->
                    state.copy(
                        loading = true,
                        error = false,
                        detail = null,
                        selectedSource = option.source,
                        selectedVodId = option.vodId,
                        selectedLineIndex = 0,
                        selectedEpisodeIndex = null,
                        sourceStates = state.sourceStates + (option.key to SourceDetailState.Loading),
                    )
                }
                startSourceLoad(option, loadGeneration)
            }
        }
    }

    /** 重试当前选中播放源的详情拉取。 */
    fun retry() {
        val option = _state.value.selectedSourceOption ?: return
        retrySource(option)
    }

    /** 重试指定播放源的详情拉取（失败源 chip 点击等）。 */
    fun retrySource(option: DetailSourceOption) {
        val current = _state.value
        if (current.sources.none { it.matches(option.source, option.vodId) }) return
        val showing = current.isShowing(option.source, option.vodId)
        _state.update { state ->
            state.copy(
                loading = if (showing) true else state.loading,
                error = if (showing) false else state.error,
                detail = if (showing) null else state.detail,
                sourceStates = state.sourceStates + (option.key to SourceDetailState.Loading),
            )
        }
        startSourceLoad(option, loadGeneration)
    }

    /** 在当前选中源内切换线路（同名集优先，找不到回退第 0 集）；无法播放的线路不可选中。 */
    fun selectLine(index: Int) {
        _state.update { state ->
            val targetLine = state.detail?.lines?.getOrNull(index) ?: return@update state
            if (!targetLine.playable) return@update state
            val previousEpisodeName = state.selectedLine
                ?.episodes
                ?.getOrNull(state.selectedEpisodeIndex ?: -1)
                ?.name
            state.copy(
                selectedLineIndex = index,
                selectedEpisodeIndex = targetEpisodeIndex(targetLine, previousEpisodeName),
            )
        }
    }

    /** 点击平铺线路行：切到对应播放源并选中该线路（沿用同名集逻辑）。 */
    fun selectLine(option: DetailSourceOption, lineIndex: Int) {
        val target = _state.value.sources.firstOrNull { it.matches(option.source, option.vodId) } ?: return
        val previousEpisodeName = _state.value.let { state ->
            state.selectedLine?.episodes?.getOrNull(state.selectedEpisodeIndex ?: -1)?.name
        }
        when (val status = _state.value.sourceState(target)) {
            is SourceDetailState.Loaded -> {
                val detail = status.detail
                val targetLine = detail.lines.getOrNull(lineIndex) ?: return
                if (!targetLine.playable) return
                _state.update { state ->
                    state.copy(
                        loading = false,
                        error = false,
                        detail = detail,
                        selectedSource = target.source,
                        selectedVodId = target.vodId,
                        selectedLineIndex = lineIndex,
                        selectedEpisodeIndex = targetEpisodeIndex(targetLine, previousEpisodeName),
                    )
                }
            }
            SourceDetailState.Loading, SourceDetailState.Failed -> {
                selectSource(target)
            }
        }
    }

    fun selectEpisode(index: Int) {
        _state.update { state ->
            val count = state.selectedLine?.episodes?.size ?: 0
            if (index in 0 until count) state.copy(selectedEpisodeIndex = index) else state
        }
    }

    /**
     * 对当前页面全部可播放线路发起一轮手动测速（已有轮次进行中时忽略）。
     * 收集全部可播放线路第 0 集、resolve 后按完整 URL 去重后交给 runner；
     * 同 URL 的多条线路共享同一结果；每条 URL 完成即渐进更新。
     */
    fun startSpeedTest() {
        val current = _state.value
        if (current.speedTestActive) return
        val urls = current.speedTestUrls
        if (urls.isEmpty()) return
        speedTestJob?.cancel()
        val generation = speedTestGeneration.incrementAndGet()
        _state.update { state ->
            state.copy(
                lineSpeedResults = urls.associateWith { LineSpeedState.Idle },
                speedTestActive = true,
                speedTestCanceled = false,
            )
        }
        speedTestJob = scope.launch {
            try {
                speedTestRunner.run(urls) { index, lineState ->
                    val url = urls.getOrNull(index) ?: return@run
                    if (generation != speedTestGeneration.get()) return@run
                    _state.update { state ->
                        if (generation != speedTestGeneration.get() || !state.speedTestActive) {
                            state
                        } else {
                            state.copy(lineSpeedResults = state.lineSpeedResults + (url to lineState))
                        }
                    }
                }
                if (generation != speedTestGeneration.get()) return@launch
                _state.update { state ->
                    if (generation != speedTestGeneration.get()) state else state.copy(speedTestActive = false)
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                // 防御性兜底：编排器若意外抛出非取消异常，也必须结束本轮避免进度卡死
                if (generation != speedTestGeneration.get()) return@launch
                _state.update { state ->
                    if (generation != speedTestGeneration.get()) {
                        state
                    } else {
                        state.copy(
                            lineSpeedResults = unfinishedToFailure(state.lineSpeedResults),
                            speedTestActive = false,
                        )
                    }
                }
            }
        }
    }

    /**
     * 取消在途测速：取消在途请求，已完成结果保留，未完成 URL 回待测，
     * 本轮按已结束处理（不显示最快标记）。
     */
    fun cancelSpeedTest() {
        interruptSpeedTest()
    }

    /** 清空全部测速结果并重跑当前页面全部可播放线路。 */
    fun retestSpeedTest() {
        cancelSpeedTestJob()
        _state.update { state ->
            state.copy(
                lineSpeedResults = emptyMap(),
                speedTestActive = false,
                speedTestCanceled = false,
            )
        }
        startSpeedTest()
    }

    /**
     * 离开详情路由（包括进入播放页）：立即取消在途测速（避免占用播放带宽），
     * 已完成结果保留在控制器内存中，返回同一影片详情仍可见；
     * 未完成 URL 回「待测」，本轮按已结束（取消）处理：返回后主按钮为「重新测速」，
     * 不显示最快标记。未开始或已完成时状态不变。
     */
    fun cancelSpeedTestOnLeave() {
        cancelSpeedTest()
    }

    /** 取消在途测速并标记本轮已取消（未在测速时无操作；用户取消与离开详情路由共用）。 */
    private fun interruptSpeedTest() {
        if (!_state.value.speedTestActive) return
        cancelSpeedTestJob()
        _state.update { state ->
            state.copy(
                lineSpeedResults = unfinishedToIdle(state.lineSpeedResults),
                speedTestActive = false,
                speedTestCanceled = true,
            )
        }
    }

    private fun cancelSpeedTestJob() {
        speedTestJob?.cancel()
        speedTestJob = null
        speedTestGeneration.incrementAndGet()
    }

    /** 取消在途测速并清空结果（open/failOpen 时调用）。 */
    private fun clearSpeedTest() {
        cancelSpeedTestJob()
        _state.update { state ->
            if (state.lineSpeedResults.isEmpty() && !state.speedTestActive && !state.speedTestCanceled) {
                state
            } else {
                state.copy(
                    lineSpeedResults = emptyMap(),
                    speedTestActive = false,
                    speedTestCanceled = false,
                )
            }
        }
    }

    private fun cancelSourceJobs() {
        sourceJobs.values.forEach { it.cancel() }
        sourceJobs.clear()
    }

    private fun startSourceLoad(option: DetailSourceOption, generation: Long) {
        val key = option.key
        sourceJobs[key]?.cancel()
        sourceJobs[key] = scope.launch {
            try {
                val detail = sourceLoadPermits.withPermit {
                    repository.fetchDetail(option.source, option.vodId)
                }
                if (generation != loadGeneration) return@launch
                _state.update { state ->
                    if (generation != loadGeneration) {
                        state
                    } else {
                        state.afterSourceLoaded(option, detail)
                    }
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                if (generation != loadGeneration) return@launch
                _state.update { state ->
                    if (generation != loadGeneration) {
                        state
                    } else {
                        state.afterSourceFailed(option)
                    }
                }
            }
        }
    }

    /** 某源详情加载成功：更新源状态；若正展示该源则同步 detail 与选中线路（默认线路）。 */
    private fun DetailUiState.afterSourceLoaded(
        option: DetailSourceOption,
        detail: MovieDetail,
    ): DetailUiState {
        val loadedStates = sourceStates + (option.key to SourceDetailState.Loaded(detail))
        if (!isShowing(option.source, option.vodId)) {
            return copy(sourceStates = loadedStates)
        }
        val lineIndex = defaultLineIndex(detail.lines)
        return copy(
            loading = false,
            error = false,
            detail = detail,
            selectedLineIndex = lineIndex,
            selectedEpisodeIndex = firstEpisodeIndex(detail, lineIndex),
            sourceStates = loadedStates,
        )
    }

    /** 某源详情加载失败：更新源状态；若正展示该源则标记错误并保留其他源入口。 */
    private fun DetailUiState.afterSourceFailed(option: DetailSourceOption): DetailUiState {
        val failedStates = sourceStates + (option.key to SourceDetailState.Failed)
        if (!isShowing(option.source, option.vodId)) {
            return copy(sourceStates = failedStates)
        }
        return copy(
            loading = false,
            error = true,
            detail = null,
            selectedEpisodeIndex = null,
            sourceStates = failedStates,
        )
    }
}

/** 详情页并发拉取候选源详情的上限。 */
const val SOURCE_DETAIL_CONCURRENCY = 6

private fun sourceKey(ruleId: String, vodId: String): String = "$ruleId\u0000$vodId"

/** 目标线路中按同名集选下标；找不到回退第 0 集。 */
private fun targetEpisodeIndex(line: PlayLine, previousEpisodeName: String?): Int? = when {
    line.episodes.isEmpty() -> null
    previousEpisodeName == null -> 0
    else -> line.episodes.indexOfFirst { it.name == previousEpisodeName }.takeIf { it >= 0 } ?: 0
}

/** 默认线路第 0 集：该线路可播放且有集则为 0，否则 null。 */
private fun firstEpisodeIndex(detail: MovieDetail, lineIndex: Int): Int? {
    val line = detail.lines.getOrNull(lineIndex) ?: return null
    return if (line.playable && line.episodes.isNotEmpty()) 0 else null
}

private fun unfinishedToIdle(results: Map<String, LineSpeedState>): Map<String, LineSpeedState> =
    results.mapValues { (_, state) ->
        if (state is LineSpeedState.Testing) LineSpeedState.Idle else state
    }

private fun unfinishedToFailure(results: Map<String, LineSpeedState>): Map<String, LineSpeedState> =
    results.mapValues { (_, state) ->
        if (state is LineSpeedState.Testing) LineSpeedState.Failed(SpeedTestFailure.Unreachable) else state
    }
