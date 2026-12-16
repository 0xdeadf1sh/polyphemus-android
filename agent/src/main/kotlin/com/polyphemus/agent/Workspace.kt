package com.polyphemus.agent

import com.polyphemus.agent.chat.Block
import com.polyphemus.agent.chat.BlockKind
import com.polyphemus.agent.chat.ContextPlan
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Sampling
import com.polyphemus.agent.chat.Timings
import com.polyphemus.agent.chat.withOff
import kotlinx.serialization.Serializable

/** A card, shown under the question that was open at [atMs]. */
@Serializable
data class Placed(
    val id: String,
    val card: Card,
    val atMs: Long,
    /** The question that led to it. */
    val from: String = "",
    /** The tool call that made it; empty in workspaces from before 0.99.163. */
    val call: String = "",
) {
    companion object {
        /** In place of a call: the user asked for it with a [Command]. */
        const val BY_USER = "user"
    }
}

/** A server and the data it may read. What one was told is never sent to another. */
@Serializable
data class Audience(val server: String, val groups: Set<DataGroup>) {
    fun mayRead(made: Audience): Boolean = made.server == server && groups.containsAll(made.groups)

    companion object {
        /** The URL counts too: an edited entry can point somewhere else. */
        fun of(s: AgentServer) = Audience("${s.id} ${s.url}", s.groups)
    }
}

/** A note, and who it was made with. */
@Serializable
data class AgentNote(val text: String, val by: Audience) {
    companion object {
        const val MAX_CHARS = 500
    }
}

/** [old] reworded, or removed when [text] is null; nothing when it is no longer there. */
fun List<AgentNote>.changed(old: AgentNote, text: String?): List<AgentNote> {
    val at = indexOf(old)
    if (at < 0) return this
    val words = text?.trim()?.take(AgentNote.MAX_CHARS) ?: return filterIndexed { i, _ -> i != at }
    return mapIndexed { i, n -> if (i == at) n.copy(text = words) else n }
}

@Serializable
data class Workspace(
    val id: String,
    val name: String,
    val createdMs: Long,
    val updatedMs: Long,
    val messages: List<Msg> = emptyList(),
    val cards: List<Placed> = emptyList(),
    val sampling: Sampling = Sampling(thinkingTokens = DEFAULT_THINKING),
    /** Notes taken here stay here, and the shared ones are not read. */
    val privateNotes: Boolean = false,
    val notes: List<AgentNote> = emptyList(),
    /** Who the messages from [sentFrom] on were exchanged with; earlier ones stay on the phone. */
    val audience: Audience? = null,
    val sentFrom: Int = 0,
    /** False while the name is one the app made up, so the model may pick a better one. */
    val named: Boolean = true,
    /** What the model is told of the messages from [openFrom] to [sentFrom]; empty if nothing. */
    val summary: String = "",
    val openFrom: Int = 0,
) {
    /** Fit for [now]: the conversation starts over when it may not see what was said so far. */
    fun admit(now: Audience): Workspace {
        if (audience == null || now.mayRead(audience)) return copy(audience = now)
        val last = messages.lastOrNull()
        // A question still waiting for its answer goes along; the user is asking it now.
        val waiting = last is Msg.User && !last.briefing
        return copy(audience = now, sentFrom = messages.size - if (waiting) 1 else 0, summary = "")
    }

    /** From now on [words] stand for everything said so far; the screen keeps it all. */
    fun compacted(words: String): Workspace =
        copy(summary = words, openFrom = if (summary.isEmpty()) sentFrom else openFrom, sentFrom = messages.size)

    /** As it was before message [at]. Saved replies stay. */
    fun before(at: Int): Workspace {
        val from = (messages.getOrNull(at) as? Msg.User)?.atMs ?: return this
        val cut = copy(messages = messages.take(at), cards = cards.filter { it.card is Card.Finding || it.atMs < from })
        if (at >= sentFrom) return cut
        // The summary tells of what is cut, so the messages it stood for are sent again.
        return cut.copy(sentFrom = minOf(at, if (summary.isEmpty()) sentFrom else openFrom), summary = "")
    }

    /** Empty but for its name, its notes and the saved replies. */
    fun cleared(): Workspace =
        copy(messages = emptyList(), cards = cards.filter { it.card is Card.Finding }, sentFrom = 0, summary = "", openFrom = 0)

    /** The messages at their own places, those the audience may not see switched off. */
    val sent: List<Msg> get() = messages.mapIndexed { i, m -> if (i < sentFrom) m.withOff(true) else m }

    /** Every stored media file this workspace still needs. */
    val media: Set<String>
        get() = buildSet {
            messages.forEach { m ->
                when (m) {
                    is Msg.User -> m.media.forEach { add(it.id) }
                    is Msg.Tool -> m.media.forEach { add(it.id) }
                    is Msg.Assistant -> Unit
                }
            }
            cards.forEach { c -> (c.card as? Card.Image)?.let { add(it.media.id) } }
        }

    companion object {
        /** Enough to choose a tool well; none at all makes the model think in its answer. */
        const val DEFAULT_THINKING = 128
    }
}

