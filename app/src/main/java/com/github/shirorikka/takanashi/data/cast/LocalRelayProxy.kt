package com.github.shirorikka.takanashi.data.cast

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * [RelayProxy] 的生产实现：手机本机起一个局域网 HTTP 代理，仅转发播放流
 * （m3u8 及其分片、密钥），改写 Referer/UA 绕过采集站防盗链。
 *
 * 工作方式：
 * - 监听随机端口，监听套接字绑定所有网卡；电视通过手机局域网 IP 访问；
 * - 每个电视请求先转到上游播放源，带浏览器 UA 与以播放源 origin 为值的
 *   Referer（防盗链通常校验 Referer 是否来自自己的域名）；
 * - 上游返回 m3u8 时重写其中所有 URI（变体播放列表、分片、密钥等）为新的
 *   代理地址；分片等二进制资源直接流式透传；
 * - 只代理本次会话投屏过的地址及其播放列表里引用到的资源（同会话内累积，
 *   重新投屏失败不会打断仍在播放的旧线路），并用随机会话 token 挡住局域网内
 *   其他设备的随意探测，避免成为开放代理；
 * - 中转期间启动 [RelayCastService] 前台服务保活，停止时一并停止。
 *
 * 这一层是 spec Testing Decisions 明确不做自动化测试的集成部分，按手动验证
 * 清单在真机上验证。
 */
class LocalRelayProxy(context: Context) : RelayProxy {

    private val context: Context = context.applicationContext
    private val client: OkHttpClient = defaultClient()
    private val lock = Any()
    private var server: RelayServer? = null

    /**
     * 每次 [stop] 递增的代数：投屏协程可能在 [stop] 之后才拿到锁（例如用户取消
     * 投屏或退出应用时 `CastController.stop()` 已先调用本方法，而在途的
     * `proxyUrlFor` 仍在等待锁 / 启动代理），凭它识别并放弃过期启动。
     */
    private var generation = 0

    /**
     * 广告过滤开关的实时读取源（进程级单一真源的 provider lambda）：
     * 每次处理播放列表请求时读取，不在建 server / retarget 时快照。
     * [shared] 是进程级单例，由 [com.github.shirorikka.takanashi.TakanashiApplication]
     * 在应用启动时通过 [setAdFilterEnabledProvider] 一次性接线到其持有的偏好实例，
     * Activity 旋转/重建不再重设。
     */
    @Volatile
    private var adFilterEnabledProvider: () -> Boolean = { true }

    /** 设置广告过滤开关的实时读取源（见 [adFilterEnabledProvider]）。 */
    fun setAdFilterEnabledProvider(provider: () -> Boolean) {
        adFilterEnabledProvider = provider
    }

    override suspend fun proxyUrlFor(
        mediaUrl: String,
        onAdFiltered: ((Int) -> Unit)?,
    ): String? {
        val generationAtCall = synchronized(lock) { generation }
        return withContext(Dispatchers.IO) {
            synchronized(lock) {
                if (generationAtCall != generation) return@withContext null
                val host = localIpv4Host() ?: return@withContext null
                val current = server
                if (current != null && current.host == host) {
                    // 系统可能在 dataSync 前台服务时限后回收服务；每次重投都重新确保它在运行
                    if (!ensureServiceRunning()) return@withContext null
                    return@withContext current.retarget(mediaUrl, onAdFiltered)
                }
                // 网络变化导致局域网 IP 变了：旧地址电视已拉不到，重建监听
                current?.stop()
                server = null
                if (!ensureServiceRunning()) {
                    stopRelayService()
                    return@withContext null
                }
                try {
                    // 开关 provider 每次请求读取：闭包读 LocalRelayProxy 的当前字段（由 Application 启动时接线一次）
                    val started = RelayServer(host, client) { adFilterEnabledProvider() }
                    started.start()
                    server = started
                    started.retarget(mediaUrl, onAdFiltered)
                } catch (cause: Exception) {
                    stopRelayService()
                    null
                }
            }
        }
    }

    override fun stop() {
        synchronized(lock) {
            generation++
            val hadServer = server != null
            server?.stop()
            server = null
            if (hadServer) stopRelayService()
        }
    }

    private fun ensureServiceRunning(): Boolean = try {
        ContextCompat.startForegroundService(
            context,
            Intent(context, RelayCastService::class.java),
        )
        true
    } catch (cause: Exception) {
        false
    }

    private fun stopRelayService() {
        context.stopService(Intent(context, RelayCastService::class.java))
    }

