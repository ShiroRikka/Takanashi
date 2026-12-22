package com.github.shirorikka.takanashi.data.speed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 线路测速编排（两阶段探测，纯协程逻辑，不依赖 Android）：
 *
 * - 地址分类：`/share/<id>` 与直链扩展名直接判 [LineSpeedState.Unsupported]，不发请求；
 * - 阶段一预检：全线路并发 [PREFLIGHT_CONCURRENCY]（6），每线路 [LINE_TIMEOUT_MILLIS]（5s）
 *   总超时；2xx 且去 BOM/空白后以 `#EXTM3U` 开头才继续，非 HLS / 无媒体分片 → 不支持；
 *   超时 → 失败·超时；网络异常 / 非 2xx / 重定向超限 / 超 2MB → 失败·无法访问；
 * - 阶段二采样：以线路为并发单位最多 [SAMPLING_CONCURRENCY]（3）条同时；每条线路先首片
 *   （第 0 个分片）后中段（第 `size / 2` 个，`size == 1` 只发一次），首片失败不再请求中段；
 *   每请求 [REQUEST_TIMEOUT_MILLIS]（5s）独立超时；启动耗时 = 首片 TTFB，吞吐 = 中段吞吐；
 * - 渐进回调：每条线路状态变化（预检测试中 → 采样测试中 → 终态）即回调；
 * - 取消：协程取消向上传播，在途请求随 [SpeedProbeClient] 实现同步取消。
 *
 * master playlist（多码率）与 BYTERANGE 绝对起点由 #138 扩展；当前 master 判「不支持测速」，
 * BYTERANGE 不处理起点（start = 0）。
 */
class LineSpeedTestRunner(
    private val client: SpeedProbeClient,
) {
    /**
     * 对 [urls] 全部线路执行一轮测速，返回每条线路的最终状态（下标与 [urls] 对应）。
     * 每条线路状态变化时调用 [onUpdate]（在调用方协程上下文内顺序回调）。
     */
    suspend fun run(
        urls: List<String>,
        onUpdate: (index: Int, state: LineSpeedState) -> Unit = { _, _ -> },
    ): Map<Int, LineSpeedState> = coroutineScope {
        val preflightPermits = Semaphore(PREFLIGHT_CONCURRENCY)
        val samplingPermits = Semaphore(SAMPLING_CONCURRENCY)
        val jobs = urls.mapIndexed { index, rawUrl ->
            async {
                val state = testLine(index, rawUrl, preflightPermits, samplingPermits, onUpdate)
                index to state
            }
        }
        jobs.awaitAll().toMap()
    }

    private suspend fun testLine(
        index: Int,
        rawUrl: String,
        preflightPermits: Semaphore,
        samplingPermits: Semaphore,
        onUpdate: (Int, LineSpeedState) -> Unit,
    ): LineSpeedState {
        val url = resolveLineUrl(rawUrl)
        if (url.isBlank() || isUnsupportedLineUrl(url)) {
            onUpdate(index, LineSpeedState.Unsupported)
            return LineSpeedState.Unsupported
        }
        onUpdate(index, LineSpeedState.Testing(SpeedTestPhase.Preflight))
        val playlist = preflight(url, preflightPermits)
        val segments = when (playlist) {
            is PreflightOutcome.Unsupported -> {
                onUpdate(index, LineSpeedState.Unsupported)
                return LineSpeedState.Unsupported
            }
            is PreflightOutcome.Failed -> {
                val state = LineSpeedState.Failed(playlist.reason)
                onUpdate(index, state)
                return state
            }
            is PreflightOutcome.Ready -> playlist.segments
        }
        onUpdate(index, LineSpeedState.Testing(SpeedTestPhase.Sampling))
        val state = samplingPermits.withPermit { sample(segments) }
        onUpdate(index, state)
        return state
    }

    private suspend fun preflight(url: String, permits: Semaphore): PreflightOutcome =
        permits.withPermit {
            val result = withTimeoutOrNull(LINE_TIMEOUT_MILLIS) { client.fetchPlaylist(url) }
                ?: PlaylistFetchResult.Timeout
            when (result) {
                PlaylistFetchResult.Timeout -> PreflightOutcome.Failed(SpeedTestFailure.Timeout)
                PlaylistFetchResult.Unreachable -> PreflightOutcome.Failed(SpeedTestFailure.Unreachable)
                is PlaylistFetchResult.Success -> when (val parsed = parsePlaylist(result.text, result.finalUrl)) {
                    ParsedPlaylist.NotHls -> PreflightOutcome.Unsupported
                    // master 多码率选择由 #138 扩展；当前版本判不支持
                    ParsedPlaylist.Master -> PreflightOutcome.Unsupported
                    is ParsedPlaylist.Media -> {
                        if (parsed.segments.isEmpty()) {
                            PreflightOutcome.Unsupported
                        } else {
                            PreflightOutcome.Ready(parsed.segments)
                        }
                    }
                }
            }
        }

    private suspend fun sample(segments: List<MediaSegment>): LineSpeedState {
        val first = segments[0]
        val firstResult = probe(first)
        val firstSuccess = firstResult as? SegmentProbeResult.Success
            ?: return LineSpeedState.Failed(firstResult.toFailure())
        val middle = segments[segments.size / 2]
        // size == 1 时中段与首片相同，只发一次请求，复用首片结果
        val middleSuccess = if (middle === first) {
            firstSuccess
        } else {
            val result = probe(middle)
            result as? SegmentProbeResult.Success
                ?: return LineSpeedState.Failed(result.toFailure())
        }
        return LineSpeedState.Success(
            startupMs = firstSuccess.ttfbMs,
            throughputBps = middleSuccess.throughputBps,
            score = lineSpeedScore(firstSuccess.ttfbMs, middleSuccess.throughputBps),
        )
    }

    private suspend fun probe(segment: MediaSegment): SegmentProbeResult {
        val range = ByteRange(
            start = segment.start,
            endExclusive = segment.start + DEFAULT_PROBE_LENGTH_BYTES,
        )
        val result = withTimeoutOrNull(REQUEST_TIMEOUT_MILLIS) {
            client.probeSegment(segment.url, range)
        } ?: SegmentProbeResult.Timeout
        if (result is SegmentProbeResult.Success && result.bytesRead <= 0L) {
            return SegmentProbeResult.Unreachable
        }
        return result
    }

    private sealed interface PreflightOutcome {
        data class Ready(val segments: List<MediaSegment>) : PreflightOutcome
        data object Unsupported : PreflightOutcome
        data class Failed(val reason: SpeedTestFailure) : PreflightOutcome
    }

    companion object {
        /** 阶段一预检全线路并发上限。 */
        const val PREFLIGHT_CONCURRENCY = 6

        /** 阶段二采样同时测速的线路数上限。 */
        const val SAMPLING_CONCURRENCY = 3

        /** 每线路预检总超时（含 master 两跳）。 */
        const val LINE_TIMEOUT_MILLIS = 5_000L

        /** 每个分片采样请求的独立超时。 */
        const val REQUEST_TIMEOUT_MILLIS = 5_000L

        /** 分片采样 `Range` 长度（512KB）；未知分片长度时同样取此值。 */
        const val DEFAULT_PROBE_LENGTH_BYTES = 512L * 1024L
    }
}

private fun SegmentProbeResult.toFailure(): SpeedTestFailure = when (this) {
    SegmentProbeResult.Timeout -> SpeedTestFailure.Timeout
    SegmentProbeResult.Unreachable -> SpeedTestFailure.Unreachable
    is SegmentProbeResult.Success -> SpeedTestFailure.Unreachable
}
