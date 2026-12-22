package com.github.shirorikka.takanashi.ui.cast

import com.github.shirorikka.takanashi.data.cast.CastDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CastLogic] 的行为测试：投屏面板的设备发现、选择设备投出、未发现设备提示，
 * 以及"切换线路后重新投屏新线路地址"的完整状态机。
 *
 * 直投验收标准的 JVM 覆盖点。真实 DLNA 收发不在自动化测试范围内（见 spec
 * Testing Decisions），这里只断言用户可见的状态变化。
 */
class CastLogicTest {

    private val tv = CastDevice(
        id = "uuid:tv-1",
        name = "客厅电视",
        address = "192.168.1.10",
    )
    private val bedroomTv = CastDevice(
        id = "uuid:tv-2",
        name = "卧室电视",
        address = "192.168.1.11",
    )
    private val speaker = CastDevice(
        id = "uuid:box-1",
        name = "书房音箱",
        address = "192.168.1.20",
    )
    private val anotherLivingRoomTv = CastDevice(
        id = "uuid:tv-0",
        name = "客厅电视",
        address = "192.168.1.12",
    )
    private val line1Url = "https://a.example/1.m3u8"
    private val line2Url = "https://b.example/1.m3u8"

    /** 已选集后打开面板（生产顺序：PlayerController 先喂媒体，用户再点投屏）。 */
    private fun withMedia(url: String? = line1Url, title: String? = "第01集 · 线路1") =
        CastLogic.open(CastLogic.mediaChanged(CastUiState(), url, title))

    private fun casting() = CastLogic.castSucceeded(
        CastLogic.castStarted(withMedia(), tv),
        tv,
        line1Url,
    )

    /** 打开面板：开始发现设备，未发现设备前不显示"没有设备"提示。 */
    @Test
    fun openingPanelStartsDiscovery() {
        val state = withMedia()

        assertTrue(state.sheetVisible)
        assertTrue(state.visible)
        assertTrue(state.discovering)
        assertEquals(emptyList<CastDevice>(), state.devices)
        assertFalse(state.noDevicesFound)
        assertTrue(state.canCast)
        assertEquals("第01集 · 线路1", state.title)
    }

    /** 没有可播地址（未选集）时不该发起发现，也不该显示"没有设备"。 */
    @Test
    fun openingPanelWithoutMediaDoesNotDiscover() {
        val state = withMedia(url = null, title = null)

        assertTrue(state.sheetVisible)
        assertFalse(state.discovering)
        assertFalse(state.canCast)
        assertFalse(state.noDevicesFound)
    }

    /** 发现结果按设备名排序，避免每次发现的顺序抖动导致列表跳动。 */
    @Test
    fun discoveredDevicesAreOrderedByName() {
        val state = CastLogic.discovered(withMedia(), listOf(bedroomTv, tv))

        assertFalse(state.discovering)
        assertEquals(listOf(bedroomTv, tv), state.devices)
        assertFalse(state.noDevicesFound)
    }

    /** 设备准入已由协议层按 AVTransport 服务负责：上层不再按设备类型过滤，全部按名排序列出。 */
    @Test
    fun discoveredDevicesAreNotFilteredByType() {
        val state = CastLogic.discovered(withMedia(), listOf(tv, speaker, bedroomTv))

        assertEquals(listOf(speaker, bedroomTv, tv), state.devices)
        assertFalse(state.noDevicesFound)
    }

    /** 同名设备按 UDN 稳定排序，不随发现顺序抖动。 */
    @Test
    fun sameNameDevicesAreOrderedById() {
        val state = CastLogic.discovered(withMedia(), listOf(tv, anotherLivingRoomTv))

        assertEquals(listOf(anotherLivingRoomTv, tv), state.devices)
    }

    /** 发现窗口内设备累积更新：更新列表且仍保持"发现中"，不提前判定"未发现设备"。 */
    @Test
    fun discoveryUpdateKeepsDiscoveringAndShowsDevices() {
        val state = CastLogic.discoveryUpdated(withMedia(), listOf(tv, bedroomTv))

        assertTrue(state.discovering)
        assertFalse(state.noDevicesFound)
        assertEquals(listOf(bedroomTv, tv), state.devices)
    }

    /** 窗口内的空列表更新只是"暂时还没发现"，窗口结束前不显示"未发现设备"。 */
    @Test
    fun discoveryUpdateWithEmptyListStillKeepsDiscovering() {
        val state = CastLogic.discoveryUpdated(withMedia(), emptyList())

        assertTrue(state.discovering)
        assertFalse(state.noDevicesFound)
        assertTrue(state.devices.isEmpty())
    }

    /** 窗口结束：设备保留、停止"发现中"，不显示"未发现设备"。 */
    @Test
    fun discoveryWindowEndingWithDevicesStopsDiscovering() {
        val state = CastLogic.discovered(
            CastLogic.discoveryUpdated(withMedia(), listOf(tv)),
            listOf(bedroomTv, tv),
        )

        assertFalse(state.discovering)
        assertFalse(state.noDevicesFound)
        assertEquals(listOf(bedroomTv, tv), state.devices)
    }

