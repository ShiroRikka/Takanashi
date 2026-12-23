package com.github.shirorikka.takanashi.data.detail

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * [parsePlayLines] 的行为测试：CMS 多线路播放地址 → "线路 → 集（名称→地址）"
 * 两级结构（见 GLOSSARY.md「线路」「集」）。
 *
 * 必须同时支持两种数据形状：
 * 1. 真实 CMS：线路名在 `vod_play_from`，集数段在 `vod_play_url`；
 * 2. 票面示例：线路名内嵌在地址串里，形如 `线路1${'$'}第01集${'$'}url###线路2${'$'}…`。
 *
 * 词汇表约定：集名在每条线路内各自编号，不同线路的同名集是同一内容的不同地址。
 */
class PlayUrlParserTest {

    @Test
    fun parsesRealCmsFieldsWhereLineNamesComeFromPlayFrom() {
        // 真实 CMS 把线路名放在 vod_play_from（`$$$` 分隔），vod_play_url 只有集数段
        val lines = parse(
            playFrom = "线路1${'$'}${'$'}${'$'}线路2",
            playUrl = "第01集${'$'}https://a/1.m3u8#第02集${'$'}https://a/2.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://b/1.m3u8#第02集${'$'}https://b/2.m3u8",
        )

        assertEquals(listOf("线路1", "线路2"), lines.map { it.displayName })
        assertEquals(
            listOf(
                Episode("第01集", "https://a/1.m3u8"),
                Episode("第02集", "https://a/2.m3u8"),
            ),
            lines[0].episodes,
        )
        assertEquals(
            listOf(
                Episode("第01集", "https://b/1.m3u8"),
                Episode("第02集", "https://b/2.m3u8"),
            ),
            lines[1].episodes,
        )
    }

    @Test
    fun realCmsFieldsTolerateHashHashHashLineSeparator() {
        // 有些采集站的 vod_play_url 用 `###` 分隔线路体，而非 `$$$`
        val lines = parse(
            playFrom = "线路1${'$'}${'$'}${'$'}线路2",
            playUrl = "第01集${'$'}https://a/1.m3u8###第01集${'$'}https://b/1.m3u8",
        )

        assertEquals(listOf("线路1", "线路2"), lines.map { it.displayName })
        assertEquals("https://a/1.m3u8", lines[0].episodes.single().url)
        assertEquals("https://b/1.m3u8", lines[1].episodes.single().url)
    }

    @Test
    fun sameEpisodeNameOnDifferentLinesIsDifferentAddressForSameContent() {
        // 词汇表：不同线路的同名集是同一内容的不同地址
        val lines = parse(
            playFrom = "线路1${'$'}${'$'}${'$'}线路2",
            playUrl = "第01集${'$'}https://a/1.m3u8${'$'}${'$'}${'$'}第01集${'$'}https://b/1.m3u8",
        )

        assertEquals(2, lines.size)
        assertEquals("第01集", lines[0].episodes.single().name)
        assertEquals("第01集", lines[1].episodes.single().name)
        assertEquals("https://a/1.m3u8", lines[0].episodes.single().url)
        assertEquals("https://b/1.m3u8", lines[1].episodes.single().url)
    }

    @Test
    fun mergesLinesWithSameEpisodesResolvedToSameUrlsAndJoinsAliasesInSourceOrder() {
        val lines = parse(
            playFrom = "hhyun${'$'}${'$'}${'$'}hhm3u8",
            playUrl = "第01集${'$'}https://hd.example/play/a1#第02集${'$'}https://hd.example/play/a2" +
                "${'$'}${'$'}${'$'}" +
                "第01集${'$'}https://hd.example/play/a1/index.m3u8#第02集${'$'}https://hd.example/play/a2/index.m3u8",
        )

        assertEquals(1, lines.size)
        assertEquals("hhyun|hhm3u8", lines.single().displayName)
        assertEquals(listOf("hhyun", "hhm3u8"), lines.single().aliases)
        assertEquals(
            listOf(
                Episode("第01集", "https://hd.example/play/a1"),
                Episode("第02集", "https://hd.example/play/a2"),
            ),
            lines.single().episodes,
        )
    }

