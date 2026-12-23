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
        assertEquals("42",ApiProtocol.answer(response("stop"," 42 ")))
        listOf("length","tool_calls","content_filter","").forEach { reason ->
            assertThrows(StudyException::class.java) { ApiProtocol.answer(response(reason,"partial")) }
        }
        listOf("{}","invalid",response("stop",""),"{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"reasoning_content\":\"secret reasoning\",\"content\":null}}]}").forEach {
            assertThrows(StudyException::class.java) { ApiProtocol.answer(it) }
        }
    }
    @Test fun thinkingIsDisabledOnlyForDeepseekAndScreensAreUserData() {
        val payload=ApiProtocol.payload(AppSettings(),"rules","question","data:image/png;base64,abc")
        assertEquals("disabled",payload.getJSONObject("thinking").getString("type"))
        assertFalse(payload.getBoolean("stream"))
        val messages=payload.getJSONArray("messages")
        assertEquals("system",messages.getJSONObject(0).getString("role"))
        assertEquals("user",messages.getJSONObject(1).getString("role"))
        assertEquals("image_url",messages.getJSONObject(1).getJSONArray("content").getJSONObject(1).getString("type"))
        assertFalse(ApiProtocol.payload(AppSettings(baseUrl="https://compatible.example/v1"),"rules","question",null).has("thinking"))
    }
    @Test fun uncertaintyDoesNotOverwriteClipboard() {
        assertFalse(ApiProtocol.canCopy("无法确定"));assertFalse(ApiProtocol.canCopy("未识别到问题"));assertFalse(ApiProtocol.canCopy(""))
        assertTrue(ApiProtocol.canCopy("B"))
    }
    @Test fun unresolvedRepliesWithPunctuationCanBeReviewedButNotCopied() {
        assertEquals("未识别到问题",ApiProtocol.unresolvedReason("  “未识别到问题”。\n"))
        assertEquals("无法确定",ApiProtocol.unresolvedReason("**无法确定。**"))
        assertFalse(ApiProtocol.canCopy("无法确定！"))
        assertNull(ApiProtocol.unresolvedReason("1. A\n2. 无法确定"))
        assertNull(ApiProtocol.unresolvedReason("无法确定性"))
        assertTrue(ApiProtocol.canCopy("A,C"))
    }
    @Test fun reviewKeepsTheQuestionInsteadOfPresentingAnOldAnswer() {
        val review=SessionState(phase=Phase.REQUESTING,answer="B",copyMessage="已复制",channel="导入图片")
            .forReview("未识别到问题","6 × 7")
        assertEquals(Phase.FAILED,review.phase)
        assertFalse(review.busy)
        assertEquals("6 × 7",review.reviewText)
        assertEquals("导入图片",review.channel)
        assertTrue(review.answer.isEmpty() && review.copyMessage.isEmpty())
        assertTrue(review.forReview("无法确定","").message.contains("重新框选"))
    }
    @Test fun cancelledAndSupersededJobsCannotCommitResults() {
        val gate=RequestGate();val first=gate.next();assertTrue(gate.isCurrent(first))
        gate.invalidate();assertFalse(gate.isCurrent(first))
        val next=gate.next();assertTrue(gate.isCurrent(next));assertFalse(gate.isCurrent(first))
    }
    private fun response(reason: String,answer: String)=JSONObject().put("choices",org.json.JSONArray().put(
        JSONObject().put("finish_reason",reason).put("message",JSONObject().put("content",answer).put("reasoning_content","do not display")))).toString()
}
