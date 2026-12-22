package com.github.shirorikka.takanashi.ui.cast

import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.data.cast.DlnaCastApi
import com.github.shirorikka.takanashi.data.cast.RelayProxy
import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.ui.player.PlayerController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [CastController] 的接线测试：状态机本身由 [CastLogicTest] 覆盖，这里断言
 * 控制器把用户动作与 DLNA 结果正确翻译成投屏状态，并且**在切换线路之后**
 * 推给电视的是新线路的地址（直投验收标准）。
 */
class CastControllerTest {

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
    private val line1 = PlayLine(
        name = "线路1",
        episodes = listOf(Episode("第01集", "https://a/1.m3u8")),
    )
    private val line2 = PlayLine(
        name = "线路2",
        episodes = listOf(Episode("第01集", "https://b/1.m3u8")),
    )

    /**
     * 脚本化的 DLNA 实现：发现流按脚本逐帧发射累积设备列表（第一帧立即发射，
     * 之后每帧需测试调用 [releaseNextFrame] 放行，发完即完成窗口），并记录投屏收到的地址。
     * [idleGate] 不为 null 时 idle() 先挂在门上再生效，用来模拟延迟执行的空闲释放。
     */
    private class ScriptedDlnaCastApi(
        var devices: List<CastDevice> = emptyList(),
        var acceptCast: Boolean = true,
        var failDiscovery: Boolean = false,
        var failAfterFrames: Boolean = false,
        var discoveryFrames: List<List<CastDevice>>? = null,
    ) : DlnaCastApi {
        val castCalls = mutableListOf<Triple<CastDevice, String, String?>>()
        var stopCalls = 0
        var idleCalls = 0
        val lifecycleCalls = mutableListOf<String>()
        var discoveryCollections = 0
        var discoveryCancelled = false
        var idleGate: CompletableDeferred<Unit>? = null
        private val release = Channel<Unit>(Channel.UNLIMITED)

        /** 放行脚本里的下一帧。 */
        fun releaseNextFrame() {
            release.trySend(Unit)
        }

        override fun discover(timeoutMillis: Long): Flow<List<CastDevice>> = flow {
            discoveryCollections++
            if (failDiscovery) throw IllegalStateException("multicast denied")
            val frames = discoveryFrames ?: listOf(devices)
            for ((index, frame) in frames.withIndex()) {
                if (index > 0) release.receive()
                emit(frame)
            }
            if (failAfterFrames) throw IllegalStateException("search failed after partial window")
        }.onCompletion { cause ->
            if (cause is CancellationException) discoveryCancelled = true
        }

        override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean {
            castCalls += Triple(device, url, title)
            return acceptCast
        }

        override suspend fun stop(): Boolean {
            stopCalls++
            lifecycleCalls += "stop"
            return true
        }

        override suspend fun idle() {
            idleGate?.await()
            idleCalls++
            lifecycleCalls += "idle"
        }
    }

    /**
     * 脚本化的中转代理：记录请求的媒体地址，返回可识别的代理地址；
     * [available] 为 false 时模拟无局域网 / 前台服务不可用。
     */
    private class ScriptedRelayProxy(
        var available: Boolean = true,
    ) : RelayProxy {
        val requestedUrls = mutableListOf<String>()
        var stopCalls = 0

        /** 最近一次 [proxyUrlFor] 传入的广告过滤回调；测试模拟代理工作线程在电视拉取播放列表时调用。 */
        var lastOnAdFiltered: ((Int) -> Unit)? = null

        override suspend fun proxyUrlFor(
            mediaUrl: String,
            onAdFiltered: ((Int) -> Unit)?,
        ): String? {
            requestedUrls += mediaUrl
            lastOnAdFiltered = onAdFiltered
            if (!available) return null
            return PROXY_BASE + requestedUrls.size
        }

        override fun stop() {
            stopCalls++
        }

        companion object {
            const val PROXY_BASE = "http://192.168.1.5:8765/relay/token/"
        }
    }

