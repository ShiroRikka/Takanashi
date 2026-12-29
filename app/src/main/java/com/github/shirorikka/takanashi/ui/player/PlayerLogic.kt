package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.ui.history.formatPlaybackClock

/**
 * 播放页 UI 状态（纯数据，可在 JVM 上测）。
 *
 * @param lines 全部播放线路，顺序与详情页线路 Tab 一致。
 * @param lineIndex 当前线路下标；null 表示无可播放线路。
 * @param episodeIndex 当前集下标；null 表示该线路下无集可选。
 * @param failedLines 已确认播放失败的线路下标集合；全部线路都在其中即"全部失败"。
 * @param showError 当前有未处理的播放失败——UI 显示错误 + 一键"重试并切换线路"。
 * @param allLinesFailed 全部线路都已失败——UI 显示明确失败提示，不再显示"重试并切换线路"。
 * @param isPlaying 播放器当前是否正在播放（控制层播放/暂停按钮依据）。
 * @param buffering 播放器是否正在缓冲（控制层显示加载指示）。
 * @param playbackEnded 播放器是否播放结束（结束态：UI 显示重播/返回，不自动循环）。
 * @param endHandled 当前集的播放结束事件是否已处理过（去重：同一集重复的结束事件不再触发
 *   自动下一集；新一集真正开始播放、重播或手动切集/换线后清除）。
 * @param durationMs 当前媒体总时长（毫秒）；未知时为 0。
 * @param positionMs 当前播放位置（毫秒），范围收敛到 0..durationMs。
 * @param speed 当前播放倍速，只会是 [UserData.PLAYER_SPEED_OPTIONS] 中的值。
 * @param autoNextEpisode “自动下一集”开关（来自用户偏好，默认开启）。
 * @param locked 控制层是否锁定：锁定时只保留解锁与必要返回。
 * @param controlsVisible 自定义控制层当前是否可见；锁定时固定为 true 以保证解锁入口可见。
 * @param phase 全屏 / 方向相位（配置横屏 ⇔ [PlayerPhase.Fullscreen]）；进页默认 [PlayerPhase.Inline]。
 * @param panelVisible 选集/换源底部面板是否展开；展开时控制层保持可见、自动隐藏计时暂停。
 * @param castActive 是否正在投屏：投屏期间本地播放器保持暂停，换集/换线只准备不播放。
 * @param wasPlayingBeforeCast 投屏开始前本地是否正在播放（或正在缓冲准备播放）；
 *   停止投屏时据此决定恢复播放还是只提示"可继续播放"。
 * @param castStopHint 停止投屏后的提示：恢复播放 / 保持暂停可手动继续 / 无。
 * @param volume 应用内音量（0..1），手势与设置滑杆共用唯一真源。
 * @param brightness 窗口亮度（[PlayerGestureLogic.MIN_BRIGHTNESS]..1）；`Float.NaN` 表示
 *   未手动调过、跟随系统。
 * @param hasRenderedFirstFrame 当前媒体是否已渲染首帧（换集/换线/重试/重播时清零）。
 * @param adFilterEnabled 广告过滤开关（来自 [com.github.shirorikka.takanashi.data.user.AdFilterPreference]
 *   单一真源的当前值，随其 `enabled` 流同步）。
 * @param adFilterHint 广告过滤轻提示计数（删除的广告分片数）；与 [castStopHint] 共用单一槽位，
 *   null 表示无提示。
 */
