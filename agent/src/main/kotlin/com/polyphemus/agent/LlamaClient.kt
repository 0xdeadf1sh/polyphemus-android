package com.polyphemus.agent

import com.polyphemus.agent.chat.ChatRequest
import com.polyphemus.agent.chat.ChatWire
import com.polyphemus.agent.chat.Delta
import com.polyphemus.agent.chat.Engine
import com.polyphemus.agent.chat.Reply
import com.polyphemus.agent.chat.SafeJson
import com.polyphemus.core.common.serverUrlValid
import com.polyphemus.core.common.transportAllowed
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import timber.log.Timber
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Why a server gave nothing; the first four are decided on the phone, before any byte leaves. */
enum class AgentFail { OFF, OFFLINE, BAD_URL, CLEARTEXT, UNREACHABLE, KEY, LOADING, HTTP, BAD_REPLY }

class AgentException(val why: AgentFail, val status: Int? = null) : IOException("$why ${status ?: ""}".trim())

/** A model a server offers. [context] is null until the server has it loaded. */
data class RemoteModel(
    val id: String,
    val loaded: Boolean = true,
    val image: Boolean = false,
    val audio: Boolean = false,
    val context: Int? = null,
    val params: Long? = null,
    val bytes: Long? = null,
) {
    /** The id is a file path by default; only its last part is worth showing. */
    val label: String get() = id.substringAfterLast('/').removeSuffix(".gguf").ifEmpty { id }
}

