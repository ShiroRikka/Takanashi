package com.github.shirorikka.takanashi.ui.player

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** 播放页手势拖动类型：由拖动主方向与起始落点半屏决定。 */
enum class PlayerGestureMode { SEEK, BRIGHTNESS, VOLUME }

/** 手势进行中的 HUD 提示内容（纯数据，文案由 UI 组装）。 */
sealed interface PlayerGestureHud {
    /** 水平拖动 seek：目标时间预览与相对起点的差值（毫秒）。 */
    data class Seek(val targetMs: Long, val deltaMs: Long) : PlayerGestureHud

    /** 左半屏垂直拖动：当前亮度百分比（0..100）。 */
    data class Brightness(val percent: Int) : PlayerGestureHud

    /** 右半屏垂直拖动：当前音量百分比（0..100）。 */
    data class Volume(val percent: Int) : PlayerGestureHud
}

/**
 * 拖动归类锁存器（规格 §6.1）：一次拖动越过触摸阈值后首次归类即锁存，
 * 之后即使方向反转也不改类；[reset] 供下一次拖动重新归类。纯 JVM 类，可单测。
 */
class PlayerGestureDragTracker {
    private var latched: PlayerGestureMode? = null

    /**
     * 归类本次位移：已锁存时直接返回锁存结果；否则按 [PlayerGestureLogic.classifyDrag]
     * 判定，首次非 null 结果被锁存。
     */
    fun classify(
        dx: Float,
        dy: Float,
        startX: Float,
        width: Float,
        touchSlop: Float,
    ): PlayerGestureMode? {
        latched?.let { return it }
        val mode = PlayerGestureLogic.classifyDrag(dx, dy, startX, width, touchSlop)
        if (mode != null) latched = mode
        return mode
    }

    /** 清空锁存，下一次拖动重新按阈值归类。 */
    fun reset() {
        latched = null
    }
}

/**
 * 播放页手势的纯逻辑：阈值判定、拖动归类、seek 目标时间、亮度/音量增量与边界。
 * 不依赖 Android/Compose，可在 JVM 上单测。
 */
object PlayerGestureLogic {

    /** 水平拖满整屏宽度对应的 seek 跨度（±120 秒）。 */
    const val SEEK_SPAN_MS: Long = 120_000L

    /** 亮度下限：避免调到全黑看不见画面。 */
    const val MIN_BRIGHTNESS: Float = 0.05f
    const val MAX_BRIGHTNESS: Float = 1f

    const val MIN_VOLUME: Float = 0f
    const val MAX_VOLUME: Float = 1f

    /**
     * 当前状态是否允许播放页手势：锁定后禁用全部手势（仅保留解锁按钮与返回），
     * 播放失败/全部线路失败覆盖层激活、选集面板展开或播放结束覆盖层展示时同样禁用，
     * 避免手势穿透到覆盖层/面板之下。
     */
    fun gesturesAllowed(state: PlayerUiState): Boolean =
        !state.locked && !state.showError && !state.allLinesFailed && !state.panelVisible &&
            !state.playbackEnded && !state.castActive

    /**
     * 水平拖动是否应触发 seek（规格 §6.5）：总时长已知（> 0）才 seek；
     * 未知时长时拖动仍被消费（不误判单击），但不产生气泡也不调用 seekTo。
     */
    fun shouldSeekOnHorizontalDrag(durationMs: Long): Boolean = durationMs > 0L

    /**
     * 进度条 scrub 的横向比例：`pointerX / trackWidth` 夹在 0..1；
     * 宽度非正或坐标/宽度为 NaN 时安全返回 0。
     */
    fun resolveScrubFraction(pointerX: Float, trackWidth: Float): Float {
        if (trackWidth.isNaN() || trackWidth <= 0f || pointerX.isNaN()) return 0f
        return (pointerX / trackWidth).coerceIn(0f, 1f)
    }

    /**
     * 实际生效亮度（规格 §5.2 / §6.6）：状态里是 NaN 哨兵（未手动调过）时
     * 跟随系统，取 [initialBrightness]；否则使用收敛后的亮度值。
     */
    fun effectiveBrightness(brightness: Float, originalBrightness: Float): Float =
        if (brightness.isNaN()) initialBrightness(originalBrightness) else sanitizeBrightness(brightness)