data class PlayerUiState(
    val lines: List<PlayLine> = emptyList(),
    val lineIndex: Int? = null,
    val episodeIndex: Int? = null,
    val failedLines: Set<Int> = emptySet(),
    val showError: Boolean = false,
    val allLinesFailed: Boolean = false,
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val playbackEnded: Boolean = false,
    val endHandled: Boolean = false,
    val durationMs: Long = 0L,
    val positionMs: Long = 0L,
    val speed: Float = UserData.DEFAULT_PLAYER_SPEED,
    val autoNextEpisode: Boolean = UserData.DEFAULT_AUTO_NEXT_EPISODE,
    val locked: Boolean = false,
    val controlsVisible: Boolean = true,
    val phase: PlayerPhase = PlayerPhase.Inline,
    val panelVisible: Boolean = false,
    val castActive: Boolean = false,
    val wasPlayingBeforeCast: Boolean = false,
    val castStopHint: CastStopHint = CastStopHint.None,
    val volume: Float = 1f,
    val brightness: Float = Float.NaN,
    val hasRenderedFirstFrame: Boolean = false,
    val adFilterEnabled: Boolean = UserData.DEFAULT_AD_FILTER_ENABLED,
    val adFilterHint: Int? = null,
) {
    val currentLine: PlayLine? get() = lineIndex?.let { lines.getOrNull(it) }

    val currentEpisode: Episode? get() = currentLine?.episodeAt(episodeIndex ?: -1)

    /** 当前线路展示名（合并线路的别名按源内顺序用 `|` 连接），用于 UI 展示。 */
    val currentLineName: String? get() = currentLine?.displayName

    val canPlay: Boolean get() = currentEpisode != null

    /** 当前线路在当前集之后还有下一集（自动下一集可切；相邻集键「下一集」可用）。 */
    val hasNextEpisode: Boolean
        get() = currentLine?.let { line ->
            val index = episodeIndex ?: return@let false
            index in 0 until line.episodes.lastIndex
        } ?: false

    /** 当前线路在当前集之前还有上一集（相邻集键「上一集」可用）。 */
    val hasPreviousEpisode: Boolean
        get() = currentLine?.let { line ->
            val index = episodeIndex ?: return@let false
            index in 1..line.episodes.lastIndex
        } ?: false

    /** 当前集是当前线路的最后一集（播完不循环，只展示结束态）。 */
    val isLastEpisode: Boolean get() = currentEpisode != null && !hasNextEpisode

    companion object {
        /** 从详情页线路列表进入播放：默认从第 0 条线路的第 0 集开始。 */
        fun from(lines: List<PlayLine>): PlayerUiState {
            val firstPlayable = lines.indexOfFirst { it.episodes.isNotEmpty() }
            return if (firstPlayable < 0) {
                PlayerUiState(lines = lines, allLinesFailed = lines.isEmpty())
            } else {
                PlayerUiState(
                    lines = lines,
                    lineIndex = firstPlayable,
                    episodeIndex = 0,
                )
            }
        }
    }
}

/**
 * 清空当前集的播放进度与结束/缓冲/播放态（换集、换线、重试、重播、自动下一集共用）：
 * 位置与时长归零、结束态与结束去重标记清除、回到暂停、清除已渲染首帧标记。默认清除结束
 * 去重标记，自动下一集需要在推进后保留 [endHandled] 去重，可显式传 true。
 */
fun PlayerUiState.resetPlaybackProgress(endHandled: Boolean = false): PlayerUiState = copy(
    isPlaying = false,
    buffering = false,
    playbackEnded = false,
    endHandled = endHandled,
    durationMs = 0L,
    positionMs = 0L,
    hasRenderedFirstFrame = false,
)

/**
 * 播放结束（STATE_ENDED）的纯状态机结果（issue #33）：
 * 控制器据此决定是否换集重新加载，UI 据此决定是否展示结束覆盖层。
 */
sealed interface PlaybackEndOutcome {
    /** 事件处理后的播放页状态（[Ignore] 时与输入相同）。 */
    val state: PlayerUiState

    /** 自动切到当前线路的下一集并播放（已完成状态推进，控制器负责重新加载媒体）。 */
    data class AutoAdvance(override val state: PlayerUiState) : PlaybackEndOutcome

    /** 不自动切换：进入结束态，等待用户重播或返回。 */
    data class ShowEnded(override val state: PlayerUiState) : PlaybackEndOutcome

    /** 忽略：重复的结束事件，或错误态下的干扰事件。 */
    data class Ignore(override val state: PlayerUiState) : PlaybackEndOutcome
}

/** 停止投屏后的提示（issue #35）：恢复播放 / 保持暂停、提示可继续 / 无。 */
enum class CastStopHint {
    None,
    Resumed,
    CanResume,
}

/** 投屏状态切换时需要对本地播放器执行的动作。 */
enum class CastLocalAction {
    None,
    Pause,
    Resume,
}

/**
 * 投屏开始/停止（[PlayerLogic.onCastActiveChanged]）的纯状态机结果：
 * [state] 是推进后的播放页状态，[localAction] 是控制器据此对本地播放器下发的指令。
 */
data class CastCoexistenceOutcome(
    val state: PlayerUiState,
    val localAction: CastLocalAction,
)