    /**
     * 找手机在局域网内的 IPv4 地址：优先 wlan（电视同 Wi-Fi 的常规场景），
     * 其次其它站点本地地址（手机热点等）。找不到即视为不在局域网，中转不可用。
     */
    private fun localIpv4Host(): String? {
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces() ?: return null
        } catch (cause: Exception) {
            return null
        }
        val candidates = mutableListOf<Pair<String, String>>()
        for (networkInterface in Collections.list(interfaces)) {
            try {
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                for (address in Collections.list(networkInterface.inetAddresses)) {
                    if (address is Inet4Address &&
                        !address.isLoopbackAddress &&
                        address.isSiteLocalAddress
                    ) {
                        candidates += networkInterface.name to address.hostAddress.orEmpty()
                    }
                }
            } catch (cause: Exception) {
                // 单个网卡枚举失败跳过即可，不影响其他网卡
            }
        }
        return candidates.firstOrNull { it.first.startsWith("wlan") }?.second
            ?: candidates.firstOrNull()?.second
    }

    companion object {
        @Volatile
        private var instance: LocalRelayProxy? = null

        /**
         * 进程内共享的单例：Activity 因旋转重建时，代理与前台服务必须继续存活，
         * 否则电视上的中转流会被打断；作为进程级状态由 TakanashiApplication 持有，
         * 广告过滤开关 provider 在那里启动时一次性接线。退出应用时由进程级 CastController.stop()
         * 统一停止（MainActivity 在 isFinishing 时调用 CastController.stop()），Activity
         * 因配置变化重建时不停止代理。
         */
        fun shared(context: Context): LocalRelayProxy = synchronized(this) {
            instance ?: LocalRelayProxy(context.applicationContext).also { instance = it }
        }

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        /**
         * 常见手机浏览器 UA：采集站/媒体源常按 UA 拦截默认播放器或 OkHttp 的请求。
         * 中转代理与线路测速共用此 UA（区别于采集站 JSON 请求用的桌面 `CmsUrls.BROWSER_USER_AGENT`）。
         */
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
    }
}

/**
 * 本机中转代理的监听与转发。每个实例对应一次中转会话（随机端口 + 随机 token），
 * [stop] 后不可复用。
 */
