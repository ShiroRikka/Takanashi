package com.github.shirorikka.takanashi.data.hls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * [HlsAdFilter] 表驱动行为测试（JVM 单测，不联网）。
 *
 * 覆盖：7 个关键词匹配口径（大小写、只看路径不看 query、`/ad/` `/ads/` 独立分段、
 * 相对 URI 按 baseUrl 解析、解析失败不匹配）、CUE 状态机、五条 fail-open 守卫、
 * 结构标签保留、BOM 与换行风格、删除计数。
 */
class HlsAdFilterTest {

    private val base = "https://cdn.example.com/videos/123/index.m3u8"

    /** 标准媒体播放列表骨架：首行 #EXTM3U + 版本 + 目标时长，末行 #EXT-X-ENDLIST，带尾换行。 */
    private fun playlistOf(vararg lines: String): String =
        (listOf("#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:10") + lines)
            .joinToString(separator = "\n", postfix = "\n")

    // ---------------------------------------------------------------- 关键词

    @Test
    fun keywordRulesTable() {
        data class Case(val name: String, val uri: String, val removed: Boolean)

        val cases = listOf(
            // 7 个关键词命中
            Case("sponsor substring", "seg_sponsor_01.ts", removed = true),
            Case("sponsor in directory", "sponsor/seg002.ts", removed = true),
            Case("/ad/ independent segment", "ad/seg002.ts", removed = true),
            Case("/ad/ nested segment", "live/ad/hd/seg002.ts", removed = true),
            Case("/ads/ independent segment", "ads/seg002.ts", removed = true),
            Case("advert substring", "advert/seg002.ts", removed = true),
            Case("advertisement substring", "advertisement/seg002.ts", removed = true),
            Case("/adjump substring", "x/adjump/seg002.ts", removed = true),
            Case("redtraffic substring", "redtraffic/seg002.ts", removed = true),
            // 大小写不敏感
            Case("uppercase SPONSOR", "SPONSOR/seg002.ts", removed = true),
            Case("uppercase /AD/ segment", "AD/seg002.ts", removed = true),
            Case("mixed case /Ads/ segment", "Ads/seg002.ts", removed = true),
            Case("uppercase REDTRAFFIC", "RedTraffic/seg002.ts", removed = true),
            // 只看路径、不看 query
            Case("query sponsor ignored", "seg002.ts?tag=sponsor", removed = false),
            Case("query /ad/ path ignored", "seg002.ts?next=/ad/seg002.ts", removed = false),
            Case("query advertisement ignored", "seg002.ts?name=advertisement", removed = false),
            Case("path hit with query still matches", "ad/seg002.ts?token=abc", removed = true),
            // 相对 URI 按 baseUrl 解析
            Case("relative ../ads/ resolves into segment", "../ads/seg002.ts", removed = true),
            Case("absolute URL on other host path match", "https://cdn2.example.com/ad/seg002.ts", removed = true),
            Case("absolute URL with query path match", "https://cdn.example.com/videos/123/ad/seg002.ts?token=abc", removed = true),
            // /ad/ /ads/ 必须是独立分段，其余关键词才是子串
            Case("download/ad.ts is not ad segment", "download/ad.ts", removed = false),
            Case("adserver prefix is not ad segment", "adserver/seg002.ts", removed = false),
            Case("adsense prefix is not ads segment", "adsense/seg002.ts", removed = false),
            Case("ads.txt segment is not ads", "ads.txt", removed = false),
            Case("mad segment is not ad", "mad/seg002.ts", removed = false),
            Case("adventure is not advert", "adventure/seg002.ts", removed = false),
            Case("host substring ignored, path only", "https://sponsor.example.com/videos/123/seg002.ts", removed = false),
            // 解析失败保留原行、不匹配
            Case("malformed URI with space kept", "ad/seg 002.ts", removed = false),
            // 普通分片
            Case("plain segment kept", "seg002.ts", removed = false),
        )

        for (case in cases) {
            val input = playlistOf(
                "#EXT-X-MEDIA-SEQUENCE:0",
                "#EXTINF:10.0,",
                "seg001.ts",
                "#EXTINF:10.0,",
                case.uri,
                "#EXTINF:10.0,",
                "seg003.ts",
            )
            val expected = if (case.removed) {
                playlistOf(
                    "#EXT-X-MEDIA-SEQUENCE:0",
                    "#EXTINF:10.0,",
                    "seg001.ts",
                    "#EXTINF:10.0,",
                    "seg003.ts",
                )
            } else {
                input
            }

            val result = HlsAdFilter.filterWithResult(input, base)

            assertEquals("text: ${case.name}", expected, result.text)
            assertEquals("count: ${case.name}", if (case.removed) 1 else 0, result.removedSegments)
        }
    }

