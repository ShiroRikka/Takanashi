package com.github.shirorikka.takanashi.data.speed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [LineSpeedTest] 纯函数测试：地址分类、m3u8 解析、评分、最快线路选择、
 * 徽标格式化与工具条状态派生。
 */
class LineSpeedTestTest {

    private val baseUrl = "https://cdn.example/path/index.m3u8"

    // ---- 地址分类 ----

    @Test
    fun sharePageUrlsAreClassifiedAsShare() {
        assertTrue(isSharePageLineUrl("https://x.example/share/abc"))
        assertTrue(isSharePageLineUrl("https://x.example/SHARE/abc?x=1"))
        assertTrue(isSharePageLineUrl("https://x.example/share/abc#frag"))
        assertFalse(isSharePageLineUrl("https://x.example/play/abc/index.m3u8"))
        assertFalse(isSharePageLineUrl("https://cdn.example/video/file.mp4"))
    }

    @Test
    fun directLinkExtensionsAreDirectMediaIgnoringCaseAndQuery() {
        listOf(".mp4", ".flv", ".mkv", ".webm", ".avi", ".mov", ".m4v").forEach { extension ->
            assertTrue(
                "expected $extension to be direct media",
                isDirectMediaUrl("https://cdn.example/video/file${extension.uppercase()}?token=1"),
            )
        }
        assertTrue(isDirectMediaUrl("https://cdn.example/a/video.mp4"))
        assertTrue(isDirectMediaUrl("https://cdn.example/a/video.MP4?x=1#frag"))
        assertFalse(isDirectMediaUrl("https://cdn.example/video/file.m3u8?token=.mp4"))
        assertFalse(isDirectMediaUrl("https://cdn.example/video.mp4/index.m3u8"))
        // 仅主机名以扩展名结尾不算直链，走 HLS 预检
        assertFalse(isDirectMediaUrl("https://cdn.mp4"))
        assertFalse(isDirectMediaUrl("https://cdn.mp4?x=1"))
        assertFalse(isDirectMediaUrl("https://cdn.example/play/abc"))
        // /share/ 播放页不是直链媒体（归无法播放线路）
        assertFalse(isDirectMediaUrl("https://cdn.example/share/video.mp4"))
    }

    @Test
    fun playPageUrlsAreNotClassifiedAsDirectLinksOrShare() {
        assertFalse(isDirectMediaUrl("https://cdn.example/play/abc"))
        assertFalse(isSharePageLineUrl("https://cdn.example/play/abc"))
    }

    // ---- m3u8 解析 ----

    @Test
    fun parsesMediaPlaylistSegmentsResolvedAgainstFinalUrl() {
        val text = "\uFEFF#EXTM3U\n" +
            "#EXT-X-VERSION:3\n" +
            "#EXTINF:4.0,\n" +
            "seg0.ts\n" +
            "#EXTINF:4.0,\n" +
            "sub/seg1.ts?x=1\n" +
            "#EXT-X-ENDLIST\n"

        val parsed = parsePlaylist(text, baseUrl)

        assertTrue(parsed is ParsedPlaylist.Media)
        val segments = (parsed as ParsedPlaylist.Media).segments
        assertEquals(
            listOf("https://cdn.example/path/seg0.ts", "https://cdn.example/path/sub/seg1.ts?x=1"),
            segments.map { it.url },
        )
        assertEquals(listOf(0L, 0L), segments.map { it.start })
    }

    @Test
    fun nonHlsTextIsNotHls() {
        assertEquals(ParsedPlaylist.NotHls, parsePlaylist("<html>nope</html>", baseUrl))
        assertEquals(ParsedPlaylist.NotHls, parsePlaylist("  \uFEFF \n", baseUrl))
    }

    @Test
    fun mediaPlaylistWithoutSegmentsParsesAsEmptyMedia() {
        val parsed = parsePlaylist("#EXTM3U\n#EXT-X-VERSION:3\n", baseUrl)

        assertEquals(emptyList<MediaSegment>(), (parsed as ParsedPlaylist.Media).segments)
    }

