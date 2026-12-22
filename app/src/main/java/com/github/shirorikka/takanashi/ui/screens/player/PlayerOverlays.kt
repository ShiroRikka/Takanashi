package com.github.shirorikka.takanashi.ui.screens.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.ui.player.CastStopHint
import com.github.shirorikka.takanashi.ui.player.EndedHintCopy
import com.github.shirorikka.takanashi.ui.player.EndedTitleCopy
import com.github.shirorikka.takanashi.ui.player.PlayerGestureHud
import com.github.shirorikka.takanashi.ui.player.PlayerIcon
import com.github.shirorikka.takanashi.ui.player.PlayerIconKind
import com.github.shirorikka.takanashi.ui.player.PlayerLogic
import com.github.shirorikka.takanashi.ui.player.resolveEndedCopy
import com.github.shirorikka.takanashi.ui.theme.LocalReduceMotion
import kotlin.math.abs

/** 三态覆盖层统一遮罩（规格 §1.2 / §5.7：黑 72%）。 */
private val OVERLAY_SCRIM_COLOR = Color(0xB8000000)

/** 覆盖层卡片几何与徽标 / 按钮尺寸（规格 §1.2 / §5.7）。 */
private val OVERLAY_CARD_MAX_WIDTH = 320.dp
private val OVERLAY_CARD_SIDE_MARGIN = 24.dp
private val OVERLAY_CARD_CORNER_RADIUS = 28.dp
private val OVERLAY_CARD_PADDING = 20.dp
private val OVERLAY_CARD_SPACING = 12.dp
private val OVERLAY_BADGE_SIZE = 40.dp
private val OVERLAY_BADGE_ICON_SIZE = 26.dp
private val OVERLAY_BUTTON_ICON_SIZE = 18.dp
private val OVERLAY_BUTTON_ICON_GAP = 8.dp

/** 覆盖层动作按钮样式（规格 §5.7：filled / tonal / text）。 */
private enum class OverlayButtonStyle { Filled, Tonal, Text }

/** 覆盖层内容淡入 / 淡出时长（规格 §1.11：控件淡入 200ms / 淡出 300ms）。 */
private const val OVERLAY_FADE_IN_MILLIS = 200
private const val OVERLAY_FADE_OUT_MILLIS = 300

/**
 * 三态覆盖层统一外壳（规格 §5.7）：黑 72% 全屏遮罩吞掉下层点击与手势，
 * 居中卡片（圆角 28dp、`surfaceContainerHigh`、elevation 0、内边距 20dp、
 * 行距 12dp、宽 `min(屏宽 − 48dp, 320dp)`）承载徽标、标题、说明与动作按钮。
 */
@Composable
private fun PlayerOverlayCard(
    badgeKind: PlayerIconKind,
    badgeBackground: Color,
    badgeTint: Color,
    title: String,
    hint: String,
    actions: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(OVERLAY_SCRIM_COLOR)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        val cardWidth = (maxWidth - OVERLAY_CARD_SIDE_MARGIN * 2)
            .coerceIn(0.dp, OVERLAY_CARD_MAX_WIDTH)
        Surface(
            modifier = Modifier.width(cardWidth),
            shape = RoundedCornerShape(OVERLAY_CARD_CORNER_RADIUS),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(OVERLAY_CARD_PADDING),
                verticalArrangement = Arrangement.spacedBy(OVERLAY_CARD_SPACING),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .size(OVERLAY_BADGE_SIZE)
                        .background(badgeBackground, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerIcon(
                        kind = badgeKind,
                        size = OVERLAY_BADGE_ICON_SIZE,
                        tint = badgeTint,
                        contentDescription = null,
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                actions()
            }
        }
    }
}

