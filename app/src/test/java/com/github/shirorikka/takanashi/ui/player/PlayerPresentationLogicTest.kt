package com.github.shirorikka.takanashi.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页全屏 / 方向状态机纯逻辑（[PlayerPresentationLogic]，规格 §3）：
 * - reducer 5 相位 × 5 事件转移表逐格断言（含方向请求与幂等）；
 * - 回正角度边界、系统栏显隐、chrome 形态；
 * - 六级返回链与锁定不穿透。
 */
class PlayerPresentationLogicTest {

    private fun assertCell(
        phase: PlayerPhase,
        event: PlayerPresentationEvent,
        expectedPhase: PlayerPhase,
        expectedRequest: OrientationRequest,
    ) {
        val decision = PlayerPresentationLogic.reduce(phase, event)
        assertEquals(
            "$phase + $event",
            PresentationDecision(expectedPhase, expectedRequest),
            decision,
        )
    }

    @Test
    fun inlineRowFollowsTransitionTable() {
        assertCell(PlayerPhase.Inline, PlayerPresentationEvent.Toggle, PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape)
        assertCell(PlayerPhase.Inline, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.Inline, OrientationRequest.None)
        assertCell(PlayerPhase.Inline, PlayerPresentationEvent.CollapseFinished, PlayerPhase.Inline, OrientationRequest.None)
        assertCell(PlayerPhase.Inline, PlayerPresentationEvent.OrientationChanged(true), PlayerPhase.Fullscreen, OrientationRequest.None)
        assertCell(PlayerPhase.Inline, PlayerPresentationEvent.OrientationChanged(false), PlayerPhase.Inline, OrientationRequest.None)
    }

