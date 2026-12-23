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
        assertEquals("42",agent.askQuestion(config,"dummy-test-key","6*7"))
        val request=server.takeRequest(2,TimeUnit.SECONDS)!!
        assertEquals("/v1/chat/completions",request.path)
        assertEquals("Bearer dummy-test-key",request.getHeader("Authorization"))
        assertFalse(request.body.readUtf8().contains("dummy-test-key"))
    }
    @Test fun redirectsDoNotForwardCredentials()=runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).addHeader("Location",server.url("/stolen")))
        val failure=try {agent.askQuestion(config,"dummy-test-key","q");null} catch(e: ApiException){e}
        assertEquals(302,failure?.statusCode);assertEquals(1,server.requestCount)
    }
    @Test fun providerErrorBodiesAndOversizedAnswersAreNotShown()=runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("sensitive-debug-content"))
        val error=try {agent.askQuestion(config,"dummy-test-key","q");null} catch(e: StudyException){e}
        assertNotNull(error);assertFalse(error!!.userMessage.contains("sensitive-debug-content"))
        server.enqueue(MockResponse().setBody("x".repeat(2_000_001)))
        val large=try {agent.askQuestion(config,"dummy-test-key","q");null} catch(e: StudyException){e}
        assertTrue(large!!.userMessage.contains("过大"))
    }
    @Test fun cancellationDoesNotDeliverLateAnswer()=runBlocking {
        server.enqueue(MockResponse().setBody("{\"choices\":[]}").setBodyDelay(2,TimeUnit.SECONDS))
        val deferred=async(kotlinx.coroutines.Dispatchers.Default) {agent.askQuestion(config,"dummy-test-key","q")}
        assertNotNull(server.takeRequest(3,TimeUnit.SECONDS))
        deferred.cancelAndJoin();assertTrue(deferred.isCancelled)
        assertEquals(1,server.requestCount)
    }
    @Test fun connectionProbesUseOriginalTwoMessageFormat()=runBlocking {
        val rule="Only return the final answer."
        val image="data:image/png;base64,abc"
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"2"}}]}"""))
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"stop","message":{"content":"42"}}]}"""))
        assertEquals("2",agent.answer(config,"test-key",rule,"1 + 1 = ?"))
        assertEquals("42",agent.answer(config,"test-key",rule,"Answer the question in the image.",image))
        repeat(2) { index ->
            val request=server.takeRequest(2,TimeUnit.SECONDS)!!
            assertEquals("/v1/chat/completions",request.path)
            assertEquals("Bearer test-key",request.getHeader("Authorization"))
            val messages=org.json.JSONObject(request.body.readUtf8()).getJSONArray("messages")
            assertEquals(2,messages.length())
            assertEquals("system",messages.getJSONObject(0).getString("role"))
            assertEquals(rule,messages.getJSONObject(0).getString("content"))
            val user=messages.getJSONObject(1)
            assertEquals("user",user.getString("role"))
            if(index==0) {
                assertEquals("1 + 1 = ?",user.getString("content"))
            } else {
                val parts=user.getJSONArray("content")
                assertEquals("Answer the question in the image.",parts.getJSONObject(0).getString("text"))
                assertEquals(image,parts.getJSONObject(1).getJSONObject("image_url").getString("url"))
            }
        }
        assertEquals(2,server.requestCount)
    }
    @Test fun oneManualSubmissionSendsOnlyTheCurrentQuestionAndPreservesNewlines()=runBlocking {
        val reply="第一行\n\n**第二行**  \n"
        val body=org.json.JSONObject().put("choices",org.json.JSONArray().put(org.json.JSONObject()
            .put("finish_reason","stop").put("message",org.json.JSONObject().put("content",reply))))
        server.enqueue(MockResponse().setBody(body.toString()))
        assertEquals(reply,agent.askQuestion(config,"dummy-test-key","第一题\nA. 甲\nB. 乙"))
        val posted=org.json.JSONObject(server.takeRequest(2,TimeUnit.SECONDS)!!.body.readUtf8())
        assertFalse(posted.has("response_format"))
        val messages=posted.getJSONArray("messages")
        assertEquals(1,messages.length())
        assertEquals("答案是什么？\n\n第一题\nA. 甲\nB. 乙",messages.getJSONObject(0).getString("content"))
        assertEquals(1,server.requestCount)
    }
}