private class RelayServer(
    val host: String,
    private val client: OkHttpClient,
    private val adFilterEnabledProvider: () -> Boolean,
) {

    private val token = UUID.randomUUID().toString().replace("-", "")
    private val serverSocket = ServerSocket(0)
    private val baseUrl = "http://$host:${serverSocket.localPort}"
    private val workers: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "takanashi-relay").apply { isDaemon = true }
    }

    @Volatile
    private var running = true

    /** 正在处理的电视连接；停止代理时一并关闭，立即切断电视上的流。 */
    private val activeSockets = Collections.synchronizedSet(mutableSetOf<Socket>())

    /** 当前会话允许代理的上游地址：初始播放地址 + 播放列表里引用的资源。 */
    private val allowed = Collections.synchronizedSet(mutableSetOf<String>())

    /** 本次会话广告过滤上报门：每次 [retarget] 开始新会话，只上报首次 `count > 0`。 */
    private val adReportGate = RelayAdReportGate()

    fun start() {
        workers.execute { acceptLoop() }
    }

    /**
     * 把 [mediaUrl] 设为当前转发目标并加入白名单，返回电视可拉取的代理地址。
     * 白名单同一会话内只增不减：重新投屏失败时电视仍在拉旧线路，清空会打断它。
     *
     * 每次调用开始新的投屏会话：重置 [adReportGate] 并记住本次的 [onAdFiltered] 回调。
     */
    fun retarget(
        mediaUrl: String,
        onAdFiltered: ((Int) -> Unit)? = null,
    ): String {
        adReportGate.retarget(onAdFiltered)
        allowed.add(mediaUrl)
        return proxiedUrl(mediaUrl)
    }

    fun stop() {
        running = false
        try {
            serverSocket.close()
        } catch (cause: IOException) {
            // 关闭监听套接字失败不影响释放
        }
        for (socket in synchronized(activeSockets) { activeSockets.toList() }) {
            closeQuietly(socket)
        }
        workers.shutdownNow()
    }

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (cause: IOException) {
            // 忽略关闭失败
        }
    }

    private fun acceptLoop() {
        while (running) {
            val socket = try {
                serverSocket.accept()
            } catch (cause: IOException) {
                if (!running) return
                continue
            }
            workers.execute { handle(socket) }
        }
    }

    private fun handle(socket: Socket) {
        activeSockets.add(socket)
        if (!running) {
            activeSockets.remove(socket)
            closeQuietly(socket)
            return
        }
        try {
            socket.soTimeout = SOCKET_TIMEOUT_MILLIS
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0)?.uppercase()
            val target = parts.getOrNull(1)
            if (method == null || target == null) {
                writeSimple(output, 400, emptyList(), ByteArray(0), headOnly = false)
                return
            }
            val headers = readHeaders(input)
            if (method != "GET" && method != "HEAD") {
                writeSimple(output, 405, emptyList(), ByteArray(0), method == "HEAD")
                return
            }
            val upstream = decodeTarget(target.substringBefore('?'))
            if (upstream == null || !isAllowed(upstream)) {
                writeSimple(output, 403, emptyList(), ByteArray(0), method == "HEAD")
                return
            }
            proxyToUpstream(upstream, method == "HEAD", headers["range"], output)
        } catch (cause: Exception) {
            // 单个请求失败（电视取消、上游超时）不应影响其他请求或进程
        } finally {
            activeSockets.remove(socket)
            closeQuietly(socket)
        }
    }

    private fun readHeaders(input: InputStream): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] =
                    line.substring(colon + 1).trim()
            }
        }
        return headers
    }

    private fun readLine(input: InputStream): String? {
        val builder = StringBuilder()
        while (true) {
            val byte = input.read()
            if (byte == -1) return if (builder.isEmpty()) null else builder.toString()
            if (byte == '\n'.code) return builder.toString().trimEnd('\r')
            builder.append(byte.toChar())
            if (builder.length > MAX_LINE_LENGTH) return null
        }
    }

    /**
     * 代理地址形如 `/r/<token>/<base64url(上游地址)>/<原文件名>`，路径参数对
     * 播放器友好；保留原扩展名（如 `.m3u8`、`.ts`），便于只按 URL 后缀判断
     * 媒体类型的电视/播放器识别 HLS。
     */
    private fun proxiedUrl(target: String): String {
        val encoded = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(target.toByteArray(Charsets.UTF_8))
        val fileName = safeFileName(target)
        return if (fileName.isEmpty()) {
            "$baseUrl/r/$token/$encoded"
        } else {
            "$baseUrl/r/$token/$encoded/$fileName"
        }
    }

    private fun safeFileName(target: String): String {
        val raw = target.substringBefore('?').substringBefore('#').substringAfterLast('/')
        if (raw.isEmpty() || raw.length > MAX_FILE_NAME_LENGTH) return ""
        val cleaned = raw.filter { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "" else cleaned
    }

    private fun decodeTarget(path: String): String? {
        val pieces = path.removePrefix("/").split('/', limit = 4)
        if (pieces.size < 3 || pieces[0] != "r" || pieces[1] != token) return null
        return try {
            String(Base64.getUrlDecoder().decode(pieces[2]), Charsets.UTF_8)
        } catch (cause: IllegalArgumentException) {
            null
        }
    }

    private fun isAllowed(target: String): Boolean = allowed.contains(target)

    /** 把播放列表引用的资源登记进白名单并换成代理地址。 */
    private fun allowAndProxy(url: HttpUrl): String {
        val raw = url.toString()
        allowed.add(raw)
        return proxiedUrl(raw)
    }

    private fun proxyToUpstream(
        target: String,
        headOnly: Boolean,
        range: String?,
        output: BufferedOutputStream,
    ) {
        val httpUrl = target.toHttpUrlOrNull()
        if (httpUrl == null) {
            writeSimple(output, 400, emptyList(), ByteArray(0), headOnly)
            return
        }
        val request = Request.Builder()
            .url(httpUrl)
            .header("User-Agent", LocalRelayProxy.BROWSER_USER_AGENT)
            .header("Referer", refererFor(httpUrl))
            .header("Accept", "*/*")
            .apply { if (range != null) header("Range", range) }
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body
            if (body == null) {
                writeSimple(output, 502, emptyList(), ByteArray(0), headOnly)
                return
            }
            val finalUrl = response.request.url.toString()
            if (isPlaylist(target, finalUrl, response.header("Content-Type"))) {
                // 先过滤再代理改写（广告分片 URL 不进入白名单）；开关每次请求实时读取，
                // 解码出现替换字符或过滤异常时按原文走原代理改写（见 RelayAdFiltering）。
                val outcome = RelayAdFiltering.filterThenRewrite(
                    text = body.string(),
                    finalUrl = finalUrl,
                    adFilterEnabledProvider = adFilterEnabledProvider,
                    rewrite = ::rewritePlaylist,
                )
                if (outcome.removedSegments > 0) adReportGate.report(outcome.removedSegments)
                val rewritten = outcome.text.toByteArray(Charsets.UTF_8)
                writeSimple(
                    output = output,
                    code = response.code,
                    headers = listOf(
                        "Content-Type" to "application/vnd.apple.mpegurl",
                        "Cache-Control" to "no-store",
                    ),
                    body = rewritten,
                    headOnly = headOnly,
                )
            } else {
                writeStreamed(output, response, body, headOnly)
            }
        }
    }

    private fun writeStreamed(
        output: BufferedOutputStream,
        response: Response,
        body: ResponseBody,
        headOnly: Boolean,
    ) {
        val length = body.contentLength()
        val headers = buildList {
            add("Content-Type" to (response.header("Content-Type") ?: "application/octet-stream"))
            if (length >= 0) add("Content-Length" to length.toString())
            response.header("Content-Range")?.let { add("Content-Range" to it) }
            add("Accept-Ranges" to "bytes")
        }
        writeHead(output, response.code, reasonPhrase(response.code), headers)
        if (!headOnly) {
            body.byteStream().use { source ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    val read = source.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
        }
        output.flush()
    }

    private fun isPlaylist(target: String, finalUrl: String, contentType: String?): Boolean {
        if (contentType?.contains("mpegurl", ignoreCase = true) == true) return true
        return isPlaylistPath(target) || isPlaylistPath(finalUrl)
    }

    private fun isPlaylistPath(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith(".m3u8") || path.endsWith(".m3u")
    }

    /**
     * 重写播放列表：普通 URI 行与标签里的 `URI="..."` 属性都解析为绝对地址、
     * 登记白名单并替换为代理地址。相对地址按上游**最终**地址（跟随重定向后）
     * 解析，否则变体/分片地址会算错。
     */
    private fun rewritePlaylist(text: String, baseUrl: String): String {
        val base = baseUrl.toHttpUrlOrNull() ?: return text
        val uriAttribute = Regex("URI=\"([^\"]*)\"")
        return text.lineSequence().joinToString("\n") { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() -> line
                trimmed.startsWith("#") -> uriAttribute.replace(line) { match ->
                    val resolved = resolve(base, match.groupValues[1])
                        ?: return@replace match.value
                    "URI=\"${allowAndProxy(resolved)}\""
                }
                else -> resolve(base, trimmed)?.let(::allowAndProxy) ?: trimmed
            }
        }
    }

    private fun resolve(base: HttpUrl, reference: String): HttpUrl? {
        val trimmed = reference.trim()
        if (trimmed.isEmpty()) return null
        return try {
            base.resolve(trimmed)
        } catch (cause: IllegalArgumentException) {
            null
        }
    }

    private fun refererFor(url: HttpUrl): String = url.newBuilder()
        .encodedPath("/")
        .query(null)
        .fragment(null)
        .build()
        .toString()

    private fun writeHead(
        output: BufferedOutputStream,
        code: Int,
        reason: String,
        headers: List<Pair<String, String>>,
    ) {
        val head = buildString {
            append("HTTP/1.1 ")
            append(code)
            append(' ')
            append(reason)
            append("\r\n")
            for ((name, value) in headers) {
                append(name)
                append(": ")
                append(value)
                append("\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        output.write(head.toByteArray(Charsets.US_ASCII))
    }

    private fun writeSimple(
        output: BufferedOutputStream,
        code: Int,
        headers: List<Pair<String, String>>,
        body: ByteArray,
        headOnly: Boolean,
    ) {
        writeHead(
            output,
            code,
            reasonPhrase(code),
            headers + ("Content-Length" to body.size.toString()),
        )
        if (!headOnly && body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private fun reasonPhrase(code: Int): String = when (code) {
        200 -> "OK"
        206 -> "Partial Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        304 -> "Not Modified"
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        416 -> "Range Not Satisfiable"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        else -> "OK"
    }

    private companion object {
        const val SOCKET_TIMEOUT_MILLIS = 15_000
        const val MAX_LINE_LENGTH = 16 * 1024
        const val MAX_FILE_NAME_LENGTH = 80
        const val COPY_BUFFER_SIZE = 16 * 1024
    }
}
