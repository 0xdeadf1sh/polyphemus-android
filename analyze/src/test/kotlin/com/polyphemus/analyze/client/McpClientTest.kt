package com.polyphemus.analyze.client

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class McpClientTest {
    private val server = MockWebServer()
    private var offline = false

    @Before fun start() = server.start()

    @After fun stop() = server.shutdown()

    private fun client(): McpClient {
        val url = server.url("/").toString()
        return McpClient(
            PolyphemusApi(
                config = { ServerConfig(url, server.hostName.lowercase()) },
                token = { BoundToken(originOf(url)!!, "ab".repeat(32)) },
                offline = { offline },
                io = Dispatchers.Unconfined,
            ),
        )
    }

    private fun reply(result: String) = server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"result":$result}"""))

    private fun welcome(version: String = "2025-11-25") {
        reply("""{"protocolVersion":"$version","capabilities":{}}""")
        server.enqueue(MockResponse().setResponseCode(202))
    }

    private fun method() = server.takeRequest().let { r -> r.body.readUtf8().substringAfter("\"method\":\"").substringBefore('"') to r.getHeader("MCP-Protocol-Version") }

    @Test fun `it introduces itself once and then only calls`() = runTest {
        welcome("2025-06-18")
        repeat(2) { reply("""{"content":[],"structuredContent":{"n":"$it"},"isError":false}""") }
        val c = client()
        assertEquals("0", c.call("list_models")["n"]?.jsonPrimitive?.contentOrNull)
        assertEquals("1", c.call("model_details", JsonObject(mapOf("model" to JsonPrimitive("eye"))))["n"]?.jsonPrimitive?.contentOrNull)
        assertEquals("initialize" to null, method())
        assertEquals("notifications/initialized" to "2025-06-18", method())
        assertEquals("tools/call" to "2025-06-18", method())
        val last = server.takeRequest()
        assertEquals("/mcp", last.path)
        assertTrue("text/event-stream" in last.getHeader("Accept")!!)
        assertTrue("\"arguments\":{\"model\":\"eye\"}" in last.body.readUtf8())
    }

    @Test fun `a refused call says why`() = runTest {
        welcome()
        reply("""{"content":[{"type":"text","text":"no such\nmodel"}],"isError":true}""")
        server.enqueue(MockResponse().setBody("""{"jsonrpc":"2.0","id":1,"error":{"code":-32602,"message":"no such tool"}}"""))
        val c = client()
        for (why in listOf("no such model", "no such tool")) {
            try {
                c.call("x")
                fail(why)
            } catch (e: McpException) {
                assertEquals(why, e.message)
            }
        }
    }

    @Test fun `a server that was replaced is greeted again`() = runTest {
        welcome()
        reply("""{"structuredContent":{}}""")
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"bad_request"}"""))
        welcome("2025-06-18")
        reply("""{"structuredContent":{"ok":"1"}}""")
        val c = client()
        c.call("x")
        assertEquals(setOf("ok"), c.call("x").keys)
    }

    @Test fun `offline nothing is sent`() = runTest {
        offline = true
        try {
            client().call("list_models")
            fail("sent while offline")
        } catch (e: RefusedException) {
            assertEquals(RefusedException.Reason.OFFLINE, e.reason)
        }
        assertEquals(0, server.requestCount)
    }
}
