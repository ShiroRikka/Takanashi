// SPDX-License-Identifier: GPL-3.0-only
package com.github.shirorikka.takanashi.data.hls

import java.net.URI

/**
 * [HlsAdFilter] 的过滤结果：过滤后的播放列表文本与删除的媒体分片数。
 *
 * `removedSegments` 统计被删掉的媒体分片块数（关键词命中的广告分片 + CUE 区间内丢弃的分片）；
 * fail-open（未启用、非播放列表、master、守卫触发、异常）时恒为 0。
 */
data class FilterResult(val text: String, val removedSegments: Int)

/**
 * HLS 播放列表广告过滤纯函数：按内置关键词与 CUE 状态机删除广告分片。
 *
 * 纯函数：无 Android 依赖、无 I/O、不联网、不做代理改写；本机播放与中转投屏共用这一份实现。
 * 任何无法安全处理的情况都 fail-open（返回原文且计数 0），绝不把可播流改坏。
 */
object HlsAdFilter {

    private const val BOM = '\uFEFF'
    private const val REPLACEMENT_CHAR = '\uFFFD'

    /** `/ad/`、`/ads/`：要求路径里的独立分段（大小写不敏感）。 */
    private val SEGMENT_KEYWORDS = listOf("ad", "ads")

    /** 其余关键词：对解析后的路径做小写子串匹配。 */
    private val SUBSTRING_KEYWORDS = listOf("sponsor", "advert", "advertisement", "/adjump", "redtraffic")

    /**
     * 过滤 [text]（UTF-8 解码后的 m3u8 文本），返回过滤结果与删除计数。
     *
     * @param baseUrl 播放列表的最终 URL（跟随重定向后），用于解析相对分片 URI。
     * @param enabled false 时原样返回（计数 0）。
     */
    fun filterWithResult(text: String, baseUrl: String, enabled: Boolean = true): FilterResult {
        if (!enabled) return FilterResult(text, 0)
        return try {
            filterInternal(text, baseUrl)
        } catch (_: Exception) {
            // fail-open：任何内部异常都返回原文，计数 0。
            FilterResult(text, 0)
        }
    }

    /** [filterWithResult] 的便捷形式，只返回过滤后的文本。 */
    fun filter(text: String, baseUrl: String, enabled: Boolean = true): String =
        filterWithResult(text, baseUrl, enabled).text

    private fun filterInternal(text: String, baseUrl: String): FilterResult {
        // 守卫 3：非合法 UTF-8 文本（严格解码失败会留下替换字符，或 String 含不成对代理项）。
        if (!isEncodableUtf8(text)) return FilterResult(text, 0)

        val hasBom = text.startsWith(BOM)
        val body = if (hasBom) text.substring(1) else text
        // 去 BOM/空白后不以 #EXTM3U 开头：不是 HLS 播放列表，原样返回。
        if (!body.trimStart().startsWith("#EXTM3U")) return FilterResult(text, 0)

        val lines = tokenize(body)
        // master playlist（含 #EXT-X-STREAM-INF）原样透传。
        if (lines.any { isMasterTag(it.content) }) return FilterResult(text, 0)

        // 守卫 1 / 2：删分片会让隐式 IV 或后续 BYTERANGE 偏移错位，整体跳过。
        if (hasAes128WithoutExplicitIv(lines)) return FilterResult(text, 0)
        if (hasByteRangeWithoutOffset(lines)) return FilterResult(text, 0)

        val output = StringBuilder()
        if (hasBom) output.append(BOM)

        val pending = ArrayList<Line>()
        var inCue = false
        var keptSegments = 0
        var removedSegments = 0
        var changed = false

        fun flushPending() {
            for (line in pending) {
                output.append(line.content).append(line.ending)
            }
            pending.clear()
        }

        for (line in lines) {
            val trimmed = line.content.trim()

            if (pending.isNotEmpty()) {
                val completesByterange = pending.size == 1 && tagName(trimmed) == "#EXT-X-BYTERANGE"
                val isUriLine = trimmed.isNotEmpty() && !trimmed.startsWith("#")
                if (completesByterange) {
                    pending.add(line)
                    continue
                }
                if (isUriLine) {
                    // 分片块完成：#EXTINF + 可选（显式 @offset 的）#EXT-X-BYTERANGE + URI
                    if (inCue || isAdUri(trimmed, baseUrl)) {
                        removedSegments++
                        changed = true
                    } else {
                        keptSegments++
                        flushPending()
                        output.append(line.content).append(line.ending)
                    }
                    pending.clear()
                    continue
                }
                // 分片块被其它行打断：原样保留已挂起的标签，再按普通行处理。
                flushPending()
            }

            when {
                trimmed.isEmpty() -> output.append(line.content).append(line.ending)
                trimmed.startsWith("#") -> {
                    when {
                        isCueOut(trimmed) -> {
                            inCue = true
                            changed = true
                        }
                        isCueIn(trimmed) -> {
                            inCue = false
                            changed = true
                        }
                        trimmed.startsWith("#EXTINF:") -> pending.add(line)
                        else -> output.append(line.content).append(line.ending)
                    }
                }
                else -> output.append(line.content).append(line.ending)
            }
        }
        flushPending()

        // 守卫 4：过滤后没有任何媒体分片（含未闭合 CUE 丢到结尾）→ 返回原文。
        if (keptSegments == 0) return FilterResult(text, 0)
        if (!changed) return FilterResult(text, 0)
        return FilterResult(output.toString(), removedSegments)
    }