    /**
     * 判定一次拖动并归类；位移未越过触摸阈值（[touchSlop]）或尺寸非法时返回 null
     * （表示仍可能是点击，不应进入拖动）。
     */
    fun classifyDrag(
        dx: Float,
        dy: Float,
        startX: Float,
        width: Float,
        touchSlop: Float,
    ): PlayerGestureMode? {
        if (width <= 0f || dx.isNaN() || dy.isNaN()) return null
        val distance = hypot(dx.toDouble(), dy.toDouble())
        if (distance <= 0.0 || distance < touchSlop.coerceAtLeast(0f)) return null
        if (abs(dx) >= abs(dy)) return PlayerGestureMode.SEEK
        return if (startX < width / 2f) PlayerGestureMode.BRIGHTNESS else PlayerGestureMode.VOLUME
    }

    /** 水平拖动后的目标播放位置：整屏宽度对应 ±[SEEK_SPAN_MS]，收敛到 0..durationMs。 */
    fun seekTargetMs(
        startPositionMs: Long,
        dragDxPx: Float,
        widthPx: Float,
        durationMs: Long,
    ): Long {
        val base = if (durationMs > 0L) startPositionMs.coerceIn(0L, durationMs) else startPositionMs.coerceAtLeast(0L)
        if (widthPx <= 0f || dragDxPx.isNaN()) return base
        val deltaMs = (dragDxPx.toDouble() / widthPx.toDouble() * SEEK_SPAN_MS).roundToLong()
        val target = base + deltaMs
        return if (durationMs > 0L) target.coerceIn(0L, durationMs) else target.coerceAtLeast(0L)
    }

    /** 上滑提高亮度，下滑降低；约束在 [MIN_BRIGHTNESS, MAX_BRIGHTNESS]。 */
    fun adjustBrightness(start: Float, dragDyPx: Float, heightPx: Float): Float {
        val safeStart = sanitizeBrightness(start)
        val next = safeStart + verticalDelta(dragDyPx, heightPx)
        return sanitizeBrightness(next)
    }

    /** 上滑提高音量，下滑降低；约束在 [MIN_VOLUME, MAX_VOLUME]。 */
    fun adjustVolume(start: Float, dragDyPx: Float, heightPx: Float): Float {
        val safeStart = sanitizeVolume(start)
        val next = safeStart + verticalDelta(dragDyPx, heightPx)
        return sanitizeVolume(next)
    }

    /** 亮度 0..1 → HUD 百分比 0..100。 */
    fun brightnessPercent(brightness: Float): Int = percentOf(sanitizeBrightness(brightness))

    /** 音量 0..1 → HUD 百分比 0..100。 */
    fun volumePercent(volume: Float): Int = percentOf(sanitizeVolume(volume))

    /**
     * 系统窗口亮度覆盖值 → 手势起点亮度：BRIGHTNESS_OVERRIDE_NONE（负值）或非法值
     * 视为"跟随系统"，从 [MAX_BRIGHTNESS] 起算（不把 -1 当成 0 写回窗口导致黑屏）。
     */
    fun initialBrightness(windowBrightness: Float): Float =
        if (windowBrightness.isNaN() || windowBrightness < 0f) MAX_BRIGHTNESS
        else sanitizeBrightness(windowBrightness)

    private fun verticalDelta(dragDyPx: Float, heightPx: Float): Float {
        if (heightPx <= 0f || dragDyPx.isNaN()) return 0f
        // 屏幕坐标向下为正：上滑（dy < 0）增大
        return (-dragDyPx.toDouble() / heightPx.toDouble()).toFloat()
    }

    private fun sanitizeBrightness(value: Float): Float =
        if (value.isNaN()) MIN_BRIGHTNESS else value.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)

    private fun sanitizeVolume(value: Float): Float =
        if (value.isNaN()) MIN_VOLUME else value.coerceIn(MIN_VOLUME, MAX_VOLUME)

    private fun percentOf(value: Float): Int = (value * 100f).roundToInt().coerceIn(0, 100)
}
