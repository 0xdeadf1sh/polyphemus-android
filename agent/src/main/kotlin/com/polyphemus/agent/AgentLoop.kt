package com.polyphemus.agent

import com.polyphemus.agent.chat.ChatRequest
import com.polyphemus.agent.chat.ContextPlan
import com.polyphemus.agent.chat.ContextPlanner
import com.polyphemus.agent.chat.Delta
import com.polyphemus.agent.chat.Engine
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Sampling
import com.polyphemus.agent.chat.Timings
import com.polyphemus.agent.chat.ToolCall
import com.polyphemus.agent.chat.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

sealed interface AgentEvent {
    /** A request is about to leave; [plan] is everything in it. */
    data class Asking(val plan: ContextPlan) : AgentEvent
    data class Thinking(val soFar: Int) : AgentEvent
    data class Saying(val face: Face?, val text: String) : AgentEvent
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
) {
    suspend fun turn(session: List<Msg>, setup: AgentSetup, on: suspend (AgentEvent) -> Unit, live: (AgentEvent) -> Unit) {
        val log = session.toMutableList()
        val done = HashMap<String, String>()
        var errors = 0
        for (step in 0..MAX_STEPS) {
            // The last request offers no tools, so the model has to answer with what it has.
            val last = step == MAX_STEPS || errors >= MAX_ERRORS
            val tools = if (last) emptyList() else setup.tools
            val plan = ContextPlanner.plan(setup.system, tools, log, setup.contextSize)
            on(AgentEvent.Asking(plan))
            val text = StringBuilder()
            var thought = 0
            val reply = engine.complete(
                ChatRequest(setup.system, plan.messages, tools, ContextPlanner.REPLY_TOKENS, setup.sampling, setup.media),
            ) { d ->
                when (d) {
                    is Delta.Text -> {
                        text.append(d.text)
                        val (face, words) = Face.splitPartial(text.toString())
                        live(AgentEvent.Saying(face, words))
                    }
                    is Delta.Thought -> { thought += d.text.length; live(AgentEvent.Thinking(thought)) }
                    is Delta.Calling -> live(AgentEvent.Thinking(thought))
                }
            }
            on(AgentEvent.Measured(reply.timings))
            val call = reply.calls.firstOrNull()
            if (call == null || last) {
                val answer = Msg.Assistant(reply.text)
                on(AgentEvent.Added(answer))
                val (face, words) = Face.split(reply.text)
                on(AgentEvent.Saying(face, words))
                return
            }
            // Unreadable arguments are never sent back: the server refuses the whole request.
            val args = runCatching { Json.parseToJsonElement(call.arguments.ifBlank { "{}" }) as JsonObject }.getOrNull()
            val clean = if (args == null) call.copy(arguments = "{}") else call
            val said = Msg.Assistant(reply.text, listOf(clean))
            log += said
            on(AgentEvent.Added(said))
            on(AgentEvent.ToolStarted(clean))
            val began = clock()
            val key = call.name + call.arguments
            val result = when {
                args == null -> ToolResult.error("the arguments were cut off; write a shorter call")
                key in done -> ToolResult.error("you already did exactly this. Use that result and answer.")
                else -> host.call(call.name, args)
            }
            done[key] = result.text
            errors = if (result.ok) 0 else errors + 1
            on(AgentEvent.ToolEnded(clean, result, clock() - began))
            val heard = Msg.Tool(clean.id, clean.name, result.text, result.media)
            log += heard
            on(AgentEvent.Added(heard))
        }
    }

    private companion object {
        const val MAX_STEPS = 8
        const val MAX_ERRORS = 4
    }
}
