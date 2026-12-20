package com.github.shirorikka.takanashi.ui.screens.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.ui.player.PlayerGestureHud
import com.github.shirorikka.takanashi.ui.player.PlayerLogic
import com.github.shirorikka.takanashi.ui.player.PlayerPhase
import com.github.shirorikka.takanashi.ui.player.PlayerUiState
import com.github.shirorikka.takanashi.ui.theme.LocalReduceMotion

/** 控制层淡入时长（规格 §3.8 / §1.11）。 */
internal const val PLAYER_CHROME_FADE_IN_MILLIS = 200

/** 控制层淡出时长（规格 §3.8 / §1.11）。 */
internal const val PLAYER_CHROME_FADE_OUT_MILLIS = 300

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

@Composable
internal fun PlayerTopBar(
    state: PlayerUiState,
    onBack: () -> Unit,
    onCast: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(OVERLAY_BAR_COLOR)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = onBack) { Text(stringResource(R.string.player_back)) }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = state.currentEpisode?.name ?: stringResource(R.string.player_no_episode),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            state.currentLineName?.let { name ->
                Text(
                    text = name,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.LightGray,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        // 没有可播的集就没有可投的内容，不给出无效入口
        if (state.canPlay) {
            Button(onClick = onCast) { Text(stringResource(R.string.cast_title)) }
        }
        TextButton(onClick = onSettings) {
            Text(text = stringResource(R.string.player_settings), color = Color.White)
        }
    }
}

@Composable
internal fun PlayerBottomBar(
    state: PlayerUiState,
    seekingPositionMs: Long?,
    speedMenuOpen: Boolean,
    onTogglePlayPause: () -> Unit,
    onSeekChange: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    onSpeedMenuOpen: () -> Unit,
    onSpeedMenuDismiss: () -> Unit,
    onSpeedSelected: (Float) -> Unit,
    onOpenPanel: () -> Unit,
    onToggleFullscreen: () -> Unit,
    onLock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val duration = state.durationMs
    val shownPosition = (seekingPositionMs ?: state.positionMs).coerceIn(0L, maxOf(duration, 0L))
    val sliderFraction = if (duration > 0L) {
        (shownPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(
        modifier = modifier
            .background(OVERLAY_BAR_COLOR)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(onClick = onTogglePlayPause) {
                Text(
                    stringResource(
                        if (state.isPlaying) R.string.player_pause else R.string.player_play,
                    ),
                )
            }
            Text(
                text = PlayerLogic.formatTime(shownPosition),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
            Slider(
                value = sliderFraction,
                onValueChange = onSeekChange,
                onValueChangeFinished = onSeekFinished,
                enabled = duration > 0L,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = PlayerLogic.formatTime(duration),
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box {
                TextButton(onClick = onSpeedMenuOpen) {
                    Text(
                        text = stringResource(
                            R.string.player_speed,
                            PlayerLogic.speedLabel(state.speed),
                        ),
                        color = Color.White,
                    )
                }
                DropdownMenu(
                    expanded = speedMenuOpen,
                    onDismissRequest = onSpeedMenuDismiss,
                ) {
                    UserData.PLAYER_SPEED_OPTIONS.forEach { option ->
                        DropdownMenuItem(
                            text = { Text(PlayerLogic.speedLabel(option)) },
                            onClick = { onSpeedSelected(option) },
                        )
                    }
                }
            }
            TextButton(onClick = onOpenPanel) {
                Text(text = stringResource(R.string.player_episode_panel), color = Color.White)
            }
            Spacer(modifier = Modifier.weight(1f))
            // 全屏键唯一入口：按相位显示进入 / 退出全屏（配置横屏 ⇔ Fullscreen）
            TextButton(onClick = onToggleFullscreen) {
                Text(
                    text = stringResource(
                        if (state.phase != PlayerPhase.Inline) R.string.player_fullscreen_exit
                        else R.string.player_fullscreen_enter,
                    ),
                    color = Color.White,
                )
            }
            TextButton(onClick = onLock) {
                Text(text = stringResource(R.string.player_lock), color = Color.White)
            }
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

/** 锁定状态下的最小控制层：只保留解锁与必要返回。 */
@Composable
internal fun LockedControls(
    onBack: () -> Unit,
    onUnlock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = onBack) { Text(stringResource(R.string.player_back)) }
        Button(onClick = onUnlock) { Text(stringResource(R.string.player_unlock)) }
    }
}

/** 控制层顶部/底部栏的半透明底色。 */
private val OVERLAY_BAR_COLOR = Color(0xB3000000)

/** 浮层面板（投屏/设置/投屏状态）底色。 */
internal val OVERLAY_PANEL_COLOR = Color(0xF21E1E1E)