/**
 * 播放状态机：把"播放失败"与"重试并切换线路"两个用户可见事件翻译成状态变化，
 * 以及控制层所需的纯状态变换（倍速、锁定、控制层显隐、进度收敛、播放结束与自动下一集）。
 *
 * 纯函数，无 Android 依赖——播放器（ExoPlayer）只负责提供事件与执行命令，
 * 状态如何变化统一在这里定义，可在 JVM 上测试。
 */
object PlayerLogic {

    /**
     * 当前线路播放失败：标记该线路失败并进入错误态，等待用户决定。
     * 只有全部线路都已失败时才置 [PlayerUiState.allLinesFailed]。
     */
    fun markCurrentLineFailed(state: PlayerUiState): PlayerUiState {
        val failedLine = state.lineIndex
            ?: return state.copy(
                showError = true,
                allLinesFailed = true,
                isPlaying = false,
                buffering = false,
                locked = false,
                panelVisible = false,
            )
        val failed = state.failedLines + failedLine
        val noOtherLineLeft = nextLineIndex(
            lineCount = state.lines.size,
            current = failedLine,
            failed = failed,
        ) == null
        // 全部线路失败时不再显示"重试并切换线路"（没有线路可切），
        // 直接进入明确失败提示，用户不会困在错误页
        return state.copy(
            failedLines = failed,
            showError = !noOtherLineLeft,
            allLinesFailed = noOtherLineLeft,
            isPlaying = false,
            buffering = false,
            // 错误覆盖层 / 全部线路失败出现时自动解锁（否则用户被锁在黑屏里无法恢复）
            locked = false,
            panelVisible = false,
        )
    }

    /**
     * 用户点击"重试并切换线路"：当前线路仍标记为失败，切到下一条未失败线路
     * 的同名集并清除错误态。全部线路失败时保持 [PlayerUiState.allLinesFailed]。
     */
    fun retryAndSwitchLine(state: PlayerUiState): PlayerUiState {
        val failedLine = state.lineIndex
            ?: return state.copy(showError = false, allLinesFailed = true)
        val failed = state.failedLines + failedLine
        val next = nextLineIndex(
            lineCount = state.lines.size,
            current = failedLine,
            failed = failed,
        ) ?: return state.copy(
            failedLines = failed,
            showError = false,
            allLinesFailed = true,
            locked = false,
            panelVisible = false,
        ).resetPlaybackProgress()
        return state.copy(
            lineIndex = next,
            episodeIndex = episodeIndexIn(state.lines[next], state.currentEpisode?.name),
            failedLines = failed,
            showError = false,
            allLinesFailed = false,
            panelVisible = false,
        ).resetPlaybackProgress()
    }

    /** 用户手动点选某集：仅换集，同时清除错误态（重新尝试）与结束态。 */
    fun selectEpisode(state: PlayerUiState, episodeIndex: Int): PlayerUiState {
        val line = state.currentLine ?: return state
        if (line.episodeAt(episodeIndex) == null) return state
        return state.copy(
            episodeIndex = episodeIndex,
            showError = false,
            allLinesFailed = false,
        ).resetPlaybackProgress()
    }

    /**
     * 相邻集键「上一集」：切到当前线路的上一集（下标 − 1），与 [selectEpisode] 同语义；
     * 首集越界、无当前线路或无当前集时原样返回。
     */
    fun previousEpisode(state: PlayerUiState): PlayerUiState {
        val index = state.episodeIndex ?: return state
        return selectEpisode(state, index - 1)
    }

    /**
     * 相邻集键「下一集」：切到当前线路的下一集（下标 + 1），与 [selectEpisode] 同语义；
     * 末集越界、无当前线路或无当前集时原样返回。
     */
    fun nextEpisode(state: PlayerUiState): PlayerUiState {
        val index = state.episodeIndex ?: return state
        return selectEpisode(state, index + 1)
    }

    /** 用户手动点选某条线路：切到该线路，集名相同的集保持选中；清除错误态与结束态。 */
    fun selectLine(state: PlayerUiState, lineIndex: Int): PlayerUiState {
        val line = state.lines.getOrNull(lineIndex) ?: return state
        return state.copy(
            lineIndex = lineIndex,
            episodeIndex = episodeIndexIn(line, state.currentEpisode?.name),
            showError = false,
            allLinesFailed = false,
        ).resetPlaybackProgress()
    }

