package com.github.shirorikka.takanashi.data.speed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LineSpeedTestRunner] 两阶段编排测试：注入脚本化假 [SpeedProbeClient] + `runTest`
 * 虚拟时间，不联网、不依赖真实时钟。覆盖地址分类短路、并发上限（预检 6 / 采样 3）、
 * 5s 超时、首片失败不请求中段、渐进回调与取消。
 */
class LineSpeedTestRunnerTest {

    private fun mediaPlaylist(
        base: String,
        segmentCount: Int,
    ): String = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n")
        repeat(segmentCount) { index ->
            append("#EXTINF:4.0,\n")
            append("seg$index.ts\n")
        }
        append("#EXT-X-ENDLIST\n")
    }

    @Test
    fun shareAndDirectLinkUrlsAreUnsupportedWithoutRequests() = runTest {
        val client = FakeSpeedProbeClient()
        val runner = LineSpeedTestRunner(client)
        val events = mutableListOf<Pair<Int, LineSpeedState>>()

        val result = runner.run(
            urls = listOf(
                "https://x.example/share/abc",
                "https://cdn.example/video.MP4?token=1",
                "https://cdn.example/live.m3u8",
            ),
        ) { index, state -> events += index to state }

        assertEquals(LineSpeedState.Unsupported, result[0])
        assertEquals(LineSpeedState.Unsupported, result[1])
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[2])
        assertTrue(client.playlistRequests.none { it.contains("/share/") || it.contains(".MP4") })
        assertEquals(listOf("https://cdn.example/live.m3u8"), client.playlistRequests)
        // 每条线路先收到预检测试中，再收到终态
        assertEquals(2 to LineSpeedState.Testing(SpeedTestPhase.Preflight), events.first { it.first == 2 })
    }

    @Test
    fun playPageUrlIsResolvedBeforePreflight() = runTest {
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                "https://x.example/play/abc/index.m3u8" to
                    PlaylistFetchResult.Success(mediaPlaylist("x", 1), "https://x.example/play/abc/index.m3u8"),
            ),
            probes = mapOf(
                "https://x.example/play/abc/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 120, throughputBps = 2_000_000, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf("https://x.example/play/abc"))

        assertTrue(result[0] is LineSpeedState.Success)
        assertEquals(listOf("https://x.example/play/abc/index.m3u8"), client.playlistRequests)
    }

    @Test
    fun successfulLineEmitsProgressiveStatesAndUsesFirstTtfbAndMiddleThroughput() = runTest {
        val playlistUrl = "https://cdn.example/a/index.m3u8"
        val finalUrl = "https://cdn.example/redirected/index.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("a", 4), finalUrl),
            ),
            probes = mapOf(
                "https://cdn.example/redirected/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 320, throughputBps = 9_000_000, bytesRead = 524_288),
                "https://cdn.example/redirected/seg2.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 1_258_291, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)
        val events = mutableListOf<Pair<Int, LineSpeedState>>()

        val result = runner.run(listOf(playlistUrl)) { index, state -> events += index to state }

        val expected = LineSpeedState.Success(
            startupMs = 320,
            throughputBps = 1_258_291,
            score = lineSpeedScore(320, 1_258_291),
        )
        assertEquals(expected, result[0])
        assertNull((result[0] as LineSpeedState.Success).bandwidthBps)
        assertNull((result[0] as LineSpeedState.Success).resolution)
        // 首片：bytes=0-524287；中段片：size / 2 = 2
        assertEquals(
            listOf(
                "https://cdn.example/redirected/seg0.ts" to ByteRange(0, 524_288),
                "https://cdn.example/redirected/seg2.ts" to ByteRange(0, 524_288),
            ),
            client.probeRequests,
        )
        assertEquals(
            listOf(
                0 to LineSpeedState.Testing(SpeedTestPhase.Preflight),
                0 to LineSpeedState.Testing(SpeedTestPhase.Sampling),
                0 to expected,
            ),
            events,
        )
    }

    @Test
    fun singleSegmentLineProbesOnlyOnceAndReusesItForThroughput() = runTest {
        val playlistUrl = "https://cdn.example/one.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("o", 1), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 250, throughputBps = 1_048_576, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertEquals(
            LineSpeedState.Success(
                startupMs = 250,
                throughputBps = 1_048_576,
                score = lineSpeedScore(250, 1_048_576),
            ),
            result[0],
        )
        assertEquals(1, client.probeRequests.size)
    }

    @Test
    fun firstSegmentFailureSkipsMiddleSegment() = runTest {
        val playlistUrl = "https://cdn.example/fail.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("f", 4), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to SegmentProbeResult.Unreachable,
                "https://cdn.example/seg2.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 2_000_000, bytesRead = 100),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[0])
        assertEquals(listOf("https://cdn.example/seg0.ts"), client.probeRequests.map { it.first })
    }

    @Test
    fun middleSegmentFailureFailsLine() = runTest {
        val playlistUrl = "https://cdn.example/mid.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("m", 4), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 2_000_000, bytesRead = 100),
                "https://cdn.example/seg2.ts" to SegmentProbeResult.Timeout,
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Timeout), result[0])
    }

    @Test
    fun zeroBytesProbeCountsAsUnreachable() = runTest {
        val playlistUrl = "https://cdn.example/zero.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("z", 1), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 50, throughputBps = 0, bytesRead = 0),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[0])
    }

    @Test
    fun preflightTimeoutIsFiveSecondsPerLine() = runTest {
        val slowUrl = "https://cdn.example/slow.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(slowUrl to PlaylistFetchResult.Success("#EXTM3U\n", slowUrl)),
            playlistDelays = mapOf(slowUrl to 30_000),
        )
        val runner = LineSpeedTestRunner(client)

        val startedAt = testScheduler.currentTime
        val result = runner.run(listOf(slowUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Timeout), result[0])
        assertEquals(5_000, testScheduler.currentTime - startedAt)
    }

    @Test
    fun perRequestProbeTimeoutIsFiveSeconds() = runTest {
        val playlistUrl = "https://cdn.example/slow-seg.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("s", 1), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 1_000, bytesRead = 100),
            ),
            probeDelays = mapOf("https://cdn.example/seg0.ts" to 30_000),
        )
        val runner = LineSpeedTestRunner(client)

        val startedAt = testScheduler.currentTime
        val result = runner.run(listOf(playlistUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Timeout), result[0])
        assertEquals(5_000, testScheduler.currentTime - startedAt)
    }

    @Test
    fun preflightClassifiesNonHlsEmptyMediaMasterAndUnreachable() = runTest {
        val nonHls = "https://cdn.example/html.m3u8"
        val empty = "https://cdn.example/empty.m3u8"
        val master = "https://cdn.example/master.m3u8"
        val unreachable = "https://cdn.example/404.m3u8"
        val timeout = "https://cdn.example/timeout.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                nonHls to PlaylistFetchResult.Success("<html>not hls</html>", nonHls),
                empty to PlaylistFetchResult.Success("#EXTM3U\n#EXT-X-VERSION:3\n", empty),
                master to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nlow.m3u8\n",
                    master,
                ),
                unreachable to PlaylistFetchResult.Unreachable,
                timeout to PlaylistFetchResult.Timeout,
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(nonHls, empty, master, unreachable, timeout))

        assertEquals(LineSpeedState.Unsupported, result[0])
        assertEquals(LineSpeedState.Unsupported, result[1])
        assertEquals(LineSpeedState.Unsupported, result[2])
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[3])
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Timeout), result[4])
        assertTrue(client.probeRequests.isEmpty())
    }

    @Test
    fun preflightRunsAtMostSixConcurrentlyAndSamplingAtMostThreeLines() = runTest {
        val playlistUrls = (0 until 8).map { "https://cdn$it.example/l.m3u8" }
        val client = FakeSpeedProbeClient(
            playlists = playlistUrls.associateWith { url ->
                PlaylistFetchResult.Success(mediaPlaylist("p", 2), url)
            },
            probes = playlistUrls.flatMap { url ->
                val base = url.substringBeforeLast("/")
                listOf(
                    "$base/seg0.ts" to SegmentProbeResult.Success(100, 1_000_000, 524_288),
                    "$base/seg1.ts" to SegmentProbeResult.Success(100, 1_000_000, 524_288),
                )
            }.toMap(),
            playlistDelays = playlistUrls.associateWith { 100L },
            probeDelays = playlistUrls.flatMap { url ->
                val base = url.substringBeforeLast("/")
                listOf("$base/seg0.ts" to 100L, "$base/seg1.ts" to 100L)
            }.toMap(),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(playlistUrls)

        assertEquals(8, result.size)
        assertTrue(result.values.all { it is LineSpeedState.Success })
        assertEquals(6, client.maxInFlightPlaylists)
        // 采样以线路为单位并发 3：同一时刻最多 3 条线路在发分片请求
        assertEquals(3, client.maxInFlightProbes)
        assertEquals(16, client.probeRequests.size)
    }

    @Test
    fun resultsAreReportedProgressivelyAsEachLineFinishes() = runTest {
        val fast = "https://cdn.example/fast.m3u8"
        val slow = "https://cdn.example/slow.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                fast to PlaylistFetchResult.Success(mediaPlaylist("f", 1), fast),
                slow to PlaylistFetchResult.Success(mediaPlaylist("s", 1), slow),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 1_000_000, bytesRead = 100),
            ),
            playlistDelays = mapOf(fast to 100L, slow to 1_000L),
        )
        val runner = LineSpeedTestRunner(client)
        val completionOrder = mutableListOf<Int>()

        runner.run(listOf(slow, fast)) { index, state ->
            if (state is LineSpeedState.Success) completionOrder += index
        }

        assertEquals(listOf(1, 0), completionOrder)
    }

    @Test
    fun cancellationStopsInFlightProbes() = runTest {
        val playlistUrl = "https://cdn.example/cancel.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("c", 1), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 1_000_000, bytesRead = 100),
            ),
            probeDelays = mapOf("https://cdn.example/seg0.ts" to 10_000),
        )
        val runner = LineSpeedTestRunner(client)
        val events = mutableListOf<Pair<Int, LineSpeedState>>()
        var cancelled = false

        val job = launch {
            try {
                runner.run(listOf(playlistUrl)) { index, state -> events += index to state }
            } catch (cause: CancellationException) {
                cancelled = true
                throw cause
            }
        }
        advanceTimeBy(100)
        runCurrent()
        assertEquals(
            listOf(
                0 to LineSpeedState.Testing(SpeedTestPhase.Preflight),
                0 to LineSpeedState.Testing(SpeedTestPhase.Sampling),
            ),
            events,
        )

        job.cancel()
        job.join()

        assertTrue(cancelled)
        assertEquals(2, events.size)
        assertFalse(events.any { it.second is LineSpeedState.Success })
    }

    @Test
    fun failedLineNeverSendsMiddleProbeEvenWithMultipleLines() = runTest {
        val good = "https://good.example/g.m3u8"
        val bad = "https://bad.example/b.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                good to PlaylistFetchResult.Success(mediaPlaylist("g", 2), good),
                bad to PlaylistFetchResult.Success(mediaPlaylist("b", 2), bad),
            ),
            probes = mapOf(
                "https://good.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 200, throughputBps = 2_000_000, bytesRead = 524_288),
                "https://good.example/seg1.ts" to
                    SegmentProbeResult.Success(ttfbMs = 200, throughputBps = 2_000_000, bytesRead = 524_288),
                // bad 的 seg0 未脚本化 → 默认 Unreachable
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(good, bad))

        assertTrue(result[0] is LineSpeedState.Success)
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[1])
        // bad 的首片失败后不得再请求其中段
        assertTrue(client.probeRequests.none { it.first.startsWith("https://bad.example/seg1") })
        assertEquals(1, client.probeRequests.count { it.first == "https://bad.example/seg0.ts" })
    }
}

