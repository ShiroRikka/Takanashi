package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.detail.MovieDetail
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.detail.defaultLineIndex
import com.github.shirorikka.takanashi.data.search.MovieSourceCandidate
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
import java.util.concurrent.atomic.AtomicLong

/** 详情页可切换的一个播放源。 */
data class DetailSourceOption(
    val source: PlaySource,
    val vodId: String,
    val episodeCount: Int? = null,
    val isPrimary: Boolean = false,
)

/**
 * 详情页 UI 状态。
 *
 * @param posterCandidates 从聚合卡片带入的封面候选（切源不清空；新开影片重置）。
 * @param lineSpeedResults 当前详情线路测速结果（按 `detail.lines` 下标存于本次详情会话内存）。
 * @param speedTestActive 是否有测速轮次正在进行。
 * @param speedTestCanceled 本轮测速是否已被取消（用户点「取消测速」或离开详情路由中断；
 *   取消后本轮按已结束处理，不显示最快/选最快）。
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
    val lineSpeedResults: Map<Int, LineSpeedState> = emptyMap(),
    val speedTestActive: Boolean = false,
    val speedTestCanceled: Boolean = false,
) {
    /** 工具条状态（主按钮文案、进度、最快线路下标与「选最快」可用性）。 */
    val speedTestToolbar: SpeedTestToolbarState
        get() = speedTestToolbarState(
            total = detail?.lines?.size ?: 0,
            results = lineSpeedResults,
            testing = speedTestActive,
            canceled = speedTestCanceled,
            selectedLineIndex = selectedLineIndex,
        )
    /** 当前线路；无可播放线路时为 null。 */
    val selectedLine: PlayLine? get() = detail?.lines?.getOrNull(selectedLineIndex)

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

    /** 当前状态是否对应路由主目标（规则标识, vodId）。 */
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
 * 加载/切换源成功时按默认线路判定重置选中线路与集。
 */