    @Test
    fun masterPlaylistParsesVariantsWithBandwidthAndResolutionAgainstFinalUrl() {
        val text = "#EXTM3U\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360\n" +
            "low/index.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720,CODECS=\"avc1.4d401f,mp4a.40.2\"\n" +
            "https://other.example/high.m3u8?token=1\n"

        val parsed = parsePlaylist(text, baseUrl)

        assertEquals(
            ParsedPlaylist.Master(
                variants = listOf(
                    MasterVariant(
                        url = "https://cdn.example/path/low/index.m3u8",
                        bandwidthBps = 800_000,
                        resolution = "640x360",
                    ),
                    MasterVariant(
                        url = "https://other.example/high.m3u8?token=1",
                        bandwidthBps = 2_000_000,
                        resolution = "1280x720",
                    ),
                ),
            ),
            parsed,
        )
    }

    @Test
    fun masterPlaylistKeepsVariantsWithoutBandwidthAndOmitsResolutionWhenBandwidthMissing() {
        val text = "#EXTM3U\n" +
            "#EXT-X-STREAM-INF:RESOLUTION=640x360\n" +
            "first.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=not-a-number\n" +
            "second.m3u8\n"

        val parsed = parsePlaylist(text, baseUrl) as ParsedPlaylist.Master

        assertEquals(
            // 缺 BANDWIDTH 的变体不记录 RESOLUTION
            listOf(
                MasterVariant(url = "https://cdn.example/path/first.m3u8"),
                MasterVariant(url = "https://cdn.example/path/second.m3u8"),
            ),
            parsed.variants,
        )
    }

    @Test
    fun masterPlaylistIgnoresStreamInfWithoutFollowingUri() {
        val text = "#EXTM3U\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=9000000\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=800000\n" +
            "low.m3u8\n" +
            "#EXT-X-STREAM-INF:BANDWIDTH=7000000\n"

        val parsed = parsePlaylist(text, baseUrl) as ParsedPlaylist.Master

        assertEquals(
            listOf(MasterVariant(url = "https://cdn.example/path/low.m3u8", bandwidthBps = 800_000)),
            parsed.variants,
        )
    }

    @Test
    fun selectMasterVariantPicksHighestBandwidthAndFallsBackToFirstValid() {
        val high = MasterVariant("https://cdn.example/high.m3u8", bandwidthBps = 2_000_000, resolution = "1280x720")
        val low = MasterVariant("https://cdn.example/low.m3u8", bandwidthBps = 800_000)
        val noBandwidth = MasterVariant("https://cdn.example/unknown.m3u8")

        assertEquals(high, selectMasterVariant(ParsedPlaylist.Master(listOf(low, high))))
        assertEquals(high, selectMasterVariant(ParsedPlaylist.Master(listOf(high, low))))
        // 并列取先出现者
        assertEquals(
            low,
            selectMasterVariant(ParsedPlaylist.Master(listOf(low, low.copy(url = "https://cdn.example/tie.m3u8")))),
        )
        // 部分变体缺 BANDWIDTH：仍在有 BANDWIDTH 的变体中取最大
        assertEquals(high, selectMasterVariant(ParsedPlaylist.Master(listOf(noBandwidth, low, high))))
        // 全部缺 BANDWIDTH → 取第一个有效变体
        assertEquals(noBandwidth, selectMasterVariant(ParsedPlaylist.Master(listOf(noBandwidth, low.copy(bandwidthBps = null)))))
        assertEquals(noBandwidth, selectMasterVariant(ParsedPlaylist.Master(listOf(noBandwidth, noBandwidth.copy(url = "https://cdn.example/b.m3u8")))))
        assertNull(selectMasterVariant(ParsedPlaylist.Master(emptyList())))
    }

