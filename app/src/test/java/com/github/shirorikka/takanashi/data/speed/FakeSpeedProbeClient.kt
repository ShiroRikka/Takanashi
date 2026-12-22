package com.github.shirorikka.takanashi.data.speed

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * 脚本化假 [SpeedProbeClient]：按 URL 查表返回结果，可配置延迟与异常，
 * 记录请求、被取消的请求与最大并发；配合 `runTest` 虚拟时间，不联网、不依赖真实时钟。
 */
internal class FakeSpeedProbeClient(
    private val playlists: Map<String, PlaylistFetchResult> = emptyMap(),
    private val probes: Map<String, SegmentProbeResult> = emptyMap(),
    private val playlistDelays: Map<String, Long> = emptyMap(),
    private val probeDelays: Map<String, Long> = emptyMap(),
    private val playlistFailures: Map<String, Exception> = emptyMap(),
    private val probeFailures: Map<String, Exception> = emptyMap(),
) : SpeedProbeClient {
    val playlistRequests = mutableListOf<String>()
    val probeRequests = mutableListOf<Pair<String, ByteRange>>()
    val cancelledPlaylistRequests = mutableListOf<String>()
    val cancelledProbeRequests = mutableListOf<String>()
    var maxInFlightPlaylists = 0
        private set
    var maxInFlightProbes = 0
        private set
    private var inFlightPlaylists = 0
    private var inFlightProbes = 0

    override suspend fun fetchPlaylist(url: String): PlaylistFetchResult {
        playlistRequests += url
        inFlightPlaylists++
        maxInFlightPlaylists = maxOf(maxInFlightPlaylists, inFlightPlaylists)
        try {
            playlistDelays[url]?.let { delay(it) }
            playlistFailures[url]?.let { throw it }
            return playlists[url] ?: PlaylistFetchResult.Unreachable
        } catch (cause: CancellationException) {
            cancelledPlaylistRequests += url
            throw cause
        } finally {
            inFlightPlaylists--
        }
    }

    override suspend fun probeSegment(url: String, range: ByteRange): SegmentProbeResult {
        probeRequests += url to range
        inFlightProbes++
        maxInFlightProbes = maxOf(maxInFlightProbes, inFlightProbes)
        try {
            probeDelays[url]?.let { delay(it) }
            probeFailures[url]?.let { throw it }
            return probes[url] ?: SegmentProbeResult.Unreachable
        } catch (cause: CancellationException) {
            cancelledProbeRequests += url
            throw cause
        } finally {
            inFlightProbes--
        }
    }
}
