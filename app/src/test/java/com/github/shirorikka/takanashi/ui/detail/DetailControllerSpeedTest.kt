package com.github.shirorikka.takanashi.ui.detail

import com.github.shirorikka.takanashi.data.config.PlaySource
import com.github.shirorikka.takanashi.data.detail.DetailRepository
import com.github.shirorikka.takanashi.data.search.MovieSourceCandidate
import com.github.shirorikka.takanashi.data.source.ScriptedSourceApi
import com.github.shirorikka.takanashi.data.speed.ByteRange
import com.github.shirorikka.takanashi.data.speed.LineSpeedState
import com.github.shirorikka.takanashi.data.speed.LineSpeedTestRunner
import com.github.shirorikka.takanashi.data.speed.PlaylistFetchResult
import com.github.shirorikka.takanashi.data.speed.SegmentProbeResult
import com.github.shirorikka.takanashi.data.speed.SpeedProbeClient
import com.github.shirorikka.takanashi.data.speed.SpeedTestFailure
import com.github.shirorikka.takanashi.data.speed.SpeedTestMainButton
import com.github.shirorikka.takanashi.data.speed.SpeedTestPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
 * [DetailController] 线路测速接线测试（#137）：启动/渐进刷新/取消/重新测速、
 * selectLine/selectEpisode 保留结果、open/selectSource/retry 清空结果、
 * 离开路由取消在途并保留已完成、测速失败不影响详情与默认线路。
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
        assertTrue(interrupted.lineSpeedResults[0] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Idle, interrupted.lineSpeedResults[1])
        assertNull(interrupted.speedTestToolbar.fastestIndex)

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

        assertEquals(beforeLeave, other.state.value.lineSpeedResults)
        assertEquals(0, other.state.value.speedTestToolbar.fastestIndex)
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
}

/** 脚本化假 [SpeedProbeClient]（可配延迟，配合 `runTest` 虚拟时间）。 */
private class FakeSpeedProbeClient(
    private val playlists: Map<String, PlaylistFetchResult> = emptyMap(),
    private val probes: Map<String, SegmentProbeResult> = emptyMap(),
    private val playlistDelays: Map<String, Long> = emptyMap(),
    private val probeDelays: Map<String, Long> = emptyMap(),
) : SpeedProbeClient {
    val playlistRequests = mutableListOf<String>()
    val probeRequests = mutableListOf<Pair<String, ByteRange>>()

    override suspend fun fetchPlaylist(url: String): PlaylistFetchResult {
        playlistRequests += url
        playlistDelays[url]?.let { delay(it) }
        return playlists[url] ?: PlaylistFetchResult.Unreachable
    }

    override suspend fun probeSegment(url: String, range: ByteRange): SegmentProbeResult {
        probeRequests += url to range
        probeDelays[url]?.let { delay(it) }
        return probes[url] ?: SegmentProbeResult.Unreachable
    }
}
