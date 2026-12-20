package com.github.shirorikka.takanashi.data.cast

import org.jupnp.support.contentdirectory.DIDLParser
import org.jupnp.support.model.DIDLContent
import org.jupnp.support.model.Protocol
import org.jupnp.support.model.ProtocolInfo
import org.jupnp.support.model.Res
import org.jupnp.support.model.item.VideoItem

/**
 * AVTransport 的 DIDL-Lite 元数据生成（纯逻辑，可在 JVM 单测）。
 *
 * 元数据含媒体标题、`http-get` 协议信息与当前 URL；XML 转义由 jUPnP 的
 * [DIDLParser] 完成，不手工拼接。
 */
internal object AvTransportMetadata {

    private const val ITEM_ID = "1"
    private const val PARENT_ID = "0"
    private const val DEFAULT_MIME = "video/mp4"
    private const val M3U8_MIME = "application/vnd.apple.mpegurl"

    /**
     * @param title 电视上显示的媒体名；null 或空白时回退为 [url]。
     * @param url 推给电视的媒体地址（直投是播放源地址，中转投屏是代理地址）。
     * @return DIDL-Lite XML 字符串，可直接作为 `CurrentURIMetaData`。
     */
    fun didl(title: String?, url: String): String {
        val shownTitle = title?.takeIf { it.isNotBlank() } ?: url
        val protocolInfo = ProtocolInfo(
            Protocol.HTTP_GET,
            ProtocolInfo.WILDCARD,
            mimeTypeFor(url),
            ProtocolInfo.WILDCARD,
        )
        // restricted=1 与旧库一致：多数电视不检查该属性，但部分严格实现要求只读资源
        val item = VideoItem(ITEM_ID, PARENT_ID, shownTitle, "", Res(protocolInfo, null, url))
        item.setRestricted(true)
        val content = DIDLContent().addItem(item)
        return DIDLParser().generate(content)
    }

    /**
     * 只按 URL 路径后缀猜 MIME：HLS（m3u8）用标准 MIME，其余统一给通用
     * video/mp4（与旧库行为一致，电视端大多按扩展名/内容嗅探，不依赖此处）。
     */
    private fun mimeTypeFor(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return if (path.endsWith(".m3u8") || path.endsWith(".m3u")) M3U8_MIME else DEFAULT_MIME
    }
}