    @Test
    fun mergesThreeOrMoreAliasesInSourceOrderAndDeduplicatesRepeatedAliases() {
        val lines = parse(
            playFrom = "a${'$'}${'$'}${'$'}b${'$'}${'$'}${'$'}c${'$'}${'$'}${'$'}a",
            playUrl = "第01集${'$'}https://a.example/1.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8",
        )

        assertEquals(1, lines.size)
        assertEquals("a|b|c", lines.single().displayName)
        assertEquals(listOf("a", "b", "c"), lines.single().aliases)
    }

    @Test
    fun singleAliasKeepsOriginalNameWithoutSeparator() {
        val lines = parse(
            playFrom = "only",
            playUrl = "第01集${'$'}https://a.example/1.m3u8",
        )

        assertEquals("only", lines.single().displayName)
        assertEquals(listOf("only"), lines.single().aliases)
    }

    @Test
    fun linesWithDifferentEpisodeCountOrAnyDifferentResolvedUrlAreNotMerged() {
        val differentCount = parse(
            playFrom = "one${'$'}${'$'}${'$'}two",
            playUrl = "第01集${'$'}https://a.example/1.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8#第02集${'$'}https://a.example/2.m3u8",
        )
        assertEquals(listOf("one", "two"), differentCount.map { it.displayName })

        val differentLaterEpisode = parse(
            playFrom = "one${'$'}${'$'}${'$'}two",
            playUrl = "第01集${'$'}https://a.example/1.m3u8#第02集${'$'}https://a.example/2.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8#第02集${'$'}https://a.example/OTHER.m3u8",
        )
        assertEquals(listOf("one", "two"), differentLaterEpisode.map { it.displayName })

        val sameFirstOnly = parse(
            playFrom = "one${'$'}${'$'}${'$'}two",
            playUrl = "第01集${'$'}https://a.example/1.m3u8#第02集${'$'}https://a.example/2.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8",
        )
        assertEquals(listOf("one", "two"), sameFirstOnly.map { it.displayName })
    }

    @Test
    fun resolvedUrlComparisonIsStrictOnSchemeQueryAndTrailingSlash() {
        val schemeDiff = parse(
            playFrom = "http${'$'}${'$'}${'$'}https",
            playUrl = "第01集${'$'}http://a.example/1.m3u8${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8",
        )
        assertEquals(listOf("http", "https"), schemeDiff.map { it.displayName })

        val queryDiff = parse(
            playFrom = "q1${'$'}${'$'}${'$'}q2",
            playUrl = "第01集${'$'}https://a.example/play/1?token=one${'$'}${'$'}${'$'}" +
                "第01集${'$'}https://a.example/play/1/index.m3u8?token=two",
        )
        // 严格比较不做 query 归一：同路径但 query 不同不合并
        assertEquals(2, queryDiff.size)
        assertEquals(listOf("q1", "q2"), queryDiff.map { it.displayName })

        val queryOrderDiff = parse(
            playFrom = "q1${'$'}${'$'}${'$'}q2",
            playUrl = "第01集${'$'}https://a.example/1.m3u8?a=1&b=2${'$'}${'$'}${'$'}" +
                "第01集${'$'}https://a.example/1.m3u8?b=2&a=1",
        )
        assertEquals(listOf("q1", "q2"), queryOrderDiff.map { it.displayName })

        val trailingSlashDiff = parse(
            playFrom = "s1${'$'}${'$'}${'$'}s2",
            playUrl = "第01集${'$'}https://a.example/1.m3u8${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8/",
        )
        assertEquals(listOf("s1", "s2"), trailingSlashDiff.map { it.displayName })
    }

    @Test
    fun linesWithDifferentEpisodeNamesButSameResolvedUrlsMergeKeepingRepresentativeNames() {
        val lines = parse(
            playFrom = "first${'$'}${'$'}${'$'}second",
            playUrl = "第01集${'$'}https://a.example/play/1#第02集${'$'}https://a.example/play/2" +
                "${'$'}${'$'}${'$'}" +
                "第1集${'$'}https://a.example/play/1/index.m3u8#第2集${'$'}https://a.example/play/2/index.m3u8",
        )

        assertEquals(1, lines.size)
        assertEquals("first|second", lines.single().displayName)
        assertEquals(listOf("第01集", "第02集"), lines.single().episodes.map { it.name })
        assertEquals(
            listOf("https://a.example/play/1", "https://a.example/play/2"),
            lines.single().episodes.map { it.url },
        )
    }