/** 脚本化假 [SpeedProbeClient]：按 URL 查表返回结果，可配置延迟并记录并发与请求。 */
private class FakeSpeedProbeClient(
    private val playlists: Map<String, PlaylistFetchResult> = emptyMap(),
    private val probes: Map<String, SegmentProbeResult> = emptyMap(),
    private val playlistDelays: Map<String, Long> = emptyMap(),
    private val probeDelays: Map<String, Long> = emptyMap(),
) : SpeedProbeClient {
    val playlistRequests = mutableListOf<String>()
    val probeRequests = mutableListOf<Pair<String, ByteRange>>()
    var maxInFlightPlaylists = 0
        private set
    var maxInFlightProbes = 0
        private set
    private var inFlightPlaylists = 0
    private var inFlightProbes = 0

    override suspend fun fetchPlaylist(url: String): PlaylistFetchResult {
        playlistRequests += url
        inFlightPlaylists++
        maxInFlightPlaylists = maxOf(maxInFlightPlaylists, inFlightPlaylists)
        try {
            playlistDelays[url]?.let { delay(it) }
            return playlists[url] ?: PlaylistFetchResult.Unreachable
        } finally {
            inFlightPlaylists--
        }
    }

    override suspend fun probeSegment(url: String, range: ByteRange): SegmentProbeResult {
        probeRequests += url to range
        inFlightProbes++
        maxInFlightProbes = maxOf(maxInFlightProbes, inFlightProbes)
        try {
            probeDelays[url]?.let { delay(it) }
            return probes[url] ?: SegmentProbeResult.Unreachable
        } finally {
            inFlightProbes--
        }
    }
}