    @Test
    fun byterangeExplicitOffsetUsesOffsetDirectly() {
        val text = "#EXTM3U\n#EXTINF:4,\n#EXT-X-BYTERANGE:1000@2000\nseg.ts\n"

        val segments = mediaSegments(text)

        assertEquals(listOf(MediaSegment("https://cdn.example/path/seg.ts", start = 2000, length = 1000)), segments)
    }

    @Test
    fun byterangeOmittedOffsetAccumulatesPreviousSegmentEnd() {
        val text = "#EXTM3U\n" +
            "#EXTINF:4,\n#EXT-X-BYTERANGE:1000@0\nseg.ts\n" +
            "#EXTINF:4,\n#EXT-X-BYTERANGE:1000\nseg.ts\n" +
            "#EXTINF:4,\n#EXT-X-BYTERANGE:500\nseg.ts\n"

        val segments = mediaSegments(text)

        assertEquals(
            listOf(
                MediaSegment("https://cdn.example/path/seg.ts", start = 0, length = 1000),
                MediaSegment("https://cdn.example/path/seg.ts", start = 1000, length = 1000),
                MediaSegment("https://cdn.example/path/seg.ts", start = 2000, length = 500),
            ),
            segments,
        )
    }

    @Test
    fun byterangeOmittedOffsetOnFirstSegmentStartsAtZero() {
        val text = "#EXTM3U\n#EXTINF:4,\n#EXT-X-BYTERANGE:1000\nseg.ts\n"

        assertEquals(
            listOf(MediaSegment("https://cdn.example/path/seg.ts", start = 0, length = 1000)),
            mediaSegments(text),
        )
    }

    @Test
    fun byterangeAppliesAcrossInterleavedTagsAndExplicitOffsetResetsChain() {
        val text = "#EXTM3U\n" +
            "#EXT-X-BYTERANGE:1000@4000\n" +
            "#EXTINF:4,\n" +
            "seg.ts\n" +
            "#EXTINF:4,\n" +
            "#EXT-X-BYTERANGE:500\n" +
            "seg.ts\n"

        assertEquals(
            listOf(
                MediaSegment("https://cdn.example/path/seg.ts", start = 4000, length = 1000),
                MediaSegment("https://cdn.example/path/seg.ts", start = 5000, length = 500),
            ),
            mediaSegments(text),
        )
    }

    @Test
    fun segmentsWithoutByterangeStartAtZeroWithUnknownLength() {
        val text = "#EXTM3U\n#EXTINF:4,\nseg0.ts\n#EXTINF:4,\nseg1.ts\n"

        assertEquals(
            listOf(
                MediaSegment("https://cdn.example/path/seg0.ts", start = 0, length = null),
                MediaSegment("https://cdn.example/path/seg1.ts", start = 0, length = null),
            ),
            mediaSegments(text),
        )
    }

    @Test
    fun encryptedPlaylistParsesOnlySegmentsAndIgnoresKeyUri() {
        val text = "#EXTM3U\n" +
            "#EXT-X-VERSION:3\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.example/key.bin\"\n" +
            "#EXTINF:4.0,\nseg0.ts\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://keys.example/key2.bin\"\n" +
            "#EXTINF:4.0,\nseg1.ts\n" +
            "#EXT-X-ENDLIST\n"

        val segments = mediaSegments(text)

        assertEquals(
            listOf("https://cdn.example/path/seg0.ts", "https://cdn.example/path/seg1.ts"),
            segments.map { it.url },
        )
    }

    @Test
    fun livePlaylistWithoutEndlistParsesCurrentSnapshotSegments() {
        val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n" +
            "#EXTINF:4.0,\nseg0.ts\n#EXTINF:4.0,\nseg1.ts\n"

        val segments = mediaSegments(text)

        assertEquals(
            listOf("https://cdn.example/path/seg0.ts", "https://cdn.example/path/seg1.ts"),
            segments.map { it.url },
        )
    }

    private fun mediaSegments(text: String): List<MediaSegment> =
        (parsePlaylist(text, baseUrl) as ParsedPlaylist.Media).segments

    // ---- 徽标格式化 ----

