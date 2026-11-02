package com.local.screenstudy

import com.local.screenstudy.agent.AgentClient
import com.local.screenstudy.agent.ApiException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class AgentClientTest {
    private lateinit var server: MockWebServer
    private lateinit var agent: AgentClient
    private lateinit var config: AppSettings
    @Before fun setup() {
        val certificate=HeldCertificate.Builder().addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1").build()
        val serverTls=HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls=HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        server=MockWebServer().apply {useHttps(serverTls.sslSocketFactory(),false);start()}
        agent=AgentClient(OkHttpClient.Builder().sslSocketFactory(clientTls.sslSocketFactory(),clientTls.trustManager)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).callTimeout(5,TimeUnit.SECONDS).build())
        config=AppSettings(baseUrl=server.url("/v1").toString(),model="test-model")
    }
    @After fun cleanup() {server.shutdown()}
    @Test fun sendsAuthenticatedCompatibleRequestAndReturnsAnswer()=runBlocking {
        server.enqueue(MockResponse().setBody("{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"42\",\"reasoning_content\":\"hidden\"}}]}"))
        assertEquals("42",agent.answer(config,"dummy-test-key","only answer","6*7"))
        val request=server.takeRequest(2,TimeUnit.SECONDS)!!
        assertEquals("/v1/chat/completions",request.path)
        assertEquals("Bearer dummy-test-key",request.getHeader("Authorization"))
        assertFalse(request.body.readUtf8().contains("dummy-test-key"))
    }
    @Test fun redirectsDoNotForwardCredentials()=runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location",server.url("/stolen")))
        val failure=try {agent.answer(config,"dummy-test-key","rule","q");null} catch(e: ApiException){e}
        assertEquals(302,failure?.statusCode);assertEquals(1,server.requestCount)
    }
    @Test fun providerErrorBodiesAndOversizedAnswersAreNotShown()=runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("sensitive-debug-content"))
        val error=try {agent.answer(config,"dummy-test-key","rule","q");null} catch(e: StudyException){e}
        assertNotNull(error);assertFalse(error!!.userMessage.contains("sensitive-debug-content"))
        server.enqueue(MockResponse().setBody("x".repeat(2_000_001)))
        val large=try {agent.answer(config,"dummy-test-key","rule","q");null} catch(e: StudyException){e}
        assertTrue(large!!.userMessage.contains("过大"))
    }
    @Test fun cancellationDoesNotDeliverLateAnswer()=runBlocking {
        server.enqueue(MockResponse().setBody("{\"choices\":[]}").setBodyDelay(2,TimeUnit.SECONDS))
        val deferred=async(kotlinx.coroutines.Dispatchers.Default) {agent.answer(config,"dummy-test-key","rule","q")}
        assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
        deferred.cancelAndJoin();assertTrue(deferred.isCancelled)
        assertEquals(1,server.requestCount)
    }
    @Test fun structuredAgentReturnsStopAndReceivesExecutionErrors()=runBlocking {
        val stop="""{"action":"stop","purpose":"stop","summary":"重复操作失败"}"""
        val response=org.json.JSONObject().put("choices",org.json.JSONArray().put(org.json.JSONObject().put("finish_reason","stop")
            .put("message",org.json.JSONObject().put("content",stop))))
        server.enqueue(MockResponse().setBody(response.toString()))
        val observation="""{"history":[{"action":"tap","succeeded":false,"error":"ACTION_REJECTED"}]}"""
        assertEquals(stop,agent.decide(config,"dummy-test-key","Return one JSON action",observation,null))
        val request=server.takeRequest(2,TimeUnit.SECONDS)!!
        val body=org.json.JSONObject(request.body.readUtf8())
        assertEquals("json_object",body.getJSONObject("response_format").getString("type"))
        assertEquals(0,body.getInt("temperature"))
        assertTrue(body.getJSONArray("messages").getJSONObject(1).getString("content").contains("ACTION_REJECTED"))
    }
    @Test fun measuresReportedUsageWithoutInventingMissingCounts()=runBlocking {
        val answer=org.json.JSONObject().put("choices",org.json.JSONArray().put(org.json.JSONObject().put("finish_reason","stop")
            .put("message",org.json.JSONObject().put("content","{}")))).put("usage",org.json.JSONObject().put("prompt_tokens",123).put("completion_tokens",17))
        server.enqueue(MockResponse().setBody(answer.toString()))
        val measured=agent.decideMeasured(config,"dummy-test-key","JSON","question",null)
        assertEquals(123L,measured.promptTokens);assertEquals(17L,measured.completionTokens)
        answer.remove("usage");server.enqueue(MockResponse().setBody(answer.toString()))
        val unknown=agent.decideMeasured(config,"dummy-test-key","JSON","question",null)
        assertNull(unknown.promptTokens);assertNull(unknown.completionTokens)
    }
}
