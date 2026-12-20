package com.github.shirorikka.takanashi.ui.player

/** 播放页相位：内嵌竖屏 / 等待横屏配置 / 横屏全屏 / 等待竖屏配置 / 折叠过渡。 */
enum class PlayerPhase {
    Inline,
    AwaitingLandscape,
    Fullscreen,
    AwaitingPortrait,
    Collapsing,
}

/** 需要下发给 Activity 的方向请求（None 表示保持现状）。 */
enum class OrientationRequest {
    None,
    Landscape,
    Portrait,
}

/** 控制层呈现形态：内嵌竖屏 / 横屏全屏 / 竖屏全屏兜底。 */
enum class ChromeMode {
    InlinePortrait,
    FullscreenLandscape,
    FullscreenPortrait,
}

/** 系统返回 / 手势返回统一返回链的动作。 */
enum class BackAction {
    CloseCastSheet,
    CloseFloatingPanel,
    CloseEpisodePanel,
    ShowUnlockHint,
    ExitFullscreen,
    LeaveScreen,
}

/** 驱动相位转移的展示事件。 */
sealed interface PlayerPresentationEvent {
    data object Toggle : PlayerPresentationEvent
    data object ExitFullscreen : PlayerPresentationEvent
    data object CollapseFinished : PlayerPresentationEvent
    data class OrientationChanged(val isLandscape: Boolean) : PlayerPresentationEvent
}

/** 一次状态转移的结果：目标相位与需要执行的方向请求。 */
data class PresentationDecision(
    val phase: PlayerPhase,
    val request: OrientationRequest,
)

/**
 * 控制层 4 秒自动隐藏判定的输入（规格 §3.8）：
 * - [controlsVisible] 控制层已隐藏时不再重复隐藏；
 * - [locked] 锁定态走锁键 2 秒规则，不参与自动隐藏；
 * - [scrubbing] / [gestureHudVisible] 拖动进度、手势 HUD（含松手 600ms 停留）期间不隐藏；
 * - [anyPanelOpen] 设置/倍速/更多/选集换源/投屏 Sheet 任一浮层展开时不隐藏；
 * - [focused] 控制层内控件获焦时不隐藏（无障碍/键盘导航友好）；
 * - [touchExploration] 读屏/触摸探索开启时不隐藏；
 * - [windowFocused] / [resumed] 窗口失焦或 Activity 低于 RESUMED 时不隐藏；
 * - [overlayVisible] 错误/全部线路失败/播放结束覆盖层出现时永不隐藏。
 */
data class AutoHideInputs(
    val controlsVisible: Boolean,
    val isPlaying: Boolean,
    val castActive: Boolean,
    val locked: Boolean,
    val scrubbing: Boolean,
    val gestureHudVisible: Boolean,
    val anyPanelOpen: Boolean,
    val focused: Boolean,
    val touchExploration: Boolean,
    val windowFocused: Boolean,
    val resumed: Boolean,
    val overlayVisible: Boolean,
)

/**
 * 播放页全屏 / 方向 / 锁定 / 返回链的纯逻辑（规格 §3）：
 * 配置横屏 ⇔ [PlayerPhase.Fullscreen]，配置竖屏 ⇔ [PlayerPhase.Inline]；
 * `Awaiting*` 只是「已请求、配置还没到」的过渡，不是真源。
 *
 * 不依赖 Android/Compose，可在 JVM 上单测。
 */
object PlayerPresentationLogic {

    /** 回正判定容差：距竖屏 0° 的 ±25° 内都算回正（含 335°..359°）。 */
    const val UPRIGHT_SNAP_DEGREES: Int = 25

