package com.polyphemus.agent.chat

import com.polyphemus.agent.Quote
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class MediaKind { IMAGE, AUDIO }

/** A stored image or clip; the bytes live in the workspace store under [id]. */
@Serializable
data class MediaRef(val id: String, val kind: MediaKind, val mime: String)

@Serializable
data class ToolCall(val id: String, val name: String, val arguments: String)

/** One message of a session, as it is stored. [off] leaves it out of what the model is sent. */
@Serializable
sealed interface Msg {
    val off: Boolean

    @Serializable
    @SerialName("user")
    data class User(
        val text: String,
        val media: List<MediaRef> = emptyList(),
        val atMs: Long = 0L,
        /** Written by the app, not typed. Only workspaces from before 0.99.159 hold one. */
        val briefing: Boolean = false,
        override val off: Boolean = false,
        /** What the app adds for the model: the clock, notes, a predicted low. */
        val context: String = "",
    ) : Msg {
        val sent: String get() = listOf(context, text).filter { it.isNotBlank() }.joinToString("\n")
    }

    @Serializable
    @SerialName("assistant")
    data class Assistant(
        val text: String,
        val calls: List<ToolCall> = emptyList(),
        override val off: Boolean = false,
        /** The calculator's dose [text] repeats; the screen hides it once it has expired. */
        val quote: Quote? = null,
        /** For the screen alone: what it thought before [text], and for how long. Never sent. */
        val thought: String = "",
        val thoughtMs: Long = 0L,
        /** A sentence of [thought] named a dose and was cut. */
        val thoughtCut: Boolean = false,
    ) : Msg

    @Serializable
    @SerialName("tool")
    data class Tool(
        val callId: String,
        val name: String,
        val text: String,
        val media: List<MediaRef> = emptyList(),
        override val off: Boolean = false,
        /** Set by every run of the calculator. */
        val quote: Quote? = null,
        /** Writing the call and running it; null in workspaces from before 0.99.163. */
        val ms: Long? = null,
    ) : Msg
}

fun Msg.withOff(off: Boolean): Msg = when (this) {
    is Msg.User -> copy(off = off)
    is Msg.Assistant -> copy(off = off)
    is Msg.Tool -> copy(off = off)
}

/** What the server measured for one reply. [cached] prompt tokens were not read again. */
@Serializable
data class Timings(
    val prompt: Int = 0,
    val cached: Int = 0,
    val promptMs: Double = 0.0,
    val generated: Int = 0,
    val generatedMs: Double = 0.0,
    val firstTokenMs: Long = 0L,
    val totalMs: Long = 0L,
) {
    val promptPerSecond: Double get() = if (promptMs > 0) prompt * 1000.0 / promptMs else 0.0
    val generatedPerSecond: Double get() = if (generatedMs > 0) generated * 1000.0 / generatedMs else 0.0

    /** Everything in the context when the reply ended. */
    val contextUsed: Int get() = prompt + cached + generated
}

sealed interface Delta {
    data class Text(val text: String) : Delta
    data class Thought(val text: String) : Delta

    /** Sent as soon as the tool's name is known, before its arguments are complete. */
    data class Calling(val name: String) : Delta
}

class Reply(val text: String, val thought: String, val calls: List<ToolCall>, val cutOff: Boolean, val timings: Timings)

class ToolSpec(val name: String, val description: String, val params: List<Param> = emptyList()) {
    class Param(val name: String, val type: String, val description: String = "", val choices: List<String> = emptyList())
}

/** [messages] already fit the context; [media] resolves a reference to its bytes. */
class ChatRequest(
    val system: String,
    val messages: List<Msg>,
    val tools: List<ToolSpec>,
    val maxTokens: Int,
    val sampling: Sampling,
    val media: suspend (MediaRef) -> ByteArray?,
)

/** [thinkingTokens] 0 answers at once, -1 sets no limit. */
@Serializable
data class Sampling(
    val temperature: Double = 1.0,
    val topP: Double = 0.95,
    val topK: Int = 64,
    val thinkingTokens: Int = 0,
)

/** Where a model runs. The remote server is one; a model on the phone would be another. */
interface Engine {
    suspend fun complete(request: ChatRequest, on: (Delta) -> Unit): Reply
}
