package com.github.shirorikka.takanashi.ui.player

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.roundedfilled.Arrow_back
import com.composables.icons.materialsymbols.roundedfilled.Brightness_6
import com.composables.icons.materialsymbols.roundedfilled.Cast
import com.composables.icons.materialsymbols.roundedfilled.Cast_connected
import com.composables.icons.materialsymbols.roundedfilled.Check
import com.composables.icons.materialsymbols.roundedfilled.Close
import com.composables.icons.materialsymbols.roundedfilled.Error
import com.composables.icons.materialsymbols.roundedfilled.Filter_alt
import com.composables.icons.materialsymbols.roundedfilled.Fullscreen
import com.composables.icons.materialsymbols.roundedfilled.Fullscreen_exit
import com.composables.icons.materialsymbols.roundedfilled.Lock
import com.composables.icons.materialsymbols.roundedfilled.Lock_open
import com.composables.icons.materialsymbols.roundedfilled.More_vert
import com.composables.icons.materialsymbols.roundedfilled.Pause
import com.composables.icons.materialsymbols.roundedfilled.Play_arrow
import com.composables.icons.materialsymbols.roundedfilled.Playlist_play
import com.composables.icons.materialsymbols.roundedfilled.Refresh
import com.composables.icons.materialsymbols.roundedfilled.Replay
import com.composables.icons.materialsymbols.roundedfilled.Settings
import com.composables.icons.materialsymbols.roundedfilled.Skip_next
import com.composables.icons.materialsymbols.roundedfilled.Skip_previous
import com.composables.icons.materialsymbols.roundedfilled.Speed
import com.composables.icons.materialsymbols.roundedfilled.Tv
import com.composables.icons.materialsymbols.roundedfilled.Volume_off
import com.composables.icons.materialsymbols.roundedfilled.Volume_up

/**
 * 播放页图标的**唯一出口**（规格 `docs/specs/player-ui-redesign.md` §2）。
 *
 * 业务文件（`ui/screens/PlayerScreen.kt`、`ui/screens/player/` 下拆分文件等）只允许引用本文件里的
 * [PlayerIconKind]、[PlayerIconSlot]、[PlayerIcon] 与 [PlayerIconDefaults]，
 * **禁止**直接 import `com.composables.icons.materialsymbols.*` 或 `R.drawable.materialsymbols_*`。
 * 这样图标库版本、变体（`-cmp` / `-android`）与尺寸/色调约定都收口在一处。
 *
 * 依赖坐标（`gradle/libs.versions.toml`，锁版本 `2.2.1`）：
 * `com.composables:icons-material-symbols-rounded-filled-cmp:2.2.1`
 * （Material Symbols Rounded · Filled；库 MIT，图标 Apache-2.0）。
 *
 * ## 规格表（25 个矢量名 / 27 个落位）
 *
 * 见 [PlayerIconKind]（25 个矢量名）与 [PlayerIconSlot]（27 个落位：位置 + 默认尺寸 + 是否装饰）。
 * 尺寸约定：顶/底栏 20dp、锁键 15dp、浮层项 18dp、设备行 20dp、覆盖层徽标 26dp、按钮 18dp、
 * 中央播放键 = 0.48 × 直径（[PlayerIconDefaults.CENTRAL_PLAY_GLYPH_RATIO]）。
 * 无障碍约定：纯图标键必须传入非空 `contentDescription`（由调用方 `stringResource(...)`）；
 * 带文字的按钮/行内装饰图标一律传 `null`（[PlayerIconSlot.decorative] 标出这类落位）。
 *
 * ## 平换到 `-android` 变体（只改本文件）
 *
 * 若 `-cmp` 变体与 Compose BOM 冲突、解析失败或 debug 构建明显变慢，退回 Android XML 矢量变体：
 *
 * 1. `gradle/libs.versions.toml` 把 library `icons-material-symbols-rounded-filled-cmp` 的
 *    `name` 改为 `icons-material-symbols-rounded-filled-android`（版本仍 `2.2.1`，可顺手把
 *    alias 改成 `icons-material-symbols-rounded-filled-android`，`app/build.gradle.kts` 同步改引用）。
 * 2. 只改本文件，业务文件零改动：
 *    - 删除 `MaterialSymbols` 与 25 个 `com.composables.icons.materialsymbols.roundedfilled.*` 的 import；
 *    - 把 `PlayerIconKind.imageVector()` 换成按 [PlayerIconKind.drawableName]（即
 *      `materialsymbols_ic_<vector_name>_rounded_filled`，25 个 XML 资源名一一对应）映射到
 *      `R.drawable.*` 的 `when`；
 *    - 把 [PlayerIcon] 里的 `Icon(imageVector = ...)` 换成
 *      `Image(painter = painterResource(resId), contentDescription = ..., modifier = ..., colorFilter = ColorFilter.tint(tint))`。
 */

