package com.github.shirorikka.takanashi.ui.screens.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.ui.player.ChromeMode
import com.github.shirorikka.takanashi.ui.player.PlayerGestureHud
import com.github.shirorikka.takanashi.ui.player.PlayerIcon
import com.github.shirorikka.takanashi.ui.player.PlayerIconDefaults
import com.github.shirorikka.takanashi.ui.player.PlayerIconKind
import com.github.shirorikka.takanashi.ui.player.PlayerLogic
import com.github.shirorikka.takanashi.ui.player.PlayerOverflow
import com.github.shirorikka.takanashi.ui.player.PlayerPhase
import com.github.shirorikka.takanashi.ui.player.PlayerUiState
import com.github.shirorikka.takanashi.ui.player.shouldShowBottomPlayKey
import com.github.shirorikka.takanashi.ui.theme.LocalReduceMotion

/** 控制层淡入时长（规格 §3.8 / §1.11）。 */
internal const val PLAYER_CHROME_FADE_IN_MILLIS = 200

/** 控制层淡出时长（规格 §3.8 / §1.11）。 */
internal const val PLAYER_CHROME_FADE_OUT_MILLIS = 300

/** 播放/暂停图标透明度交叉切换时长（规格 §1.4 / §1.11）。 */
private const val PLAY_PAUSE_CROSSFADE_MILLIS = 200

/** 圆键视觉尺寸（规格 §1.2）；命中区另由 48dp 容器吃满。 */
private val ROUND_KEY_VISUAL_SIZE = 34.dp

/** 圆键图标尺寸（规格 §2.2 顶/底栏 20dp）。 */
private val ROUND_KEY_ICON_SIZE = 20.dp

/** 所有圆键/文字键的最小命中共区（规格 §1.2）。 */
private val ROUND_KEY_TOUCH_SIZE = 48.dp

/** 中央播放键直径：内嵌竖屏 56dp / 全屏（含竖屏兜底）72dp（规格 §1.2 / §1.6）。 */
private val CENTRAL_PLAY_KEY_INLINE_SIZE = 56.dp
private val CENTRAL_PLAY_KEY_FULLSCREEN_SIZE = 72.dp

/** 中央键上的缓冲角标：20dp 环形、2dp 描边、偏移 (+6, −6)（规格 §1.2 / §1.6）。 */
private val BUFFERING_BADGE_SIZE = 20.dp
private val BUFFERING_BADGE_OFFSET = 6.dp

/** 中央键不可见时的画面中央缓冲圈尺寸（规格 §1.6）。 */
private val CENTER_BUFFERING_SIZE = 32.dp

/** 侧边锁键：34dp 圆角方 r8、15dp 图标、底 0x45000000（规格 §1.2 / §1.7）。 */
private val LOCK_KEY_VISUAL_SIZE = 34.dp
private val LOCK_KEY_ICON_SIZE = 15.dp
private val LOCK_KEY_CORNER_RADIUS = 8.dp
private val LOCK_KEY_BACKGROUND = Color(0x45000000)

/** 侧边锁键距离屏幕左缘的基准间距（另加左右 cutout 安全区，规格 §1.2 / §1.7）。 */
internal val LOCK_KEY_START_INSET = 4.dp

/**
 * 控制层显隐淡入淡出容器：淡入 200ms / 淡出 300ms；
 * 系统「减少动画」（[LocalReduceMotion]）为真时 0ms 直接切换。
 * 完全隐藏后不保留内容，避免透明控件拦截触摸。
 */
@Composable
internal fun PlayerChromeFade(
    visible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) {
                0
            } else if (visible) {
                PLAYER_CHROME_FADE_IN_MILLIS
            } else {
                PLAYER_CHROME_FADE_OUT_MILLIS
            },
        ),
        label = "PlayerChromeFade",
    )
    if (visible || alpha > 0f) {
        Box(modifier = modifier.alpha(alpha)) {
            content()
        }
    }
}

/**
 * 顶栏（规格 §1.3）：返回圆键 + 集名/线路名标题块 + 投屏键（仅可播时）+ 设置键。
 * 溢出时按 [overflow] 隐藏迁入「更多」的投屏/设置键。
 * 调用方（Screen）传入的 modifier 已包含顶部 inset 与左右 cutout 安全区 padding。
 */
