package com.polyphemus.agent

import com.polyphemus.agent.chat.BlockKind
import com.polyphemus.agent.chat.ContextPlanner
import com.polyphemus.agent.chat.Timings
import java.util.Locale

/** The model's own state in words it can repeat. The server's name is the user's and stays out. */
object SelfReport {
    fun text(s: WorkspaceState, model: RemoteModel, tools: List<String>, diabetic: Boolean): String {
        val w = s.workspace ?: return "nothing is open"
        val stats = s.stats
        val sampling = w.sampling
        val out = w.sent.count { it.off }
        return listOfNotNull(
            "app mode: ${if (diabetic) "diabetic" else "general"}",
            "model: " + listOfNotNull(
                model.label, model.params?.let { "${num(it / 1e9)} billion parameters" }, model.bytes?.let { "${num(it / 1e9)} GB" },
                "running on a llama.cpp server, not on the phone",
            ).joinToString(),
            "you understand: " + listOfNotNull("text", "images".takeIf { model.image }, "audio".takeIf { model.audio }).joinToString(),
            "context: about ${stats.used} of ${stats.contextSize} tokens full (${(stats.fill * 100).toInt()} percent)" +
                stats.shares().filterValues { it > 0 }.entries.joinToString("") { (k, n) -> ", ${kind(k)} $n" },
            "thinking limit: ${if (sampling.thinkingTokens < 0) "none" else "${sampling.thinkingTokens} tokens"}",
            "reply limit: ${ContextPlanner.replyTokens(stats.contextSize)} tokens",
            "temperature ${sampling.temperature}, top_p ${sampling.topP}, top_k ${sampling.topK}",
            stats.last?.let { "speed of the last reply: ${speed(listOf(it))}" },
            stats.replies.takeIf { it.size > 1 }?.let { "average of ${it.size} replies: ${speed(it)}" },
            "prompt reused from the server's cache: ${(stats.cacheHits * 100).toInt()} percent".takeIf { stats.replies.isNotEmpty() },
            "your tools: ${tools.joinToString()}",
            stats.tools.takeIf { it.isNotEmpty() }?.entries?.joinToString(prefix = "calls so far: ") { (name, t) ->
                "$name ${t.calls} (${t.failed} failed, ${num(t.ms / 1e3 / t.calls)} s each)"
            },
            "tables you can read: ${s.tables.joinToString { it.name }.ifEmpty { "none" }}",
            "conversation: ${w.messages.size} messages, $out of them not sent to you" +
                if (w.summary.isEmpty()) "" else "; you have a summary of the earlier part",
            "Only the user can change this: limits and temperature in Stats, tools in Settings, Agent.",
        ).joinToString("\n")
    }

    private fun speed(all: List<Timings>): String =
        "writes ${num(all.map { it.generatedPerSecond }.average())} tokens per second, " +
            "reads ${num(all.map { it.promptPerSecond }.average())} tokens per second, " +
            "first word after ${num(all.map { it.firstTokenMs }.average() / 1e3)} s"

    private fun kind(k: BlockKind): String = when (k) {
        BlockKind.PROMPT -> "instructions"
        BlockKind.TOOLS -> "tool list"
        BlockKind.BRIEFING -> "briefing"
        BlockKind.CHAT -> "conversation"
        BlockKind.RESULTS -> "tool results"
        BlockKind.MEDIA -> "images and audio"
    }

    private fun num(v: Double): String = "%.1f".format(Locale.ROOT, v)
}