    @Test
    fun formatsSpeedBadgeWithIntegerMsAndThroughputUnits() {
        assertEquals("320ms · 1.2MB/s", formatSpeedBadge(320, 1_258_291))
        assertEquals("1000ms · 1.0MB/s", formatSpeedBadge(1000, 1_048_576))
        assertEquals("85ms · 512KB/s", formatSpeedBadge(85, 524_288))
        assertEquals("85ms · 100KB/s", formatSpeedBadge(85, 102_400))
        assertEquals("85ms · 488KB/s", formatSpeedBadge(85, 500_000))
    }

    // ---- 评分 ----

    @Test
    fun throughputScoreUsesSpecTiersWithBoundariesInHigherTier() {
        assertEquals(60, throughputScore(2 * 1024 * 1024))
        assertEquals(50, throughputScore(1024 * 1024))
        assertEquals(40, throughputScore(512 * 1024))
        assertEquals(28, throughputScore(300 * 1024))
        assertEquals(16, throughputScore(200 * 1024))
        assertEquals(8, throughputScore(100 * 1024))
        assertEquals(0, throughputScore(100 * 1024 - 1))
    }

    @Test
    fun startupScoreUsesSpecTiersWithBoundaries() {
        assertEquals(40, startupScore(300))
        assertEquals(32, startupScore(301))
        assertEquals(32, startupScore(600))
        assertEquals(24, startupScore(601))
        assertEquals(24, startupScore(1000))
        assertEquals(14, startupScore(1001))
        assertEquals(14, startupScore(2000))
        assertEquals(6, startupScore(2001))
        assertEquals(6, startupScore(3000))
        assertEquals(2, startupScore(3001))
    }

    @Test
    fun lineSpeedScoreSumsTiersAndAppliesBandwidthGuardrail() {
        assertEquals(100, lineSpeedScore(300, 2 * 1024 * 1024))
        assertEquals(74, lineSpeedScore(1000, 1024 * 1024))
        assertEquals(2, lineSpeedScore(3001, 50_000))
        // 吞吐 × 8 < BANDWIDTH 时吞吐分封顶 8 分
        assertEquals(48, lineSpeedScore(300, 2 * 1024 * 1024, bandwidthBps = 100_000_000))
        // 恰好等于 BANDWIDTH 不触发封顶
        assertEquals(90, lineSpeedScore(300, 1024 * 1024, bandwidthBps = 8L * 1024 * 1024))
        assertEquals(100, lineSpeedScore(300, 2 * 1024 * 1024, bandwidthBps = null))
    }

    // ---- 最快 URL ----

    @Test
    fun fastestLineUrlRequiresAtLeastTwoSuccesses() {
        val results = mapOf(
            "u0" to successState(score = 80),
            "u1" to LineSpeedState.Failed(SpeedTestFailure.Timeout),
            "u2" to LineSpeedState.Unsupported,
        )

        assertNull(fastestLineUrl(results))
        assertNull(fastestLineUrl(emptyMap()))
    }

    @Test
    fun fastestLineUrlPicksHighestScoreThenThroughputThenStartupThenUrl() {
        val results = mapOf(
            "u0" to successState(score = 70, throughput = 1_000, startup = 500),
            "u1" to successState(score = 90, throughput = 2_000, startup = 400),
            "u2" to successState(score = 90, throughput = 3_000, startup = 400),
            "u3" to successState(score = 90, throughput = 3_000, startup = 300),
            "u4" to successState(score = 90, throughput = 3_000, startup = 300),
        )

        assertEquals("u3", fastestLineUrl(results))
    }

