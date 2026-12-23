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
 * [DetailController] 线路测速接线与生命周期测试（2026-12-23 全源平铺修订）：
 * - `open` 并发拉取全部候选源详情；平铺派生可播放线路与无法播放线路；
 * - 测速对页面内全部可播放线路第 0 集执行，按 resolve 后 URL 去重并共享结果；
 * - 渐进刷新/取消/重新测速；切源、选线、选集保留结果且不重测；
 * - 离开详情路由取消在途并保留已完成；重开/换片清空；单源失败可重试；
 * - 测速失败/不支持不影响详情、默认线路、收藏与播放记录；
 * - 不再有「选最快」操作，最快以 URL 标记。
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

    private fun candidateB(vodId: String = "b1"): MovieSourceCandidate = MovieSourceCandidate(
        source = sourceB,
        vodId = vodId,
        episodeCount = 1,
        title = "测试影片",
        posterUrl = null,
        year = null,
        remarks = null,
    )

    @Test
    fun startSpeedTestReportsProgressiveStatesKeyedByResolvedUrl() = runTest {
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

        controller.startSpeedTest()
        val running = controller.state.value
        assertTrue(running.speedTestActive)
        assertEquals(SpeedTestMainButton.Testing(0, 2), running.speedTestToolbar.mainButton)

        advanceTimeBy(100)
        runCurrent()
        val midway = controller.state.value
        assertTrue(midway.lineSpeedResults["https://l1.example/index.m3u8"] is LineSpeedState.Success)
        assertTrue(midway.lineSpeedResults["https://l2.example/index.m3u8"] is LineSpeedState.Testing)

        advanceTimeBy(1_000)
        runCurrent()
        val done = controller.state.value
        assertFalse(done.speedTestActive)
        val l1 = done.lineSpeedResults["https://l1.example/index.m3u8"] as LineSpeedState.Success
        val l2 = done.lineSpeedResults["https://l2.example/index.m3u8"] as LineSpeedState.Success
        assertEquals(320, l1.startupMs)
        assertEquals(2_097_152, l2.throughputBps)
        assertEquals(2, done.speedTestToolbar.completed)
        assertEquals(2, done.speedTestToolbar.total)
        assertEquals("https://l2.example/index.m3u8", done.speedTestToolbar.fastestUrl)
        assertEquals(SpeedTestMainButton.Retest, done.speedTestToolbar.mainButton)
    }

    @Test
    fun cancelSpeedTestKeepsCompletedUrlResetsUnfinishedAndHidesFastest() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 1_000_000, 524_288),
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
        controller.cancelSpeedTest()

        val state = controller.state.value
        assertFalse(state.speedTestActive)
        assertTrue(state.speedTestCanceled)
        assertTrue(state.lineSpeedResults["https://l1.example/index.m3u8"] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Idle, state.lineSpeedResults["https://l2.example/index.m3u8"])
        assertNull(state.speedTestToolbar.fastestUrl)
        assertEquals(SpeedTestMainButton.Retest, state.speedTestToolbar.mainButton)
        assertEquals(1, client.cancelledPlaylistRequests.count { it == "https://l2.example/index.m3u8" })

        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(LineSpeedState.Idle, controller.state.value.lineSpeedResults["https://l2.example/index.m3u8"])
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
        assertTrue(controller.state.value.lineSpeedResults["https://l1.example/index.m3u8"] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults["https://l2.example/index.m3u8"] is LineSpeedState.Testing)

        controller.retestSpeedTest()

        val restarted = controller.state.value
        assertTrue(restarted.speedTestActive)
        assertFalse(restarted.speedTestCanceled)
        assertEquals(
            LineSpeedState.Testing(SpeedTestPhase.Preflight),
            restarted.lineSpeedResults["https://l1.example/index.m3u8"],
        )
        assertEquals(
            LineSpeedState.Testing(SpeedTestPhase.Preflight),
            restarted.lineSpeedResults["https://l2.example/index.m3u8"],
        )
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
    fun selectLineAndEpisodeKeepResultsAndDoNotRetest() = runTest {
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
        assertTrue(before["https://l1.example/ep0.m3u8"] is LineSpeedState.Success)
        assertTrue(before["https://l2.example/ep0.m3u8"] is LineSpeedState.Testing)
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
        assertTrue(done.lineSpeedResults.values.all { it is LineSpeedState.Success })
        assertFalse(done.speedTestActive)
        assertEquals(requestsBefore, client.playlistRequests)
        // 测速固定测第 0 集，与当前选集无关
        assertEquals(
            setOf("https://l1.example/ep0.m3u8", "https://l2.example/ep0.m3u8"),
            client.playlistRequests.toSet(),
        )
    }

    @Test
    fun duplicateResolvedUrlsAcrossSourcesShareOneProbeAndOneResult() = runTest {
        // 不同播放源的同址线路不合并成一行，但测速仍按 resolve 后 URL 去重、共享结果与最快标记。
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("gsyun" to listOf("https://v.example/play/abc")),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    name = "源B影片",
                    lines = listOf("gsm3u8" to listOf("https://v.example/play/abc/index.m3u8")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://v.example/play/abc/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://v.example/play/abc/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1", candidates = listOf(candidateB()))

        val state = controller.state.value
        assertEquals(listOf("源A · gsyun", "源B · gsm3u8"), state.playableLines.map { it.displayName })
        assertEquals(listOf("https://v.example/play/abc/index.m3u8"), state.speedTestUrls)

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(1, client.playlistRequests.size)
        val done = controller.state.value
        assertEquals(1, done.speedTestToolbar.total)
        assertEquals(1, done.speedTestToolbar.completed)
        assertTrue(done.lineSpeedResults["https://v.example/play/abc/index.m3u8"] is LineSpeedState.Success)
        // 两行都映射到同一 URL，共享同一个结果
        assertTrue(done.playableLines.all { it.resolvedUrl == "https://v.example/play/abc/index.m3u8" })
    }

    @Test
    fun mergedSameSourceLineIsProbedOnceAndReceivesSharedFastestBadge() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "hhyun" to listOf("https://v.example/play/abc"),
                        "hhm3u8" to listOf("https://v.example/play/abc/index.m3u8"),
                        "other" to listOf("https://slow.example/1.m3u8"),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://v.example/play/abc/index.m3u8", "s0.ts"),
                media("https://slow.example/1.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://v.example/play/abc/s0.ts" to SegmentProbeResult.Success(200, 9_000_000, 524_288),
                "https://slow.example/s0.ts" to SegmentProbeResult.Success(900, 1_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        val state = controller.state.value
        assertEquals(
            listOf("源A · hhyun|hhm3u8", "源A · other"),
            state.playableLines.map { it.displayName },
        )
        assertEquals(
            listOf("https://v.example/play/abc/index.m3u8", "https://slow.example/1.m3u8"),
            state.speedTestUrls,
        )

        controller.startSpeedTest()
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(2, client.playlistRequests.size)
        val done = controller.state.value
        val mergedRow = done.playableLines.first()
        assertEquals("https://v.example/play/abc/index.m3u8", mergedRow.resolvedUrl)
        assertEquals(mergedRow.resolvedUrl, done.speedTestToolbar.fastestUrl)
        assertTrue(done.lineSpeedResults[mergedRow.resolvedUrl] is LineSpeedState.Success)
    }

    @Test
    fun crossSourceSameUrlLinesStayIndependentButShareResultsAndFastestBadge() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "hhyun" to listOf("https://v.example/play/abc"),
                        "other" to listOf("https://slow.example/1.m3u8"),
                    ),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    name = "源B影片",
                    lines = listOf("hhm3u8" to listOf("https://v.example/play/abc/index.m3u8")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://v.example/play/abc/index.m3u8", "s0.ts"),
                media("https://slow.example/1.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://v.example/play/abc/s0.ts" to SegmentProbeResult.Success(200, 9_000_000, 524_288),
                "https://slow.example/s0.ts" to SegmentProbeResult.Success(900, 1_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1", candidates = listOf(candidateB()))

        val opened = controller.state.value
        assertEquals(
            listOf("源A · hhyun", "源A · other", "源B · hhm3u8"),
            opened.playableLines.map { it.displayName },
        )
        assertEquals(
            listOf("https://v.example/play/abc/index.m3u8", "https://slow.example/1.m3u8"),
            opened.speedTestUrls,
        )

        controller.startSpeedTest()
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals(2, client.playlistRequests.size)
        val done = controller.state.value
        assertEquals("https://v.example/play/abc/index.m3u8", done.speedTestToolbar.fastestUrl)
        val shared = done.playableLines.filter {
            it.option.source == sourceA || it.option.source == sourceB
        }.filter { it.resolvedUrl == "https://v.example/play/abc/index.m3u8" }
        assertEquals(2, shared.size)
        assertTrue(shared.all { it.resolvedUrl == done.speedTestToolbar.fastestUrl })
        assertTrue(done.lineSpeedResults[done.speedTestToolbar.fastestUrl] is LineSpeedState.Success)
    }

    @Test
    fun speedTestMeasuresAllPlayableLinesAcrossSources() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("A线路一" to listOf("https://l1.example/index.m3u8")),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    name = "源B影片",
                    lines = listOf(
                        "B线路一" to listOf("https://l3.example/index.m3u8"),
                        "B线路二" to listOf("https://l4.example/index.m3u8"),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l3.example/index.m3u8", "s0.ts"),
                media("https://l4.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l3.example/s0.ts" to SegmentProbeResult.Success(200, 1_000_000, 524_288),
                "https://l4.example/s0.ts" to SegmentProbeResult.Success(200, 500_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1", candidates = listOf(candidateB()))

        val opened = controller.state.value
        assertEquals(3, opened.playableLines.size)
        assertEquals(listOf("源A · A线路一", "源B · B线路一", "源B · B线路二"), opened.playableLines.map { it.displayName })
        assertEquals(3, opened.speedTestUrls.size)

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(3, client.playlistRequests.size)
        val done = controller.state.value
        assertEquals(3, done.speedTestToolbar.completed)
        assertTrue(done.lineSpeedResults.values.all { it is LineSpeedState.Success })
        assertEquals("https://l1.example/index.m3u8", done.speedTestToolbar.fastestUrl)

        // 点击平铺线路行切到源B并选中对应线路（不重测、不丢结果）
        val bLine = done.playableLines.first { it.option.source == sourceB && it.lineIndex == 1 }
        controller.selectLine(bLine.option, bLine.lineIndex)
        val switched = controller.state.value
        assertEquals(sourceB, switched.selectedSource)
        assertEquals("b1", switched.selectedVodId)
        assertEquals(1, switched.selectedLineIndex)
        assertEquals(done.lineSpeedResults, switched.lineSpeedResults)
        assertEquals(3, client.playlistRequests.size)
    }

    @Test
    fun openingDetailLoadsAllCandidateSourceDetailsAndFailedSourceCanBeRetried() = runTest {
        val responses = mutableMapOf(
            "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                lines = listOf("A线路一" to listOf("https://l1.example/index.m3u8")),
            ),
        )
        val api = object : com.github.shirorikka.takanashi.data.source.SourceApi {
            override suspend fun fetch(url: String): String =
                responses[url] ?: throw IllegalStateException("No scripted response for URL: $url")
        }
        val controller = DetailController(
            repository = DetailRepository(api),
            speedTestRunner = LineSpeedTestRunner(FakeSpeedProbeClient()),
            scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler)),
        )
        controller.open(sourceA, "a1", candidates = listOf(candidateB()))

        val state = controller.state.value
        assertEquals(1, state.playableLines.size)
        val optionB = state.sources.first { it.source == sourceB }
        assertTrue(state.sourceState(optionB) is SourceDetailState.Failed)
        assertFalse(state.error) // 当前选中（主源）已加载，不因候选源失败而整页报错

        // 点击失败源 chip：选中并重试（仍失败保持 Failed）
        controller.selectSource(sourceB, "b1")
        val afterSelect = controller.state.value
        assertEquals(sourceB, afterSelect.selectedSource)
        assertTrue(afterSelect.error)

        // 让源B成功后再点击重试
        responses["${sourceB.api}?ac=videolist&ids=b1"] = detailJson(
            vodId = "b1",
            name = "源B影片",
            lines = listOf("B线路一" to listOf("https://l3.example/index.m3u8")),
        )
        controller.retry()

        val recovered = controller.state.value
        assertFalse(recovered.error)
        assertEquals("源B影片", recovered.detail?.title)
        assertEquals(2, recovered.playableLines.size)
        assertEquals(listOf("源A · A线路一", "源B · B线路一"), recovered.playableLines.map { it.displayName })
    }

    @Test
    fun switchingSourceAndRetryKeepSpeedResults() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("线路一" to listOf("https://l1.example/index.m3u8")),
                ),
                "${sourceB.api}?ac=videolist&ids=b1" to detailJson(
                    vodId = "b1",
                    name = "源B影片",
                    lines = listOf("线路一" to listOf("https://l2.example/index.m3u8")),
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
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1", candidates = listOf(candidateB()))
        controller.startSpeedTest()
        advanceTimeBy(1_000)
        runCurrent()
        val results = controller.state.value.lineSpeedResults
        assertTrue(results.isNotEmpty())

        controller.selectSource(sourceB, "b1")
        val switched = controller.state.value
        assertEquals(sourceB, switched.selectedSource)
        assertEquals(results, switched.lineSpeedResults)

        controller.retry()
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(results, controller.state.value.lineSpeedResults)
    }

    @Test
    fun shareLinesAreUnplayableFoldedAndNotTested() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "dytt" to listOf("https://x.example/share/abc"),
                        "线路二" to listOf("https://l1.example/index.m3u8"),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf(media("https://l1.example/index.m3u8", "s0.ts")),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        val state = controller.state.value
        assertEquals(1, state.selectedLineIndex) // 默认线路跳过无法播放线路
        assertEquals(listOf("线路二"), state.playableLines.map { it.line.displayName })
        assertEquals(listOf("dytt"), state.unplayableLines.map { it.line.displayName })

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(listOf("https://l1.example/index.m3u8"), client.playlistRequests)
        assertTrue(client.playlistRequests.none { it.contains("/share/") })
        assertEquals(setOf("https://l1.example/index.m3u8"), controller.state.value.lineSpeedResults.keys)
    }

    @Test
    fun detailWithOnlyShareLinesHasNoPlayableLineOrDefaultSelection() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("云播线路" to listOf("https://x.example/share/abc")),
                ),
            ),
        )
        val controller = controller(api, FakeSpeedProbeClient(), CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        val state = controller.state.value
        assertFalse(state.loading)
        assertTrue(state.playableLines.isEmpty())
        assertEquals(1, state.unplayableLines.size)
        assertNull(state.selectedLine)
        assertNull(state.selectedEpisodeIndex)
        assertTrue(state.speedTestUrls.isEmpty())

        controller.startSpeedTest()
        assertFalse(controller.state.value.speedTestActive)
        assertTrue(controller.state.value.lineSpeedResults.isEmpty())
    }

    @Test
    fun directMediaLineIsProbedOnceWithRangeAndScored() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf("直链" to listOf("https://cdn.example/video.mp4")),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            probes = mapOf(
                "https://cdn.example/video.mp4" to SegmentProbeResult.Success(250, 3_000_000, 524_288),
            ),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        assertEquals(0, client.playlistRequests.size)
        assertEquals(1, client.probeRequests.size)
        assertEquals("https://cdn.example/video.mp4", client.probeRequests.single().first)
        val success = controller.state.value.lineSpeedResults["https://cdn.example/video.mp4"] as LineSpeedState.Success
        assertEquals(250, success.startupMs)
        assertEquals(3_000_000, success.throughputBps)
        assertNull(success.bandwidthBps)
    }

    @Test
    fun leaveDetailCancelsInFlightKeepsCompletedAndReopenClears() = runTest {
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
                media("https://l3.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l1.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
                "https://l3.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            playlistDelays = mapOf("https://l2.example/index.m3u8" to 10_000L),
        )
        val controller = controller(api, client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")
        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()
        assertTrue(controller.state.value.lineSpeedResults["https://l1.example/index.m3u8"] is LineSpeedState.Success)
        assertTrue(controller.state.value.lineSpeedResults["https://l2.example/index.m3u8"] is LineSpeedState.Testing)

        controller.cancelSpeedTestOnLeave()

        val left = controller.state.value
        assertFalse(left.speedTestActive)
        assertTrue(left.lineSpeedResults["https://l1.example/index.m3u8"] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Idle, left.lineSpeedResults["https://l2.example/index.m3u8"])
        assertNull(left.speedTestToolbar.fastestUrl)
        assertEquals(SpeedTestMainButton.Retest, left.speedTestToolbar.mainButton)
        val kept = left.lineSpeedResults

        // 返回同一影片：已完成结果保留（不重新拉详情）
        controller.cancelSpeedTestOnLeave()
        assertEquals(kept, controller.state.value.lineSpeedResults)

        // 打开另一部影片：清空测速结果并重新开始
        controller.open(sourceA, "a2")
        val other = controller.state.value
        assertTrue(other.lineSpeedResults.isEmpty())
        assertFalse(other.speedTestActive)
        assertFalse(other.speedTestCanceled)
        assertEquals(SpeedTestMainButton.Start, other.speedTestToolbar.mainButton)
        assertTrue(other.playableLines.all { it.option.vodId == "a2" })
    }

    @Test
    fun speedTestFailureAndUnsupportedKeepDetailFavoritesAndPlaybackRecords() = runTest {
        val api = ScriptedSourceApi(
            responses = mapOf(
                "${sourceA.api}?ac=videolist&ids=a1" to detailJson(
                    lines = listOf(
                        "线路一" to listOf("https://x.example/share/abc"),
                        "线路二" to listOf("https://l1.example/index.m3u8"),
                    ),
                ),
            ),
        )
        val client = FakeSpeedProbeClient(
            playlists = mapOf("https://l1.example/index.m3u8" to PlaylistFetchResult.Unreachable),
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
        controller.open(sourceA, "a1")
        val before = controller.state.value
        assertEquals(1, before.selectedLineIndex)
        assertEquals(0, before.selectedEpisodeIndex)

        controller.startSpeedTest()
        advanceTimeBy(100)
        runCurrent()

        val after = controller.state.value
        assertEquals(
            LineSpeedState.Failed(SpeedTestFailure.Unreachable),
            after.lineSpeedResults["https://l1.example/index.m3u8"],
        )
        assertTrue(client.playlistRequests.none { it.contains("/share/") })
        assertFalse(after.error)
        assertFalse(after.loading)
        assertEquals(before.detail, after.detail)
        assertEquals(before.selectedLineIndex, after.selectedLineIndex)
        assertEquals(before.selectedEpisodeIndex, after.selectedEpisodeIndex)
        assertNull(after.speedTestToolbar.fastestUrl)
        assertEquals(listOf(favorite), favoritesController.favorites.value)
        assertEquals(listOf(record), historyController.records.value)
        assertEquals(beforeUserData, store.read())
    }

    @Test
    fun probeExceptionFailsLineAndFinishesRound() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                media("https://l1.example/index.m3u8", "s0.ts"),
                media("https://l2.example/index.m3u8", "s0.ts"),
            ),
            probes = mapOf(
                "https://l2.example/s0.ts" to SegmentProbeResult.Success(200, 2_000_000, 524_288),
            ),
            probeFailures = mapOf("https://l1.example/s0.ts" to IllegalStateException("probe exploded")),
        )
        val controller = controller(baseApi(), client, CoroutineScope(UnconfinedTestDispatcher(testScheduler)))
        controller.open(sourceA, "a1")

        controller.startSpeedTest()
        runCurrent()

        val state = controller.state.value
        assertFalse(state.speedTestActive)
        assertEquals(
            LineSpeedState.Failed(SpeedTestFailure.Unreachable),
            state.lineSpeedResults["https://l1.example/index.m3u8"],
        )
        assertTrue(state.lineSpeedResults["https://l2.example/index.m3u8"] is LineSpeedState.Success)
        assertFalse(state.lineSpeedResults.values.any { it is LineSpeedState.Testing })
        assertEquals(SpeedTestMainButton.Retest, state.speedTestToolbar.mainButton)
    }

    @Test
    fun unexpectedRunnerFailureEndsRoundAndFailsTestingUrls() = runTest {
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
        assertEquals(
            LineSpeedState.Failed(SpeedTestFailure.Unreachable),
            state.lineSpeedResults["https://l1.example/index.m3u8"],
        )
        assertEquals(LineSpeedState.Idle, state.lineSpeedResults["https://l2.example/index.m3u8"])
        assertFalse(state.lineSpeedResults.values.any { it is LineSpeedState.Testing })
    }
}
