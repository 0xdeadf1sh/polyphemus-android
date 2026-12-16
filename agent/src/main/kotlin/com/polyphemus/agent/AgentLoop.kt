package com.polyphemus.agent

import com.polyphemus.agent.chat.ChatRequest
import com.polyphemus.agent.chat.ContextPlan
import com.polyphemus.agent.chat.ContextPlanner
import com.polyphemus.agent.chat.Delta
import com.polyphemus.agent.chat.Engine
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.SafeJson
import com.polyphemus.agent.chat.Sampling
import com.polyphemus.agent.chat.Timings
import com.polyphemus.agent.chat.ToolCall
import com.polyphemus.agent.chat.ToolSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

sealed interface AgentEvent {
    /** A request is about to leave; [plan] is everything in it. */
    data class Asking(val plan: ContextPlan) : AgentEvent
    data object Thinking : AgentEvent
    data class Thought(val ms: Long) : AgentEvent

    /** It is writing a call of [tool], which may take longer than running it. */
    data class Calling(val tool: String) : AgentEvent

    /** [doseRemoved]: the model wrote an insulin amount of its own, which was cut. */
    data class Saying(val face: Face?, val text: String, val doseRemoved: Boolean = false) : AgentEvent
    data class Measured(val timings: Timings) : AgentEvent
    data class ToolStarted(val call: ToolCall) : AgentEvent
    data class ToolEnded(val call: ToolCall, val result: ToolResult, val ms: Long) : AgentEvent

    /** Stored as it happens, so a stopped turn keeps what was done. */
    data class Added(val message: Msg) : AgentEvent
}

class AgentSetup(
    val system: String,
    val tools: List<ToolSpec>,
    val contextSize: Int,
    val sampling: Sampling,
    val media: suspend (MediaRef) -> ByteArray?,
)

