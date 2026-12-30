package com.github.shirorikka.takanashi.data.source

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [SourceApi] 的生产实现：用 OkHttp 异步 enqueue 发起请求，非 2xx 响应视为失败。
 * 协程取消时同步取消底层 OkHttp Call，保证 `withTimeout(8s)` 等超时能真正中断
 * 慢源请求（阻塞式 execute 不响应协程取消，会让慢源拖住整轮搜索）。
 *
 * 所有采集站请求统一携带桌面 Chrome UA 与 `Accept: application/json`
 * （见 [CmsUrls.BROWSER_USER_AGENT]；实测缺 UA 会被部分源 403）。
 */
class OkHttpSourceApi(
    private val client: OkHttpClient = OkHttpClient(),
) : SourceApi {

    override suspend fun fetch(url: String): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(defaultRequest(url))
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { result ->
                    val outcome = try {
                        if (!result.isSuccessful) {
                            Result.failure(HttpStatusException(result.code, url))
                        } else {
                            val body = result.body
                            val bytes = body.bytes()
                            val contentType = result.header("Content-Type") ?: body.contentType()?.toString()
                            Result.success(CmsTextDecoder.decode(bytes, contentType))
                        }
                    } catch (cause: Exception) {
                        Result.failure(cause)
                    }
                    if (continuation.isActive) {
                        outcome.fold(
                            onSuccess = { body -> continuation.resume(body) },
                            onFailure = { cause -> continuation.resumeWithException(cause) },
                        )
                    }
                }
            }
        })
    }

    companion object {
        const val ACCEPT_JSON = "application/json"

        /** 构造发往采集站的 GET 请求，统一附加浏览器 UA 与 JSON Accept 头。 */
        fun defaultRequest(url: String): Request =
            Request.Builder()
                .url(url)
                .header("User-Agent", CmsUrls.BROWSER_USER_AGENT)
                .header("Accept", ACCEPT_JSON)
                .get()
                .build()
    }
}
