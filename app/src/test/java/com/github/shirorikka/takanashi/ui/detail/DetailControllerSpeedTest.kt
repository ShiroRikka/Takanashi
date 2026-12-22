package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.search.MovieSourceCandidate
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.speed.FakeSpeedProbeClient
import com.github.shirorikka.takanashi.data.speed.LineSpeedState
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import com.github.shirorikka.takanashi.data.speed.PlaylistFetchResult
import com.github.shirorikka.takanashi.data.speed.SegmentProbeResult
import com.github.shirorikka.takanashi.data.speed.SpeedProbeClient
import com.github.shirorikka.takanashi.data.speed.SpeedTestFailure
import com.github.shirorikka.takanashi.data.speed.SpeedTestMainButton
import com.github.shirorikka.takanashi.data.speed.SpeedTestPhase
import com.github.shirorikka.takanashi.data.user.Favorite
import com.github.shirorikka.takanashi.data.user.InMemoryUserDataStore
import com.github.shirorikka.takanashi.data.user.PlayRecord
import com.github.shirorikka.takanashi.data.user.UserData
import com.github.shirorikka.takanashi.ui.favorites.FavoritesController
import com.github.shirorikka.takanashi.ui.history.PlayHistoryController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [DetailController] 线路测速接线与生命周期测试（#137/#140）：启动/渐进刷新/取消/重新测速、
 * selectLine/selectEpisode 保留结果且不重测、open/selectSource（含缓存命中）/retry
 * 取消在途并清空、离开详情路由取消在途并保留已完成（返回仍可见、重开/换片清空）、
 * 测速固定测第 0 集且失败/不支持不影响默认线路、详情缓存、收藏与播放记录。
 */
class DetailControllerSpeedTest {

    private val sourceA = PlaySource(
        ruleId = "rule-a",
        name = "源A",
        api = "https://a.example.test/api.php/provide/vod",
    )
    private val sourceB = PlaySource(
        ruleId = "rule-b",
        name = "源B",
        api = "https://b.example.test/api.php/provide/vod",
    )

    private fun detailJson(
        vodId: String = "a1",
        name: String = "测试影片",
        lines: List<Pair<String, List<String>>>,
    ): String {
        val from = lines.joinToString("\$\$\$") { it.first }
        val playUrl = lines.joinToString("\$\$\$") { (_, urls) ->
            urls.mapIndexed { index, url -> "第0${index + 1}集\$$url" }.joinToString("#")
        }
        return """{"code":1,"list":[{"vod_id":"$vodId","vod_name":"$name","vod_play_from":"$from","vod_play_url":"$playUrl"}]}"""
    }

    private fun media(
        playlistUrl: String,
        vararg segments: String,
        finalUrl: String = playlistUrl,
    ): Pair<String, PlaylistFetchResult> {
        val body = buildString {
            append("#EXTM3U\n")
            segments.forEach { seg ->
                append("#EXTINF:4.0,\n")
                append(seg)
                append("\n")
            }
            append("#EXT-X-ENDLIST\n")
        }
        return playlistUrl to PlaylistFetchResult.Success(body, finalUrl)
    }

    private fun controller(
        api: ScriptedSourceApi,
        probeClient: SpeedProbeClient,
        scope: CoroutineScope,
    ): DetailController = DetailController(
        repository = DetailRepository(api),
        scope = scope,
        speedTestRunner = LineSpeedTestRunner(probeClient),
    )

