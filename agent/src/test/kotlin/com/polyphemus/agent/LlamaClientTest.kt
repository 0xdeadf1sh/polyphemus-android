package com.polyphemus.agent

import com.polyphemus.agent.chat.ChatRequest
import com.polyphemus.agent.chat.Delta
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Sampling
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LlamaClientTest {
    private val web = MockWebServer()
    private var allowed = true
    private var offline = false
    private var key: String? = null
    private val client = LlamaClient({ allowed }, { offline }, { key })
    private lateinit var server: AgentServer

    @Before fun up() {
        web.start()
        server = AgentServer("s", "pc", "http://${web.hostName}:${web.port}", cleartextHost = web.hostName)
    }

    @After fun down() = web.shutdown()

    private fun reply(body: String, code: Int = 200) = web.enqueue(MockResponse().setResponseCode(code).setBody(body))

    private fun failure(s: AgentServer = server): AgentException = runBlocking {
        try {
            client.models(s)
            throw AssertionError("expected a refusal")
        } catch (e: AgentException) {
            e
        }
    }

    @Test fun readsTheModelAndItsRunningContext() = runBlocking {
        reply("""{"data":[{"id":"../m/Qwen-Q4.gguf","meta":{"n_params":8030261312,"size":4912898304}}]}""")
        reply("""{"default_generation_settings":{"n_ctx":32768},"modalities":{"vision":true,"audio":false}}""")
        val m = client.models(server).single()
        assertEquals("Qwen-Q4", m.label)
        assertEquals(32768, m.context)
        assertEquals(8030261312L, m.params)
        assertTrue(m.image)
        assertFalse(m.audio)
        assertEquals("/v1/models", web.takeRequest().path)
        assertEquals("false", web.takeRequest().requestUrl!!.queryParameter("autoload"))
    }

    @Test fun anUnloadedModelIsNotAskedAbout() = runBlocking {
        reply(
            """{"data":[{"id":"a","status":{"value":"unloaded"},"architecture":{"input_modalities":["text","audio"],
               "output_modalities":["text"]}},{"id":"tts","architecture":{"output_modalities":["audio"]}}]}""",
        )
        val m = client.models(server).single()
        assertFalse(m.loaded)
        assertTrue(m.audio)
        assertNull(m.context)
        assertEquals(1, web.requestCount)
    }

    @Test fun aServerWithoutPropsStillListsItsModels() = runBlocking {
        reply("""{"data":[{"id":"a"}]}""")
        reply("{}", 404)
        assertEquals("a", client.models(server).single().id)
    }

    @Test fun nothingLeavesWhileSwitchedOffOrOffline() {
        allowed = false
        assertEquals(AgentFail.OFF, failure().why)
        allowed = true
        offline = true
        assertEquals(AgentFail.OFFLINE, failure().why)
        assertEquals(0, web.requestCount)
    }

    @Test fun plainHttpNeedsTheOptIn() {
        assertEquals(AgentFail.CLEARTEXT, failure(server.copy(cleartextHost = null)).why)
        assertEquals(AgentFail.CLEARTEXT, failure(server.copy(cleartextHost = "other")).why)
        assertEquals(0, web.requestCount)
    }

    @Test fun theKeyIsSentAsBearerAndARedirectIsNotFollowed() {
        key = "k1"
        web.enqueue(MockResponse().setResponseCode(302).setHeader("Location", web.url("/elsewhere")))
        assertEquals(AgentFail.HTTP, failure().why)
        assertEquals("Bearer k1", web.takeRequest().getHeader("Authorization"))
        assertEquals(1, web.requestCount)
    }

    @Test fun namesTheFailure() {
        reply("{}", 401)
        assertEquals(AgentFail.KEY, failure().why)
        reply("{}", 503)
        assertEquals(AgentFail.LOADING, failure().why)
        reply("<html>")
        assertEquals(AgentFail.BAD_REPLY, failure().why)
        assertEquals(AgentFail.UNREACHABLE, failure(server.copy(url = "http://${web.hostName}:1")).why)
    }

    @Test fun streamsAReplyWithItsToolCall() = runBlocking {
        val lines = listOf(
            """{"choices":[{"delta":{"reasoning_content":"hm"}}]}""",
            """{"choices":[{"delta":{"content":"[cur"}}]}""",
            """{"choices":[{"delta":{"content":"ious] Let me look."}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"a1","function":{"name":"sql","arguments":"{\"que"}}]}}]}""",
            """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"ry\":\"SELECT 1\"}"}}]}}]}""",
            """{"choices":[{"finish_reason":"tool_calls","delta":{}}],"timings":{"prompt_n":20,"cache_n":700,
               "prompt_ms":10.0,"predicted_n":40,"predicted_ms":1000.0}}""".replace("\n", ""),
            "[DONE]",
        )
        web.enqueue(MockResponse().setBody(lines.joinToString("") { "data: $it\n\n" }))
        val seen = mutableListOf<Delta>()
        val request = ChatRequest("sys", listOf(Msg.User("hi")), AgentTools.specs(DataGroup.DEFAULT, false), 100, Sampling()) { null }
        val reply = client.engine(server.copy(model = "m")).complete(request) { seen += it }
        assertEquals("[curious] Let me look.", reply.text)
        assertEquals("""{"query":"SELECT 1"}""", reply.calls.single().arguments)
        assertEquals(40.0, reply.timings.generatedPerSecond, 1e-9)
        assertEquals(760, reply.timings.contextUsed)
        assertTrue(Delta.Calling("sql") in seen && Delta.Thought("hm") in seen)
        val sent = web.takeRequest().body.readUtf8()
        assertTrue(""""model":"m"""" in sent && """"content":"hi"""" in sent)
    }

    @Test fun picturesGoBeforeTheWordsAndSoundAfter() = runBlocking {
        web.enqueue(MockResponse().setBody("data: [DONE]\n\n"))
        val media = listOf(MediaRef("a", MediaKind.AUDIO, "audio/wav"), MediaRef("i", MediaKind.IMAGE, "image/jpeg"))
        val request = ChatRequest("s", listOf(Msg.User("look", media)), emptyList(), 100, Sampling()) { it.id.toByteArray() }
        client.engine(server).complete(request) {}
        val sent = web.takeRequest().body.readUtf8()
        assertTrue(sent.indexOf("image_url") < sent.indexOf("\"look\"") && sent.indexOf("\"look\"") < sent.indexOf("input_audio"))
    }

    /** Each of these once ended the process, and the CGM service with it. */
    @Test fun aHostileStreamIsRefused() {
        val word = """data: {"choices":[{"delta":{"content":"${"a".repeat(900)}"}}]}""" + "\n\n"
        for (body in listOf("data: " + "[".repeat(200_000) + "\n\n", "data: " + "a".repeat(3_000_000), word.repeat(60))) {
            web.enqueue(MockResponse().setBody(body))
            val request = ChatRequest("s", listOf(Msg.User("hi")), emptyList(), 100, Sampling()) { null }
            val why = runBlocking { runCatching { client.engine(server).complete(request) {} }.exceptionOrNull() as AgentException }
            assertEquals(AgentFail.BAD_REPLY, why.why)
        }
        reply("""{"data":${"[".repeat(200_000)}""")
        assertEquals(AgentFail.BAD_REPLY, failure().why)
    }

    @Test fun aPromptIsNotSentWhileOffline() {
        offline = true
        val request = ChatRequest("s", listOf(Msg.User("secret")), emptyList(), 100, Sampling()) { null }
        val why = runBlocking { runCatching { client.engine(server).complete(request) {} }.exceptionOrNull() as AgentException }
        assertEquals(AgentFail.OFFLINE, why.why)
        assertEquals(0, web.requestCount)
    }

    @Test fun cancellingStopsARequestInFlight() = runBlocking {
        web.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.Default) { started.complete(Unit); client.models(server) }
        started.await()
        web.takeRequest()
        withTimeout(3_000) { job.cancelAndJoin() }
    }
}