    @Test
    fun unplayableLinesMergeByTheSameResolvedUrlRule() {
        val lines = parse(
            playFrom = "share1${'$'}${'$'}${'$'}share2",
            playUrl = "第01集${'$'}https://a.example/share/1#第02集${'$'}https://a.example/share/2" +
                "${'$'}${'$'}${'$'}" +
                "第1集${'$'}https://a.example/share/1#第2集${'$'}https://a.example/share/2",
        )

        assertEquals(1, lines.size)
        assertEquals("share1|share2", lines.single().displayName)
        assertEquals(true, lines.single().unplayable)
    }

    @Test
    fun nonAdjacentSameUrlLinesMergeAndKeepEarliestAsRepresentative() {
        val lines = parse(
            playFrom = "a${'$'}${'$'}${'$'}b${'$'}${'$'}${'$'}c",
            playUrl = "第01集${'$'}https://a.example/1.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://b.example/1.m3u8" +
                "${'$'}${'$'}${'$'}第01集${'$'}https://a.example/1.m3u8",
        )

        assertEquals(listOf("a|c", "b"), lines.map { it.displayName })
        assertEquals("https://a.example/1.m3u8", lines[0].episodes.single().url)
    }

    @Test
    fun singleBareStreamWithNoLineNamesIsOneLine() {
        // 真实数据的"单集电影"：vod_play_from 为空，vod_play_url 只有一条地址。
        // 若不支持，可播放的影片会被误判为"没有可播放线路"。
        val lines = parse(playFrom = "", playUrl = "https://cdn.example/movie.m3u8")

        assertEquals(1, lines.size)
        assertEquals("正片", lines.single().displayName)
        assertEquals(
            listOf(Episode("正片", "https://cdn.example/movie.m3u8")),
            lines.single().episodes,
        )
    }

    @Test
    fun embeddedNamesFormatStillWorksAsTicketFallback() {
        // 票面示例形状（线路名内嵌在地址串里）继续支持
        val lines = parse(
            playUrl = "线路1${'$'}第01集${'$'}https://a/1.m3u8###线路2${'$'}第01集${'$'}https://b/1.m3u8",
        )

        assertEquals(listOf("线路1", "线路2"), lines.map { it.displayName })
        assertEquals("https://a/1.m3u8", lines[0].episodes.single().url)
        assertEquals("https://b/1.m3u8", lines[1].episodes.single().url)
    }

    @Test
    fun embeddedNamesFormatParsesMultipleEpisodesPerLine() {
        val lines = parse(
            playUrl = "线路1${'$'}第01集${'$'}https://a/1.m3u8#第02集${'$'}https://a/2.m3u8###" +
                "线路2${'$'}第01集${'$'}https://b/1.m3u8#第02集${'$'}https://b/2.m3u8",
        )

        assertEquals(
            listOf(
                Episode("第01集", "https://a/1.m3u8"),
                Episode("第02集", "https://a/2.m3u8"),
            ),
            lines[0].episodes,
        )
        assertEquals(
            listOf(
                Episode("第01集", "https://b/1.m3u8"),
                Episode("第02集", "https://b/2.m3u8"),
            ),
            lines[1].episodes,
        )
    }

    @Test
    fun malformedInputsNeverCrashAndProduceNoLines() {
        // 畸形输入：空串、纯分隔符、缺地址、线路名缺失——一律宽容跳过
        assertEquals(emptyList<PlayLine>(), parse(""))
        assertEquals(emptyList<PlayLine>(), parse("###"))
        assertEquals(emptyList<PlayLine>(), parse("线路1${'$'}第01集")) // 集缺地址
        assertEquals(emptyList<PlayLine>(), parse("线路1${'$'}第01集${'$'}")) // 地址为空
        assertEquals(emptyList<PlayLine>(), parse("${'$'}第01集${'$'}https://a/1.m3u8")) // 线路名缺失
        assertEquals(emptyList<PlayLine>(), parse("   ${'$'}第01集${'$'}https://a/1.m3u8")) // 线路名全空白
    }