/** 播放页图标默认值与比例常量。 */
object PlayerIconDefaults {
    /** 顶/底栏等主控制层图标的默认尺寸。 */
    val DEFAULT_SIZE: Dp = 20.dp

    /** 中央播放键字形 = 直径 × 0.48（内嵌 56dp → 26.88dp；全屏 72dp → 34.56dp）。 */
    const val CENTRAL_PLAY_GLYPH_RATIO: Float = 0.48f
}

/**
 * 播放页用到的 25 个 Material Symbols Rounded Filled 矢量名。
 *
 * @param vectorName 规格 §2.2 的矢量名（`MaterialSymbols.RoundedFilled.<Name>` 的去下划线小写形式）。
 */
enum class PlayerIconKind(val vectorName: String) {
    ArrowBack("arrow_back"),
    Cast("cast"),
    CastConnected("cast_connected"),
    Settings("settings"),
    PlayArrow("play_arrow"),
    Pause("pause"),
    PlaylistPlay("playlist_play"),
    SkipPrevious("skip_previous"),
    SkipNext("skip_next"),
    MoreVert("more_vert"),
    Fullscreen("fullscreen"),
    FullscreenExit("fullscreen_exit"),
    LockOpen("lock_open"),
    Lock("lock"),
    Close("close"),
    VolumeUp("volume_up"),
    VolumeOff("volume_off"),
    Brightness6("brightness_6"),
    Speed("speed"),
    Check("check"),
    Tv("tv"),
    Error("error"),
    Refresh("refresh"),
    Replay("replay"),
    FilterAlt("filter_alt"),
    ;

    /**
     * 平换 `-android` 变体时对应的 XML 矢量资源名
     * （`R.drawable.<drawableName>`）。仅作文档与平换对照用，业务不直接引用。
     */
    val drawableName: String
        get() = "materialsymbols_ic_${vectorName}_rounded_filled"
}