    /**
     * "重试并切换线路"的目标线路选择：从失败线路的下一条开始找未失败的
     * 线路（循环回绕）；全部线路已失败或线路数非法时返回 null，UI 据此
     * 显示"全部线路失败"的明确提示。
     *
     * @param lineCount 线路总数。
     * @param current 当前失败线路的下标。
     * @param failed 已失败的线路下标集合；越界下标被忽略。
     * @return 下一条应重试的线路下标，或 null（全部失败/无从重试）。
     */
    fun nextLineIndex(lineCount: Int, current: Int, failed: Set<Int>): Int? {
        if (lineCount <= 0) return null
        val valid = failed.filter { it in 0 until lineCount }.toSet()
        if (valid.size >= lineCount) return null
        for (offset in 1 until lineCount) {
            val candidate = (current + offset).mod(lineCount)
            if (candidate !in valid) return candidate
        }
        return null
    }

    // ---- 自定义控制层状态变换 ----

    /** 把任意倍速规范为菜单内倍速；非法值回退 1.0。 */
    fun normalizeSpeed(speed: Float): Float = UserData.normalizePlayerSpeed(speed)

    /**
     * 倍速菜单展示文案：整数倍速写作 "1X"，其余去掉多余尾零（如 "1.25X"、"0.5X"）。
     */
    fun speedLabel(speed: Float): String {
        val normalized = normalizeSpeed(speed)
        val text = if (normalized == normalized.toInt().toFloat()) {
            normalized.toInt().toString()
        } else {
            normalized.toString().trimEnd('0').trimEnd('.')
        }
        return "${text}X"
    }

    /**
     * 播放进度时间文案：不足 1 小时显示 mm:ss，超过 1 小时显示 h:mm:ss；
     * 负数/未知按 00:00 处理。与播放记录列表共用同一实现（[formatPlaybackClock]）。
     */
    fun formatTime(ms: Long): String = formatPlaybackClock(ms)

    /** 更新播放倍速（规范化后写入状态）。 */
    fun setSpeed(state: PlayerUiState, speed: Float): PlayerUiState =
        state.copy(speed = normalizeSpeed(speed))

    /** 更新“自动下一集”开关（偏好持久化由控制器负责）。 */
    fun setAutoNext(state: PlayerUiState, enabled: Boolean): PlayerUiState =
        state.copy(autoNextEpisode = enabled)

    // ---- 投屏与本地播放共存（issue #35） ----

    /**
     * 投屏开始/停止时的状态推进：
     * - 投屏开始（false→true）：本地暂停，记住投屏前本地是否正在播放（或缓冲准备播放）；
     *   错误态/全部失败/结束态不算在播，停止投屏后不会自动恢复播放；
     * - 停止投屏（true→false）：投屏前在播且当前没有错误/结束则恢复播放并提示已恢复；
     *   否则保持暂停并提示"可继续播放"；
     * - 与当前 [PlayerUiState.castActive] 相同的重复通知幂等，不覆盖已记下的播放意图。
     *
     * 纯状态机，播放器的 pause/play 由控制器按 [CastCoexistenceOutcome.localAction] 执行。
     */
    fun onCastActiveChanged(state: PlayerUiState, castActive: Boolean): CastCoexistenceOutcome {
        if (castActive == state.castActive) return CastCoexistenceOutcome(state, CastLocalAction.None)
        if (castActive) {
            val wasPlaying = (state.isPlaying || state.buffering) &&
                !state.playbackEnded &&
                !state.showError &&
                !state.allLinesFailed
            return CastCoexistenceOutcome(
                state = state.copy(
                    castActive = true,
                    wasPlayingBeforeCast = wasPlaying,
                    isPlaying = false,
                    buffering = false,
                    castStopHint = CastStopHint.None,
                    adFilterHint = null,
                ),
                localAction = CastLocalAction.Pause,
            )
        }
        val shouldResume = state.wasPlayingBeforeCast &&
            !state.playbackEnded &&
            !state.showError &&
            !state.allLinesFailed
        return CastCoexistenceOutcome(
            state = state.copy(
                castActive = false,
                wasPlayingBeforeCast = false,
                isPlaying = shouldResume,
                castStopHint = if (shouldResume) CastStopHint.Resumed else CastStopHint.CanResume,
                adFilterHint = null,
            ),
            localAction = if (shouldResume) CastLocalAction.Resume else CastLocalAction.None,
        )
    }

    /** 清除停止投屏后的提示（用户已操作或提示自动消失）；只清停止投屏提示，不动广告过滤提示。 */
    fun dismissCastStopHint(state: PlayerUiState): PlayerUiState =
        if (state.castStopHint == CastStopHint.None) state else state.copy(castStopHint = CastStopHint.None)