/** 覆盖层动作按钮（规格 §5.7）：带文字的按钮，前置图标 18dp 装饰（CD null）。 */
@Composable
private fun OverlayActionButton(
    text: String,
    onClick: () -> Unit,
    style: OverlayButtonStyle,
    modifier: Modifier = Modifier,
    icon: PlayerIconKind? = null,
) {
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            PlayerIcon(
                kind = icon,
                size = OVERLAY_BUTTON_ICON_SIZE,
                contentDescription = null,
            )
            Spacer(modifier = Modifier.width(OVERLAY_BUTTON_ICON_GAP))
        }
        Text(text = text)
    }
    when (style) {
        OverlayButtonStyle.Filled -> Button(onClick = onClick, modifier = modifier, content = content)
        OverlayButtonStyle.Tonal -> FilledTonalButton(onClick = onClick, modifier = modifier, content = content)
        OverlayButtonStyle.Text -> TextButton(onClick = onClick, modifier = modifier, content = content)
    }
}

/**
 * 单线路播放失败覆盖层（规格 §5.7）：`error` 徽标 + 标题/说明 + 固定顺序三键：
 * 重试并切换线路（filled + refresh）、重试当前集（tonal + refresh）、返回（text）。
 */
@Composable
internal fun PlaybackErrorOverlay(
    onRetryAndSwitch: () -> Unit,
    onRetryCurrent: () -> Unit,
    onBack: () -> Unit,
) {
    PlayerOverlayCard(
        badgeKind = PlayerIconKind.Error,
        badgeBackground = MaterialTheme.colorScheme.errorContainer,
        badgeTint = MaterialTheme.colorScheme.onErrorContainer,
        title = stringResource(R.string.player_error_title),
        hint = stringResource(R.string.player_error_hint),
    ) {
        OverlayActionButton(
            text = stringResource(R.string.player_retry_switch_line),
            onClick = onRetryAndSwitch,
            style = OverlayButtonStyle.Filled,
            icon = PlayerIconKind.Refresh,
            modifier = Modifier.fillMaxWidth(),
        )
        OverlayActionButton(
            text = stringResource(R.string.player_retry_current),
            onClick = onRetryCurrent,
            style = OverlayButtonStyle.Tonal,
            icon = PlayerIconKind.Refresh,
            modifier = Modifier.fillMaxWidth(),
        )
        OverlayActionButton(
            text = stringResource(R.string.player_back),
            onClick = onBack,
            style = OverlayButtonStyle.Text,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 全部线路失败覆盖层（规格 §5.7）：`error` 徽标 + 标题/说明 + 唯一动作「返回」（filled），
 * 不再提供切换线路。
 */
@Composable
internal fun AllLinesFailedOverlay(onBack: () -> Unit) {
    PlayerOverlayCard(
        badgeKind = PlayerIconKind.Error,
        badgeBackground = MaterialTheme.colorScheme.errorContainer,
        badgeTint = MaterialTheme.colorScheme.onErrorContainer,
        title = stringResource(R.string.player_all_lines_failed_title),
        hint = stringResource(R.string.player_all_lines_failed_hint),
    ) {
        OverlayActionButton(
            text = stringResource(R.string.player_back),
            onClick = onBack,
            style = OverlayButtonStyle.Filled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/**
 * 播放结束覆盖层（规格 §5.7）：本集播完且没有自动切到下一集时展示。
 * `replay` 徽标（`primaryContainer` 圆底）；标题与三态 hint 由
 * [resolveEndedCopy] 决定；动作固定「重播」（filled + replay）与「返回」（tonal）。
 */
@Composable
internal fun PlaybackEndedOverlay(
    isLastEpisode: Boolean,
    autoNextEpisode: Boolean,
    onReplay: () -> Unit,
    onBack: () -> Unit,
) {
    val copy = resolveEndedCopy(isLastEpisode, autoNextEpisode)
    val titleRes = when (copy.title) {
        EndedTitleCopy.Normal -> R.string.player_ended_title
        EndedTitleCopy.LastEpisode -> R.string.player_ended_last_title
    }
    val hintRes = when (copy.hint) {
        EndedHintCopy.Normal -> R.string.player_ended_hint
        EndedHintCopy.LastEpisode -> R.string.player_ended_last_hint
        EndedHintCopy.AutoNextOff -> R.string.player_ended_auto_next_off_hint
    }
    PlayerOverlayCard(
        badgeKind = PlayerIconKind.Replay,
        badgeBackground = MaterialTheme.colorScheme.primaryContainer,
        badgeTint = MaterialTheme.colorScheme.onPrimaryContainer,
        title = stringResource(titleRes),
        hint = stringResource(hintRes),
    ) {
        OverlayActionButton(
            text = stringResource(R.string.player_replay),
            onClick = onReplay,
            style = OverlayButtonStyle.Filled,
            icon = PlayerIconKind.Replay,
            modifier = Modifier.fillMaxWidth(),
        )
        OverlayActionButton(
            text = stringResource(R.string.player_back),
            onClick = onBack,
            style = OverlayButtonStyle.Tonal,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** 覆盖层宿主的三态（优先级：全部线路失败 > 单线路失败 > 播放结束）。 */
private enum class PlayerOverlayKind { AllLinesFailed, Error, Ended }

/**
 * 三态覆盖层宿主（规格 §5.7 / §7 / §1.11）：位于最上层；
 * 淡入 200ms / 淡出 300ms（保留最后内容直到淡出结束），减少动画 0ms。
 * 覆盖层出现时调用方已清空 HUD 与轻提示胶囊。
 */
@Composable
internal fun PlayerOverlayHost(
    allLinesFailed: Boolean,
    showError: Boolean,
    playbackEnded: Boolean,
    isLastEpisode: Boolean,
    autoNextEpisode: Boolean,
    onRetryAndSwitch: () -> Unit,
    onRetryCurrent: () -> Unit,
    onReplay: () -> Unit,
    onBack: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val currentKind = when {
        allLinesFailed -> PlayerOverlayKind.AllLinesFailed
        showError -> PlayerOverlayKind.Error
        playbackEnded -> PlayerOverlayKind.Ended
        else -> null
    }
    var retainedKind by remember { mutableStateOf(currentKind) }
    SideEffect {
        if (currentKind != null) retainedKind = currentKind
    }
    val alpha by animateFloatAsState(
        targetValue = if (currentKind != null) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) {
                0
            } else if (currentKind != null) {
                OVERLAY_FADE_IN_MILLIS
            } else {
                OVERLAY_FADE_OUT_MILLIS
            },
        ),
        label = "PlayerOverlayFade",
    )
    val contentKind = currentKind ?: retainedKind
    if (contentKind == null || (currentKind == null && alpha <= 0f)) return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .alpha(alpha),
    ) {
        when (contentKind) {
            PlayerOverlayKind.AllLinesFailed -> AllLinesFailedOverlay(onBack = onBack)
            PlayerOverlayKind.Error -> PlaybackErrorOverlay(
                onRetryAndSwitch = onRetryAndSwitch,
                onRetryCurrent = onRetryCurrent,
                onBack = onBack,
            )
            PlayerOverlayKind.Ended -> PlaybackEndedOverlay(
                isLastEpisode = isLastEpisode,
                autoNextEpisode = autoNextEpisode,
                onReplay = onReplay,
                onBack = onBack,
            )
        }
    }
}

/**
 * 全屏 tap-only 层（规格 §3.9 / §6.2 / §6.3）：只识别未消费的单击并消费，
 * 不识别拖动、不消费拖动事件；供锁定态唤出锁键与投屏中唤出/隐藏 chrome 共用。
 */
@Composable
private fun PlayerTapOnlyLayer(
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnTap by rememberUpdatedState(onTap)
    Box(
        modifier = modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                val slop = viewConfiguration.touchSlop
                var moved = false
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (change.isConsumed) break
                    if (!change.pressed) {
                        if (!moved) {
                            change.consume()
                            currentOnTap()
                        }
                        break
                    }
                    if ((change.position - down.position).getDistance() > slop) moved = true
                }
            }
        },
    )
}

/**
 * 锁定态专用全屏 tap 层（规格 §3.9 / §6.2）：只在 locked 时挂载。
 * 只识别未消费单击 → 唤出锁键 2s（不显示 chrome）；不识别拖动、也不消费拖动事件。
 */
@Composable
internal fun PlayerLockedTapLayer(
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerTapOnlyLayer(onTap = onTap, modifier = modifier)
}

/**
 * 投屏中专用全屏 tap 层（规格 §6.3）：投屏时三种拖动全禁（手势层卸载），
 * 但保留单击唤出/隐藏 chrome。只识别未消费单击并消费，拖动不做任何处理。
 */
@Composable
internal fun PlayerCastTapLayer(
    onTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    PlayerTapOnlyLayer(onTap = onTap, modifier = modifier)
}

/** SeekBubble 气泡底色（规格 §1.2 / §1.10：黑 90%）。 */
private val SEEK_BUBBLE_BACKGROUND = Color(0xE6000000)

/** 手势 HUD 胶囊底色（规格 §1.2 / §1.10：黑 60%）。 */
private val GESTURE_HUD_PILL_BACKGROUND = Color(0x99000000)

/** HUD 淡入时长（规格 §1.11）。 */
private const val HUD_FADE_IN_MILLIS = 200

/** HUD 淡出时长（规格 §1.11）。 */
private const val HUD_FADE_OUT_MILLIS = 300

/**
 * SeekBubble（规格 §1.10）：唯一时间气泡组件，进度条 scrub 与整屏手势 seek 共用。
 * 底 `0xE6000000`、圆角 12dp、内边距 6×10dp；主行目标时间 14sp/700/tabular-nums 白；
 * 次行 ±差值 11sp `primary`（差值为 0 隐藏；符号代码拼；不显示总时长）。
 */
@Composable
internal fun SeekBubble(
    targetMs: Long,
    deltaMs: Long,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(SEEK_BUBBLE_BACKGROUND)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = PlayerLogic.formatTime(targetMs),
            color = Color.White,
            style = TextStyle(
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            maxLines = 1,
            softWrap = false,
        )
        if (deltaMs != 0L) {
            val sign = if (deltaMs > 0L) "+" else "-"
            Text(
                text = sign + PlayerLogic.formatTime(abs(deltaMs)),
                color = MaterialTheme.colorScheme.primary,
                style = TextStyle(
                    fontSize = 11.sp,
                    fontFeatureSettings = "tnum",
                ),
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** 进度条 scrub 气泡：200ms 淡入；松手即从组合移除（减少动画 0ms）。 */
@Composable
internal fun PlayerScrubSeekBubble(
    targetMs: Long,
    deltaMs: Long,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val fade = remember { Animatable(if (reduceMotion) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!reduceMotion) fade.animateTo(1f, tween(durationMillis = HUD_FADE_IN_MILLIS))
    }
    SeekBubble(
        targetMs = targetMs,
        deltaMs = deltaMs,
        modifier = modifier.alpha(fade.value),
    )
}

/** 亮度 / 音量居中胶囊（规格 §1.10）：圆角 50、12sp 白、水平 16dp / 垂直 8dp、无图标。 */
@Composable
private fun PlayerAdjustHudCapsule(
    text: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(GESTURE_HUD_PILL_BACKGROUND)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** 手势 HUD 内容：seek 用 [SeekBubble]，亮度/音量用居中胶囊。 */
@Composable
internal fun PlayerGestureHudContent(
    hud: PlayerGestureHud,
    modifier: Modifier = Modifier,
) {
    when (hud) {
        is PlayerGestureHud.Seek -> SeekBubble(
            targetMs = hud.targetMs,
            deltaMs = hud.deltaMs,
            modifier = modifier,
        )
        is PlayerGestureHud.Brightness -> PlayerAdjustHudCapsule(
            text = stringResource(R.string.player_gesture_brightness, hud.percent),
            modifier = modifier,
        )
        is PlayerGestureHud.Volume -> PlayerAdjustHudCapsule(
            text = stringResource(R.string.player_gesture_volume, hud.percent),
            modifier = modifier,
        )
    }
}

/**
 * 手势 HUD 宿主：hud 非空时淡入 200ms，置空后保留最后内容淡出 300ms；
 * 减少动画时 0ms 直接切换。位置由调用方 modifier 指定（画面中央）。
 */
@Composable
internal fun PlayerGestureHudHost(
    hud: PlayerGestureHud?,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    var retained by remember { mutableStateOf(hud) }
    SideEffect {
        if (hud != null) retained = hud
    }
    val alpha by animateFloatAsState(
        targetValue = if (hud != null) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) {
                0
            } else if (hud != null) {
                HUD_FADE_IN_MILLIS
            } else {
                HUD_FADE_OUT_MILLIS
            },
        ),
        label = "PlayerGestureHudFade",
    )
    val content = hud ?: retained
    if (content != null && (hud != null || alpha > 0f)) {
        PlayerGestureHudContent(hud = content, modifier = modifier.alpha(alpha))
    }
}

/** 轻提示胶囊底色（规格 §1.2 / §1.9：黑 60%）。 */
private val CAST_STOP_HINT_BACKGROUND = Color(0x99000000)

/** 轻提示胶囊淡入 / 淡出时长（规格 §1.9 / §1.11）。 */
private const val CAST_STOP_HINT_FADE_IN_MILLIS = 200
private const val CAST_STOP_HINT_FADE_OUT_MILLIS = 300

/** 轻提示胶囊展示的内容：停止投屏结果或广告过滤计数（两者共用单一槽位）。 */
private sealed interface PlayerHintContent {
    data class CastStop(val hint: CastStopHint) : PlayerHintContent
    data class AdFilter(val count: Int) : PlayerHintContent
}

/**
 * 轻提示胶囊（规格 §1.9 / §2.8）：顶部居中短暂展示，停止投屏结果与广告过滤计数共用同一形态。
 * - 底 `0x99000000`、圆角 50、12sp 白、水平 16dp / 垂直 8dp；
 * - **不可点、不可关闭**（不加 clickable / 无手势）；
 * - 淡入 200ms / 淡出 300ms，`LocalReduceMotion` 为真时 0ms 直接切换；
 * - 文案：`cast_stopped_resumed`（已恢复播放）/ `cast_stopped_can_resume`（可继续播放），
 *   或 `ad_filter_applied_hint`（已过滤 %1$d 个广告分片）；两者同传时广告过滤计数优先；
 * - 两种提示都为空后保留最后内容淡出；显隐/清空时机由调用方按
 *   [com.github.shirorikka.takanashi.ui.player.shouldShowPlayerHint] 与覆盖层/锁定/投屏 Sheet 规则控制。
 */
@Composable
internal fun PlayerHintCapsule(
    castStopHint: CastStopHint,
    adFilterHint: Int?,
    modifier: Modifier = Modifier,
) {
    val reduceMotion = LocalReduceMotion.current
    val current: PlayerHintContent? = when {
        adFilterHint != null && adFilterHint > 0 -> PlayerHintContent.AdFilter(adFilterHint)
        castStopHint != CastStopHint.None -> PlayerHintContent.CastStop(castStopHint)
        else -> null
    }
    var retained by remember { mutableStateOf<PlayerHintContent?>(null) }
    SideEffect {
        if (current != null) retained = current
    }
    val visible = current != null
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) {
                0
            } else if (visible) {
                CAST_STOP_HINT_FADE_IN_MILLIS
            } else {
                CAST_STOP_HINT_FADE_OUT_MILLIS
            },
        ),
        label = "PlayerCastStopHintFade",
    )
    val content = current ?: retained ?: return
    if (!visible && alpha <= 0f) return
    val text = when (content) {
        is PlayerHintContent.CastStop -> when (content.hint) {
            CastStopHint.Resumed -> stringResource(R.string.cast_stopped_resumed)
            CastStopHint.CanResume -> stringResource(R.string.cast_stopped_can_resume)
            CastStopHint.None -> return
        }
        is PlayerHintContent.AdFilter -> stringResource(R.string.ad_filter_applied_hint, content.count)
    }
    Box(
        modifier = modifier.alpha(alpha),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = Color.White,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .background(CAST_STOP_HINT_BACKGROUND, RoundedCornerShape(50))
                .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}