    @Test
    fun dirtySegmentsAreSkippedWhileGoodOnesSurvive() {
        // 脏段跳过、好段保留：无地址段、空集名段、空段都不拖垮整条线路
        val lines = parse(
            "线路1${'$'}第01集${'$'}https://a/1.m3u8#坏段无分隔符#第02集${'$'}#第03集${'$'}https://a/3.m3u8#",
        )

        assertEquals(
            listOf(
                Episode("第01集", "https://a/1.m3u8"),
                Episode("第03集", "https://a/3.m3u8"),
            ),
            lines[0].episodes,
        )
    }

    @Test
    fun urlContainingDollarSignSplitsAtFirstDollar() {
        // 地址本身含 `$${'$'}` 时，以第一个 `$${'$'}` 为集名/地址分界
        val lines = parse("线路1${'$'}第01集${'$'}https://a/1.m3u8?token=a${'$'}b")

        assertEquals(
            listOf(Episode("第01集", "https://a/1.m3u8?token=a${'$'}b")),
            lines[0].episodes,
        )
    }

    @Test
    fun lineWithoutAnyValidEpisodeIsDropped() {
        // 线路下没有任何有效集 → 整条线路丢弃（UI 不显示空线路 Tab）
        assertEquals(emptyList<PlayLine>(), parse("线路1${'$'}坏段#也坏段"))
        assertEquals(
            listOf("线路2"),
            parse("线路1${'$'}坏段###线路2${'$'}第01集${'$'}https://b/1.m3u8").map { it.displayName },
        )
    }

    @Test
    fun moreNamesThanBodiesDropsTheUnmatchedLines() {
        val lines = parse(
            playFrom = "线路1${'$'}${'$'}${'$'}线路2${'$'}${'$'}${'$'}线路3",
            playUrl = "第01集${'$'}https://a/1.m3u8",
        )

        assertEquals(listOf("线路1"), lines.map { it.displayName })
    }

    @Test
    fun namesAndUrlsAreTrimmed() {
        val lines = parse(" 线路1 ${'$'} 第01集 ${'$'} https://a/1.m3u8 ")

        assertEquals("线路1", lines[0].displayName)
        assertEquals(listOf(Episode("第01集", "https://a/1.m3u8")), lines[0].episodes)
    }

    @Test
    fun playLineLookupByEpisodeIndexReturnsEpisodeOrNull() {
        val lines = parse(
            playUrl = "线路1${'$'}第01集${'$'}https://a/1.m3u8#第02集${'$'}https://a/2.m3u8###" +
                "线路2${'$'}第01集${'$'}https://b/1.m3u8",
        )

        assertEquals("https://a/2.m3u8", lines[0].episodeAt(1)?.url)
        assertNull(lines[0].episodeAt(2)) // 越界
        assertNull(lines[1].episodeAt(-1)) // 负索引
    }

    @Test
    fun bareUrlsUnderPlayFromLineNamesAreAutoNumbered() {
        // 部分采集站（实测 ukuapi88 的「爱情盲选：荷兰篇」）vod_play_url 整段是裸 URL，
        // 没有 `集名$` 前缀；线路名仍来自 vod_play_from。裸 URL 分集自动编号，不能丢弃。
        val lines = parse(
            playFrom = "线路1${'$'}${'$'}${'$'}线路2",
            playUrl = "https://a.example/share/1#https://a.example/share/2${'$'}${'$'}${'$'}" +
                "https://b.example/play/3#https://b.example/play/4",
        )

        assertEquals(listOf("线路1", "线路2"), lines.map { it.displayName })
        assertEquals(
            listOf(
                Episode("第1集", "https://a.example/share/1"),
                Episode("第2集", "https://a.example/share/2"),
            ),
            lines[0].episodes,
        )
        assertEquals(
            listOf(
                Episode("第1集", "https://b.example/play/3"),
                Episode("第2集", "https://b.example/play/4"),
            ),
            lines[1].episodes,
        )
    }

