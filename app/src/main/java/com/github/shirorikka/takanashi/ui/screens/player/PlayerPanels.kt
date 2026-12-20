package com.github.shirorikka.takanashi.ui.screens.player

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.github.shirorikka.takanashi.R
import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.ui.cast.ActiveCast
import com.github.shirorikka.takanashi.ui.cast.CastMode
import com.github.shirorikka.takanashi.ui.cast.CastUiState
import com.github.shirorikka.takanashi.ui.player.CastStopHint
import com.github.shirorikka.takanashi.ui.player.PlayerIcon
import com.github.shirorikka.takanashi.ui.player.PlayerIconKind
import com.github.shirorikka.takanashi.ui.player.PlayerLogic
import com.github.shirorikka.takanashi.ui.player.PlayerOverflow
import com.github.shirorikka.takanashi.ui.player.PlayerUiState

/**
 * 播放设置面板：音量/亮度滑杆、“自动下一集”开关与“倍速记忆”。
 * 面板自身可纵向滚动，避免横屏/小屏时内容被裁切；所有改动即时生效并经控制器持久化。
 */
@Composable
internal fun SettingsPanel(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    brightness: Float,
    onBrightnessChange: (Float) -> Unit,
    autoNextEpisode: Boolean,
    onAutoNextChange: (Boolean) -> Unit,
    speed: Float,
    onSpeedChange: (Float) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 420.dp)
            .clip(MaterialTheme.shapes.medium)
            .background(OVERLAY_PANEL_COLOR)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.player_settings_title),
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onClose) {
                Text(text = stringResource(R.string.cast_close), color = Color.White)
            }
        }
        AdjusterPanel(
            volume = volume,
            onVolumeChange = onVolumeChange,
            brightness = brightness,
            onBrightnessChange = onBrightnessChange,
        )

        // 自动下一集：默认开启，关闭后播完只展示结束状态（重播/返回）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.player_auto_next),
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                )
                Text(
                    text = stringResource(R.string.player_auto_next_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.LightGray,
                )
            }
            Switch(
                checked = autoNextEpisode,
                onCheckedChange = onAutoNextChange,
            )
        }

        // 倍速记忆：展示当前倍速，选择即设为默认倍速并在下次进入播放页恢复
        Text(
            text = stringResource(R.string.player_speed_memory),
            style = MaterialTheme.typography.titleSmall,
            color = Color.White,
        )
        Text(
            text = stringResource(
                R.string.player_speed_memory_hint,
                PlayerLogic.speedLabel(speed),
            ),
            style = MaterialTheme.typography.bodySmall,
            color = Color.LightGray,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            UserData.PLAYER_SPEED_OPTIONS.forEach { option ->
                FilterChip(
                    selected = speed == option,
                    onClick = { onSpeedChange(option) },
                    label = { Text(PlayerLogic.speedLabel(option)) },
                )
            }
        }
    }
}

/**
 * 选集/换源底部面板：全屏点击遮罩（点外部或系统返回收起）+ 底部圆角面板。
 *
 * - 线路区：横向滚动的线路胶囊，当前线路主色高亮；空线路不可点；
 * - 选集区：当前线路的分集网格（集名 + 选中态高亮），集过多时网格内部滚动；
 * - 点击线路换线（同名集保持选中，缺失时退回第 0 集，面板保持展开便于继续选集）；
 * - 点击集切换并自动收起面板。
 *
 * 面板本身吞掉点击（背景不穿透到遮罩）；展开期间手势层不挂载、自动隐藏计时暂停。
 */
@Composable
internal fun EpisodeLinePanel(
    state: PlayerUiState,
    onSelectLine: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onClose: () -> Unit,
) {
    val lines = state.lines
    val episodes = state.currentLine?.episodes.orEmpty()
    val configuration = LocalConfiguration.current
    val wideLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE &&
        configuration.screenWidthDp >= 600
    Box(modifier = Modifier.fillMaxSize()) {
        // 遮罩：拦截下层控制层/画面的触摸，点击面板外部收起
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0x99000000))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClose,
                ),
        )
        val panelModifier = if (wideLandscape) {
            Modifier
                .align(Alignment.CenterEnd)
                .width(360.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp))
        } else {
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.8f)
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
        }
        Column(
            modifier = panelModifier
                .background(OVERLAY_PANEL_COLOR)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                )
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.player_panel_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClose) {
                    Text(text = stringResource(R.string.player_panel_close), color = Color.White)
                }
            }

            if (lines.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    lines.forEachIndexed { index, line ->
                        PanelLineChip(
                            name = line.name,
                            selected = index == state.lineIndex,
                            enabled = line.episodes.isNotEmpty(),
                            onClick = { onSelectLine(index) },
                        )
                    }
                }
            }

            if (episodes.isEmpty()) {
                Text(
                    text = stringResource(R.string.player_panel_no_episodes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.LightGray,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(episodes) { index, episode ->
                        PanelEpisodeCell(
                            name = episode.name,
                            selected = index == state.episodeIndex,
                            onClick = { onSelectEpisode(index) },
                        )
                    }
                }
            }
        }
    }
}

