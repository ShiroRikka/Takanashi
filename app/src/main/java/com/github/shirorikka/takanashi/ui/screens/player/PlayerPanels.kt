package com.github.shirorikka.takanashi.ui.screens.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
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
import com.github.shirorikka.takanashi.ui.player.PlayerGestureLogic
import com.github.shirorikka.takanashi.ui.player.PlayerIcon
import com.github.shirorikka.takanashi.ui.player.PlayerIconKind
import com.github.shirorikka.takanashi.ui.player.PlayerLogic
import com.github.shirorikka.takanashi.ui.player.PlayerOverflow
import com.github.shirorikka.takanashi.ui.player.PlayerUiState
import com.github.shirorikka.takanashi.ui.player.resolvePanelMaxHeightDp
import com.github.shirorikka.takanashi.ui.player.resolvePanelWidthDp
import com.github.shirorikka.takanashi.ui.theme.LocalReduceMotion
import com.github.shirorikka.takanashi.ui.theme.TakanashiTokens
import kotlin.math.roundToInt

// ---- 统一浮层外壳（规格 §5.1） ----

private val PANEL_CORNER = 28.dp
private val PANEL_SCRIM_COLOR = Color(0x99000000)
private val PANEL_TITLE_ROW_HEIGHT = 44.dp
private val PANEL_CLOSE_BUTTON_SIZE = 34.dp
private val PANEL_CLOSE_ICON_SIZE = 18.dp
private val PANEL_DRAG_HANDLE_WIDTH = 32.dp
private val PANEL_DRAG_HANDLE_HEIGHT = 4.dp

/**
 * 设置 / 选集换源 / 投屏三件套共用的浮层外壳（规格 §5.1，自建，不用 M3 `ModalBottomSheet`）：
 * - 竖屏：底部 Sheet，顶圆角 28dp、拖把 32×4dp、高 ≤ `resolvePanelMaxHeightDp`、宽 ≤ 400dp，
 *   全屏 `0x99000000` 遮罩可点关闭，内容超出内部滚动；
 * - 横屏全屏（[sidebar]）：右侧栏，宽 `min(屏宽/2, 360dp)`、左圆角 28dp、满高、不遮罩，
 *   点画面区域关闭；
 * - 标题行 44dp：标题 15sp/600 + 右侧 34dp 圆键（18dp `close`，CD 由调用方传入）；
 * - 表面 `surfaceContainerHigh`、elevation 0、内边距 16dp；进出 250ms / 200ms，减少动画 0ms。
 *
 * 本组件必须常驻组合（`visible` 变化只驱动动画），关闭动画播放完毕且不可见后不再渲染任何内容，
 * 避免透明层拦截触摸；非可见期间不构建内容体。
 */
@Composable
internal fun PlayerPanelScaffold(
    visible: Boolean,
    title: String,
    closeContentDescription: String,
    sidebar: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceMotion = LocalReduceMotion.current
    val progress by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(
            durationMillis = when {
                reduceMotion -> 0
                visible -> TakanashiTokens.PANEL_OPEN_DURATION_MS
                else -> TakanashiTokens.PANEL_CLOSE_DURATION_MS
            },
        ),
        label = "PlayerPanelScaffold",
    )
    if (!visible && progress == 0f) return
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenWidthDp = maxWidth.value.roundToInt()
        val availableHeightDp = maxHeight.value.roundToInt()
        val panelWidthDp = resolvePanelWidthDp(screenWidthDp, sidebar)
        val panelMaxHeightDp = resolvePanelMaxHeightDp(availableHeightDp)
        if (sidebar) {
            // 右侧栏不遮罩：透明全屏点击区只负责点画面关闭
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
            )
        } else {
            // 竖屏底部 Sheet：全屏深色遮罩，点遮罩关闭
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(PANEL_SCRIM_COLOR.copy(alpha = PANEL_SCRIM_COLOR.alpha * progress))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onClose,
                    ),
            )
        }
        val shape = if (sidebar) {
            RoundedCornerShape(topStart = PANEL_CORNER, bottomStart = PANEL_CORNER)
        } else {
            RoundedCornerShape(topStart = PANEL_CORNER, topEnd = PANEL_CORNER)
        }
        val surfaceModifier = if (sidebar) {
            Modifier
                .align(Alignment.CenterEnd)
                .width(panelWidthDp.dp)
                .fillMaxHeight()
        } else {
            Modifier
                .align(Alignment.BottomCenter)
                .width(panelWidthDp.dp)
                .heightIn(max = panelMaxHeightDp.dp)
        }
        Surface(
            modifier = surfaceModifier.graphicsLayer {
                alpha = progress
                if (sidebar) {
                    translationX = panelWidthDp.dp.toPx() * (1f - progress)
                } else {
                    translationY = panelMaxHeightDp.dp.toPx() * (1f - progress)
                }
            },
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (sidebar) Modifier.fillMaxHeight() else Modifier)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
            ) {
                if (sidebar) {
                    Spacer(modifier = Modifier.height(12.dp))
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, bottom = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(
                                    width = PANEL_DRAG_HANDLE_WIDTH,
                                    height = PANEL_DRAG_HANDLE_HEIGHT,
                                )
                                .clip(RoundedCornerShape(50))
                                .background(
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                                ),
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(PANEL_TITLE_ROW_HEIGHT),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(
                        modifier = Modifier
                            .size(PANEL_CLOSE_BUTTON_SIZE)
                            .clip(CircleShape)
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        PlayerIcon(
                            kind = PlayerIconKind.Close,
                            size = PANEL_CLOSE_ICON_SIZE,
                            tint = MaterialTheme.colorScheme.onSurface,
                            contentDescription = closeContentDescription,
                        )
                    }
                }
                content()
            }
        }
    }
}

