package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.ui.cast.ActiveCast
import kotlin.math.roundToInt

/** 投屏状态 chip 整条点击的动作（规格 §1.8）：直接重投当前设备，或打开投屏 Sheet。 */
sealed interface CastChipAction {
    data class Recast(val device: CastDevice) : CastChipAction
    data object OpenSheet : CastChipAction
}

/**
 * 顶栏/底栏的溢出迁入结果（规格 §0.2-2、§1.4、§4）：
 * 底栏按钮迁入优先级低→高为「倍速 → 选集」，顶栏为「设置 → 投屏」；
 * 全屏键与返回键永不迁出。
 */
data class PlayerOverflow(
    val speedInMore: Boolean,
    val episodesInMore: Boolean,
    val castInMore: Boolean,
    val settingsInMore: Boolean,
) {
    /** 仅当有内容迁入「更多」时才显示「更多」键。 */
    val moreVisible: Boolean
        get() = speedInMore || episodesInMore || castInMore || settingsInMore
}

/** 播放结束覆盖层标题文案分支（对应 `player_ended_title` / `player_ended_last_title`）。 */
enum class EndedTitleCopy {
    Normal,
    LastEpisode,
}

/** 播放结束覆盖层说明文案分支（对应 `player_ended_hint` / `_last_hint` / `_auto_next_off_hint`）。 */
enum class EndedHintCopy {
    Normal,
    LastEpisode,
    AutoNextOff,
}

/** 播放结束覆盖层应展示的标题/说明文案组合（规格 §5.7）。 */
data class EndedCopy(
    val title: EndedTitleCopy,
    val hint: EndedHintCopy,
)

/**
 * 播放页控制层的派生显示谓词与几何纯函数（规格 §1、§4、§5.7、§9.1）。
 * 不依赖 Android/Compose，可在 JVM 上单测；供后续 UI 票直接调用。
 */
object PlayerChromePolicy {

    /** 底栏「倍速」迁入「更多」的严格屏宽断点（< 350dp）。 */
    const val BOTTOM_SPEED_OVERFLOW_BREAKPOINT_DP: Int = 350

    /** 底栏「选集」迁入「更多」的严格屏宽断点（< 330dp）。 */
    const val BOTTOM_EPISODES_OVERFLOW_BREAKPOINT_DP: Int = 330

    /** 顶栏「投屏」迁入「更多」的严格屏宽断点（< 300dp）。 */
    const val TOP_CAST_OVERFLOW_BREAKPOINT_DP: Int = 300

    /** 顶栏「设置」迁入「更多」的严格屏宽断点（< 270dp）。 */
    const val TOP_SETTINGS_OVERFLOW_BREAKPOINT_DP: Int = 270

    /** 面板最大高度占可用高度的比例（约 70%）。 */
    private const val PANEL_MAX_HEIGHT_NUMERATOR: Int = 7

    private const val PANEL_MAX_HEIGHT_DENOMINATOR: Double = 10.0

    /** 横屏右侧栏最大宽度（dp）。 */
    private const val PANEL_LANDSCAPE_MAX_WIDTH_DP: Int = 360

    /** 竖屏底部 Sheet 最大宽度（dp）。 */
    private const val PANEL_PORTRAIT_MAX_WIDTH_DP: Int = 400

    /**
     * 按屏宽（dp）解析顶/底栏溢出：断点为严格小于。
     * - 底栏：屏宽 < 350 → 倍速迁入；屏宽 < 330 → 选集再迁入；
     * - 顶栏：屏宽 < 300 → 投屏迁入；屏宽 < 270 → 设置再迁入；
     * - 全屏键与返回键永不迁出；[PlayerOverflow.moreVisible] 仅在任一迁入时为真。
     */
    fun resolveOverflow(screenWidthDp: Int): PlayerOverflow = PlayerOverflow(
        speedInMore = screenWidthDp < BOTTOM_SPEED_OVERFLOW_BREAKPOINT_DP,
        episodesInMore = screenWidthDp < BOTTOM_EPISODES_OVERFLOW_BREAKPOINT_DP,
        castInMore = screenWidthDp < TOP_CAST_OVERFLOW_BREAKPOINT_DP,
        settingsInMore = screenWidthDp < TOP_SETTINGS_OVERFLOW_BREAKPOINT_DP,
    )