    private fun baseApi(): ScriptedSourceApi = ScriptedSourceApi(
        responses = mapOf(
            "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                lines = listOf(
                    "线路一" to listOf("https://l1.example/index.m3u8"),
                    "线路二" to listOf("https://l2.example/index.m3u8"),
                ),
            ),
        ),
    )

    @Test
    fun startSpeedTestReportsProgressiveStatesAndFinalResults() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts", "s1.ts"),
                media("https://l2.example/index.m3u8", "s0.ts", "s1.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(320, 9_000_000, 524_288),
                "https://l1.example/s1.ts" to SegmentProbeResult.Success(100, 1_258_291, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(400, 9_000_000, 524_288),
                "https://l2.example/s1.ts" to SegmentProbeResult.Success(100, 2_097_152, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 500L,
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        val seenStates = mutableListOf<LineSpeedState>()
        controller.startSpeedTest()

        val running = controller.state.value
        assertTrue(running.speedTestActive)
        assertEquals(LineSpeedState.Testing(SpeedTestPhase.Preflight), running.lineSpeedResults[0])
        assertEquals(SpeedTestMainButton.Testing(completed = 0, total = 2), running.speedTestToolbar.mainButton)

        // 线路一先完成：渐进刷新，线路二仍在测
        advanceTimeBy(100)
        runCurrent()
        seenStates += controller.state.value.lineSpeedResults[0]!!
        val midway = controller.state.value
        assertTrue(midway.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(midway.lineSpeedResults[1] is LineSpeedState.Testing)
        assertTrue(midway.speedTestActive)

        advanceTimeBy(5_000)
        runCurrent()
        val done = controller.state.value
        assertFalse(done.speedTestActive)
        val l1 = done.lineSpeedResults[0] as LineSpeedState.Success
        val l2 = done.lineSpeedResults[1] as LineSpeedState.Success
        assertEquals(320L, l1.startupMs)
        assertEquals(1_258_291L, l1.throughputBps)
        assertEquals(400L, l2.startupMs)
        assertEquals(2_097_152L, l2.throughputBps)
        assertTrue(l1.score > 0)
        assertEquals(SpeedTestMainButton.Retest, done.speedTestToolbar.mainButton)
        assertEquals(1, done.speedTestToolbar.fastestIndex)
        assertEquals(1, seenStates.size)
    }

    @Test
    fun cancelKeepsFinishedMarksUnfinishedIdleAndSuppressesFastest() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 10_000L,
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)

        controller.cancelSpeedTest()

        val state = controller.state.value
        assertFalse(state.speedTestActive)
        assertTrue(state.lineSpeedResults[0] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Idle, state.lineSpeedResults[1])
        assertEquals(SpeedTestMainButton.Retest, state.speedTestToolbar.mainButton)
        assertNull(state.speedTestToolbar.fastestIndex)

        // 取消后在途请求不再更新状态
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(LineSpeedState.Idle, controller.state.value.lineSpeedResults[1])
    }

    @Test
    fun retestClearsAllResultsAndRerunsEveryLine() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 1_000L,
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        controller.cancelSpeedTest()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)

        controller.retestSpeedTest()

        val restarted = controller.state.value
        assertTrue(restarted.speedTestActive)
        assertEquals(LineSpeedState.Testing(SpeedTestPhase.Preflight), restarted.lineSpeedResults[0])
        assertEquals(LineSpeedState.Testing(SpeedTestPhase.Preflight), restarted.lineSpeedResults[1])
        advanceTimeBy(15_000)
        runCurrent()
        val done = controller.state.value
        assertFalse(done.speedTestActive)
        assertTrue(done.lineSpeedResults.values.all { it is LineSpeedState.Success })
        assertEquals(2, client.playlistRequests.count { it == "https://l1.example/index.m3u8" })
        assertEquals(2, client.playlistRequests.count { it == "https://l2.example/index.m3u8" })
    }

    @Test
    fun selectLineAndSelectEpisodeKeepSpeedResults() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        val results = controller.state.value.lineSpeedResults

        controller.selectLine(1)
        controller.selectEpisode(0)

        assertEquals(results, controller.state.value.lineSpeedResults)
        assertEquals(1, controller.state.value.selectedLineIndex)
    }

    @Test
    fun openSelectSourceAndRetryClearSpeedResults() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("线路一" to listOf("https://l1.example/index.m3u8")),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    lines = listOf("线路一" to listOf("https://l1.example/index.m3u8")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(
            sourceA,
            "a1",
            candidates = listOf(
                MovieSourceCandidate(
                    source = sourceB,
                    vodId = "b1",
                    episodeCount = 1,
                    title = "测试影片",
                    posterUrl = null,
                    year = null,
                    remarks = null,
                ),
            ),
        )
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isNotEmpty())

        // 切换播放源（含缓存命中路径）清空结果
        controller.selectSource(sourceB, "b1")
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isNotEmpty())
        controller.selectSource(sourceA, "a1") // 缓存命中
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())

        // retry 清空结果
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isNotEmpty())
        controller.retry()
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())

        // open 清空结果
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isNotEmpty())
        controller.open(sourceA, "a1")
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
    }

    @Test
    fun selectFastestLineSelectsFastestOriginalLineIndex() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(2_500, 102_400, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_097_152, 524_288),
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, controller.state.value.speedTestToolbar.fastestIndex)

        controller.selectFastestLine()

        assertEquals(1, controller.state.value.selectedLineIndex)
        // 不自动播放、不改默认线路之外的状态
        assertFalse(controller.state.value.error)
    }

    @Test
    fun selectFastestLineOnlyCallsSelectLineKeepsResultsAndDoesNotChangeDefaultLine() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf(
                            "https://l1.example/index.m3u8",
                            "https://l1.example/ep2.m3u8",
                        ),
                        "线路二" to listOf(
                            "https://l2.example/index.m3u8",
                            "https://l2.example/ep2.m3u8",
                        ),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(2_500, 102_400, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_097_152, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        // 默认线路为第 0 条，先选中第 2 集
        controller.selectEpisode(1)
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        val before = controller.state.value
        assertEquals(0, before.selectedLineIndex)
        assertEquals(1, before.selectedEpisodeIndex)
        assertEquals(1, before.speedTestToolbar.fastestIndex)
        assertTrue(before.speedTestToolbar.pickFastestEnabled)

        controller.selectFastestLine()

        val after = controller.state.value
        // 只改选中线路（及同名集），结果与最快保持不变，详情与默认线路不受影响
        assertEquals(1, after.selectedLineIndex)
        assertEquals(1, after.selectedEpisodeIndex)
        assertEquals(before.lineSpeedResults, after.lineSpeedResults)
        assertEquals(1, after.speedTestToolbar.fastestIndex)
        assertEquals(before.detail, after.detail)
        assertEquals(before.selectedSource, after.selectedSource)
        assertFalse(after.error)
        assertFalse(after.loading)
        // 当前选中已是最快：按钮禁用但不隐藏（最快仍存在）
        assertFalse(after.speedTestToolbar.pickFastestEnabled)

        // 重新打开同一源（缓存命中/重新拉取）默认线路仍按原规则选第 0 条
        controller.retry()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(0, controller.state.value.selectedLineIndex)
    }

    @Test
    fun pickFastestHiddenForFewerThanTwoSuccessesOrCanceled() = runTest {
        // 1 条成功 + 1 条失败：不显示最快与选最快
        val oneSuccessApi = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://l1.example/index.m3u8"),
                        "线路二" to listOf("https://l2.example/index.m3u8"),
                    ),
                ),
            ),
        )
        val oneSuccessClient = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                "https://l2.example/index.m3u8" to PlaylistFetchResult.Unreachable,
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_097_152, 524_288),
            ),
        )
        val one = controller(oneSuccessApi, oneSuccessClient, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        one.open(sourceA, "a1")
        one.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertNull(one.state.value.speedTestToolbar.fastestIndex)
        assertFalse(one.state.value.speedTestToolbar.pickFastestEnabled)
        assertEquals(SpeedTestMainButton.Retest, one.state.value.speedTestToolbar.mainButton)
        // 无最快时 selectFastestLine 不改变选中线路
        one.selectFastestLine()
        assertEquals(0, one.state.value.selectedLineIndex)

        // 0 条成功：只保留重新测速，不显示最快/选最快
        val zeroClient = FakeSpeedProbeClient(
            playlists = mapOf(
                "https://l1.example/index.m3u8" to PlaylistFetchResult.Unreachable,
                "https://l2.example/index.m3u8" to PlaylistFetchResult.Unreachable,
            ),
        )
        val zero = controller(baseApi(), zeroClient, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        zero.open(sourceA, "a1")
        zero.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertNull(zero.state.value.speedTestToolbar.fastestIndex)
        assertFalse(zero.state.value.speedTestToolbar.pickFastestEnabled)
        assertEquals(SpeedTestMainButton.Retest, zero.state.value.speedTestToolbar.mainButton)

        // 取消后即使已有两条成功也不显示最快/选最快
        val cancelClient = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
                media("https://l3.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_097_152, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 1_048_576, 524_288),
                "https://l3.example/s0.ts" to SegmentProbeResult.Success(200, 1_048_576, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 100L,
                "https://l3.example/index.m3u8" to 10_000L,
            ),
        )
        val threeLinesApi = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://l1.example/index.m3u8"),
                        "线路二" to listOf("https://l2.example/index.m3u8"),
                        "线路三" to listOf("https://l3.example/index.m3u8"),
                    ),
                ),
            ),
        )
        val canceled = controller(threeLinesApi, cancelClient, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        canceled.open(sourceA, "a1")
        canceled.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(canceled.state.value.lineSpeedResults.values.count { it is LineSpeedState.Success } == 2)
        canceled.cancelSpeedTest()
        assertNull(canceled.state.value.speedTestToolbar.fastestIndex)
        assertFalse(canceled.state.value.speedTestToolbar.pickFastestEnabled)
    }

    @Test
    fun leaveRouteCancelsInFlightButKeepsFinishedAndFastest() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 1_048_576, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 10_000L,
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        controller.cancelSpeedTestOnLeave()

        val interrupted = controller.state.value
        assertFalse(interrupted.speedTestActive)
        assertTrue(interrupted.speedTestCanceled)
        assertTrue(interrupted.lineSpeedResults[0] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Idle, interrupted.lineSpeedResults[1])
        assertEquals(SpeedTestMainButton.Retest, interrupted.speedTestToolbar.mainButton)
        assertNull(interrupted.speedTestToolbar.fastestIndex)
        assertFalse(interrupted.speedTestToolbar.pickFastestEnabled)
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })
        // 在途请求被取消后即使时间继续推进也不会回写结果
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(interrupted.lineSpeedResults, controller.state.value.lineSpeedResults)

        // 已完成一轮后离开路由：结果与最快保留
        val finishedClient = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 1_048_576, 524_288),
            ),
        )
        val other = controller(baseApi(), finishedClient, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        other.open(sourceA, "a1")
        other.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        val beforeLeave = other.state.value.lineSpeedResults
        assertEquals(0, other.state.value.speedTestToolbar.fastestIndex)

        other.cancelSpeedTestOnLeave()

        val afterFinishedLeave = other.state.value
        assertEquals(beforeLeave, afterFinishedLeave.lineSpeedResults)
        assertEquals(0, afterFinishedLeave.speedTestToolbar.fastestIndex)
        assertFalse(afterFinishedLeave.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Retest, afterFinishedLeave.speedTestToolbar.mainButton)

        // 离开后重开详情：结果与最快清空
        other.open(sourceA, "a1")
        val reopened = other.state.value
        assertTrue(reopened.lineSpeedResults.isEmpty())
        assertFalse(reopened.speedTestActive)
        assertFalse(reopened.speedTestCanceled)
        assertNull(reopened.speedTestToolbar.fastestIndex)
        assertEquals(SpeedTestMainButton.Start, reopened.speedTestToolbar.mainButton)
    }

    @Test
    fun enteringPlayerCancelsInFlightButKeepsFinishedAndSelectedEpisode() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf(
                            "https://l1.example/ep0.m3u8",
                            "https://l1.example/ep1.m3u8",
                        ),
                        "线路二" to listOf(
                            "https://l2.example/ep0.m3u8",
                            "https://l2.example/ep1.m3u8",
                        ),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/ep0.m3u8", "s0.ts"),
                media("https://l2.example/ep0.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/ep0.m3u8" to 100L,
                "https://l2.example/ep0.m3u8" to 2_000L,
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)

        // 进入播放页：NavHost 先 selectEpisode 再导航，离开详情路由触发 cancelSpeedTestOnLeave
        controller.selectEpisode(1)
        controller.cancelSpeedTestOnLeave()

        val left = controller.state.value
        assertFalse(left.speedTestActive)
        assertTrue(left.speedTestCanceled)
        assertEquals(1, left.selectedEpisodeIndex)
        assertTrue(left.lineSpeedResults[0] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Idle, left.lineSpeedResults[1])
        assertEquals(SpeedTestMainButton.Retest, left.speedTestToolbar.mainButton)
        assertNull(left.speedTestToolbar.fastestIndex)
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/ep0.m3u8" })

        // 在播放页期间无回写；返回同一影片详情结果仍可见且不自动重测
        advanceTimeBy(2_500)
        runCurrent()
        assertEquals(LineSpeedState.Idle, controller.state.value.lineSpeedResults[1])
        assertEquals(left.lineSpeedResults, controller.state.value.lineSpeedResults)
        assertEquals(2, client.playlistRequests.size)
    }

    @Test
    fun speedTestFailureDoesNotAffectDetailDefaultLineOrCache() = runTest {
        val api = baseApi()
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                "https://l1.example/index.m3u8" to PlaylistFetchResult.Unreachable,
                "https://l2.example/index.m3u8" to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-VERSION:3\n",
                    "https://l2.example/index.m3u8",
                ),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        val before = controller.state.value

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        val after = controller.state.value
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), after.lineSpeedResults[0])
        assertEquals(LineSpeedState.Unsupported, after.lineSpeedResults[1])
        assertFalse(after.error)
        assertFalse(after.loading)
        assertEquals(before.detail, after.detail)
        assertEquals(before.selectedLineIndex, after.selectedLineIndex)
        assertEquals(before.selectedEpisodeIndex, after.selectedEpisodeIndex)
        assertEquals(SpeedTestMainButton.Retest, after.speedTestToolbar.mainButton)
        assertNull(after.speedTestToolbar.fastestIndex)
    }

    @Test
    fun startSpeedTestOnLineWithShareUrlSendsNoRequest() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("线路一" to listOf("https://x.example/share/abc")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient()
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(LineSpeedState.Unsupported, controller.state.value.lineSpeedResults[0])
        assertTrue(client.playlistRequests.isEmpty())
        assertTrue(client.probeRequests.isEmpty())
    }

    @Test
    fun openNewMovieAndReopenCancelInFlightAndClearResults() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://l1.example/index.m3u8"),
                        "线路二" to listOf("https://l2.example/index.m3u8"),
                    ),
                ),
                "${sourceA.api}?ac=videolist&ids=a2" to detailJson(
                    vodId = "a2",
                    name = "第二部影片",
                    lines = listOf("新线路" to listOf("https://l3.example/index.m3u8")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 10_000L,
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)

        // 打开另一部影片：取消在途测速并清空结果
        controller.open(sourceA, "a2")
        val otherMovie = controller.state.value
        assertFalse(otherMovie.speedTestActive)
        assertTrue(otherMovie.lineSpeedResults.isEmpty())
        assertFalse(otherMovie.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, otherMovie.speedTestToolbar.mainButton)
        assertNull(otherMovie.speedTestToolbar.fastestIndex)
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })

        // 重开同一影片：同样取消在途测速并清空结果
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)
        controller.open(sourceA, "a1")
        val reopened = controller.state.value
        assertFalse(reopened.speedTestActive)
        assertTrue(reopened.lineSpeedResults.isEmpty())
        assertFalse(reopened.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, reopened.speedTestToolbar.mainButton)
        assertEquals(2, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })

        advanceTimeBy(20_000)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
    }

    @Test
    fun selectSourceCancelsInFlightAndClearsResultsIncludingCacheHit() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://l1.example/index.m3u8"),
                        "线路二" to listOf("https://l2.example/index.m3u8"),
                    ),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    name = "源B影片",
                    lines = listOf(
                        "线路一" to listOf("https://l3.example/index.m3u8"),
                        "线路二" to listOf("https://l4.example/index.m3u8"),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
                media("https://l3.example/index.m3u8", "s0.ts"),
                media("https://l4.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l3.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l4.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l2.example/index.m3u8" to 10_000L,
                "https://l4.example/index.m3u8" to 10_000L,
            ),
        )
        val candidate = MovieSourceCandidate(
            source = sourceB,
            vodId = "b1",
            episodeCount = 2,
            title = "测试影片",
            posterUrl = null,
            year = null,
            remarks = null,
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1", candidates = listOf(candidate))
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)

        // 切换到未缓存源：取消在途测速并清空结果
        controller.selectSource(sourceB, "b1")
        val switched = controller.state.value
        assertEquals(sourceB, switched.selectedSource)
        assertFalse(switched.speedTestActive)
        assertTrue(switched.lineSpeedResults.isEmpty())
        assertFalse(switched.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, switched.speedTestToolbar.mainButton)
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })

        // 切回已缓存源（缓存命中）：同样取消在途测速并清空结果
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)
        controller.selectSource(sourceA, "a1")
        val cachedSwitch = controller.state.value
        assertEquals(sourceA, cachedSwitch.selectedSource)
        assertFalse(cachedSwitch.speedTestActive)
        assertTrue(cachedSwitch.lineSpeedResults.isEmpty())
        assertFalse(cachedSwitch.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, cachedSwitch.speedTestToolbar.mainButton)
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l4.example/index.m3u8" })
        assertEquals(1, api.fetchedUrls.count { it == "${sourceA.api}?ac=videolist&ids=a1" })

        advanceTimeBy(20_000)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
    }

    @Test
    fun retryCancelsInFlightAndClearsResultsWhileKeepingCachedDetail() = runTest {
        val api = baseApi()
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 10_000L,
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.selectLine(1)
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)

        controller.retry()

        val afterRetry = controller.state.value
        assertFalse(afterRetry.speedTestActive)
        assertTrue(afterRetry.lineSpeedResults.isEmpty())
        assertFalse(afterRetry.speedTestCanceled)
        assertFalse(afterRetry.error)
        assertEquals(SpeedTestMainButton.Start, afterRetry.speedTestToolbar.mainButton)
        assertEquals(0, afterRetry.selectedLineIndex)
        assertEquals("a1", afterRetry.selectedVodId)
        assertEquals(2, api.fetchedUrls.count { it == "${sourceA.api}?ac=videolist&ids=a1" })
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })

        advanceTimeBy(20_000)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
    }

    @Test
    fun retryWithoutCachedDetailKeepsSpeedResultsCleared() = runTest {
        val api = ScriptedSourceApi(responses = emptyMap())
        val controller = controller(
            api,
            FakeSpeedProbeClient(),
            CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.open(sourceA, "a1")
        assertTrue(controller.state.value.error)

        controller.retry()

        val state = controller.state.value
        assertTrue(state.error)
        assertNull(state.detail)
        assertTrue(state.lineSpeedResults.isEmpty())
        assertFalse(state.speedTestActive)
        assertFalse(state.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, state.speedTestToolbar.mainButton)
    }

    @Test
    fun selectLineAndEpisodeDuringActiveSpeedTestKeepResultsAndDoNotRetest() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf(
                            "https://l1.example/ep0.m3u8",
                            "https://l1.example/ep1.m3u8",
                        ),
                        "线路二" to listOf(
                            "https://l2.example/ep0.m3u8",
                            "https://l2.example/ep1.m3u8",
                        ),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/ep0.m3u8", "s0.ts"),
                media("https://l2.example/ep0.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/ep0.m3u8" to 100L,
                "https://l2.example/ep0.m3u8" to 2_000L,
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        val before = controller.state.value.lineSpeedResults
        assertTrue(before[0] is LineSpeedState.Success)
        assertTrue(before[1] is LineSpeedState.Testing)
        val requestsBefore = client.playlistRequests.toList()

        controller.selectLine(1)
        controller.selectEpisode(1)

        val midway = controller.state.value
        assertEquals(1, midway.selectedLineIndex)
        assertEquals(1, midway.selectedEpisodeIndex)
        assertEquals(before, midway.lineSpeedResults)
        assertTrue(midway.speedTestActive)
        assertEquals(requestsBefore, client.playlistRequests)

        advanceTimeBy(2_000)
        runCurrent()
        val done = controller.state.value
        assertEquals(1, done.selectedLineIndex)
        assertEquals(1, done.selectedEpisodeIndex)
        assertTrue(done.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(done.lineSpeedResults[1] is LineSpeedState.Success)
        assertFalse(done.speedTestActive)
        assertEquals(requestsBefore, client.playlistRequests)
    }

    @Test
    fun speedTestAlwaysMeasuresEpisodeZeroRegardlessOfSelectedLineOrEpisode() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf(
                            "https://l1.example/ep0.m3u8",
                            "https://l1.example/ep1.m3u8",
                        ),
                        "线路二" to listOf(
                            "https://l2.example/ep0.m3u8",
                            "https://l2.example/ep1.m3u8",
                        ),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/ep0.m3u8", "s0.ts"),
                media("https://l2.example/ep0.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.selectLine(1)
        controller.selectEpisode(1)

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        val done = controller.state.value
        assertEquals(1, done.selectedLineIndex)
        assertEquals(1, done.selectedEpisodeIndex)
        assertTrue(done.lineSpeedResults.values.all { it is LineSpeedState.Success })
        assertEquals(
            setOf("https://l1.example/ep0.m3u8", "https://l2.example/ep0.m3u8"),
            client.playlistRequests.toSet(),
        )
        assertEquals(2, client.playlistRequests.size)
        assertTrue(client.playlistRequests.none { it.contains("ep1") })

        // 测完后再切换选集/线路：保留结果且不重测
        val results = done.lineSpeedResults
        controller.selectEpisode(0)
        controller.selectLine(0)
        assertEquals(results, controller.state.value.lineSpeedResults)
        assertEquals(2, client.playlistRequests.size)
    }

    @Test
    fun retestWhileActiveCancelsOldRoundAndStartsFreshRound() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf(
                "https://l1.example/index.m3u8" to 100L,
                "https://l2.example/index.m3u8" to 2_000L,
            ),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults[0] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults[1] is LineSpeedState.Testing)

        controller.retestSpeedTest()

        val restarted = controller.state.value
        assertTrue(restarted.speedTestActive)
        assertFalse(restarted.speedTestCanceled)
        assertEquals(LineSpeedState.Testing(SpeedTestPhase.Preflight), restarted.lineSpeedResults[0])
        assertEquals(LineSpeedState.Testing(SpeedTestPhase.Preflight), restarted.lineSpeedResults[1])
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })

        advanceTimeBy(2_500)
        runCurrent()
        val done = controller.state.value
        assertFalse(done.speedTestActive)
        assertTrue(done.lineSpeedResults.values.all { it is LineSpeedState.Success })
        assertEquals(2, client.playlistRequests.count { it == "https://l1.example/index.m3u8" })
        assertEquals(2, client.playlistRequests.count { it == "https://l2.example/index.m3u8" })
    }

    @Test
    fun afterLeaveOpeningAnotherMovieOrReopeningClearsKeptResults() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://l1.example/index.m3u8"),
                        "线路二" to listOf("https://l2.example/index.m3u8"),
                    ),
                ),
                "${sourceA.api}?ac=videolist&ids=a2" to detailJson(
                    vodId = "a2",
                    name = "第二部影片",
                    lines = listOf("新线路" to listOf("https://l3.example/index.m3u8")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 1_048_576, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        val finished = controller.state.value.lineSpeedResults
        assertTrue(finished.isNotEmpty())

        // 完成一轮后离开并返回同一影片：结果保留、主按钮为重新测速
        controller.cancelSpeedTestOnLeave()
        assertEquals(finished, controller.state.value.lineSpeedResults)
        assertEquals(SpeedTestMainButton.Retest, controller.state.value.speedTestToolbar.mainButton)

        // 打开另一部影片：清空结果
        controller.open(sourceA, "a2")
        val other = controller.state.value
        assertTrue(other.lineSpeedResults.isEmpty())
        assertFalse(other.speedTestActive)
        assertFalse(other.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, other.speedTestToolbar.mainButton)

        // 重开同一影片详情：同样清空，不恢复上次结果
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults.isNotEmpty())
        controller.cancelSpeedTestOnLeave()
        controller.open(sourceA, "a1")
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
        assertFalse(controller.state.value.speedTestActive)
        assertFalse(controller.state.value.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, controller.state.value.speedTestToolbar.mainButton)
    }

    @Test
    fun speedTestFailureAndUnsupportedKeepDefaultLineDetailCacheFavoritesAndPlaybackRecords() = runTest {
        val candidateB = MovieSourceCandidate(
            source = sourceB,
            vodId = "b1",
            episodeCount = 1,
            title = "测试影片",
            posterUrl = null,
            year = null,
            remarks = null,
        )
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://x.example/share/abc"),
                        "线路二" to listOf("https://l1.example/index.m3u8"),
                    ),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    name = "源B影片",
                    lines = listOf("线路一" to listOf("https://l3.example/index.m3u8")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                "https://l1.example/index.m3u8" to PlaylistFetchResult.Unreachable,
            ),
        )
        val favorite = Favorite(ruleId = sourceA.ruleId, vodId = "a1", title = "测试影片", savedAtMillis = 10L)
        val record = PlayRecord(
            ruleId = sourceA.ruleId,
            vodId = "a1",
            title = "测试影片",
            lineIndex = 1,
            lineName = "线路二",
            episodeIndex = 0,
            episodeName = "第01集",
            positionMs = 1_000L,
            durationMs = 5_000L,
            updatedAtMillis = 20L,
        )
        val store = InMemoryUserDataStore(UserData(favorites = listOf(favorite), playRecords = listOf(record)))
        val beforeUserData = store.read()
        val favoritesController = FavoritesController(
            userDataStore = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
            clock = { 99L },
        )
        favoritesController.start()
        val historyController = PlayHistoryController(
            userDataStore = store,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        historyController.start()
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1", candidates = listOf(candidateB))
        val before = controller.state.value
        assertEquals(1, before.selectedLineIndex)
        assertEquals(0, before.selectedEpisodeIndex)

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        val after = controller.state.value
        assertEquals(LineSpeedState.Unsupported, after.lineSpeedResults[0])
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), after.lineSpeedResults[1])
        assertTrue(client.playlistRequests.none { it.contains("/share/") })
        assertFalse(after.error)
        assertFalse(after.loading)
        assertEquals(before.detail, after.detail)
        assertEquals(before.selectedLineIndex, after.selectedLineIndex)
        assertEquals(before.selectedEpisodeIndex, after.selectedEpisodeIndex)
        assertNull(after.speedTestToolbar.fastestIndex)
        assertEquals(listOf(favorite), favoritesController.favorites.value)
        assertEquals(listOf(record), historyController.records.value)
        assertEquals(beforeUserData, store.read())

        // 详情缓存未受影响：切到候选源再切回主源走缓存命中，不重新拉取主源详情
        controller.selectSource(sourceB, "b1")
        controller.selectSource(sourceA, "a1")
        assertEquals(1, api.fetchedUrls.count { it == "${sourceA.api}?ac=videolist&ids=a1" })
        assertEquals(before.detail, controller.state.value.detail)
        assertEquals(1, controller.state.value.selectedLineIndex)
    }

    @Test
    fun probeSegmentExceptionFailsLineAndFinishesRound() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts", "s1.ts"),
                media("https://l2.example/index.m3u8", "s0.ts", "s1.ts"),
            ),
            probeFailures = mapOf("https://l1.example/s0.ts" to IllegalStateException("probe exploded")),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        controller.startSpeedTest()
        runCurrent()

        val state = controller.state.value
        assertFalse(state.speedTestActive)
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), state.lineSpeedResults[0])
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), state.lineSpeedResults[1])
        assertFalse(state.lineSpeedResults.values.any { it is LineSpeedState.Testing })
        assertEquals(SpeedTestMainButton.Retest, state.speedTestToolbar.mainButton)
    }

    @Test
    fun unexpectedRunnerFailureEndsRoundAndFailsTestingLines() = runTest {
        val throwingRunner = object : LineSpeedTestRunner(FakeSpeedProbeClient()) {
            override suspend fun run(
                urls: List<String>,
                onUpdate: (index: Int, state: LineSpeedState) -> Unit,
            ): Map<Int, LineSpeedState> {
                onUpdate(0, LineSpeedState.Testing(SpeedTestPhase.Sampling))
                throw IllegalStateException("runner exploded")
            }
        }
        val controller = DetailController(
            repository = DetailRepository(baseApi()),
            speedTestRunner = throwingRunner,
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.open(sourceA, "a1")

        controller.startSpeedTest()
        runCurrent()

        val state = controller.state.value
        assertFalse(state.speedTestActive)
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), state.lineSpeedResults[0])
        assertEquals(LineSpeedState.Idle, state.lineSpeedResults[1])
        assertFalse(state.lineSpeedResults.values.any { it is LineSpeedState.Testing })
    }
}
