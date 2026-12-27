package com.meixu6693.dshdeck.webshell

import com.meixu6693.dshdeck.BuildConfig
import com.meixu6693.dshdeck.core.net.NetProxy
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response

internal class FeedbackUploader(
    private val endpoint: String = "https://dsh-deck-feedback.meixu6693.workers.dev/v1/reports",
    private val client: OkHttpClient = shared,
) {
    companion object {
        private val shared by lazy {
            NetProxy.shared.client(OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(3, TimeUnit.MINUTES).readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(90, TimeUnit.SECONDS))
        }
        private val receipt = Regex("DECK-[A-F0-9]{20}")
        private const val RETRY = "未收到反馈编号，请检查网络后重试。"
    }

    suspend fun send(archive: File, draft: UUID): String = suspendCancellableCoroutine { result ->
        val request = Request.Builder()
            .url(endpoint).header("User-Agent", "DSH-Deck/${BuildConfig.VERSION_NAME} (Android)")
            .header("Idempotency-Key", draft.toString())
            .post(archive.asRequestBody("application/zip".toMediaType())).build()
        val call = client.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                result.resumeWithException(FeedbackError(RETRY))
            }
            override fun onResponse(call: Call, response: Response) {
                val code = response.code
                val id = response.use {
                    if (code != 201) null else runCatching {
                        val value = Json.parseToJsonElement(it.peekBody(2048).string()).jsonObject
                        if (value["ok"]?.jsonPrimitive?.booleanOrNull == true) {
                            value["id"]?.jsonPrimitive?.content?.takeIf(receipt::matches)
                        } else null
                    }.getOrNull()
                }
                if (id != null) result.resume(id)
                else result.resumeWithException(FeedbackError(when (code) {
                    413 -> "反馈压缩后超过 25 MiB，请减少附件或不附会话。"
                    429 -> "提交过于频繁，请一分钟后重试。"
                    503 -> "反馈服务暂时不可用，请稍后重试。"
                    else -> RETRY
                }))
            }
        })
    }
}
