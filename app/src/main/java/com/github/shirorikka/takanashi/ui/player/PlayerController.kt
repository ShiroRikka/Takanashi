package com.github.shirorikka.takanashi.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.source.PlaybackUrls
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.PlayRecord
import com.github.shirorikka.takanashi.data.user.PlayProgress
import com.github.shirorikka.takanashi.data.user.PlaybackPosition
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import com.github.shirorikka.takanashi.ui.cast.CastController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 播放页状态持有者：持有 [PlayerUiState]，把"播放失败"与"重试并切换线路"
 * 两个事件翻译成 [PlayerLogic] 的状态变化，并驱动 ExoPlayer 换源。
 *
 * 同时承担自定义控制层的全部动作：播放/暂停、拖动进度、倍速切换（即时生效并
 * 经 [UserDataStore] 持久化，下次进入播放页恢复）、锁定/解锁、控制层显隐、
 * 全屏/方向相位（[onFullscreenKey]、[exitFullscreen]、[onOrientationChanged]，
 * 状态见 [PlayerUiState.phase]，转移见 [reduce]），
 * 以及选集/换源底部面板的显隐与线路/集切换（[selectLine]、[selectEpisode]）。
 *
 * 播放结束（STATE_ENDED）交给 [PlayerLogic.onPlaybackEnded] 状态机：自动下一集
 * 开启且当前线路有下一集时自动切到下一集并重新加载；最后一集或关闭时进入结束态
 * （[PlayerController.replay] 可重播当前集）；重复的结束事件被去重。自动下一集
 * 开关同样经 [UserDataStore] 持久化（默认开启，[setAutoNextEpisode] 修改）。
 *
 * 线路/集变化时把当前地址喂给 [castController]：播放页的投屏状态由它持有，
 * 本类只负责在正确时机通知"播的内容换了"。
 *
 * 投屏与本地播放共存（issue #35）：播放页观察投屏状态变化后在投屏成功/停止时
 * 调用 [onCastActiveChanged]。投屏开始/投屏中本地播放器保持暂停（换集、换线、
 * 自动下一集只加载新媒体不播放，[loadCurrent] 用 playWhenReady = false）；
 * 停止投屏后按投屏前是否在播恢复播放，原本暂停/失败/结束时保持暂停并提示
 * 可继续播放（[PlayerUiState.castStopHint]，[dismissCastStopHint] 清除）。
 *
 * 断点续播与播放记录（issue #34）：[start] 携带 [PlaybackMovieInfo] 时，
 * - 读取（[UserDataStore] 中按源 api + vodId 唯一的 [PlayRecord]）与当前集匹配的
 *   未完成记录，在播放器 READY 后 seek 到记录位置（只应用一次；用户手动 seek、
 *   切集/换线/自动下一集/重播都会作废待应用的续播）；
 * - 暂停、退出（[release]）、切集/换线、播放结束、重播时立即保存；
 *   播放中由 [refreshProgress]（UI 每 500ms 驱动）按 [PlayProgress.SAVE_INTERVAL_MS]
 *   节流，约每 5 秒保存一次；
 * - 位置达到完成阈值（≥ 时长 95% 或距结尾 10 秒内）或播放器报告结束时标记完成，
 *   已完成的集下次从头播放、不续播；达到阈值/结束的处理见 [PlayProgress]。
 *
 * ExoPlayer 的具体实例由 UI 层创建（需要 Context），本类只通过 [attach]/
 * [release] 观察其事件并下发命令，因此可以在 JVM 上单测状态机与播放器委托。
 *
 * @param userDataStore 倍速、自动下一集偏好与播放记录持久化；默认纯内存实现便于测试。
 * @param scope 读取偏好、收集广告过滤/投屏事件与派发一次性用户数据写入的协程作用域；生产由 MainActivity
 *   注入从 Activity 父作用域派生的主线程作用域，确保对播放器的调用发生在 ExoPlayer 的
 *   application 线程上；Activity 销毁取消父作用域后旧收集器与后台任务停止，但播放记录
 *   最终保存与偏好写入等一次性用户数据写入脱离已取消的父 Job 运行至完成，避免退出
 *   瞬间丢失落盘。
 * @param nowMillis 当前时间（毫秒），用于记录更新时间与周期保存节流；测试可注入假时钟。
 * @param adFilterPreference 广告过滤全局开关的单一真源（须由调用方显式注入，避免绕过共享实例）；
 *   状态同步观察其 `enabled` 流，本机解析器经 [adFilterEnabled] 实时读取开关；
 *   投屏 Sheet 直投说明据此追加附注。
 */
