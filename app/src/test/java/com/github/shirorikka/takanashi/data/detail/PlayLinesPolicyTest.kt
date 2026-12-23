package com.github.shirorikka.takanashi.data.detail

import com.github.shirorikka.takanashi.data.source.PlayUrlShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayLinesPolicyTest {

    @Test
    fun dropsRelativeNonHttpAndWhitespaceAddressesButKeepsPlayAndSharePages() {
        val lines = parsePlayLines(
            playFrom = "线路一\$\$\$线路二",
            playUrl = "第1集\$/play/1#第2集\$ftp://x.example/2.mp4#第3集\$https://x.example/share/9" +
                "#第4集\$/index.m3u8#第5集\$https://x.example/a b.m3u8###" +
                "正片\$http://x.example/play/3",
        )
        assertEquals(2, lines.size)
        assertEquals(
            listOf(
                Episode("第1集", "/play/1"),
                Episode("第2集", "ftp://x.example/2.mp4"),
                Episode("第3集", "https://x.example/share/9"),
                Episode("第4集", "/index.m3u8"),
                Episode("第5集", "https://x.example/a b.m3u8"),
            ).filter { PlayUrlShape.isPlayableHttpUrl(it.url) },
            lines[0].episodes,
        )
        assertEquals(listOf(Episode("正片", "http://x.example/play/3")), lines[1].episodes)
    }

    @Test
    fun cleansEpisodeNamesTrimsAndCollapsesWhitespaceAndAutoNamesEmpties() {
        val lines = parsePlayLines(
            playFrom = " 正片 ",
            playUrl = "  第1集   \$https://x.example/1.m3u8#   \$https://x.example/2.m3u8#第  三   集\$https://x.example/3.m3u8",
        )
        assertEquals("正片", lines.single().displayName)
        assertEquals(
            listOf("第1集", "第2集", "第 三 集"),
            lines.single().episodes.map { it.name },
        )
        assertEquals(
            listOf("https://x.example/1.m3u8", "https://x.example/2.m3u8", "https://x.example/3.m3u8"),
            lines.single().episodes.map { it.url },
        )
    }

    @Test
    fun autoNumberingUsesRetainedEpisodeOrder() {
        val lines = parsePlayLines(
            playFrom = "",
            playUrl = "https://x.example/a#bad#   \$https://x.example/b##\$https://x.example/c",
        )
        assertEquals(listOf("正片"), lines.map { it.displayName })
        assertEquals(listOf("第1集", "第2集", "第3集"), lines.single().episodes.map { it.name })
    }

    @Test
    fun shareShapeIsDetectedByPathOnly() {
        assertTrue(PlayUrlShape.isSharePageUrl("https://x.example/share/abc"))
        assertTrue(PlayUrlShape.isSharePageUrl("HTTPS://X.EXAMPLE/SHARE/abc?x=1#y"))
        assertFalse(PlayUrlShape.isSharePageUrl("https://x.example/play/share/abc"))
        assertFalse(PlayUrlShape.isSharePageUrl("https://x.example/share"))
        assertFalse(PlayUrlShape.isSharePageUrl("/share/abc"))
    }

    @Test
    fun lineWithAnyShareEpisodeIsUnplayableAndDefaultLineSkipsIt() {
        val shareOnly = PlayLine("share", listOf(Episode("1", "https://x.example/share/1")))
        val mixed = PlayLine(
            "mixed",
            listOf(
                Episode("1", "https://x.example/share/2"),
                Episode("2", "https://x.example/play/3"),
            ),
        )
        val plain = PlayLine("plain", listOf(Episode("1", "https://x.example/a.m3u8")))
        val lines = listOf(shareOnly, mixed, plain)

        assertTrue(shareOnly.unplayable)
        assertTrue(mixed.unplayable)
        assertTrue(plain.playable)
        assertEquals(2, defaultLineIndex(lines))
        assertEquals(0, defaultLineIndex(emptyList()))
        // 全部线路都无法播放时返回 0（无默认线路，UI 不选中播放）
        assertEquals(0, defaultLineIndex(listOf(shareOnly, mixed)))
    }

    @Test
    fun lineWithNoPlayableAddressIsDroppedAndUnnamedLinesGetDefaultNames() {
        val lines = parsePlayLines(
            playFrom = "",
            playUrl = "坏\$ftp://x.example/1###https://a.example/a###https://b.example/b",
        )
        assertEquals(listOf("线路2", "线路3"), lines.map { it.displayName })
    }
}