/** 播放页图标的 27 个落位（规格 §2.2 表）。 */
enum class PlayerIconSlot(
    /** 落位所在区域。 */
    val area: PlayerIconArea,
    /** 槽位说明（中文，仅作文档/测试标签）。 */
    val label: String,
    /** 该落位的默认矢量（两态槽位的默认/主态）。 */
    val kind: PlayerIconKind,
    /** 两态槽位的另一态矢量（播放/暂停、锁、音量、全屏）；单态槽位为 null。 */
    val alternateKind: PlayerIconKind? = null,
    /** 默认图标尺寸（dp）；0 表示按 0.48 × 直径计算（仅中央播放键）。 */
    val defaultSizeDp: Int,
    /** 是否为带文字按钮/行内装饰图标（按规格 contentDescription 必须为 null）。 */
    val decorative: Boolean,
) {
    TopBarBack(PlayerIconArea.TopBar, "顶栏返回", PlayerIconKind.ArrowBack, defaultSizeDp = 20, decorative = false),
    TopBarCast(PlayerIconArea.TopBar, "顶栏投屏（未投屏）", PlayerIconKind.Cast, defaultSizeDp = 20, decorative = false),
    TopBarCastConnected(
        PlayerIconArea.TopBar, "顶栏投屏（投屏中）", PlayerIconKind.CastConnected, defaultSizeDp = 20, decorative = false,
    ),
    TopBarSettings(PlayerIconArea.TopBar, "顶栏设置", PlayerIconKind.Settings, defaultSizeDp = 20, decorative = false),
    BottomBarPreviousEpisode(
        PlayerIconArea.BottomBarLeft, "底栏上一集（相邻集键）", PlayerIconKind.SkipPrevious,
        defaultSizeDp = 20, decorative = false,
    ),
    BottomBarPlayPause(
        PlayerIconArea.BottomBarLeft, "底栏播放/暂停", PlayerIconKind.PlayArrow, PlayerIconKind.Pause,
        defaultSizeDp = 20, decorative = false,
    ),
    BottomBarNextEpisode(
        PlayerIconArea.BottomBarLeft, "底栏下一集（相邻集键）", PlayerIconKind.SkipNext,
        defaultSizeDp = 20, decorative = false,
    ),
    BottomBarEpisodePanel(
        PlayerIconArea.BottomBarRight, "底栏选集/换源", PlayerIconKind.PlaylistPlay,
        defaultSizeDp = 20, decorative = false,
    ),
    BottomBarMore(PlayerIconArea.BottomBarRight, "底栏更多", PlayerIconKind.MoreVert, defaultSizeDp = 20, decorative = false),
    BottomBarFullscreen(
        PlayerIconArea.BottomBarRight, "底栏全屏/退出全屏", PlayerIconKind.Fullscreen, PlayerIconKind.FullscreenExit,
        defaultSizeDp = 20, decorative = false,
    ),
    SideLock(
        PlayerIconArea.Side, "侧边锁定/解锁", PlayerIconKind.LockOpen, PlayerIconKind.Lock,
        defaultSizeDp = 15, decorative = false,
    ),
    CentralPlay(PlayerIconArea.Center, "中央播放键", PlayerIconKind.PlayArrow, defaultSizeDp = 0, decorative = false),
    PanelClose(PlayerIconArea.Panel, "浮层关闭", PlayerIconKind.Close, defaultSizeDp = 18, decorative = false),
    SettingsVolume(
        PlayerIconArea.SettingsSheet, "设置音量滑杆前缀", PlayerIconKind.VolumeUp, PlayerIconKind.VolumeOff,
        defaultSizeDp = 18, decorative = true,
    ),
    SettingsBrightness(
        PlayerIconArea.SettingsSheet, "设置亮度滑杆前缀", PlayerIconKind.Brightness6,
        defaultSizeDp = 18, decorative = true,
    ),
    MorePopupSpeed(PlayerIconArea.MorePopup, "更多倍速项", PlayerIconKind.Speed, defaultSizeDp = 18, decorative = true),
    MorePopupEpisodes(
        PlayerIconArea.MorePopup, "更多选集项", PlayerIconKind.PlaylistPlay, defaultSizeDp = 18, decorative = true,
    ),
    MorePopupCast(PlayerIconArea.MorePopup, "更多投屏项", PlayerIconKind.Cast, defaultSizeDp = 18, decorative = true),
    MorePopupSettings(
        PlayerIconArea.MorePopup, "更多设置项", PlayerIconKind.Settings, defaultSizeDp = 18, decorative = true,
    ),
    MorePopupAdFilter(
        PlayerIconArea.MorePopup, "更多广告过滤项", PlayerIconKind.FilterAlt, defaultSizeDp = 18, decorative = true,
    ),
    SpeedPopupCheck(PlayerIconArea.SpeedPopup, "倍速选中勾", PlayerIconKind.Check, defaultSizeDp = 18, decorative = true),
    CastSheetDevice(PlayerIconArea.CastSheet, "投屏设备行", PlayerIconKind.Tv, defaultSizeDp = 20, decorative = true),
    OverlayErrorBadge(PlayerIconArea.Overlay, "错误徽标", PlayerIconKind.Error, defaultSizeDp = 26, decorative = true),
    OverlayRetry(PlayerIconArea.Overlay, "重试按钮", PlayerIconKind.Refresh, defaultSizeDp = 18, decorative = true),
    OverlayReplayButton(PlayerIconArea.Overlay, "重播按钮", PlayerIconKind.Replay, defaultSizeDp = 18, decorative = true),
    OverlayEndedBadge(PlayerIconArea.Overlay, "结束徽标", PlayerIconKind.Replay, defaultSizeDp = 26, decorative = true),
    CastChipStop(PlayerIconArea.CastChip, "投屏状态 chip 停止键", PlayerIconKind.Close, defaultSizeDp = 16, decorative = false),
}