class PlayerController(
    private val castController: CastController,
    private val userDataStore: UserDataStore = InMemoryUserDataStore(),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val adFilterPreference: AdFilterPreference,
) {

    /** 广告过滤开关（与设置页、中转投屏共用的单一真源）：状态同步观察其 `enabled` 流；
     *  投屏 Sheet 在直投说明旁追加「直投不经过手机」附注。 */
    val adFilterEnabled: StateFlow<Boolean> = adFilterPreference.enabled

    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var player: Player? = null
    private var lastMediaUrl: String? = null

    /**
     * 媒体加载代号：每次 [loadCurrent] 实际下发 [MediaItem] 时递增（规格 §2.8）。
     * 本机解析器在创建媒体源时捕获该代号并随过滤结果回调，用于丢弃旧加载的迟到回调
     * 与同一代号内的重复提示。
     */
    @Volatile
    private var loadGeneration = 0L

    /** 对外可读的媒体加载代号（供 media3 适配层在创建媒体源时捕获）。 */
    val mediaLoadGeneration: Long get() = loadGeneration

    /** 已提示过的最大加载代号：每个代号最多提示一次（播放列表刷新不重复刷屏）。 */
    @Volatile
    private var lastHintedLoadGeneration = -1L

    init {
        // 观察单一真源：设置页切换开关后播放页状态同步（本机重载由后续入口负责）
        scope.launch {
            adFilterPreference.enabled.collect { enabled ->
                _state.update { PlayerLogic.setAdFilterEnabled(it, enabled) }
            }
        }
        // 中转投屏：代理侧处理播放列表时过滤掉分片的结果（CastController 已按每次投屏会话
        // 去重，每会话至多一次 count > 0）走同一轻提示槽位；只观察开关状态变化不会触发重投。
        // 与媒体加载代号无关，不经过本机解析器的代号去重；构造即收集，避免错过早到事件。
        scope.launch {
            castController.adFilteredEvents.collect { count ->
                if (count > 0) {
                    _state.update { PlayerLogic.showAdFilterHint(it, count) }
                }
            }
        }
    }

    /** 用户本次会话是否已手动改过倍速：冷启动迟到的持久化旧值不能覆盖新选择。 */
    private var speedChosenByUser = false
    /** 用户本次会话是否已手动改过自动下一集开关：同样不让迟到的旧值覆盖。 */
    private var autoNextChosenByUser = false

    /** 当前播放影片的元信息（规范化后）；null 表示没有有效唯一键，不读写播放记录。 */
    private var movieInfo: PlaybackMovieInfo? = null
    /** 待应用的续播位置（毫秒）；播放器 READY 时只应用一次。 */
    private var pendingSeekMs: Long? = null
    /** 进行中的续播记录查询；切集/换线/手动 seek/重播/退出时取消并递增代号作废。 */
    private var resumeLookupJob: Job? = null
    private var resumeGeneration = 0L
    /** 本次播放会话最近一次成功写入（或乐观写入）的记录，用于跳过内容相同的重复写盘。 */
    private var lastPersistedRecord: PlayRecord? = null
    /** 播放中周期保存的节流计时起点（最近一次周期保存/开始播放的时刻）。 */
    private var lastPeriodicSaveAtMs: Long? = null
    /** 广告过滤开关触发的本机媒体源重载进行中：重建后的瞬时 0 进度不写入播放记录。 */
    private var reloadingForAdFilter = false
    /** 本次广告过滤重载在 READY 并 seek 回原位置后是否继续播放（切换前是否在播）。 */
    private var resumePlaybackAfterAdFilterReload = false

    private val playerListener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) {
            onPlaybackFailed()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val wasPlaying = _state.value.isPlaying
            if (isPlaying) {
                // 真正开始播放时重置周期保存的节流计时
                if (!wasPlaying) lastPeriodicSaveAtMs = nowMillis()
            } else {
                lastPeriodicSaveAtMs = null
            }
            _state.update { current -> PlayerLogic.setPlaying(current, isPlaying) }
            if (!isPlaying) {
                // 暂停（含播放器自身暂停/缓冲中断）时保存当前线路/集/位置与完成标记
                saveCurrentProgress()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                handlePlaybackEnded()
                return
            }
            _state.update { current ->
                PlayerLogic.setBuffering(current, playbackState == Player.STATE_BUFFERING)
            }
            if (playbackState == Player.STATE_READY) {
                applyPendingSeekIfReady()
                finishAdFilterReloadIfReady()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            _state.update { current ->
                PlayerLogic.withProgress(
                    state = current,
                    positionMs = newPosition.positionMs,
                    durationMs = current.durationMs,
                )
            }
        }

        override fun onRenderedFirstFrame() {
            onFirstFrameRendered()
        }
    }

    /**
     * 进入播放页：用详情页的线路列表与用户点选的线路/集初始化状态。
     * 集下标越界时退回该线路第 0 集。保留当前会话的倍速选择并恢复持久化倍速。
     *
     * @param movie 当前影片元信息；提供且（源 api, vodId）均非空白时启用断点续播与
     *   播放记录保存，为 null 或键空白时不读写播放记录（既有调用点可不传）。
     */
    fun start(
        lines: List<PlayLine>,
        lineIndex: Int,
        episodeIndex: Int,
        movie: PlaybackMovieInfo? = null,
    ) {
        val currentSpeed = _state.value.speed
        val currentAutoNext = _state.value.autoNextEpisode
        val currentAdFilterEnabled = _state.value.adFilterEnabled
        val initial = PlayerUiState.from(lines)
        val onLine = PlayerLogic.selectLine(initial, lineIndex)
        // 先清掉初始选中的第 0 集，再按用户点选的下标选集（越界时 selectEpisode 忽略）
        _state.value = PlayerLogic.selectEpisode(
            onLine.copy(episodeIndex = null),
            episodeIndex,
        ).copy(
            speed = currentSpeed,
            autoNextEpisode = currentAutoNext,
            adFilterEnabled = currentAdFilterEnabled,
            locked = false,
            controlsVisible = true,
            phase = PlayerPhase.Inline,
            volume = 1f,
            brightness = Float.NaN,
            hasRenderedFirstFrame = false,
            // 投屏状态由应用级 CastController 持有：进入播放页时仍在投屏则只加载不播放
            castActive = castController.state.value.castConnected,
            wasPlayingBeforeCast = false,
            castStopHint = CastStopHint.None,
            adFilterHint = null,
        )
        movieInfo = movie?.normalizedOrNull()
        lastPersistedRecord = null
        lastPeriodicSaveAtMs = null
        clearPendingResume()
        lookupResumePosition()
        loadSpeedPreference()
        loadAutoNextPreference()
        notifyCastMedia()
        loadCurrent()
    }

    /** 绑定播放器实例并加载当前集；重复调用会换绑。新绑定时应用上次选中的倍速。 */
    fun attach(player: Player) {
        if (this.player === player) return
        this.player?.removeListener(playerListener)
        this.player = player
        player.addListener(playerListener)
        applySpeed(_state.value.speed)
        syncFromPlayer(player)
        loadCurrent()
        applyPendingSeekIfReady()
    }

    /**
     * 解绑播放器。同时清掉 [lastMediaUrl]：UI 层每次进入播放页都会新建一个
     * ExoPlayer，若保留上次的地址，[loadCurrent] 会误判"地址未变"而跳过
     * setMediaItem，导致新播放器没有媒体源（黑屏且不报错）。
     *
     * 退出前保存当前播放进度（暂停/退出保存，issue #34；播放器尚未就绪且没有
     * 可用进度时跳过保存，避免用 0/0 覆盖已有续播位置）；待应用的续播与
     * 查询一并作废。状态（含当前倍速）保留：下次 start() 覆盖线路/集并重新读取
     * 持久化偏好，使同一会话内离开再进入仍保持倍速。
     */
    fun release() {
        saveCurrentProgress()
        lastPeriodicSaveAtMs = null
        clearPendingResume()
        player?.removeListener(playerListener)
        player = null
        lastMediaUrl = null
        // 离开播放页清掉锁定态；方向恢复由页面层 DisposableEffect 负责
        _state.update { it.copy(locked = false) }
    }

    /**
     * 播放失败（403/超时/解码错误）：标记当前线路失败并进入错误态，
     * 等待用户决定是否切换线路。全部线路失败时置 allLinesFailed。
     */
    fun onPlaybackFailed() {
        // 广告过滤重载期间出错时 READY 不会到达：清掉重载抑制标志，失败后仍可保存进度
        resetAdFilterReload()
        _state.value = PlayerLogic.markCurrentLineFailed(_state.value)
        if (_state.value.allLinesFailed) player?.stop()
    }

    /** 用户点击"重试当前集"：清错误态并按当前线路/集从头重新加载（不切换线路）。 */
    fun retryCurrent() {
        val current = _state.value
        _state.value = PlayerLogic.dismissPlayerHint(
            current.copy(showError = false, allLinesFailed = false).resetPlaybackProgress(),
        )
        clearPendingResume()
        loadCurrent(reload = true)
    }

    /** 用户点击"重试并切换线路"：切到下一条未失败线路并重新加载。 */
    fun retryAndSwitchLine() {
        _state.value = PlayerLogic.dismissPlayerHint(PlayerLogic.retryAndSwitchLine(_state.value))
        if (_state.value.allLinesFailed) {
            // 全部线路失败：没有可重试的地址，停播并保留明确失败提示
            player?.stop()
            lastMediaUrl = null
            return
        }
        // 换线路后按新线路/集从头更新播放记录
        clearPendingResume()
        resetProgressRecord()
        // 切换线路后地址必然变化；若目标地址与上次相同则强制重建（重试语义）
        notifyCastMedia()
        loadCurrent(reload = true)
    }

    /**
     * 播放器报告当前集播完（STATE_ENDED）：交给 [PlayerLogic.onPlaybackEnded] 决定
     * 自动下一集 / 进入结束态 / 忽略重复事件。自动下一集时同步投屏媒体信息、按
     * 下一集（位置 0）更新播放记录并重新加载；结束态停在当前集并保存完成记录，
     * 等待用户重播或返回，不自动循环。
     */
    private fun handlePlaybackEnded() {
        val outcome = PlayerLogic.onPlaybackEnded(_state.value)
        _state.value = PlayerLogic.dismissPlayerHint(outcome.state)
        when (outcome) {
            is PlaybackEndOutcome.AutoAdvance -> {
                clearPendingResume()
                resetProgressRecord()
                notifyCastMedia()
                loadCurrent(reload = true)
            }
            is PlaybackEndOutcome.ShowEnded -> {
                lastPeriodicSaveAtMs = null
                saveCurrentProgress(ended = true)
            }
            is PlaybackEndOutcome.Ignore -> Unit
        }
    }

    /**
     * 重播当前集（结束态下点"重播"）：清除结束态并把进度归零后重新播放；
     * 播放记录同步重置为当前集位置 0、未完成，再次播完仍按当前自动下一集开关处理。
     */
    fun replay() {
        _state.value = PlayerLogic.dismissPlayerHint(PlayerLogic.replay(_state.value))
        clearPendingResume()
        resetProgressRecord()
        lastPeriodicSaveAtMs = nowMillis()
        val target = player ?: return
        target.seekTo(0L)
        // 投屏期间本地保持暂停：只重置进度与结束态，不启动本地播放
        if (_state.value.castActive) return
        target.play()
        _state.update { PlayerLogic.setPlaying(it, true) }
    }

    // ---- 选集/换源底部面板 ----

    /**
     * 选集：切到当前线路的第 [episodeIndex] 集并立即加载新地址。
     * 越界下标或没有当前线路时忽略；与当前集相同不重载，但处于播放失败态时
     * 视为重试（清除错误并重新加载）。切换成功后自动收起面板并同步投屏媒体信息，
     * 播放记录更新为新集位置 0、未完成，待播放进度再写入。
     */
    fun selectEpisode(episodeIndex: Int) {
        val current = _state.value
        val line = current.currentLine ?: return
        if (line.episodeAt(episodeIndex) == null) return
        if (episodeIndex == current.episodeIndex && !current.showError) return
        applyEpisodeChange(PlayerLogic.selectEpisode(current, episodeIndex))
    }

    /**
     * 相邻集键「上一集」：切到当前线路上一集并立即加载新地址；首集越界或没有当前集时
     * 忽略。与 [selectEpisode] 同链路：同步投屏媒体信息（已投出的电视据此提示重新投屏），
     * 投屏中只准备不播，播放记录更新为新集位置 0、未完成。
     */
    fun previousEpisode() {
        moveToAdjacentEpisode(PlayerLogic::previousEpisode)
    }

    /**
     * 相邻集键「下一集」：切到当前线路下一集并立即加载新地址；末集越界或没有当前集时
     * 忽略。与 [previousEpisode] 同链路（切集 → 重载 → 记录归零、同步投屏媒体信息）。
     */
    fun nextEpisode() {
        moveToAdjacentEpisode(PlayerLogic::nextEpisode)
    }

    private fun moveToAdjacentEpisode(transition: (PlayerUiState) -> PlayerUiState) {
        val current = _state.value
        val target = transition(current)
        if (target.episodeIndex == current.episodeIndex) return
        applyEpisodeChange(target)
    }

    /** 选集 / 相邻集键共用的落盘链路：收起面板、清待续播、重置记录、通知投屏、重载媒体。 */
    private fun applyEpisodeChange(target: PlayerUiState) {
        _state.value = PlayerLogic.dismissPlayerHint(PlayerLogic.closePanel(target))
        clearPendingResume()
        resetProgressRecord()
        notifyCastMedia()
        loadCurrent(reload = true)
    }

    /**
     * 换线路：切到第 [lineIndex] 条线路，优先保持同名集，找不到时退回该线路第 0 集；
     * 越界下标、空线路或重复点击当前线路时忽略。清除失败态，面板保持展开以便继续
     * 选集；立即加载新地址并同步投屏媒体信息（已投出的电视据此提示重新投屏），
     * 播放记录更新为新线路/集位置 0、未完成。
     */
    fun selectLine(lineIndex: Int) {
        val current = _state.value
        val line = current.lines.getOrNull(lineIndex) ?: return
        if (line.episodes.isEmpty()) return
        if (lineIndex == current.lineIndex) return
        _state.value = PlayerLogic.dismissPlayerHint(PlayerLogic.selectLine(current, lineIndex))
        clearPendingResume()
        resetProgressRecord()
        notifyCastMedia()
        loadCurrent(reload = true)
    }

    // ---- 自定义控制层动作 ----

    /** 播放/暂停：已播放则暂停并保存进度，否则播放；播完后再点从头开始。投屏期间本地保持暂停。 */
    fun togglePlayPause() {
        val target = player ?: return
        if (_state.value.castActive) {
            // 投屏期间本地播放器必须暂停：忽略播放请求，异常在播时补一次暂停
            if (target.isPlaying) pauseAndSaveProgress(target)
            return
        }
        _state.update { PlayerLogic.dismissPlayerHint(it) }
        if (target.isPlaying) {
            pauseAndSaveProgress(target)
            return
        }
        if (target.playbackState == Player.STATE_ENDED) {
            target.seekTo(0L)
            _state.update { PlayerLogic.replay(it) }
            clearPendingResume()
            resetProgressRecord()
        }
        target.play()
        lastPeriodicSaveAtMs = nowMillis()
        _state.update { PlayerLogic.setPlaying(it, true) }
    }

    /** 暂停并立即保存当前进度（用户暂停/投屏抢占本地播放时共用）。 */
    private fun pauseAndSaveProgress(target: Player) {
        target.pause()
        _state.update { PlayerLogic.setPlaying(it, false) }
        lastPeriodicSaveAtMs = null
        saveCurrentProgress()
    }

    /** 拖动进度条到指定毫秒；收敛到 0..当前总时长后交给播放器。用户手动定位后不再应用待续播位置。 */
    fun seekTo(positionMs: Long) {
        val target = player ?: return
        clearPendingResume(keepAdFilterReload = true)
        val duration = _state.value.durationMs
        val clamped = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        target.seekTo(clamped)
        _state.update { PlayerLogic.withProgress(it, positionMs = clamped) }
    }

    /**
     * 刷新进度（UI 在播放页可见期间每 500ms 调用一次）：读取播放器当前进度与总时长，
     * 并在播放中按 [PlayProgress.SAVE_INTERVAL_MS] 节流保存播放记录（约每 5 秒一次，
     * 不会每次刷新都写盘）。
     */
    fun refreshProgress() {
        val target = player ?: return
        val rawDuration = target.duration
        val rawPosition = target.currentPosition
        _state.update { current ->
            PlayerLogic.withProgress(
                state = current,
                positionMs = rawPosition,
                durationMs = if (rawDuration > 0L) rawDuration else current.durationMs,
            )
        }
        saveProgressPeriodically()
    }

    /**
     * 选择倍速：规范化后立即作用到播放器，并异步持久化到 [userDataStore]；
     * 持久化失败不撤销本次会话已生效的倍速。
     */
    fun setSpeed(speed: Float) {
        val normalized = PlayerLogic.normalizeSpeed(speed)
        speedChosenByUser = true
        _state.update { PlayerLogic.setSpeed(it, normalized) }
        applySpeed(normalized)
        launchUserDataWrite {
            try {
                userDataStore.update { it.copy(playerSpeed = normalized) }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                // 持久化失败不崩溃；下次启动回退到上次成功保存的倍速
            }
        }
    }

    /**
     * 切换"自动下一集"开关：立即更新状态并异步持久化到 [userDataStore]，
     * 下次进入播放页恢复；持久化失败不撤销本次会话已生效的开关。
     * 关闭后当前集播完只展示结束态（重播/返回），不再自动切到下一集。
     */
    fun setAutoNextEpisode(enabled: Boolean) {
        autoNextChosenByUser = true
        _state.update { PlayerLogic.setAutoNext(it, enabled) }
        launchUserDataWrite {
            try {
                userDataStore.update { it.copy(autoNextEpisode = enabled) }
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                // 持久化失败不崩溃；下次启动回退到上次成功保存的开关
            }
        }
    }

    /** 锁定/解锁控制层；解锁后控制层保持可见。 */
    fun toggleLock() {
        _state.update { PlayerLogic.toggleLocked(it) }
    }

    /** 单击画面：切换控制层显隐（锁定时无效，保持解锁入口可见）。 */
    fun toggleControls() {
        _state.update { PlayerLogic.toggleControls(it) }
    }

    // ---- 全屏 / 方向状态机（issue #88，规格 §3） ----

    /**
     * 全屏键（唯一入口）：发出 `Toggle` 事件，按转移表推进相位。返回的
     * [PresentationDecision.request] 由页面层映射为 `requestedOrientation`。
     */
    fun onFullscreenKey(): PresentationDecision =
        applyPresentationEvent(PlayerPresentationEvent.Toggle)

    /** 退出全屏（返回链）：发出 `ExitFullscreen` 事件。 */
    fun exitFullscreen(): PresentationDecision =
        applyPresentationEvent(PlayerPresentationEvent.ExitFullscreen)

    /**
     * 配置方向变化（进页首帧也发一次）：发出 `OrientationChanged`；[PlayerPhase.Inline]
     * 下收到横屏配置保持 [PlayerPhase.Inline]（不自动进全屏，规格 §3.2）；收到竖屏后落到
     * [PlayerPhase.Collapsing]，页面同 handler 再调用 [onCollapseFinished]。
     */
    fun onOrientationChanged(isLandscape: Boolean): PresentationDecision =
        applyPresentationEvent(PlayerPresentationEvent.OrientationChanged(isLandscape))

    /** 折叠完成（无折叠动画，收到竖屏配置后同 handler 立即补发）：`Collapsing → Inline`。 */
    fun onCollapseFinished(): PresentationDecision =
        applyPresentationEvent(PlayerPresentationEvent.CollapseFinished)

    /** 播放器已渲染当前媒体首帧（换集/换线/重试/重播清零后由 [Player.Listener.onRenderedFirstFrame] 置位）。 */
    fun onFirstFrameRendered() {
        _state.update { it.copy(hasRenderedFirstFrame = true) }
    }

    /** 更新应用内音量；Android 侧写 `player.volume` 由页面观察状态执行。 */
    fun setVolume(volume: Float) {
        _state.update { PlayerLogic.setVolume(it, volume) }
    }

    /** 更新窗口亮度（`Float.NaN` 表示跟随系统）；窗口属性写入由页面观察状态执行。 */
    fun setBrightness(brightness: Float) {
        _state.update { PlayerLogic.setBrightness(it, brightness) }
    }

    /**
     * 把展示事件收口到 reducer 并落状态：更新 phase，离开 Fullscreen 时清锁（规格 §3.9）。
     */
    private fun applyPresentationEvent(
        event: PlayerPresentationEvent,
    ): PresentationDecision {
        val current = _state.value
        val decision = reduce(current.phase, event)
        // 锁定只在 Fullscreen 存在：相位离开 Fullscreen（退出全屏/配置变竖屏）即清锁（规格 §3.9）
        val locked = current.locked && decision.phase == PlayerPhase.Fullscreen
        _state.value = current.copy(phase = decision.phase, locked = locked)
        return decision
    }

    /** 任意交互：显示控制层（由页面重置自动隐藏计时）。 */
    fun onUserInteraction() {
        _state.update { PlayerLogic.showControls(it) }
    }

    /** 显示控制层。 */
    fun showControls() {
        _state.update { PlayerLogic.showControls(it) }
    }

    /** 一段时间无操作后自动隐藏控制层（锁定或选集面板展开时无效）。 */
    fun hideControls() {
        _state.update { PlayerLogic.hideControls(it) }
    }

    /** 打开选集/换源底部面板；面板展开期间控制层保持可见、自动隐藏计时暂停。 */
    fun openPanel() {
        _state.update { PlayerLogic.openPanel(it) }
    }

    /** 关闭选集/换源底部面板；控制层保持可见，自动隐藏计时重新开始。 */
    fun closePanel() {
        _state.update { PlayerLogic.closePanel(it) }
    }

    /** 切换选集/换源底部面板显隐；锁定状态下不可打开。 */
    fun togglePanel() {
        _state.update { PlayerLogic.togglePanel(it) }
    }

    // ---- 投屏与本地播放共存（issue #35） ----

    /**
     * 投屏状态变化（播放页观察 [CastController.state] 的 castConnected 后调用）：
     * - 投屏开始：本地暂停并记住投屏前是否在播；
     * - 停止投屏：投屏前在播且当前无错误/结束则恢复本地播放，否则保持暂停并提示
     *   "可继续播放"（[PlayerUiState.castStopHint]）；
     * - 重复通知幂等。投屏期间换集/换线/自动下一集只加载新媒体并保持暂停
     *   （[loadCurrent] 按 [PlayerUiState.castActive] 设 playWhenReady = false）。
     */
    fun onCastActiveChanged(castActive: Boolean) {
        val outcome = PlayerLogic.onCastActiveChanged(_state.value, castActive)
        _state.value = outcome.state
        when (outcome.localAction) {
            CastLocalAction.None -> Unit
            CastLocalAction.Pause -> {
                player?.pause()
                lastPeriodicSaveAtMs = null
                saveCurrentProgress()
            }
            CastLocalAction.Resume -> {
                val target = player
                if (target != null) {
                    target.play()
                    lastPeriodicSaveAtMs = nowMillis()
                } else {
                    // 没有绑定播放器时无法真正恢复播放，退回"可继续播放"提示
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            castStopHint = CastStopHint.CanResume,
                            adFilterHint = null,
                        )
                    }
                }
            }
        }
    }

    /** 清除停止投屏后的提示（UI 3s 自动消失计时到点）；只清停止投屏提示，不动广告过滤提示。 */
    fun dismissCastStopHint() {
        _state.update { PlayerLogic.dismissCastStopHint(it) }
    }

    /**
     * 切换广告过滤开关（入口见播放设置浮层与「更多」Popup）：委托单一真源
     * [AdFilterPreference.setEnabled] 立即同步所有入口与持久化，并更新播放页状态。
     *
     * 本机播放中（已绑定播放器且未投屏）切换立即生效：记录切换前位置与是否在播，
     * 重建当前媒体源（[loadCurrent] 的 reload 分支）并在 READY 时 seek 回原位置；
     * 原在播继续播、原暂停保持暂停；重载期间的瞬时 0 进度不写入播放记录。
     * 投屏中（直投/中转）只更新开关，只影响后续拉取或重新投屏，不自动重投、不重载本地；
     * 没有绑定播放器时只更新开关。
     */
    fun setAdFilterEnabled(enabled: Boolean) {
        val changed = adFilterPreference.enabled.value != enabled
        adFilterPreference.setEnabled(enabled)
        _state.update { PlayerLogic.setAdFilterEnabled(it, enabled) }
        if (!changed) return
        reloadLocalMediaForAdFilter()
    }

    /** 广告过滤开关变化后立即重建本机当前媒体源并安排恢复原位置与播放态。 */
    private fun reloadLocalMediaForAdFilter() {
        val current = _state.value
        // 投屏中（直投/中转）只影响后续拉取或重新投屏：不自动重投、不重载本地
        if (current.castActive) return
        val target = player ?: return
        val resumePlayback = if (reloadingForAdFilter) {
            // 连续切换（上一次重载尚未 READY）：沿用切换前的播放意图
            resumePlaybackAfterAdFilterReload
        } else {
            current.isPlaying || current.buffering || target.isPlaying
        }
        val rawPosition = target.currentPosition
        val positionMs = if (rawPosition > 0L) rawPosition else current.positionMs
        if (positionMs > 0L) {
            // 重新加载后 READY 时 seek 回原位置；作废迟到的续播查询结果以免覆盖本次位置
            cancelResumeLookup()
            pendingSeekMs = positionMs
        }
        reloadingForAdFilter = true
        resumePlaybackAfterAdFilterReload = resumePlayback
        loadCurrent(reload = true, startPlaying = resumePlayback)
    }

    /** 清除全部轻提示（覆盖层出现或投屏 Sheet 打开）：广告过滤提示与停止投屏提示一并清空。 */
    fun dismissPlayerHint() {
        _state.update { PlayerLogic.dismissPlayerHint(it) }
    }

    /** 清除广告过滤轻提示（UI 2.5s 自动消失计时到点）；不影响停止投屏提示。 */
    fun dismissAdFilterHint() {
        _state.update { PlayerLogic.dismissAdFilterHint(it) }
    }

    /**
     * 本机解析器的广告过滤结果回调（规格 §2.8）：仅接受当前媒体加载代号且 `count > 0`；
     * 旧代号（已被新的 [MediaItem] 下发作废）与重复代号忽略，每个加载代号最多提示一次
     * （同一加载内的播放列表刷新不重复刷屏）。
     */
    fun onAdFiltered(generation: Long, count: Int) {
        if (count <= 0 || generation <= 0L) return
        if (generation != loadGeneration) return
        if (generation <= lastHintedLoadGeneration) return
        lastHintedLoadGeneration = generation
        _state.update { PlayerLogic.showAdFilterHint(it, count) }
    }

    /**
     * 打开投屏 Sheet（规格 §1.3 / §1.9 / §9.2）：所有 UI 入口共用。
     * 先清空轻提示（广告过滤计数提示与停止投屏提示），再让 [castController] 展开面板并发现设备。
     */
    fun openCastSheet() {
        dismissPlayerHint()
        castController.open()
    }

    // ---- 断点续播与播放记录（issue #34） ----

    /**
     * 作废待应用的续播位置与进行中的查询（切集/换线/结束推进/重播/手动 seek/退出时调用）。
     *
     * @param keepAdFilterReload 手动 seek 时保留进行中的广告过滤重载状态：只清用户
     *   定位前的待应用位置，重载完成后的播放意图仍按切换时记录。
     */
    private fun clearPendingResume(keepAdFilterReload: Boolean = false) {
        pendingSeekMs = null
        cancelResumeLookup()
        if (!keepAdFilterReload) resetAdFilterReload()
    }

    /** 作废进行中的续播记录查询；返回前代已变化或任务取消，迟到的结果被忽略。 */
    private fun cancelResumeLookup() {
        resumeGeneration++
        resumeLookupJob?.cancel()
        resumeLookupJob = null
    }

    private fun resetAdFilterReload() {
        reloadingForAdFilter = false
        resumePlaybackAfterAdFilterReload = false
    }

    /**
     * 广告过滤重载的新媒体源 READY 且已 seek 回原位置：恢复切换前的播放意图——
     * 原在播继续播；原暂停不额外操作（[loadCurrent] 重载时已把 `playWhenReady` 设为 false，
     * 若重载缓冲期间用户主动点播放，不覆盖用户操作，保持其播放态）。
     */
    private fun finishAdFilterReloadIfReady() {
        if (!reloadingForAdFilter) return
        reloadingForAdFilter = false
        val shouldResume = resumePlaybackAfterAdFilterReload
        resumePlaybackAfterAdFilterReload = false
        if (!shouldResume) return
        val target = player ?: return
        target.play()
        lastPeriodicSaveAtMs = nowMillis()
        _state.update { PlayerLogic.setPlaying(it, true) }
    }

    /**
     * 读取当前影片的播放记录并计算当前集是否能续播：同一集、未完成且位置 > 0 时
     * 记下待应用位置，等播放器 READY 后 seek。读取失败（存储损坏/IO 异常）宽容
     * 回退为从头播放，不影响进入播放页。查询返回前若切了集/换了线/手动 seek
     * （代号变化或当前集已不同）则忽略迟到的结果。
     */
    private fun lookupResumePosition() {
        val movie = movieInfo ?: return
        val current = _state.value
        val episodeIndex = current.episodeIndex ?: return
        val episodeName = current.currentEpisode?.name ?: return
        val generation = resumeGeneration
        resumeLookupJob = scope.launch {
            val records = try {
                userDataStore.read().playRecords
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                emptyList()
            }
            if (generation != resumeGeneration) return@launch
            val latest = _state.value
            if (latest.episodeIndex != episodeIndex || latest.currentEpisode?.name != episodeName) {
                return@launch
            }
            val record = PlayProgress.findRecord(records, movie.ruleId, movie.vodId)
            val seekMs = PlayProgress.resumePositionMs(record, episodeIndex, episodeName)
            if (seekMs <= 0L) return@launch
            pendingSeekMs = seekMs
            applyPendingSeekIfReady()
        }
    }

    /** 播放器已 READY 且存在待应用的续播位置时 seek 一次并清除待应用标记。 */
    private fun applyPendingSeekIfReady() {
        val seekMs = pendingSeekMs ?: return
        val target = player ?: return
        if (target.playbackState != Player.STATE_READY) return
        pendingSeekMs = null
        target.seekTo(seekMs)
        val rawDuration = target.duration
        _state.update { current ->
            PlayerLogic.withProgress(
                state = current,
                positionMs = seekMs,
                durationMs = if (rawDuration > 0L) rawDuration else current.durationMs,
            )
        }
    }

    /**
     * 播放中周期保存的节流：由 [refreshProgress] 驱动（UI 每 500ms 调用），
     * 距上次周期保存不足 [PlayProgress.SAVE_INTERVAL_MS] 时跳过；未在播放不保存。
     * 首次调用只记录计时起点，不写盘。
     */
    private fun saveProgressPeriodically() {
        if (!_state.value.isPlaying) return
        val now = nowMillis()
        val last = lastPeriodicSaveAtMs
        if (last == null) {
            lastPeriodicSaveAtMs = now
            return
        }
        if (now - last < PlayProgress.SAVE_INTERVAL_MS) return
        lastPeriodicSaveAtMs = now
        saveCurrentProgress()
    }

    /** 当前影片 + 线路 + 集的定位信息；没有有效影片键或当前无可播集时为 null。 */
    private fun currentPlaybackPosition(): PlaybackPosition? {
        val movie = movieInfo ?: return null
        val state = _state.value
        val lineIndex = state.lineIndex ?: return null
        val episodeIndex = state.episodeIndex ?: return null
        val line = state.lines.getOrNull(lineIndex) ?: return null
        val episode = line.episodeAt(episodeIndex) ?: return null
        return PlaybackPosition(
            ruleId = movie.ruleId,
            vodId = movie.vodId,
            title = movie.title,
            posterUrl = movie.posterUrl,
            year = movie.year,
            remarks = movie.remarks,
            lineIndex = lineIndex,
            lineName = line.displayName,
            episodeIndex = episodeIndex,
            episodeName = episode.name,
        )
    }

    /**
     * 读取播放器当前进度与时长；结束事件且时长已知时位置取时长。
     *
     * 播放器尚未 READY 且没有任何可确认的进度（位置为 0、未结束）时返回 null：
     * 此时进度的 0/0 只是"状态未知"，保存会覆盖该集已有的有效续播位置
     * （例如进入播放页立即退出、投屏在缓冲阶段暂停本地播放）。
     */
    private fun capturePlayback(ended: Boolean): Pair<Long, Long>? {
        val state = _state.value
        val target = player
        val rawDuration = target?.duration ?: 0L
        val duration = if (rawDuration > 0L) rawDuration else state.durationMs
        val rawPosition = if (target != null) target.currentPosition else state.positionMs
        val position = rawPosition.coerceAtLeast(0L)
        val endedLike = ended || state.playbackEnded
        val hasUsableProgress = endedLike ||
            target?.playbackState == Player.STATE_READY ||
            position > 0L ||
            state.positionMs > 0L
        if (!hasUsableProgress) return null
        return if (ended && duration > 0L) duration to duration else position to duration
    }

    /**
     * 保存当前播放进度：按当前线路/集/位置构造记录，完成标记由 [PlayProgress.progressRecord]
     * 按阈值或 `ended` 判定；同一部影片只保留最新记录，其他影片记录保留。
     * 播放器尚未就绪且没有可用进度时跳过保存，保留已有记录（见 [capturePlayback]）。
     */
    private fun saveCurrentProgress(ended: Boolean = false) {
        // 广告过滤重载期间媒体源刚重建、位置瞬时归零：不把 0 进度写入播放记录
        if (reloadingForAdFilter && !ended) return
        val position = currentPlaybackPosition() ?: return
        val (positionMs, durationMs) = capturePlayback(ended) ?: return
        persistRecord(position, positionMs, durationMs, ended = ended, reset = false)
    }

    /** 切集/换线/重播时把记录重置到当前线路/集的位置 0、未完成。 */
    private fun resetProgressRecord() {
        val position = currentPlaybackPosition() ?: return
        persistRecord(position, positionMs = 0L, durationMs = 0L, ended = false, reset = true)
    }

    /**
     * 写回一条播放记录。内容与最近一次保存一致时跳过写盘（如暂停后紧接着退出）；
     * 写入前先基于 [lastPersistedRecord] 乐观判断，实际记录在 [UserDataStore.update]
     * 内基于存储中的最新快照重新计算（读取-改-写，不覆盖其他功能的并发修改）。
     * 持久化失败不崩溃、不撤销本次会话的播放状态，下次保存重试。
     */
    private fun persistRecord(
        position: PlaybackPosition,
        positionMs: Long,
        durationMs: Long,
        ended: Boolean,
        reset: Boolean,
    ) {
        val now = nowMillis()
        val previous = lastPersistedRecord
        fun recordFor(existing: PlayRecord?): PlayRecord = if (reset) {
            PlayProgress.resetRecord(position, now)
        } else {
            PlayProgress.progressRecord(
                existing = existing,
                position = position,
                positionMs = positionMs,
                durationMs = durationMs,
                ended = ended,
                nowMillis = now,
            )
        }
        val optimistic = recordFor(previous)
        if (previous != null && optimistic.sameContentAs(previous)) return
        lastPersistedRecord = optimistic
        // 退出时 Activity 父作用域可能先于 Compose 的 release() 被取消：最终保存（含已在途的
        // 周期保存）必须脱离已取消的父 Job 完成，否则本次写盘会被跳过或半途取消。
        launchUserDataWrite {
            try {
                val updated = userDataStore.update { data ->
                    val record = recordFor(
                        PlayProgress.findRecord(data.playRecords, position.ruleId, position.vodId),
                    )
                    data.copy(playRecords = PlayProgress.withRecord(data.playRecords, record))
                }
                PlayProgress.findRecord(updated.playRecords, position.ruleId, position.vodId)?.let { saved ->
                    lastPersistedRecord = saved
                }
            } catch (cause: CancellationException) {
                if (lastPersistedRecord === optimistic) lastPersistedRecord = previous
                throw cause
            } catch (cause: Exception) {
                // 持久化失败不崩溃；回退乐观缓存，下次保存重试
                if (lastPersistedRecord === optimistic) lastPersistedRecord = previous
            }
        }
    }

    /**
     * 一次性用户数据写入脱离 Activity 父 Job 运行至完成：`onDestroy()` 取消父作用域可能
     * 早于 Compose 对 `release()` 的调用，最终播放记录与偏好落盘不能因作用域已取消而丢弃；
     * 持续收集器（广告过滤/投屏事件）仍留在 [scope] 上随 Activity 销毁停止。
     */
    private fun launchUserDataWrite(block: suspend () -> Unit) {
        scope.launch(NonCancellable) { block() }
    }

    /** 读取持久化倍速并应用；用户已手动选择过则不被迟到的旧值覆盖。 */
    private fun loadSpeedPreference() {
        scope.launch {
            val stored = try {
                userDataStore.read().normalizedPlayerSpeed
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                UserData.DEFAULT_PLAYER_SPEED
            }
            if (speedChosenByUser) return@launch
            _state.update { PlayerLogic.setSpeed(it, stored) }
            applySpeed(stored)
        }
    }

    private fun applySpeed(speed: Float) {
        player?.setPlaybackSpeed(PlayerLogic.normalizeSpeed(speed))
    }

    /** 读取持久化自动下一集开关；用户本次会话已手动切换过则不被迟到的旧值覆盖。 */
    private fun loadAutoNextPreference() {
        scope.launch {
            val stored = try {
                userDataStore.read().autoNextEpisode
            } catch (cause: CancellationException) {
                throw cause
            } catch (cause: Exception) {
                UserData.DEFAULT_AUTO_NEXT_EPISODE
            }
            if (autoNextChosenByUser) return@launch
            _state.update { PlayerLogic.setAutoNext(it, stored) }
        }
    }

    /** 绑定时从播放器同步一次当前播放/缓冲/进度，避免控制层显示与实际不一致。 */
    private fun syncFromPlayer(target: Player) {
        val current = _state.value
        val rawDuration = target.duration
        _state.value = PlayerLogic.withProgress(
            state = current.copy(
                isPlaying = target.isPlaying,
                buffering = target.playbackState == Player.STATE_BUFFERING,
                playbackEnded = target.playbackState == Player.STATE_ENDED,
                endHandled = target.playbackState == Player.STATE_ENDED,
            ),
            positionMs = target.currentPosition,
            durationMs = if (rawDuration > 0L) rawDuration else current.durationMs,
        )
    }

    /**
     * 把当前集的地址交给播放器。
     *
     * @param reload true 表示同一地址也要重建媒体源（用于重试失败的地址）。
     *   地址未变化且不强制重建时只恢复播放，避免无谓重连。
     */
    private fun loadCurrent(reload: Boolean = false, startPlaying: Boolean? = null) {
        val target = player ?: return
        val rawUrl = _state.value.currentEpisode?.url
        val url = rawUrl?.let(PlaybackUrls::resolve)
        if (url == null) {
            target.stop()
            lastMediaUrl = null
            return
        }
        // 投屏期间只准备新媒体、不启动本地播放；停止投屏后由 onCastActiveChanged 恢复。
        // startPlaying 供广告过滤重载按切换前的播放/暂停意图设置（默认按未投屏即播）
        val playWhenReady = startPlaying ?: !_state.value.castActive
        if (!reload && url == lastMediaUrl) {
            target.playWhenReady = playWhenReady
            return
        }
        lastMediaUrl = url
        // 每次实际下发 MediaItem 递增加载代号（先递增，工厂在 setMediaItem 内创建媒体源时捕获新代号）
        loadGeneration++
        // mediaId 同步为播放地址，便于在测试与调试中识别当前下发的媒体
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaId(url)
            .build()
        target.setMediaItem(item)
        target.prepare()
        target.playWhenReady = playWhenReady
    }

    /**
     * 告诉投屏控制器"播的内容换了"。投屏控制器据此判断已投出的地址是否过期
     * （[com.github.shirorikka.takanashi.ui.cast.CastUiState.needsRecast]）。
     */
    private fun notifyCastMedia() {
        castController.onMediaChanged(
            _state.value.currentEpisode?.url?.let(PlaybackUrls::resolve),
            castTitle(),
        )
    }

    /** 电视上显示的媒体名：集名 + 线路名，便于在电视端区分线路。 */
    private fun castTitle(): String? {
        val episode = _state.value.currentEpisode?.name ?: return null
        val line = _state.value.currentLineName ?: return episode
        return "$episode · $line"
    }
}
