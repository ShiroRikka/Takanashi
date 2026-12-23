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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * [PlayerController] 的断点续播与播放记录行为（issue #34）：
 * - 同一集重进：播放器 READY 后 seek 到记录位置（存储读取与 READY 任意先后）；
 * - 已播完的记录再次进入从头播放且不 seek；播到完成阈值/结束事件标记完成；
 * - 不同集/不同影片/无有效键从头播放且不读不写记录；
 * - 暂停、退出、切换线路/集、重播时保存记录；播放中周期保存按约 5 秒节流。
 *
 * 播放器用动态代理 Fake（记录 seekTo 目标、媒体地址与调用），时间用可注入的
 * 假时钟驱动，存储用计数包装的 [InMemoryUserDataStore] 统计写盘次数。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerControllerPlaybackRecordTest {

    private val line1 = PlayLine(
        name = "线路1",
        episodes = listOf(
            Episode("第01集", "https://a/1.m3u8"),
            Episode("第02集", "https://a/2.m3u8"),
        ),
    )
    private val line2 = PlayLine(
        name = "线路2",
        episodes = listOf(
            Episode("第01集", "https://b/1.m3u8"),
            Episode("第02集", "https://b/2.m3u8"),
        ),
    )
    private val featureLine = PlayLine(
        name = "正片线路",
        episodes = listOf(Episode("正片", "https://x/feature.m3u8")),
    )
    private val movie = PlaybackMovieInfo(
        ruleId = "https://api.example.com",
        vodId = "vod-1",
        title = "测试影片",
        posterUrl = "https://img.example.com/1.jpg",
        year = "2024",
        remarks = "更新至2集",
    )

    private fun record(
        ruleId: String = "https://api.example.com",
        vodId: String = "vod-1",
        title: String = "测试影片",
        lineIndex: Int = 0,
        lineName: String = "线路1",
        episodeIndex: Int = 0,
        episodeName: String = "第01集",
        positionMs: Long = 120_000L,
        durationMs: Long = 1_000_000L,
        completed: Boolean = false,
        updatedAtMillis: Long = 500L,
    ) = PlayRecord(
        ruleId = ruleId,
        vodId = vodId,
        title = title,
        posterUrl = "https://img.example.com/1.jpg",
        year = "2024",
        remarks = "更新至2集",
        lineIndex = lineIndex,
        lineName = lineName,
        episodeIndex = episodeIndex,
        episodeName = episodeName,
        positionMs = positionMs,
        durationMs = durationMs,
        completed = completed,
        updatedAtMillis = updatedAtMillis,
    )

    private class FakeClock(var now: Long = 1_000L) {
        fun advance(ms: Long) {
            now += ms
        }
    }

    /** 计数包装的内存存储：统计 read/update 调用次数并回放每次写回后的记录。 */
    private class CountingStore(initial: UserData = UserData()) : UserDataStore {
        private val delegate = InMemoryUserDataStore(initial)
        var updates: Int = 0
            private set
        var reads: Int = 0
            private set
        val writtenRecords = mutableListOf<List<PlayRecord>>()

        override suspend fun read(): UserData {
            reads++
            return delegate.read()
        }

        override suspend fun update(transform: (UserData) -> UserData): UserData {
            updates++
            return delegate.update(transform).also { writtenRecords += it.playRecords }
        }
    }

    private fun controller(
        store: UserDataStore,
        scope: CoroutineScope,
        clock: FakeClock = FakeClock(),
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
        nowMillis = { clock.now },
        adFilterPreference = AdFilterPreference(store, scope),
    )

    private suspend fun CountingStore.record(): PlayRecord = read().playRecords.single()

    // ---- 续播恢复 ----

    @Test
    fun sameEpisodeReEntrySeeksToSavedPositionOnlyAfterPlayerBecomesReady() = runTest {
        val store = CountingStore(UserData(playRecords = listOf(record(positionMs = 120_000L))))
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        // 播放器尚未 READY：先不 seek
        assertTrue(fake.seekTargets.isEmpty())
        assertEquals(0L, fake.positionMs)
        assertEquals(0, store.updates)

        fake.emitPlaybackState(Player.STATE_READY)

        assertEquals(listOf(120_000L), fake.seekTargets)
        assertEquals(120_000L, fake.positionMs)
        assertEquals(120_000L, controller.state.value.positionMs)
        assertEquals(0, controller.state.value.episodeIndex)
        assertEquals(0, store.updates) // 续播本身不写盘

        // 重复 READY 不会再次 seek
        fake.emitPlaybackState(Player.STATE_BUFFERING)
        fake.emitPlaybackState(Player.STATE_READY)
        assertEquals(listOf(120_000L), fake.seekTargets)
        assertEquals(0, store.updates)
    }

    @Test
    fun resumeSeekAppliesWhenStoreReadCompletesAfterPlayerIsAlreadyReady() = runTest {
        val store = CountingStore(UserData(playRecords = listOf(record(positionMs = 120_000L))))
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        // 存储读取挂起中（IO 线程场景）：还没有记录可用，不 seek
        assertTrue(fake.seekTargets.isEmpty())

        advanceUntilIdle()

        assertEquals(listOf(120_000L), fake.seekTargets)
        assertEquals(120_000L, fake.positionMs)
        assertEquals(120_000L, controller.state.value.positionMs)
        assertEquals(0, store.updates)
    }

    @Test
    fun completedRecordStartsFromZeroWithoutSeekAndNewProgressClearsCompleted() = runTest {
        val clock = FakeClock(10_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(positionMs = 1_000_000L, durationMs = 1_000_000L, completed = true),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)

        assertTrue(fake.seekTargets.isEmpty())
        assertEquals(0L, fake.positionMs)

        // 重看已播完的集并看到中途：完成标记清除，位置从头累计
        fake.emitIsPlaying(true)
        fake.positionMs = 30_000L
        controller.togglePlayPause() // 暂停即保存

        val saved = store.record()
        assertEquals(30_000L, saved.positionMs)
        assertEquals(1_000_000L, saved.durationMs)
        assertFalse(saved.completed)
        assertEquals(0, saved.episodeIndex)
        assertEquals("第01集", saved.episodeName)
        assertEquals(clock.now, saved.updatedAtMillis)
    }

    @Test
    fun differentEpisodeIndexOrNameStartsFromZeroWithoutSeek() = runTest {
        val saved = record(episodeIndex = 0, episodeName = "第01集", positionMs = 120_000L)
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

        // 同一下标、不同集名（例如另一个源的"正片"）
        val scopeStore = CountingStore(UserData(playRecords = listOf(saved)))
        val controller = controller(scopeStore, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)
        controller.start(listOf(featureLine), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake.seekTargets.isEmpty())
        assertEquals(0L, fake.positionMs)
        assertEquals(0L, controller.state.value.positionMs)

        // 同线路不同集（第 02 集，下标 1）
        val secondStore = CountingStore(UserData(playRecords = listOf(saved)))
        val second = controller(secondStore, scope)
        val fake2 = FakePlayer(durationMs = 1_000_000L)
        second.start(listOf(line1, line2), 0, 1, movie)
        second.attach(fake2.player)
        fake2.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake2.seekTargets.isEmpty())
        assertEquals(0L, fake2.positionMs)
        assertEquals(1, second.state.value.episodeIndex)
    }

    @Test
    fun recordFromAnotherMovieOrSourceDoesNotResume() = runTest {
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(ruleId = "https://api.example.com", vodId = "vod-other", positionMs = 120_000L),
                    record(ruleId = "https://other.example.com", vodId = "vod-1", positionMs = 120_000L),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)

        assertTrue(fake.seekTargets.isEmpty())
        assertEquals(0L, fake.positionMs)
        assertEquals(0, store.updates)
    }

    @Test
    fun userSeekBeforeResumeLookupCompletesCancelsPendingResume() = runTest {
        val store = CountingStore(UserData(playRecords = listOf(record(positionMs = 120_000L))))
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val controller = controller(store, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        controller.seekTo(40_000L)

        advanceUntilIdle()

        // 用户已手动拖动，迟到的续播位置不再应用
        assertEquals(listOf(40_000L), fake.seekTargets)
        assertEquals(40_000L, fake.positionMs)
    }

    @Test
    fun unreadableStoreDuringResumeLookupFallsBackToStartWithoutCrashing() = runTest {
        val failing = object : UserDataStore {
            override suspend fun read(): UserData = error("corrupt")
            override suspend fun update(transform: (UserData) -> UserData): UserData = error("corrupt")
        }
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(failing, scope)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)

        assertTrue(fake.seekTargets.isEmpty())
        assertEquals(0L, fake.positionMs)
        assertEquals(0, controller.state.value.episodeIndex)

        // 保存失败不崩溃、不撤销本次会话的暂停状态
        fake.emitIsPlaying(true)
        fake.positionMs = 5_000L
        controller.togglePlayPause()
        assertFalse(controller.state.value.isPlaying)
        assertFalse(fake.playing)
    }

    // ---- 播完 / 完成判定 / 重播 ----

    @Test
    fun pausingWithinCompletionThresholdMarksCompletedAndReentryStartsFromZero() = runTest {
        val clock = FakeClock(20_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        // 100 秒视频：91 秒处于距结尾 10 秒内（完成阈值）
        val fake = FakePlayer(durationMs = 100_000L)
        controller.start(listOf(line1), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        fake.positionMs = 91_000L

        controller.togglePlayPause()

        val saved = store.record()
        assertTrue(saved.completed)
        assertEquals(91_000L, saved.positionMs)
        assertEquals(100_000L, saved.durationMs)

        // 再次进入同一集：从头播放，不 seek
        val again = controller(store, scope, clock)
        val fake2 = FakePlayer(durationMs = 100_000L)
        again.start(listOf(line1), 0, 0, movie)
        again.attach(fake2.player)
        fake2.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake2.seekTargets.isEmpty())
        assertEquals(0L, fake2.positionMs)
    }

    @Test
    fun endedOnLastEpisodeMarksRecordCompletedAndReentryStartsFromZero() = runTest {
        val clock = FakeClock(50_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(episodeIndex = 1, episodeName = "第02集", positionMs = 100_000L),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1), 0, 1, movie) // 最后一集
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        assertEquals(listOf(100_000L), fake.seekTargets)
        fake.emitIsPlaying(true)
        fake.positionMs = 999_000L

        fake.emitPlaybackState(Player.STATE_ENDED)

        assertTrue(controller.state.value.playbackEnded)
        val saved = store.record()
        assertTrue(saved.completed)
        assertEquals(1, saved.episodeIndex)
        assertEquals("第02集", saved.episodeName)
        assertEquals(1_000_000L, saved.positionMs)
        assertEquals(1_000_000L, saved.durationMs)
        assertEquals(clock.now, saved.updatedAtMillis)

        // 播完的集再次进入：不 seek，从头播放
        val again = controller(store, scope, clock)
        val fake2 = FakePlayer(durationMs = 1_000_000L)
        again.start(listOf(line1), 0, 1, movie)
        again.attach(fake2.player)
        fake2.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake2.seekTargets.isEmpty())
        assertEquals(0L, fake2.positionMs)
    }

    @Test
    fun autoNextOnEndedUpdatesRecordToNextEpisodeFromZero() = runTest {
        val clock = FakeClock(60_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        fake.positionMs = 999_990L

        fake.emitPlaybackState(Player.STATE_ENDED)

        assertEquals(1, controller.state.value.episodeIndex)
        assertFalse(controller.state.value.playbackEnded)
        assertEquals(1, store.updates) // 直接更新为下一集，不额外写旧集
        val saved = store.record()
        assertEquals(1, saved.episodeIndex)
        assertEquals("第02集", saved.episodeName)
        assertEquals(0, saved.lineIndex)
        assertEquals("线路1", saved.lineName)
        assertEquals(0L, saved.positionMs)
        assertEquals(0L, saved.durationMs)
        assertFalse(saved.completed)
        assertEquals(clock.now, saved.updatedAtMillis)

        // 重新进入自动切到的下一集：位置 0，不 seek
        val again = controller(store, scope, clock)
        val fake2 = FakePlayer(durationMs = 1_000_000L)
        again.start(listOf(line1, line2), 0, 1, movie)
        again.attach(fake2.player)
        fake2.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake2.seekTargets.isEmpty())
        assertEquals(0L, fake2.positionMs)
    }

    @Test
    fun replayAfterEndedResetsRecordToZeroAndReEndingMarksCompletedAgain() = runTest {
        val clock = FakeClock(70_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(episodeIndex = 1, episodeName = "第02集", positionMs = 100_000L),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1), 0, 1, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        fake.positionMs = 1_000_000L
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(store.record().completed)

        clock.advance(500L)
        controller.replay()

        val replayed = controller.state.value
        assertFalse(replayed.playbackEnded)
        assertFalse(replayed.endHandled)
        assertTrue(replayed.isPlaying)
        assertEquals(0L, replayed.positionMs)
        assertEquals(1, replayed.episodeIndex)
        assertEquals(listOf(100_000L, 0L), fake.seekTargets)
        assertTrue(fake.playing)

        val reset = store.record()
        assertEquals(0L, reset.positionMs)
        assertEquals(0L, reset.durationMs)
        assertFalse(reset.completed)
        assertEquals(1, reset.episodeIndex)
        assertEquals(clock.now, reset.updatedAtMillis)

        // 重播后再次播完：重新标记完成（结束去重标记已清除）
        fake.positionMs = 1_000_000L
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(controller.state.value.playbackEnded)
        val finishedAgain = store.record()
        assertTrue(finishedAgain.completed)
        assertEquals(1_000_000L, finishedAgain.positionMs)
    }

    @Test
    fun pressingPlayAfterEndedRestartsFromZeroAndResetsRecord() = runTest {
        val clock = FakeClock(80_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(episodeIndex = 1, episodeName = "第02集", positionMs = 100_000L),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1), 0, 1, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        fake.positionMs = 1_000_000L
        fake.emitPlaybackState(Player.STATE_ENDED)
        assertTrue(store.record().completed)

        controller.togglePlayPause()

        assertTrue(controller.state.value.isPlaying)
        assertFalse(controller.state.value.playbackEnded)
        assertTrue(fake.playing)
        assertEquals(0L, fake.positionMs)
        assertEquals(0L, controller.state.value.positionMs)
        val reset = store.record()
        assertEquals(0L, reset.positionMs)
        assertFalse(reset.completed)
        assertEquals(1, reset.episodeIndex)
    }

    // ---- 暂停 / 退出 / 周期保存 ----

    @Test
    fun playbackRecordSavesMergedLineDisplayNameAndLineIndex() = runTest {
        val mergedLine = PlayLine(
            aliases = listOf("hhyun", "hhm3u8"),
            episodes = listOf(
                Episode("第01集", "https://v/play/1"),
                Episode("第02集", "https://v/play/2"),
            ),
        )
        val clock = FakeClock(21_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(mergedLine, line2), 0, 1, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        clock.advance(2_000L)
        fake.positionMs = 15_000L
        controller.togglePlayPause()

        val saved = store.record()
        assertEquals(0, saved.lineIndex)
        assertEquals("hhyun|hhm3u8", saved.lineName)
        assertEquals(1, saved.episodeIndex)
        assertEquals("第02集", saved.episodeName)
    }

    @Test
    fun pausingSavesCurrentMovieLineEpisodeAndPosition() = runTest {
        val clock = FakeClock(20_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 1, 1, movie) // 线路2 第02集
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        clock.advance(3_000L)
        fake.positionMs = 42_000L

        controller.togglePlayPause()

        assertFalse(controller.state.value.isPlaying)
        assertFalse(fake.playing)
        val saved = store.record()
        assertEquals("https://api.example.com", saved.ruleId)
        assertEquals("vod-1", saved.vodId)
        assertEquals("测试影片", saved.title)
        assertEquals("https://img.example.com/1.jpg", saved.posterUrl)
        assertEquals("2024", saved.year)
        assertEquals("更新至2集", saved.remarks)
        assertEquals(1, saved.lineIndex)
        assertEquals("线路2", saved.lineName)
        assertEquals(1, saved.episodeIndex)
        assertEquals("第02集", saved.episodeName)
        assertEquals(42_000L, saved.positionMs)
        assertEquals(1_000_000L, saved.durationMs)
        assertFalse(saved.completed)
        assertEquals(23_000L, saved.updatedAtMillis)
    }

    @Test
    fun playerPauseEventAlsoSavesProgress() = runTest {
        val clock = FakeClock(30_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        clock.advance(1_500L)
        fake.positionMs = 33_000L

        // 播放器自身（如音频焦点丢失）暂停：只发事件，不经过 togglePlayPause
        fake.emitIsPlaying(false)

        assertEquals(1, store.updates)
        val saved = store.record()
        assertEquals(33_000L, saved.positionMs)
        assertEquals(0, saved.episodeIndex)
        assertEquals(clock.now, saved.updatedAtMillis)
    }

    @Test
    fun releaseSavesCurrentProgressBeforeDetachingPlayer() = runTest {
        val clock = FakeClock(30_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        clock.advance(7_000L)
        fake.positionMs = 55_500L

        controller.release()

        assertEquals(1, store.updates)
        val saved = store.record()
        assertEquals(55_500L, saved.positionMs)
        assertEquals(1_000_000L, saved.durationMs)
        assertEquals(0, saved.lineIndex)
        assertEquals(0, saved.episodeIndex)
        assertEquals("第01集", saved.episodeName)
        assertFalse(saved.completed)
        assertEquals(37_000L, saved.updatedAtMillis)
        // 解绑后播放器事件不再影响控制器状态，也不再追加写盘
        val updatesAfterRelease = store.updates
        fake.emitIsPlaying(false)
        assertEquals(updatesAfterRelease, store.updates)
        assertTrue(controller.state.value.isPlaying)
    }

    @Test
    fun periodicSavingDuringPlaybackIsThrottledToAboutEveryFiveSeconds() = runTest {
        val clock = FakeClock(1_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true) // 节流计时起点 = 时钟 1_000

        // 模拟 PlayerScreen：每 500ms 刷新一次进度，共 20 秒（40 次刷新）
        repeat(40) {
            clock.advance(500L)
            fake.positionMs = clock.now - 1_000L
            controller.refreshProgress()
        }

        // 只在 5s/10s/15s/20s 各保存一次（时钟 6_000/11_000/16_000/21_000），不是每次刷新都写盘
        assertEquals(4, store.updates)
        val saved = store.record()
        assertEquals(20_000L, saved.positionMs)
        assertEquals(1_000_000L, saved.durationMs)
        assertEquals(21_000L, saved.updatedAtMillis)
        assertFalse(saved.completed)
        assertEquals(listOf(5_000L, 10_000L, 15_000L, 20_000L), store.writtenRecords.map { it.single().positionMs })
    }

    @Test
    fun noPeriodicWritesAfterPauseEvenWhileProgressKeepsRefreshing() = runTest {
        val clock = FakeClock(1_000L)
        val store = CountingStore()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        clock.advance(2_000L)
        fake.positionMs = 2_000L
        controller.refreshProgress()
        assertEquals(0, store.updates) // 距上次保存不足 5 秒

        controller.togglePlayPause() // 暂停：立即保存一次
        assertEquals(1, store.updates)
        assertEquals(2_000L, store.record().positionMs)

        repeat(20) {
            clock.advance(500L)
            fake.positionMs = 2_000L + (clock.now - 3_000L)
            controller.refreshProgress()
        }

        // 暂停后刷新进度仍在跑，但不再周期写盘
        assertEquals(1, store.updates)
        assertEquals(2_000L, store.record().positionMs)
    }

    // ---- 切换线路/集 ----

    @Test
    fun switchingEpisodeUpdatesRecordToNewEpisodeFromZeroAndReentryDoesNotResumeOldPosition() = runTest {
        val clock = FakeClock(40_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(episodeIndex = 0, episodeName = "第01集", positionMs = 120_000L),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        assertEquals(listOf(120_000L), fake.seekTargets)

        clock.advance(2_000L)
        controller.selectEpisode(1)

        val state = controller.state.value
        assertEquals(1, state.episodeIndex)
        assertEquals("https://a/2.m3u8", state.currentEpisode?.url)
        assertEquals(1, store.updates)
        val saved = store.record()
        assertEquals(0, saved.lineIndex)
        assertEquals("线路1", saved.lineName)
        assertEquals(1, saved.episodeIndex)
        assertEquals("第02集", saved.episodeName)
        assertEquals(0L, saved.positionMs)
        assertEquals(0L, saved.durationMs)
        assertFalse(saved.completed)
        assertEquals("测试影片", saved.title)
        assertEquals(clock.now, saved.updatedAtMillis)

        // 再次进入第 02 集：从头播放，不能复用第 01 集的位置
        val again = controller(store, scope, clock)
        val fake2 = FakePlayer(durationMs = 1_000_000L)
        again.start(listOf(line1, line2), 0, 1, movie)
        again.attach(fake2.player)
        fake2.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake2.seekTargets.isEmpty())
        assertEquals(0L, fake2.positionMs)
    }

    @Test
    fun switchingLineUpdatesRecordToNewLineFromZeroAndNewProgressResumesOnThatLine() = runTest {
        val clock = FakeClock(45_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(lineIndex = 0, lineName = "线路1", episodeIndex = 1, episodeName = "第02集", positionMs = 300_000L),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 1, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        assertEquals(listOf(300_000L), fake.seekTargets)

        clock.advance(1_000L)
        controller.selectLine(1)

        val state = controller.state.value
        assertEquals(1, state.lineIndex)
        assertEquals(1, state.episodeIndex) // 同名集"第02集"保持选中
        assertEquals("https://b/2.m3u8", state.currentEpisode?.url)
        val switched = store.record()
        assertEquals(1, switched.lineIndex)
        assertEquals("线路2", switched.lineName)
        assertEquals(1, switched.episodeIndex)
        assertEquals("第02集", switched.episodeName)
        assertEquals(0L, switched.positionMs)
        assertEquals(0L, switched.durationMs)
        assertFalse(switched.completed)
        assertEquals(clock.now, switched.updatedAtMillis)

        // 在新线路上看一会儿并暂停：记录更新为新线路上的位置
        fake.emitIsPlaying(true)
        clock.advance(3_000L)
        fake.positionMs = 45_000L
        controller.togglePlayPause()
        val onNewLine = store.record()
        assertEquals(1, onNewLine.lineIndex)
        assertEquals("线路2", onNewLine.lineName)
        assertEquals(1, onNewLine.episodeIndex)
        assertEquals(45_000L, onNewLine.positionMs)
        assertFalse(onNewLine.completed)

        // 再次进入同一集（线路2）：续播到新线路上的位置
        val again = controller(store, scope, clock)
        val fake2 = FakePlayer(durationMs = 1_000_000L)
        again.start(listOf(line1, line2), 1, 1, movie)
        again.attach(fake2.player)
        fake2.emitPlaybackState(Player.STATE_READY)
        assertEquals(listOf(45_000L), fake2.seekTargets)
        assertEquals(45_000L, fake2.positionMs)
    }

    @Test
    fun switchingToNextEpisodeDoesNotCarryCompletedMarkerOrResume() = runTest {
        val clock = FakeClock(46_000L)
        val store = CountingStore(
            UserData(
                playRecords = listOf(
                    record(episodeIndex = 0, episodeName = "第01集", positionMs = 1_000_000L, completed = true),
                ),
            ),
        )
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        assertTrue(fake.seekTargets.isEmpty()) // 已完成的集从头

        controller.selectEpisode(1)

        val saved = store.record()
        assertEquals(1, saved.episodeIndex)
        assertEquals(0L, saved.positionMs)
        assertFalse(saved.completed)
        assertTrue(fake.seekTargets.isEmpty())
    }

    // ---- 播放器未就绪时不覆盖已有有效记录 ----

    @Test
    fun releaseOrCastPauseBeforePlayerReadyPreservesExistingResumePosition() = runTest {
        val clock = FakeClock(30_000L)
        val existing = record(positionMs = 60_000L, durationMs = 1_000_000L)
        val store = CountingStore(UserData(playRecords = listOf(existing)))
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))

        // 进入同集后立即退出（播放器尚未 READY、位置仍为 0）：不得用 0/0 覆盖 60s 记录
        val first = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)
        first.start(listOf(line1, line2), 0, 0, movie)
        first.attach(fake.player)
        first.release()

        assertEquals(0, store.updates)
        assertEquals(existing, store.record())

        // 投屏在初始缓冲/未 READY 阶段暂停本地播放：同样保留已有记录
        val second = controller(store, scope, clock)
        val fake2 = FakePlayer(durationMs = 1_000_000L)
        second.start(listOf(line1, line2), 0, 0, movie)
        second.attach(fake2.player)
        second.onCastActiveChanged(true)

        assertEquals(0, store.updates)
        assertEquals(existing, store.record())

        // 未绑定播放器就退出：没有任何可确认进度，也保留已有记录
        val third = controller(store, scope, clock)
        third.start(listOf(line1, line2), 0, 0, movie)
        third.release()

        assertEquals(0, store.updates)
        assertEquals(existing, store.record())
    }

    @Test
    fun readyAndPlayingPlayerSavesRealPositionOnPauseAndRelease() = runTest {
        val clock = FakeClock(20_000L)
        val existing = record(positionMs = 60_000L, durationMs = 1_000_000L)
        val store = CountingStore(UserData(playRecords = listOf(existing)))
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY) // 续播 seek 到 60s
        fake.emitIsPlaying(true)
        clock.advance(4_000L)
        fake.positionMs = 75_000L

        controller.togglePlayPause()
        assertEquals(75_000L, store.record().positionMs)
        assertEquals(1_000_000L, store.record().durationMs)
        assertFalse(store.record().completed)

        // 恢复播放后直接退出：保存最新真实位置
        fake.emitIsPlaying(true)
        clock.advance(3_000L)
        fake.positionMs = 88_000L
        controller.release()
        assertEquals(88_000L, store.record().positionMs)
        assertEquals(1_000_000L, store.record().durationMs)
    }

    // ---- 无有效影片键 ----

    @Test
    fun noRecordIsReadForResumeOrWrittenWithoutValidMovieKey() = runTest {
        val existing = record(positionMs = 120_000L)
        val store = CountingStore(UserData(playRecords = listOf(existing)))
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val cases = listOf(
            null,
            PlaybackMovieInfo(ruleId = "  ", vodId = "vod-1"),
            PlaybackMovieInfo(ruleId = "https://api.example.com", vodId = "  "),
        )

        for (movie in cases) {
            val controller = controller(store, scope)
            val fake = FakePlayer(durationMs = 1_000_000L)
            val readsBeforeStart = store.reads
            controller.start(listOf(line1, line2), 0, 0, movie)
            controller.attach(fake.player)
            fake.emitPlaybackState(Player.STATE_READY)
            fake.emitIsPlaying(true)
            fake.positionMs = 10_000L
            controller.togglePlayPause()
            controller.release()

            assertTrue("movie=$movie", fake.seekTargets.isEmpty())
            // 仅读取倍速与自动下一集偏好两次，不为不存在/空白的影片键读取记录
            assertEquals("movie=$movie", readsBeforeStart + 2, store.reads)
        }

        assertEquals(0, store.updates)
        assertEquals(listOf(existing), store.read().playRecords)
    }

    @Test
    fun savingOneMovieKeepsRecordsOfOtherMovies() = runTest {
        val clock = FakeClock(90_000L)
        val otherMovieRecord = record(vodId = "vod-other", title = "另一部", positionMs = 70_000L, updatedAtMillis = 10L)
        val store = CountingStore(UserData(playRecords = listOf(otherMovieRecord)))
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val controller = controller(store, scope, clock)
        val fake = FakePlayer(durationMs = 1_000_000L)

        controller.start(listOf(line1, line2), 0, 0, movie)
        controller.attach(fake.player)
        fake.emitPlaybackState(Player.STATE_READY)
        fake.emitIsPlaying(true)
        fake.positionMs = 12_000L
        controller.togglePlayPause()

        val records = store.read().playRecords
        assertEquals(2, records.size)
        val saved = PlayProgress.findRecord(records, "https://api.example.com", "vod-1")
        assertEquals(12_000L, saved?.positionMs)
        assertEquals("测试影片", saved?.title)
        assertEquals(clock.now, saved?.updatedAtMillis)
        assertEquals(otherMovieRecord, PlayProgress.findRecord(records, "https://api.example.com", "vod-other"))
    }

    /**
     * 动态代理实现 media3 [Player]：只实现控制器会调用的方法并记录调用；
     * `setMediaItem` 像真实播放器一样把位置归零（新集从头开始）。
     */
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
                    val target = args[0] as Long
                    calls += "seekTo:$target"
                    seekTargets += target
                    positionMs = target
                    null
                }
                "setPlaybackSpeed" -> {
                    playbackSpeed = args[0] as Float
                    calls += "setPlaybackSpeed:$playbackSpeed"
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
            // 真实 ExoPlayer 播完后 isPlaying 变为 false
            if (state == Player.STATE_ENDED) playing = false
            listeners.toList().forEach { it.onPlaybackStateChanged(state) }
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
