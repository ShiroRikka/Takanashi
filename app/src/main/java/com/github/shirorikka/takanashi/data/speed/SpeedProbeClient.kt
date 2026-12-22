package com.github.shirorikka.takanashi.data.speed

/** 分片探测字节区间 `[start, end)`（半开区间，对应 HTTP `Range: bytes=start-(end-1)`）。 */
data class ByteRange(val start: Long, val endExclusive: Long) {
    /** 请求长度（字节）。 */
    val length: Long get() = endExclusive - start

    /** 对应的 `Range` 请求头值。 */
    fun toHeaderValue(): String = "bytes=$start-${endExclusive - 1}"
}

/** 播放列表预检结果（纯数据）。 */
sealed interface PlaylistFetchResult {
    /** 2xx 响应文本（已按 2MB 上限截断校验）与跟随重定向后的最终 URL。 */
    data class Success(val text: String, val finalUrl: String) : PlaylistFetchResult
    data object Timeout : PlaylistFetchResult
    data object Unreachable : PlaylistFetchResult
}

/** 分片探测结果（纯数据）：启动耗时取首片 [ttfbMs]，吞吐取中段片 [throughputBps]。 */
sealed interface SegmentProbeResult {
    data class Success(
        val ttfbMs: Long,
        val throughputBps: Long,
        val bytesRead: Long,
    ) : SegmentProbeResult
    data object Timeout : SegmentProbeResult
    data object Unreachable : SegmentProbeResult
}

/**
 * 线路测速的网络接缝：播放列表预检与分片采样两个纯数据操作。
 * 生产实现为 [OkHttpSpeedProbeClient]；测试注入脚本化假实现，不联网、不依赖真实时钟。
 */
interface SpeedProbeClient {
    suspend fun fetchPlaylist(url: String): PlaylistFetchResult

    suspend fun probeSegment(url: String, range: ByteRange): SegmentProbeResult
}
