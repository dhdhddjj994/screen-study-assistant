package com.local.screenstudy.agent

import com.local.screenstudy.AppSettings
import com.local.screenstudy.StudyException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class ApiException(val statusCode: Int) : StudyException(ApiProtocol.httpError(statusCode))
data class DecisionReply(val content: String, val promptTokens: Long?, val completionTokens: Long?)

class AgentClient(private val client: OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(85, TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()) {

    suspend fun models(settings: AppSettings, key: String): List<String> {
        val body = execute(Request.Builder().url(ApiProtocol.endpoint(settings.baseUrl, "models")).header("Authorization", "Bearer $key").build())
        return try {
            val data = JSONObject(body).getJSONArray("data")
            (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf(String::isNotBlank) }
        } catch (_: Exception) { throw StudyException("模型列表格式不兼容，可手动填写模型 ID") }
    }
    suspend fun answer(settings: AppSettings, key: String, prompt: String, text: String, image: String? = null): String {
        return completion(settings,key,ApiProtocol.payload(settings,prompt,text,image))
    }
    suspend fun decide(settings: AppSettings, key: String, prompt: String, observation: String, image: String?): String {
        return decideMeasured(settings,key,prompt,observation,image).content
    }
    suspend fun decideMeasured(settings: AppSettings, key: String, prompt: String, observation: String, image: String?): DecisionReply {
        val payload=ApiProtocol.payload(settings,prompt,observation,image)
            .put("response_format",JSONObject().put("type","json_object"))
            .put("temperature",0)
            .put("max_tokens",2048)
        val response=requestCompletion(settings,key,payload)
        val content=ApiProtocol.answer(response)
        val usage=JSONObject(response).optJSONObject("usage")
        fun count(name: String): Long? = (usage?.opt(name) as? Number)?.toLong()?.takeIf {it>=0}
        return DecisionReply(content,count("prompt_tokens"),count("completion_tokens"))
    }
    private suspend fun completion(settings: AppSettings,key: String,payload: JSONObject): String {
        return ApiProtocol.answer(requestCompletion(settings,key,payload))
    }
    private suspend fun requestCompletion(settings: AppSettings,key: String,payload: JSONObject): String {
        val body = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        return execute(Request.Builder().url(ApiProtocol.endpoint(settings.baseUrl, "chat/completions"))
            .header("Authorization", "Bearer $key").post(body).build())
    }
    private suspend fun execute(request: Request): String = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(StudyException(if (e is SocketTimeoutException) "请求超时，请稍后重试" else "网络连接失败，请检查网络"))
            }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    try {
                        if (!it.isSuccessful) throw ApiException(it.code)
                        val source = it.body?.source() ?: throw StudyException("服务返回空响应")
                        // Bound memory independently of an untrusted Content-Length header.
                        source.request(2_000_001L)
                        if (source.buffer.size > 2_000_000L) throw StudyException("响应过大，请缩小问题范围")
                        val body = source.readUtf8()
                        if (continuation.isActive) continuation.resume(body)
                    } catch (e: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(if(e is StudyException) e else StudyException("无法读取服务响应"))
                    }
                }
            }
        })
    }
}
