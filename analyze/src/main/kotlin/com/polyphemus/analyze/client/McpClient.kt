package com.polyphemus.analyze.client

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** The server answered, and the answer is a refusal or not MCP. */
class McpException(message: String) : IOException(message)

/** Client of polyphemus-backend platform/SPEC.md §3.1, behind [PolyphemusApi]'s own gates. */
class McpClient(private val api: PolyphemusApi) {
    private val ids = AtomicLong()

    /** The protocol version agreed with the server. */
    @Volatile private var agreed: String? = null

    /** [tool]'s structured result. */
    suspend fun call(tool: String, arguments: JsonObject = JsonObject(emptyMap())): JsonObject {
        val known = agreed
        val params = buildJsonObject {
            put("name", tool)
            put("arguments", arguments)
        }
        val result = try {
            ask("tools/call", params, known ?: hello())
        } catch (e: ApiException) {
            // The server may have been replaced by one that speaks another version.
            agreed = null
            if (known == null || e.status != 400) throw e
            ask("tools/call", params, hello())
        }
        val error = (result["isError"] as? JsonPrimitive)?.booleanOrNull == true
        if (error) {
            val said = ((result["content"] as? JsonArray)?.firstOrNull() as? JsonObject)?.get("text").text()
            throw McpException(PolyphemusApi.cleanMessage(said.orEmpty()))
        }
        return result["structuredContent"] as? JsonObject ?: throw McpException("no structured result")
    }

    private suspend fun hello(): String {
        val params = buildJsonObject {
            put("protocolVersion", PROTOCOL)
            put("capabilities", JsonObject(emptyMap()))
            put("clientInfo", buildJsonObject { put("name", "polyphemus"); put("version", "1") })
        }
        val version = ask("initialize", params, null)["protocolVersion"].text()
        if (version !in SPOKEN) throw McpException("unknown protocol version")
        api.mcp(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }, version)
        agreed = version
        return version!!
    }

    private suspend fun ask(method: String, params: JsonObject, protocol: String?): JsonObject {
        val message = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", ids.incrementAndGet())
            put("method", method)
            put("params", params)
        }
        val reply = api.mcp(message, protocol) ?: throw McpException("no answer")
        (reply["error"] as? JsonObject)?.let { throw McpException(PolyphemusApi.cleanMessage(it["message"].text().orEmpty())) }
        return reply["result"] as? JsonObject ?: throw McpException("no result")
    }

    private fun JsonElement?.text(): String? = (this as? JsonPrimitive)?.contentOrNull

    companion object {
        const val PROTOCOL = "2025-11-25"
        private val SPOKEN = setOf(PROTOCOL, "2025-06-18")
    }
}
