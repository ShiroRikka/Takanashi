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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.ui.cast.ActiveCast
import com.github.shirorikka.takanashi.ui.player.ChromeMode
import com.github.shirorikka.takanashi.ui.player.PlayerGestureLogic
import com.github.shirorikka.takanashi.ui.player.PlayerIcon
import com.github.shirorikka.takanashi.ui.player.PlayerIconDefaults
import com.github.shirorikka.takanashi.ui.player.PlayerIconKind
import com.github.shirorikka.takanashi.ui.player.PlayerLogic
import com.github.shirorikka.takanashi.ui.player.PlayerOverflow
import com.github.shirorikka.takanashi.ui.player.PlayerPhase
import com.github.shirorikka.takanashi.ui.player.PlayerUiState
import com.github.shirorikka.takanashi.ui.player.shouldShowBottomPlayKey
import com.github.shirorikka.takanashi.ui.theme.LocalReduceMotion
import kotlin.math.roundToInt

/** 容器（scrim + 顶/底栏容器 + 投屏状态 chip）淡入 / 淡出时长（规格 §1.11）。 */
private const val PLAYER_CONTAINER_FADE_IN_MILLIS = 300
private const val PLAYER_CONTAINER_FADE_OUT_MILLIS = 300

/** 控件（顶/底栏按钮、中央键、锁键等）淡入 / 淡出时长（规格 §1.11）。 */
private const val PLAYER_CONTROL_FADE_IN_MILLIS = 200
private const val PLAYER_CONTROL_FADE_OUT_MILLIS = 300

/** 控制层淡入淡出对象类别：决定淡入 / 淡出时长（规格 §1.11）。 */
internal enum class PlayerChromeFadeKind(
    val fadeInMillis: Int,
    val fadeOutMillis: Int,
) {
    /** scrim、顶/底栏容器、投屏状态 chip：淡入 300ms / 淡出 300ms。 */
    Container(PLAYER_CONTAINER_FADE_IN_MILLIS, PLAYER_CONTAINER_FADE_OUT_MILLIS),

    /** 顶/底栏按钮、中央播放键、锁键等控件：淡入 200ms / 淡出 300ms。 */
    Control(PLAYER_CONTROL_FADE_IN_MILLIS, PLAYER_CONTROL_FADE_OUT_MILLIS),
}

/** 播放/暂停图标透明度交叉切换时长（规格 §1.4 / §1.11）。 */
private const val PLAY_PAUSE_CROSSFADE_MILLIS = 200

/** 圆键视觉尺寸（规格 §1.2）；命中区另由 48dp 容器吃满。 */
private val ROUND_KEY_VISUAL_SIZE = 34.dp

/** 圆键图标尺寸（规格 §2.2 顶/底栏 20dp）。 */
private val ROUND_KEY_ICON_SIZE = 20.dp

/** 禁用态图标透明度（规格 §1.4 / §2.2：禁用置灰图标白 38%）。 */
private const val DISABLED_ICON_ALPHA = 0.38f

/** 所有圆键/文字键的最小命中共区（规格 §1.2）。 */
private val ROUND_KEY_TOUCH_SIZE = 48.dp

/** 中央播放键直径：内嵌竖屏 56dp / 全屏 72dp（规格 §1.2 / §1.6）。 */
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
 * 控制层显隐淡入淡出容器：按 [kind] 取时长（容器 300/300、控件 200/300，规格 §1.11）；
 * 系统「减少动画」（[LocalReduceMotion]）为真时 0ms 直接切换。
 * 完全隐藏后不保留内容，避免透明控件拦截触摸。
 */