/**
 * 播放设置面板（规格 §5.2）：音量滑杆、亮度滑杆、自动下一集三行，顺序固定、间距 12dp；
 * 无倍速记忆区块。滑杆为 M3 原生 `Slider`，音量/亮度真源在 `PlayerUiState`（与手势 HUD 共用）。
 */
@Composable
internal fun PlayerSettingsPanel(
    visible: Boolean,
    sidebar: Boolean,
    volume: Float,
    brightness: Float,
    autoNextEpisode: Boolean,
    onVolumeChange: (Float) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onAutoNextChange: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    PlayerPanelScaffold(
        visible = visible,
        title = stringResource(R.string.player_settings_title),
        closeContentDescription = stringResource(R.string.player_panel_close),
        sidebar = sidebar,
        onClose = onClose,
    ) {
        SettingsPanelContent(
            volume = volume,
            brightness = brightness,
            autoNextEpisode = autoNextEpisode,
            onVolumeChange = onVolumeChange,
            onBrightnessChange = onBrightnessChange,
            onAutoNextChange = onAutoNextChange,
        )
    }
}

@Composable
private fun SettingsPanelContent(
    volume: Float,
    brightness: Float,
    autoNextEpisode: Boolean,
    onVolumeChange: (Float) -> Unit,
    onBrightnessChange: (Float) -> Unit,
    onAutoNextChange: (Boolean) -> Unit,
) {
    val volumeDescription = stringResource(R.string.player_volume)
    val brightnessDescription = stringResource(R.string.player_brightness)
    val minBrightness = PlayerGestureLogic.MIN_BRIGHTNESS
    val maxBrightness = PlayerGestureLogic.MAX_BRIGHTNESS
    val iconTint = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 音量：0..1，满音量时图标为 volume_up，静音为 volume_off（装饰图标 CD null）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlayerIcon(
                kind = if (volume <= 0f) PlayerIconKind.VolumeOff else PlayerIconKind.VolumeUp,
                size = 18.dp,
                tint = iconTint,
                contentDescription = null,
            )
            Slider(
                value = volume.coerceIn(0f, 1f),
                onValueChange = onVolumeChange,
                valueRange = 0f..1f,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = volumeDescription },
            )
        }
        // 亮度：MIN_BRIGHTNESS..1；显示值为生效亮度（未手动调过时跟随系统）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlayerIcon(
                kind = PlayerIconKind.Brightness6,
                size = 18.dp,
                tint = iconTint,
                contentDescription = null,
            )
            Slider(
                value = brightness.coerceIn(minBrightness, maxBrightness),
                onValueChange = onBrightnessChange,
                valueRange = minBrightness..maxBrightness,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = brightnessDescription },
            )
        }
        // 自动下一集：两行文字 + Switch；切换立即经控制器落盘
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.player_auto_next),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.player_auto_next_hint),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = autoNextEpisode,
                onCheckedChange = onAutoNextChange,
            )
        }
    }
}

/**
 * 选集/换源面板（规格 §5.5）：线路胶囊行（横向滚动，仅空线路禁用）+ 4 列分集格
 * （格高 44dp、圆角 14dp、无角标）；打开时无动画滚到当前集所在行（不居中）。
 * 换线保持同名集、找不到退回第 0 集；换集/换线一律从头播；点击集切换并收起面板。
 */
@Composable
internal fun PlayerEpisodePanel(
    visible: Boolean,
    sidebar: Boolean,
    state: PlayerUiState,
    onSelectLine: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onClose: () -> Unit,
) {
    PlayerPanelScaffold(
        visible = visible,
        title = stringResource(R.string.player_panel_title),
        closeContentDescription = stringResource(R.string.player_panel_close),
        sidebar = sidebar,
        onClose = onClose,
    ) {
        EpisodePanelContent(
            state = state,
            scrollToCurrentOnOpen = visible,
            onSelectLine = onSelectLine,
            onSelectEpisode = onSelectEpisode,
        )
    }
}

