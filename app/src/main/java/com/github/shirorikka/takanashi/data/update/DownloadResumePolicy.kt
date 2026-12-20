package com.github.shirorikka.takanashi.data.update

/**
 * HTTP Range 断点续传的请求构造与响应判定（纯函数）。
 *
 * 临时文件以 `.part` 区分：已有字节数决定 `Range` 头与响应处置：
 * - 206 Partial Content：`Content-Range` 起始必须等于已有字节数才续写，否则按失败处理；
 * - 200 OK：服务器不支持 Range，丢弃已有字节从头写入；
 * - 416 Range Not Satisfiable：已有 `.part` 与远端不一致，丢弃后从头重下；
 * - 其它状态码：失败（由上层尝试下一个镜像/直连候选）。
 */
object DownloadResumePolicy {

    /** 对已有字节数为 [existingBytes] 的 `.part` 文件构造 `Range` 头；无需 Range 时返回 null。 */
    fun rangeHeader(existingBytes: Long): String? =
        if (existingBytes > 0L) "bytes=$existingBytes-" else null

    /** 解析 `Content-Range: bytes <start>-<end>/<total|*>` 的起始字节；无法解析返回 null。 */
    fun parseContentRangeStart(header: String?): Long? {
        val match = CONTENT_RANGE.matchEntire(header?.trim().orEmpty()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    /** 解析 `Content-Range` 的总字节数；`*` 或无法解析返回 null。 */
    fun parseContentRangeTotal(header: String?): Long? {
        val match = CONTENT_RANGE.matchEntire(header?.trim().orEmpty()) ?: return null
        val total = match.groupValues[3]
        if (total == "*") return null
        return total.toLongOrNull()?.takeIf { it > 0L }
    }

    /** 收到响应后的处置方式。 */
    enum class ResponseDisposition {
        /** 206 且 Content-Range 起始匹配已有字节：追加写入 `.part`。 */
        APPEND_FROM_EXISTING,

        /** 200（不支持 Range）或 416（.part 与远端不一致）：丢弃已有字节从头写入。 */
        RESTART_FROM_ZERO,

        /** 其它状态码或 206 的 Content-Range 不匹配：本候选失败。 */
        FAIL,
    }

    /**
     * 判定响应处置：
     * - 206 仅在 [existingBytes] > 0 且 [contentRangeStart] == [existingBytes] 时续写；
     * - 200 从头写入；
     * - 416 仅在已有 `.part` 时从头重下（无 `.part` 仍 416 说明资产异常，按失败处理）；
     * - 其它一律失败。
     */
    fun decideResponse(
        statusCode: Int,
        existingBytes: Long,
        contentRangeStart: Long?,
    ): ResponseDisposition = when (statusCode) {
        206 -> if (existingBytes > 0L && contentRangeStart == existingBytes) {
            ResponseDisposition.APPEND_FROM_EXISTING
        } else {
            ResponseDisposition.FAIL
        }
        200 -> ResponseDisposition.RESTART_FROM_ZERO
        416 -> if (existingBytes > 0L) ResponseDisposition.RESTART_FROM_ZERO else ResponseDisposition.FAIL
        else -> ResponseDisposition.FAIL
    }

    private val CONTENT_RANGE = Regex("^bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)$", RegexOption.IGNORE_CASE)
}
