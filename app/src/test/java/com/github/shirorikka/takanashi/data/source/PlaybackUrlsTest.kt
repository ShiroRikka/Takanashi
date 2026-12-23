package com.github.shirorikka.takanashi.data.source

import org.junit.Assert.assertEquals
import org.junit.Test

/** `/play/<id>` 播放页地址补全 `/index.m3u8` 的兜底规则（issue #9 / #24）。 */
class PlaybackUrlsTest {

    @Test
    fun playPageUrlGetsIndexM3u8Suffix() {
        assertEquals(
            "https://hd.kuktxu.com/play/bW6jL74a/index.m3u8",
            PlaybackUrls.resolve("https://hd.kuktxu.com/play/bW6jL74a"),
        )
    }

    @Test
    fun trailingSlashOnPlayPageIsNormalized() {
        assertEquals(
            "https://hd.kuktxu.com/play/bW6jL74a/index.m3u8",
            PlaybackUrls.resolve("https://hd.kuktxu.com/play/bW6jL74a/"),
        )
    }

    @Test
    fun queryStringIsPreservedAfterIndexM3u8() {
        assertEquals(
            "https://hd.kuktxu.com/play/bW6jL74a/index.m3u8?token=1",
            PlaybackUrls.resolve("https://hd.kuktxu.com/play/bW6jL74a?token=1"),
        )
    }

    @Test
    fun existingStreamUrlsAreReturnedUnchanged() {
        val urls = listOf(
            "https://vip.ffzy-play9.com/20230908/abc/index.m3u8",
            "https://example.com/video.mp4",
            "https://hd.kuktxu.com/share/abc123",
            "https://hd.kuktxu.com/playlist/list/index.m3u8",
            "  https://v15.zuidazym3u8.com/yyv15/202609/27/abc/video/index.m3u8  ",
        )
        urls.forEach { url ->
            val expected = url.trim()
            assertEquals(expected, PlaybackUrls.resolve(url))
        }
    }

    @Test
    fun nonHttpOrMalformedValuesAreReturnedTrimmed() {
        assertEquals("/play/local", PlaybackUrls.resolve("/play/local"))
        assertEquals("ftp://host/play/abc", PlaybackUrls.resolve("ftp://host/play/abc"))
        assertEquals("", PlaybackUrls.resolve("   "))
    }

    @Test
    fun playPageWithDeepPathIsNotRewritten() {
        assertEquals(
            "https://host.example/a/play/abc",
            PlaybackUrls.resolve("https://host.example/a/play/abc"),
        )
    }
}