    /** 更新广告过滤开关状态（偏好持久化与本机重载由控制器负责）。 */
    fun setAdFilterEnabled(state: PlayerUiState, enabled: Boolean): PlayerUiState =
        state.copy(adFilterEnabled = enabled)

    /**
     * 显示广告过滤轻提示（规格 §2.8）：`count <= 0` 不提示（原样返回）；
     * 写入计数并清空同一槽位的停止投屏提示。
     */
    fun showAdFilterHint(state: PlayerUiState, count: Int): PlayerUiState =
        if (count <= 0) {
            state
        } else {
            state.copy(adFilterHint = count, castStopHint = CastStopHint.None)
        }

    /** 清除全部轻提示：广告过滤计数提示与停止投屏提示共用单一槽位。 */
    fun dismissPlayerHint(state: PlayerUiState): PlayerUiState =
        if (state.castStopHint == CastStopHint.None && state.adFilterHint == null) {
            state
        } else {
            state.copy(castStopHint = CastStopHint.None, adFilterHint = null)
        }

    /** 只清除广告过滤轻提示（2.5s 计时到点或内部清理），不影响停止投屏提示。 */
    fun dismissAdFilterHint(state: PlayerUiState): PlayerUiState =
        if (state.adFilterHint == null) state else state.copy(adFilterHint = null)

    // ---- 播放结束 / 自动下一集 ----

    /**
     * 播放器报告当前集播放结束（STATE_ENDED）时的状态推进：
     * - 错误态（[PlayerUiState.showError]/[PlayerUiState.allLinesFailed]）下忽略；
     * - 已经处于结束态或本次结束已处理过（[PlayerUiState.endHandled]）：忽略，
     *   避免同一集的重复结束事件连跳多集；
     * - [autoNext] 开启且当前线路还有下一集：推进到下一集（清空进度与结束标记，
     *   标记 [PlayerUiState.endHandled] 去重），返回 [PlaybackEndOutcome.AutoAdvance]；
     * - 最后一集、[autoNext] 关闭或没有可播的集：进入结束态（[PlayerUiState.playbackEnded]），
     *   展示控制层但不自动循环，返回 [PlaybackEndOutcome.ShowEnded]。
     *
     * 新一集真正开始播放（[setPlaying] true）、重播（[replay]）或手动切集/换线
     * （[selectEpisode]/[selectLine]/[retryAndSwitchLine]）后，结束标记被清除，
     * 自动下一集按新位置继续生效。
     */
    fun onPlaybackEnded(
        state: PlayerUiState,
        autoNext: Boolean = state.autoNextEpisode,
    ): PlaybackEndOutcome {
        if (state.showError || state.allLinesFailed) return PlaybackEndOutcome.Ignore(state)
        if (state.playbackEnded || state.endHandled) return PlaybackEndOutcome.Ignore(state)
        val line = state.currentLine
        val episodeIndex = state.episodeIndex
        if (autoNext && line != null && episodeIndex != null &&
            line.episodeAt(episodeIndex) != null &&
            episodeIndex + 1 < line.episodes.size
        ) {
            return PlaybackEndOutcome.AutoAdvance(
                state.copy(
                    episodeIndex = episodeIndex + 1,
                    showError = false,
                    allLinesFailed = false,
                    panelVisible = false,
                ).resetPlaybackProgress(endHandled = true),
            )
        }
        return PlaybackEndOutcome.ShowEnded(
            state.copy(
                isPlaying = false,
                buffering = false,
                playbackEnded = true,
                endHandled = true,
                controlsVisible = true,
                // 结束覆盖层出现时自动解锁（否则用户被锁在黑屏里无法重播/返回）
                locked = false,
                panelVisible = false,
            ),
        )
    }

    /**
     * 重播当前集（结束态下点“重播”或“播放”）：清除结束标记与进度，
     * 让同一集可以重新播放并在再次播完后重新触发自动下一集/结束态。
     */
    fun replay(state: PlayerUiState): PlayerUiState =
        state.resetPlaybackProgress()

    /** 锁定/解锁控制层；锁定时收起选集面板并始终显示控制层，保证解锁入口可见。 */
    fun toggleLocked(state: PlayerUiState): PlayerUiState =
        if (state.locked) {
            state.copy(locked = false, controlsVisible = true)
        } else {
            state.copy(locked = true, controlsVisible = true, panelVisible = false)
        }

