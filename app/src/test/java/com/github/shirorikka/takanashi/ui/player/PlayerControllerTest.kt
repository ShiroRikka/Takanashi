package com.github.shirorikka.takanashi.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.data.cast.DlnaCastApi
import com.github.shirorikka.takanashi.data.cast.RelayProxy
import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.PlayRecord
import com.github.shirorikka.takanashi.data.user.PlayProgress
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.data.user.UserDataStore
import com.github.shirorikka.takanashi.ui.cast.CastController
import com.github.shirorikka.takanashi.ui.cast.CastMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
    private val movie = PlaybackMovieInfo(
        ruleId = "https://api.example.com",
        vodId = "vod-1",
        title = "测试影片",
        posterUrl = "https://img.example.com/1.jpg",
        year = "2024",
        remarks = "更新至2集",
    )

    private fun savedRecord(positionMs: Long = 120_000L) = PlayRecord(
        ruleId = movie.ruleId,
        vodId = movie.vodId,
        title = movie.title,
        posterUrl = movie.posterUrl,
        year = movie.year,
        remarks = movie.remarks,
        lineIndex = 0,
        lineName = "线路1",
        episodeIndex = 0,
        episodeName = "第01集",
        positionMs = positionMs,
        durationMs = 1_000_000L,
        completed = false,
        updatedAtMillis = 500L,
    )

    /** 经全屏键 + 横屏配置进入横屏全屏（规格 §3.2：全屏键是唯一入口）。 */
    private fun PlayerController.enterFullscreen() {
        onFullscreenKey()
        onOrientationChanged(isLandscape = true)
        assertEquals(PlayerPhase.Fullscreen, state.value.phase)
    }

    private fun controller(
        store: UserDataStore,
        scope: CoroutineScope,
        adFilterPreference: AdFilterPreference? = null,
    ): PlayerController = PlayerController(
        castController = CastController(
            castApi = object : DlnaCastApi {
                override fun discover(timeoutMillis: Long) = flowOf(emptyList<CastDevice>())
                override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean = false
                override suspend fun stop(): Boolean = true
                override suspend fun idle() = Unit
            },
            relayProxy = object : RelayProxy {
                override suspend fun proxyUrlFor(mediaUrl: String, onAdFiltered: ((Int) -> Unit)?): String? = null
                override fun stop() = Unit
            },
            scope = scope,
        ),
        userDataStore = store,
        scope = scope,
        adFilterPreference = adFilterPreference ?: AdFilterPreference(store, scope),
    )

    /** 注入投屏控制器的测试构造：显式共享同一 [AdFilterPreference] 真源（不做隐式默认）。 */
    private fun controller(
        cast: CastController,
        store: UserDataStore,
        scope: CoroutineScope,
    ): PlayerController = PlayerController(
        castController = cast,
        userDataStore = store,
        scope = scope,
        adFilterPreference = AdFilterPreference(store, scope),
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
            override suspend fun proxyUrlFor(mediaUrl: String, onAdFiltered: ((Int) -> Unit)?): String? = null
            override fun stop() = Unit
        },
        scope = scope,
    )

    @Test
    fun playPageEpisodeUrlGetsIndexM3u8FallbackForPlayerAndCast() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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

    /** 投屏 Sheet 直投说明读取同一份广告过滤开关：外部切换后播放页控制器立即可见。 */
    @Test
    fun adFilterEnabledReflectsInjectedPreference() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = InMemoryUserDataStore()
        val preference = AdFilterPreference(store, scope)
        val controller = PlayerController(
            castController = castController(scope),
            userDataStore = store,
            scope = scope,
            adFilterPreference = preference,
        )

        assertTrue(controller.adFilterEnabled.value)
        preference.setEnabled(false)
        assertFalse(controller.adFilterEnabled.value)
        assertFalse(store.read().adFilterEnabled)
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
        controller.enterFullscreen()
        controller.toggleLock()
        assertTrue(controller.state.value.locked)

        // 单线路失败（错误覆盖层出现）→ 自动解锁
        controller.onPlaybackFailed()
        assertTrue(controller.state.value.showError)
        assertFalse(controller.state.value.locked)

        // 全部线路失败 → 自动解锁
        controller.start(listOf(line1), 0, 0)
        controller.enterFullscreen()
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
        ended.enterFullscreen()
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
        exited.enterFullscreen()
        exited.toggleLock()
        assertTrue(exited.state.value.locked)
        exited.exitFullscreen()
        assertFalse(exited.state.value.locked)

        val rotated = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        rotated.start(listOf(line1, line2), 0, 0)
        rotated.enterFullscreen()
        rotated.toggleLock()
        rotated.onOrientationChanged(false)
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
        controller.enterFullscreen()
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
        controller.enterFullscreen()
        controller.exitFullscreen()
        controller.onFirstFrameRendered()
        controller.setVolume(0.3f)
        controller.setBrightness(0.6f)
        controller.toggleLock()
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)
        assertTrue(controller.state.value.hasRenderedFirstFrame)
        assertTrue(controller.state.value.locked)

        controller.start(listOf(line1, line2), 0, 0)

        val reset = controller.state.value
        assertEquals(PlayerPhase.Inline, reset.phase)
        assertFalse(reset.locked)
        assertTrue(reset.controlsVisible)
        assertFalse(reset.hasRenderedFirstFrame)
        assertEquals(1f, reset.volume, 0f)
        assertTrue(reset.brightness.isNaN())
    }

    @Test
    fun inlineLandscapeConfigStaysInlineUntilFullscreenKey() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        // 进页首帧读到横屏配置（横握进页）：只确认方向，不自动进全屏
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        // 内嵌下点全屏键才请求横屏并进入等待横屏
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            controller.onFullscreenKey(),
        )
        assertEquals(PlayerPhase.AwaitingLandscape, controller.state.value.phase)

        // 横屏配置到达 → Fullscreen；退出全屏请求竖屏
        assertEquals(
            PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true),
        )
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait),
            controller.exitFullscreen(),
        )
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)
    }

    @Test
    fun fullscreenKeyEntersLandscapeThenExitsPortrait() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        // 竖屏（Inline）点全屏键：请求横屏
        val toLandscape = controller.onFullscreenKey()
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            toLandscape,
        )
        assertEquals(PlayerPhase.AwaitingLandscape, controller.state.value.phase)

        // 配置横屏到达：落到 Fullscreen
        val landscapeConfig = controller.onOrientationChanged(isLandscape = true)
        assertEquals(PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None), landscapeConfig)
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)

        // 横屏全屏点全屏键：请求竖屏
        val toPortrait = controller.onFullscreenKey()
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait),
            toPortrait,
        )
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)

        // 配置竖屏到达：Collapsing → 同 handler 补 CollapseFinished → Inline
        val collapsing = controller.onOrientationChanged(isLandscape = false)
        assertEquals(PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None), collapsing)
        assertEquals(PlayerPhase.Collapsing, controller.state.value.phase)
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onCollapseFinished(),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
    }

    @Test
    fun fullscreenKeyWhileCollapsingReentersLandscape() = runTest {
        val controller = controller(
            InMemoryUserDataStore(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.start(listOf(line1, line2), 0, 0)
        controller.enterFullscreen() // Fullscreen
        controller.exitFullscreen() // AwaitingPortrait
        controller.onOrientationChanged(false) // Collapsing
        assertEquals(PlayerPhase.Collapsing, controller.state.value.phase)

        val decision = controller.onFullscreenKey()

        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            decision,
        )
        assertEquals(PlayerPhase.AwaitingLandscape, controller.state.value.phase)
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
            controller.onOrientationChanged(isLandscape = false),
        )
        // 横握进页/首帧横屏配置：不自动进全屏，保持 Inline
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
        // 重复横屏配置仍保持 Inline（只有全屏键能进全屏）
        assertEquals(
            PresentationDecision(PlayerPhase.Inline, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)
        // 点全屏键请求横屏，配置横屏到达后落到 Fullscreen
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingLandscape, OrientationRequest.Landscape),
            controller.onFullscreenKey(),
        )
        assertEquals(
            PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true),
        )
        assertEquals(PlayerPhase.Fullscreen, controller.state.value.phase)
        // 重复横屏幂等
        assertEquals(
            PresentationDecision(PlayerPhase.Fullscreen, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = true),
        )
        // 回到竖屏：Collapsing，重复竖屏保持 Collapsing，补 CollapseFinished 后 Inline
        assertEquals(
            PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = false),
        )
        assertEquals(
            PresentationDecision(PlayerPhase.Collapsing, OrientationRequest.None),
            controller.onOrientationChanged(isLandscape = false),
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
            controller.exitFullscreen(),
        )
        assertEquals(PlayerPhase.Inline, controller.state.value.phase)

        controller.enterFullscreen()
        val exit = controller.exitFullscreen()
        assertEquals(
            PresentationDecision(PlayerPhase.AwaitingPortrait, OrientationRequest.Portrait),
            exit,
        )
        assertEquals(PlayerPhase.AwaitingPortrait, controller.state.value.phase)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
    fun previousEpisodeAndNextEpisodeStepWithinCurrentLine() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 1, 0)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount

        controller.nextEpisode()

        assertEquals(1, controller.state.value.lineIndex) // 不跨线路
        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals("https://b/2.m3u8", controller.state.value.currentEpisode?.url)
        assertEquals("https://b/2.m3u8", fake.mediaUrls.last())
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertEquals("https://b/2.m3u8", cast.state.value.mediaUrl)
        assertEquals("第02集 · 线路二", cast.state.value.title)
        assertTrue(fake.playWhenReady)

        controller.previousEpisode()

        assertEquals(0, controller.state.value.episodeIndex)
        assertEquals("https://b/1.m3u8", controller.state.value.currentEpisode?.url)
        assertEquals("https://b/1.m3u8", fake.mediaUrls.last())
        assertEquals(preparesBefore + 2, fake.prepareCount)
        assertEquals("https://b/1.m3u8", cast.state.value.mediaUrl)
        assertEquals("第01集 · 线路二", cast.state.value.title)
    }

    @Test
    fun adjacentEpisodeKeysIgnoreOutOfRangeBoundaries() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1), 0, 0)
        controller.attach(fake.player)
        val preparesBefore = fake.prepareCount

        controller.previousEpisode() // 首集：忽略，不重载

        assertEquals(0, controller.state.value.episodeIndex)
        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals(1, fake.mediaUrls.size)

        controller.nextEpisode() // 切到末集（第 2 集）
        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals(preparesBefore + 1, fake.prepareCount)

        controller.nextEpisode() // 末集越界：忽略，不重载
        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals(preparesBefore + 1, fake.prepareCount)
    }

    @Test
    fun nextEpisodeWhileCastingPreparesPausedAndMarksCastStale() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        cast.open()
        cast.selectMode(CastMode.Direct)
        cast.castTo(tv)
        controller.onCastActiveChanged(cast.state.value.castConnected)
        val preparesBefore = fake.prepareCount

        controller.nextEpisode()

        assertEquals(1, controller.state.value.episodeIndex)
        assertEquals("https://a/2.m3u8", fake.mediaUrls.last())
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertFalse(fake.playWhenReady) // 只准备不播
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertTrue(controller.state.value.castActive)
        assertTrue(cast.state.value.needsRecast) // 不自动重投，chip 提示重新投屏
        assertEquals("https://a/1.m3u8", cast.state.value.active?.url)

        controller.previousEpisode()
        assertEquals(0, controller.state.value.episodeIndex)
        assertFalse(fake.playWhenReady)
        // 回到电视上正在投的同一集地址：needsRecast 随之清除，不触发任何自动重投
        assertFalse(cast.state.value.needsRecast)
    }

    @Test
    fun selectLineKeepsSameNamedEpisodeAndLoadsNewLineUrl() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cast = castController(scope)
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        controller.start(listOf(line1, multiLine), 0, 0)
        cast.open()
        cast.selectMode(CastMode.Direct)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, store, scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        assertTrue(fake.playing)

        // 真实流程：投屏成功 → 页面观察 castConnected 变化并通知控制器
        cast.open()
        cast.selectMode(CastMode.Direct)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        cast.open()
        cast.selectMode(CastMode.Direct)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.start(listOf(line1, multiLine), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        cast.open()
        cast.selectMode(CastMode.Direct)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        cast.selectMode(CastMode.Direct)
        cast.castTo(tv)
        assertTrue(cast.state.value.castConnected)

        val controller = controller(cast, InMemoryUserDataStore(), scope)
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
        val controller = controller(cast, InMemoryUserDataStore(), scope)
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

    // ---- 广告过滤：媒体加载代号、计数提示去重与单一槽位（issue #143） ----

    @Test
    fun mediaLoadGenerationIncrementsOnlyWhenMediaItemIsDispatched() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer()

        assertEquals(0L, controller.mediaLoadGeneration)

        // 未 start、没有可播集时 attach 不会下发媒体，代号不递增
        controller.attach(fake.player)
        assertEquals(0L, controller.mediaLoadGeneration)

        controller.start(listOf(line1, line2), 0, 0)
        assertEquals(1L, controller.mediaLoadGeneration)
        assertEquals(1, fake.mediaUrls.size)

        // 切集且地址变化：实际下发新 MediaItem，代号递增
        controller.selectEpisode(1)
        assertEquals(2L, controller.mediaLoadGeneration)
        assertEquals(2, fake.mediaUrls.size)

        // 重复选当前集被忽略，没有实际下发，不递增
        controller.selectEpisode(1)
        assertEquals(2L, controller.mediaLoadGeneration)

        // 重试同一集强制重建媒体源：递增
        controller.retryCurrent()
        assertEquals(3L, controller.mediaLoadGeneration)
        assertEquals(3, fake.mediaUrls.size)
    }

    @Test
    fun staleOnAdFilteredGenerationAndNonPositiveCountAreIgnored() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.attach(fake.player)
        controller.start(listOf(line1, line2), 0, 0)
        val firstGeneration = controller.mediaLoadGeneration

        controller.onAdFiltered(firstGeneration - 1, 3)
        assertNull(controller.state.value.adFilterHint)
        controller.onAdFiltered(firstGeneration + 1, 3)
        assertNull(controller.state.value.adFilterHint)
        controller.onAdFiltered(0L, 3)
        assertNull(controller.state.value.adFilterHint)

        controller.onAdFiltered(firstGeneration, 0)
        assertNull(controller.state.value.adFilterHint)
        controller.onAdFiltered(firstGeneration, -1)
        assertNull(controller.state.value.adFilterHint)

        // 切到下一集（新代号）后，旧代号的迟到回调不再提示
        controller.selectEpisode(1)
        controller.onAdFiltered(firstGeneration, 3)
        assertNull(controller.state.value.adFilterHint)
        controller.onAdFiltered(controller.mediaLoadGeneration, 4)
        assertEquals(4, controller.state.value.adFilterHint)
    }

    @Test
    fun onAdFilteredShowsHintOncePerGenerationAndRefreshDoesNotRepeat() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.attach(fake.player)
        controller.start(listOf(line1, line2), 0, 0)
        val generation = controller.mediaLoadGeneration

        controller.onAdFiltered(generation, 3)
        assertEquals(3, controller.state.value.adFilterHint)
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)

        // 同一代号内播放列表刷新/重复解析：不重复提示，也不改已有计数
        controller.onAdFiltered(generation, 2)
        assertEquals(3, controller.state.value.adFilterHint)
        controller.onAdFiltered(generation, 5)
        assertEquals(3, controller.state.value.adFilterHint)

        // 计时消失后，同一代号内再次回调（刷新）仍不重新提示
        controller.dismissAdFilterHint()
        assertNull(controller.state.value.adFilterHint)
        controller.onAdFiltered(generation, 3)
        assertNull(controller.state.value.adFilterHint)

        // 下一次实际下发（新代号）才可再次提示
        controller.selectEpisode(1)
        val nextGeneration = controller.mediaLoadGeneration
        assertTrue(nextGeneration > generation)
        controller.onAdFiltered(nextGeneration, 2)
        assertEquals(2, controller.state.value.adFilterHint)
    }

    @Test
    fun adFilterHintAndCastStopHintShareSingleSlot() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.attach(fake.player)
        controller.start(listOf(line1, line2), 0, 0)
        val generation = controller.mediaLoadGeneration

        // 开始/停止投屏（未在播）→ 停止投屏提示
        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)

        // 广告过滤提示顶掉停止投屏提示（同一槽位）
        controller.onAdFiltered(generation, 3)
        assertEquals(3, controller.state.value.adFilterHint)
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)

        // 新的停止投屏提示顶掉广告过滤提示
        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)
        assertNull(controller.state.value.adFilterHint)
    }

    @Test
    fun dismissPlayerHintAndOpenCastSheetClearHints() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.attach(fake.player)
        controller.start(listOf(line1, line2), 0, 0)

        controller.onAdFiltered(controller.mediaLoadGeneration, 3)
        assertEquals(3, controller.state.value.adFilterHint)

        // dismissPlayerHint 清空广告过滤提示（覆盖层出现时由页面调用）
        controller.dismissPlayerHint()
        assertNull(controller.state.value.adFilterHint)

        // 停止投屏提示存在时打开投屏 Sheet 立即清空
        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)
        controller.openCastSheet()
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)
        assertNull(controller.state.value.adFilterHint)

        // 广告过滤提示存在时打开投屏 Sheet 同样立即清空
        controller.onCastActiveChanged(true)
        controller.selectEpisode(1)
        val generation = controller.mediaLoadGeneration
        controller.onAdFiltered(generation, 2)
        assertEquals(2, controller.state.value.adFilterHint)
        controller.openCastSheet()
        assertNull(controller.state.value.adFilterHint)
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)
    }

    @Test
    fun startResetsHintsAndKeepsSharedAdFilterSwitch() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = InMemoryUserDataStore(UserData(adFilterEnabled = false))
        val preference = AdFilterPreference(store, scope)
        preference.start()
        assertFalse(preference.enabled.value)

        val controller = controller(store, scope, preference)
        assertFalse(controller.adFilterEnabled.value)
        assertFalse(controller.state.value.adFilterEnabled)

        val fake = FakePlayer()
        controller.attach(fake.player)
        controller.start(listOf(line1, line2), 0, 0)
        assertFalse(controller.state.value.adFilterEnabled)

        // 共享真源切换后播放页状态同步
        preference.setEnabled(true)
        assertTrue(controller.adFilterEnabled.value)
        assertTrue(controller.state.value.adFilterEnabled)

        // 再次进入播放页保留当前开关，但清空两种轻提示
        controller.onAdFiltered(controller.mediaLoadGeneration, 3)
        assertEquals(3, controller.state.value.adFilterHint)
        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)
        controller.onAdFiltered(controller.mediaLoadGeneration, 3)
        controller.start(listOf(line1, line2), 0, 0)
        assertTrue(controller.state.value.adFilterEnabled)
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)
        assertNull(controller.state.value.adFilterHint)
    }

    // ---- 中转投屏广告过滤回传与开关即时性（issue #146，规格 §2.8 / §2.6） ----

    /**
     * 中转投屏：代理侧过滤结果经 [CastController.adFilteredEvents] 到达播放页控制器，
     * 在同一轻提示槽位显示计数；与媒体加载代号无关（不会被本机解析器的代号去重挡住），
     * 并清掉槽位里可能存在的停止投屏提示。
     */
    @Test
    fun relayAdFilteredEventsShowAdFilterHintIndependentOfMediaLoadGeneration() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        var proxyCallback: ((Int) -> Unit)? = null
        val relay = object : RelayProxy {
            override suspend fun proxyUrlFor(
                mediaUrl: String,
                onAdFiltered: ((Int) -> Unit)?,
            ): String? {
                proxyCallback = onAdFiltered
                return "http://192.168.1.5:8765/relay/1"
            }

            override fun stop() = Unit
        }
        val castApi = object : DlnaCastApi {
            override fun discover(timeoutMillis: Long) = flowOf(listOf(tv))
            override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean = true
            override suspend fun stop(): Boolean = true
            override suspend fun idle() = Unit
        }
        val cast = CastController(castApi, relay, scope)
        val controller = controller(cast, InMemoryUserDataStore(), scope)
        val fake = FakePlayer()
        controller.attach(fake.player)
        controller.start(listOf(line1), 0, 0)
        val generationBeforeCast = controller.mediaLoadGeneration
        // 槽位里先放一个停止投屏提示，广告过滤提示应顶掉它
        controller.onCastActiveChanged(true)
        controller.onCastActiveChanged(false)
        assertEquals(CastStopHint.CanResume, controller.state.value.castStopHint)

        cast.selectMode(CastMode.Relay)
        cast.open()
        cast.state.first { !it.discovering }
        cast.castTo(tv)
        cast.state.first { !it.casting }
        assertTrue(cast.state.value.castConnected)
        val callback = proxyCallback
        assertTrue(callback != null)

        callback!!(2)
        testScheduler.advanceUntilIdle()

        assertEquals(2, controller.state.value.adFilterHint)
        assertEquals(CastStopHint.None, controller.state.value.castStopHint)
        assertEquals(generationBeforeCast, controller.mediaLoadGeneration)
    }

    /**
     * 中转投屏中切换广告过滤开关：只更新共享开关与播放页状态（供后续拉取/重新投屏读取），
     * 不自动重投、不再次请求代理、不改变当前投屏状态。
     */
    @Test
    fun togglingAdFilterDuringActiveRelayCastDoesNotRecastOrRequestProxyAgain() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = InMemoryUserDataStore()
        val preference = AdFilterPreference(store, scope)
        var proxyRequests = 0
        val relay = object : RelayProxy {
            override suspend fun proxyUrlFor(
                mediaUrl: String,
                onAdFiltered: ((Int) -> Unit)?,
            ): String? {
                proxyRequests++
                return "http://192.168.1.5:8765/relay/$proxyRequests"
            }

            override fun stop() = Unit
        }
        val castApi = object : DlnaCastApi {
            override fun discover(timeoutMillis: Long) = flowOf(listOf(tv))
            override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean = true
            override suspend fun stop(): Boolean = true
            override suspend fun idle() = Unit
        }
        val cast = CastController(castApi, relay, scope)
        val controller = PlayerController(
            castController = cast,
            userDataStore = store,
            scope = scope,
            adFilterPreference = preference,
        )
        controller.start(listOf(line1), 0, 0)
        cast.selectMode(CastMode.Relay)
        cast.open()
        cast.state.first { !it.discovering }
        cast.castTo(tv)
        val casted = cast.state.first { !it.casting }
        assertTrue(casted.castConnected)
        assertEquals(1, proxyRequests)
        val activeBefore = casted.active

        preference.setEnabled(false)

        assertFalse(controller.adFilterEnabled.value)
        assertFalse(controller.state.value.adFilterEnabled)
        assertEquals(1, proxyRequests)
        assertEquals(activeBefore, cast.state.value.active)
        assertEquals(casted, cast.state.value)
    }

    // ---- 广告过滤开关入口：单一真源同步与本机即时重载（issue #144） ----

    @Test
    fun setAdFilterEnabledDelegatesToSharedPreferenceAndSyncsState() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = InMemoryUserDataStore()
        val preference = AdFilterPreference(store, scope)
        val controller = controller(store, scope, preference)
        assertTrue(controller.adFilterEnabled.value)
        assertTrue(controller.state.value.adFilterEnabled)

        controller.setAdFilterEnabled(false)

        assertFalse(preference.enabled.value)
        assertFalse(controller.adFilterEnabled.value)
        assertFalse(controller.state.value.adFilterEnabled)
        assertFalse(store.read().adFilterEnabled)

        // 没有绑定播放器时只更新状态与偏好，不崩溃
        controller.setAdFilterEnabled(true)
        assertTrue(preference.enabled.value)
        assertTrue(controller.state.value.adFilterEnabled)
        assertTrue(store.read().adFilterEnabled)
    }

    @Test
    fun settingSameAdFilterValueDoesNotReloadLocalMedia() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        val preparesBefore = fake.prepareCount
        val mediaBefore = fake.mediaUrls.toList()

        controller.setAdFilterEnabled(true) // 与当前值相同：不重建媒体源

        assertTrue(controller.state.value.adFilterEnabled)
        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals(mediaBefore, fake.mediaUrls)
    }

    @Test
    fun togglingAdFilterWhilePlayingReloadsMediaSourceAndResumesAtSamePosition() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = InMemoryUserDataStore()
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.positionMs = 65_000L
        fake.emitIsPlaying(true)
        controller.refreshProgress()
        val preparesBefore = fake.prepareCount
        val generationBefore = controller.mediaLoadGeneration

        controller.setAdFilterEnabled(false)

        assertFalse(controller.adFilterEnabled.value)
        assertFalse(controller.state.value.adFilterEnabled)
        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertEquals("https://a/1.m3u8", fake.mediaUrls.last())
        assertEquals(generationBefore + 1, controller.mediaLoadGeneration)
        assertTrue(fake.playWhenReady)

        // 重载期间播放器先报告不再播放、随后新媒体源 READY
        fake.emitIsPlaying(false)
        fake.emitPlaybackState(Player.STATE_READY)

        assertEquals(65_000L, fake.seekTargets.last())
        assertEquals(65_000L, fake.positionMs)
        assertEquals(65_000L, controller.state.value.positionMs)
        // 原本在播：READY 并 seek 回原位置后继续播放
        assertTrue(fake.playing)
        assertTrue(fake.playWhenReady)
        assertTrue(controller.state.value.isPlaying)
    }

    @Test
    fun togglingAdFilterWhilePausedReloadsAndStaysPausedAtSamePosition() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.positionMs = 40_000L
        controller.refreshProgress()
        val preparesBefore = fake.prepareCount
        val callsBefore = fake.calls.size

        controller.setAdFilterEnabled(false)

        assertEquals(preparesBefore + 1, fake.prepareCount)
        assertFalse(fake.playWhenReady)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)

        fake.emitPlaybackState(Player.STATE_READY)

        assertEquals(40_000L, fake.seekTargets.last())
        assertEquals(40_000L, fake.positionMs)
        assertEquals(40_000L, controller.state.value.positionMs)
        // 原本暂停：READY 后仍保持暂停，不自动开始播放
        assertFalse(fake.playWhenReady)
        assertFalse(fake.playing)
        assertFalse(controller.state.value.isPlaying)
        assertFalse(fake.calls.drop(callsBefore).contains("play"))
    }

    @Test
    fun togglingAdFilterWhilePlayingDoesNotWriteTransientZeroProgress() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = CountingStore(UserData(playRecords = listOf(savedRecord(positionMs = 120_000L))))
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        assertEquals(120_000L, fake.positionMs)
        fake.emitIsPlaying(true)

        controller.setAdFilterEnabled(false)

        // setMediaItem 把播放器位置瞬时归零；播放器报告不再播放时不得把 0 写入播放记录
        assertEquals(0L, fake.positionMs)
        fake.emitIsPlaying(false)
        controller.refreshProgress()
        val savedDuringReload = store.read().playRecords.single()
        assertEquals(120_000L, savedDuringReload.positionMs)
        assertTrue(store.writtenRecords.flatten().none { it.positionMs == 0L })

        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)

        assertEquals(120_000L, fake.positionMs)
        assertEquals(120_000L, store.read().playRecords.single().positionMs)
        assertEquals(120_000L, controller.state.value.positionMs)
        assertTrue(fake.playing)
    }

    @Test
    fun togglingAdFilterWhileRelayCastingDoesNotRecastOrReloadLocalPlayback() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        var castRequests = 0
        val cast = CastController(
            castApi = object : DlnaCastApi {
                override fun discover(timeoutMillis: Long) = flowOf(listOf(tv))
                override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean {
                    castRequests++
                    return true
                }
                override suspend fun stop(): Boolean = true
                override suspend fun idle() = Unit
            },
            relayProxy = object : RelayProxy {
                override suspend fun proxyUrlFor(
                    mediaUrl: String,
                    onAdFiltered: ((Int) -> Unit)?,
                ): String? = "http://192.168.1.10:8080/proxy/$mediaUrl"
                override fun stop() = Unit
            },
            scope = scope,
        )
        val store = InMemoryUserDataStore()
        val preference = AdFilterPreference(store, scope)
        val controller = PlayerController(
            castController = cast,
            userDataStore = store,
            scope = scope,
            adFilterPreference = preference,
        )
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0)
        controller.attach(fake.player)
        fake.emitIsPlaying(true)
        cast.open()
        cast.selectMode(CastMode.Relay)
        cast.castTo(tv)
        assertTrue(cast.state.value.castConnected)
        controller.onCastActiveChanged(cast.state.value.castConnected)
        val preparesBefore = fake.prepareCount
        val mediaBefore = fake.mediaUrls.toList()
        val castUrlBefore = cast.state.value.active?.url
        val callsBeforeToggle = fake.calls.size
        assertEquals(1, castRequests)

        controller.setAdFilterEnabled(false)

        assertFalse(controller.state.value.adFilterEnabled)
        assertFalse(preference.enabled.value)
        // 中转投屏中不自动重投、不重载本地媒体；后续拉取/重新投屏才读新开关
        assertEquals(1, castRequests)
        assertEquals(castUrlBefore, cast.state.value.active?.url)
        assertFalse(cast.state.value.needsRecast)
        assertEquals(preparesBefore, fake.prepareCount)
        assertEquals(mediaBefore, fake.mediaUrls)
        assertEquals(callsBeforeToggle, fake.calls.size)
    }

    /**
     * 广告过滤重载期间出错（READY 不会到达）：清掉重载抑制标志，之后的进度保存不再被跳过
     * （退出/释放时保存最新位置，而非一直保留旧记录）。
     */
    @Test
    fun adFilterReloadFailureResetsSuppressionSoProgressIsSavedAfterError() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val store = CountingStore(UserData(playRecords = listOf(savedRecord(positionMs = 120_000L))))
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        assertEquals(120_000L, fake.positionMs)

        controller.setAdFilterEnabled(false)
        // setMediaItem 把位置瞬时归零；新源 READY 前播放出错
        assertEquals(0L, fake.positionMs)
        fake.positionMs = 30_000L
        fake.emitError()
        assertTrue(controller.state.value.showError)

        // 失败后仍能保存进度：释放时写入当前位置，而不是因重载标志粘滞继续跳过
        controller.release()
        assertEquals(30_000L, store.read().playRecords.single().positionMs)
    }

    /** 重载缓冲期间用户主动点播放：READY 后不覆盖用户的播放操作（仍保持播放）。 */
    @Test
    fun userResumeDuringAdFilterReloadIsNotOverriddenWhenReady() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(InMemoryUserDataStore(), scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(line1, line2), 0, 0)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.positionMs = 40_000L
        controller.refreshProgress()

        // 原本暂停：切换开关重载后仍为暂停
        controller.setAdFilterEnabled(false)
        assertFalse(fake.playWhenReady)
        assertFalse(fake.playing)

        // 重载缓冲期间用户主动点播放
        controller.togglePlayPause()
        assertTrue(fake.playing)
        assertTrue(fake.playWhenReady)
        assertTrue(controller.state.value.isPlaying)

        fake.emitPlaybackState(Player.STATE_READY)

        assertEquals(40_000L, fake.seekTargets.last())
        assertEquals(40_000L, fake.positionMs)
        // READY 后保持用户恢复的播放态，不重新暂停
        assertTrue(fake.playWhenReady)
        assertTrue(fake.playing)
        assertTrue(controller.state.value.isPlaying)
    }

    /** 计数包装的内存存储：回放每次写回后的播放记录，用于断言没有写入 0 进度。 */
    private class CountingStore(initial: UserData = UserData()) : UserDataStore {
        private val delegate = InMemoryUserDataStore(initial)
        val writtenRecords = mutableListOf<List<PlayRecord>>()

        override suspend fun read(): UserData = delegate.read()

        override suspend fun update(transform: (UserData) -> UserData): UserData =
            delegate.update(transform).also { writtenRecords += it.playRecords }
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
        val seekTargets = mutableListOf<Long>()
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
                    val target = args[0] as Long
                    seekTargets += target
                    positionMs = target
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
                    // 与真实播放器一致：换源后位置瞬时归零
                    positionMs = 0L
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
