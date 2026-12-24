package com.github.shirorikka.takanashi.ui.cast

import com.github.shirorikka.takanashi.data.cast.CastDevice

/**
 * **投屏** 方式（见 GLOSSARY.md / ADR-0002）：
 * - [Direct]：**直投**，电视直接从播放源拉流，手机投出后可离开局域网；
 * - [Relay]：**中转投屏**，手机仅转发播放流绕过防盗链，必须留在局域网内。
 */
enum class CastMode {
    Direct,
    Relay,
}

/**
 * 已投出的 **投屏**：目标设备与推给它的地址。两者总是同生同灭（投出时一起
 * 确定，停止投屏时一起清空），所以捆成一个类型，而不是在状态里放两个可空字段。
 *
 * @param url 实际推给电视的地址：直投是播放源原地址，中转投屏是手机本机代理地址。
 * @param mode 投出时使用的投屏方式；决定状态条是否显示"手机须留在局域网"提示。
 * @param sourceUrl 推给电视时对应的媒体原地址。中转模式下 [url] 是代理地址、
 *   与原地址不等，判断"换线路后电视上仍是旧线路"必须比对原地址。
 */
data class ActiveCast(
    val device: CastDevice,
    val url: String,
    val mode: CastMode = CastMode.Direct,
    val sourceUrl: String = url,
)

/**
 * 投屏方式说明区要展示的文案（由 UI 映射到字符串资源）：未选方式时提示先选择；
 * [Direct] 在开启广告过滤时追加「直投不经过手机，不应用广告过滤」的附注；
 * [Relay] 不受广告过滤开关影响。
 */
sealed interface CastModeNote {
    /** 尚未选择投屏方式：说明区提示先选择投屏方式，而不是任一种方式的说明。 */
    data object Unselected : CastModeNote

    /** 直投说明；[showNoFilterNote] 为 true 时追加广告过滤附注。 */
    data class Direct(val showNoFilterNote: Boolean) : CastModeNote

    /** 中转投屏说明。 */
    data object Relay : CastModeNote
}

/**
 * 播放页投屏状态（纯数据，可在 JVM 上测）。
 *
 * @param sheetVisible 投屏面板是否展开（设备选择列表）。
 * @param discovering 正在搜索局域网内的投屏设备。
 * @param devices 已发现的投屏设备，按设备名稳定排序。
 * @param noDevicesFound 搜索已完成但一台设备都没发现——UI 显示明确提示而非空白。
 * @param mode 用户在投屏入口选择的投屏方式；不默认选中，选择在本次会话内保留。
 * @param casting 正在把地址推给某台设备。
 * @param castingTo 正在投屏的目标设备；仅在 [casting] 期间有值。
 * @param castFailed 设备拒绝投屏或请求失败；面板保留供用户改选设备。
 * @param relayUnavailable 中转代理无法启动（未连局域网、前台服务不可用等）；
 *   面板保留并提示检查同一 Wi-Fi。
 * @param mediaUrl 当前集的可播地址；null 表示没有可投的内容。
 * @param title 电视上显示的媒体名（集名 + 线路名）。
 * @param active 当前正在投屏的设备与地址；null 表示未投屏。
 * @param modeUnselectedHint 未选择投屏方式就点了设备：提示先选择投屏方式。
 */
data class CastUiState(
    val sheetVisible: Boolean = false,
    val discovering: Boolean = false,
    val devices: List<CastDevice> = emptyList(),
    val noDevicesFound: Boolean = false,
    val mode: CastMode? = null,
    val casting: Boolean = false,
    val castingTo: CastDevice? = null,
    val castFailed: Boolean = false,
    val relayUnavailable: Boolean = false,
    val mediaUrl: String? = null,
    val title: String? = null,
    val active: ActiveCast? = null,
    val modeUnselectedHint: Boolean = false,
) {
    /** 有可投的地址（已选集）才能发起投屏。 */
    val canCast: Boolean get() = mediaUrl != null

    /** 已投出。 */
    val castConnected: Boolean get() = active != null

    /** 播放页该显示投屏 UI（设备面板或已投出状态条）。 */
    val visible: Boolean get() = sheetVisible || castConnected

    /**
     * 线路/集已切换但还没重新投屏：电视上放的是旧线路的地址。
     * 见 GLOSSARY.md「直投」「中转投屏」——重新投屏的是新线路地址。
     */
    val needsRecast: Boolean get() = active != null && mediaUrl != null && mediaUrl != active.sourceUrl
}

/**
 * 投屏状态机：把"打开面板""发现设备""选择设备""切换投屏方式""切换线路"
 * 翻译成 [CastUiState]。
 *
 * 纯函数、无 Android 依赖——DLNA 收发（[com.github.shirorikka.takanashi.data.cast.DlnaCastApi]）
 * 与中转代理（[com.github.shirorikka.takanashi.data.cast.RelayProxy]）只负责把结果喂给这里，
 * 并观察状态变化驱动面板。
 */
object CastLogic {

    /** 用户点开投屏入口：展开面板；有可投地址时立即开始发现设备。 */
    fun open(state: CastUiState): CastUiState = state.copy(
        sheetVisible = true,
        discovering = state.canCast,
        devices = emptyList(),
        noDevicesFound = false,
        casting = false,
        castingTo = null,
        castFailed = false,
        relayUnavailable = false,
        modeUnselectedHint = false,
    )