    @Test
    fun relativeUriIsResolvedAgainstBaseUrlPath() {
        // base 目录本身带 /ads/ 时，相对 URI 解析后路径含 ads 分段 → 命中
        val input = playlistOf(
            "#EXTINF:10.0,",
            "https://other.example.com/live/seg001.ts",
            "#EXTINF:10.0,",
            "seg002.ts",
        )
        val result = HlsAdFilter.filterWithResult(input, "https://cdn.example.com/ads/index.m3u8")
        assertEquals(
            playlistOf(
                "#EXTINF:10.0,",
                "https://other.example.com/live/seg001.ts",
            ),
            result.text,
        )
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun unparsableBaseUrlKeepsRelativeUriLine() {
        val input = playlistOf("#EXTINF:10.0,", "seg001.ts", "#EXTINF:10.0,", "ad/seg002.ts")
        val result = HlsAdFilter.filterWithResult(input, "https://[invalid-base")
        assertEquals(input, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun multipleRemovalsAreCounted() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "sponsor_1.ts",
            "#EXTINF:10.0,",
            "ad/seg003.ts",
            "#EXTINF:10.0,",
            "seg004.ts",
            "#EXTINF:10.0,",
            "https://cdn.example.com/ads/seg005.ts",
        )
        val result = HlsAdFilter.filterWithResult(input, base)
        assertEquals(
            playlistOf(
                "#EXTINF:10.0,",
                "seg001.ts",
                "#EXTINF:10.0,",
                "seg004.ts",
            ),
            result.text,
        )
        assertEquals(3, result.removedSegments)
    }

    @Test
    fun noRemovalReturnsIdenticalTextAndZeroCount() {
        val input = playlistOf("#EXTINF:10.0,", "seg001.ts", "#EXTINF:10.0,", "seg002.ts")
        val result = HlsAdFilter.filterWithResult(input, base)
        assertEquals(input, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun filterReturnsFilteredText() {
        val input = playlistOf("#EXTINF:10.0,", "seg001.ts", "#EXTINF:10.0,", "ad/seg002.ts")
        assertEquals(playlistOf("#EXTINF:10.0,", "seg001.ts"), HlsAdFilter.filter(input, base))
        assertEquals(input, HlsAdFilter.filter(input, base, enabled = false))
    }

    // ---------------------------------------------------------------- 输出形态与结构标签

    @Test
    fun preservesStructuralTagsAndDeletesByteRangeWithAdSegment() {
        val input = playlistOf(
            "#EXT-X-MEDIA-SEQUENCE:42",
            "#EXT-X-DISCONTINUITY-SEQUENCE:3",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.com/videos/123/ad/key.bin\",IV=0x11111111111111111111111111111111",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:1000@0",
            "seg042.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:2000@1000",
            "ad/seg043.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key2.bin\",IV=0x22222222222222222222222222222222",
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:3000@3000",
            "seg044.ts",
            "#EXT-X-ENDLIST",
        )

        val expected = playlistOf(
            "#EXT-X-MEDIA-SEQUENCE:42",
            "#EXT-X-DISCONTINUITY-SEQUENCE:3",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.com/videos/123/ad/key.bin\",IV=0x11111111111111111111111111111111",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:1000@0",
            "seg042.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key2.bin\",IV=0x22222222222222222222222222222222",
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:3000@3000",
            "seg044.ts",
            "#EXT-X-ENDLIST",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun keyTagUriContainingKeywordIsNeverTreatedAsSegment() {
        val input = playlistOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.com/ad/key.bin\",IV=0x1",
            "#EXTINF:10.0,",
            "seg001.ts",
        )
        val result = HlsAdFilter.filterWithResult(input, base)
        assertEquals(input, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun preservesLeadingUtf8Bom() {
        val bom = "\uFEFF"
        val input = bom + playlistOf(
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
            "#EXTINF:10.0,",
            "seg003.ts",
        )
        val expected = bom + playlistOf(
            "#EXT-X-MEDIA-SEQUENCE:0",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg003.ts",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun lineEndingStyleAndBomArePreserved() {
        data class Case(val name: String, val newline: String, val bom: Boolean)

        val cases = listOf(
            Case("LF", "\n", bom = false),
            Case("CRLF", "\r\n", bom = false),
            Case("BOM + CRLF", "\r\n", bom = true),
        )
        val inputLines = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
            "#EXTINF:10.0,",
            "seg003.ts",
            "#EXT-X-ENDLIST",
        )
        val expectedLines = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg003.ts",
            "#EXT-X-ENDLIST",
        )

        for (case in cases) {
            val prefix = if (case.bom) "\uFEFF" else ""
            val input = prefix + inputLines.joinToString(case.newline) + case.newline
            val expected = prefix + expectedLines.joinToString(case.newline) + case.newline

            val result = HlsAdFilter.filterWithResult(input, base)

            assertEquals(case.name, expected, result.text)
            assertEquals(case.name, 1, result.removedSegments)
            if (case.newline == "\r\n") {
                assertFalse(case.name, result.text.replace("\r\n", "").contains("\n"))
            } else {
                assertFalse(case.name, result.text.contains("\r"))
            }
        }
    }

    @Test
    fun missingTrailingNewlineIsPreservedWhenLastLineKept() {
        val input = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
            "#EXTINF:10.0,",
            "seg003.ts",
        ).joinToString("\n")
        val expected = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg003.ts",
        ).joinToString("\n")

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertFalse(result.text.endsWith("\n"))
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun removingLastSegmentDropsWholeBlock() {
        val lines = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
        )
        val expected = listOf(
            "#EXTM3U",
            "#EXT-X-TARGETDURATION:10",
            "#EXTINF:10.0,",
            "seg001.ts",
        ).joinToString("\n") + "\n"

        for (trailingNewline in listOf(false, true)) {
            val input = lines.joinToString("\n") + if (trailingNewline) "\n" else ""
            val result = HlsAdFilter.filterWithResult(input, base)
            assertEquals("trailingNewline=$trailingNewline", expected, result.text)
            assertEquals("trailingNewline=$trailingNewline", 1, result.removedSegments)
        }
    }

    // ---------------------------------------------------------------- CUE 状态机

    @Test
    fun removesSegmentsInsideCueOutToCueInRange() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-CUE-OUT:30.0",
            "#EXTINF:10.0,",
            "cue-ad-1.ts",
            "#EXT-X-CUE-OUT-CONT:10.0/30.0",
            "#EXTINF:10.0,",
            "cue-ad-2.ts",
            "#EXT-X-CUE-IN",
            "#EXTINF:10.0,",
            "seg002.ts",
            "#EXT-X-ENDLIST",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg002.ts",
            "#EXT-X-ENDLIST",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(2, result.removedSegments)
    }

    @Test
    fun nestedCueOutResetsRangeStart() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-CUE-OUT:20.0",
            "#EXTINF:10.0,",
            "cue-ad-1.ts",
            "#EXT-X-CUE-OUT:30.0",
            "#EXTINF:10.0,",
            "cue-ad-2.ts",
            "#EXT-X-CUE-IN",
            "#EXTINF:10.0,",
            "seg002.ts",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg002.ts",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(2, result.removedSegments)
    }

    @Test
    fun unclosedCueOutDropsSegmentsToEnd() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-CUE-OUT:30.0",
            "#EXTINF:10.0,",
            "cue-ad-1.ts",
            "#EXTINF:10.0,",
            "cue-ad-2.ts",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(2, result.removedSegments)
    }