@Composable
internal fun PlayerChromeFade(
    visible: Boolean,
    modifier: Modifier = Modifier,
    kind: PlayerChromeFadeKind = PlayerChromeFadeKind.Control,
    content: @Composable () -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val alpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reduceMotion) {
                0
            } else if (visible) {
                kind.fadeInMillis
            } else {
                kind.fadeOutMillis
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

/** 顶 scrim 高度（规格 §1.2：所有形态 140dp）。 */
private val TOP_SCRIM_HEIGHT = 140.dp

/** 底 scrim 高度：200dp（规格 §1.2 / §1.1）。 */
private val BOTTOM_SCRIM_HEIGHT = 200.dp

/** 顶 scrim 全屏渐变：黑 75% → 55% 处黑 10% → 透明（规格 §1.2）。 */
private val TOP_SCRIM_FULLSCREEN_BRUSH = Brush.verticalGradient(
    0f to Color.Black.copy(alpha = 0.75f),
    0.55f to Color.Black.copy(alpha = 0.10f),
    1f to Color.Transparent,
)

/** 顶 scrim 内嵌竖屏渐变：透明 → 20% 处黑 52% → 透明（中段带，规格 §1.2）。 */
private val TOP_SCRIM_INLINE_BRUSH = Brush.verticalGradient(
    0f to Color.Transparent,
    0.20f to Color.Black.copy(alpha = 0.52f),
    1f to Color.Transparent,
)

/** 底 scrim 渐变：透明 → 48% 处黑 10% → 黑 90%（规格 §1.2）。 */
private val BOTTOM_SCRIM_BRUSH = Brush.verticalGradient(
    0f to Color.Transparent,
    0.48f to Color.Black.copy(alpha = 0.10f),
    1f to Color.Black.copy(alpha = 0.90f),
)

/**
 * 顶/底渐变 scrim（规格 §1.2 / §1.11）：全宽贴屏幕顶/底，不拦截触摸。
 * - 顶 scrim 高 140dp：全屏「黑 75% → 55% 处黑 10% → 透明」；
 *   内嵌竖屏「透明 → 20% 处黑 52% → 透明」中段带；
 * - 底 scrim 高 200dp：「透明 → 48% 处黑 10% → 黑 90%」。
 * 显隐由调用方包 300ms / 300ms 淡入淡出（减少动画 0ms）。
 */
@Composable
internal fun PlayerChromeScrims(
    chromeMode: ChromeMode,
    modifier: Modifier = Modifier,
) {
    val topBrush = if (chromeMode == ChromeMode.InlinePortrait) {
        TOP_SCRIM_INLINE_BRUSH
    } else {
        TOP_SCRIM_FULLSCREEN_BRUSH
    }
    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(TOP_SCRIM_HEIGHT)
                .background(topBrush),
        )
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(BOTTOM_SCRIM_HEIGHT)
                .background(BOTTOM_SCRIM_BRUSH),
        )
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
            // 5dp + 48dp 命中区上下各 7dp 透明留白 = 视觉上 12dp 内边距；底色由渐变 scrim 承担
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
 * 底栏（规格 §1.4）：自绘进度条槽 + 左组 `[上一集][播放/暂停][下一集][时间]` + 倍速 chip +
 * 选集/换源键 + 更多键（仅溢出时）+ 全屏键（永不迁出）。
 *
 * 相邻集键永不迁出、投屏中保留可见；首集 / 末集禁用置灰（保留 48dp 占位与 CD，不隐藏）。
 * 时间文本是按钮行唯一弹性项（`weight(1f)` + 单行省略），窄屏先压缩它，按钮组永不压缩。
 */