    /** 竖屏 Sheet 最大高度：可用高度的约 70%，四舍五入到整 dp。 */
    fun resolvePanelMaxHeightDp(availableHeightDp: Int): Int =
        (availableHeightDp * PANEL_MAX_HEIGHT_NUMERATOR / PANEL_MAX_HEIGHT_DENOMINATOR).roundToInt()

    /**
     * 浮层宽度：横屏全屏右侧栏 `min(屏宽/2, 360dp)`；
     * 竖屏底部 Sheet `min(屏宽, 400dp)`。
     */
    fun resolvePanelWidthDp(screenWidthDp: Int, isLandscape: Boolean): Int = if (isLandscape) {
        minOf(screenWidthDp / 2, PANEL_LANDSCAPE_MAX_WIDTH_DP)
    } else {
        minOf(screenWidthDp, PANEL_PORTRAIT_MAX_WIDTH_DP)
    }

    /**
     * 中央播放键显示条件（唯一真源，规格 §1.6）：
     * 暂停（`!isPlaying`）且未投屏、未锁定、无手势 HUD、无覆盖层。
     */
    fun shouldShowCentralPlayKey(
        isPlaying: Boolean,
        castActive: Boolean,
        locked: Boolean,
        gestureHudVisible: Boolean,
        overlayVisible: Boolean,
    ): Boolean = !isPlaying &&
        !castActive &&
        !locked &&
        !gestureHudVisible &&
        !overlayVisible

    /** 底栏播放/暂停键：投屏中不存在（本地播放器恒暂停，改由电视控制）。 */
    fun shouldShowBottomPlayKey(castActive: Boolean): Boolean = !castActive

    /**
     * 缓冲指示显示条件（规格 §1.6）：
     * 缓冲中且已渲染首帧、未锁定、未投屏、无覆盖层。
     */
    fun shouldShowBuffering(
        buffering: Boolean,
        hasRenderedFirstFrame: Boolean,
        locked: Boolean,
        castActive: Boolean,
        overlayVisible: Boolean,
    ): Boolean = buffering &&
        hasRenderedFirstFrame &&
        !locked &&
        !castActive &&
        !overlayVisible

    /**
     * 2dp 常驻进度条显示条件（规格 §1.5）：
     * 控制层隐藏且未投屏、未锁定、无覆盖层。
     */
    fun shouldShowPersistentProgressBar(
        controlsVisible: Boolean,
        castActive: Boolean,
        locked: Boolean,
        overlayVisible: Boolean,
    ): Boolean = !controlsVisible &&
        !castActive &&
        !locked &&
        !overlayVisible

    /**
     * 投屏状态 chip 显示条件（规格 §1.8 / §4）：
     * 已投屏且未锁定、投屏 Sheet 未展开、无覆盖层，并随控制层显隐
     * （[controlsVisible]；设置/选集/倍速/更多浮层与右侧栏展开时控制层保持可见，故保留）。
     */
    fun shouldShowCastChip(
        castConnected: Boolean,
        controlsVisible: Boolean,
        locked: Boolean,
        castSheetVisible: Boolean,
        overlayVisible: Boolean,
    ): Boolean = castConnected &&
        controlsVisible &&
        !locked &&
        !castSheetVisible &&
        !overlayVisible

    /**
     * 停止投屏后的轻提示胶囊显示条件（规格 §1.9 / §4）：
     * 有提示且未锁定、无覆盖层。
     */
    fun shouldShowCastStopHint(
        castStopHint: CastStopHint,
        locked: Boolean,
        overlayVisible: Boolean,
    ): Boolean = castStopHint != CastStopHint.None &&
        !locked &&
        !overlayVisible

    /**
     * 投屏状态 chip 整条点击的动作（规格 §1.8）：
     * `needsRecast` 时直接重投当前设备（不开 Sheet），否则打开投屏 Sheet。
     */
    fun resolveCastChipAction(needsRecast: Boolean, active: ActiveCast?): CastChipAction = when {
        needsRecast && active != null -> CastChipAction.Recast(active.device)
        else -> CastChipAction.OpenSheet
    }

