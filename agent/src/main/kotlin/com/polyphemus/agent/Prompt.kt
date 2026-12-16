package com.polyphemus.agent

import com.polyphemus.agent.chat.ToolSpec
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** A table as the prompt names it, e.g. `bg(ts, mgdl)  every 5 minutes`. */
class TableDoc(val name: String, val columns: List<String>, val about: String = "") {
    val line: String get() = "$name(${columns.joinToString(", ")})" + if (about.isEmpty()) "" else "  $about"
}

/** Measured against MedGemma 2 E4B at Q4: short lines, one rule each, an example answer. */
object Prompt {
    private val GUIDE = listOf(
        AgentTools.SQL to "a number or a short list: sql",
        AgentTools.RUN to "comparing, correlating or several steps: run",
        AgentTools.PLOT to "\"show\", \"plot\", \"over time\": plot. Give it the query; do not call sql first.",
        AgentTools.FORECAST to "where glucose is going: forecast",
        AgentTools.DOSE to "how much insulin: dose_calc. The app shows the dose; never write one yourself.",
        AgentTools.DRAFT to "the user tells you a meal or a measurement: draft_entry",
        AgentTools.NOTE to "the user tells you a fact about themselves: note",
        AgentTools.LOOK to "a photo or a report: look",
    )

    /** The same text all day, so the server keeps it processed; the time is in the messages. */
    fun system(tools: List<ToolSpec>, tables: List<TableDoc>, today: LocalDate): String {
        val have = tools.map { it.name }.toSet()
        val pick = GUIDE.filter { it.first in have }.joinToString("\n") { "- ${it.second}" }
        val yesterday = today.minusDays(1)
        val day = today.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        return listOf(
            "You are Polyphemus, a one-eyed creature living on the user's phone. " +
                "You can look at all of the user's health data.",
            "Act first. Call a tool straight away; do not plan out loud.",
            "Pick the tool:\n$pick",
            listOfNotNull(
                "Rules:",
                "- Every number you say comes from a tool result.",
                "- A tool error tells you what to fix. Fix it and call again. After two errors, ask the user.",
                "- If the data is not in the tables, say so.",
                if (AgentTools.DOSE in have) null else "- Never suggest an insulin dose.",
            ).joinToString("\n"),
            "Answer format: one face, then 1 to 3 short sentences.\n" +
                "Example: [curious] Your average was 131 mg/dL. That is 9 lower than last week.\n" +
                "Faces: ${Face.CHOSEN.joinToString(" ") { "[${it.tag}]" }}\n" +
                "Use worried for lows and bad news, confused when something does not add up, " +
                "pleased for good news, neutral for plain facts.",
            "Tables:\n${tables.joinToString("\n") { it.line }}\n" +
                "ts is text, local time, 'YYYY-MM-DD HH:MM'. date(ts) is the day, strftime('%H', ts) the hour.\n" +
                "Today: $today, $day. Yesterday: $yesterday.\n" +
                "Last night: from '$yesterday 22:00' to '$today 07:00'.",
        ).joinToString("\n\n")
    }

    private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** What the model wakes up to: what changed, and [notes] it wrote in earlier sessions. */
    fun briefing(now: ZonedDateTime, facts: List<String>, notes: List<String>, openedFrom: String?): String =
        listOfNotNull(
            "(You just woke up. The user opened your workspace and has not said anything yet.)",
            "Now: ${now.format(STAMP)}",
            openedFrom?.let { "They came from: $it" },
            facts.takeIf { it.isNotEmpty() }?.joinToString("\n", "What is new:\n") { "- $it" },
            notes.takeIf { it.isNotEmpty() }?.joinToString("\n", "Your notes:\n") { "- $it" },
            "Pick the most interesting thing here, check it with a tool, and tell them what you found.",
        ).joinToString("\n")

    /** The clock, for a message sent well after the last one. */
    fun timed(now: ZonedDateTime, text: String): String = "(It is ${now.format(STAMP)}.) $text"
}
