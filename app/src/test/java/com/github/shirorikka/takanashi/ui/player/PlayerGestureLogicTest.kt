package com.github.shirorikka.takanashi.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 播放页手势纯逻辑（[PlayerGestureLogic]）识别规则：
 * 位移未越过触摸阈值不算拖动；越过阈值后按主方向与起始半屏归类为
 * 水平 seek、左半屏亮度、右半屏音量。
 */
class PlayerGestureLogicTest {

    @Test
    fun movementBelowTouchSlopIsNotADrag() {
        // 位移 (3, 4) 长度 5，阈值 8：仍应视为点击而不是拖动
        assertNull(PlayerGestureLogic.classifyDrag(dx = 3f, dy = 4f, startX = 100f, width = 400f, touchSlop = 8f))
    }

    @Test
    fun movementAtOrAboveTouchSlopBecomesDrag() {
        // 位移 (8, 6) 长度 10，阈值 8，水平分量占优
        assertEquals(
            PlayerGestureMode.SEEK,
            PlayerGestureLogic.classifyDrag(dx = 8f, dy = 6f, startX = 100f, width = 400f, touchSlop = 8f),
        )
    }

    @Test
    fun horizontalDragIsSeekRegardlessOfHalf() {
        assertEquals(
            PlayerGestureMode.SEEK,
            PlayerGestureLogic.classifyDrag(dx = -60f, dy = 10f, startX = 50f, width = 400f, touchSlop = 8f),
        )
        assertEquals(
            PlayerGestureMode.SEEK,
            PlayerGestureLogic.classifyDrag(dx = 60f, dy = -10f, startX = 350f, width = 400f, touchSlop = 8f),
        )
    }

    @Test
    fun verticalDragUsesStartHalfForBrightnessOrVolume() {
        // 左半屏（起点 x < width/2）：亮度
        assertEquals(
            PlayerGestureMode.BRIGHTNESS,
            PlayerGestureLogic.classifyDrag(dx = 4f, dy = -40f, startX = 199f, width = 400f, touchSlop = 8f),
        )
        // 右半屏（起点 x >= width/2）：音量
        assertEquals(
            PlayerGestureMode.VOLUME,
            PlayerGestureLogic.classifyDrag(dx = -4f, dy = 40f, startX = 200f, width = 400f, touchSlop = 8f),
        )
    }

    @Test
    fun invalidWidthNeverStartsDrag() {
        assertNull(PlayerGestureLogic.classifyDrag(dx = 100f, dy = 0f, startX = 0f, width = 0f, touchSlop = 8f))
        assertNull(PlayerGestureLogic.classifyDrag(dx = 0f, dy = 100f, startX = 0f, width = -10f, touchSlop = 8f))
    }

