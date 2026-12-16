package com.polyphemus.agent

import com.polyphemus.agent.chat.Msg
import kotlinx.serialization.Serializable

/** What the calculator gave for [carbsG], rounded as its card shows it; 0 when it gave no dose. */
@Serializable
data class Quote(val units: Double, val carbsG: Double, val atMs: Long) {
    /** As on the calculator's own screen: one grid step, and nothing logged since. */
    fun fresh(nowMs: Long, lastLogMs: Long?): Boolean =
        nowMs - atMs in 0 until TTL_MS && (lastLogMs == null || lastLogMs < atMs)

    companion object {
        const val TTL_MS = 5 * 60_000L
    }
}

/** [current] may be repeated; [all] holds every dose the conversation has heard, expired too. */
class Quotes(val current: Quote?, val all: List<Quote>) {
    companion object {
        val NONE = Quotes(null, emptyList())

        /** Only the newest run counts: one that gave no dose voids the one before it. */
        fun of(log: List<Msg>, fresh: (Quote) -> Boolean): Quotes {
            val runs = log.mapNotNull { (it as? Msg.Tool)?.quote }
            return Quotes(runs.lastOrNull()?.takeIf { it.units > 0.0 && fresh(it) }, runs.filter { it.units > 0.0 })
        }
    }
}