    /**
     * 用户切换投屏方式：只影响下一次投屏，不动已投出的状态。
     * 投屏请求进行中时忽略，避免面板显示方式与实际推出去的不一致。
     */
    fun selectMode(state: CastUiState, mode: CastMode): CastUiState {
        if (state.casting) return state
        return state.copy(
            mode = mode,
            castFailed = false,
            relayUnavailable = false,
            modeUnselectedHint = false,
        )
    }

    /**
     * 未选择投屏方式就点了设备：不发起投屏，只提示先选择投屏方式。
     * 复用面板内提示位，清掉上一次的失败/不可用提示。
     */
    fun modeUnselected(state: CastUiState): CastUiState = state.copy(
        modeUnselectedHint = true,
        castFailed = false,
        relayUnavailable = false,
    )

    /**
     * 投屏 Sheet 方式说明区要展示哪种文案：未选方式时提示先选择；
     * 直投且开启广告过滤时追加「直投不经过手机，不应用广告过滤」的附注；
     * 中转投屏不受广告过滤影响。
     */
    fun modeNote(mode: CastMode?, adFilterEnabled: Boolean): CastModeNote = when (mode) {
        null -> CastModeNote.Unselected
        CastMode.Direct -> CastModeNote.Direct(showNoFilterNote = adFilterEnabled)
        CastMode.Relay -> CastModeNote.Relay
    }

    /**
     * 发现窗口内设备列表累积更新：更新 [CastUiState.devices]（按设备名排序），
     * 保持"发现中"——是否"未发现设备"要等窗口结束由 [discovered] 判定。
     * 设备准入由协议层按 AVTransport 服务负责，这里不再按设备类型过滤。
     */
    fun discoveryUpdated(state: CastUiState, devices: List<CastDevice>): CastUiState =
        state.copy(
            devices = devices.sortedWith(DEVICE_ORDER),
            noDevicesFound = false,
        )

    /**
     * 发现窗口结束：停止"发现中"，列表按设备名稳定排序；一台设备都没有时
     * 才置 [CastUiState.noDevicesFound]，提示用户检查局域网。
     */
    fun discovered(state: CastUiState, devices: List<CastDevice>): CastUiState {
        val ordered = devices.sortedWith(DEVICE_ORDER)
        return state.copy(
            discovering = false,
            devices = ordered,
            noDevicesFound = ordered.isEmpty(),
        )
    }

    /** 用户点了某台设备：进入投屏中，记下目标设备供 UI 展示。 */
    fun castStarted(state: CastUiState, device: CastDevice): CastUiState = state.copy(
        casting = true,
        castingTo = device,
        castFailed = false,
        relayUnavailable = false,
    )

    /**
     * 设备接受投屏：面板收起，记住设备、**实际推送的** [url] 与投屏方式。
     *
     * 不能读 [CastUiState.mediaUrl]：投屏请求期间用户可能已切换线路，那时
     * mediaUrl 已是新线路，记下来会让"已投屏"骗过 needsRecast。
     *
     * @param url 推给电视的地址（中转模式下是代理地址）。
     * @param sourceUrl 与 [url] 对应的媒体原地址；默认同 [url]（直投）。
     *   中转模式下必须显式传原地址，否则"换线路后旧代理地址"会被误判为仍在播放当前集。
     */
    fun castSucceeded(
        state: CastUiState,
        device: CastDevice,
        url: String,
        mode: CastMode = CastMode.Direct,
        sourceUrl: String = url,
    ): CastUiState = state.copy(
        casting = false,
        castingTo = null,
        sheetVisible = false,
        castFailed = false,
        relayUnavailable = false,
        active = ActiveCast(
            device = device,
            url = url,
            mode = mode,
            sourceUrl = sourceUrl,
        ),
    )

    /** 设备拒绝或请求失败：保留面板并提示，不假装投出成功。 */
    fun castFailed(state: CastUiState): CastUiState = state.copy(
        casting = false,
        castingTo = null,
        sheetVisible = true,
        castFailed = true,
        relayUnavailable = false,
    )

    /** 中转代理无法启动：保留面板并提示检查局域网，不假装投出成功。 */
    fun relayUnavailable(state: CastUiState): CastUiState = state.copy(
        casting = false,
        castingTo = null,
        sheetVisible = true,
        castFailed = false,
        relayUnavailable = true,
    )

    /** 线路/集切换：只更新当前媒体，投出状态留给用户决定是否重新投屏。 */
    fun mediaChanged(state: CastUiState, mediaUrl: String?, title: String?): CastUiState =
        state.copy(mediaUrl = mediaUrl, title = title)

    /** 收起面板：停止发现，但已投出的电视继续播放。 */
    fun close(state: CastUiState): CastUiState = state.copy(
        sheetVisible = false,
        discovering = false,
    )

    /**
     * 停止投屏：清空已投出/投屏中状态，并复位面板、发现、设备列表与提示等瞬态 UI 状态；
     * 保留用户选过的模式与当前媒体（[CastUiState.mediaUrl] / [CastUiState.title]），
     * 便于用户再次发起投屏。退出应用时由控制器统一调用。
     */
    fun stop(state: CastUiState): CastUiState = state.copy(
        sheetVisible = false,
        discovering = false,
        devices = emptyList(),
        noDevicesFound = false,
        modeUnselectedHint = false,
        active = null,
        casting = false,
        castingTo = null,
        castFailed = false,
        relayUnavailable = false,
    )

    /** 按设备名排序，同名再按 UDN；避免每次发现顺序抖动导致列表跳动。 */
    private val DEVICE_ORDER: Comparator<CastDevice> =
        compareBy<CastDevice> { it.name }.thenBy { it.id }
}