    /** 投屏协程跑在测试调度器上，runTest 才能等到它们完成。 */
    private fun TestScope.controller(
        api: DlnaCastApi,
        relay: RelayProxy = ScriptedRelayProxy(),
    ): CastController = CastController(
        castApi = api,
        relayProxy = relay,
        scope = CoroutineScope(
            backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler),
        ),
    )

    private suspend fun CastController.discoveredState() = state.first { !it.discovering }

    @Test
    fun openDiscoversAndListsDevices() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        val state = controller.discoveredState()

        assertTrue(state.sheetVisible)
        assertEquals(listOf(tv), state.devices)
        assertFalse(state.noDevicesFound)
    }

    @Test
    fun noDevicesShowsHintInsteadOfBlankList() = runTest {
        val controller = controller(ScriptedDlnaCastApi())
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        val state = controller.discoveredState()

        assertTrue(state.noDevicesFound)
        assertTrue(state.devices.isEmpty())
    }

    /** 发现流化：设备一出现就上屏，窗口结束前仍保持"发现中"、不显示"未发现设备"。 */
    @Test
    fun discoveredDevicesAppearBeforeWindowEnds() = runTest {
        val api = ScriptedDlnaCastApi(
            discoveryFrames = listOf(listOf(tv), listOf(tv, bedroomTv)),
        )
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        val streaming = controller.state.value
        assertTrue(streaming.discovering)
        assertFalse(streaming.noDevicesFound)
        assertEquals(listOf(tv), streaming.devices)

        api.releaseNextFrame()
        val state = controller.discoveredState()

        assertFalse(state.discovering)
        assertFalse(state.noDevicesFound)
        assertEquals(listOf(bedroomTv, tv), state.devices)
    }

    /** 发现流一帧都没发就结束（窗口内没有设备）：窗口结束时才显示"未发现设备"。 */
    @Test
    fun discoveryCompletingWithoutEmissionShowsNoDevicesHint() = runTest {
        val api = ScriptedDlnaCastApi(discoveryFrames = emptyList())
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        val state = controller.discoveredState()

        assertTrue(state.noDevicesFound)
        assertFalse(state.discovering)
        assertTrue(state.devices.isEmpty())
    }

    /** 收起面板立即停止收集：之后发现流即使再发射也不更新状态。 */
    @Test
    fun closingSheetCancelsDiscoveryCollection() = runTest {
        val api = ScriptedDlnaCastApi(
            discoveryFrames = listOf(listOf(tv), listOf(tv, bedroomTv)),
        )
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        assertEquals(listOf(tv), controller.state.value.devices)

        controller.close()

        assertTrue(api.discoveryCancelled)
        assertFalse(controller.state.value.discovering)
        assertFalse(controller.state.value.sheetVisible)
        api.releaseNextFrame()
        assertEquals(listOf(tv), controller.state.value.devices)
        assertFalse(controller.state.value.discovering)
    }

    /** 重新打开面板：取消上一轮收集并开始新一轮发现。 */
    @Test
    fun reopeningSheetRestartsDiscoveryCollection() = runTest {
        val api = ScriptedDlnaCastApi(
            discoveryFrames = listOf(listOf(tv), listOf(tv, bedroomTv)),
        )
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()

        controller.open()

        assertEquals(2, api.discoveryCollections)
        assertTrue(controller.state.value.discovering)
        assertEquals(listOf(tv), controller.state.value.devices)
    }

    /** 收起面板且没有已投出的电视：协议栈进入空闲，释放组播锁与 Wi-Fi 锁。 */
    @Test
    fun closingSheetWithoutActiveCastIdlesProtocolStack() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()

        controller.close()

        assertEquals(1, api.idleCalls)
        assertEquals(listOf("idle"), api.lifecycleCalls)
    }

    /** 收起面板但电视仍在投屏：协议栈保持启用，不能打断已投出的电视。 */
    @Test
    fun closingSheetWithActiveCastKeepsProtocolStackEnabled() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        controller.state.first { !it.casting }

        controller.close()

        assertTrue(controller.state.value.castConnected)
        assertEquals(0, api.idleCalls)
    }

    /** 停止投屏：先通知电视停止，再释放协议栈资源进入空闲。 */
    @Test
    fun stopIdlesProtocolStackAfterTellingDlna() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        controller.state.first { !it.casting }

        controller.stop()
        testScheduler.advanceUntilIdle()

        assertNull(controller.state.value.active)
        assertEquals(1, api.stopCalls)
        assertEquals(1, api.idleCalls)
        assertEquals(listOf("stop", "idle"), api.lifecycleCalls)
    }

    /**
     * 关闭面板触发的空闲释放尚未生效时立刻重新打开：先取消并等待旧的 idle，
     * 再开始新一轮发现；旧 idle 不能在发现之后把协议栈禁用。
     */
    @Test
    fun reopeningDuringPendingIdleRunsDiscoveryAfterIdleIsCancelled() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        val gate = CompletableDeferred<Unit>()
        api.idleGate = gate

        controller.close()
        controller.open()
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        val state = controller.discoveredState()

        assertEquals(listOf(tv), state.devices)
        assertFalse(state.noDevicesFound)
        assertEquals(0, api.idleCalls)
        assertTrue(api.lifecycleCalls.isEmpty())
    }

    /** 停止投屏后的空闲释放尚未生效时立刻重新投屏：旧的 idle 被取消，投屏仍成功。 */
    @Test
    fun castingDuringPendingIdleCancelsIdleAndCasts() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        controller.state.first { !it.casting }
        val gate = CompletableDeferred<Unit>()
        api.idleGate = gate

        controller.stop()
        controller.castTo(tv)
        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        val state = controller.state.first { !it.casting }

        assertTrue(state.castConnected)
        assertEquals(1, api.stopCalls)
        assertEquals(0, api.idleCalls)
        assertEquals(listOf("stop"), api.lifecycleCalls)
    }

    /** 发现窗口内已收到设备后搜索失败：保留已列出的设备，不因后续失败清空列表。 */
    @Test
    fun discoveryFailureAfterEmissionKeepsDiscoveredDevices() = runTest {
        val api = ScriptedDlnaCastApi(
            discoveryFrames = listOf(listOf(tv)),
            failAfterFrames = true,
        )
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        val state = controller.discoveredState()

        assertFalse(state.discovering)
        assertFalse(state.noDevicesFound)
        assertEquals(listOf(tv), state.devices)
    }

    /** 搜索本身失败（组播被拒）时同样落到"未发现设备"，而不是崩到 UI。 */
    @Test
    fun discoveryFailureFallsBackToNoDevicesHint() = runTest {
        val controller = controller(ScriptedDlnaCastApi(failDiscovery = true))
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        val state = controller.discoveredState()

        assertTrue(state.noDevicesFound)
        assertFalse(state.discovering)
    }

    @Test
    fun castingPushesCurrentEpisodeUrl() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertTrue(state.castConnected)
        assertEquals(tv, state.active?.device)
        assertEquals("https://a/1.m3u8", state.active?.url)
        assertEquals("https://a/1.m3u8", api.castCalls.single().second)
        assertEquals("第01集 · 线路1", api.castCalls.single().third)
        assertFalse(state.needsRecast)
    }

    @Test
    fun rejectedCastKeepsPanelWithFailure() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv), acceptCast = false)
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertTrue(state.castFailed)
        assertTrue(state.sheetVisible)
        assertNull(state.active)
    }

    /** 切换线路后重新投屏，推给电视的必须是新线路地址。 */
    @Test
    fun switchingLineRecastsNewLineUrl() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        controller.state.first { !it.casting }

        // 播放失败后一键切换线路：投屏状态标记为过期
        val playerStore = InMemoryUserDataStore()
        val playerScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val player = PlayerController(
            castController = controller,
            userDataStore = playerStore,
            scope = playerScope,
            adFilterPreference = AdFilterPreference(playerStore, playerScope),
        )
        player.start(listOf(line1, line2), 0, 0)
        player.retryAndSwitchLine()
        assertTrue(controller.state.value.needsRecast)
        assertEquals("https://a/1.m3u8", controller.state.value.active?.url)

        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertEquals("https://b/1.m3u8", api.castCalls.last().second)
        assertEquals("https://b/1.m3u8", state.active?.url)
        assertFalse(state.needsRecast)
    }

    @Test
    fun stopClearsActiveCastAndTellsDlna() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        controller.state.first { !it.casting }

        controller.stop()
        val state = controller.state.value

        assertNull(state.active)
        assertFalse(state.castConnected)
        assertEquals(1, api.stopCalls)
    }

    /** 投屏方式不默认选中，用户切换后反映到状态。 */
    @Test
    fun selectingModeIsReflectedInState() = runTest {
        val controller = controller(ScriptedDlnaCastApi())

        assertNull(controller.state.value.mode)
        assertFalse(controller.state.value.modeUnselectedHint)
        controller.selectMode(CastMode.Relay)
        assertEquals(CastMode.Relay, controller.state.value.mode)
        controller.selectMode(CastMode.Direct)
        assertEquals(CastMode.Direct, controller.state.value.mode)
    }

    /** 未选方式就点设备：不发起投屏、不调 DLNA，只置“请先选择投屏方式”提示。 */
    @Test
    fun castingWithoutSelectedModeDoesNotCastAndShowsHint() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()

        controller.castTo(tv)
        val state = controller.state.value

        assertTrue(state.modeUnselectedHint)
        assertFalse(state.casting)
        assertNull(state.active)
        assertTrue(state.sheetVisible)
        assertNull(state.mode)
        assertTrue(api.castCalls.isEmpty())
        assertTrue(relay.requestedUrls.isEmpty())
    }

    /** 选了方式或重新打开面板都清掉提示；随后按所选方式正常投出。 */
    @Test
    fun selectingModeClearsUnselectedHintAndRetainsModeForSession() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        assertTrue(controller.state.value.modeUnselectedHint)

        controller.selectMode(CastMode.Direct)
        assertFalse(controller.state.value.modeUnselectedHint)
        assertEquals(CastMode.Direct, controller.state.value.mode)

        controller.close()
        controller.open()
        assertEquals(CastMode.Direct, controller.state.value.mode)
        assertFalse(controller.state.value.modeUnselectedHint)
        controller.discoveredState()

        controller.castTo(tv)
        val state = controller.state.first { !it.casting }
        assertTrue(state.castConnected)
        assertEquals(CastMode.Direct, state.active?.mode)
    }

    /** 再次打开面板会清掉上次遗留的未选方式提示。 */
    @Test
    fun reopeningSheetClearsUnselectedHint() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val controller = controller(api)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        assertTrue(controller.state.value.modeUnselectedHint)

        controller.close()
        controller.open()
        val state = controller.discoveredState()

        assertFalse(state.modeUnselectedHint)
    }

    /** 中转投屏：先向本机代理换出电视可拉的地址，实际推给电视的是代理地址。 */
    @Test
    fun relayCastPushesProxyUrlToTv() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)

        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertEquals(listOf("https://a/1.m3u8"), relay.requestedUrls)
        val pushed = ScriptedRelayProxy.PROXY_BASE + "1"
        assertEquals(pushed, api.castCalls.single().second)
        assertEquals(CastMode.Relay, state.active?.mode)
        assertEquals(pushed, state.active?.url)
        assertEquals("https://a/1.m3u8", state.active?.sourceUrl)
        assertFalse(state.needsRecast)
        assertTrue(state.castConnected)
    }

    /**
     * 中转投屏：代理侧过滤掉广告分片后经回调上报计数，控制器经自身 scope 发到
     * [CastController.adFilteredEvents]，供播放页触发同一轻提示。
     */
    @Test
    fun relayAdFilteredCallbackEmitsCountToAdFilteredEvents() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        controller.state.first { !it.casting }

        val callback = relay.lastOnAdFiltered
        assertTrue(callback != null)
        val emitted = async(UnconfinedTestDispatcher(testScheduler)) {
            controller.adFilteredEvents.first()
        }
        callback!!(3)

        assertEquals(3, emitted.await())
        assertEquals(CastMode.Relay, controller.state.value.active?.mode)
    }

    /**
     * 每次投屏会话（每次 castRelay）内 `adFilteredEvents` 只上报首次 `count > 0`：
     * 非正计数、同一回调的重复/后续调用都被忽略；重新投屏开始新会话可再次上报一次。
     */
    @Test
    fun adFilteredEventsReportOnlyOncePerRelaySession() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        controller.state.first { !it.casting }

        val events = mutableListOf<Int>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            controller.adFilteredEvents.collect { events += it }
        }
        val firstSession = relay.lastOnAdFiltered
        assertTrue(firstSession != null)

        firstSession!!(0)
        firstSession(-2)
        testScheduler.advanceUntilIdle()
        assertTrue(events.isEmpty())

        firstSession(3)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(3), events)

        // 同一会话内后续播放列表刷新/并发请求再回调：不重复上报、不覆盖首次计数
        firstSession(5)
        firstSession(1)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(3), events)

        // 重新投屏 = 新会话：新回调可再次上报一次
        controller.castTo(tv)
        controller.state.first { !it.casting }
        val secondSession = relay.lastOnAdFiltered
        assertTrue(secondSession != null)
        assertTrue(secondSession !== firstSession)

        secondSession!!(4)
        secondSession(6)
        testScheduler.advanceUntilIdle()
        assertEquals(listOf(3, 4), events)

        collector.cancel()
    }

    /**
     * 直投不启动中转代理，推给电视的仍是播放源原地址；成功后会通知代理停止，
     * 清掉可能残留的中转会话（没有运行时是空操作）。
     */
    @Test
    fun directCastDoesNotStartRelayProxy() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")

        controller.open()
        controller.discoveredState()
        controller.selectMode(CastMode.Direct)
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertTrue(relay.requestedUrls.isEmpty())
        assertEquals(CastMode.Direct, state.active?.mode)
        assertEquals("https://a/1.m3u8", state.active?.url)
        assertEquals(1, relay.stopCalls)
    }

    /** 中转代理无法启动：面板给出明确原因，不调用 DLNA，也不假装投出。 */
    @Test
    fun relayProxyUnavailableKeepsPanelWithHint() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy(available = false)
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)

        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertTrue(state.relayUnavailable)
        assertTrue(state.sheetVisible)
        assertNull(state.active)
        assertFalse(state.castFailed)
        assertTrue(api.castCalls.isEmpty())
        assertEquals(0, relay.stopCalls)
    }

    /** 中转地址被电视拒绝：面板提示失败，并停掉代理与前台服务，不留后台。 */
    @Test
    fun rejectedRelayCastStopsProxy() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv), acceptCast = false)
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)

        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertTrue(state.castFailed)
        assertTrue(state.sheetVisible)
        assertNull(state.active)
        assertEquals(1, relay.stopCalls)
    }

    /** 中转投屏中停止：清空投出状态并停掉代理与前台服务。 */
    @Test
    fun stoppingRelayCastStopsProxy() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        controller.state.first { !it.casting }

        controller.stop()

        assertNull(controller.state.value.active)
        assertEquals(1, relay.stopCalls)
        assertEquals(1, api.stopCalls)
    }

    /** 中转投屏中切换线路后重新投屏：代理拿新线路地址，电视拿到新的代理地址。 */
    @Test
    fun recastingInRelayModeUsesNewLineSourceUrl() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        controller.state.first { !it.casting }

        controller.onMediaChanged("https://b/1.m3u8", "第01集 · 线路2")
        assertTrue(controller.state.value.needsRecast)

        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertEquals(listOf("https://a/1.m3u8", "https://b/1.m3u8"), relay.requestedUrls)
        assertEquals(ScriptedRelayProxy.PROXY_BASE + "2", api.castCalls.last().second)
        assertEquals("https://b/1.m3u8", state.active?.sourceUrl)
        assertFalse(state.needsRecast)
    }

    /** 中转投屏改为直投成功：停掉中转代理与前台服务，避免后台常驻。 */
    @Test
    fun switchingFromRelayToDirectStopsProxy() = runTest {
        val api = ScriptedDlnaCastApi(devices = listOf(tv))
        val relay = ScriptedRelayProxy()
        val controller = controller(api, relay)
        controller.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        controller.selectMode(CastMode.Relay)
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        controller.state.first { !it.casting }

        controller.selectMode(CastMode.Direct)
        controller.open()
        controller.discoveredState()
        controller.castTo(tv)
        val state = controller.state.first { !it.casting }

        assertEquals(CastMode.Direct, state.active?.mode)
        assertEquals("https://a/1.m3u8", state.active?.url)
        assertEquals("https://a/1.m3u8", api.castCalls.last().second)
        assertEquals(1, relay.stopCalls)
    }
}