    /**
     * 播放结束覆盖层的标题/说明文案分支（规格 §5.7）：
     * - 最后一集：末集标题 + 末集说明（优先于自动下一集开关）；
     * - 非最后一集但关闭自动下一集：普通标题 + 自动下一集关闭说明；
     * - 其余：普通标题 + 普通说明。
     */
    fun resolveEndedCopy(isLastEpisode: Boolean, autoNextEpisode: Boolean): EndedCopy = when {
        isLastEpisode -> EndedCopy(
            title = EndedTitleCopy.LastEpisode,
            hint = EndedHintCopy.LastEpisode,
        )
        !autoNextEpisode -> EndedCopy(
            title = EndedTitleCopy.Normal,
            hint = EndedHintCopy.AutoNextOff,
        )
        else -> EndedCopy(
            title = EndedTitleCopy.Normal,
            hint = EndedHintCopy.Normal,
        )
    }
}

// 顶层纯函数入口（与 object 成员等价，便于按顶层函数引用/测试）。

fun resolveOverflow(screenWidthDp: Int): PlayerOverflow =
    PlayerChromePolicy.resolveOverflow(screenWidthDp)

fun resolvePanelMaxHeightDp(availableHeightDp: Int): Int =
    PlayerChromePolicy.resolvePanelMaxHeightDp(availableHeightDp)

fun resolvePanelWidthDp(screenWidthDp: Int, isLandscape: Boolean): Int =
    PlayerChromePolicy.resolvePanelWidthDp(screenWidthDp, isLandscape)

fun shouldShowCentralPlayKey(
    isPlaying: Boolean,
    castActive: Boolean,
    locked: Boolean,
    gestureHudVisible: Boolean,
    overlayVisible: Boolean,
): Boolean = PlayerChromePolicy.shouldShowCentralPlayKey(
    isPlaying = isPlaying,
    castActive = castActive,
    locked = locked,
    gestureHudVisible = gestureHudVisible,
    overlayVisible = overlayVisible,
)

fun shouldShowBottomPlayKey(castActive: Boolean): Boolean =
    PlayerChromePolicy.shouldShowBottomPlayKey(castActive)

fun shouldShowBuffering(
    buffering: Boolean,
    hasRenderedFirstFrame: Boolean,
    locked: Boolean,
    castActive: Boolean,
    overlayVisible: Boolean,
): Boolean = PlayerChromePolicy.shouldShowBuffering(
    buffering = buffering,
    hasRenderedFirstFrame = hasRenderedFirstFrame,
    locked = locked,
    castActive = castActive,
    overlayVisible = overlayVisible,
)

fun shouldShowPersistentProgressBar(
    controlsVisible: Boolean,
    castActive: Boolean,
    locked: Boolean,
    overlayVisible: Boolean,
): Boolean = PlayerChromePolicy.shouldShowPersistentProgressBar(
    controlsVisible = controlsVisible,
    castActive = castActive,
    locked = locked,
    overlayVisible = overlayVisible,
)

fun shouldShowCastChip(
    castConnected: Boolean,
    controlsVisible: Boolean,
    locked: Boolean,
    castSheetVisible: Boolean,
    overlayVisible: Boolean,
): Boolean = PlayerChromePolicy.shouldShowCastChip(
    castConnected = castConnected,
    controlsVisible = controlsVisible,
    locked = locked,
    castSheetVisible = castSheetVisible,
    overlayVisible = overlayVisible,
)

fun shouldShowCastStopHint(
    castStopHint: CastStopHint,
    locked: Boolean,
    overlayVisible: Boolean,
): Boolean = PlayerChromePolicy.shouldShowCastStopHint(
    castStopHint = castStopHint,
    locked = locked,
    overlayVisible = overlayVisible,
)

fun resolveCastChipAction(needsRecast: Boolean, active: ActiveCast?): CastChipAction =
    PlayerChromePolicy.resolveCastChipAction(needsRecast, active)

fun resolveEndedCopy(isLastEpisode: Boolean, autoNextEpisode: Boolean): EndedCopy =
    PlayerChromePolicy.resolveEndedCopy(isLastEpisode, autoNextEpisode)
