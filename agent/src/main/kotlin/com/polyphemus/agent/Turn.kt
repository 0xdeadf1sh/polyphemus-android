package com.polyphemus.agent

import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.SafeJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** One thing the model did, in the order it did them. */
sealed interface Step {
    /** [cut]: a sentence naming a dose was removed. */
    data class Thought(val text: String, val ms: Long, val cut: Boolean) : Step

    /** [quote]: the calculator's dose [text] repeats. */
    data class Said(val text: String, val quote: Quote?) : Step {
        fun expired(by: String): String = blank(text, quote, by)
    }

    /** [result] is null while it runs, and for good if it was stopped. */
    data class Used(val tool: String, val arguments: String, val result: String?, val ms: Long?, val quote: Quote?) : Step {
        val failed: Boolean get() = result?.startsWith(ToolResult.ERROR) == true

        /** The arguments, one to a line. */
        val asked: String
            get() = (runCatching { SafeJson.parse(arguments) }.getOrNull() as? JsonObject).orEmpty().entries
                .joinToString("\n") { (k, v) -> "$k: ${(v as? JsonPrimitive)?.content ?: v}" }

        fun expired(by: String): String = blank(result.orEmpty(), quote, by)
    }

    data class Shown(val card: Placed) : Step
}

private fun blank(text: String, quote: Quote?, by: String): String = quote?.let { DoseGuard.blank(text, it, by) } ?: text

/** One question and everything it led to. [at] is the question's place in the messages. */
data class Turn(val question: String, val media: List<MediaRef>, val steps: List<Step>, val at: Int = -1) {
    private val said: List<Step.Said> get() = steps.filterIsInstance<Step.Said>()

    /** All it said; empty until its first message is complete. */
    val answer: String get() = said.joinToString("\n\n") { it.text }
    val cards: List<Placed> get() = steps.filterIsInstance<Step.Shown>().map { it.card }

    /** [answer] as it may still be read once its doses have expired. */
    fun expired(by: String): String = said.joinToString("\n\n") { it.expired(by) }
}

/** The clock older versions wrote in front of a question. */
private val CLOCK = Regex("""^\(It is [0-9: -]+\.\) """)

/** Oldest first. Saved replies are left out: they are already here as answers. */
fun Workspace.turns(): List<Turn> {
    val asks = messages.indices.filter { messages[it] is Msg.User }
    val shown = cards.filter { it.card !is Card.Finding }
    if (asks.isEmpty()) return if (shown.isEmpty()) emptyList() else listOf(Turn("", emptyList(), shown.map(Step::Shown)))
    val home = shown.groupBy { c -> asks.indexOfLast { (messages[it] as Msg.User).atMs <= c.atMs }.coerceAtLeast(0) }
    return asks.mapIndexed { n, at ->
        val ask = messages[at] as Msg.User
        Turn(
            question = if (ask.briefing) "" else ask.text.replace(CLOCK, ""),
            media = ask.media,
            steps = steps(messages.subList(at + 1, asks.getOrElse(n + 1) { messages.size }), home[n].orEmpty()),
            at = if (ask.briefing) -1 else at,
        )
    }.filter { it.question.isNotBlank() || it.media.isNotEmpty() || it.steps.isNotEmpty() }
}

/** A card follows the call that made it, or comes last; with no call, before the last message. */
private fun steps(replies: List<Msg>, cards: List<Placed>): List<Step> {
    val (own, others) = cards.partition { it.call == Placed.BY_USER }
    val left = others.toMutableList()
    val steps = ArrayList<Step>()
    replies.forEachIndexed { i, m ->
        if (m !is Msg.Assistant) return@forEachIndexed
        if (m.thoughtMs > 0) steps += Step.Thought(m.thought, m.thoughtMs, m.thoughtCut)
        Face.split(m.text).second.takeIf { it.isNotBlank() }?.let { steps += Step.Said(it, m.quote) }
        for (c in m.calls) {
            val result = (replies.getOrNull(i + 1) as? Msg.Tool)?.takeIf { it.callId == c.id }
            steps += Step.Used(c.name, c.arguments, result?.text, result?.ms, result?.quote)
            val made = left.filter { it.call == c.id }
            left -= made.toSet()
            steps += made.map(Step::Shown)
        }
    }
    val at = if (steps.lastOrNull() is Step.Said) steps.size - 1 else steps.size
    steps.addAll(at, left.map(Step::Shown))
    return steps + own.map(Step::Shown)
}

/** Replies the user saved, newest first. */
val Workspace.saved: List<Placed> get() = cards.filter { it.card is Card.Finding }.asReversed()

/** Without its face: older versions saved one they did not know along with the words. */
val Card.Finding.words: String get() = Face.split(text).second