    @Test
    fun lockedOrErrorStatesDisableAllGestures() {
        assertTrue(PlayerGestureLogic.gesturesAllowed(PlayerUiState()))
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(locked = true)))
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(showError = true)))
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(allLinesFailed = true)))
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(locked = true, controlsVisible = true)))
    }

    @Test
    fun endedStateDisablesGestures() {
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(playbackEnded = true)))
    }

    @Test
    fun castActiveDisablesGestures() {
        assertFalse(PlayerGestureLogic.gesturesAllowed(PlayerUiState(castActive = true)))
        // 非投屏状态仍允许
        assertTrue(PlayerGestureLogic.gesturesAllowed(PlayerUiState(castActive = false)))
    }

    @Test
    fun horizontalDragSeekRequiresKnownDuration() {
        assertFalse(PlayerGestureLogic.shouldSeekOnHorizontalDrag(0L))
        assertTrue(PlayerGestureLogic.shouldSeekOnHorizontalDrag(1L))
        assertFalse(PlayerGestureLogic.shouldSeekOnHorizontalDrag(-1L))
    }

    @Test
    fun scrubFractionClampsAndHandlesInvalidWidth() {
        assertEquals(0f, PlayerGestureLogic.resolveScrubFraction(pointerX = -20f, trackWidth = 100f), 0f)
        assertEquals(1f, PlayerGestureLogic.resolveScrubFraction(pointerX = 160f, trackWidth = 100f), 0f)
        assertEquals(0.25f, PlayerGestureLogic.resolveScrubFraction(pointerX = 25f, trackWidth = 100f), 0.0001f)
        // 非正宽度 / NaN 安全返回 0
        assertEquals(0f, PlayerGestureLogic.resolveScrubFraction(pointerX = 50f, trackWidth = 0f), 0f)
        assertEquals(0f, PlayerGestureLogic.resolveScrubFraction(pointerX = 50f, trackWidth = -10f), 0f)
        assertEquals(0f, PlayerGestureLogic.resolveScrubFraction(pointerX = Float.NaN, trackWidth = 100f), 0f)
        assertEquals(0f, PlayerGestureLogic.resolveScrubFraction(pointerX = 50f, trackWidth = Float.NaN), 0f)
    }

    @Test
    fun dragTrackerLatchesFirstClassificationAndResets() {
        val tracker = PlayerGestureDragTracker()
        // 未越过阈值：返回 null 且不锁存
        assertNull(
            tracker.classify(dx = 3f, dy = 4f, startX = 50f, width = 400f, touchSlop = 8f),
        )
        // 首次越过阈值：水平占优 → SEEK
        assertEquals(
            PlayerGestureMode.SEEK,
            tracker.classify(dx = 20f, dy = 2f, startX = 50f, width = 400f, touchSlop = 8f),
        )
        // 后段转向为纯垂直（原本应归 BRIGHTNESS）：仍锁存 SEEK
        assertEquals(
            PlayerGestureMode.SEEK,
            tracker.classify(dx = 20f, dy = 200f, startX = 50f, width = 400f, touchSlop = 8f),
        )
        // reset 后重新归类：纯垂直左半屏 → BRIGHTNESS
        tracker.reset()
        assertEquals(
            PlayerGestureMode.BRIGHTNESS,
            tracker.classify(dx = 0f, dy = 40f, startX = 50f, width = 400f, touchSlop = 8f),
        )
        // 再次转向水平也不改类
        assertEquals(
            PlayerGestureMode.BRIGHTNESS,
            tracker.classify(dx = 200f, dy = 40f, startX = 50f, width = 400f, touchSlop = 8f),
        )
    }

    @Test
    fun effectiveBrightnessFollowsSystemWhenNaNAndSanitizesManualValue() {
        assertEquals(1f, PlayerGestureLogic.effectiveBrightness(Float.NaN, -1f), 0.0001f)
        assertEquals(0.4f, PlayerGestureLogic.effectiveBrightness(Float.NaN, 0.4f), 0.0001f)
        assertEquals(0.3f, PlayerGestureLogic.effectiveBrightness(0.3f, -1f), 0.0001f)
        // 手动值越界收敛到 [MIN_BRIGHTNESS, 1]，NaN 原值按跟随系统
        assertEquals(1f, PlayerGestureLogic.effectiveBrightness(1.6f, 0.4f), 0.0001f)
        assertEquals(
            PlayerGestureLogic.MIN_BRIGHTNESS,
            PlayerGestureLogic.effectiveBrightness(0.001f, 0.4f),
            0.0001f,
        )
        assertEquals(1f, PlayerGestureLogic.effectiveBrightness(Float.NaN, Float.NaN), 0.0001f)
    }

    @Test
    fun zeroMovementBelowPositiveSlopIsNotADrag() {
        assertNull(PlayerGestureLogic.classifyDrag(dx = 0f, dy = 0f, startX = 10f, width = 400f, touchSlop = 8f))
    }

    @Test
    fun seekTargetScalesWithScreenWidthAndClampsToDuration() {
        // 宽度 1000，右拖半屏 = +60 秒（整屏 ±120 秒）
        assertEquals(90_000L, PlayerGestureLogic.seekTargetMs(30_000L, dragDxPx = 500f, widthPx = 1000f, durationMs = 600_000L))
        // 左拖四分之一屏 = -30 秒
        assertEquals(0L, PlayerGestureLogic.seekTargetMs(30_000L, dragDxPx = -250f, widthPx = 1000f, durationMs = 600_000L))
        // 不会越过结尾
        assertEquals(60_000L, PlayerGestureLogic.seekTargetMs(30_000L, dragDxPx = 1000f, widthPx = 1000f, durationMs = 60_000L))
        // 负拖动从 0 起不会为负
        assertEquals(0L, PlayerGestureLogic.seekTargetMs(0L, dragDxPx = -1000f, widthPx = 1000f, durationMs = 60_000L))
        // 未知时长（0）：仍按起点 + 偏移预览，但保持非负
        assertEquals(90_000L, PlayerGestureLogic.seekTargetMs(30_000L, dragDxPx = 500f, widthPx = 1000f, durationMs = 0L))
        assertEquals(0L, PlayerGestureLogic.seekTargetMs(10_000L, dragDxPx = -500f, widthPx = 1000f, durationMs = 0L))
        // 非法宽度不改变起点
        assertEquals(30_000L, PlayerGestureLogic.seekTargetMs(30_000L, dragDxPx = 500f, widthPx = 0f, durationMs = 600_000L))
    }

    @Test
    fun verticalDragUpRaisesAndDownLowersByHeightFraction() {
        // 屏幕高 1000，上滑 250 = +25%
        assertEquals(0.75f, PlayerGestureLogic.adjustBrightness(0.5f, dragDyPx = -250f, heightPx = 1000f), 0.0001f)
        assertEquals(0.25f, PlayerGestureLogic.adjustBrightness(0.5f, dragDyPx = 250f, heightPx = 1000f), 0.0001f)
        assertEquals(0.7f, PlayerGestureLogic.adjustVolume(0.4f, dragDyPx = -300f, heightPx = 1000f), 0.0001f)
        assertEquals(0.1f, PlayerGestureLogic.adjustVolume(0.4f, dragDyPx = 300f, heightPx = 1000f), 0.0001f)
    }

    @Test
    fun brightnessAndVolumeClampedToBounds() {
        // 亮度过高封顶 1.0，过低保留 0.05 下限
        assertEquals(1f, PlayerGestureLogic.adjustBrightness(0.9f, dragDyPx = -1000f, heightPx = 1000f), 0.0001f)
        assertEquals(0.05f, PlayerGestureLogic.adjustBrightness(0.2f, dragDyPx = 1000f, heightPx = 1000f), 0.0001f)
        // 音量封顶 1、封底 0
        assertEquals(1f, PlayerGestureLogic.adjustVolume(0.9f, dragDyPx = -1000f, heightPx = 1000f), 0.0001f)
        assertEquals(0f, PlayerGestureLogic.adjustVolume(0.1f, dragDyPx = 1000f, heightPx = 1000f), 0.0001f)
        // 非法起点/高度不产生 NaN
        assertEquals(0.05f, PlayerGestureLogic.adjustBrightness(Float.NaN, dragDyPx = 0f, heightPx = 1000f), 0.0001f)
        assertEquals(0.5f, PlayerGestureLogic.adjustBrightness(0.5f, dragDyPx = -100f, heightPx = 0f), 0.0001f)
        assertEquals(0.5f, PlayerGestureLogic.adjustVolume(0.5f, dragDyPx = -100f, heightPx = -1f), 0.0001f)
    }

    @Test
    fun percentLabelsAreRoundedAndClamped() {
        assertEquals(5, PlayerGestureLogic.brightnessPercent(0.05f))
        assertEquals(50, PlayerGestureLogic.brightnessPercent(0.5f))
        assertEquals(100, PlayerGestureLogic.brightnessPercent(1f))
        assertEquals(0, PlayerGestureLogic.volumePercent(0f))
        assertEquals(38, PlayerGestureLogic.volumePercent(0.375f))
        assertEquals(100, PlayerGestureLogic.volumePercent(1.4f))
        assertEquals(0, PlayerGestureLogic.volumePercent(-0.2f))
    }

    @Test
    fun initialBrightnessHandlesSystemOverrideNone() {
        // BRIGHTNESS_OVERRIDE_NONE (-1) 视为跟随系统，从 1f 起算而不是黑屏
        assertEquals(1f, PlayerGestureLogic.initialBrightness(-1f), 0.0001f)
        assertEquals(1f, PlayerGestureLogic.initialBrightness(Float.NaN), 0.0001f)
        assertEquals(0.6f, PlayerGestureLogic.initialBrightness(0.6f), 0.0001f)
        // 低于下限的异常窗口值收敛到最低可见亮度
        assertEquals(0.05f, PlayerGestureLogic.initialBrightness(0.01f), 0.0001f)
    }
}