/** A workspace as the list shows it; [preview] is the last thing asked or answered. */
data class WorkspaceSummary(val id: String, val name: String, val updatedMs: Long, val preview: String)

/** Waking up, in the order it happens. */
enum class Boot { CONNECTING, GATHERING, AWAKE }

enum class Trouble { NO_SERVER, OFF, OFFLINE, UNREACHABLE, KEY, LOADING, REPLY, SANDBOX }

@Serializable
data class ToolTally(val calls: Int = 0, val failed: Int = 0, val ms: Long = 0L)

/** What the session has measured since it was opened; never stored. */
data class AgentStats(
    val replies: List<Timings> = emptyList(),
    val tools: Map<String, ToolTally> = emptyMap(),
    val blocks: List<Block> = emptyList(),
    val contextSize: Int = 0,
    /** Messages were taken out since the server last counted. */
    val emptied: Boolean = false,
) {
    val last: Timings? get() = replies.lastOrNull()

    /** The server's own count once it has answered; the estimate until then. */
    val used: Int get() = last?.contextUsed?.takeIf { it > 0 && !emptied } ?: blocks.sumOf { it.tokens }
    val fill: Float get() = if (contextSize <= 0) 0f else (used.toFloat() / contextSize).coerceIn(0f, 1f)

    /** Shares of the context by kind, scaled so that they add up to [used]. */
    fun shares(): Map<BlockKind, Int> {
        val guess = blocks.groupBy { it.kind }.mapValues { (_, b) -> b.sumOf { it.tokens } }
        val total = guess.values.sum()
        if (total == 0) return emptyMap()
        return guess.mapValues { (it.value.toLong() * used / total).toInt() }
    }

    /** Prompt tokens that were already processed, over all replies. */
    val cacheHits: Float
        get() {
            val all = replies.sumOf { it.prompt + it.cached }
            return if (all == 0) 0f else replies.sumOf { it.cached }.toFloat() / all
        }

    fun planned(p: ContextPlan) = copy(blocks = p.blocks, contextSize = p.limit)

    /** The prompt and the tool list are all that is left in the context. */
    fun emptied() = copy(blocks = blocks.filter { it.index < 0 }, emptied = true)

    fun measured(t: Timings) = copy(replies = (replies + t).takeLast(KEEP), emptied = false)

    fun ran(tool: String, ok: Boolean, ms: Long): AgentStats {
        val was = tools[tool] ?: ToolTally()
        return copy(tools = tools + (tool to ToolTally(was.calls + 1, was.failed + if (ok) 0 else 1, was.ms + ms)))
    }

    private companion object {
        const val KEEP = 200
    }
}

/** Everything the workspace screen draws. */
data class WorkspaceState(
    val workspace: Workspace? = null,
    val boot: Boot? = null,
    val trouble: Trouble? = null,
    val busy: Boolean = false,
    val face: Face = Face.SLEEPING,
    /** The message under way, growing as it arrives; empty once it is in [workspace]. */
    val saying: String = "",
    val thinking: Boolean = false,
    /** How long it thought before the message under way; 0 if it has not. */
    val thoughtMs: Long = 0L,
    /** It named an insulin amount of its own this turn; that sentence was cut. */
    val doseRemoved: Boolean = false,
    /** The conversation is being summarized, at the user's request. */
    val compacting: Boolean = false,
    /** The tool being called or run now. */
    val tool: String? = null,
    /** What the user may ask next; empty when there is no guess. */
    val guess: String = "",
    /** A guess is being asked for; the user may type meanwhile. */
    val guessing: Boolean = false,
    /** Tables this server may read; what can be suggested depends on them. */
    val tables: List<TableDoc> = emptyList(),
    val stats: AgentStats = AgentStats(),
    val serverName: String = "",
    val modelName: String = "",
    val images: Boolean = false,
    val audio: Boolean = false,
)
