package com.github.shirorikka.takanashi.data.speed

import kotlinx.coroutines.CancellationException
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
    fun sharePageUrlIsUnsupportedWithoutRequestsAndDirectMediaUsesSingleRangeProbe() = runTest {
        val directUrl = "https://cdn.example/video.MP4?token=1"
        val client = FakeSpeedProbeClient(
            probes = mapOf(
                directUrl to SegmentProbeResult.Success(ttfbMs = 250, throughputBps = 3_000_000, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)
        val events = mutableListOf<Pair<Int, LineSpeedState>>()

        val result = runner.run(
            urls = listOf(
                "https://x.example/share/abc",
                directUrl,
                "https://cdn.example/live.m3u8",
            ),
        ) { index, state -> events += index to state }

        assertEquals(LineSpeedState.Unsupported, result[0])
        val direct = result[1] as LineSpeedState.Success
        assertEquals(250, direct.startupMs)
        assertEquals(3_000_000, direct.throughputBps)
        assertNull(direct.bandwidthBps)
        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[2])
        assertTrue(client.playlistRequests.none { it.contains("/share/") || it.contains(".MP4") })
        assertEquals(listOf("https://cdn.example/live.m3u8"), client.playlistRequests)
        // 直链不走播放列表预检，只发一次 Range 512KB 采样
        assertEquals(listOf(directUrl to ByteRange(0, 512L * 1024L)), client.probeRequests)
        // HLS 线路先收到预检测试中，再收到终态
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
        val masterVariant = "https://cdn.example/master-low.m3u8"
        val unreachable = "https://cdn.example/404.m3u8"
        val timeout = "https://cdn.example/timeout.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                nonHls to PlaylistFetchResult.Success("<html>not hls</html>", nonHls),
                empty to PlaylistFetchResult.Success("#EXTM3U\n#EXT-X-VERSION:3\n", empty),
                master to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nmaster-low.m3u8\n",
                    master,
                ),
                masterVariant to PlaylistFetchResult.Success("<html>variant not hls</html>", masterVariant),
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
    fun masterPlaylistPicksHighestBandwidthVariantAndRecordsBandwidthResolution() = runTest {
        val masterUrl = "https://cdn.example/master.m3u8"
        val lowUrl = "https://cdn.example/low/index.m3u8"
        val highUrl = "https://cdn.example/high/index.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                masterUrl to PlaylistFetchResult.Success(
                    "#EXTM3U\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n" +
                        "low/index.m3u8\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720\n" +
                        "high/index.m3u8\n",
                    masterUrl,
                ),
                highUrl to PlaylistFetchResult.Success(mediaPlaylist("h", 2), highUrl),
            ),
            probes = mapOf(
                "https://cdn.example/high/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 300, throughputBps = 200_000, bytesRead = 524_288),
                "https://cdn.example/high/seg1.ts" to
                    SegmentProbeResult.Success(ttfbMs = 300, throughputBps = 200_000, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(masterUrl))

        // 吞吐 200KB/s × 8 = 1.6MB/s < BANDWIDTH 2MB/s → 吞吐分封顶 8，启动分 40，总分 48
        assertEquals(
            LineSpeedState.Success(
                startupMs = 300,
                throughputBps = 200_000,
                score = 48,
                resolution = "1280x720",
                bandwidthBps = 2_000_000,
            ),
            result[0],
        )
        assertEquals(listOf(masterUrl, highUrl), client.playlistRequests)
        assertEquals(
            listOf("https://cdn.example/high/seg0.ts", "https://cdn.example/high/seg1.ts"),
            client.probeRequests.map { it.first },
        )
    }

    @Test
    fun masterVariantWithoutBandwidthFallsBackToFirstValidAndOmitsVariantMetadata() = runTest {
        val masterUrl = "https://cdn.example/master.m3u8"
        val firstUrl = "https://cdn.example/first.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                masterUrl to PlaylistFetchResult.Success(
                    "#EXTM3U\n" +
                        "#EXT-X-STREAM-INF:RESOLUTION=640x360\n" +
                        "first.m3u8\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=not-a-number,RESOLUTION=1280x720\n" +
                        "second.m3u8\n",
                    masterUrl,
                ),
                firstUrl to PlaylistFetchResult.Success(mediaPlaylist("f", 1), firstUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 300, throughputBps = 2 * 1024 * 1024, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(masterUrl))

        assertEquals(
            LineSpeedState.Success(
                startupMs = 300,
                throughputBps = 2L * 1024 * 1024,
                score = 100,
                resolution = null,
                bandwidthBps = null,
            ),
            result[0],
        )
        // 全部变体缺可解析 BANDWIDTH → 选第一个有效变体，且不再请求第二个变体
        assertEquals(listOf(masterUrl, firstUrl), client.playlistRequests)
    }

    @Test
    fun masterWithNoValidVariantsIsUnsupportedWithoutSecondRequest() = runTest {
        val masterUrl = "https://cdn.example/empty-master.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                masterUrl to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\n#EXT-X-STREAM-INF:BANDWIDTH=900000\n",
                    masterUrl,
                ),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(masterUrl))

        assertEquals(LineSpeedState.Unsupported, result[0])
        assertEquals(listOf(masterUrl), client.playlistRequests)
        assertTrue(client.probeRequests.isEmpty())
    }

    @Test
    fun masterVariantThatIsStillMasterOrNotMediaIsUnsupported() = runTest {
        val masterA = "https://cdn.example/a/master.m3u8"
        val variantA = "https://cdn.example/a/variant.m3u8"
        val masterB = "https://cdn.example/b/master.m3u8"
        val variantB = "https://cdn.example/b/variant.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                masterA to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nvariant.m3u8\n",
                    masterA,
                ),
                variantA to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\nnested.m3u8\n",
                    variantA,
                ),
                masterB to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nvariant.m3u8\n",
                    masterB,
                ),
                variantB to PlaylistFetchResult.Success("<html>nope</html>", variantB),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(masterA, masterB))

        assertEquals(LineSpeedState.Unsupported, result[0])
        assertEquals(LineSpeedState.Unsupported, result[1])
        assertTrue(client.probeRequests.isEmpty())
    }

    @Test
    fun masterTwoHopsShareFiveSecondPreflightBudget() = runTest {
        val masterUrl = "https://cdn.example/master.m3u8"
        val variantUrl = "https://cdn.example/high.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                masterUrl to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nhigh.m3u8\n",
                    masterUrl,
                ),
                variantUrl to PlaylistFetchResult.Success(mediaPlaylist("h", 1), variantUrl),
            ),
            playlistDelays = mapOf(masterUrl to 3_000L, variantUrl to 3_000L),
        )
        val runner = LineSpeedTestRunner(client)

        val startedAt = testScheduler.currentTime
        val result = runner.run(listOf(masterUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Timeout), result[0])
        assertEquals(5_000, testScheduler.currentTime - startedAt)
        // 第二跳已在预算内发起，但合计超过 5s 被超时截断
        assertEquals(listOf(masterUrl, variantUrl), client.playlistRequests)
    }

    @Test
    fun masterTwoHopsWithinBudgetSucceeds() = runTest {
        val masterUrl = "https://cdn.example/master.m3u8"
        val variantUrl = "https://cdn.example/high.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                masterUrl to PlaylistFetchResult.Success(
                    "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nhigh.m3u8\n",
                    masterUrl,
                ),
                variantUrl to PlaylistFetchResult.Success(mediaPlaylist("h", 1), variantUrl),
            ),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 200, throughputBps = 1_048_576, bytesRead = 524_288),
            ),
            playlistDelays = mapOf(masterUrl to 2_500L, variantUrl to 2_000L),
        )
        val runner = LineSpeedTestRunner(client)

        val startedAt = testScheduler.currentTime
        val result = runner.run(listOf(masterUrl))

        // 4.5s 预检在 5s 预算内完成；BANDWIDTH 800000 不触发护栏（1MB/s × 8 ≥ 800KB/s）
        assertEquals(
            LineSpeedState.Success(
                startupMs = 200,
                throughputBps = 1_048_576,
                score = 90,
                resolution = null,
                bandwidthBps = 800_000,
            ),
            result[0],
        )
        assertEquals(4_500, testScheduler.currentTime - startedAt)
    }

    @Test
    fun byterangeProbeRangesUseSegmentStartAndCappedLength() = runTest {
        val playlistUrl = "https://cdn.example/range.m3u8"
        val playlist = "#EXTM3U\n#EXT-X-VERSION:4\n" +
            "#EXTINF:4,\n#EXT-X-BYTERANGE:600000@500\nseg.ts\n" +
            "#EXTINF:4,\n#EXT-X-BYTERANGE:1000\nseg.ts\n" +
            "#EXT-X-ENDLIST\n"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(playlistUrl to PlaylistFetchResult.Success(playlist, playlistUrl)),
            probes = mapOf(
                "https://cdn.example/seg.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 1_000_000, bytesRead = 100),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertTrue(result[0] is LineSpeedState.Success)
        // 首片：显式 @500，长度 min(512KB, 600000) = 524288
        // 中段片（index 1）：省略 @offset → 上一片结束 500 + 600000 = 600500，长度 1000
        assertEquals(
            listOf(
                "https://cdn.example/seg.ts" to ByteRange(500, 500 + 524_288),
                "https://cdn.example/seg.ts" to ByteRange(600_500, 601_500),
            ),
            client.probeRequests,
        )
    }

    @Test
    fun livePlaylistWithoutEndlistProbesSnapshotWithoutRefetching() = runTest {
        val playlistUrl = "https://cdn.example/live.m3u8"
        val livePlaylist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n" +
            "#EXTINF:4.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(playlistUrl to PlaylistFetchResult.Success(livePlaylist, playlistUrl)),
            probes = mapOf(
                "https://cdn.example/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 250, throughputBps = 1_000_000, bytesRead = 100),
                "https://cdn.example/seg1.ts" to
                    SegmentProbeResult.Success(ttfbMs = 150, throughputBps = 1_048_576, bytesRead = 100),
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
        // 直播列表按当前快照测速，不刷新列表
        assertEquals(listOf(playlistUrl), client.playlistRequests)
        assertEquals(
            listOf("https://cdn.example/seg0.ts", "https://cdn.example/seg1.ts"),
            client.probeRequests.map { it.first },
        )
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

    @Test
    fun hostOnlyUrlWithDirectLinkSuffixIsProbedNormally() = runTest {
        val playlistUrl = "https://cdn.mp4"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("h", 1), playlistUrl),
            ),
            probes = mapOf(
                "https://cdn.mp4/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 100, throughputBps = 1_000_000, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertTrue(result[0] is LineSpeedState.Success)
        assertEquals(listOf(playlistUrl), client.playlistRequests)
    }

    @Test
    fun fetchPlaylistExceptionIsNormalizedToUnreachableAndRoundCompletes() = runTest {
        val playlistUrl = "https://cdn.example/playlist-throw.m3u8"
        val client = FakeSpeedProbeClient(
            playlistFailures = mapOf(playlistUrl to IllegalStateException("playlist exploded")),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[0])
        assertTrue(client.probeRequests.isEmpty())
    }

    @Test
    fun probeSegmentExceptionIsNormalizedToUnreachableAndRoundCompletes() = runTest {
        val playlistUrl = "https://cdn.example/throw.m3u8"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(
                playlistUrl to PlaylistFetchResult.Success(mediaPlaylist("t", 2), playlistUrl),
            ),
            probeFailures = mapOf("https://cdn.example/seg0.ts" to IllegalStateException("probe exploded")),
        )
        val runner = LineSpeedTestRunner(client)
        val events = mutableListOf<Pair<Int, LineSpeedState>>()

        val result = runner.run(listOf(playlistUrl)) { index, state -> events += index to state }

        assertEquals(LineSpeedState.Failed(SpeedTestFailure.Unreachable), result[0])
        assertEquals(
            listOf(
                0 to LineSpeedState.Testing(SpeedTestPhase.Preflight),
                0 to LineSpeedState.Testing(SpeedTestPhase.Sampling),
                0 to LineSpeedState.Failed(SpeedTestFailure.Unreachable),
            ),
            events,
        )
        // 首片异常同样不再请求中段
        assertEquals(listOf("https://cdn.example/seg0.ts"), client.probeRequests.map { it.first })
    }

    @Test
    fun encryptedPlaylistProbesOnlyCiphertextSegmentsWithoutRequestingKey() = runTest {
        val playlistUrl = "https://cdn.example/enc/index.m3u8"
        val keyUrl = "https://keys.example/aes.key"
        val playlist = "#EXTM3U\n" +
            "#EXT-X-VERSION:3\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"$keyUrl\"\n" +
            "#EXTINF:4.0,\n" +
            "seg0.ts\n" +
            "#EXTINF:4.0,\n" +
            "seg1.ts\n" +
            "#EXT-X-ENDLIST\n"
        val client = FakeSpeedProbeClient(
            playlists = mapOf(playlistUrl to PlaylistFetchResult.Success(playlist, playlistUrl)),
            probes = mapOf(
                "https://cdn.example/enc/seg0.ts" to
                    SegmentProbeResult.Success(ttfbMs = 200, throughputBps = 2_000_000, bytesRead = 524_288),
                "https://cdn.example/enc/seg1.ts" to
                    SegmentProbeResult.Success(ttfbMs = 200, throughputBps = 2_000_000, bytesRead = 524_288),
            ),
        )
        val runner = LineSpeedTestRunner(client)

        val result = runner.run(listOf(playlistUrl))

        assertTrue(result[0] is LineSpeedState.Success)
        assertEquals(listOf(playlistUrl), client.playlistRequests)
        assertEquals(
            listOf("https://cdn.example/enc/seg0.ts", "https://cdn.example/enc/seg1.ts"),
            client.probeRequests.map { it.first },
        )
        assertTrue(
            client.playlistRequests.none { it == keyUrl } &&
                client.probeRequests.none { it.first == keyUrl },
        )
    }
}
