package com.polyphemus.agent

import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg

/** One question and everything it led to. [answer] is empty until the reply is complete. */
data class Turn(
    val question: String,
    val media: List<MediaRef>,
    val answer: String,
    val cards: List<Placed>,
    /** The calculator's dose [answer] repeats. */
    val quote: Quote? = null,
) {
    /** [answer] as it may still be read once its dose has expired. */
    fun expired(by: String): String = quote?.let { DoseGuard.blank(answer, it, by) } ?: answer
}

/** The clock older versions wrote in front of a question. */
private val CLOCK = Regex("""^\(It is [0-9: -]+\.\) """)

/** Oldest first. Saved replies are left out: they are already here as answers. */
fun Workspace.turns(): List<Turn> {
    val asks = messages.indices.filter { messages[it] is Msg.User }
    val shown = cards.filter { it.card !is Card.Finding }
    if (asks.isEmpty()) return if (shown.isEmpty()) emptyList() else listOf(Turn("", emptyList(), "", shown))
    val home = shown.groupBy { c -> asks.indexOfLast { (messages[it] as Msg.User).atMs <= c.atMs }.coerceAtLeast(0) }
    return asks.mapIndexed { n, at ->
        val ask = messages[at] as Msg.User
        val replies = messages.subList(at + 1, asks.getOrElse(n + 1) { messages.size })
        val last = replies.filterIsInstance<Msg.Assistant>().lastOrNull { it.calls.isEmpty() }
        Turn(
            question = if (ask.briefing) "" else ask.text.replace(CLOCK, ""),
            media = ask.media,
            answer = last?.let { Face.split(it.text).second }.orEmpty(),
            cards = home[n].orEmpty(),
            quote = last?.quote,
        )
    }.filter { it.question.isNotBlank() || it.media.isNotEmpty() || it.answer.isNotBlank() || it.cards.isNotEmpty() }
}

/** Replies the user saved, newest first. */
val Workspace.saved: List<Placed> get() = cards.filter { it.card is Card.Finding }.asReversed()

/** Without its face: older versions saved one they did not know along with the words. */
val Card.Finding.words: String get() = Face.split(text).second