@Composable
internal fun PlayerTopBar(
    state: PlayerUiState,
    castConnected: Boolean,
    castDeviceName: String?,
    overflow: PlayerOverflow,
    onBack: () -> Unit,
    onCast: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(OVERLAY_BAR_COLOR)
            // 5dp + 48dp 命中区上下各 7dp 透明留白 = 视觉上 12dp 内边距
            .padding(horizontal = 4.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerRoundIconButton(
            kind = PlayerIconKind.ArrowBack,
            contentDescription = stringResource(R.string.player_back),
            onClick = onBack,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
        ) {
            val episodeName = state.currentEpisode?.name?.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.player_no_episode)
            Text(
                text = episodeName,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            state.currentLineName?.takeIf { it.isNotBlank() }?.let { lineName ->
                Text(
                    text = lineName,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 没有可播的集就没有可投的内容，不给出无效入口；溢出时迁入「更多」
        if (state.canPlay && !overflow.castInMore) {
            val castDescription = if (castConnected) {
                castDeviceName?.takeIf { it.isNotBlank() }
                    ?.let { stringResource(R.string.cast_status, it) }
                    ?: stringResource(R.string.cast_title)
            } else {
                stringResource(R.string.cast_title)
            }
            PlayerRoundIconButton(
                kind = if (castConnected) PlayerIconKind.CastConnected else PlayerIconKind.Cast,
                contentDescription = castDescription,
                onClick = onCast,
            )
        }
        if (!overflow.settingsInMore) {
            PlayerRoundIconButton(
                kind = PlayerIconKind.Settings,
                contentDescription = stringResource(R.string.player_settings_title),
                onClick = onSettings,
            )
        }
    }
}

/**
 * 底栏（规格 §1.4）：进度槽（暂为 M3 Slider，待 #92 替换为自绘进度条）+ 播放/暂停键 +
 * 等宽时间文本 + 倍速 chip + 选集/换源键 + 更多键（仅溢出时）+ 全屏键（永不迁出）。
 */
@Composable
internal fun PlayerBottomBar(
    state: PlayerUiState,
    seekingPositionMs: Long?,
    overflow: PlayerOverflow,
    speedMenuOpen: Boolean,
    moreMenuOpen: Boolean,
    onTogglePlayPause: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onSpeedChipClick: () -> Unit,
    onSpeedMenuDismiss: () -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onMoreClick: () -> Unit,
    onMoreDismiss: () -> Unit,
    onMoreSpeedClick: () -> Unit,
    onMoreEpisodesClick: () -> Unit,
    onMoreCastClick: () -> Unit,
    onMoreSettingsClick: () -> Unit,
    onOpenPanel: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = state.durationMs
    val shownPosition = (seekingPositionMs ?: state.positionMs).coerceIn(0L, maxOf(duration, 0L))
    val sliderFraction = if (duration > 0L) {
        (shownPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val speedLabel = PlayerLogic.speedLabel(state.speed)
    val speedDescription = stringResource(R.string.player_speed, speedLabel)
    val progressDescription = stringResource(R.string.player_progress_desc)
    val isFullscreen = state.phase == PlayerPhase.Fullscreen

    Column(
        modifier = modifier
            .background(OVERLAY_BAR_COLOR)
            // 底部 5dp + 按钮行内 7dp 透明留白 = 视觉 12dp；顶部视觉 12dp
            .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 5.dp),
    ) {
        // 进度条槽：14dp 命中带，槽内触摸由进度条自己接管（#92 改为自绘三段）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 14.dp) {
                Slider(
                    value = sliderFraction,
                    onValueChange = onSeekChange,
                    onValueChangeFinished = onSeekFinished,
                    enabled = duration > 0L,
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = progressDescription },
                )
            }
        }
        Spacer(modifier = Modifier.height(7.dp))
        // 按钮行：视觉 34dp + 上下各 7dp 透明留白 = 48dp 命中区，不侵入进度条槽
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ROUND_KEY_TOUCH_SIZE),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左组：投屏中不显示底栏播放/暂停键
            if (shouldShowBottomPlayKey(state.castActive)) {
                PlayerPlayPauseButton(
                    isPlaying = state.isPlaying,
                    onClick = onTogglePlayPause,
                )
            }
            Text(
                text = "${PlayerLogic.formatTime(shownPosition)} / ${PlayerLogic.formatTime(duration)}",
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = Color.White,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(modifier = Modifier.weight(1f))

            // 右组：倍速 chip（溢出时迁入「更多」；此时倍速 Popup 改锚定「更多」键）
            if (!overflow.speedInMore) {
                Box(contentAlignment = Alignment.Center) {
                    PlayerSpeedChip(
                        speedLabel = speedLabel,
                        speedDescription = speedDescription,
                        onClick = onSpeedChipClick,
                    )
                    if (speedMenuOpen) {
                        PlayerSpeedPopup(
                            currentSpeed = state.speed,
                            onSelect = onSpeedSelected,
                            onDismissRequest = onSpeedMenuDismiss,
                        )
                    }
                }
            }
            if (!overflow.episodesInMore) {
                PlayerRoundIconButton(
                    kind = PlayerIconKind.PlaylistPlay,
                    contentDescription = stringResource(R.string.player_episode_panel),
                    onClick = onOpenPanel,
                )
            }
            if (overflow.moreVisible) {
                Box(contentAlignment = Alignment.Center) {
                    PlayerRoundIconButton(
                        kind = PlayerIconKind.MoreVert,
                        contentDescription = stringResource(R.string.player_more),
                        onClick = onMoreClick,
                    )
                    if (overflow.speedInMore && speedMenuOpen) {
                        PlayerSpeedPopup(
                            currentSpeed = state.speed,
                            onSelect = onSpeedSelected,
                            onDismissRequest = onSpeedMenuDismiss,
                        )
                    }
                    if (moreMenuOpen) {
                        PlayerMorePopup(
                            overflow = overflow,
                            speedLabel = speedLabel,
                            onDismissRequest = onMoreDismiss,
                            onSpeedClick = onMoreSpeedClick,
                            onEpisodesClick = onMoreEpisodesClick,
                            onCastClick = onMoreCastClick,
                            onSettingsClick = onMoreSettingsClick,
                        )
                    }
                }
            }
            // 全屏键：唯一入口，永不迁出；配置横屏 ⇔ Fullscreen
            PlayerRoundIconButton(
                kind = if (isFullscreen) PlayerIconKind.FullscreenExit else PlayerIconKind.Fullscreen,
                contentDescription = stringResource(
                    if (isFullscreen) R.string.player_fullscreen_exit else R.string.player_fullscreen_enter,
                ),
                onClick = onToggleFullscreen,
            )
        }
    }
}