    @Test
    fun fastestLineUrlTieBreakTable() {
        data class Case(
            val name: String,
            val results: Map<String, LineSpeedState>,
            val expected: String?,
        )

        val cases = listOf(
            Case(
                name = "highest score wins regardless of throughput and startup",
                results = mapOf(
                    "a" to successState(score = 80, throughput = 5_000_000, startup = 100),
                    "b" to successState(score = 90, throughput = 500_000, startup = 900),
                ),
                expected = "b",
            ),
            Case(
                name = "equal score -> higher throughput wins",
                results = mapOf(
                    "a" to successState(score = 90, throughput = 2_000_000, startup = 300),
                    "b" to successState(score = 90, throughput = 3_000_000, startup = 800),
                ),
                expected = "b",
            ),
            Case(
                name = "equal score and throughput -> shorter startup wins",
                results = mapOf(
                    "a" to successState(score = 90, throughput = 3_000_000, startup = 500),
                    "b" to successState(score = 90, throughput = 3_000_000, startup = 200),
                ),
                expected = "b",
            ),
            Case(
                name = "all equal -> lexicographically smaller URL even when map order is reversed",
                results = linkedMapOf(
                    "u4" to successState(score = 90, throughput = 3_000_000, startup = 300),
                    "u2" to successState(score = 90, throughput = 3_000_000, startup = 300),
                ),
                expected = "u2",
            ),
            Case(
                name = "failed and unsupported do not participate in selection",
                results = mapOf(
                    "a" to successState(score = 70),
                    "b" to LineSpeedState.Failed(SpeedTestFailure.Timeout),
                    "c" to LineSpeedState.Unsupported,
                    "d" to successState(score = 85),
                ),
                expected = "d",
            ),
            Case(
                name = "zero successes -> null",
                results = mapOf(
                    "a" to LineSpeedState.Failed(SpeedTestFailure.Unreachable),
                    "b" to LineSpeedState.Unsupported,
                ),
                expected = null,
            ),
            Case(
                name = "one success -> null",
                results = mapOf(
                    "a" to successState(score = 100),
                    "b" to LineSpeedState.Failed(SpeedTestFailure.Timeout),
                ),
                expected = null,
            ),
        )

        cases.forEach { case ->
            assertEquals(case.name, case.expected, fastestLineUrl(case.results))
        }
    }

    // ---- 工具条状态派生（按 resolve 后唯一 URL） ----

    @Test
    fun toolbarStateShowsStartWhenNoResults() {
        val state = speedTestToolbarState(
            targetUrls = listOf("u0", "u1"),
            results = mapOf("u0" to LineSpeedState.Idle),
            testing = false,
            canceled = false,
        )

        assertEquals(SpeedTestMainButton.Start, state.mainButton)
        assertEquals(0, state.completed)
        assertEquals(2, state.total)
        assertNull(state.fastestUrl)
    }

    @Test
    fun toolbarStateShowsProgressAndCompletedWhileTesting() {
        val results = mapOf(
            "u0" to successState(score = 80),
            "u1" to LineSpeedState.Testing(SpeedTestPhase.Sampling),
            "u2" to LineSpeedState.Testing(SpeedTestPhase.Preflight),
        )

        val state = speedTestToolbarState(
            targetUrls = listOf("u0", "u1", "u2", "u0"),
            results = results,
            testing = true,
            canceled = false,
        )

        assertEquals(SpeedTestMainButton.Testing(completed = 1, total = 3), state.mainButton)
        assertNull(state.fastestUrl)
    }

    @Test
    fun toolbarStateShowsRetestWhenAnyResultAndNotTesting() {
        val results = mapOf("u0" to LineSpeedState.Failed(SpeedTestFailure.Timeout))

        val state = speedTestToolbarState(
            targetUrls = listOf("u0", "u1"),
            results = results,
            testing = false,
            canceled = false,
        )

        assertEquals(SpeedTestMainButton.Retest, state.mainButton)
        assertNull(state.fastestUrl)
    }

    @Test
    fun toolbarStateShowsFastestOnlyWhenRoundFinishedWithTwoSuccesses() {
        val results = mapOf("u0" to successState(score = 80), "u1" to successState(score = 90))
        val urls = listOf("u0", "u1")

        assertNull(speedTestToolbarState(urls, results, testing = true, canceled = false).fastestUrl)
        assertNull(speedTestToolbarState(urls, results, testing = false, canceled = true).fastestUrl)
        assertEquals("u1", speedTestToolbarState(urls, results, testing = false, canceled = false).fastestUrl)
    }