    /** 未发现设备：显示明确提示（而非空白）。 */
    @Test
    fun emptyDiscoveryShowsNoDevicesHint() {
        val state = CastLogic.discovered(withMedia(), emptyList())

        assertTrue(state.noDevicesFound)
        assertFalse(state.discovering)
    }

    /** 关闭面板：收起并停止发现，已投出的设备与地址保留。 */
    @Test
    fun closingPanelKeepsCast() {
        val state = CastLogic.close(casting().copy(sheetVisible = true, discovering = true))

        assertFalse(state.sheetVisible)
        assertFalse(state.discovering)
        assertTrue(state.visible) // 已投出 → 仍显示状态条
        assertEquals(tv, state.active?.device)
        assertEquals(line1Url, state.active?.url)
        assertTrue(state.castConnected)
    }

    /** 选择设备后投出：面板收起，记录设备与地址，不再提示重新投屏。 */
    @Test
    fun castingToDeviceRecordsUrl() {
        val started = CastLogic.castStarted(withMedia(), tv)
        assertTrue(started.casting)
        assertEquals(tv, started.castingTo)
        assertFalse(started.castConnected)

        val state = CastLogic.castSucceeded(started, tv, line1Url)

        assertFalse(state.casting)
        assertNull(state.castingTo)
        assertFalse(state.sheetVisible)
        assertFalse(state.castFailed)
        assertEquals(ActiveCast(tv, line1Url), state.active)
        assertTrue(state.castConnected)
        assertFalse(state.needsRecast)
    }

    /** 设备拒绝投屏：面板保留并提示失败，不假装投出成功。 */
    @Test
    fun castFailureIsReported() {
        val state = CastLogic.castFailed(CastLogic.castStarted(withMedia(), tv))

        assertFalse(state.casting)
        assertNull(state.castingTo)
        assertTrue(state.castFailed)
        assertTrue(state.sheetVisible)
        assertNull(state.active)
        assertFalse(state.castConnected)
    }

    /** 切换线路：已投出的地址变旧，提示需要重新投屏。 */
    @Test
    fun switchingLineMarksCastStale() {
        val state = CastLogic.mediaChanged(casting(), line2Url, "第01集 · 线路2")

        assertTrue(state.needsRecast)
        assertEquals(tv, state.active?.device)
        assertEquals(line1Url, state.active?.url)
        assertEquals(line2Url, state.mediaUrl)
    }

    /**
     * 投屏请求期间用户就切了线路：记录的是**实际推送的**旧地址，
     * 因此仍需提示重新投屏（否则会误以为电视已在放新线路）。
     */
    @Test
    fun castCompletingAfterLineSwitchStillRecordsPushedUrl() {
        val switchedMidCast = CastLogic.castStarted(
            CastLogic.mediaChanged(withMedia(), line2Url, "第01集 · 线路2"),
            tv,
        )

        val state = CastLogic.castSucceeded(switchedMidCast, tv, line1Url)

        assertEquals(line1Url, state.active?.url)
        assertTrue(state.needsRecast)
    }

    /** 重新投屏使用当前（新）线路地址，之后不再提示重新投屏。 */
    @Test
    fun recastUsesNewLineUrl() {
        val stale = CastLogic.mediaChanged(casting(), line2Url, "第01集 · 线路2")

        val state = CastLogic.castSucceeded(
            CastLogic.castStarted(CastLogic.open(stale), tv),
            tv,
            line2Url,
        )

        assertEquals(ActiveCast(tv, line2Url), state.active)
        assertFalse(state.needsRecast)
    }

    /** 换集但不换地址（同一集重新加载）不算线路切换。 */
    @Test
    fun sameUrlDoesNotMarkCastStale() {
        val state = CastLogic.mediaChanged(casting(), line1Url, "第01集 · 线路1")

        assertFalse(state.needsRecast)
        assertEquals(line1Url, state.active?.url)
    }

    /** 停止投屏：设备与地址清空，播放页回到"未投屏"状态。 */
    @Test
    fun stopClearsCast() {
        val state = CastLogic.stop(casting())

        assertNull(state.active)
        assertFalse(state.castConnected)
        assertFalse(state.needsRecast)
        assertFalse(state.visible)
    }

    /** 投屏入口不默认选中任何方式，用户可选直投或中转；选择在面板收起/重开后保留。 */
    @Test
    fun modeDefaultsToUnselectedAndUserCanChooseRelay() {
        val opened = withMedia()
        assertNull(opened.mode)
        assertFalse(opened.modeUnselectedHint)

        val relay = CastLogic.selectMode(opened, CastMode.Relay)

        assertEquals(CastMode.Relay, relay.mode)
        assertTrue(relay.sheetVisible)
        assertEquals(CastMode.Relay, CastLogic.close(relay).mode)
        assertEquals(CastMode.Relay, CastLogic.open(CastLogic.close(relay)).mode)

        // 投出与停止都不自动改投屏方式，选过的中转方式在本次会话内保留
        val casted = CastLogic.castSucceeded(
            CastLogic.castStarted(relay, tv),
            tv,
            line1Url,
            mode = CastMode.Relay,
            sourceUrl = line1Url,
        )
        assertEquals(CastMode.Relay, casted.mode)
        assertEquals(CastMode.Relay, CastLogic.stop(casted).mode)
    }