@Composable
private fun EpisodePanelContent(
    state: PlayerUiState,
    scrollToCurrentOnOpen: Boolean,
    onSelectLine: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
) {
    val lines = state.lines
    val episodes = state.currentLine?.episodes.orEmpty()
    val gridState = rememberLazyGridState()
    // 打开面板时无动画滚到当前集所在行（不居中）；仅"打开"触发，换线不打断当前滚动位置
    LaunchedEffect(scrollToCurrentOnOpen) {
        if (!scrollToCurrentOnOpen || episodes.isEmpty()) return@LaunchedEffect
        val target = (state.episodeIndex ?: 0).coerceIn(0, episodes.size - 1)
        gridState.scrollToItem(target / EPISODE_GRID_COLUMNS)
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(EPISODE_GRID_COLUMNS),
                state = gridState,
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

/** 分集格列数（规格 §5.5：4 列）。 */
private const val EPISODE_GRID_COLUMNS = 4

/** 面板里的线路胶囊：选中主色高亮加粗；其余 12% 底；仅空线路禁用。 */
@Composable
private fun PanelLineChip(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val background = when {
        selected -> MaterialTheme.colorScheme.primary
        enabled -> onSurface.copy(alpha = 0.12f)
        else -> onSurface.copy(alpha = 0.06f)
    }
    val contentColor = when {
        selected -> MaterialTheme.colorScheme.onPrimary
        enabled -> onSurface
        else -> onSurface.copy(alpha = 0.38f)
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = background,
        contentColor = contentColor,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(enabled = enabled, onClick = onClick),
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

/** 面板里的分集格：44dp 高、14dp 圆角、选中主色加粗，不加任何角标。 */
@Composable
private fun PanelEpisodeCell(
    name: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else onSurface.copy(alpha = 0.12f),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = name,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else onSurface,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 投屏 Sheet（规格 §5.6）：单层，不分「设备列表 / 投屏中」两级；标题始终 `cast_sheet_title`，
 * 关闭键 CD `cast_close`。
 * - 投屏中：顶部状态行（`cast_status` + 方式徽标）、底部动作区（`cast_recast` 仅
 *   `needsRecast` 时出现 + `cast_stop`），设备列表照常可点换目标；不再展示 `cast_stale_hint`；
 * - 未投屏：方式胶囊行 + 方式说明 + 设备列表（搜索中 / 无设备可重试 / 失败提示）。
 */
@Composable
internal fun PlayerCastSheet(
    visible: Boolean,
    sidebar: Boolean,
    cast: CastUiState,
    onModeSelect: (CastMode) -> Unit,
    onSelectDevice: (CastDevice) -> Unit,
    onRediscover: () -> Unit,
    onRecast: () -> Unit,
    onStop: () -> Unit,
    onClose: () -> Unit,
) {
    PlayerPanelScaffold(
        visible = visible,
        title = stringResource(R.string.cast_sheet_title),
        closeContentDescription = stringResource(R.string.cast_close),
        sidebar = sidebar,
        onClose = onClose,
    ) {
        CastSheetContent(
            cast = cast,
            onModeSelect = onModeSelect,
            onSelectDevice = onSelectDevice,
            onRediscover = onRediscover,
            onRecast = onRecast,
            onStop = onStop,
        )
    }
}

@Composable
private fun CastSheetContent(
    cast: CastUiState,
    onModeSelect: (CastMode) -> Unit,
    onSelectDevice: (CastDevice) -> Unit,
    onRediscover: () -> Unit,
    onRecast: () -> Unit,
    onStop: () -> Unit,
) {
    val active = cast.active
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (active != null) {
            // 投屏中：状态行（cast_status + 方式徽标）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.cast_status, active.device.name),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                CastModeBadge(mode = active.mode)
            }
        }

        // 中转投屏进行中（已投出或正在建立）：提示手机须留在局域网且保持前台
        if (active?.mode == CastMode.Relay ||
            (active == null && cast.casting && cast.mode == CastMode.Relay)
        ) {
            Text(
                text = stringResource(R.string.cast_relay_active_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (active == null) {
            // 未投屏：方式胶囊行 + 方式说明
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
            }
            Surface(
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
            ) {
                Text(
                    text = stringResource(cast.mode.noteRes()),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                )
            }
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
                        onClick = { onSelectDevice(device) },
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

        // 投屏中底部动作区：重新投屏（仅线路变更后需要）+ 停止投屏
        if (active != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (cast.needsRecast) {
                    Button(onClick = onRecast) {
                        Text(stringResource(R.string.cast_recast))
                    }
                }
                FilledTonalButton(onClick = onStop) {
                    Text(stringResource(R.string.cast_stop))
                }
            }
        }
    }
}

/** 投屏方式徽标（规格 §1.8 / §5.6）：圆角 50、内边距 6×2dp、10sp/700。 */
@Composable
private fun CastModeBadge(mode: CastMode) {
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Text(
            text = stringResource(mode.labelRes()),
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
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

/** 投屏设备行：`tv` 20dp 装饰图标（CD null）+ 名称 + IP；正在投出该设备时尾部转圈。 */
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
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PlayerIcon(
                kind = PlayerIconKind.Tv,
                size = 20.dp,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                contentDescription = null,
            )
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
            if (casting) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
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
