package com.github.shirorikka.takanashi.ui.player

import com.github.shirorikka.takanashi.data.cast.CastDevice
import com.github.shirorikka.takanashi.data.cast.DlnaCastApi
import com.github.shirorikka.takanashi.data.cast.RelayProxy
import com.github.shirorikka.takanashi.data.detail.Episode
import com.github.shirorikka.takanashi.data.detail.PlayLine
import com.github.shirorikka.takanashi.data.user.AdFilterPreference
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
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
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 投屏与本地播放共存（issue #35）的纯状态机测试：
 * - 投屏开始：本地暂停并记住投屏前本地是否正在播放；
 * - 停止投屏：投屏前在播则恢复播放；原本暂停/失败/结束则保持暂停并提示可继续；
 * - 重复的投屏状态通知幂等，不覆盖"投屏前是否在播"的记录；
 * - 投屏期间本地不因结束/失败而自动恢复播放。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerCastCoexistenceLogicTest {

    private val lineA = PlayLine(
        name = "线路A",
        episodes = listOf(
            Episode("第01集", "https://a/1.m3u8"),
            Episode("第02集", "https://a/2.m3u8"),
        ),
    )
    private val lineB = PlayLine(
        name = "线路B",
        episodes = listOf(
            Episode("第01集", "https://b/1.m3u8"),
            Episode("第02集", "https://b/2.m3u8"),
        ),
    )

    private fun playing(episodeIndex: Int = 0): PlayerUiState =
        PlayerLogic.selectEpisode(PlayerUiState.from(listOf(lineA, lineB)), episodeIndex)
            .copy(isPlaying = true, buffering = false)

    @Test
    fun castStartPausesLocalPlaybackAndRemembersItWasPlaying() {
        val state = playing().copy(buffering = true)

        val outcome = PlayerLogic.onCastActiveChanged(state, castActive = true)

        assertTrue(outcome.state.castActive)
        assertTrue(outcome.state.wasPlayingBeforeCast)
        assertFalse(outcome.state.isPlaying)
        assertFalse(outcome.state.buffering)
        assertEquals(CastStopHint.None, outcome.state.castStopHint)
        assertEquals(CastLocalAction.Pause, outcome.localAction)
    }

    @Test
    fun castStopResumesPlaybackThatWasActiveBeforeCast() {
        val started = PlayerLogic.onCastActiveChanged(playing(), castActive = true).state

        val outcome = PlayerLogic.onCastActiveChanged(started, castActive = false)

        assertFalse(outcome.state.castActive)
        assertFalse(outcome.state.wasPlayingBeforeCast)
        assertTrue(outcome.state.isPlaying)
        assertEquals(CastStopHint.Resumed, outcome.state.castStopHint)
        assertEquals(CastLocalAction.Resume, outcome.localAction)
    }

    @Test
    fun castStopKeepsLocalPausedWhenItWasPausedBeforeAndHintsCanResume() {
        val paused = playing().copy(isPlaying = false)
        val started = PlayerLogic.onCastActiveChanged(paused, castActive = true)

        val stopped = PlayerLogic.onCastActiveChanged(started.state, castActive = false)

        assertEquals(CastLocalAction.Pause, started.localAction)
        assertFalse(started.state.wasPlayingBeforeCast)
        assertEquals(CastLocalAction.None, stopped.localAction)
        assertFalse(stopped.state.isPlaying)
        assertFalse(stopped.state.castActive)
        assertEquals(CastStopHint.CanResume, stopped.state.castStopHint)
    }

    @Test
    fun castStartWhileBufferingCountsAsPlayingIntentAndResumesOnStop() {
        val buffering = playing().copy(isPlaying = false, buffering = true)
        val started = PlayerLogic.onCastActiveChanged(buffering, castActive = true)

        val stopped = PlayerLogic.onCastActiveChanged(started.state, castActive = false)

        assertTrue(started.state.wasPlayingBeforeCast)
        assertFalse(started.state.buffering)
        assertEquals(CastLocalAction.Resume, stopped.localAction)
        assertTrue(stopped.state.isPlaying)
    }

    @Test
    fun repeatedCastActiveSignalIsIdempotentAndKeepsPlaybackMemory() {
        val started = PlayerLogic.onCastActiveChanged(playing(), castActive = true).state

        val again = PlayerLogic.onCastActiveChanged(started, castActive = true)

        assertEquals(started, again.state)
        assertEquals(CastLocalAction.None, again.localAction)
        assertTrue(again.state.wasPlayingBeforeCast)

        val stillIdle = PlayerLogic.onCastActiveChanged(playing().copy(castActive = false), castActive = false)
        assertEquals(playing().copy(castActive = false), stillIdle.state)
        assertEquals(CastLocalAction.None, stillIdle.localAction)
    }

    @Test
    fun castStopAfterFailureDoesNotAutoPlay() {
        val started = PlayerLogic.onCastActiveChanged(playing(), castActive = true).state
        val failed = PlayerLogic.markCurrentLineFailed(started)
        assertTrue(failed.showError)

        val stopped = PlayerLogic.onCastActiveChanged(failed, castActive = false)

        assertEquals(CastLocalAction.None, stopped.localAction)
        assertFalse(stopped.state.isPlaying)
        assertTrue(stopped.state.showError)
        assertEquals(CastStopHint.CanResume, stopped.state.castStopHint)
    }

    @Test
    fun castStopAfterAllLinesFailedDoesNotAutoPlay() {
        val started = PlayerLogic.onCastActiveChanged(playing(), castActive = true).state
        val failed = PlayerLogic.markCurrentLineFailed(started).copy(allLinesFailed = true, showError = false)

        val stopped = PlayerLogic.onCastActiveChanged(failed, castActive = false)

        assertEquals(CastLocalAction.None, stopped.localAction)
        assertFalse(stopped.state.isPlaying)
        assertTrue(stopped.state.allLinesFailed)
        assertEquals(CastStopHint.CanResume, stopped.state.castStopHint)
    }

    @Test
    fun castStopAfterPlaybackEndedDoesNotAutoPlay() {
        val started = PlayerLogic.onCastActiveChanged(playing(episodeIndex = 1), castActive = true).state
        val ended = PlayerLogic.onPlaybackEnded(started).state
        assertTrue(ended.playbackEnded)
        assertFalse(ended.isPlaying)

        val stopped = PlayerLogic.onCastActiveChanged(ended, castActive = false)

        assertEquals(CastLocalAction.None, stopped.localAction)
        assertFalse(stopped.state.isPlaying)
        assertTrue(stopped.state.playbackEnded)
        assertEquals(CastStopHint.CanResume, stopped.state.castStopHint)
    }

    @Test
    fun newCastStartClearsPreviousStopHint() {
        val started = PlayerLogic.onCastActiveChanged(playing(), castActive = true).state
        val stopped = PlayerLogic.onCastActiveChanged(started, castActive = false).state
        assertEquals(CastStopHint.Resumed, stopped.castStopHint)

        val restarted = PlayerLogic.onCastActiveChanged(stopped, castActive = true).state

        assertEquals(CastStopHint.None, restarted.castStopHint)
        assertTrue(restarted.castActive)
    }

    // ---- issue #94：投屏状态 chip 与轻提示胶囊 ----

    private val tv = CastDevice(
        id = "uuid:tv-1",
        name = "客厅电视",
        address = "192.168.1.10",
    )

    /** 脚本化 DLNA：发现返回 [devices]，投屏总是接受，并记录收到的地址。 */
    private class FakeDlnaCastApi(
        private val devices: List<CastDevice> = emptyList(),
    ) : DlnaCastApi {
        val castCalls = mutableListOf<Triple<CastDevice, String, String?>>()

        override fun discover(timeoutMillis: Long) = flowOf(devices)

        override suspend fun cast(device: CastDevice, url: String, title: String?): Boolean {
            castCalls += Triple(device, url, title)
            return true
        }

        override suspend fun stop(): Boolean = true

        override suspend fun idle() = Unit
    }

    private class FakeRelayProxy : RelayProxy {
        override suspend fun proxyUrlFor(mediaUrl: String, onAdFiltered: ((Int) -> Unit)?): String? = null
        override fun stop() = Unit
    }

    private fun kotlinx.coroutines.test.TestScope.newPlayerController(cast: CastController): PlayerController {
        val store = InMemoryUserDataStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        return PlayerController(
            castController = cast,
            userDataStore = store,
            scope = scope,
            adFilterPreference = AdFilterPreference(store, scope),
        )
    }

    private fun kotlinx.coroutines.test.TestScope.newCastController(api: DlnaCastApi): CastController =
        CastController(
            castApi = api,
            relayProxy = FakeRelayProxy(),
            scope = CoroutineScope(
                backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler),
            ),
        )

    @Test
    fun castActiveAutoHidesEvenWhenLocalPlaybackIsPaused() {
        val paused = AutoHideInputs(
            controlsVisible = true,
            isPlaying = false,
            castActive = false,
            locked = false,
            scrubbing = false,
            gestureHudVisible = false,
            anyPanelOpen = false,
            focused = false,
            touchExploration = false,
            windowFocused = true,
            resumed = true,
            overlayVisible = false,
        )

        // 普通暂停：不自动隐藏
        assertFalse(shouldAutoHide(paused))
        // 投屏中（本地播放器恒暂停，castActive 等价播放中）：到点隐藏
        assertTrue(shouldAutoHide(paused.copy(castActive = true)))
    }

    @Test
    fun castChipClickRecastsWhenNeedsRecastAndOpensSheetOtherwise() = runTest {
        val api = FakeDlnaCastApi(devices = listOf(tv))
        val cast = newCastController(api)
        val player = newPlayerController(cast)
        player.start(listOf(lineA), lineIndex = 0, episodeIndex = 0)
        cast.open()
        cast.state.first { !it.discovering }
        cast.selectMode(CastMode.Direct)
        cast.castTo(tv)
        val casted = cast.state.first { !it.casting }
        assertFalse(casted.needsRecast)

        // needsRecast = false → 整条点击打开投屏 Sheet
        assertEquals(
            CastChipAction.OpenSheet,
            resolveCastChipAction(casted.needsRecast, casted.active),
        )

        // 换集后媒体 URL 变化：电视上仍是旧地址
        player.selectEpisode(1)
        val stale = cast.state.value
        assertTrue(stale.needsRecast)

        // needsRecast = true → 整条点击直接重投当前设备（不开 Sheet）
        val action = resolveCastChipAction(stale.needsRecast, stale.active)
        assertEquals(CastChipAction.Recast(tv), action)
        cast.castTo((action as CastChipAction.Recast).device)
        val recast = cast.state.first { !it.casting }
        assertEquals("https://a/2.m3u8", api.castCalls.last().second)
        assertFalse(recast.needsRecast)
        assertFalse(recast.sheetVisible)
    }

    @Test
    fun openingCastSheetClearsStopHintAndStoppingResetsCastActive() = runTest {
        val api = FakeDlnaCastApi(devices = listOf(tv))
        val cast = newCastController(api)
        val player = newPlayerController(cast)
        player.start(listOf(lineA), lineIndex = 0, episodeIndex = 0)
        cast.open()
        cast.state.first { !it.discovering }
        cast.selectMode(CastMode.Direct)
        cast.castTo(tv)
        cast.state.first { !it.casting }

        player.onCastActiveChanged(cast.state.value.castConnected)
        assertTrue(player.state.value.castActive)

        // 停止投屏：castActive 复位并弹出可继续播放轻提示
        cast.stop()
        player.onCastActiveChanged(cast.state.value.castConnected)
        assertFalse(cast.state.value.castConnected)
        assertFalse(player.state.value.castActive)
        assertEquals(CastStopHint.CanResume, player.state.value.castStopHint)

        // 打开投屏 Sheet（CastController.open() 经桥接）清空轻提示
        player.openCastSheet()
        assertEquals(CastStopHint.None, player.state.value.castStopHint)
        assertTrue(cast.state.value.sheetVisible)
    }
}