/** One user turn: ask, run the tool it asked for, hand back the result, until it answers. */
class AgentLoop(
    private val engine: Engine,
    private val host: ToolHost,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Every insulin amount and daily total in the record, read by the app itself. */
    private val insulinLog: suspend () -> List<Double> = { emptyList() },
    /** Whether a dose of the calculator may still be repeated. */
    private val fresh: (Quote) -> Boolean = { false },
) {
    suspend fun turn(session: List<Msg>, setup: AgentSetup, on: suspend (AgentEvent) -> Unit, live: (AgentEvent) -> Unit) {
        val log = session.toMutableList()
        val ran = HashMap<String, String>()
        val names = setup.tools.map { it.name }.toSet()
        var errors = 0
        var calculatorRan = false
        // This turn's alone, and only what the record holds: a server can make SQL say anything.
        val logged = ArrayList<Double>()
        for (step in 0..MAX_STEPS) {
            // The last request offers no tools, so the model has to answer with what it has.
            val last = step == MAX_STEPS || errors >= MAX_ERRORS
            val tools = if (last) emptyList() else setup.tools
            val plan = ContextPlanner.plan(setup.system, tools, log, setup.contextSize)
            on(AgentEvent.Asking(plan))
            val text = StringBuilder()
            var thinkingFrom: Long? = null
            var thoughtMs = 0L
            var callingFrom: Long? = null
            fun thoughtOver() {
                val from = thinkingFrom ?: return
                if (thoughtMs > 0) return
                thoughtMs = (clock() - from).coerceAtLeast(1)
                live(AgentEvent.Thought(thoughtMs))
            }
            val reply = engine.complete(
                ChatRequest(setup.system, plan.messages, tools, ContextPlanner.replyTokens(setup.contextSize), setup.sampling, setup.media),
            ) { d ->
                when (d) {
                    is Delta.Text -> {
                        thoughtOver()
                        text.append(d.text)
                        val (face, words) = Face.splitPartial(text.toString())
                        val safe = DoseGuard.checkPartial(words, logged, calculatorRan, Quotes.of(log, fresh))
                        live(AgentEvent.Saying(face, safe.text, safe.removed))
                    }
                    is Delta.Thought -> if (thinkingFrom == null) {
                        thinkingFrom = clock()
                        live(AgentEvent.Thinking)
                    }
                    is Delta.Calling -> {
                        thoughtOver()
                        if (callingFrom == null) callingFrom = clock()
                        live(AgentEvent.Calling(d.name))
                    }
                }
            }
            thoughtOver()
            on(AgentEvent.Measured(reply.timings))
            // What is stored is what was shown, so an invented dose is not read back to it either.
            val (face, words) = Face.split(reply.text)
            val quotes = Quotes.of(log, fresh)
            val safe = DoseGuard.check(words, logged, calculatorRan, quotes)
            val stored = listOfNotNull(face?.let { "[${it.tag}]" }, safe.text.ifEmpty { null }).joinToString(" ")
            // Stored for good, so not even a current dose may stand in it.
            val thought = DoseGuard.check(reply.thought, logged, calculatorRan, Quotes(null, quotes.all))
            val answer = Msg.Assistant(
                stored, quote = safe.quote, thought = thought.text, thoughtMs = thoughtMs, thoughtCut = thought.removed,
            )
            val call = reply.calls.firstOrNull()
            if (call == null || last) {
                on(AgentEvent.Added(answer))
                on(AgentEvent.Saying(face, safe.text, safe.removed))
                return
            }
            // Unreadable arguments are never sent back: the server refuses the whole request.
            val args = runCatching { SafeJson.parse(call.arguments.ifBlank { "{}" }) as JsonObject }.getOrNull()
            // The name and the arguments are shown on screen, so neither may carry a dose.
            val clean = ToolCall(call.id, if (call.name in names) call.name else UNKNOWN, shown(args).toString())
            if (clean.name == AgentTools.DOSE) calculatorRan = true
            val said = answer.copy(calls = listOf(clean))
            log += said
            on(AgentEvent.Added(said))
            on(AgentEvent.Saying(face, safe.text, safe.removed))
            on(AgentEvent.ToolStarted(clean))
            val began = clock()
            val key = clean.name + clean.arguments
            val before = ran[key]
            val stillThere = before != null &&
                plan.messages.any { it is Msg.Tool && it.callId == before && it.text != ContextPlanner.GONE }
            val raw = when {
                args == null -> ToolResult.error("the arguments were cut off; write a shorter call")
                clean.name == UNKNOWN -> ToolResult.error("there is no such tool; use ${names.joinToString()}")
                stillThere -> ToolResult.error("you already did exactly this. Use that result and answer.")
                else -> host.call(clean.name, args)
            }
            ran[key] = clean.id
            val held = insulinLog()
            val quote = (raw.card as? Card.Dose)?.quote
            val known = held + raw.amounts + listOfNotNull(quote?.units)
            val result = ToolResult(raw.ok, DoseGuard.scrub(raw.text, known), raw.media, raw.card)
            logged += raw.amounts
            if (result.ok && "insulin" in clean.arguments.lowercase()) {
                logged += DoseGuard.numbersIn(result.text).filter { DoseGuard.holds(held, it) }
            }
            errors = if (result.ok) 0 else errors + 1
            val ended = clock()
            on(AgentEvent.ToolEnded(clean, result, ended - began))
            val heard = Msg.Tool(clean.id, clean.name, result.text, result.media, quote = quote, ms = ended - (callingFrom ?: began))
            log += heard
            on(AgentEvent.Added(heard))
        }
    }

    /** The user's likely next message. Same prompt and tools, so the server's cache holds. */
    suspend fun guess(session: List<Msg>, setup: AgentSetup): String? {
        val plan = ContextPlanner.plan(setup.system, setup.tools, session + Msg.User(Prompt.GUESS), setup.contextSize)
        val brief = if (setup.sampling.thinkingTokens == 0) 0 else GUESS_THINKING
        val reply = engine.complete(
            ChatRequest(setup.system, plan.messages, setup.tools, GUESS_TOKENS, setup.sampling.copy(thinkingTokens = brief), setup.media),
        ) {}
        return if (reply.calls.isNotEmpty() || reply.cutOff) null else guessIn(reply.text, Quotes.of(session) { false })
    }

    /** [session] in the model's own words, without any dose; null when it gave none. */
    suspend fun summary(session: List<Msg>, setup: AgentSetup): String? {
        // No tools: a small model would call one instead of writing.
        val plan = ContextPlanner.plan(setup.system, emptyList(), session + Msg.User(Prompt.COMPACT), setup.contextSize)
        val reply = engine.complete(
            ChatRequest(setup.system, plan.messages, emptyList(), SUMMARY_TOKENS, setup.sampling, setup.media),
        ) {}
        val words = Face.split(reply.text).second
        return DoseGuard.check(words, emptyList(), false, Quotes(null, Quotes.of(session) { false }.all)).text.ifBlank { null }
    }

    private suspend fun shown(args: JsonObject?): JsonObject {
        val held = insulinLog()
        fun clean(e: JsonElement): JsonElement = when (e) {
            is JsonObject -> JsonObject(e.mapValues { clean(it.value) })
            is JsonArray -> JsonArray(e.map(::clean))
            is JsonPrimitive -> if (e.isString) JsonPrimitive(DoseGuard.scrub(e.content, held)) else e
        }
        return clean(args ?: JsonObject(emptyMap())) as JsonObject
    }

    companion object {
        const val UNKNOWN = "unknown_tool"
        private const val MAX_STEPS = 8
        private const val MAX_ERRORS = 4
        private const val SUMMARY_TOKENS = 800
        private const val GUESS_THINKING = 64
        private const val GUESS_TOKENS = 160
        private const val GUESS_CHARS = 120

        /** Null for anything that does not read as one short message, or that names a dose. */
        fun guessIn(text: String, quotes: Quotes = Quotes.NONE): String? = Face.split(text).second.lines()
            .map { it.trim().trim('"', '\'', '“', '”', '„', '«', '»', '*', '-', ' ') }
            .firstOrNull { it.isNotEmpty() }
            ?.takeIf { it.length <= GUESS_CHARS && !DoseGuard.check(it, emptyList(), false, quotes).removed }
    }
}