    @Test
    fun toolbarStateFastestTableByTargetUrls() {
        data class Case(
            val name: String,
            val targetUrls: List<String>,
            val results: Map<String, LineSpeedState>,
            val testing: Boolean,
            val canceled: Boolean,
            val expectedFastest: String?,
        )

        val twoSuccesses = mapOf("u0" to successState(score = 80), "u1" to successState(score = 90))
        val cases = listOf(
            Case(
                name = "two successes and round finished -> fastest URL shown",
                targetUrls = listOf("u0", "u1"),
                results = twoSuccesses,
                testing = false,
                canceled = false,
                expectedFastest = "u1",
            ),
            Case(
                name = "testing round -> no fastest",
                targetUrls = listOf("u0", "u1"),
                results = twoSuccesses,
                testing = true,
                canceled = false,
                expectedFastest = null,
            ),
            Case(
                name = "canceled round -> no fastest",
                targetUrls = listOf("u0", "u1"),
                results = twoSuccesses,
                testing = false,
                canceled = true,
                expectedFastest = null,
            ),
            Case(
                name = "one success -> no fastest",
                targetUrls = listOf("u0", "u1"),
                results = mapOf(
                    "u0" to successState(score = 80),
                    "u1" to LineSpeedState.Failed(SpeedTestFailure.Timeout),
                ),
                testing = false,
                canceled = false,
                expectedFastest = null,
            ),
            Case(
                name = "zero successes -> no fastest",
                targetUrls = listOf("u0", "u1"),
                results = mapOf(
                    "u0" to LineSpeedState.Unsupported,
                    "u1" to LineSpeedState.Failed(SpeedTestFailure.Unreachable),
                ),
                testing = false,
                canceled = false,
                expectedFastest = null,
            ),
            Case(
                name = "round not all terminal -> no fastest",
                targetUrls = listOf("u0", "u1", "u2"),
                results = mapOf(
                    "u0" to successState(score = 80),
                    "u1" to successState(score = 90),
                    "u2" to LineSpeedState.Idle,
                ),
                testing = false,
                canceled = false,
                expectedFastest = null,
            ),
            Case(
                name = "stale results outside target URLs are ignored",
                targetUrls = listOf("u0", "u1"),
                results = mapOf(
                    "u0" to successState(score = 80),
                    "u1" to successState(score = 90),
                    "old" to successState(score = 100),
                ),
                testing = false,
                canceled = false,
                expectedFastest = "u1",
            ),
            Case(
                name = "duplicate target URLs count once",
                targetUrls = listOf("u0", "u1", "u0", "u1"),
                results = twoSuccesses,
                testing = false,
                canceled = false,
                expectedFastest = "u1",
            ),
        )

        cases.forEach { case ->
            val state = speedTestToolbarState(
                targetUrls = case.targetUrls,
                results = case.results,
                testing = case.testing,
                canceled = case.canceled,
            )
            assertEquals(case.name, case.expectedFastest, state.fastestUrl)
        }
    }

    @Test
    fun speedBadgeAddsFastestPrefixOnlyForFastestLine() {
        val cases = listOf(
            Triple("320ms · 1.2MB/s", true, "最快 · 320ms · 1.2MB/s"),
            Triple("320ms · 1.2MB/s", false, "320ms · 1.2MB/s"),
            Triple("超时", false, "超时"),
        )

        cases.forEach { (badge, isFastest, expected) ->
            assertEquals(expected, speedBadgeWithFastestPrefix(badge, "最快", isFastest))
        }
    }

    private fun successState(
        score: Int,
        throughput: Long = 1_000_000,
        startup: Long = 400,
    ) = LineSpeedState.Success(
        startupMs = startup,
        throughputBps = throughput,
        score = score,
    )
}
