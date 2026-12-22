package com.github.shirorikka.takanashi.data.speed

import com.github.shirorikka.takanashi.data.cast.LocalRelayProxy
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * [SpeedProbeClient] 的生产实现：OkHttp 异步 enqueue 发起请求，协程取消时同步取消
 * 底层 Call；不经过本机代理、不自动重试。
 *
 * 请求头沿用 [LocalRelayProxy] 媒体请求规则：Android Chrome UA
 * （[LocalRelayProxy.BROWSER_USER_AGENT]）+ `Referer` 为请求 URL 的 origin
 * （`scheme://host[:port]/`）+ `Accept` 通配类型，不带 Cookie。跟随重定向最多 20 次
 * （OkHttp 默认）。
 *
 * 超时：客户端配置 5s 连接/读取/写入/整体调用超时；整体超时按「超时」归类，
 * 其他网络异常 / 非 2xx / 重定向超限 / 超 2MB / 0 字节按「无法访问」归类。
 */
class OkHttpSpeedProbeClient(
    private val client: OkHttpClient = defaultClient(),
) : SpeedProbeClient {

    override suspend fun fetchPlaylist(url: String): PlaylistFetchResult =
        suspendCancellableCoroutine { continuation ->
            val request = try {
                mediaRequest(url)
            } catch (cause: IllegalArgumentException) {
                continuation.resume(PlaylistFetchResult.Unreachable)
                return@suspendCancellableCoroutine
            }
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(failureOf(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = response.use { result ->
                        try {
                            if (!result.isSuccessful) {
                                PlaylistFetchResult.Unreachable
                            } else {
                                val body = result.body
                                if (body == null) {
                                    PlaylistFetchResult.Unreachable
                                } else {
                                    val bytes = readCapped(body, MAX_PLAYLIST_BYTES)
                                    if (bytes == null) {
                                        PlaylistFetchResult.Unreachable
                                    } else {
                                        PlaylistFetchResult.Success(
                                            text = bytes.toString(Charsets.UTF_8),
                                            finalUrl = result.request.url.toString(),
                                        )
                                    }
                                }
                            }
                        } catch (cause: InterruptedIOException) {
                            failureOf(cause)
                        } catch (cause: IOException) {
                            PlaylistFetchResult.Unreachable
                        }
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }

    override suspend fun probeSegment(url: String, range: ByteRange): SegmentProbeResult =
        suspendCancellableCoroutine { continuation ->
            val request = try {
                mediaRequest(url, range)
            } catch (cause: IllegalArgumentException) {
                continuation.resume(SegmentProbeResult.Unreachable)
                return@suspendCancellableCoroutine
            }
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            val startedAtNanos = System.nanoTime()
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(probeFailureOf(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = response.use { result ->
                        try {
                            if (!result.isSuccessful) {
                                SegmentProbeResult.Unreachable
                            } else {
                                val body = result.body
                                if (body == null) {
                                    SegmentProbeResult.Unreachable
                                } else {
                                    readProbe(body, startedAtNanos)
                                }
                            }
                        } catch (cause: InterruptedIOException) {
                            probeFailureOf(cause)
                        } catch (cause: IOException) {
                            SegmentProbeResult.Unreachable
                        }
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }

    /**
     * 流式读取响应体直到读满 [MAX_PROBE_BYTES] 或 EOF；服务端忽略 Range 返回 200 时
     * 同样读满 512KB 即停并关闭连接（由 `response.use` 关闭底层流）。
     * TTFB = 请求发出到首字节；吞吐 = 实际读取字节 ÷（读完时刻 − 首字节时刻）。
     */
    private fun readProbe(body: ResponseBody, startedAtNanos: Long): SegmentProbeResult {
        val source = body.source()
        val buffer = Buffer()
        var firstByteAtNanos = -1L
        var totalRead = 0L
        val chunk = ByteArray(READ_CHUNK_BYTES)
        while (totalRead < MAX_PROBE_BYTES) {
            val toRead = minOf(chunk.size.toLong(), MAX_PROBE_BYTES - totalRead).toInt()
            val read = source.read(buffer, toRead.toLong())
            if (read < 0L) break
            if (read == 0L) continue
            if (firstByteAtNanos < 0) firstByteAtNanos = System.nanoTime()
            buffer.skip(read)
            totalRead += read
        }
        val readEndAtNanos = System.nanoTime()
        if (totalRead <= 0L || firstByteAtNanos < 0) return SegmentProbeResult.Unreachable
        val ttfbNanos = (firstByteAtNanos - startedAtNanos).coerceAtLeast(0L)
        val bodyNanos = (readEndAtNanos - firstByteAtNanos).let { if (it <= 0L) readEndAtNanos - startedAtNanos else it }
            .coerceAtLeast(1L)
        val throughputBps = totalRead * 1_000_000_000L / bodyNanos
        return SegmentProbeResult.Success(
            ttfbMs = ttfbNanos / 1_000_000L,
            throughputBps = throughputBps,
            bytesRead = totalRead,
        )
    }

    /** 读取至多 [limit] 字节文本；超过上限返回 null（按「无法访问」归类）。 */
    private fun readCapped(body: ResponseBody, limit: Long): ByteArray? {
        val input = body.byteStream()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(READ_CHUNK_BYTES)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > limit) return null
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun mediaRequest(url: String, range: ByteRange? = null): Request {
        val httpUrl = url.toHttpUrlOrNull() ?: throw IllegalArgumentException("Invalid speed probe URL: $url")
        return Request.Builder()
            .url(httpUrl)
            .header("User-Agent", LocalRelayProxy.BROWSER_USER_AGENT)
            .header("Referer", originOf(httpUrl))
            .header("Accept", "*/*")
            .apply { if (range != null) header("Range", range.toHeaderValue()) }
            .get()
            .build()
    }

    private fun originOf(url: HttpUrl): String = url.newBuilder()
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()

    private fun failureOf(cause: IOException): PlaylistFetchResult =
        if (cause.isTimeout()) PlaylistFetchResult.Timeout else PlaylistFetchResult.Unreachable

    private fun probeFailureOf(cause: IOException): SegmentProbeResult =
        if (cause.isTimeout()) SegmentProbeResult.Timeout else SegmentProbeResult.Unreachable

    private fun IOException.isTimeout(): Boolean =
        this is SocketTimeoutException || this is InterruptedIOException

    companion object {
        /** 预检文本上限 2MB。 */
        const val MAX_PLAYLIST_BYTES = 2L * 1024 * 1024

        /** 分片采样读取上限 512KB。 */
        const val MAX_PROBE_BYTES = 512L * 1024

        private const val READ_CHUNK_BYTES = 16 * 1024

        /** 测速专用 OkHttpClient：5s 连接/读取/写入/整体超时，跟随重定向。 */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }
}