    private class Line(val content: String, val ending: String)

    /** 按行切分并保留每行自己的换行符（CRLF / LF / CR / 无），输出可原样还原行尾风格。 */
    private fun tokenize(text: String): List<Line> {
        val lines = ArrayList<Line>()
        var index = 0
        while (index < text.length) {
            var end = index
            while (end < text.length && text[end] != '\n' && text[end] != '\r') end++
            val content = text.substring(index, end)
            val ending: String
            if (end >= text.length) {
                ending = ""
            } else if (text[end] == '\r' && end + 1 < text.length && text[end + 1] == '\n') {
                ending = "\r\n"
                end += 2
            } else {
                ending = text[end].toString()
                end += 1
            }
            lines.add(Line(content, ending))
            index = end
        }
        return lines
    }

    private fun tagName(trimmed: String): String =
        if (trimmed.startsWith("#")) trimmed.substringBefore(':') else ""

    private fun isMasterTag(content: String): Boolean =
        content.trim().startsWith("#EXT-X-STREAM-INF")

    private fun isCueOut(trimmed: String): Boolean = trimmed.startsWith("#EXT-X-CUE-OUT")

    private fun isCueIn(trimmed: String): Boolean = trimmed.startsWith("#EXT-X-CUE-IN")

    /** 守卫 1：存在 `METHOD=AES-128` 且该 `#EXT-X-KEY` 无显式 `IV=`。 */
    private fun hasAes128WithoutExplicitIv(lines: List<Line>): Boolean = lines.any { line ->
        val trimmed = line.content.trim()
        if (tagName(trimmed) != "#EXT-X-KEY") return@any false
        val attributes = parseAttributes(trimmed.substringAfter(':', ""))
        val method = attributes["METHOD"] ?: return@any false
        if (!method.equals("AES-128", ignoreCase = true)) return@any false
        attributes["IV"].isNullOrEmpty()
    }

    /** 守卫 2：存在省略 `@offset` 的 `#EXT-X-BYTERANGE`。 */
    private fun hasByteRangeWithoutOffset(lines: List<Line>): Boolean = lines.any { line ->
        val trimmed = line.content.trim()
        if (tagName(trimmed) != "#EXT-X-BYTERANGE") return@any false
        val value = trimmed.substringAfter(':', "").trim()
        val at = value.indexOf('@')
        at < 0 || value.substring(at + 1).trim().isEmpty()
    }

    /** 解析 HLS 属性列表（逗号分隔、值可带引号）。属性名统一大写。 */
    private fun parseAttributes(raw: String): Map<String, String> {
        val result = HashMap<String, String>()
        val parts = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        for (ch in raw) {
            when {
                ch == '"' -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }
                ch == ',' && !inQuotes -> {
                    parts.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) parts.add(current.toString())
        for (part in parts) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim().uppercase()
            val rawValue = part.substring(eq + 1).trim()
            val value = if (rawValue.length >= 2 && rawValue.startsWith('"') && rawValue.endsWith('"')) {
                rawValue.substring(1, rawValue.length - 1)
            } else {
                rawValue
            }
            result[name] = value.trim()
        }
        return result
    }

    /**
     * 判断分片 URI 行是否为广告分片：按 [baseUrl] 解析为绝对地址后**只匹配路径**（不含 query），
     * 大小写不敏感；解析失败保留原行、不匹配。
     */
    private fun isAdUri(uriLine: String, baseUrl: String): Boolean {
        val path = resolvePath(uriLine, baseUrl) ?: return false
        val lowerPath = path.lowercase()
        if (SUBSTRING_KEYWORDS.any { lowerPath.contains(it) }) return true
        val segments = lowerPath.split('/')
        return SEGMENT_KEYWORDS.any { keyword -> segments.any { it == keyword } }
    }

    private fun resolvePath(reference: String, baseUrl: String): String? {
        val trimmed = reference.trim()
        if (trimmed.isEmpty()) return null
        return try {
            val resolved = URI(baseUrl).resolve(trimmed)
            val path = resolved.rawPath ?: resolved.path
            path?.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 校验文本可编码为合法 UTF-8：不接受替换字符（解码失败残留）与不成对的代理项。
     */
    private fun isEncodableUtf8(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            when {
                ch == REPLACEMENT_CHAR -> return false
                ch.isHighSurrogate() -> {
                    if (index + 1 >= text.length || !text[index + 1].isLowSurrogate()) return false
                    index += 2
                    continue
                }
                ch.isLowSurrogate() -> return false
            }
            index++
        }
        return true
    }
}