@Composable
internal fun PlayerBottomBar(
    state: PlayerUiState,
    seekingPositionMs: Long?,
    bufferedFraction: Float,
    overflow: PlayerOverflow,
    speedMenuOpen: Boolean,
    moreMenuOpen: Boolean,
    onPreviousEpisode: () -> Unit,
    onNextEpisode: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onScrubPreview: (Long?) -> Unit,
    onSeekCommit: (Long) -> Unit,
    onSpeedChipClick: () -> Unit,
    onSpeedMenuDismiss: () -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onMoreClick: () -> Unit,
    onMoreDismiss: () -> Unit,
    onMoreSpeedClick: () -> Unit,
    onMoreEpisodesClick: () -> Unit,
    onMoreCastClick: () -> Unit,
    onMoreSettingsClick: () -> Unit,
    onMoreAdFilterClick: () -> Unit,
    onOpenPanel: () -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = state.durationMs
    val shownPosition = (seekingPositionMs ?: state.positionMs).coerceIn(0L, maxOf(duration, 0L))
    val speedLabel = PlayerLogic.speedLabel(state.speed)
    val speedDescription = stringResource(R.string.player_speed, speedLabel)
    val isFullscreen = state.phase == PlayerPhase.Fullscreen

    Column(
        modifier = modifier
            // 底部 5dp + 按钮行内 7dp 透明留白 = 视觉 12dp；顶部视觉 12dp；底色由渐变 scrim 承担
            .padding(start = 10.dp, end = 10.dp, top = 12.dp, bottom = 5.dp),
    ) {
        // 进度条槽：14dp 命中带，槽内触摸由进度条自己接管（不穿透手势层/不触发 chrome 单击）
        PlayerProgressBar(
            positionMs = state.positionMs,
            durationMs = duration,
            seekingPositionMs = seekingPositionMs,
            bufferedFraction = bufferedFraction,
            onScrubPreview = onScrubPreview,
            onSeekCommit = onSeekCommit,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(7.dp))
        // 按钮行：视觉 34dp + 上下各 7dp 透明留白 = 48dp 命中区，不侵入进度条槽
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ROUND_KEY_TOUCH_SIZE),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左组：`[上一集][播放/暂停][下一集][时间]`
            // 相邻集键永不迁出、投屏中保留；首末集禁用置灰（不隐藏，三键位置恒定）
            PlayerRoundIconButton(
                kind = PlayerIconKind.SkipPrevious,
                contentDescription = stringResource(R.string.player_prev_episode),
                onClick = onPreviousEpisode,
                enabled = state.hasPreviousEpisode,
            )
            // 投屏中不显示底栏播放/暂停键
            if (shouldShowBottomPlayKey(state.castActive)) {
                PlayerPlayPauseButton(
                    isPlaying = state.isPlaying,
                    onClick = onTogglePlayPause,
                )
            }
            PlayerRoundIconButton(
                kind = PlayerIconKind.SkipNext,
                contentDescription = stringResource(R.string.player_next_episode),
                onClick = onNextEpisode,
                enabled = state.hasNextEpisode,
            )
            // 时间文本是按钮行唯一弹性项：窄屏先压缩并省略，按钮组永不压缩、永不消失
            Text(
                text = "${PlayerLogic.formatTime(shownPosition)} / ${PlayerLogic.formatTime(duration)}",
                modifier = Modifier.weight(1f),
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = Color.White,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )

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
                            adFilterEnabled = state.adFilterEnabled,
                            onDismissRequest = onMoreDismiss,
                            onSpeedClick = onMoreSpeedClick,
                            onEpisodesClick = onMoreEpisodesClick,
                            onCastClick = onMoreCastClick,
                            onSettingsClick = onMoreSettingsClick,
                            onAdFilterClick = onMoreAdFilterClick,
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
 *
 * [enabled] = false 时禁用置灰（图标白 38%、`clickable(enabled = false)`、CD 保留、
 * 48dp 占位保留），用于首集「上一集」/ 末集「下一集」。
 */
@Composable
private fun PlayerRoundIconButton(
    kind: PlayerIconKind,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier = modifier
            .size(ROUND_KEY_TOUCH_SIZE)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier.size(ROUND_KEY_VISUAL_SIZE),
            contentAlignment = Alignment.Center,
        ) {
            PlayerIcon(
                kind = kind,
                size = ROUND_KEY_ICON_SIZE,
                tint = if (enabled) Color.White else Color.White.copy(alpha = DISABLED_ICON_ALPHA),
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

/** 进度条槽高（14dp 命中带，规格 §1.2 / §1.4）。 */
private val PROGRESS_SLOT_HEIGHT = 14.dp

/** 进度条轨道高：空闲 3.5dp / scrub 时 5dp（规格 §1.2）。 */
private val PROGRESS_TRACK_IDLE_HEIGHT = 3.5.dp
private val PROGRESS_TRACK_SCRUB_HEIGHT = 5.dp

/** 进度条拇指直径（恒定 14dp，规格 §1.2）。 */
private val PROGRESS_THUMB_SIZE = 14.dp

/** 进度条 scrub 气泡与槽顶的间距（只向上溢出）。 */
private val SCRUB_BUBBLE_GAP = 4.dp

/** 控制层隐藏时贴底 2dp 常驻进度条（规格 §1.5）。 */
private val PERSISTENT_PROGRESS_BAR_HEIGHT = 2.dp

/**
 * 自绘三段进度条（规格 §1.2 / §1.4 / §6.4）：已播 `primary`、缓冲白 42%、未播白 24%；
 * 空闲 3.5dp / scrub 时 5dp；每段最小宽 = 轨道高；14dp 拇指恒定在已播比例处。
 *
 * 14dp 槽自身接管全部触摸（槽内按下不穿透给手势层，也不触发 chrome 单击）：
 * - 点按 → 立即 seek 到点按比例，不出气泡；
 * - 拖动 → scrub：指针捕获继续到轨道外，比例夹在 0..1，预览经 [onScrubPreview] 写
 *   `seekingPositionMs`（时间文本与进度条跟随预览），松手才经 [onSeekCommit] 调一次 seekTo；
 * - `durationMs <= 0` 时不可交互，槽内触摸照常消费但不 seek。
 * 拖动时 [SeekBubble] 贴拇指、夹在轨道内、只向上溢出，松手即消失。
 */
@Composable
internal fun PlayerProgressBar(
    positionMs: Long,
    durationMs: Long,
    seekingPositionMs: Long?,
    bufferedFraction: Float,
    onScrubPreview: (Long?) -> Unit,
    onSeekCommit: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val progressDescription = stringResource(R.string.player_progress_desc)
    val latestDuration by rememberUpdatedState(durationMs)
    val latestPosition by rememberUpdatedState(positionMs)
    val latestOnScrubPreview by rememberUpdatedState(onScrubPreview)
    val latestOnSeekCommit by rememberUpdatedState(onSeekCommit)
    val scrubbing = seekingPositionMs != null
    val safeDuration = durationMs.coerceAtLeast(0L)
    val shownPosition = (seekingPositionMs ?: positionMs).let {
        if (safeDuration > 0L) it.coerceIn(0L, safeDuration) else it.coerceAtLeast(0L)
    }
    val fraction = if (safeDuration > 0L) {
        (shownPosition.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val buffered = if (safeDuration > 0L) {
        bufferedFraction.coerceIn(0f, 1f).coerceAtLeast(fraction)
    } else {
        0f
    }
    val primary = MaterialTheme.colorScheme.primary
    val trackHeight = if (scrubbing) PROGRESS_TRACK_SCRUB_HEIGHT else PROGRESS_TRACK_IDLE_HEIGHT
    var scrubStartPositionMs by remember { mutableStateOf(0L) }

    BoxWithConstraints(
        modifier = modifier
            .height(PROGRESS_SLOT_HEIGHT)
            .semantics {
                contentDescription = progressDescription
                progressBarRangeInfo = ProgressBarRangeInfo(current = fraction, range = 0f..1f)
            }
            .pointerInput(Unit) {
                try {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val trackWidth = size.width.toFloat()
                        val slop = viewConfiguration.touchSlop
                        var total = Offset.Zero
                        var isScrub = false
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val delta = change.positionChange()
                            if (!change.pressed) {
                                val duration = latestDuration
                                if (duration > 0L) {
                                    val endFraction = PlayerGestureLogic.resolveScrubFraction(
                                        change.position.x,
                                        trackWidth,
                                    )
                                    val target = (duration * endFraction.toDouble()).toLong()
                                        .coerceIn(0L, duration)
                                    if (isScrub) latestOnScrubPreview(null)
                                    latestOnSeekCommit(target)
                                } else if (isScrub) {
                                    latestOnScrubPreview(null)
                                }
                                change.consume()
                                break
                            }
                            total += delta
                            change.consume()
                            if (!isScrub && total.getDistance() > slop) {
                                isScrub = true
                                scrubStartPositionMs = latestPosition.coerceAtLeast(0L)
                            }
                            if (isScrub) {
                                val duration = latestDuration
                                if (duration > 0L) {
                                    val f = PlayerGestureLogic.resolveScrubFraction(
                                        change.position.x,
                                        trackWidth,
                                    )
                                    val target = (duration * f.toDouble()).toLong()
                                        .coerceIn(0L, duration)
                                    latestOnScrubPreview(target)
                                }
                            }
                        }
                    }
                } finally {
                    latestOnScrubPreview(null)
                }
            },
    ) {
        val trackWidthPx = constraints.maxWidth.toFloat()
        Canvas(modifier = Modifier.fillMaxSize()) {
            val h = trackHeight.toPx()
            val w = size.width
            val centerY = size.height / 2f
            val radius = h / 2f
            val top = centerY - radius
            val corner = CornerRadius(radius, radius)
            val playedEndX = (fraction * w).coerceIn(0f, w)
            val bufferedEndX = (buffered * w).coerceIn(0f, w)
            // 未播段：白 24%
            drawRoundRect(
                color = Color.White.copy(alpha = 0.24f),
                topLeft = Offset(0f, top),
                size = Size(w, h),
                cornerRadius = corner,
            )
            // 缓冲段：白 42%，最小宽 = 轨道高
            if (bufferedEndX > playedEndX) {
                val bufferedWidth = (bufferedEndX - playedEndX)
                    .coerceAtLeast(h)
                    .coerceAtMost(w - playedEndX)
                if (bufferedWidth > 0f) {
                    drawRoundRect(
                        color = Color.White.copy(alpha = 0.42f),
                        topLeft = Offset(playedEndX, top),
                        size = Size(bufferedWidth, h),
                        cornerRadius = corner,
                    )
                }
            }
            // 已播段：primary，最小宽 = 轨道高
            if (playedEndX > 0f) {
                val playedWidth = playedEndX.coerceAtLeast(h).coerceAtMost(w)
                drawRoundRect(
                    color = primary,
                    topLeft = Offset(0f, top),
                    size = Size(playedWidth, h),
                    cornerRadius = corner,
                )
            }
            // 拇指：14dp 恒定
            val thumbRadius = PROGRESS_THUMB_SIZE.toPx() / 2f
            drawCircle(
                color = Color.White,
                radius = thumbRadius,
                center = Offset(playedEndX, centerY),
            )
        }
        if (safeDuration > 0L && seekingPositionMs != null) {
            val preview = seekingPositionMs.coerceIn(0L, safeDuration)
            val delta = preview - scrubStartPositionMs
            val bubbleFraction = (preview.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
            PlayerScrubSeekBubble(
                targetMs = preview,
                deltaMs = delta,
                modifier = Modifier.layout { measurable, constraints ->
                    val placeable = measurable.measure(
                        constraints.copy(
                            minWidth = 0,
                            minHeight = 0,
                            maxHeight = Constraints.Infinity,
                        ),
                    )
                    val thumbX = bubbleFraction * trackWidthPx
                    val maxX = (trackWidthPx - placeable.width).coerceAtLeast(0f)
                    val x = (thumbX - placeable.width / 2f).coerceIn(0f, maxX).roundToInt()
                    val gapPx = SCRUB_BUBBLE_GAP.roundToPx()
                    layout(placeable.width, placeable.height) {
                        // 只向上溢出，横向夹在轨道内
                        placeable.place(x, -placeable.height - gapPx)
                    }
                },
            )
        }
    }
}

/**
 * 控制层隐藏时的 2dp 常驻进度条（规格 §1.5）：贴底全宽，轨道白 30%、进度 `primary`。
 * 显隐由调用方按 [com.github.shirorikka.takanashi.ui.player.shouldShowPersistentProgressBar] 决定。
 */
@Composable
internal fun PlayerPersistentProgressBar(
    positionMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    val safeDuration = durationMs.coerceAtLeast(0L)
    val fraction = if (safeDuration > 0L) {
        (positionMs.coerceIn(0L, safeDuration).toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val primary = MaterialTheme.colorScheme.primary
    Canvas(
        modifier = modifier.height(PERSISTENT_PROGRESS_BAR_HEIGHT),
    ) {
        drawRect(color = Color.White.copy(alpha = 0.30f), size = size)
        if (fraction > 0f) {
            drawRect(
                color = primary,
                topLeft = Offset.Zero,
                size = Size(size.width * fraction, size.height),
            )
        }
    }
}

/**
 * 中央播放键（规格 §1.6 / §2.2 #10）：
 * - 直径内嵌 56dp / 全屏 72dp；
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

/** 投屏状态 chip：高 28dp、圆角 50、水平内边距 10dp、元素间距 6dp、底 0x99000000（规格 §1.8）。 */
private val CAST_CHIP_HEIGHT = 28.dp
private val CAST_CHIP_SHAPE = RoundedCornerShape(50)
private val CAST_CHIP_BACKGROUND = Color(0x99000000)
private val CAST_CHIP_SPACING = 6.dp
private val CAST_CHIP_HORIZONTAL_PADDING = 10.dp

/** 尾键视觉宽度（规格 §1.8：24dp 圆键，close 16dp）；同时用于 `maxWidth = 屏宽 − 32dp − 尾键宽`。 */
internal val CAST_CHIP_TRAILING_KEY_WIDTH = 24.dp

/** 尾键命中区边长（规格 §1.2 / §1.8：48dp）。 */
private val CAST_CHIP_TRAILING_KEY_TOUCH = 48.dp

/** 投屏状态 chip 停止键图标尺寸（规格 §2.2 #24）。 */
private val CAST_CHIP_STOP_ICON_SIZE = 16.dp

/** 投屏方式徽标形状（规格 §1.8 / §5.6：圆角 50）。 */
private val CAST_MODE_BADGE_SHAPE = RoundedCornerShape(50)

/**
 * 投屏方式徽标（规格 §1.8 / §5.6）：投屏 Sheet 状态行与投屏状态 chip 共用。
 * 圆角 50、水平 6dp / 垂直 2dp、10sp/700 纯文字装饰（无 contentDescription）。
 */
@Composable
internal fun PlayerCastModeBadge(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = MaterialTheme.colorScheme.primaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Text(
        text = text,
        modifier = modifier
            .clip(CAST_MODE_BADGE_SHAPE)
            .background(background)
            .padding(horizontal = 6.dp, vertical = 2.dp),
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        color = contentColor,
        maxLines = 1,
        softWrap = false,
    )
}

/**
 * 投屏状态 chip（规格 §1.8 / §2.2 #24）：顶栏正下方左对齐的单行条。
 * `[6dp 主色点] 正在投屏到 设备名 [直投/中转投屏/重新投屏] [×]`
 * - 高 28dp、圆角 50、水平内边距 10dp、元素间距 6dp、底 `0x99000000`、无描边无 elevation；
 * - 文案 `cast_status` 12sp/500 白单行省略（weight 吃掉剩余空间，尾键不被挤出）；
 * - 方式徽标 10sp/700：`needsRecast` 时文案换 `cast_recast`、底 `primary`/`onPrimary`，
 *   否则 `cast_mode_*` + `primaryContainer`/`onPrimaryContainer`；无 contentDescription；
 * - 尾键 24dp 圆键 `close` 16dp 白、命中区 48dp、CD `cast_stop`（独立点击，不触发整条点击）；
 * - 整条点击默认 `open()`（由调用方映射），`needsRecast` 时直接 `castTo(active.device)`。
 *
 * @param maxWidth 整条最大宽度（`屏宽 − 32dp − 尾键宽`）。
 */
@Composable
internal fun PlayerCastStatusChip(
    active: ActiveCast,
    needsRecast: Boolean,
    maxWidth: Dp,
    onChipClick: () -> Unit,
    onStopClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val badgeBackground = if (needsRecast) primary else MaterialTheme.colorScheme.primaryContainer
    val badgeContent = if (needsRecast) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val badgeText = if (needsRecast) {
        stringResource(R.string.cast_recast)
    } else {
        stringResource(active.mode.labelRes())
    }
    Row(
        modifier = modifier
            .height(CAST_CHIP_HEIGHT)
            .widthIn(max = maxWidth)
            .background(CAST_CHIP_BACKGROUND, CAST_CHIP_SHAPE)
            .clickable(onClick = onChipClick)
            .padding(horizontal = CAST_CHIP_HORIZONTAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(CAST_CHIP_SPACING),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(primary),
        )
        Text(
            text = stringResource(R.string.cast_status, active.device.name),
            modifier = Modifier.weight(1f, fill = false),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        // 方式徽标：纯文字行内装饰，不设 contentDescription（读屏读文字本身）
        PlayerCastModeBadge(
            text = badgeText,
            background = badgeBackground,
            contentColor = badgeContent,
        )
        // 尾键：视觉 24dp，命中区 48dp 居中溢出；不进文案 weight 区
        Box(
            modifier = Modifier.layout { measurable, constraints ->
                val touchPx = CAST_CHIP_TRAILING_KEY_TOUCH.roundToPx()
                val visualPx = CAST_CHIP_TRAILING_KEY_WIDTH.roundToPx()
                val placeable = measurable.measure(Constraints.fixed(touchPx, touchPx))
                layout(visualPx, visualPx) {
                    placeable.place(-(touchPx - visualPx) / 2, -(touchPx - visualPx) / 2)
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(CAST_CHIP_TRAILING_KEY_TOUCH)
                    .clickable(onClick = onStopClick),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier.size(CAST_CHIP_TRAILING_KEY_WIDTH),
                    contentAlignment = Alignment.Center,
                ) {
                    PlayerIcon(
                        kind = PlayerIconKind.Close,
                        size = CAST_CHIP_STOP_ICON_SIZE,
                        tint = Color.White,
                        contentDescription = stringResource(R.string.cast_stop),
                    )
                }
            }
        }
    }
}
