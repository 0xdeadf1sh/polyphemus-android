package com.polyphemus.agent.chat

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.Base64

/** The `/v1/chat/completions` body and its event stream, as llama-server speaks them. */
internal object ChatWire {
    suspend fun body(request: ChatRequest, model: String?): String {
        val messages = buildJsonArray {
            add(buildJsonObject { put("role", "system"); put("content", request.system) })
            for (m in request.messages) if (!m.off) for (o in message(m, request.media)) add(o)
        }
        return buildJsonObject {
            model?.let { put("model", it) }
            put("messages", messages)
            if (request.tools.isNotEmpty()) put("tools", JsonArray(request.tools.map(::tool)))
            put("stream", true)
            putJsonObject("stream_options") { put("include_usage", true) }
            put("max_tokens", request.maxTokens)
            put("temperature", request.sampling.temperature)
            put("top_p", request.sampling.topP)
            put("top_k", request.sampling.topK)
            put("cache_prompt", true)
            put("timings_per_token", true)
            put("parallel_tool_calls", false)
            put("reasoning_budget_tokens", request.sampling.thinkingTokens)
            putJsonObject("chat_template_kwargs") { put("enable_thinking", request.sampling.thinkingTokens != 0) }
        }.toString()
    }

    /** Images go before the text and audio after it, the order Gemma is trained on. */
    private suspend fun message(m: Msg, bytes: suspend (MediaRef) -> ByteArray?): List<JsonObject> = when (m) {
        is Msg.User -> listOf(
            buildJsonObject {
                put("role", "user")
                put("content", content(m.sent, m.media, bytes))
            },
        )
        is Msg.Assistant -> listOf(
            buildJsonObject {
                put("role", "assistant")
                put("content", m.text)
                if (m.calls.isNotEmpty()) {
                    putJsonArray("tool_calls") {
                        m.calls.forEach { c ->
                            add(
                                buildJsonObject {
                                    put("id", c.id)
                                    put("type", "function")
                                    putJsonObject("function") { put("name", c.name); put("arguments", c.arguments) }
                                },
                            )
                        }
                    }
                }
            },
        )
        is Msg.Tool -> listOf(
            buildJsonObject {
                put("role", "tool")
                put("tool_call_id", m.callId)
                put("name", m.name)
                put("content", content(m.text, m.media, bytes))
            },
        )
    }

    private suspend fun content(text: String, media: List<MediaRef>, bytes: suspend (MediaRef) -> ByteArray?): JsonElement {
        val (images, clips) = media.partition { it.kind == MediaKind.IMAGE }
        val before = images.mapNotNull { r -> bytes(r)?.let { image(r.mime, it) } }
        val after = clips.mapNotNull { r -> bytes(r)?.let(::clip) }
        if (before.isEmpty() && after.isEmpty()) return JsonPrimitive(text)
        val words = if (text.isBlank()) emptyList() else listOf(buildJsonObject { put("type", "text"); put("text", text) })
        return JsonArray(before + words + after)
    }

    private fun image(mime: String, b: ByteArray) = buildJsonObject {
        put("type", "image_url")
        putJsonObject("image_url") { put("url", "data:$mime;base64,${Base64.getEncoder().encodeToString(b)}") }
    }

    private fun clip(b: ByteArray) = buildJsonObject {
        put("type", "input_audio")
        putJsonObject("input_audio") { put("data", Base64.getEncoder().encodeToString(b)); put("format", "wav") }
    }

    private fun tool(t: ToolSpec): JsonObject = buildJsonObject {
        put("type", "function")
        putJsonObject("function") {
            put("name", t.name)
            put("description", t.description)
            putJsonObject("parameters") {
                put("type", "object")
                putJsonObject("properties") {
                    t.params.forEach { p ->
                        putJsonObject(p.name) {
                            put("type", p.type)
                            if (p.description.isNotEmpty()) put("description", p.description)
                            if (p.choices.isNotEmpty()) putJsonArray("enum") { p.choices.forEach { add(it) } }
                        }
                    }
                }
                putJsonArray("required") { t.params.forEach { add(it.name) } }
            }
        }
    }

    /** Folds the event stream into a [Reply]; [line] takes one `data:` payload. */
    class Reader(private val startedMs: Long, private val clock: () -> Long, private val on: (Delta) -> Unit) {
        private val text = StringBuilder()
        private val thought = StringBuilder()
        private val calls = sortedMapOf<Int, Partial>()
        private var finish: String? = null
        private var first = 0L
        private var taken = 0
        private var timings: JsonObject? = null

        private class Partial(var id: String = "", var name: String = "", val args: StringBuilder = StringBuilder())

        fun line(payload: String) {
            val o = SafeJson.parse(payload) as? JsonObject ?: return
            (o["error"] as? JsonObject)?.let { throw ServerSaid(it.string("message").orEmpty()) }
            (o["timings"] as? JsonObject)?.let { timings = it }
            val choice = (o["choices"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return
            choice.string("finish_reason")?.let { finish = it }
            val d = choice["delta"] as? JsonObject ?: return
            d.string("reasoning_content")?.let { seen(); take(it); thought.append(it); on(Delta.Thought(it)) }
            d.string("content")?.takeIf { it.isNotEmpty() }?.let { seen(); take(it); text.append(it); on(Delta.Text(it)) }
            (d["tool_calls"] as? JsonArray)?.forEach { c ->
                val call = c as? JsonObject ?: return@forEach
                val p = calls.getOrPut((call["index"] as? JsonPrimitive)?.intOrNull ?: calls.size) { Partial() }
                call.string("id")?.let { take(it); p.id = it }
                val f = call["function"] as? JsonObject ?: return@forEach
                f.string("name")?.takeIf { it.isNotEmpty() }?.let { seen(); take(it); p.name = it; on(Delta.Calling(it)) }
                f.string("arguments")?.let { take(it); p.args.append(it) }
            }
        }

        /** `max_tokens` is a request the server may ignore, so the length is held here too. */
        private fun take(s: String) {
            taken += s.length
            if (taken > MAX_CHARS) throw SerializationException("reply too long")
        }

        private fun seen() {
            if (first == 0L) first = clock()
        }

        fun reply(): Reply {
            val t = timings
            fun int(k: String) = (t?.get(k) as? JsonPrimitive)?.intOrNull ?: 0
            fun ms(k: String) = (t?.get(k) as? JsonPrimitive)?.doubleOrNull ?: 0.0
            val done = clock()
            return Reply(
                text = text.toString().trim(),
                thought = thought.toString().trim(),
                calls = calls.map { (i, p) -> ToolCall(p.id.ifEmpty { "call_${startedMs}_$i" }, p.name, p.args.toString()) }
                    .filter { it.name.isNotEmpty() },
                cutOff = finish == "length",
                timings = Timings(
                    prompt = int("prompt_n"),
                    cached = int("cache_n"),
                    promptMs = ms("prompt_ms"),
                    generated = int("predicted_n"),
                    generatedMs = ms("predicted_ms"),
                    firstTokenMs = if (first == 0L) done - startedMs else first - startedMs,
                    totalMs = done - startedMs,
                ),
            )
        }
    }

    /** Several times what the longest reply asked for can hold. */
    private const val MAX_CHARS = 20_000

    /** An error object inside an otherwise successful stream. */
    class ServerSaid(message: String) : Exception(message)

    private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
}
