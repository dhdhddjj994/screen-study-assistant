package com.local.screenstudy.agent

import com.local.screenstudy.AppSettings
import com.local.screenstudy.StudyException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

object ApiProtocol {
    fun base(raw: String): HttpUrl {
        val url = raw.trim().toHttpUrlOrNull() ?: throw StudyException("API 地址格式不正确")
        if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null)
            throw StudyException("请使用不含账号、参数或片段的 HTTPS API 地址")
        return url
    }
    fun origin(raw: String): String { val url = base(raw); return "${url.scheme}://${url.host}:${url.port}" }
    fun endpoint(raw: String, suffix: String): HttpUrl = base(raw).newBuilder().apply {
        val path = base(raw).encodedPath.trimEnd('/')
        encodedPath("$path/$suffix")
    }.build()

    private const val QUESTION = "答案是什么？"

    fun questionPayload(settings: AppSettings, material: String, image: String?): JSONObject {
        val text = if (material.isBlank()) QUESTION else "$QUESTION\n\n$material"
        return payload(settings, null, text, image)
    }

    fun payload(settings: AppSettings, prompt: String?, text: String, imageDataUrl: String?): JSONObject {
        val content: Any = if (imageDataUrl == null) text else JSONArray().put(JSONObject().put("type", "text").put("text", text))
            .put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", imageDataUrl)))
        val messages = JSONArray()
        if (prompt != null) messages.put(JSONObject().put("role", "system").put("content", prompt))
        messages.put(JSONObject().put("role", "user").put("content", content))
        return JSONObject().put("model", settings.model).put("stream", false).put("max_tokens", 4096)
            .put("messages", messages)
            .apply { if (base(settings.baseUrl).host == "api.deepseek.com") put("thinking", JSONObject().put("type", "disabled")) }
    }
    fun answer(json: String): String {
        return try {
            val choice = JSONObject(json).getJSONArray("choices").getJSONObject(0)
            when (choice.optString("finish_reason")) {
                "length" -> throw StudyException("回答超过长度限制，未复制不完整内容；请缩小题目范围")
                "stop" -> Unit
                else -> throw StudyException("服务没有返回完整答案，请重试")
            }
            val message = choice.getJSONObject("message")
            val value = message.opt("content")
            if (value !is String || value.isBlank()) throw StudyException("服务返回空答案，请重试")
            value
        } catch (e: StudyException) { throw e }
        catch (_: Exception) { throw StudyException("服务返回的数据格式不兼容") }
    }
    fun httpError(code: Int): String = when (code) {
        400, 422 -> "模型不支持当前请求，检查模型名称或改用文字识别"
        401, 403 -> "Key 无效或没有访问权限，请检查连接设置"
        402 -> "API 余额不足，请检查服务商账户"
        404 -> "接口或模型不存在，请检查地址和模型名称"
        413 -> "图片超过服务限制，请缩小选区"
        429 -> "请求过于频繁，请稍后重试"
        in 500..599 -> "AI 服务暂时不可用，请稍后重试"
        in 300..399 -> "接口发生跳转，已停止以保护 Key；请检查 API 地址"
        else -> "请求失败（HTTP $code）"
    }
}