/** 面板里的线路胶囊：选中主色高亮；空线路置灰不可点。 */
@Composable
private fun PanelLineChip(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val background = when {
        selected -> MaterialTheme.colorScheme.primary
        enabled -> Color.White.copy(alpha = 0.14f)
        else -> Color.White.copy(alpha = 0.06f)
    }
    val contentColor = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        enabled -> Color.White
        else -> Color.White.copy(alpha = 0.38f)
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = background,
        contentColor = contentColor,
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
        )
    }
}

/** 面板里的分集格：展示集名，当前集主色高亮。 */
@Composable
private fun PanelEpisodeCell(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else Color.White.copy(alpha = 0.12f),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else Color.White,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 投屏面板：投屏方式（直投 / 中转投屏）、发现中 / 未发现设备 / 设备列表。
 * 未发现设备时给明确提示与重试入口，而不是一个空白列表；中转模式明示
 * "手机须留在局域网且保持前台"。文案与流程保持既有行为，外观使用主题化的
 * Material 3 圆角卡片、FilterChip 与按钮。
 */
@Composable
internal fun CastPanel(
    cast: CastUiState,
    onModeSelect: (CastMode) -> Unit,
    onSelect: (CastDevice) -> Unit,
    onRediscover: () -> Unit,
    onClose: () -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(R.string.cast_sheet_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClose) { Text(stringResource(R.string.cast_close)) }
            }

            Text(
                text = stringResource(R.string.cast_mode_title),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CastMode.entries.forEach { mode ->
                    FilterChip(
                        selected = cast.mode == mode,
                        onClick = { onModeSelect(mode) },
                        enabled = !cast.casting,
                        label = { Text(stringResource(mode.labelRes())) },
                    )
                }
            }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    text = stringResource(cast.mode.noteRes()),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }

            when {
                cast.discovering -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                    Text(
                        text = stringResource(R.string.cast_discovering),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                cast.noDevicesFound -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.cast_no_devices_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.cast_no_devices_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(onClick = onRediscover) {
                        Text(stringResource(R.string.cast_retry_discovery))
                    }
                }

                else -> Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    cast.devices.forEach { device ->
                        CastDeviceRow(
                            device = device,
                            casting = cast.castingTo == device,
                            onClick = { onSelect(device) },
                        )
                    }
                }
            }

            when {
                cast.relayUnavailable -> CastMessageBanner(
                    text = stringResource(R.string.cast_relay_unavailable_hint),
                    error = true,
                )

                cast.castFailed -> CastMessageBanner(
                    text = stringResource(R.string.cast_failed_hint),
                    error = true,
                )
            }

            if (cast.castConnected) {
                OutlinedButton(onClick = onStop) { Text(stringResource(R.string.cast_stop)) }
            }
        }
    }
}

/** 投屏面板里的失败/不可用提示条：错误色容器 + 圆角。 */
@Composable
private fun CastMessageBanner(text: String, error: Boolean) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = if (error) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (error) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

private fun CastMode.labelRes(): Int = when (this) {
    CastMode.Direct -> R.string.cast_mode_direct
    CastMode.Relay -> R.string.cast_mode_relay
}

/** 面板里选中该模式时展示的说明/代价提示。 */
private fun CastMode.noteRes(): Int = when (this) {
    CastMode.Direct -> R.string.cast_direct_note
    CastMode.Relay -> R.string.cast_relay_note
}

/** 已投出状态条的标题文案。 */
private fun CastMode.statusRes(): Int = when (this) {
    CastMode.Direct -> R.string.cast_status
    CastMode.Relay -> R.string.cast_relay_status
}