/** 图标落位所在区域（对应规格 §2.2 表格的「位置」列）。 */
enum class PlayerIconArea {
    TopBar,
    BottomBarLeft,
    BottomBarRight,
    Side,
    Center,
    Panel,
    SettingsSheet,
    MorePopup,
    SpeedPopup,
    CastSheet,
    Overlay,
    CastChip,
}

/**
 * 播放页图标的唯一绘制入口：集中处理尺寸与色调，业务只传 [PlayerIconKind]。
 *
 * @param kind 矢量名（见 [PlayerIconKind]）。
 * @param modifier 修饰符；尺寸由 [size] 统一驱动（内部 `Modifier.size(size)`），不要在外部再覆盖尺寸。
 * @param size 图标尺寸，默认 [PlayerIconDefaults.DEFAULT_SIZE]（20dp）；按 [PlayerIconSlot.defaultSizeDp] 或
 *   中央键 `直径 × 0.48` 显式传入。
 * @param tint 图标色调；默认跟随 `LocalContentColor`（控制层请传 `Color.White` 或由父级提供白色内容色）。
 * @param contentDescription 无障碍描述：纯图标键必须非空；装饰图标传 null。
 */
@Composable
fun PlayerIcon(
    kind: PlayerIconKind,
    modifier: Modifier = Modifier,
    size: Dp = PlayerIconDefaults.DEFAULT_SIZE,
    tint: Color = LocalContentColor.current,
    contentDescription: String? = null,
) {
    Icon(
        imageVector = kind.imageVector(),
        contentDescription = contentDescription,
        modifier = modifier.size(size),
        tint = tint,
    )
}

/** [PlayerIconKind] → 库内矢量属性；25 个矢量名的唯一编译期核对点（含 5 个先验风险名）。 */
private fun PlayerIconKind.imageVector(): ImageVector = when (this) {
    PlayerIconKind.ArrowBack -> MaterialSymbols.RoundedFilled.Arrow_back
    PlayerIconKind.Cast -> MaterialSymbols.RoundedFilled.Cast
    PlayerIconKind.CastConnected -> MaterialSymbols.RoundedFilled.Cast_connected
    PlayerIconKind.Settings -> MaterialSymbols.RoundedFilled.Settings
    PlayerIconKind.PlayArrow -> MaterialSymbols.RoundedFilled.Play_arrow
    PlayerIconKind.Pause -> MaterialSymbols.RoundedFilled.Pause
    PlayerIconKind.PlaylistPlay -> MaterialSymbols.RoundedFilled.Playlist_play
    PlayerIconKind.SkipPrevious -> MaterialSymbols.RoundedFilled.Skip_previous
    PlayerIconKind.SkipNext -> MaterialSymbols.RoundedFilled.Skip_next
    PlayerIconKind.MoreVert -> MaterialSymbols.RoundedFilled.More_vert
    PlayerIconKind.Fullscreen -> MaterialSymbols.RoundedFilled.Fullscreen
    PlayerIconKind.FullscreenExit -> MaterialSymbols.RoundedFilled.Fullscreen_exit
    PlayerIconKind.LockOpen -> MaterialSymbols.RoundedFilled.Lock_open
    PlayerIconKind.Lock -> MaterialSymbols.RoundedFilled.Lock
    PlayerIconKind.Close -> MaterialSymbols.RoundedFilled.Close
    PlayerIconKind.VolumeUp -> MaterialSymbols.RoundedFilled.Volume_up
    PlayerIconKind.VolumeOff -> MaterialSymbols.RoundedFilled.Volume_off
    PlayerIconKind.Brightness6 -> MaterialSymbols.RoundedFilled.Brightness_6
    PlayerIconKind.Speed -> MaterialSymbols.RoundedFilled.Speed
    PlayerIconKind.Check -> MaterialSymbols.RoundedFilled.Check
    PlayerIconKind.Tv -> MaterialSymbols.RoundedFilled.Tv
    PlayerIconKind.Error -> MaterialSymbols.RoundedFilled.Error
    PlayerIconKind.Refresh -> MaterialSymbols.RoundedFilled.Refresh
    PlayerIconKind.Replay -> MaterialSymbols.RoundedFilled.Replay
    PlayerIconKind.FilterAlt -> MaterialSymbols.RoundedFilled.Filter_alt
}