    /**
     * 单击画面切换控制层显隐（规格 §0.2-11 / §3.8）：
     * - 锁定或选集面板展开时不隐藏；
     * - 控制层可见且（播放中或投屏中）→ 隐藏；
     * - 暂停且未投屏时保持可见（不隐藏），控制层隐藏时单击仍显示。
     */
    fun toggleControls(state: PlayerUiState): PlayerUiState = when {
        state.locked || state.panelVisible -> state
        state.controlsVisible && (state.isPlaying || state.castActive) ->
            state.copy(controlsVisible = false)
        else -> state.copy(controlsVisible = true)
    }

    /** 更新应用内音量（收敛到 0..1；非法 NaN 保留原值）。 */
    fun setVolume(state: PlayerUiState, value: Float): PlayerUiState =
        state.copy(
            volume = if (value.isNaN()) {
                state.volume
            } else {
                value.coerceIn(PlayerGestureLogic.MIN_VOLUME, PlayerGestureLogic.MAX_VOLUME)
            },
        )

    /**
     * 更新窗口亮度（收敛到 [PlayerGestureLogic.MIN_BRIGHTNESS]..1）；
     * `Float.NaN` 保留为「未手动调过、跟随系统」哨兵。
     */
    fun setBrightness(state: PlayerUiState, value: Float): PlayerUiState =
        state.copy(
            brightness = if (value.isNaN()) {
                value
            } else {
                value.coerceIn(PlayerGestureLogic.MIN_BRIGHTNESS, PlayerGestureLogic.MAX_BRIGHTNESS)
            },
        )

    /** 显示控制层。 */
    fun showControls(state: PlayerUiState): PlayerUiState =
        if (state.controlsVisible) state else state.copy(controlsVisible = true)

    /** 自动隐藏控制层；锁定或选集面板展开时保持可见（自动隐藏计时暂停）。 */
    fun hideControls(state: PlayerUiState): PlayerUiState =
        if (state.locked || state.panelVisible) state else state.copy(controlsVisible = false)

    // ---- 选集/换源底部面板 ----

    /** 打开选集/换源面板：控制层保持可见，自动隐藏计时暂停；锁定状态不可打开。 */
    fun openPanel(state: PlayerUiState): PlayerUiState =
        if (state.locked || state.panelVisible) state else state.copy(panelVisible = true, controlsVisible = true)

    /** 关闭选集/换源面板；控制层保持关闭前的可见状态，自动隐藏计时重新开始。 */
    fun closePanel(state: PlayerUiState): PlayerUiState =
        if (!state.panelVisible) state else state.copy(panelVisible = false)

    /** 切换选集/换源面板显隐；锁定时保持关闭。 */
    fun togglePanel(state: PlayerUiState): PlayerUiState =
        if (state.panelVisible) closePanel(state) else openPanel(state)

    /**
     * 同步播放/暂停状态。真正开始播放时清除缓冲、结束态与结束去重标记
     * （新一集开始播放后自动下一集重新生效）。
     */
    fun setPlaying(state: PlayerUiState, playing: Boolean): PlayerUiState =
        if (playing) {
            state.copy(isPlaying = true, buffering = false, playbackEnded = false, endHandled = false)
        } else {
            state.copy(isPlaying = false)
        }

    /** 同步缓冲状态。 */
    fun setBuffering(state: PlayerUiState, buffering: Boolean): PlayerUiState =
        state.copy(buffering = buffering)

    /**
     * 更新播放进度：时长负数视为未知（0），位置收敛到 0..时长（时长未知时只保证非负）。
     */
    fun withProgress(
        state: PlayerUiState,
        positionMs: Long,
        durationMs: Long = state.durationMs,
    ): PlayerUiState {
        val safeDuration = durationMs.coerceAtLeast(0L)
        val clampedPosition = if (safeDuration > 0L) {
            positionMs.coerceIn(0L, safeDuration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        return state.copy(positionMs = clampedPosition, durationMs = safeDuration)
    }

    /** 同名集优先；找不到时退回第 0 集；线路无集时 null。 */
    private fun episodeIndexIn(line: PlayLine, episodeName: String?): Int? {
        if (line.episodes.isEmpty()) return null
        val sameName = episodeName?.let { name ->
            line.episodes.indexOfFirst { it.name == name }
        }
        return if (sameName != null && sameName >= 0) sameName else 0
    }
}
