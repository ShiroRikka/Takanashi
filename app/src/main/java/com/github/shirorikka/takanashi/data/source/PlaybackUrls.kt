package com.github.shirorikka.takanashi.data.source

/**
 * 播放地址规整兜底（采集站实测，issue #9 / #24）：部分播放源（如金鹰点播
 * `jinyingzy`）返回的分集地址是 `/play/<id>` HTML 播放页，HLS 流位于同路径
 * 下的 `/index.m3u8`（实测追加 `/index.m3u8` 返回 200 `application/vnd.apple.mpegurl`）。
 *
 * 只对 `/play/<单段 id>` 形态的 http(s) 地址补全 `/index.m3u8`；已带扩展名
 * （如 `.m3u8`、`.mp4`）的地址、`/share/<id>` 等无法直接推导的地址原样返回。
 */
object PlaybackUrls {

    private val PLAY_PAGE_PATH = Regex("""/play/[^/]+/?$""")

    /** 把 [rawUrl] 规整为交给播放器/投屏的地址；非 `/play/<id>` 形态原样 trim 返回。 */
    fun resolve(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd <= 0) return trimmed
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        if (scheme != "http" && scheme != "https") return trimmed

        val rest = trimmed.substring(schemeEnd + 3)
        val pathEnd = rest.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
        val authorityAndPath = rest.substring(0, pathEnd)
        val suffix = rest.substring(pathEnd)
        val slash = authorityAndPath.indexOf('/')
        if (slash < 0) return trimmed
        val path = authorityAndPath.substring(slash)
        if (!PLAY_PAGE_PATH.matches(path)) return trimmed
        val normalizedPath = path.trimEnd('/') + "/index.m3u8"
        return "${trimmed.substring(0, schemeEnd)}://${authorityAndPath.substring(0, slash)}$normalizedPath$suffix"
    }
}