    /**
     * 5 相位 × 5 事件转移表（规格 §3.3 定稿）。
     * 只在这里改变相位；其它用户事件（换集/换线/重试/浮层/投屏/覆盖层）不改变相位。
     */
    fun reduce(phase: PlayerPhase, event: PlayerPresentationEvent): PresentationDecision = when (event) {
        PlayerPresentationEvent.Toggle -> when (phase) {
            PlayerPhase.Inline -> PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape)
            PlayerPhase.AwaitingLandscape -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
            PlayerPhase.Fullscreen -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
            PlayerPhase.AwaitingPortrait -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
            PlayerPhase.Collapsing -> PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape)
        }

        PlayerPresentationEvent.ExitFullscreen -> when (phase) {
            PlayerPhase.Inline -> PresentationDecision(PlayerPhase.Inline, OrientationRequest.None)
            PlayerPhase.AwaitingLandscape -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
            PlayerPhase.Fullscreen -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
            PlayerPhase.AwaitingPortrait -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
            PlayerPhase.Collapsing -> PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None)
        }

        PlayerPresentationEvent.CollapseFinished -> when (phase) {
            PlayerPhase.Inline -> PresentationDecision(PlayerPhase.Inline, OrientationRequest.None)
            PlayerPhase.AwaitingLandscape -> PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.None)
            PlayerPhase.Fullscreen -> PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None)
            PlayerPhase.AwaitingPortrait -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.None)
            PlayerPhase.Collapsing -> PresentationDecision(PlayerPhase.Inline, OrientationRequest.None)
        }

        is PlayerPresentationEvent.OrientationChanged -> if (event.isLandscape) {
            when (phase) {
                PlayerPhase.Inline -> PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None)
                PlayerPhase.AwaitingLandscape -> PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None)
                PlayerPhase.Fullscreen -> PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None)
                PlayerPhase.AwaitingPortrait -> PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.None)
                PlayerPhase.Collapsing -> PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None)
            }
        } else {
            when (phase) {
                PlayerPhase.Inline -> PresentationDecision(PlayerPhase.Inline, OrientationRequest.None)
                PlayerPhase.AwaitingLandscape -> PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None)
                PlayerPhase.Fullscreen -> PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None)
                PlayerPhase.AwaitingPortrait -> PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None)
                PlayerPhase.Collapsing -> PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None)
            }
        }
    }

    /** 系统栏是否隐藏：只有 [PlayerPhase.Inline] 显示两栏，其余全隐（含竖屏全屏兜底）。 */
    fun barsHidden(phase: PlayerPhase): Boolean = phase != PlayerPhase.Inline

    /** 控制层呈现形态（规格 §1.1）：内嵌竖屏 / 横屏全屏 / 竖屏全屏兜底。 */
    fun chromeMode(phase: PlayerPhase, isLandscape: Boolean): ChromeMode = when {
        phase == PlayerPhase.Inline -> ChromeMode.InlinePortrait
        phase == PlayerPhase.Fullscreen && !isLandscape -> ChromeMode.FullscreenPortrait
        else -> ChromeMode.FullscreenLandscape
    }

    /**
     * 传感器角度是否算「物理回正竖屏」：归一化到 0..359 后距 0° 不超过
     * [snapDegrees]（含 335°..359°）；180° 不算，`ORIENTATION_UNKNOWN`（-1）不算。
     */
    fun isUprightPortrait(degrees: Int, snapDegrees: Int = UPRIGHT_SNAP_DEGREES): Boolean {
        if (degrees < 0) return false
        val normalized = ((degrees % 360) + 360) % 360
        val snap = snapDegrees.coerceIn(0, 180)
        return normalized <= snap || normalized >= 360 - snap
    }

    /**
     * 系统返回与手势返回共用的唯一返回链（规格 §3.10，顺序固定）：
     * 投屏 Sheet → 设置/倍速/更多浮层 → 选集换源面板 → 锁定态提示（不穿透）→
     * 退出全屏 → 离开页面。
     */
    fun resolveBackAction(
        locked: Boolean,
        castSheetVisible: Boolean,
        floatingPanelVisible: Boolean,
        episodePanelVisible: Boolean,
        phase: PlayerPhase,
    ): BackAction = when {
        castSheetVisible -> BackAction.CloseCastSheet
        floatingPanelVisible -> BackAction.CloseFloatingPanel
        episodePanelVisible -> BackAction.CloseEpisodePanel
        locked -> BackAction.ShowUnlockHint
        phase != PlayerPhase.Inline -> BackAction.ExitFullscreen
        else -> BackAction.LeaveScreen
    }

    /**
     * 到点是否自动隐藏控制层（规格 §3.8）：
     * 仅控制层可见、未锁定、播放中或投屏中（[AutoHideInputs.castActive] 等价播放中），
     * 且不在 scrub / 手势 HUD / 任意浮层 / 控件获焦 / 触摸探索 / 失焦 / 非 RESUMED /
     * 覆盖层任一状态时隐藏；缓冲不延长计时（照常隐藏）。
     */
    fun shouldAutoHide(inputs: AutoHideInputs): Boolean =
        inputs.controlsVisible &&
            !inputs.locked &&
            (inputs.isPlaying || inputs.castActive) &&
            !inputs.scrubbing &&
            !inputs.gestureHudVisible &&
            !inputs.anyPanelOpen &&
            !inputs.focused &&
            !inputs.touchExploration &&
            inputs.windowFocused &&
            inputs.resumed &&
            !inputs.overlayVisible
}

// 规格 §3.1 列出的顶层纯函数签名（与 object 成员等价，便于按顶层函数引用/测试）。

fun reduce(phase: PlayerPhase, event: PlayerPresentationEvent): PresentationDecision =
    PlayerPresentationLogic.reduce(phase, event)

fun barsHidden(phase: PlayerPhase): Boolean = PlayerPresentationLogic.barsHidden(phase)

fun chromeMode(phase: PlayerPhase, isLandscape: Boolean): ChromeMode =
    PlayerPresentationLogic.chromeMode(phase, isLandscape)

fun isUprightPortrait(
    degrees: Int,
    snapDegrees: Int = PlayerPresentationLogic.UPRIGHT_SNAP_DEGREES,
): Boolean = PlayerPresentationLogic.isUprightPortrait(degrees, snapDegrees)

fun resolveBackAction(
    locked: Boolean,
    castSheetVisible: Boolean,
    floatingPanelVisible: Boolean,
    episodePanelVisible: Boolean,
    phase: PlayerPhase,
): BackAction = PlayerPresentationLogic.resolveBackAction(
    locked = locked,
    castSheetVisible = castSheetVisible,
    floatingPanelVisible = floatingPanelVisible,
    episodePanelVisible = episodePanelVisible,
    phase = phase,
)

fun shouldAutoHide(inputs: AutoHideInputs): Boolean =
    PlayerPresentationLogic.shouldAutoHide(inputs)
