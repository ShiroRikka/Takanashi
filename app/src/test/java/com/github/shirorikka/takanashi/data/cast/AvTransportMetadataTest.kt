package com.github.shirorikka.takanashi.data.cast

import org.jupnp.support.contentdirectory.DIDLParser
import org.jupnp.support.model.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * DIDL-Lite 元数据生成：电视端显示标题、http-get 协议信息与当前 URL，
 * XML 转义交给 jUPnP 的 [DIDLParser]，不依赖真实网络。
 */
class AvTransportMetadataTest {

    private val parser = DIDLParser()

    @Test
    fun didlContainsTitleUrlAndHttpGetProtocolInfo() {
        val url = "http://192.168.1.5:8765/r/token/abc/1.m3u8"

        val content = parser.parse(AvTransportMetadata.didl("第01集 · 线路1", url))

        val item = content.items.single()
        assertEquals("第01集 · 线路1", item.title)
        val res = item.firstResource
        assertEquals(url, res.value)
        assertEquals(Protocol.HTTP_GET, res.protocolInfo.protocol)
        assertEquals("http-get:*:application/vnd.apple.mpegurl:*", res.protocolInfo.toString())
    }

    @Test
    fun didlEscapesSpecialCharactersInTitleAndUrl() {
        val title = """第01集 & <线路1> "A" 'B'"""
        val url = "https://a.example/1.m3u8?token=a&b=<c>"

        val content = parser.parse(AvTransportMetadata.didl(title, url))

        val item = content.items.single()
        assertEquals(title, item.title)
        assertEquals(url, item.firstResource.value)
    }

    @Test
    fun didlFallsBackToUrlWhenTitleMissing() {
        val url = "https://a.example/1.mp4"

        val content = parser.parse(AvTransportMetadata.didl(null, url))

        val item = content.items.single()
        assertEquals(url, item.title)
        assertEquals("http-get:*:video/mp4:*", item.firstResource.protocolInfo.toString())
    }

    @Test
    fun didlFallsBackToUrlWhenTitleBlank() {
        val url = "https://a.example/1.mp4"

        val content = parser.parse(AvTransportMetadata.didl("   ", url))

        assertEquals(url, content.items.single().title)
    }

    @Test
    fun didlDeclaresRestrictedVideoItemClass() {
        val content = parser.parse(AvTransportMetadata.didl("第01集", "https://a.example/1.mp4"))

        val item = content.items.single()
        assertEquals("object.item.videoItem", item.clazz.value)
        assertTrue(item.isRestricted)
    }
}