    @Test
    fun awaitingLandscapeRowFollowsTransitionTable() {
        assertCell(PlayerPhase.AwaitingLandscape, PlayerPresentationEvent.Toggle, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        assertCell(PlayerPhase.AwaitingLandscape, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        assertCell(PlayerPhase.AwaitingLandscape, PlayerPresentationEvent.CollapseFinished, PlayerPhase.AwaitingLandscape, OrientationRequest.None)
        assertCell(PlayerPhase.AwaitingLandscape, PlayerPresentationEvent.OrientationChanged(true), PlayerPhase.Fullscreen, OrientationRequest.None)
        assertCell(PlayerPhase.AwaitingLandscape, PlayerPresentationEvent.OrientationChanged(false), PlayerPhase.Collapsing, OrientationRequest.None)
    }

    @Test
    fun fullscreenRowFollowsTransitionTable() {
        assertCell(PlayerPhase.Fullscreen, PlayerPresentationEvent.Toggle, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        assertCell(PlayerPhase.Fullscreen, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        assertCell(PlayerPhase.Fullscreen, PlayerPresentationEvent.CollapseFinished, PlayerPhase.Fullscreen, OrientationRequest.None)
        assertCell(PlayerPhase.Fullscreen, PlayerPresentationEvent.OrientationChanged(true), PlayerPhase.Fullscreen, OrientationRequest.None)
        assertCell(PlayerPhase.Fullscreen, PlayerPresentationEvent.OrientationChanged(false), PlayerPhase.Collapsing, OrientationRequest.None)
    }

    @Test
    fun awaitingPortraitRowFollowsTransitionTable() {
        assertCell(PlayerPhase.AwaitingPortrait, PlayerPresentationEvent.Toggle, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        assertCell(PlayerPhase.AwaitingPortrait, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        assertCell(PlayerPhase.AwaitingPortrait, PlayerPresentationEvent.CollapseFinished, PlayerPhase.AwaitingPortrait, OrientationRequest.None)
        assertCell(PlayerPhase.AwaitingPortrait, PlayerPresentationEvent.OrientationChanged(true), PlayerPhase.AwaitingPortrait, OrientationRequest.None)
        assertCell(PlayerPhase.AwaitingPortrait, PlayerPresentationEvent.OrientationChanged(false), PlayerPhase.Collapsing, OrientationRequest.None)
    }

    @Test
    fun collapsingRowFollowsTransitionTable() {
        assertCell(PlayerPhase.Collapsing, PlayerPresentationEvent.Toggle, PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape)
        assertCell(PlayerPhase.Collapsing, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.Collapsing, OrientationRequest.None)
        assertCell(PlayerPhase.Collapsing, PlayerPresentationEvent.CollapseFinished, PlayerPhase.Inline, OrientationRequest.None)
        assertCell(PlayerPhase.Collapsing, PlayerPresentationEvent.OrientationChanged(true), PlayerPhase.Fullscreen, OrientationRequest.None)
        assertCell(PlayerPhase.Collapsing, PlayerPresentationEvent.OrientationChanged(false), PlayerPhase.Collapsing, OrientationRequest.None)
    }

    @Test
    fun specIdempotencyCasesKeepPhaseAndRequestStable() {
        // Collapsing + ExitFullscreen 幂等：原地不动、不发方向请求
        assertCell(PlayerPhase.Collapsing, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.Collapsing, OrientationRequest.None)
        // AwaitingPortrait + Toggle 不抖动：继续等待竖屏并重复请求竖屏
        assertCell(PlayerPhase.AwaitingPortrait, PlayerPresentationEvent.Toggle, PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait)
        // Fullscreen + OrientationChanged(true) 幂等
        assertCell(PlayerPhase.Fullscreen, PlayerPresentationEvent.OrientationChanged(true), PlayerPhase.Fullscreen, OrientationRequest.None)
        // Inline + ExitFullscreen 原地幂等（不变式：配置竖屏 ⇔ Inline）
        assertCell(PlayerPhase.Inline, PlayerPresentationEvent.ExitFullscreen, PlayerPhase.Inline, OrientationRequest.None)
    }

    @Test
    fun uprightPortraitBoundaries() {
        assertTrue(PlayerPresentationLogic.isUprightPortrait(0))
        assertTrue(PlayerPresentationLogic.isUprightPortrait(25))
        assertFalse(PlayerPresentationLogic.isUprightPortrait(26))
        assertFalse(PlayerPresentationLogic.isUprightPortrait(180))
        assertFalse(PlayerPresentationLogic.isUprightPortrait(334))
        assertTrue(PlayerPresentationLogic.isUprightPortrait(335))
        assertTrue(PlayerPresentationLogic.isUprightPortrait(359))
        assertTrue(PlayerPresentationLogic.isUprightPortrait(360))
        assertFalse(PlayerPresentationLogic.isUprightPortrait(-1)) // ORIENTATION_UNKNOWN
        // 自定义容差同样按 ±snap 判定
        assertTrue(PlayerPresentationLogic.isUprightPortrait(30, snapDegrees = 30))
        assertFalse(PlayerPresentationLogic.isUprightPortrait(31, snapDegrees = 30))
        assertTrue(PlayerPresentationLogic.isUprightPortrait(330, snapDegrees = 30))
        assertFalse(PlayerPresentationLogic.isUprightPortrait(329, snapDegrees = 30))
    }

    @Test
    fun barsHiddenOnlyInInline() {
        assertFalse(PlayerPresentationLogic.barsHidden(PlayerPhase.Inline))
        assertTrue(PlayerPresentationLogic.barsHidden(PlayerPhase.AwaitingLandscape))
        assertTrue(PlayerPresentationLogic.barsHidden(PlayerPhase.Fullscreen))
        assertTrue(PlayerPresentationLogic.barsHidden(PlayerPhase.AwaitingPortrait))
        assertTrue(PlayerPresentationLogic.barsHidden(PlayerPhase.Collapsing))
    }

    @Test
    fun chromeModeMapsPhaseAndOrientation() {
        assertEquals(ChromeMode.InlinePortrait, PlayerPresentationLogic.chromeMode(PlayerPhase.Inline, isLandscape = false))
        assertEquals(ChromeMode.InlinePortrait, PlayerPresentationLogic.chromeMode(PlayerPhase.Inline, isLandscape = true))
        assertEquals(ChromeMode.FullscreenPortrait, PlayerPresentationLogic.chromeMode(PlayerPhase.Fullscreen, isLandscape = false))
        assertEquals(ChromeMode.FullscreenLandscape, PlayerPresentationLogic.chromeMode(PlayerPhase.Fullscreen, isLandscape = true))
        // 过渡相位不进入竖屏全屏兜底，按横屏全屏渲染
        assertEquals(ChromeMode.FullscreenLandscape, PlayerPresentationLogic.chromeMode(PlayerPhase.AwaitingLandscape, isLandscape = false))
        assertEquals(ChromeMode.FullscreenLandscape, PlayerPresentationLogic.chromeMode(PlayerPhase.AwaitingPortrait, isLandscape = false))
        assertEquals(ChromeMode.FullscreenLandscape, PlayerPresentationLogic.chromeMode(PlayerPhase.Collapsing, isLandscape = false))
    }

    @Test
    fun backActionClosesCastSheetFirst() {
        assertEquals(
            BackAction.CloseCastSheet,
            PlayerPresentationLogic.resolveBackAction(
                locked = true,
                castSheetVisible = true,
                floatingPanelVisible = true,
                episodePanelVisible = true,
                phase = PlayerPhase.Fullscreen,
            ),
        )
    }

    @Test
    fun backActionClosesFloatingPanelBeforeEpisodePanelAndLock() {
        assertEquals(
            BackAction.CloseFloatingPanel,
            PlayerPresentationLogic.resolveBackAction(
                locked = true,
                castSheetVisible = false,
                floatingPanelVisible = true,
                episodePanelVisible = true,
                phase = PlayerPhase.Fullscreen,
            ),
        )
    }

    @Test
    fun backActionClosesEpisodePanelBeforeLock() {
        assertEquals(
            BackAction.CloseEpisodePanel,
            PlayerPresentationLogic.resolveBackAction(
                locked = true,
                castSheetVisible = false,
                floatingPanelVisible = false,
                episodePanelVisible = true,
                phase = PlayerPhase.Fullscreen,
            ),
        )
    }

    @Test
    fun backActionShowsUnlockHintWhenLockedAndDoesNotFallThroughToExitFullscreen() {
        assertEquals(
            BackAction.ShowUnlockHint,
            PlayerPresentationLogic.resolveBackAction(
                locked = true,
                castSheetVisible = false,
                floatingPanelVisible = false,
                episodePanelVisible = false,
                phase = PlayerPhase.Fullscreen,
            ),
        )
    }

    @Test
    fun backActionExitsFullscreenWhenNotInline() {
        assertEquals(
            BackAction.ExitFullscreen,
            PlayerPresentationLogic.resolveBackAction(
                locked = false,
                castSheetVisible = false,
                floatingPanelVisible = false,
                episodePanelVisible = false,
                phase = PlayerPhase.Fullscreen,
            ),
        )
        assertEquals(
            BackAction.ExitFullscreen,
            PlayerPresentationLogic.resolveBackAction(
                locked = false,
                castSheetVisible = false,
                floatingPanelVisible = false,
                episodePanelVisible = false,
                phase = PlayerPhase.AwaitingLandscape,
            ),
        )
    }

    @Test
    fun backActionLeavesScreenOnlyInInlineWithNothingOpen() {
        assertEquals(
            BackAction.LeaveScreen,
            PlayerPresentationLogic.resolveBackAction(
                locked = false,
                castSheetVisible = false,
                floatingPanelVisible = false,
                episodePanelVisible = false,
                phase = PlayerPhase.Inline,
            ),
        )
    }

    @Test
    fun topLevelSpecFunctionsUseSameRules() {
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            reduce(PlayerPhase.Inline, PlayerPresentationEvent.Toggle),
        )
        assertFalse(barsHidden(PlayerPhase.Inline))
        assertTrue(barsHidden(PlayerPhase.Fullscreen))
        assertEquals(ChromeMode.InlinePortrait, chromeMode(PlayerPhase.Inline, isLandscape = false))
        assertTrue(isUprightPortrait(0))
        assertFalse(isUprightPortrait(26))
        assertEquals(
            BackAction.ExitFullscreen,
            resolveBackAction(
                locked = false,
                castSheetVisible = false,
                floatingPanelVisible = false,
                episodePanelVisible = false,
                phase = PlayerPhase.Fullscreen,
            ),
        )
    }

    private fun autoHideInputs() = AutoHideInputs(
        controlsVisible = true,
        isPlaying = true,
        castActive = false,
        locked = false,
        scrubbing = false,
        gestureHudVisible = false,
        anyPanelOpen = false,
        focused = false,
        touchExploration = false,
        windowFocused = true,
        resumed = true,
        overlayVisible = false,
    )

    @Test
    fun autoHideHidesWhilePlayingOrCasting() {
        // 播放中到点隐藏
        assertTrue(PlayerPresentationLogic.shouldAutoHide(autoHideInputs()))
        // 投屏中（castActive，即使本地已暂停）等价播放中：到点隐藏
        assertTrue(
            PlayerPresentationLogic.shouldAutoHide(
                autoHideInputs().copy(isPlaying = false, castActive = true),
            ),
        )
        // 顶层入口与 object 成员同规则
        assertTrue(shouldAutoHide(autoHideInputs()))
    }

    @Test
    fun autoHideDoesNotHideWhilePausedWithoutCast() {
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(isPlaying = false)))
        assertFalse(
            PlayerPresentationLogic.shouldAutoHide(
                autoHideInputs().copy(isPlaying = false, castActive = false),
            ),
        )
    }

    @Test
    fun autoHideDoesNotHideWhileScrubbingOrGestureHudVisible() {
        // 拖动进度 / scrub 进行中
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(scrubbing = true)))
        // 手势 HUD 可见（含松手 600ms 停留）
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(gestureHudVisible = true)))
    }

    @Test
    fun autoHideDoesNotHideWhileAnyPanelOpen() {
        // 设置 / 倍速 / 更多 / 选集换源 / 投屏 Sheet 任一浮层
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(anyPanelOpen = true)))
    }

    @Test
    fun autoHideDoesNotHideWhileControlsFocusedOrTouchExploration() {
        // 控件获焦（焦点组内）
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(focused = true)))
        // 读屏 / 触摸探索开启
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(touchExploration = true)))
    }

    @Test
    fun autoHideDoesNotHideWhenWindowUnfocusedOrNotResumed() {
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(windowFocused = false)))
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(resumed = false)))
    }

    @Test
    fun autoHideNeverHidesWhileOverlayVisible() {
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(overlayVisible = true)))
    }

    @Test
    fun autoHideDoesNotHideWhenLockedOrControlsAlreadyHidden() {
        // 锁定态走锁键 2s 规则，不参与自动隐藏
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(locked = true)))
        // 控制层已隐藏时不再触发隐藏
        assertFalse(PlayerPresentationLogic.shouldAutoHide(autoHideInputs().copy(controlsVisible = false)))
    }

    @Test
    fun autoHideTreatsBufferingAsNormalPlaybackAndDoesNotExtendTimeout() {
        // AutoHideInputs 不含 buffering：缓冲与正常播放走同一判定（不额外延长）
        val playing = autoHideInputs()
        assertTrue(PlayerPresentationLogic.shouldAutoHide(playing))
        // 暂停缓冲仍不隐藏（暂停不隐藏优先）
        assertFalse(
            PlayerPresentationLogic.shouldAutoHide(
                playing.copy(isPlaying = false, castActive = false),
            ),
        )
    }
}
