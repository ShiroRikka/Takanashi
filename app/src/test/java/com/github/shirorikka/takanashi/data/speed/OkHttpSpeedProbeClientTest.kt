package com.github.shirorikka.takanashi.data.speed

import com.github.shirorikka.takanashi.data.cast.LocalRelayProxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * [OkHttpSpeedProbeClient] 测试：沿用 [OkHttpSourceApiTest] 的 OkHttp `Interceptor`
 * 假响应模式（不引 MockWebServer），覆盖请求头（Android UA + origin Referer + Accept）、
 * `Range`、最终响应 URL 上报与相对解析、200 忽略 Range 读满 512KB 即停、0 字节判无法访问、
 * 默认客户端超时/并发配置与协程取消同步取消底层 Call。
 */
class OkHttpSpeedProbeClientTest {

    private fun fakeClient(
        handler: (Request) -> Response,
    ): Pair<OkHttpClient, MutableList<Request>> {
        val captured = mutableListOf<Request>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                captured += chain.request()
                handler(chain.request())
            }
            .build()
        return client to captured
    }

    private fun response(
        request: Request,
        code: Int,
        body: String = "",
        contentType: String = "application/vnd.apple.mpegurl",
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message(if (code == 200) "OK" else "ERR")
        .body(body.toResponseBody(contentType.toMediaType()))
        .build()

    @Test
    fun fetchPlaylistSendsAndroidUaOriginRefererAndAcceptWithoutCookie() = runBlocking {
        val (client, captured) = fakeClient { request ->
            response(request, 200, "#EXTM3U\n#EXTINF:1,\nseg.ts\n")
        }
        val url = "https://cdn.example:8443/live/path/index.m3u8?token=abc#frag"

        val result = OkHttpSpeedProbeClient(client).fetchPlaylist(url)

        assertTrue(result is PlaylistFetchResult.Success)
        val request = captured.single()
        assertEquals("GET", request.method)
        assertEquals(LocalRelayProxy.BROWSER_USER_AGENT, request.header("User-Agent"))
        assertEquals("https://cdn.example:8443/", request.header("Referer"))
        assertEquals("*/*", request.header("Accept"))
        assertEquals(null, request.header("Cookie"))
    }

    @Test
    fun fetchPlaylistReportsFinalResponseUrlAndResolvesRelativeUrisAgainstIt() = runBlocking {
        val startUrl = "https://origin.example/start/index.m3u8"
        val finalUrl = "https://other.example/final/dir/index.m3u8"
        val captured = mutableListOf<Request>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val request = chain.request()
                captured += request
                // 应用拦截器在 OkHttp 重定向跟随之外：直接构造「已跟随重定向后」的最终响应
                // （request 为最终 URL）；重定向跟随开关由 defaultClient 测试断言
                val finalRequest = request.newBuilder().url(finalUrl).build()
                Response.Builder()
                    .request(finalRequest)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        ("#EXTM3U\n#EXTINF:4,\nseg0.ts\n#EXTINF:4,\nseg1.ts\n")
                            .toResponseBody("application/vnd.apple.mpegurl".toMediaType()),
                    )
                    .build()
            }
            .build()

        val result = OkHttpSpeedProbeClient(client).fetchPlaylist(startUrl)

        val success = result as PlaylistFetchResult.Success
        assertEquals(finalUrl, success.finalUrl)
        assertEquals(startUrl, captured.single().url.toString())
        val parsed = parsePlaylist(success.text, success.finalUrl) as ParsedPlaylist.Media
        assertEquals(
            listOf(
                "https://other.example/final/dir/seg0.ts",
                "https://other.example/final/dir/seg1.ts",
            ),
            parsed.segments.map { it.url },
        )
    }

    @Test
    fun defaultClientFollowsRedirectsWithFiveSecondTimeoutsAndNoRetry() {
        val client = OkHttpSpeedProbeClient.defaultClient()

        assertTrue(client.followRedirects)
        assertTrue(client.followSslRedirects)
        assertEquals(5_000, client.connectTimeoutMillis)
        assertEquals(5_000, client.readTimeoutMillis)
        assertEquals(5_000, client.writeTimeoutMillis)
        assertEquals(5_000, client.callTimeoutMillis)
        assertEquals(false, client.retryOnConnectionFailure)
    }

    @Test
    fun defaultClientDispatcherSupportsSixConcurrentPreflightRequestsPerHost() {
        val client = OkHttpSpeedProbeClient.defaultClient()

        assertTrue(
            "maxRequestsPerHost should allow preflight concurrency 6",
            client.dispatcher.maxRequestsPerHost >= LineSpeedTestRunner.PREFLIGHT_CONCURRENCY,
        )
        assertTrue(
            "maxRequests should allow preflight concurrency 6",
            client.dispatcher.maxRequests >= LineSpeedTestRunner.PREFLIGHT_CONCURRENCY,
        )
    }

    @Test
    fun fetchPlaylistRejectsOversizedTextAndNon2xx() = runBlocking {
        val (oversizedClient, _) = fakeClient { request ->
            response(request, 200, "#EXTM3U\n" + "a".repeat(2 * 1024 * 1024 + 10))
        }
        assertEquals(
            PlaylistFetchResult.Unreachable,
            OkHttpSpeedProbeClient(oversizedClient).fetchPlaylist("https://cdn.example/big.m3u8"),
        )

        val (errorClient, _) = fakeClient { request -> response(request, 404, "not found") }
        assertEquals(
            PlaylistFetchResult.Unreachable,
            OkHttpSpeedProbeClient(errorClient).fetchPlaylist("https://cdn.example/404.m3u8"),
        )
    }

    @Test
    fun coroutineCancellationCancelsInFlightPlaylistCall() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val callRef = AtomicReference<Call>()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                callRef.set(chain.call())
                started.countDown()
                try {
                    // 阻塞拦截器直到测试确认已取消并放行；await 仅作防挂死护栏，不断言耗时
                    release.await(5, TimeUnit.SECONDS)
                    throw IOException("Canceled")
                } finally {
                    finished.countDown()
                }
            }
            .build()
        val url = "https://cdn.example/slow.m3u8"
        var result: PlaylistFetchResult? = null
        val job = launch(Dispatchers.Default) {
            result = OkHttpSpeedProbeClient(client).fetchPlaylist(url)
        }
        try {
            assertTrue("in-flight call should start", started.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()

            // 协程取消经 invokeOnCancellation 同步取消底层 OkHttp Call，拦截器阻塞也不影响取消完成
            assertTrue("in-flight OkHttp Call should be canceled", callRef.get().isCanceled())
            assertTrue(job.isCancelled)
            assertNull(result)
        } finally {
            release.countDown()
        }
        assertTrue("interceptor should finish", finished.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun probeSegmentSendsRangeHeaderAndReturnsBytesAndThroughput() = runBlocking {
        val (client, captured) = fakeClient { request ->
            response(
                request,
                206,
                "x".repeat(512 * 1024),
                contentType = "video/mp2t",
            )
        }
        val range = ByteRange(start = 0, endExclusive = 512L * 1024)

        val result = OkHttpSpeedProbeClient(client)
            .probeSegment("https://cdn.example/a/seg0.ts?k=v", range)

        val success = result as SegmentProbeResult.Success
        assertEquals(512L * 1024, success.bytesRead)
        assertTrue(success.ttfbMs >= 0)
        assertTrue(success.throughputBps > 0)
        val request = captured.single()
        assertEquals("bytes=0-524287", request.header("Range"))
        assertEquals(LocalRelayProxy.BROWSER_USER_AGENT, request.header("User-Agent"))
        assertEquals("https://cdn.example/", request.header("Referer"))
        assertEquals("*/*", request.header("Accept"))
    }

    @Test
    fun probeSegmentStopsAt512KbWhenServerIgnoresRangeWith200() = runBlocking {
        var bytesServed = 0L
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val total = 4L * 1024 * 1024
                val source: Source = object : Source {
                    private var remaining = total
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (remaining <= 0) return -1
                        val toRead = minOf(remaining, byteCount, 64 * 1024)
                        sink.write(ByteArray(toRead.toInt()) { 1 })
                        remaining -= toRead
                        bytesServed += toRead
                        return toRead
                    }

                    override fun timeout() = okio.Timeout.NONE
                    override fun close() = Unit
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(object : okhttp3.ResponseBody() {
                        override fun contentType() = "video/mp2t".toMediaType()
                        override fun contentLength() = total
                        override fun source(): okio.BufferedSource = source.buffer()
                    })
                    .build()
            }
            .build()

        val result = OkHttpSpeedProbeClient(client)
            .probeSegment("https://cdn.example/seg0.ts", ByteRange(0, 512L * 1024))

        val success = result as SegmentProbeResult.Success
        assertEquals(512L * 1024, success.bytesRead)
        assertTrue("should read the full 512KB sample, served=$bytesServed", bytesServed >= 512L * 1024)
        assertTrue(
            "should stop near 512KB, served=$bytesServed",
            bytesServed <= 512L * 1024 + 64 * 1024,
        )
    }

    @Test
    fun probeSegmentWithZeroBytesIsUnreachable() = runBlocking {
        val (client, _) = fakeClient { request -> response(request, 200, "", contentType = "video/mp2t") }

        val result = OkHttpSpeedProbeClient(client)
            .probeSegment("https://cdn.example/empty.ts", ByteRange(0, 512L * 1024))

        assertEquals(SegmentProbeResult.Unreachable, result)
    }

    @Test
    fun probeSegmentNon2xxOrNetworkErrorIsUnreachable() = runBlocking {
        val (notFound, _) = fakeClient { request -> response(request, 404, "nope") }
        assertEquals(
            SegmentProbeResult.Unreachable,
            OkHttpSpeedProbeClient(notFound).probeSegment("https://cdn.example/404.ts", ByteRange(0, 512L * 1024)),
        )

        val (ioError, _) = fakeClient { throw IOException("boom") }
        assertEquals(
            SegmentProbeResult.Unreachable,
            OkHttpSpeedProbeClient(ioError).probeSegment("https://cdn.example/io.ts", ByteRange(0, 512L * 1024)),
        )
    }
}
