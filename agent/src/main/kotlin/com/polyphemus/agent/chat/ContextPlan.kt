package com.polyphemus.agent.chat

/** What a stretch of the context is made of. */
enum class BlockKind { PROMPT, TOOLS, BRIEFING, CHAT, RESULTS, MEDIA }

/** [index] is the message's place in the session; -1 for the prompt and the tool list. */
data class Block(val kind: BlockKind, val index: Int, val tokens: Int, val title: String, val text: String, val shrunk: Boolean = false)

/** [messages] is what to send; [blocks] describes it, largest context first needed. */
class ContextPlan(val messages: List<Msg>, val blocks: List<Block>, val limit: Int) {
    val used: Int get() = blocks.sumOf { it.tokens }
    fun of(kind: BlockKind): Int = blocks.filter { it.kind == kind }.sumOf { it.tokens }
}

/** Fits a session into the context: old results go first, then old turns, never the newest one. */
object ContextPlanner {
    /** Room kept for the reply. */
    const val REPLY_TOKENS = 1_024
    private const val LONG_REPLY_TOKENS = 4_096
    private const val ROOMY = 24_576

    /** A report is written in one reply; a small context cannot spare the room for it. */
    fun replyTokens(contextSize: Int): Int = if (contextSize >= ROOMY) LONG_REPLY_TOKENS else REPLY_TOKENS

    private const val IMAGE_TOKENS = 280
    private const val AUDIO_TOKENS = 400
    private const val KEEP_RESULTS = 4
    private const val SHORT_CHARS = 120
    const val GONE = "(old result removed; call the tool again if you need it)"

    /** Gemma spends a token on every digit, which is most of what a tool returns. */
    fun tokens(text: String): Int {
        val digits = text.count { it.isDigit() }
        return digits + ((text.length - digits) / 3.2).toInt() + 1
    }

    fun plan(system: String, tools: List<ToolSpec>, session: List<Msg>, contextSize: Int): ContextPlan {
        val toolText = tools.joinToString("\n") { t -> "${t.name}: ${t.description} ${t.params.joinToString { it.name }}" }
        val fixed = listOf(
            Block(BlockKind.PROMPT, -1, tokens(system), "Prompt", system),
            Block(BlockKind.TOOLS, -1, tokens(toolText) + tools.size * 45, "Tools", toolText),
        )
        val room = contextSize - replyTokens(contextSize) - fixed.sumOf { it.tokens }
        // A call stopped before its result is dropped too: the template refuses a lone half.
        val answered = session.filterIsInstance<Msg.Tool>().map { it.callId }.toSet()
        val kept = session.withIndex().filter { (_, m) ->
            !m.off && (m as? Msg.Assistant)?.calls.orEmpty().all { it.id in answered }
        }.toMutableList()

        val results = kept.indices.filter { kept[it].value is Msg.Tool }.toMutableList()
        while (cost(kept) > room && results.size > KEEP_RESULTS) {
            val at = results.removeAt(0)
            kept[at] = IndexedValue(kept[at].index, shrink(kept[at].value as Msg.Tool))
        }
        while (cost(kept) > room) {
            // A whole turn at a time: a result without its call is refused by the chat template.
            val next = kept.drop(1).indexOfFirst { it.value is Msg.User } + 1
            if (next <= 0) break
            repeat(next) { kept.removeAt(0) }
        }
        for (i in kept.indices) {
            if (cost(kept) <= room) break
            (kept[i].value as? Msg.Tool)?.let { kept[i] = IndexedValue(kept[i].index, shrink(it)) }
        }
        val blocks = fixed + kept.flatMap { (i, m) -> blocks(i, m) }
        return ContextPlan(kept.map { it.value }, blocks, contextSize)
    }

    private fun shrink(m: Msg.Tool): Msg.Tool =
        if (m.text.length <= SHORT_CHARS && m.media.isEmpty()) m else m.copy(text = GONE, media = emptyList())

    private fun cost(all: List<IndexedValue<Msg>>): Int = all.sumOf { (i, m) -> blocks(i, m).sumOf(Block::tokens) }

    private fun blocks(i: Int, m: Msg): List<Block> = when (m) {
        is Msg.User -> media(i, m.media) + listOfNotNull(
            m.context.takeIf { it.isNotBlank() }?.let { Block(BlockKind.BRIEFING, i, tokens(it), "Briefing", it) },
            Block(if (m.briefing) BlockKind.BRIEFING else BlockKind.CHAT, i, tokens(m.text) + 5, if (m.briefing) "Briefing" else "You", m.text),
        )
        is Msg.Assistant -> {
            val text = listOf(m.text, m.calls.joinToString("\n") { "${it.name} ${it.arguments}" }).filter { it.isNotBlank() }.joinToString("\n")
            listOf(Block(BlockKind.CHAT, i, tokens(text) + 5, "Polyphemus", text))
        }
        is Msg.Tool -> media(i, m.media) + Block(BlockKind.RESULTS, i, tokens(m.text) + 8, m.name, m.text, shrunk = m.text == GONE)
    }

    private fun media(i: Int, refs: List<MediaRef>): List<Block> = refs.map {
        val image = it.kind == MediaKind.IMAGE
        Block(BlockKind.MEDIA, i, if (image) IMAGE_TOKENS else AUDIO_TOKENS, if (image) "Image" else "Audio", "")
    }
}
