package com.local.screenstudy

import com.local.screenstudy.agent.ApiProtocol
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ApiProtocolTest {
    @Test fun rejectsCredentialsQueriesFragmentsAndCleartextInBaseUrl() {
        listOf("http://api.example.com", "https://user:pass@api.example.com", "https://api.example.com?key=secret", "https://api.example.com#x", "invalid").forEach {
            assertThrows(StudyException::class.java) { ApiProtocol.base(it) }
        }
    }
    @Test fun preservesCompatibleApiPrefixAndSeparatesCredentialOrigins() {
        assertEquals("https://api.example.com/v1/chat/completions", ApiProtocol.endpoint("https://api.example.com/v1/", "chat/completions").toString())
        assertEquals(ApiProtocol.origin("https://api.example.com"),ApiProtocol.origin("https://api.example.com:443/v1"))
        assertNotEquals(ApiProtocol.origin("https://api.example.com"),ApiProtocol.origin("https://api.example.com:8443"))
        assertNotEquals(ApiProtocol.origin("https://api.example.com"),ApiProtocol.origin("https://other.example.com"))
    }
    @Test fun returnsOnlyFinalContentAndRejectsTruncatedOrInvalidResponses() {
        assertEquals(" 42 ",ApiProtocol.answer(response("stop"," 42 ")))
        listOf("length","tool_calls","content_filter","").forEach { reason ->
            assertThrows(StudyException::class.java) { ApiProtocol.answer(response(reason,"partial")) }
        }
        listOf("{}","invalid",response("stop",""),"{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"reasoning_content\":\"secret reasoning\",\"content\":null}}]}").forEach {
            assertThrows(StudyException::class.java) { ApiProtocol.answer(it) }
        }
    }
    @Test fun textAndImageAskTheSameQuestionWithoutSystemRules() {
        val payload=ApiProtocol.questionPayload(AppSettings(),"","data:image/png;base64,abc")
        assertEquals("disabled",payload.getJSONObject("thinking").getString("type"))
        assertFalse(payload.getBoolean("stream"))
        val messages=payload.getJSONArray("messages")
        assertEquals(1,messages.length())
        assertEquals("user",messages.getJSONObject(0).getString("role"))
        val parts=messages.getJSONObject(0).getJSONArray("content")
        assertEquals("答案是什么？",parts.getJSONObject(0).getString("text"))
        assertEquals("image_url",parts.getJSONObject(1).getString("type"))
        assertEquals("data:image/png;base64,abc",parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
        val other=ApiProtocol.questionPayload(AppSettings(baseUrl="https://compatible.example/v1"),"6×7",null)
        assertFalse(other.has("thinking"))
        assertEquals("答案是什么？\n\n6×7",other.getJSONArray("messages").getJSONObject(0).getString("content"))
    }
    @Test fun displayDoesNotRewriteAnyModelReply() {
        for (reply in listOf("无法确定", "未识别到问题", " A\nB\n", "**结果**\n\n  42 ⭐")) {
            assertEquals(reply,ApiProtocol.answer(response("stop",reply)))
        }
    }
    @Test fun selectedModeIsDistinctFromActualServiceStatus() {
        val selected=SessionState()
        assertFalse(selected.running)
        assertTrue(selected.assistantTitle(true).contains("已选无痕模式"))
        val starting=selected.copy(status=AssistantStatus.STARTING)
        assertFalse(starting.running)
        assertTrue(starting.assistantTitle(true).contains("启动中"))
        val active=starting.copy(status=AssistantStatus.NATIVE)
        assertTrue(active.running)
        assertEquals("无痕助手运行中",active.assistantTitle(false))
        assertEquals("助手已暂停",active.copy(paused=true).assistantTitle(true))
        assertEquals("普通悬浮窗运行中",active.copy(status=AssistantStatus.OVERLAY).assistantTitle(true))
    }
    @Test fun cancelledAndSupersededJobsCannotCommitResults() {
        val gate=RequestGate();val first=gate.next();assertTrue(gate.isCurrent(first))
        gate.invalidate();assertFalse(gate.isCurrent(first))
        val next=gate.next();assertTrue(gate.isCurrent(next));assertFalse(gate.isCurrent(first))
    }
    private fun response(reason: String,answer: String)=JSONObject().put("choices",org.json.JSONArray().put(
        JSONObject().put("finish_reason",reason).put("message",JSONObject().put("content",answer).put("reasoning_content","do not display")))).toString()
}