/**
 * 34dp 视觉圆键 + 20dp 图标，外层 48dp 命中共区居中（规格 §1.2 / §2.2）。
 * 图标全部经 [PlayerIcon] 唯一出口渲染；纯图标键的 contentDescription 由调用方提供。
 */
@Composable
private fun PlayerRoundIconButton(
    kind: PlayerIconKind,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(ROUND_KEY_TOUCH_SIZE)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(ROUND_KEY_VISUAL_SIZE),
            contentAlignment = Alignment.Center,
        ) {
            PlayerIcon(
                kind = kind,
                size = ROUND_KEY_ICON_SIZE,
                tint = Color.White,
                contentDescription = contentDescription,
            )
        }
    }
}

/** 底栏播放/暂停圆键：图标 200ms 透明度交叉切换（减少动画 0ms），描述随当前动作。 */
@Composable
private fun PlayerPlayPauseButton(
    isPlaying: Boolean,
    onClick: () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val pauseAlpha by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) 0 else PLAY_PAUSE_CROSSFADE_MILLIS,
        ),
        label = "PlayerPlayPauseCrossfade",
    )
    val playDescription = stringResource(R.string.player_play)
    val pauseDescription = stringResource(R.string.player_pause)

    Box(
        modifier = Modifier
            .size(ROUND_KEY_TOUCH_SIZE)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(ROUND_KEY_VISUAL_SIZE),
            contentAlignment = Alignment.Center,
        ) {
            PlayerIcon(
                kind = PlayerIconKind.PlayArrow,
                modifier = Modifier.alpha(1f - pauseAlpha),
                size = ROUND_KEY_ICON_SIZE,
                tint = Color.White,
                contentDescription = if (isPlaying) null else playDescription,
            )
            PlayerIcon(
                kind = PlayerIconKind.Pause,
                modifier = Modifier.alpha(pauseAlpha),
                size = ROUND_KEY_ICON_SIZE,
                tint = Color.White,
                contentDescription = if (isPlaying) pauseDescription else null,
            )
        }
    }
}

/**
 * 倍速 chip（规格 §1.4）：无图标纯文字 `speedLabel`，13sp/500 白，高 30dp、圆角 15dp、
 * 水平 padding 10dp、底白 16%，最小 48dp 触控；contentDescription = `倍速 %1$s`。
 */
@Composable
private fun PlayerSpeedChip(
    speedLabel: String,
    speedDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = ROUND_KEY_TOUCH_SIZE, minHeight = ROUND_KEY_TOUCH_SIZE)
            .clip(RoundedCornerShape(15.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = speedDescription },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(30.dp)
                .defaultMinSize(minWidth = ROUND_KEY_TOUCH_SIZE)
                .clip(RoundedCornerShape(15.dp))
                .background(Color.White.copy(alpha = 0.16f))
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                text = speedLabel,
                modifier = Modifier.clearAndSetSemantics { },
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/** 手势提示胶囊：seek 显示目标时间/总时长，亮度/音量显示百分比。 */
@Composable
internal fun PlayerGestureHudPill(
    hud: PlayerGestureHud,
    modifier: Modifier = Modifier,
) {
    val text = when (hud) {
        is PlayerGestureHud.Seek -> if (hud.durationMs > 0L) {
            stringResource(
                R.string.player_gesture_seek,
                PlayerLogic.formatTime(hud.targetMs),
                PlayerLogic.formatTime(hud.durationMs),
            )
        } else {
            PlayerLogic.formatTime(hud.targetMs)
        }
        is PlayerGestureHud.Brightness -> stringResource(R.string.player_gesture_brightness, hud.percent)
        is PlayerGestureHud.Volume -> stringResource(R.string.player_gesture_volume, hud.percent)
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = OVERLAY_PANEL_COLOR,
        contentColor = Color.White,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
        )
    }
}

