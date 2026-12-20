package com.github.shirorikka.takanashi.ui.screens.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.ui.player.PlayerGestureLogic

/**
 * 播放结束覆盖层：本集播完且没有自动切到下一集（已到最后一集或关闭“自动下一集”）时展示。
 * 全屏遮罩吞掉下层点击与手势，只提供“重播”（从头播放本集）与“返回”。
 */
@Composable
internal fun PlaybackEndedOverlay(
    isLastEpisode: Boolean,
    autoNextEpisode: Boolean,
    onReplay: () -> Unit,
    onBack: () -> Unit,
) {
    val hintRes = when {
        isLastEpisode -> R.string.player_ended_last_hint
        !autoNextEpisode -> R.string.player_ended_auto_next_off_hint
        else -> R.string.player_ended_hint
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xCC000000))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 420.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(OVERLAY_PANEL_COLOR)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = stringResource(
                    if (isLastEpisode) R.string.player_ended_last_title
                    else R.string.player_ended_title,
                ),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(hintRes),
                style = MaterialTheme.typography.bodySmall,
                color = Color.LightGray,
                textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onReplay) {
                    Text(stringResource(R.string.player_replay))
                }
                Button(onClick = onBack) {
                    Text(stringResource(R.string.player_back))
                }
            }
        }
    }
}

@Composable
internal fun PlaybackErrorOverlay(
    onRetryAndSwitch: () -> Unit,
    onRetryCurrent: () -> Unit,
    onBack: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xCC000000))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.player_error_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Text(
                text = stringResource(R.string.player_error_hint),
                style = MaterialTheme.typography.bodySmall,
                color = Color.LightGray,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetryAndSwitch) {
                    Text(stringResource(R.string.player_retry_switch_line))
                }
                Button(onClick = onRetryCurrent) { Text(stringResource(R.string.player_retry_current)) }
                Button(onClick = onBack) { Text(stringResource(R.string.player_back)) }
            }
        }
    }
}

@Composable
internal fun AllLinesFailedOverlay(onBack: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xEE000000)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Text(
                text = stringResource(R.string.player_all_lines_failed_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
            )
            Text(
                text = stringResource(R.string.player_all_lines_failed_hint),
                style = MaterialTheme.typography.bodySmall,
                color = Color.LightGray,
                textAlign = TextAlign.Center,
            )
            Button(onClick = onBack) { Text(stringResource(R.string.player_back)) }
        }
    }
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

@Composable
internal fun AdjusterPanel(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    brightness: Float,
    onBrightnessChange: (Float) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.player_volume),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
        )
        Slider(value = volume, onValueChange = onVolumeChange, valueRange = 0f..1f)

        Text(
            text = stringResource(R.string.player_brightness),
            style = MaterialTheme.typography.labelMedium,
            color = Color.White,
        )
        Slider(
            value = brightness.coerceIn(PlayerGestureLogic.MIN_BRIGHTNESS, PlayerGestureLogic.MAX_BRIGHTNESS),
            onValueChange = onBrightnessChange,
            valueRange = PlayerGestureLogic.MIN_BRIGHTNESS..PlayerGestureLogic.MAX_BRIGHTNESS,
        )
    }
}