    @Test
    fun orphanCueInIsIgnoredButMarkerLineIsRemoved() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-CUE-IN",
            "#EXTINF:10.0,",
            "seg002.ts",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg002.ts",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun structuralTagsInsideCueRangeArePreserved() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-CUE-OUT:20.0",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x1",
            "#EXTINF:10.0,",
            "cue-ad-1.ts",
            "#EXT-X-CUE-IN",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-DISCONTINUITY",
            "#EXT-X-MAP:URI=\"init.mp4\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x1",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun cueRegionAndKeywordRemovalsAreCountedTogether() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-CUE-OUT:20.0",
            "#EXTINF:10.0,",
            "cue-ad-1.ts",
            "#EXTINF:10.0,",
            "cue-ad-2.ts",
            "#EXT-X-CUE-IN",
            "#EXTINF:10.0,",
            "sponsor_after.ts",
            "#EXTINF:10.0,",
            "seg002.ts",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXTINF:10.0,",
            "seg002.ts",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(3, result.removedSegments)
    }

    // ---------------------------------------------------------------- 透传（master / 非 HLS / enabled=false）

    @Test
    fun masterPlaylistIsPassedThroughUnchanged() {
        val master = listOf(
            "#EXTM3U",
            "#EXT-X-VERSION:3",
            "#EXT-X-STREAM-INF:BANDWIDTH=1280000,RESOLUTION=1280x720",
            "ad/720p.m3u8",
            "#EXT-X-STREAM-INF:BANDWIDTH=2560000,RESOLUTION=1920x1080",
            "https://cdn.example.com/ads/1080p.m3u8",
            "",
        ).joinToString("\n")

        val result = HlsAdFilter.filterWithResult(master, base)

        assertEquals(master, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun nonPlaylistTextIsPassedThroughUnchanged() {
        data class Case(val name: String, val text: String)

        val cases = listOf(
            Case("empty", ""),
            Case("html error page", "<html><body>sponsor /ad/seg.ts</body></html>"),
            Case("bare url", "https://cdn.example.com/ad/index.m3u8\n"),
            Case("no extm3u header", "#EXTINF:10.0,\nseg001.ts\n#EXTINF:10.0,\nad/seg002.ts\n"),
            Case("extm3u only", "#EXTM3U\n"),
            Case("bom + non-playlist", "\uFEFF<html>sponsor</html>"),
            Case("extm3u prefix not at start", "x#EXTM3U\n#EXTINF:10.0,\nseg001.ts\n"),
        )

        for (case in cases) {
            val result = HlsAdFilter.filterWithResult(case.text, base)
            assertEquals(case.name, case.text, result.text)
            assertEquals(case.name, 0, result.removedSegments)
        }
    }

    @Test
    fun leadingWhitespaceBeforeHeaderStillFiltersAndIsPreserved() {
        val input = "\n\n  #EXTM3U\n#EXTINF:10.0,\nseg001.ts\n#EXTINF:10.0,\nad/seg002.ts\n#EXT-X-ENDLIST\n"
        val expected = "\n\n  #EXTM3U\n#EXTINF:10.0,\nseg001.ts\n#EXT-X-ENDLIST\n"

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun disabledReturnsOriginalWithZeroCount() {
        val input = playlistOf("#EXTINF:10.0,", "seg001.ts", "#EXTINF:10.0,", "ad/seg002.ts")
        val result = HlsAdFilter.filterWithResult(input, base, enabled = false)
        assertEquals(FilterResult(input, 0), result)
        assertEquals(input, HlsAdFilter.filter(input, base, enabled = false))
    }

    // ---------------------------------------------------------------- 守卫（fail-open）

    @Test
    fun aes128WithoutExplicitIvFailsOpen() {
        val keyVariants = listOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"",
            "#EXT-X-KEY:METHOD=AES-128",
            "#EXT-X-KEY:METHOD=\"AES-128\",URI=\"key.bin\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=",
        )

        for (keyLine in keyVariants) {
            val input = playlistOf(
                keyLine,
                "#EXTINF:10.0,",
                "seg001.ts",
                "#EXTINF:10.0,",
                "ad/seg002.ts",
            )
            val result = HlsAdFilter.filterWithResult(input, base)
            assertEquals("key: $keyLine", input, result.text)
            assertEquals("key: $keyLine", 0, result.removedSegments)
        }
    }

    @Test
    fun aes128WithExplicitIvOrOtherMethodsStillFilters() {
        val keyVariants = listOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\",IV=0x00000000000000000000000000000001",
            "#EXT-X-KEY:METHOD=NONE",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"skd://key\"",
        )

        for (keyLine in keyVariants) {
            val input = playlistOf(
                keyLine,
                "#EXTINF:10.0,",
                "seg001.ts",
                "#EXTINF:10.0,",
                "ad/seg002.ts",
            )
            val expected = playlistOf(
                keyLine,
                "#EXTINF:10.0,",
                "seg001.ts",
            )
            val result = HlsAdFilter.filterWithResult(input, base)
            assertEquals("key: $keyLine", expected, result.text)
            assertEquals("key: $keyLine", 1, result.removedSegments)
        }
    }

    @Test
    fun anyAes128KeyWithoutIvAmongMultipleKeysFailsOpen() {
        val input = playlistOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key1.bin\",IV=0x1",
            "#EXTINF:10.0,",
            "seg001.ts",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"key2.bin\"",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
        )
        val result = HlsAdFilter.filterWithResult(input, base)
        assertEquals(input, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun byteRangeWithoutOffsetFailsOpen() {
        val byteRangeVariants = listOf(
            "#EXT-X-BYTERANGE:1000",
            "#EXT-X-BYTERANGE:1000@",
        )

        for (byteRangeLine in byteRangeVariants) {
            val input = playlistOf(
                "#EXTINF:10.0,",
                byteRangeLine,
                "seg001.ts",
                "#EXTINF:10.0,",
                "#EXT-X-BYTERANGE:1000@1000",
                "ad/seg002.ts",
            )
            val result = HlsAdFilter.filterWithResult(input, base)
            assertEquals("byterange: $byteRangeLine", input, result.text)
            assertEquals("byterange: $byteRangeLine", 0, result.removedSegments)
        }
    }

    @Test
    fun byteRangeWithExplicitOffsetStillFilters() {
        val input = playlistOf(
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:1000@0",
            "seg001.ts",
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:2000@1000",
            "ad/seg002.ts",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,",
            "#EXT-X-BYTERANGE:1000@0",
            "seg001.ts",
        )
        val result = HlsAdFilter.filterWithResult(input, base)
        assertEquals(expected, result.text)
        assertEquals(1, result.removedSegments)
    }

    @Test
    fun allSegmentsRemovedFailsOpen() {
        val inputs = listOf(
            playlistOf("#EXTINF:10.0,", "ad/seg001.ts"),
            playlistOf(
                "#EXTINF:10.0,",
                "sponsor_1.ts",
                "#EXTINF:10.0,",
                "https://cdn.example.com/ads/seg002.ts",
            ),
        )
        for (input in inputs) {
            val result = HlsAdFilter.filterWithResult(input, base)
            assertEquals(input, result.text)
            assertEquals(0, result.removedSegments)
        }
    }

    @Test
    fun unclosedCueOutCoveringAllSegmentsFailsOpen() {
        val input = playlistOf(
            "#EXT-X-CUE-OUT:30.0",
            "#EXTINF:10.0,",
            "cue-ad-1.ts",
            "#EXTINF:10.0,",
            "cue-ad-2.ts",
        )
        val result = HlsAdFilter.filterWithResult(input, base)
        assertEquals(input, result.text)
        assertEquals(0, result.removedSegments)
    }

    @Test
    fun invalidUtf8TextFailsOpen() {
        val replacementChar = playlistOf(
            "#EXTINF:10.0,bad\uFFFDtitle",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
        )
        val unpairedHigh = String(charArrayOf(0xD83D.toChar()))
        val unpairedLow = String(charArrayOf(0xDE00.toChar()))
        val unpairedHighSurrogate = playlistOf(
            "#EXTINF:10.0,oops$unpairedHigh",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
        )
        val unpairedLowSurrogate = playlistOf(
            "#EXTINF:10.0,oops$unpairedLow",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
        )

        for (input in listOf(replacementChar, unpairedHighSurrogate, unpairedLowSurrogate)) {
            val result = HlsAdFilter.filterWithResult(input, base)
            assertEquals(input, result.text)
            assertEquals(0, result.removedSegments)
        }
    }

    @Test
    fun validSurrogatePairInTitleStillFilters() {
        val emoji = String(charArrayOf(0xD83D.toChar(), 0xDE00.toChar()))
        val input = playlistOf(
            "#EXTINF:10.0,title $emoji",
            "seg001.ts",
            "#EXTINF:10.0,",
            "ad/seg002.ts",
        )
        val expected = playlistOf(
            "#EXTINF:10.0,title $emoji",
            "seg001.ts",
        )

        val result = HlsAdFilter.filterWithResult(input, base)

        assertEquals(expected, result.text)
        assertEquals(1, result.removedSegments)
    }
}