/** Talks to `llama-server`. The switches and the transport rule are read before every request. */
class LlamaClient(
    private val allowed: suspend () -> Boolean,
    private val offline: suspend () -> Boolean,
    private val apiKey: suspend (serverId: String) -> String?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        // A redirect could carry the prompt to a host the user never named.
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
) {
    /** Never loads a model: a router is asked for its list and for what is already running. */
    suspend fun models(server: AgentServer): List<RemoteModel> {
        val listed = parseModels(get(server, "v1/models"))
        return listed.map { m ->
            if (!m.loaded) return@map m
            val props = try {
                get(server, "props", "model" to m.id, "autoload" to "false")
            } catch (e: AgentException) {
                if (e.why != AgentFail.HTTP && e.why != AgentFail.BAD_REPLY && e.why != AgentFail.LOADING) throw e
                return@map m
            }
            withProps(m, props)
        }
    }

    /** [server]'s model as an [Engine]; every request passes the same switches as [models]. */
    fun engine(server: AgentServer): Engine = object : Engine {
        override suspend fun complete(request: ChatRequest, on: (Delta) -> Unit): Reply {
            val began = System.currentTimeMillis()
            val body = ChatWire.body(request, server.model).toRequestBody(JSON_TYPE)
            val reader = ChatWire.Reader(began, System::currentTimeMillis, on)
            val post = open(server, "v1/chat/completions").header("Accept", "text/event-stream").post(body).build()
            try {
                fetch(post, patient) { source ->
                    var read = 0L
                    while (true) {
                        val line = line(source) ?: break
                        read += line.length
                        if (read > MAX_STREAM) throw AgentException(AgentFail.BAD_REPLY)
                        if (!line.startsWith("data:")) continue
                        val payload = line.substring(5).trim()
                        if (payload == "[DONE]") break
                        reader.line(payload)
                    }
                }
            } catch (e: ChatWire.ServerSaid) {
                Timber.tag("LlamaClient").w("server stopped the reply")
                throw AgentException(AgentFail.HTTP)
            } catch (e: SerializationException) {
                throw AgentException(AgentFail.BAD_REPLY)
            }
            return reader.reply()
        }
    }

    /** The next line, or null at the end; one without an end is refused, not gathered. */
    private fun line(source: BufferedSource): String? {
        val end = source.indexOf('\n'.code.toByte(), 0L, MAX_LINE)
        if (end >= 0) return source.readUtf8(end + 1).trimEnd('\r', '\n')
        if (source.request(MAX_LINE)) throw AgentException(AgentFail.BAD_REPLY)
        return if (source.exhausted()) null else source.readUtf8()
    }

    // A long prompt is silent while the server reads it, so only the connection is hurried.
    private val patient = http.newBuilder().readTimeout(10, TimeUnit.MINUTES).writeTimeout(2, TimeUnit.MINUTES).build()

    private suspend fun open(server: AgentServer, path: String, vararg query: Pair<String, String>): Request.Builder {
        if (!allowed()) throw AgentException(AgentFail.OFF)
        if (offline()) throw AgentException(AgentFail.OFFLINE)
        if (!serverUrlValid(server.url)) throw AgentException(AgentFail.BAD_URL)
        if (!transportAllowed(server.url, server.cleartextHost)) throw AgentException(AgentFail.CLEARTEXT)
        val url: HttpUrl = server.url.toHttpUrl().newBuilder().addPathSegments(path)
            .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val request = Request.Builder().url(url).header("Accept", "application/json")
        apiKey(server.id)?.let { key ->
            if (key.any { it.code !in 0x21..0x7e }) throw AgentException(AgentFail.KEY)
            request.header("Authorization", "Bearer $key")
        }
        return request
    }

    private suspend fun get(server: AgentServer, path: String, vararg query: Pair<String, String>): JsonObject {
        val text = fetch(open(server, path, *query).build(), http) { source ->
            if (source.request(MAX_REPLY + 1)) throw AgentException(AgentFail.BAD_REPLY)
            source.buffer.readUtf8()
        }
        return runCatching { SafeJson.parse(text) as JsonObject }
            .getOrElse { throw AgentException(AgentFail.BAD_REPLY) }
    }

    private suspend fun <T> fetch(request: Request, with: OkHttpClient, read: (BufferedSource) -> T): T = withContext(io) {
        val call = with.newCall(request)
        coroutineScope {
            // execute() blocks; cancelling this scope has to cancel the call itself.
            val watcher = launch(Dispatchers.Default, CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { r ->
                    when {
                        r.code == 401 || r.code == 403 -> throw AgentException(AgentFail.KEY, r.code)
                        r.code == 503 -> throw AgentException(AgentFail.LOADING, r.code)
                        !r.isSuccessful -> throw AgentException(AgentFail.HTTP, r.code)
                    }
                    read(r.body?.source() ?: throw AgentException(AgentFail.BAD_REPLY))
                }
            } catch (e: AgentException) {
                throw e
            } catch (e: IOException) {
                ensureActive()
                throw AgentException(AgentFail.UNREACHABLE)
            } finally {
                watcher.cancel()
            }
        }
    }

    internal companion object {
        private const val MAX_REPLY = 4L * 1024 * 1024
        private const val MAX_STREAM = 16L * 1024 * 1024
        private const val MAX_LINE = 1024L * 1024
        private val JSON_TYPE = "application/json".toMediaType()

        /** Models that cannot write text are left out; an absent field means text. */
        fun parseModels(root: JsonObject): List<RemoteModel> {
            val data = root["data"] as? JsonArray ?: throw AgentException(AgentFail.BAD_REPLY)
            return data.mapNotNull { it as? JsonObject }.mapNotNull { m ->
                val id = m.text("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val arch = m["architecture"] as? JsonObject
                val writes = arch.words("output_modalities")
                if (writes != null && "text" !in writes) return@mapNotNull null
                val reads = arch.words("input_modalities").orEmpty()
                val meta = m["meta"] as? JsonObject
                val status = (m["status"] as? JsonObject)?.text("value")
                RemoteModel(
                    id = id,
                    loaded = status == null || status == "loaded",
                    image = "image" in reads,
                    audio = "audio" in reads,
                    params = (meta?.get("n_params") as? JsonPrimitive)?.longOrNull,
                    bytes = (meta?.get("size") as? JsonPrimitive)?.longOrNull,
                )
            }
        }

        /** `/props` describes the running model, so what it says replaces what the list said. */
        fun withProps(m: RemoteModel, props: JsonObject): RemoteModel {
            val modes = props["modalities"] as? JsonObject
            val settings = props["default_generation_settings"] as? JsonObject
            return m.copy(
                image = (modes?.get("vision") as? JsonPrimitive)?.booleanOrNull ?: m.image,
                audio = (modes?.get("audio") as? JsonPrimitive)?.booleanOrNull ?: m.audio,
                context = (settings?.get("n_ctx") as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 },
            )
        }

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject?.words(key: String): Set<String>? =
            (this?.get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
    }
}