    /** 未选方式时点设备只提示先选方式：不进入投屏中、不记录已投出，保留当前媒体。 */
    @Test
    fun castingWithoutSelectedModeOnlyShowsHint() {
        val state = CastLogic.modeUnselected(withMedia())

        assertTrue(state.modeUnselectedHint)
        assertNull(state.mode)
        assertFalse(state.casting)
        assertNull(state.castingTo)
        assertFalse(state.castConnected)
        assertEquals(line1Url, state.mediaUrl)
    }

    /** 重新打开面板或选择方式都清掉「请先选择投屏方式」提示。 */
    @Test
    fun openAndSelectModeClearUnselectedModeHint() {
        val hinted = CastLogic.modeUnselected(withMedia())

        assertFalse(CastLogic.open(hinted).modeUnselectedHint)
        assertFalse(CastLogic.selectMode(hinted, CastMode.Relay).modeUnselectedHint)
    }

    /** 投屏请求进行中不允许切换模式：避免面板显示的模式与实际推出去的方式不一致。 */
    @Test
    fun modeCannotChangeWhileCasting() {
        val started = CastLogic.castStarted(
            CastLogic.selectMode(withMedia(), CastMode.Direct),
            tv,
        )

        val state = CastLogic.selectMode(started, CastMode.Relay)

        assertEquals(CastMode.Direct, state.mode)
    }

    /** 直投说明在开启广告过滤时追加「直投不经过手机」附注；中转说明与未开启时不追加。 */
    @Test
    fun directNoteAppendsNoFilterNoteOnlyWhenAdFilterEnabled() {
        assertEquals(
            CastModeNote.Unselected,
            CastLogic.modeNote(mode = null, adFilterEnabled = true),
        )
        assertEquals(
            CastModeNote.Unselected,
            CastLogic.modeNote(mode = null, adFilterEnabled = false),
        )
        assertEquals(
            CastModeNote.Direct(showNoFilterNote = true),
            CastLogic.modeNote(CastMode.Direct, adFilterEnabled = true),
        )
        assertEquals(
            CastModeNote.Direct(showNoFilterNote = false),
            CastLogic.modeNote(CastMode.Direct, adFilterEnabled = false),
        )
        assertEquals(
            CastModeNote.Relay,
            CastLogic.modeNote(CastMode.Relay, adFilterEnabled = true),
        )
        assertEquals(
            CastModeNote.Relay,
            CastLogic.modeNote(CastMode.Relay, adFilterEnabled = false),
        )
    }

    /** 中转投屏记录推给电视的中转地址与实际媒体地址；换线路仍按媒体地址判断过期。 */
    @Test
    fun relayCastTracksProxyUrlAndSourceUrl() {
        val proxyUrl = "http://192.168.1.5:8765/relay/token/abc"
        val started = CastLogic.castStarted(
            CastLogic.selectMode(withMedia(), CastMode.Relay),
            tv,
        )

        val state = CastLogic.castSucceeded(
            started,
            tv,
            proxyUrl,
            mode = CastMode.Relay,
            sourceUrl = line1Url,
        )

        assertEquals(ActiveCast(tv, proxyUrl, CastMode.Relay, line1Url), state.active)
        assertFalse(state.needsRecast)
        assertEquals(CastMode.Relay, state.active?.mode)

        val switched = CastLogic.mediaChanged(state, line2Url, "第01集 · 线路2")
        assertTrue(switched.needsRecast)
    }

    /** 中转代理无法启动：面板保留并给出明确原因（不是空白，也不假装投出）。 */
    @Test
    fun relayUnavailableIsReportedInPanel() {
        val started = CastLogic.castStarted(
            CastLogic.selectMode(withMedia(), CastMode.Relay),
            tv,
        )

        val state = CastLogic.relayUnavailable(started)

        assertFalse(state.casting)
        assertNull(state.castingTo)
        assertTrue(state.relayUnavailable)
        assertFalse(state.castFailed)
        assertTrue(state.sheetVisible)
        assertNull(state.active)
        assertFalse(state.castConnected)
    }

    /** 切换模式清掉上一次的失败提示，旧错误不跟着新模式显示。 */
    @Test
    fun selectingModeClearsStaleFailure() {
        val failed = CastLogic.relayUnavailable(CastLogic.castStarted(withMedia(), tv))

        val switched = CastLogic.selectMode(failed, CastMode.Direct)

        assertFalse(switched.relayUnavailable)
        assertFalse(switched.castFailed)
        assertEquals(CastMode.Direct, switched.mode)
    }

    /** 停止投屏后保留用户选过的模式，下次投屏不用重选。 */
    @Test
    fun stopKeepsSelectedMode() {
        val state = CastLogic.stop(
            CastLogic.selectMode(casting(), CastMode.Relay),
        )

        assertEquals(CastMode.Relay, state.mode)
        assertFalse(state.relayUnavailable)
        assertNull(state.active)
    }
}