/**
 * 中央播放键（规格 §1.6 / §2.2 #10）：
 * - 直径内嵌 56dp / 全屏（含竖屏兜底）72dp；
 * - 黑 38% 圆底 + 1dp 白 18% 描边，字形恒为 `play_arrow`（0.48 × 直径），不做形变；
 * - contentDescription = `player_play`，点击切换播放/暂停；
 * - 缓冲中且已渲染首帧时，右上角 (+6, −6) 挂 20dp 环形角标（白 25% 轨 + 白 100% 弧）。
 * 显隐（暂停且未投屏/未锁定/无 HUD/无覆盖层）由调用方经 [shouldShowCentralPlayKey] 判定并包淡入淡出。
 */
@Composable
internal fun PlayerCentralPlayKey(
    chromeMode: ChromeMode,
    showBufferingBadge: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keySize = if (chromeMode == ChromeMode.InlinePortrait) {
        CENTRAL_PLAY_KEY_INLINE_SIZE
    } else {
        CENTRAL_PLAY_KEY_FULLSCREEN_SIZE
    }
    Box(modifier = modifier.size(keySize)) {
        Box(
            modifier = Modifier
                .size(keySize)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.38f))
                .border(
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
                    shape = CircleShape,
                )
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            PlayerIcon(
                kind = PlayerIconKind.PlayArrow,
                size = keySize * PlayerIconDefaults.CENTRAL_PLAY_GLYPH_RATIO,
                tint = Color.White,
                contentDescription = stringResource(R.string.player_play),
            )
        }
        if (showBufferingBadge) {
            PlayerBufferingRingBadge(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = BUFFERING_BADGE_OFFSET, y = -BUFFERING_BADGE_OFFSET),
            )
        }
    }
}

/** 中央键右上角 20dp 不填充环形缓冲角标：2dp 描边，白 25% 轨 + 白 100% 旋转弧。 */
@Composable
private fun PlayerBufferingRingBadge(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "PlayerBufferingRingBadge")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_000, easing = LinearEasing),
        ),
        label = "PlayerBufferingRingAngle",
    )
    Canvas(modifier = modifier.size(BUFFERING_BADGE_SIZE)) {
        val strokePx = 2.dp.toPx()
        val inset = strokePx / 2f
        val arcSize = Size(size.width - strokePx, size.height - strokePx)
        drawArc(
            color = Color.White.copy(alpha = 0.25f),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokePx),
        )
        drawArc(
            color = Color.White,
            startAngle = angle,
            sweepAngle = 270f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )
    }
}

/** 中央键不可见时的画面正中缓冲圈：32dp 白色 CircularProgressIndicator（规格 §1.6）。 */
@Composable
internal fun PlayerCenterBufferingIndicator(modifier: Modifier = Modifier) {
    CircularProgressIndicator(
        modifier = modifier.size(CENTER_BUFFERING_SIZE),
        color = Color.White,
        strokeWidth = 3.dp,
    )
}

/**
 * 侧边锁键（规格 §1.7 / §2.2 #9）：34dp 圆角方 r8、底 0x45000000、15dp 图标；
 * 未锁 `lock_open`（CD `player_lock`）/ 已锁 `lock`（CD `player_unlock`）。
 * 外层 48dp 命中共区；显隐与位置由调用方（仅 Fullscreen、随 chrome/唤出 2s）控制。
 */
@Composable
internal fun PlayerLockKey(
    locked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(ROUND_KEY_TOUCH_SIZE)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(LOCK_KEY_VISUAL_SIZE)
                .clip(RoundedCornerShape(LOCK_KEY_CORNER_RADIUS))
                .background(LOCK_KEY_BACKGROUND),
            contentAlignment = Alignment.Center,
        ) {
            PlayerIcon(
                kind = if (locked) PlayerIconKind.Lock else PlayerIconKind.LockOpen,
                size = LOCK_KEY_ICON_SIZE,
                tint = Color.White,
                contentDescription = stringResource(
                    if (locked) R.string.player_unlock else R.string.player_lock,
                ),
            )
        }
    }
}

/** 控制层顶部/底部栏的半透明底色。 */
private val OVERLAY_BAR_COLOR = Color(0xB3000000)

/** 浮层面板（投屏/设置/投屏状态）底色。 */
internal val OVERLAY_PANEL_COLOR = Color(0xF21E1E1E)