class DetailController(
    private val repository: DetailRepository,
    private val speedTestRunner: LineSpeedTestRunner,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _state = MutableStateFlow(DetailUiState())
    val state: StateFlow<DetailUiState> = _state.asStateFlow()

    private var loadJob: Job? = null
    private var loadGeneration = 0L

    private var speedTestJob: Job? = null

    // 测速轮次代号：主线程的取消/重开与 scope（默认 Dispatchers.Default）里的
    // 渐进回调跨线程比较，使用 AtomicLong 保证可见性与取消后旧轮次绝不回写新状态。
    private val speedTestGeneration = AtomicLong(0)

    /** 缓存键 `ruleId + NUL + vodId`。 */
    private val detailsBySource = mutableMapOf<String, MovieDetail>()

    fun open(
        source: PlaySource,
        movieId: String,
        candidates: List<MovieSourceCandidate> = emptyList(),
        posterCandidates: List<String> = emptyList(),
    ) {
        loadJob?.cancel()
        clearSpeedTest()
        val generation = ++loadGeneration
        detailsBySource.clear()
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
        )
        startLoad(source, movieId, generation)
    }

    fun failOpen() {
        loadJob?.cancel()
        clearSpeedTest()
        ++loadGeneration
        detailsBySource.clear()
        _state.value = DetailUiState(error = true)
    }

    fun selectSource(option: DetailSourceOption) = selectSource(option.source, option.vodId)

    fun selectSource(source: PlaySource, vodId: String) {
        val current = _state.value
        val option = current.sources.firstOrNull { it.matches(source, vodId) } ?: return
        if (current.isShowing(source, vodId)) return

        loadJob?.cancel()
        clearSpeedTest()
        val generation = ++loadGeneration
        val key = sourceKey(source.ruleId, vodId)
        val cached = detailsBySource[key]
        if (cached != null) {
            val lineIndex = defaultLineIndex(cached.lines)
            _state.update { state ->
                state.copy(
                    loading = false,
                    error = false,
                    detail = cached,
                    selectedSource = option.source,
                    selectedVodId = option.vodId,
                    selectedLineIndex = lineIndex,
                    selectedEpisodeIndex = firstEpisodeIndex(cached, lineIndex),
                )
            }
            return
        }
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
        startLoad(option.source, option.vodId, generation)
    }

    fun retry() {
        val current = _state.value
        val source = current.selectedSource ?: return
        val vodId = current.selectedVodId ?: return
        loadJob?.cancel()
        clearSpeedTest()
        val generation = ++loadGeneration
        val cached = detailsBySource[sourceKey(source.ruleId, vodId)]
        _state.update { state ->
            state.copy(loading = true, error = false, detail = cached)
        }
        startLoad(source, vodId, generation)
    }

    fun selectLine(index: Int) {
        _state.update { state ->
            val targetLine = state.detail?.lines?.getOrNull(index) ?: return@update state
            val previousEpisodeName = state.selectedLine
                ?.episodes
                ?.getOrNull(state.selectedEpisodeIndex ?: -1)
                ?.name
            val episodeIndex = when {
                targetLine.episodes.isEmpty() -> null
                previousEpisodeName == null -> 0
                else -> targetLine.episodes
                    .indexOfFirst { it.name == previousEpisodeName }
                    .takeIf { it >= 0 } ?: 0
            }
            state.copy(selectedLineIndex = index, selectedEpisodeIndex = episodeIndex)
        }
    }

    fun selectEpisode(index: Int) {
        _state.update { state ->
            val count = state.selectedLine?.episodes?.size ?: 0
            if (index in 0 until count) state.copy(selectedEpisodeIndex = index) else state
        }
    }

    /**
     * 对当前详情全部线路发起一轮手动测速（已有轮次进行中时忽略）。
     * 每条线路完成即渐进更新结果；测速失败/不支持不影响详情、默认线路与缓存。
     */
    fun startSpeedTest() {
        val current = _state.value
        if (current.speedTestActive) return
        val detail = current.detail ?: return
        val lines = detail.lines
        if (lines.isEmpty()) return
        speedTestJob?.cancel()
        val generation = speedTestGeneration.incrementAndGet()
        _state.update { state ->
            state.copy(
                lineSpeedResults = lines.indices.associateWith { LineSpeedState.Idle },
                speedTestActive = true,
                speedTestCanceled = false,
            )
        }
        val urls = lines.map { it.episodes.firstOrNull()?.url.orEmpty() }
        speedTestJob = scope.launch {
            try {
                speedTestRunner.run(urls) { index, lineState ->
                    if (generation != speedTestGeneration.get()) return@run
                    _state.update { state ->
                        if (generation != speedTestGeneration.get() || !state.speedTestActive) {
                            state
                        } else {
                            state.copy(lineSpeedResults = state.lineSpeedResults + (index to lineState))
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
     * 取消在途测速：取消在途请求，已完成线路保留，未完成回待测，
     * 本轮按已结束处理（不显示最快/选最快）。
     */
    fun cancelSpeedTest() {
        interruptSpeedTest()
    }

    /** 清空全部测速结果并重跑全部线路。 */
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
     * 选最快线路：只调用 [selectLine]（沿用同名集逻辑），不自动播放、不改默认线路。
     * 当前选中已是最快或不存在最快线路时不改变选中状态。
     */
    fun selectFastestLine() {
        val toolbar = _state.value.speedTestToolbar
        val fastest = toolbar.fastestIndex ?: return
        if (!toolbar.pickFastestEnabled) return
        selectLine(fastest)
    }

    /**
     * 离开详情路由（包括进入播放页）：立即取消在途测速（避免占用播放带宽），
     * 已完成结果保留在控制器内存中，返回同一影片详情仍可见；
     * 未完成线路回「待测」，本轮按已结束（取消）处理：返回后主按钮为「重新测速」，
     * 不显示最快/选最快（与用户点「取消测速」一致，见规格 §3.6 与 #139）。
     * 未开始或已完成时状态不变（已完成一轮的最快标记仍保留）。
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

    /** 取消在途测速并清空结果（open/selectSource/retry 时调用）。 */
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

    private fun unfinishedToIdle(results: Map<Int, LineSpeedState>): Map<Int, LineSpeedState> =
        results.mapValues { (_, state) ->
            if (state is LineSpeedState.Testing) LineSpeedState.Idle else state
        }

    private fun unfinishedToFailure(results: Map<Int, LineSpeedState>): Map<Int, LineSpeedState> =
        results.mapValues { (_, state) ->
            if (state is LineSpeedState.Testing) LineSpeedState.Failed(SpeedTestFailure.Unreachable) else state
        }

    private fun startLoad(source: PlaySource, vodId: String, generation: Long) {
        val key = sourceKey(source.ruleId, vodId)
        loadJob = scope.launch {
            try {
                val detail = repository.fetchDetail(source, vodId)
                if (generation != loadGeneration) return@launch
                detailsBySource[key] = detail
                _state.update { state ->
                    if (generation != loadGeneration || !state.isShowing(source, vodId)) {
                        state
                    } else {
                        val lineIndex = defaultLineIndex(detail.lines)
                        state.copy(
                            loading = false,
                            error = false,
                            detail = detail,
                            selectedLineIndex = lineIndex,
                            selectedEpisodeIndex = firstEpisodeIndex(detail, lineIndex),
                        )
                    }
                }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                if (generation != loadGeneration) return@launch
                _state.update { state ->
                    if (generation != loadGeneration || !state.isShowing(source, vodId)) {
                        state
                    } else {
                        state.copy(loading = false, error = true, detail = detailsBySource[key])
                    }
                }
            }
        }
    }
}

private fun sourceKey(ruleId: String, vodId: String): String = "$ruleId\u0000$vodId"

/** 默认线路第 0 集：该线路有集则为 0，否则 null。 */
private fun firstEpisodeIndex(detail: MovieDetail, lineIndex: Int): Int? =
    if (detail.lines.getOrNull(lineIndex)?.episodes?.isNotEmpty() == true) 0 else null