@Composable
private fun CastDeviceRow(
    device: CastDevice,
    casting: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(enabled = !casting, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (casting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (casting) {
                        stringResource(R.string.cast_casting_to, device.name)
                    } else {
                        stringResource(R.string.cast_cast_to, device.name)
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = device.address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * 已投出时的状态条：显示目标设备与直投/中转投屏方式徽标；线路切换后提示
 * 电视上还是旧线路，提供"重新投屏"（推新线路地址）与"停止投屏"。
 * 投屏期间本地已暂停，标题下方给出明确说明。
 */
@Composable
internal fun CastStatusBar(
    active: ActiveCast,
    needsRecast: Boolean,
    onRecast: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = MaterialTheme.shapes.large,
        color = OVERLAY_PANEL_COLOR,
        contentColor = Color.White,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 投屏中指示点：品牌主色
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary),
                )
                Text(
                    text = stringResource(active.mode.statusRes(), active.device.name),
                    style = MaterialTheme.typography.titleSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // 直投 / 中转投屏方式徽标
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Text(
                        text = stringResource(active.mode.labelRes()),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
            Text(
                text = stringResource(R.string.cast_local_paused),
                style = MaterialTheme.typography.bodySmall,
                color = Color.LightGray,
            )
            if (active.mode == CastMode.Relay) {
                Text(
                    text = stringResource(R.string.cast_relay_active_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.LightGray,
                )
            }
            if (needsRecast) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                ) {
                    Text(
                        text = stringResource(R.string.cast_stale_hint),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (needsRecast) {
                    Button(onClick = onRecast) { Text(stringResource(R.string.cast_recast)) }
                }
                FilledTonalButton(onClick = onStop) { Text(stringResource(R.string.cast_stop)) }
            }
        }
    }
}

/** 停止投屏后的提示胶囊：恢复播放 / 保持暂停并提示可继续播放。 */
@Composable
internal fun CastStopHintPill(
    hint: CastStopHint,
    modifier: Modifier = Modifier,
) {
    val textRes = when (hint) {
        CastStopHint.Resumed -> R.string.cast_stopped_resumed
        CastStopHint.CanResume -> R.string.cast_stopped_can_resume
        CastStopHint.None -> return
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(24.dp),
        color = OVERLAY_PANEL_COLOR,
        contentColor = Color.White,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Text(
            text = stringResource(textRes),
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
        )
    }
}

// ---- 锚定 Popup（规格 §5.3 / §5.4） ----

private const val POPUP_VIEWPORT_MARGIN_DP = 4
private const val POPUP_ANCHOR_GAP_DP = 4
private const val POPUP_ROW_HEIGHT_DP = 44
private const val POPUP_MIN_WIDTH_DP = 132
private const val POPUP_MAX_WIDTH_DP = 280

private val POPUP_SHAPE = RoundedCornerShape(20.dp)
private val POPUP_ITEM_SHAPE = RoundedCornerShape(12.dp)

/**
 * 锚定 Popup 几何（规格 §5.3 / §5.4）：
 * 锚点上方右对齐；上方空间不足翻到下方；四周 4dp 视口边距且始终夹在视口内。
 * 宽 132..280dp 由内容侧 `widthIn` 约束。
 */
private class PlayerAnchoredPopupPositionProvider(
    private val density: Density,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val margin = with(density) { POPUP_VIEWPORT_MARGIN_DP.dp.roundToPx() }
        val gap = with(density) { POPUP_ANCHOR_GAP_DP.dp.roundToPx() }
        val maxX = (windowSize.width - margin - popupContentSize.width).coerceAtLeast(margin)
        val x = (anchorBounds.right - popupContentSize.width).coerceIn(margin, maxX)
        val above = anchorBounds.top - popupContentSize.height - gap
        val y = if (above >= margin) above else anchorBounds.bottom + gap
        val maxY = (windowSize.height - margin - popupContentSize.height).coerceAtLeast(margin)
        return IntOffset(x, y.coerceIn(margin, maxY))
    }
}

/**
 * 倍速 Popup（规格 §5.3）：无标题、7 档全留（[UserData.PLAYER_SPEED_OPTIONS] 原序）；
 * 项高 44dp、水平 padding 12dp、左文字 speedLabel 13sp，仅选中行右侧 18dp 勾（装饰 CD null）；
 * 选中行 `primaryContainer` 底 + `onPrimaryContainer` 字 + `selected` 语义；点击即生效并关闭。
 */
@Composable
internal fun PlayerSpeedPopup(
    currentSpeed: Float,
    onSelect: (Float) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val density = LocalDensity.current
    val positionProvider = remember(density) { PlayerAnchoredPopupPositionProvider(density) }
    val normalizedCurrent = PlayerLogic.normalizeSpeed(currentSpeed)
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = POPUP_SHAPE,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = POPUP_MIN_WIDTH_DP.dp, max = POPUP_MAX_WIDTH_DP.dp)
                    .width(IntrinsicSize.Max)
                    .padding(8.dp),
            ) {
                UserData.PLAYER_SPEED_OPTIONS.forEach { option ->
                    SpeedPopupRow(
                        label = PlayerLogic.speedLabel(option),
                        isSelected = PlayerLogic.normalizeSpeed(option) == normalizedCurrent,
                        onClick = { onSelect(option) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SpeedPopupRow(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val contentColor = if (isSelected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(POPUP_ROW_HEIGHT_DP.dp)
            .clip(POPUP_ITEM_SHAPE)
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isSelected) {
            Spacer(modifier = Modifier.width(8.dp))
            PlayerIcon(
                kind = PlayerIconKind.Check,
                size = 18.dp,
                tint = contentColor,
                contentDescription = null,
            )
        }
    }
}

/**
 * 「更多」Popup（规格 §5.4）：与倍速 Popup 同一几何；固定行序
 * 倍速（`倍速 1X`）→ 选集/换源 → 投屏 → 设置，只列实际迁入项；
 * 行 = 18dp 装饰图标（CD null）+ 文字 13sp + 可选选中勾；点击关闭并执行对应入口。
 */
@Composable
internal fun PlayerMorePopup(
    overflow: PlayerOverflow,
    speedLabel: String,
    onDismissRequest: () -> Unit,
    onSpeedClick: () -> Unit,
    onEpisodesClick: () -> Unit,
    onCastClick: () -> Unit,
    onSettingsClick: () -> Unit,
) {
    val density = LocalDensity.current
    val positionProvider = remember(density) { PlayerAnchoredPopupPositionProvider(density) }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = true),
    ) {
        Surface(
            shape = POPUP_SHAPE,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(min = POPUP_MIN_WIDTH_DP.dp, max = POPUP_MAX_WIDTH_DP.dp)
                    .width(IntrinsicSize.Max)
                    .padding(8.dp),
            ) {
                if (overflow.speedInMore) {
                    MorePopupRow(
                        kind = PlayerIconKind.Speed,
                        label = stringResource(R.string.player_speed, speedLabel),
                        onClick = onSpeedClick,
                    )
                }
                if (overflow.episodesInMore) {
                    MorePopupRow(
                        kind = PlayerIconKind.PlaylistPlay,
                        label = stringResource(R.string.player_episode_panel),
                        onClick = onEpisodesClick,
                    )
                }
                if (overflow.castInMore) {
                    MorePopupRow(
                        kind = PlayerIconKind.Cast,
                        label = stringResource(R.string.cast_title),
                        onClick = onCastClick,
                    )
                }
                if (overflow.settingsInMore) {
                    MorePopupRow(
                        kind = PlayerIconKind.Settings,
                        label = stringResource(R.string.player_settings_title),
                        onClick = onSettingsClick,
                    )
                }
            }
        }
    }
}

@Composable
private fun MorePopupRow(
    kind: PlayerIconKind,
    label: String,
    isSelected: Boolean = false,
    onClick: () -> Unit,
) {
    val contentColor = if (isSelected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(POPUP_ROW_HEIGHT_DP.dp)
            .clip(POPUP_ITEM_SHAPE)
            .background(if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .semantics { selected = isSelected }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PlayerIcon(
            kind = kind,
            size = 18.dp,
            tint = if (isSelected) contentColor else MaterialTheme.colorScheme.onSurfaceVariant,
            contentDescription = null,
        )
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            fontSize = 13.sp,
            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (isSelected) {
            PlayerIcon(
                kind = PlayerIconKind.Check,
                size = 18.dp,
                tint = contentColor,
                contentDescription = null,
            )
        }
    }
}
