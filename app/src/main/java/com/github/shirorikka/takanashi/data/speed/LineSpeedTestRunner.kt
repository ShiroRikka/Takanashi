package com.github.shirorikka.takanashi.data.speed

import com.github.shirorikka.takanashi.data.source.PlaybackUrls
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
 * - 地址分类：`/share/<id>` 播放页地址直接判 [LineSpeedState.Unsupported]，不发请求；
 *   直链媒体（mp4/flv/…）不做预检，单次 `Range` 512KB 采样（TTFB 作启动耗时、读满或 EOF 算吞吐）；
 * - HLS（M3U8 与 resolve 后的 PLAY）：
 * - 阶段一预检：全线路并发 [PREFLIGHT_CONCURRENCY]（6），每线路 [LINE_TIMEOUT_MILLIS]（5s）
 *   总超时（含 master 两跳）；2xx 且去 BOM/空白后以 `#EXTM3U` 开头才继续，非 HLS / 无媒体分片 → 不支持；
 *   master 播放列表选 `BANDWIDTH` 最高变体（全部缺可解析 `BANDWIDTH` 时取第一个有效变体），
 *   对选中变体 URI 再请求媒体列表（相对地址按最终 URL 解析），两次请求共用 5s 预算；
 *   无有效变体或变体仍非媒体列表 → 不支持；超时 → 失败·超时；
 *   网络异常 / 非 2xx / 重定向上限 / 超 2MB → 失败·无法访问；
 * - 阶段二采样：以线路为并发单位最多 [SAMPLING_CONCURRENCY]（3）条同时；每条线路先首片
 *   （第 0 个分片）后中段（第 `size / 2` 个，`size == 1` 只发一次），首片失败不再请求中段；
 *   每请求 [REQUEST_TIMEOUT_MILLIS]（5s）独立超时；启动耗时 = 首片 TTFB，吞吐 = 中段吞吐；
 *   分片 `Range` 起点为 `#EXT-X-BYTERANGE` 绝对起点（无 BYTERANGE 为 0），长度
 *   `min(512KB, 分片长度)`，长度未知取 512KB；
 * - 仅 master `#EXT-X-STREAM-INF` 给出选中变体 `BANDWIDTH` 时记录 `bandwidthBps` 与 `resolution`，
 *   并启用防卡顿护栏评分；
 * - 渐进回调：每条线路状态变化（预检测试中 → 采样测试中 → 终态）即回调；
 * - 取消：协程取消向上传播，在途请求随 [SpeedProbeClient] 实现同步取消。
 */