    @Test
    fun singleLineOfBareUrlsWithoutLineNamesIsOneLine() {
        val lines = parse(playUrl = "https://a.example/play/1#https://a.example/play/2")

        assertEquals(1, lines.size)
        assertEquals("正片", lines.single().displayName)
        assertEquals(
            listOf(
                Episode("第1集", "https://a.example/play/1"),
                Episode("第2集", "https://a.example/play/2"),
            ),
            lines.single().episodes,
        )
    }

    @Test
    fun nonExtensionUrlsArePlayableAndKeptRegardlessOfExtension() {
        // 非 m3u8/mp4 地址很常见（/play/<id> HTML 播放页、/share/<id>）；
        // 不能按扩展名或是否含 .m3u8 判定不可播。
        val named = parse(
            playFrom = "jinyingyun",
            playUrl = "全集完结${'$'}https://hd.example/play/bW6jL74a#第02集${'$'}https://hd.example/share/x",
        )
        assertEquals(
            listOf(
                Episode("全集完结", "https://hd.example/play/bW6jL74a"),
                Episode("第02集", "https://hd.example/share/x"),
            ),
            named.single().episodes,
        )

        val bare = parse(playFrom = "", playUrl = "https://hd.example/play/1#https://hd.example/share/2")
        assertEquals(
            listOf(
                Episode("第1集", "https://hd.example/play/1"),
                Episode("第2集", "https://hd.example/share/2"),
            ),
            bare.single().episodes,
        )
    }

    @Test
    fun embeddedLineNamesAcceptBareUrlEpisodes() {
        val lines = parse(
            playUrl = "线路1${'$'}https://a.example/play/1#https://a.example/play/2###" +
                "线路2${'$'}https://b.example/play/1",
        )

        assertEquals(listOf("线路1", "线路2"), lines.map { it.displayName })
        assertEquals(
            listOf(
                Episode("第1集", "https://a.example/play/1"),
                Episode("第2集", "https://a.example/play/2"),
            ),
            lines[0].episodes,
        )
        assertEquals(listOf(Episode("第1集", "https://b.example/play/1")), lines[1].episodes)
    }

    @Test
    fun mixedNamedAndBareEpisodesInOneLineKeepOrderAndNumberByPosition() {
        val lines = parse(
            playFrom = "线路1",
            playUrl = "第01集${'$'}https://a.example/1.m3u8#https://a.example/play/2",
        )

        assertEquals(
            listOf(
                Episode("第01集", "https://a.example/1.m3u8"),
                Episode("第2集", "https://a.example/play/2"),
            ),
            lines.single().episodes,
        )
    }

    @Test
    fun dirtySegmentsAmongBareUrlsAreSkippedAndNumberingStaysContiguous() {
        val lines = parse(
            playFrom = "线路1",
            playUrl = "https://a.example/play/1#坏段#也坏段#https://a.example/play/2##",
        )

        assertEquals(
            listOf(
                Episode("第1集", "https://a.example/play/1"),
                Episode("第2集", "https://a.example/play/2"),
            ),
            lines.single().episodes,
        )
    }

    @Test
    fun bareWordsWithoutSchemeAreNotMistakenForUrls() {
        // 无 scheme 的元数据词（如 "更新至09集"）不是播放地址
        assertEquals(emptyList<PlayLine>(), parse(playFrom = "线路1", playUrl = "更新至09集#全集完结"))
        assertEquals(emptyList<PlayLine>(), parse(playUrl = "更新至09集"))
        assertEquals(emptyList<PlayLine>(), parse(playFrom = "线路1", playUrl = "第01集"))
    }

    @Test
    fun singleBareUrlContainingDollarInQueryIsNotSplitAsNameAndAddress() {
        val lines = parse(playUrl = "https://a.example/1.m3u8?token=a${'$'}b")

        assertEquals(1, lines.size)
        assertEquals("正片", lines.single().displayName)
        assertEquals("https://a.example/1.m3u8?token=a${'$'}b", lines.single().episodes.single().url)
    }

    /** 票面示例形状（无独立线路名字段）。 */
    private fun parse(playUrl: String): List<PlayLine> =
        parsePlayLines(playFrom = "", playUrl = playUrl)

    private fun parse(playFrom: String, playUrl: String): List<PlayLine> =
        parsePlayLines(playFrom, playUrl)
}
