package com.github.shirorikka.takanashi.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.data.cast.DlnaCastApi
import com.github.shirorikka.takanashi.data.cast.RelayProxy
import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import com.github.shirorikka.takanashi.ui.cast.CastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * [PlayerController] 的播放控制层行为：倍速偏好加载/即时应用/持久化/非法值回退、
 * 锁定与控制层显隐状态、播放/暂停与 seek 委托给播放器、播放器事件同步。
 *
 * ExoPlayer 的 [Player] 是接口，这里用动态代理做脚本化 Fake，记录调用并回放事件，
 * 使控制器能在 JVM 上测试而不依赖 Android 运行时。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerTest {

    private val line1 = PlayLine(
        name = "线路1",
        episodes = listOf(
            Episode("第01集", "https://a/1.m3u8"),
            Episode("第02集", "https://a/2.m3u8"),
        ),
    )
    private val line2 = PlayLine(
        name = "线路2",
        episodes = listOf(Episode("第01集", "https://b/1.m3u8")),
    )
    private val multiLine = PlayLine(
        name = "线路二",
        episodes = listOf(
            Episode("第01集", "https://b/1.m3u8"),
            Episode("第02集", "https://b/2.m3u8"),
            Episode("第03集", "https://b/3.m3u8"),
        ),
    )
    private val shortLine = PlayLine(
        name = "线路三",
        episodes = listOf(Episode("第01集", "https://c/1.m3u8")),
    )
    private val emptyLine = PlayLine(name = "空线路", episodes = emptyList())
    private val tv = CastDevice(
        id = "uuid:tv-1",
        name = "客厅电视",
        address = "192.168.1.10",
    )

    private fun controller(
        store: UserDataStore,
        scope: CoroutineScope,
    ): PlayerController = PlayerController(
        castController = CastController(
            castApi = object : DlnaCastApi {
                override fun discover(timeoutMillis: Long) = flowOf(emptyList<CastDevice>())
                override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean = false
                override suspend fun stop(): Boolean = true
                override suspend fun idle() = Unit
            },
            relayProxy = object : RelayProxy {
                override suspend fun proxyUrlFor(mediaUrl: String): String? = null
                override fun stop() = Unit
            },
            scope = scope,
        ),
        userDataStore = store,
        scope = scope,
    )

    /** 可发现并接受投屏的投屏控制器：用于验证选集/换源后投屏媒体信息同步与过期标记。 */
    private fun castController(scope: CoroutineScope): CastController = CastController(
        castApi = object : DlnaCastApi {
            override fun discover(timeoutMillis: Long) = flowOf(listOf(tv))
            override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean = true
            override suspend fun stop(): Boolean = true
            override suspend fun idle() = Unit
        },
        relayProxy = object : RelayProxy {
            override suspend fun proxyUrlFor(mediaUrl: String): String? = null
            override fun stop() = Unit
        },
        scope = scope,
    )

    @Test
    fun playPageEpisodeUrlGetsIndexM3u8FallbackForPlayerAndCast() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(
            castController = cast,
            userDataStore = InMemoryUserDataStore(),
            scope = scope,
        )
        val fake = FakePlayer()
        controller.attach(fake.player)
        val line = PlayLine(
            name = "jinyingyun",
            episodes = listOf(Episode("\u7b2c01\u96c6", "https://hd.kuktxu.com/play/bW6jL74a")),
        )

        controller.start(listOf(line), 0, 0)

        val expected = "https://hd.kuktxu.com/play/bW6jL74a/index.m3u8"
        assertEquals(expected, fake.mediaUrls.last())
        assertEquals(expected, cast.state.value.mediaUrl)
    }

    @Test
    fun startLoadsPersistedSpeedPreference() = runTest {
        val store = InMemoryUserDataStore(UserData(playerSpeed = 1.5f))
        val controller = controller(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        controller.start(listOf(line1, line2), 0, 0)

        assertEquals(1.5f, controller.state.value.speed)
    }

    @Test
    fun invalidPersistedSpeedFallsBackToNormalOnStart() = runTest {
        val rawStore = object : UserDataStore {
            override suspend fun read(): UserData = UserData(playerSpeed = Float.NaN)
            override suspend fun update(transform: (UserData) -> UserData): UserData = transform(UserData())
        }
        val controller = controller(rawStore, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        controller.start(listOf(line1, line2), 0, 0)

        assertEquals(1.0f, controller.state.value.speed)
    }

    @Test
    fun setSpeedAppliesImmediatelyPersistsAndIsRestoredNextSession() = runTest {
        val store = InMemoryUserDataStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope)
        val fake = FakePlayer()
        controller.attach(fake.player)

        controller.setSpeed(1.25f)

        assertEquals(1.25f, controller.state.value.speed)
        assertEquals(1.25f, fake.playbackSpeed)
        assertTrue(fake.calls.any { it.startsWith("setPlaybackSpeed") })
        assertEquals(1.25f, store.read().playerSpeed)

        // 下一次进入播放页（新控制器实例，同一份持久化）恢复上次选择的倍速
        val restarted = controller(store, scope)
        restarted.start(listOf(line1, line2), 0, 0)
        assertEquals(1.25f, restarted.state.value.speed)
    }

    @Test
    fun invalidSpeedSelectionFallsBackToNormalAndPersistsNormal() = runTest {
        val store = InMemoryUserDataStore(UserData(playerSpeed = 2.0f))
        val controller = controller(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        controller.setSpeed(9.9f)

        assertEquals(1.0f, controller.state.value.speed)
        assertEquals(1.0f, store.read().playerSpeed)
    }

    @Test
    fun speedChosenBeforeAttachIsAppliedWhenPlayerAttaches() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.setSpeed(2.0f)
        val fake = FakePlayer()

        controller.attach(fake.player)

        assertEquals(2.0f, fake.playbackSpeed)
    }

    @Test
    fun userSpeedChoiceIsNotOverwrittenByPendingPersistedLoad() = runTest {
        val store = InMemoryUserDataStore(UserData(playerSpeed = 0.5f))
        val controller = controller(store, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))

        // 模拟冷启动读取尚未返回时用户已手动改倍速
        controller.setSpeed(1.75f)
        controller.start(listOf(line1, line2), 0, 0)

        assertEquals(1.75f, controller.state.value.speed)
    }

    @Test
    fun lockAndUnlockControlState() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )

        controller.toggleLock()
        assertTrue(controller.state.value.locked)
        assertTrue(controller.state.value.controlsVisible)

        // 锁定时点击画面/自动隐藏都不能藏掉解锁入口
        controller.toggleControls()
        assertTrue(controller.state.value.controlsVisible)
        controller.hideControls()
        assertTrue(controller.state.value.controlsVisible)

        controller.toggleLock()
        assertFalse(controller.state.value.locked)
        assertTrue(controller.state.value.controlsVisible)

        controller.hideControls()
        assertFalse(controller.state.value.controlsVisible)
        controller.toggleControls()
        assertTrue(controller.state.value.controlsVisible)
    }

    @Test
    fun lockAutoClearsOnErrorEndedAndLeavingFullscreen() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false)
        controller.toggleLock()
        assertTrue(controller.state.value.locked)

        // 单线路失败（错误覆盖层出现）→ 自动解锁
        controller.onPlaybackFailed()
        assertTrue(controller.state.value.showError)
        assertFalse(controller.state.value.locked)

        // 全部线路失败 → 自动解锁
        controller.start(listOf(line1), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false)
        controller.toggleLock()
        assertTrue(controller.state.value.locked)
        controller.onPlaybackFailed()
        assertTrue(controller.state.value.allLinesFailed)
        assertFalse(controller.state.value.locked)

        // 结束覆盖层出现 → 自动解锁
        val ended = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        ended.start(listOf(line1), 0, 1) // 最后一集
        ended.attach(fake.player)
        ended.onOrientationChanged(true, isMultiWindow = false)
        ended.toggleLock()
        assertTrue(ended.state.value.locked)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(ended.state.value.playbackEnded)
        assertFalse(ended.state.value.locked)

        // 退出全屏（配置变竖屏 / ExitFullscreen）→ 清锁
        val exited = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        exited.start(listOf(line1, line2), 0, 0)
        exited.onOrientationChanged(true, isMultiWindow = false)
        exited.toggleLock()
        assertTrue(exited.state.value.locked)
        exited.exitFullscreen(isMultiWindow = false)
        assertFalse(exited.state.value.locked)

        val rotated = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        rotated.start(listOf(line1, line2), 0, 0)
        rotated.onOrientationChanged(true, isMultiWindow = false)
        rotated.toggleLock()
        rotated.onOrientationChanged(false, isMultiWindow = false)
        assertFalse(rotated.state.value.locked)
    }

    @Test
    fun lockPersistsAcrossEpisodeLineSwitchRetryAndReleaseClearsIt() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        controller.onOrientationChanged(true, isMultiWindow = false)
        controller.toggleLock()
        assertTrue(controller.state.value.locked)

        controller.selectEpisode(1)
        assertTrue(controller.state.value.locked)
        controller.selectLine(1)
        assertTrue(controller.state.value.locked)
        controller.retryCurrent()
        assertTrue(controller.state.value.locked)

        // 离开播放页（release）清锁
        controller.release()
        assertFalse(controller.state.value.locked)
    }

    @Test
    fun renderedFirstFrameResetsOnRetryReplayLineSwitchAndAutoNext() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.start(listOf(multiLine, line1), 0, 0)
        controller.attach(fake.player)

        fake.emitRenderedFirstFrame()
        assertTrue(controller.state.value.hasRenderedFirstFrame)
        controller.retryCurrent()
        assertFalse(controller.state.value.hasRenderedFirstFrame)

        fake.emitRenderedFirstFrame()
        assertTrue(controller.state.value.hasRenderedFirstFrame)
        controller.replay()
        assertFalse(controller.state.value.hasRenderedFirstFrame)

        fake.emitRenderedFirstFrame()
        assertTrue(controller.state.value.hasRenderedFirstFrame)
        controller.selectLine(1)
        assertFalse(controller.state.value.hasRenderedFirstFrame)

        fake.emitRenderedFirstFrame()
        assertTrue(controller.state.value.hasRenderedFirstFrame)
        fake.emitPlaybackState(Player.STATE_ENDED) // 自动下一集
        assertEquals(1, controller.state.value.episodeIndex)
        assertFalse(controller.state.value.hasRenderedFirstFrame)
    }

    @Test
    fun startResetsPresentationFields() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false)
        controller.exitFullscreen(isMultiWindow = false)
        controller.onFirstFrameRendered()
        controller.setVolume(0.3f)
        controller.setBrightness(0.6f)
        controller.toggleLock()
        assertTrue(controller.state.value.manualPortraitHold)
        assertTrue(controller.state.value.hasRenderedFirstFrame)
        assertTrue(controller.state.value.locked)

        controller.start(listOf(line1, line2), 0, 0)

        val reset = controller.state.value
        assertEquals(PlayerPhase.Inline, reset.phase)
        assertFalse(reset.manualPortraitHold)
        assertFalse(reset.locked)
        assertTrue(reset.controlsVisible)
        assertFalse(reset.hasRenderedFirstFrame)
        assertEquals(1f, reset.volume, 0f)
        assertTrue(reset.brightness.isNaN())
    }

    @Test
    fun fullscreenKeyEntersLandscapeThenExitsPortraitSettingHold() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        // 竖屏（Inline）点全屏键：请求横屏
        val toLandscape = controller.onFullscreenKey(isMultiWindow = false)
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            toLandscape,
        )
        assertEquals(PlayerPhase.AwaitingLandscape, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)

        // 配置横屏到达：落到 Fullscreen
        val landscapeConfig = controller.onOrientationChanged(isLandscape = true, isMultiWindow = false)
        assertEquals(PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None), landscapeConfig)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)

        // 横屏全屏点全屏键：请求竖屏并置 hold
        val toPortrait = controller.onFullscreenKey(isMultiWindow = false)
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait),
            toPortrait,
        )
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)
        assertTrue(controller.state.value.manualPortraitHold)

        // 配置竖屏到达：Collapsing → 同 handler 补 CollapseFinished → Inline；hold 保持
        val collapsing = controller.onOrientationChanged(isLandscape = false, isMultiWindow = false)
        assertEquals(PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None), collapsing)
        assertEquals(PlayerPhase.Collapsing, controller.state.value.phase)
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onCollapseFinished(),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
        assertTrue(controller.state.value.manualPortraitHold)
    }

    @Test
    fun fullscreenKeyWhileCollapsingReentersLandscapeAndClearsHold() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false) // Fullscreen
        controller.exitFullscreen(isMultiWindow = false) // AwaitingPortrait + hold
        controller.onOrientationChanged(false, isMultiWindow = false) // Collapsing
        assertTrue(controller.state.value.manualPortraitHold)
        assertEquals(PlayerPhase.Collapsing, controller.state.value.phase)

        val decision = controller.onFullscreenKey(isMultiWindow = false)

        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            decision,
        )
        assertEquals(PlayerPhase.AwaitingLandscape, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)
    }

    @Test
    fun multiWindowFullscreenKeyConvergesPhaseWithoutOrientationRequest() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)

        // Inline + Toggle（多窗）→ Fullscreen（竖屏全屏兜底），不请求方向
        val enter = controller.onFullscreenKey(isMultiWindow = true)
        assertEquals(PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None), enter)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)

        // Fullscreen + Toggle（多窗）→ Inline，不请求方向、不置 hold
        val exit = controller.onFullscreenKey(isMultiWindow = true)
        assertEquals(PresentationDecision(PlayerPhase.Inline, OrientationRequest.None), exit)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)
    }

    @Test
    fun multiWindowExitFromLandscapeConfigConvergesToInline() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(isLandscape = true, isMultiWindow = true)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)

        val exit = controller.exitFullscreen(isMultiWindow = true)

        assertEquals(PresentationDecision(PlayerPhase.Inline, OrientationRequest.None), exit)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)
    }

    @Test
    fun orientationChangedFollowsTransitionTableAndCollapses() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)

        // 竖屏进页：保持 Inline
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = false, isMultiWindow = false),
        )
        // 横屏配置：直接 Fullscreen
        assertEquals(
            PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true, isMultiWindow = false),
        )
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)
        // 重复横屏幂等
        assertEquals(
            PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true, isMultiWindow = false),
        )
        // 回到竖屏：Collapsing，重复竖屏保持 Collapsing，补 CollapseFinished 后 Inline
        assertEquals(
            PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = false, isMultiWindow = false),
        )
        assertEquals(
            PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = false, isMultiWindow = false),
        )
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onCollapseFinished(),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
    }

    @Test
    fun exitFullscreenIsIdempotentInInlineAndRequestsPortraitFromFullscreen() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)

        // Inline + ExitFullscreen 原地幂等
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.exitFullscreen(isMultiWindow = false),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        controller.onOrientationChanged(isLandscape = true, isMultiWindow = false)
        val exit = controller.exitFullscreen(isMultiWindow = false)
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait),
            exit,
        )
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)
        assertTrue(controller.state.value.manualPortraitHold)
    }

    @Test
    fun sensorUprightReleasesHoldAfterPortraitConfigArrives() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false)
        controller.exitFullscreen(isMultiWindow = false)
        controller.onOrientationChanged(false, isMultiWindow = false)
        controller.onCollapseFinished()
        assertTrue(controller.state.value.manualPortraitHold)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        // 回正释放 hold；Inline 下不再触发回正退出
        val decision = controller.onSensorUpright()

        assertEquals(PresentationDecision(PlayerPhase.Inline, OrientationRequest.None), decision)
        assertFalse(controller.state.value.manualPortraitHold)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
    }

    @Test
    fun sensorUprightAutoExitsLandscapeFullscreenAndSetsHold() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)

        // 横屏全屏 + 配置横屏 + 非多窗 + 无 hold → 与返回键同路退出全屏并置 hold
        val decision = controller.onSensorUpright()

        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait),
            decision,
        )
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)
        assertTrue(controller.state.value.manualPortraitHold)
    }

    @Test
    fun sensorUprightDoesNotAutoExitInMultiWindow() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(isLandscape = true, isMultiWindow = true)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)

        val decision = controller.onSensorUpright()

        assertEquals(PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None), decision)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)
        assertFalse(controller.state.value.manualPortraitHold)
    }

    @Test
    fun releaseClearsManualPortraitHold() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.onOrientationChanged(true, isMultiWindow = false)
        controller.exitFullscreen(isMultiWindow = false)
        assertTrue(controller.state.value.manualPortraitHold)

        controller.release()

        assertFalse(controller.state.value.manualPortraitHold)
    }

    @Test
    fun renderedFirstFrameMarksStateAndResetsOnEpisodeChange() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.start(listOf(line1, line2), 0, 0)
        controller.attach(fake.player)
        assertFalse(controller.state.value.hasRenderedFirstFrame)

        fake.emitRenderedFirstFrame()
        assertTrue(controller.state.value.hasRenderedFirstFrame)

        controller.selectEpisode(1)
        assertFalse(controller.state.value.hasRenderedFirstFrame)
    }

    @Test
    fun setVolumeAndBrightnessUpdateState() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        assertEquals(1f, controller.state.value.volume, 0f)
        assertTrue(controller.state.value.brightness.isNaN())

        controller.setVolume(0.35f)
        controller.setBrightness(0.55f)

        assertEquals(0.35f, controller.state.value.volume, 0f)
        assertEquals(0.55f, controller.state.value.brightness, 0f)
    }

    @Test
    fun togglePlayPauseDelegatesToPlayerAndReflectsState() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.attach(fake.player)

        controller.togglePlayPause()
        assertTrue(fake.playing)
        assertTrue(fake.calls.contains("play"))
        assertTrue(controller.state.value.isPlaying)

        controller.togglePlayPause()
        assertFalse(fake.playing)
        assertTrue(fake.calls.contains("pause"))
        assertFalse(controller.state.value.isPlaying)
    }

    @Test
    fun seekToClampsToDurationAndDelegates() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer(durationMs = 10_000)
        controller.attach(fake.player)

        controller.seekTo(60_000)
        assertEquals(10_000, fake.positionMs)
        assertEquals(10_000, controller.state.value.positionMs)

        controller.seekTo(-100)
        assertEquals(0, fake.positionMs)
        assertEquals(0, controller.state.value.positionMs)
    }

    @Test
    fun refreshProgressReadsPlayerPositionAndDuration() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer(durationMs = 42_000, positionMs = 12_345)
        controller.attach(fake.player)

        controller.refreshProgress()

        assertEquals(42_000, controller.state.value.durationMs)
        assertEquals(12_345, controller.state.value.positionMs)
    }

    @Test
    fun playerListenerEventsUpdatePlaybackState() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.attach(fake.player)

        fake.emitIsPlaying(true)
        assertTrue(controller.state.value.isPlaying)

        fake.emitPlaybackState(Player.STATE_BUFFERING)
        assertTrue(controller.state.value.buffering)

        fake.emitPlaybackState(Player.STATE_READY)
        assertFalse(controller.state.value.buffering)

        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)
        assertFalse(controller.state.value.buffering)
    }

    @Test
    fun playbackFailureStillEntersErrorStateAndRetrySwitchesLine() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 1)

        controller.onPlaybackFailed()
        assertTrue(controller.state.value.showError)
        assertFalse(controller.state.value.allLinesFailed)

        controller.retryAndSwitchLine()
        assertFalse(controller.state.value.showError)
        assertEquals(1, controller.state.value.lineIndex)
        assertEquals("https://b/1.m3u8", controller.state.value.currentEpisode?.url)
    }

    @Test
    fun selectEpisodeLoadsNewUrlImmediatelyAndNotifiesCast() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount

        controller.selectEpisode(1)

        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals("https://a/2.m3u8", controller.state.value.currentEpisode?.url)
        assertEquals("https://a/2.m3u8", fake.mediaUrls.last())
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertEquals("https://a/2.m3u8", cast.state.value.mediaUrl)
        assertEquals("第02集 · 线路1", cast.state.value.title)
        assertTrue(fake.playWhenReady)
    }

    @Test
    fun selectLineKeepsSameNamedEpisodeAndLoadsNewLineUrl() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine, shortLine), 0, 1)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount

        controller.selectLine(1)

        assertEquals(1, controller.state.value.lineIndex)
        assertEquals(1, controller.state.value.episodeIndex) // 第02集同名集保持选中
        assertEquals("https://b/2.m3u8", controller.state.value.currentEpisode?.url)
        assertEquals("https://b/2.m3u8", fake.mediaUrls.last())
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertEquals("https://b/2.m3u8", cast.state.value.mediaUrl)
        assertEquals("第02集 · 线路二", cast.state.value.title)
    }

    @Test
    fun selectLineWithoutSameEpisodeFallsBackToFirstEpisode() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine, shortLine), 0, 1)
        controller.attach(fake.player)

        controller.selectLine(2)

        assertEquals(2, controller.state.value.lineIndex)
        assertEquals(0, controller.state.value.episodeIndex) // 线路三没有"第02集"→ 退回第 0 集
        assertEquals("https://c/1.m3u8", controller.state.value.currentEpisode?.url)
        assertEquals("https://c/1.m3u8", fake.mediaUrls.last())
        assertEquals("https://c/1.m3u8", cast.state.value.mediaUrl)
        assertEquals("第01集 · 线路三", cast.state.value.title)
    }

    @Test
    fun switchingLineMarksActiveCastAsStaleWithNewMediaInfo() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        controller.start(listOf(line1, multiLine), 0, 0)
        cast.open()
        cast.castTo(tv)
        assertTrue(cast.state.value.castConnected)
        assertEquals("https://a/1.m3u8", cast.state.value.active?.url)

        controller.selectLine(1)

        val castState = cast.state.value
        assertEquals("https://b/1.m3u8", castState.mediaUrl)
        assertEquals("第01集 · 线路二", castState.title)
        assertTrue(castState.needsRecast) // 电视上仍是旧线路，提示重新投屏
        assertEquals("https://a/1.m3u8", castState.active?.url)
    }

    @Test
    fun selectingCurrentEpisodeOrLineDoesNotReload() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount

        controller.selectEpisode(0)
        controller.selectLine(0)

        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals(listOf("https://a/1.m3u8"), fake.mediaUrls)
    }

    @Test
    fun outOfRangeOrEmptyLineSelectionsAreIgnored() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, emptyLine), 0, 0)
        controller.attach(fake.player)
        val before = controller.state.value
        val preparesBefore = fake.prepareCount

        controller.selectEpisode(99)
        controller.selectEpisode(-1)
        controller.selectLine(5)
        controller.selectLine(-1)
        controller.selectLine(1) // 空线路没有可播的集

        assertEquals(before, controller.state.value)
        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals("https://a/1.m3u8", cast.state.value.mediaUrl)
    }

    @Test
    fun selectingEpisodeOrLineClearsPlaybackError() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 1)
        controller.attach(fake.player)

        controller.onPlaybackFailed()
        assertTrue(controller.state.value.showError)
        controller.selectEpisode(1) // 重新尝试同一集
        assertFalse(controller.state.value.showError)
        assertEquals("https://a/2.m3u8", fake.mediaUrls.last())

        controller.onPlaybackFailed()
        assertTrue(controller.state.value.showError)
        controller.selectLine(1) // 手动换到另一条线路
        assertFalse(controller.state.value.showError)
        assertEquals(1, controller.state.value.lineIndex)
        assertEquals("https://b/2.m3u8", fake.mediaUrls.last())
    }

    @Test
    fun panelOpenKeepsControlsVisibleUntilClosedAndClosesOnEpisodePick() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)

        controller.togglePanel()
        assertTrue(controller.state.value.panelVisible)
        assertTrue(controller.state.value.controlsVisible)

        // 面板打开时自动隐藏与单击画面都不能隐藏控制层
        controller.hideControls()
        assertTrue(controller.state.value.controlsVisible)
        controller.toggleControls()
        assertTrue(controller.state.value.controlsVisible)

        controller.closePanel()
        assertFalse(controller.state.value.panelVisible)
        assertTrue(controller.state.value.controlsVisible)
        controller.hideControls()
        assertFalse(controller.state.value.controlsVisible)

        // 打开面板后选集：面板自动收起，控制层保持可见等待自动隐藏重新计时
        controller.togglePanel()
        controller.selectEpisode(1)
        assertFalse(controller.state.value.panelVisible)
        assertTrue(controller.state.value.controlsVisible)
    }

    @Test
    fun lockingClosesPanelAndPanelCannotOpenWhileLocked() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, multiLine), 0, 0)

        controller.openPanel()
        assertTrue(controller.state.value.panelVisible)
        controller.toggleLock()
        assertTrue(controller.state.value.locked)
        assertFalse(controller.state.value.panelVisible)

        controller.togglePanel()
        assertFalse(controller.state.value.panelVisible)
    }

    // ---- 自动下一集与播放结束（issue #33） ----

    @Test
    fun autoNextAdvancesOnPlaybackEndedAndReloadsNextMedia() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount

        fake.emitPlaybackState(Player.STATE_ENDED)

        val state = controller.state.value
        assertEquals(0, state.lineIndex)
        assertEquals(1, state.episodeIndex)
        assertEquals("https://a/2.m3u8", state.currentEpisode?.url)
        assertFalse(state.playbackEnded)
        assertTrue(state.endHandled)
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertEquals("https://a/2.m3u8", fake.mediaUrls.last())
        assertTrue(fake.playWhenReady)
        assertEquals("https://a/2.m3u8", cast.state.value.mediaUrl)
        assertEquals("第02集 · 线路1", cast.state.value.title)
    }

    @Test
    fun repeatedEndedEventsDoNotDoubleAdvanceAndLastEpisodeStops() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(multiLine), 0, 0)
        controller.attach(fake.player)

        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(1, controller.state.value.episodeIndex)
        val preparesAfterFirst = fake.prepareCount
        val mediaAfterFirst = fake.mediaUrls.toList()

        // 同一集的重复结束事件被忽略，不会连跳到第 03 集
        fake.emitPlaybackState(Player.STATE_ENDED)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals(preparesAfterFirst, fake.prepareCount)
        assertEquals(mediaAfterFirst, fake.mediaUrls)

        // 新一集真正开始播放后，再次播完可继续自动下一集
        fake.emitIsPlaying(true)
        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(2, controller.state.value.episodeIndex)
        assertEquals("https://b/3.m3u8", controller.state.value.currentEpisode?.url)
        assertEquals("https://b/3.m3u8", fake.mediaUrls.last())
        val preparesAfterSecond = fake.prepareCount

        // 最后一集播完：进入结束态，不循环、不重载
        fake.emitIsPlaying(true)
        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(2, controller.state.value.episodeIndex)
        assertTrue(controller.state.value.playbackEnded)
        assertTrue(controller.state.value.controlsVisible)
        assertEquals(preparesAfterSecond, fake.prepareCount)
        assertEquals("https://b/3.m3u8", fake.mediaUrls.last())

        // 结束态下重复的结束事件不再重载
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(preparesAfterSecond, fake.prepareCount)
        assertEquals(2, controller.state.value.episodeIndex)
    }

    @Test
    fun lastEpisodeEndedShowsEndedWithoutLoopingOrReloading() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 1) // 线路1第02集 = 最后一集
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount
        val mediaBefore = fake.mediaUrls.toList()

        fake.emitPlaybackState(Player.STATE_ENDED)

        val state = controller.state.value
        assertEquals(0, state.lineIndex)
        assertEquals(1, state.episodeIndex)
        assertEquals("https://a/2.m3u8", state.currentEpisode?.url)
        assertTrue(state.playbackEnded)
        assertTrue(state.endHandled)
        assertFalse(state.isPlaying)
        assertTrue(state.controlsVisible)
        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals(mediaBefore, fake.mediaUrls)
        assertEquals("https://a/2.m3u8", cast.state.value.mediaUrl) // 仍停留在本集
    }

    @Test
    fun autoNextDisabledShowsEndedWithoutAdvancingOrReloading() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val store = InMemoryUserDataStore(UserData(autoNextEpisode = false))
        val controller = PlayerController(cast, store, scope)
        val fake = FakePlayer()
        controller.start(listOf(multiLine), 0, 0)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount
        val mediaBefore = fake.mediaUrls.toList()
        assertFalse(controller.state.value.autoNextEpisode)

        fake.emitPlaybackState(Player.STATE_ENDED)

        val state = controller.state.value
        assertEquals(0, state.episodeIndex) // 不自动切集
        assertEquals("https://b/1.m3u8", state.currentEpisode?.url)
        assertTrue(state.playbackEnded)
        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals(mediaBefore, fake.mediaUrls)
    }

    @Test
    fun autoNextPreferencePersistsAndRestoresAfterRestart() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = InMemoryUserDataStore()
        val controller = controller(store, scope)
        controller.start(listOf(line1), 0, 0)
        assertTrue(controller.state.value.autoNextEpisode) // 默认开启

        controller.setAutoNextEpisode(false)

        assertFalse(controller.state.value.autoNextEpisode)
        assertFalse(store.read().autoNextEpisode)

        // 下次进入播放页（新控制器实例，同一份持久化）保持关闭
        val restarted = controller(store, scope)
        restarted.start(listOf(line1), 0, 0)
        assertFalse(restarted.state.value.autoNextEpisode)

        // 重新开启后同样持久化并在下次启动保持开启
        restarted.setAutoNextEpisode(true)
        assertTrue(restarted.state.value.autoNextEpisode)
        assertTrue(store.read().autoNextEpisode)
        val restartedAgain = controller(store, scope)
        restartedAgain.start(listOf(line1), 0, 0)
        assertTrue(restartedAgain.state.value.autoNextEpisode)
    }

    @Test
    fun replayRestartsCurrentEpisodeAndAllowsEndingAgain() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer(durationMs = 10_000, positionMs = 10_000)
        controller.start(listOf(line1), 0, 1)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)
        assertEquals(1, controller.state.value.episodeIndex)

        controller.replay()

        val replayed = controller.state.value
        assertFalse(replayed.playbackEnded)
        assertFalse(replayed.endHandled)
        assertTrue(replayed.isPlaying)
        assertEquals(0L, replayed.positionMs)
        assertEquals(1, replayed.episodeIndex)
        assertEquals("https://a/2.m3u8", replayed.currentEpisode?.url)
        assertEquals(0L, fake.positionMs)
        assertTrue(fake.playing)
        assertTrue(fake.calls.contains("seekTo"))

        // 重播后再次播完：重新进入结束态（不是被去重标记吞掉）
        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)
    }

    @Test
    fun togglePlayPauseAfterEndedRestartsCurrentEpisodeAndReArmsEnded() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        val fake = FakePlayer(durationMs = 10_000, positionMs = 10_000)
        controller.start(listOf(line1), 0, 1)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)

        controller.togglePlayPause()

        assertTrue(controller.state.value.isPlaying)
        assertFalse(controller.state.value.playbackEnded)
        assertEquals(0L, fake.positionMs)
        assertTrue(fake.playing)

        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)
    }

    @Test
    fun manualEpisodeSwitchAfterEndedClearsEndedAndAutoNextUsesNewPosition() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1), 0, 1) // 最后一集
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)

        controller.selectEpisode(0)

        assertEquals(0, controller.state.value.episodeIndex)
        assertFalse(controller.state.value.playbackEnded)
        assertFalse(controller.state.value.endHandled)
        assertEquals("https://a/1.m3u8", fake.mediaUrls.last())

        // 新位置第 01 集播完：自动切到第 02 集
        fake.emitIsPlaying(true)
        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals("https://a/2.m3u8", fake.mediaUrls.last())
    }

    @Test
    fun manualLineSwitchAfterEndedClearsEndedAndAutoNextWorksOnNewLine() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(shortLine, multiLine), 0, 0) // 线路三只有一集
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)

        controller.selectLine(1)

        assertEquals(1, controller.state.value.lineIndex)
        assertEquals(0, controller.state.value.episodeIndex)
        assertFalse(controller.state.value.playbackEnded)
        assertFalse(controller.state.value.endHandled)
        assertEquals("https://b/1.m3u8", fake.mediaUrls.last())

        fake.emitIsPlaying(true)
        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertEquals(1, controller.state.value.lineIndex)
        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals("https://b/2.m3u8", fake.mediaUrls.last())
    }

    // ---- 投屏与本地播放共存（issue #35） ----

    @Test
    fun castingPausesLocalPlaybackAndStoppingResumesIt() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        assertTrue(fake.playing)

        // 真实流程：投屏成功 → 页面观察 castConnected 变化并通知控制器
        cast.open()
        cast.castTo(tv)
        assertTrue(cast.state.value.castConnected)
        controller.onCastActiveChanged(cast.state.value.castConnected)

        assertTrue(controller.state.value.castActive)
        assertFalse(controller.state.value.isPlaying)
        assertFalse(fake.playing)
        assertFalse(fake.playWhenReady)
        assertTrue(fake.calls.contains("pause"))

        cast.stop()
        controller.onCastActiveChanged(cast.state.value.castConnected)

        assertFalse(controller.state.value.castActive)
        assertTrue(controller.state.value.isPlaying)
        assertTrue(fake.playing)
        assertEquals(CastStopHint.Resumed, controller.state.value.castStopHint)
    }

    @Test
    fun stoppingCastAfterPausedPlaybackKeepsPausedAndShowsCanResumeHint() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)

        controller.onCastActiveChanged(true)
        assertTrue(fake.calls.contains("pause"))
        assertFalse(fake.playing)

        controller.onCastActiveChanged(false)

        assertFalse(fake.calls.contains("play"))
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)

        controller.dismissCastStopHint()
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)
    }

    @Test
    fun switchingEpisodeWhileCastingPreparesNewMediaPausedAndResumesOnStop() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        cast.open()
        cast.castTo(tv)
        controller.onCastActiveChanged(cast.state.value.castConnected)
        val preparesBefore = fake.prepareCount

        controller.selectEpisode(1)

        assertEquals("https://a/2.m3u8", fake.mediaUrls.last())
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertFalse(fake.playWhenReady)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(controller.state.value.castActive)
        // 既有语义：切换线路/集后投屏媒体变化标记为过期，等待用户重新投屏
        assertTrue(cast.state.value.needsRecast)

        cast.stop()
        controller.onCastActiveChanged(cast.state.value.castConnected)

        assertTrue(fake.playing)
        assertTrue(fake.playWhenReady)
        assertTrue(controller.state.value.isPlaying)
        assertEquals(CastStopHint.Resumed, controller.state.value.castStopHint)
    }

    @Test
    fun switchingLineWhileCastingKeepsLocalPausedAndKeepsCastStaleSemantics() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        cast.open()
        cast.castTo(tv)
        controller.onCastActiveChanged(cast.state.value.castConnected)

        controller.selectLine(1)

        assertEquals("https://b/1.m3u8", fake.mediaUrls.last())
        assertFalse(fake.playWhenReady)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertEquals("https://b/1.m3u8", cast.state.value.mediaUrl)
        assertTrue(cast.state.value.needsRecast)
        assertEquals("https://a/1.m3u8", cast.state.value.active?.url)

        cast.stop()
        controller.onCastActiveChanged(cast.state.value.castConnected)
        assertTrue(fake.playing)
    }

    @Test
    fun castingDuringPlaybackFailureDoesNotAutoPlayAfterStop() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        controller.onCastActiveChanged(true)
        controller.onPlaybackFailed()
        assertTrue(controller.state.value.showError)

        controller.onCastActiveChanged(false)

        assertFalse(fake.calls.contains("play"))
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(controller.state.value.showError)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)
    }

    @Test
    fun stopCastAfterPlaybackEndedDoesNotAutoPlay() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1), 0, 1)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)

        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)

        assertFalse(fake.calls.contains("play"))
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(controller.state.value.playbackEnded)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)
    }

    @Test
    fun togglePlayPauseDuringCastDoesNotStartLocalPlayback() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        controller.onCastActiveChanged(true)
        val callsBefore = fake.calls.size

        controller.togglePlayPause()

        assertEquals(callsBefore, fake.calls.size)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(controller.state.value.castActive)

        // 停止投屏后按投屏前的播放状态恢复
        controller.onCastActiveChanged(false)
        assertTrue(fake.playing)
        assertTrue(controller.state.value.isPlaying)
    }

    @Test
    fun manualPlayAfterCastStopsClearsCanResumeHint() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)

        controller.togglePlayPause()

        assertTrue(fake.playing)
        assertTrue(controller.state.value.isPlaying)
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)
    }

    @Test
    fun newPlaybackStartedWhileCastConnectedLoadsPausedUntilCastStops() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        cast.onMediaChanged("https://a/1.m3u8", "第01集 · 线路1")
        cast.open()
        cast.castTo(tv)
        assertTrue(cast.state.value.castConnected)

        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)

        assertTrue(controller.state.value.castActive)
        assertFalse(fake.playWhenReady)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)

        // 页面首次组合通知当前已投屏：幂等，不误记为"投屏前在播"
        controller.onCastActiveChanged(true)
        cast.stop()
        controller.onCastActiveChanged(cast.state.value.castConnected)

        assertFalse(fake.calls.contains("play"))
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)

        controller.togglePlayPause()
        assertTrue(fake.playing)
        assertTrue(controller.state.value.isPlaying)
    }

    @Test
    fun replayDuringCastSeeksWithoutStartingLocalPlayback() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = PlayerController(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer(durationMs = 10_000, positionMs = 10_000)
        controller.start(listOf(line1), 0, 1)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_ENDED)
        controller.onCastActiveChanged(true)

        controller.replay()

        assertEquals(0L, fake.positionMs)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertFalse(controller.state.value.playbackEnded)

        controller.onCastActiveChanged(false)

        assertFalse(fake.calls.contains("play"))
        assertFalse(fake.playing)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)
    }

    /** 动态代理实现 media3 [Player]：只实现控制器会调用的方法并记录调用。 */
    private class FakePlayer(
        var durationMs: Long = 0L,
        var positionMs: Long = 0L,
    ) {
        var playing = false
        var playbackState = Player.STATE_IDLE
        var playbackSpeed = 1f
        var playWhenReady = false
        var prepareCount = 0
        val calls = mutableListOf<String>()
        val mediaUrls = mutableListOf<String>()
        private val listeners = mutableListOf<Player.Listener>()

        val player: Player = Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "addListener" -> {
                    listeners += args[0] as Player.Listener
                    null
                }
                "removeListener" -> {
                    listeners -= args[0] as Player.Listener
                    null
                }
                "isPlaying" -> playing
                "getPlaybackState" -> playbackState
                "getDuration" -> durationMs
                "getCurrentPosition" -> positionMs
                "play" -> {
                    calls += "play"
                    playing = true
                    playWhenReady = true
                    null
                }
                "pause" -> {
                    calls += "pause"
                    playing = false
                    playWhenReady = false
                    null
                }
                "stop" -> {
                    calls += "stop"
                    playing = false
                    null
                }
                "prepare" -> {
                    calls += "prepare"
                    prepareCount++
                    null
                }
                "seekTo" -> {
                    calls += "seekTo"
                    positionMs = args[0] as Long
                    null
                }
                "setPlaybackSpeed" -> {
                    val speed = args[0] as Float
                    calls += "setPlaybackSpeed:$speed"
                    playbackSpeed = speed
                    null
                }
                "getPlaybackSpeed" -> playbackSpeed
                "setPlayWhenReady" -> {
                    playWhenReady = args[0] as Boolean
                    null
                }
                "getPlayWhenReady" -> playWhenReady
                "setMediaItem" -> {
                    calls += "setMediaItem"
                    val item = args[0] as MediaItem
                    mediaUrls += item.mediaId
                    null
                }
                "release" -> null
                "toString" -> "FakePlayer"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args[0]
                else -> defaultValue(method.returnType)
            }
        } as Player

        fun emitIsPlaying(value: Boolean) {
            playing = value
            listeners.toList().forEach { it.onIsPlayingChanged(value) }
        }

        fun emitPlaybackState(state: Int) {
            playbackState = state
            listeners.toList().forEach { it.onPlaybackStateChanged(state) }
        }

        fun emitRenderedFirstFrame() {
            listeners.toList().forEach { it.onRenderedFirstFrame() }
        }

        fun emitError() {
            val error = androidx.media3.common.PlaybackException(
                "test",
                null,
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            )
            listeners.toList().forEach { it.onPlayerError(error) }
        }

        private fun defaultValue(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            java.lang.Short.TYPE -> 0.toShort()
            java.lang.Byte.TYPE -> 0.toByte()
            java.lang.Character.TYPE -> '\u0000'
            else -> null
        }
    }
}