open class LineSpeedTestRunner(
    private val client: SpeedProbeClient,
) {
    /**
     * 对 [urls] 全部线路执行一轮测速，返回每条线路的最终状态（下标与 [urls] 对应）。
     * 每条线路状态变化时调用 [onUpdate]（在调用方协程上下文内顺序回调）。
     */
    open suspend fun run(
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
        val url = PlaybackUrls.resolve(rawUrl)
        if (url.isBlank() || isSharePageLineUrl(url)) {
            onUpdate(index, LineSpeedState.Unsupported)
            return LineSpeedState.Unsupported
        }
        if (isDirectMediaUrl(url)) {
            onUpdate(index, LineSpeedState.Testing(SpeedTestPhase.Sampling))
            val state = samplingPermits.withPermit { sampleDirect(url) }
            onUpdate(index, state)
            return state
        }
        onUpdate(index, LineSpeedState.Testing(SpeedTestPhase.Preflight))
        val playlist = preflight(url, preflightPermits)
        val ready = when (playlist) {
            is PreflightOutcome.Unsupported -> {
                onUpdate(index, LineSpeedState.Unsupported)
                return LineSpeedState.Unsupported
            }
            is PreflightOutcome.Failed -> {
                val state = LineSpeedState.Failed(playlist.reason)
                onUpdate(index, state)
                return state
            }
            is PreflightOutcome.Ready -> playlist
        }
        onUpdate(index, LineSpeedState.Testing(SpeedTestPhase.Sampling))
        val state = samplingPermits.withPermit {
            sample(ready.segments, ready.bandwidthBps, ready.resolution)
        }
        onUpdate(index, state)
        return state
    }

    private suspend fun preflight(url: String, permits: Semaphore): PreflightOutcome =
        permits.withPermit {
            withTimeoutOrNull(LINE_TIMEOUT_MILLIS) { preflightWithinBudget(url) }
                ?: PreflightOutcome.Failed(SpeedTestFailure.Timeout)
        }

    /** 预检本体（含 master 两跳）；外层 `withTimeoutOrNull` 保证两跳共用 5s 预算。 */
    private suspend fun preflightWithinBudget(url: String): PreflightOutcome {
        val first = fetchPlaylistOrFailure(url)
        return when (first) {
            is PlaylistFetchResult.Timeout -> PreflightOutcome.Failed(SpeedTestFailure.Timeout)
            is PlaylistFetchResult.Unreachable -> PreflightOutcome.Failed(SpeedTestFailure.Unreachable)
            is PlaylistFetchResult.Success -> when (val parsed = parsePlaylist(first.text, first.finalUrl)) {
                ParsedPlaylist.NotHls -> PreflightOutcome.Unsupported
                is ParsedPlaylist.Master -> preflightMasterVariant(parsed)
                is ParsedPlaylist.Media -> mediaOutcome(parsed.segments)
            }
        }
    }

    private suspend fun preflightMasterVariant(master: ParsedPlaylist.Master): PreflightOutcome {
        val variant = selectMasterVariant(master) ?: return PreflightOutcome.Unsupported
        val result = fetchPlaylistOrFailure(variant.url)
        return when (result) {
            is PlaylistFetchResult.Timeout -> PreflightOutcome.Failed(SpeedTestFailure.Timeout)
            is PlaylistFetchResult.Unreachable -> PreflightOutcome.Failed(SpeedTestFailure.Unreachable)
            is PlaylistFetchResult.Success -> {
                val parsed = parsePlaylist(result.text, result.finalUrl)
                if (parsed !is ParsedPlaylist.Media) {
                    PreflightOutcome.Unsupported
                } else {
                    // parsePlaylist 已保证缺 BANDWIDTH 的变体不记录 resolution
                    mediaOutcome(
                        segments = parsed.segments,
                        bandwidthBps = variant.bandwidthBps,
                        resolution = variant.resolution,
                    )
                }
            }
        }
    }

    private suspend fun fetchPlaylistOrFailure(url: String): PlaylistFetchResult =
        try {
            client.fetchPlaylist(url)
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            PlaylistFetchResult.Unreachable
        }

    private fun mediaOutcome(
        segments: List<MediaSegment>,
        bandwidthBps: Long? = null,
        resolution: String? = null,
    ): PreflightOutcome = if (segments.isEmpty()) {
        PreflightOutcome.Unsupported
    } else {
        PreflightOutcome.Ready(segments = segments, bandwidthBps = bandwidthBps, resolution = resolution)
    }

    private suspend fun sample(
        segments: List<MediaSegment>,
        bandwidthBps: Long?,
        resolution: String?,
    ): LineSpeedState {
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
            score = lineSpeedScore(firstSuccess.ttfbMs, middleSuccess.throughputBps, bandwidthBps),
            resolution = resolution,
            bandwidthBps = bandwidthBps,
        )
    }

    /** 直链媒体单次探测：`Range: bytes=0-512KB`，TTFB 作启动耗时，读取吞吐作吞吐。 */
    private suspend fun sampleDirect(url: String): LineSpeedState {
        val range = ByteRange(start = 0L, endExclusive = DEFAULT_PROBE_LENGTH_BYTES)
        val result = withTimeoutOrNull(REQUEST_TIMEOUT_MILLIS) {
            probeSegmentOrFailure(url, range)
        } ?: SegmentProbeResult.Timeout
        val success = result as? SegmentProbeResult.Success
        if (success == null) return LineSpeedState.Failed(result.toFailure())
        if (success.bytesRead <= 0L) return LineSpeedState.Failed(SpeedTestFailure.Unreachable)
        return LineSpeedState.Success(
            startupMs = success.ttfbMs,
            throughputBps = success.throughputBps,
            score = lineSpeedScore(success.ttfbMs, success.throughputBps, bandwidthBps = null),
        )
    }

    private suspend fun probe(segment: MediaSegment): SegmentProbeResult {
        val lengthBytes = segment.length
            ?.takeIf { it > 0L }
            ?.let { minOf(DEFAULT_PROBE_LENGTH_BYTES, it) }
            ?: DEFAULT_PROBE_LENGTH_BYTES
        val range = ByteRange(
            start = segment.start,
            endExclusive = segment.start + lengthBytes,
        )
        val result = withTimeoutOrNull(REQUEST_TIMEOUT_MILLIS) {
            probeSegmentOrFailure(segment.url, range)
        } ?: SegmentProbeResult.Timeout
        if (result is SegmentProbeResult.Success && result.bytesRead <= 0L) {
            return SegmentProbeResult.Unreachable
        }
        return result
    }

    private suspend fun probeSegmentOrFailure(url: String, range: ByteRange): SegmentProbeResult =
        try {
            client.probeSegment(url, range)
        } catch (cause: CancellationException) {
            throw cause
        } catch (cause: Exception) {
            SegmentProbeResult.Unreachable
        }

    private sealed interface PreflightOutcome {
        data class Ready(
            val segments: List<MediaSegment>,
            val bandwidthBps: Long? = null,
            val resolution: String? = null,
        ) : PreflightOutcome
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
