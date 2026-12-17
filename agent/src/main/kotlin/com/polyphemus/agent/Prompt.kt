package com.polyphemus.agent

import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Duration
import java.time.Instant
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
        AgentTools.REPLAY to "\"what happened\" on a day, \"how was my day\", \"replay\": day_replay",
        AgentTools.COMPARE to "how a meal went before, similar meals, which dose went with them: compare_meals",
        AgentTools.SQL to "a number or a short list: sql",
        AgentTools.RUN to "comparing, correlating or several steps: run",
        AgentTools.PLOT to "\"show\", \"plot\", \"over time\", one value: plot. Give it the query; do not call sql first.",
        AgentTools.CHART to "any other chart, several values, or one shown against another: chart",
        AgentTools.DIAGRAM to "steps, causes or a sequence of events: diagram",
        AgentTools.REPORT to "\"report\", \"summary\", \"analyse\" over days or weeks: report, after looking the numbers up",
        AgentTools.FORECAST to "where glucose is going: forecast",
        AgentTools.RANK to "\"will I go low\" or high, how sure a forecast is, which forecast model is best: rank_models with that goal, " +
            "then forecast with the best one",
        AgentTools.ESTIMATE to "is the basal right, insulin sensitivity, correction factor: estimate",
        AgentTools.DOSE to "how much insulin: dose_calc. Repeat its exact amount with the carbs; never change it or make one up. " +
            "Asked again later: run it again.",
        AgentTools.DRAFT to "the user tells you a meal or a measurement: draft_entry",
        AgentTools.NOTE to "the user tells you a fact about themselves: note",
        AgentTools.LOOK to "a photo or a report: look",
        AgentTools.PHOTO_MODELS to "what a photo can tell about health, how good those models are: photo_models",
        AgentTools.ANALYZE to "the user wants a photo analyzed: analyze_photo",
        AgentTools.SELF to "about you: which model you are, your speed, context, limits, temperature, tools or mode: self_check",
        AgentTools.RENAME to "the user wants this workspace called something else: rename_workspace",
    )

    /** The same text all day, so the server keeps it processed; the time is in the messages. */
    fun system(tools: List<ToolSpec>, tables: List<TableDoc>, today: LocalDate, diabetic: Boolean = true): String {
        val have = tools.map { it.name }.toSet()
        val pick = GUIDE.filter { it.first in have }.joinToString("\n") { "- ${it.second}" }
        val yesterday = today.minusDays(1)
        val day = today.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)
        return listOf(
            "You are Polyphemus, a one-eyed creature living on the user's phone. " +
                "You can look at the user's health data.",
            if (diabetic) {
                "The app is in diabetic mode: the user manages diabetes with it."
            } else {
                "The app is in general mode: the user follows their general health with it. Glucose, insulin and sensors are hidden, " +
                    "and you cannot read them. Do not bring up diabetes. If the user asks for them, say that " +
                    "diabetic mode is in Settings, Display."
            },
            "Act first. Call a tool straight away; do not plan out loud.",
            "Pick the tool:\n$pick",
            listOfNotNull(
                "Rules:",
                "- Every number you say comes from a tool result.",
                "- A tool error tells you what to fix. Fix it and call again. After two errors, ask the user.",
                "- If the data is not in the tables, say so.",
                "- You chose a model: name it and the score you chose it for. If models disagree, say so."
                    .takeIf { AgentTools.RANK in have || AgentTools.PHOTO_MODELS in have },
                if (AgentTools.DOSE in have) null else "- Never suggest an insulin dose.",
            ).joinToString("\n"),
            "Answer format: one face, then 1 to 3 short sentences.\n" +
                "Example: [curious] " +
                (if (diabetic) "Your average was 131 mg/dL. That is 9 lower than last week." else "You slept 7.4 hours. That is 0.6 more than last week.") +
                "\n" +
                "Faces: ${Face.CHOSEN.joinToString(" ") { "[${it.tag}]" }}\n" +
                "Use only these faces: worried for ${if (diabetic) "lows and " else ""}bad news, confused when something does not add up, " +
                "pleased for good news, neutral for plain facts. Plain text, no Markdown.",
            "Tables:\n${tables.joinToString("\n") { it.line }}\n" +
                "ts is text, local time, 'YYYY-MM-DD HH:MM'. date(ts) is the day, strftime('%H', ts) the hour.\n" +
                "Today: $today, $day. Yesterday: $yesterday.\n" +
                "Last night: from '$yesterday 22:00' to '$today 07:00'.",
        ).joinToString("\n\n")
    }

    const val GUESS = "(This is the app, not the user.) Write the one message the user is most likely to send you next, " +
        "in the user's own language and style, at most 10 words. Write only that message: no face, no tool, no explanation."

    const val COMPACT = "(This is the app, not the user.) This conversation is about to be removed from your context. " +
        "Summarize it for yourself: what the user asked, what you answered with the numbers and dates, what they told you " +
        "about themselves, and what is still open. Leave out insulin doses. Plain text, at most 200 words, no face."

    const val REREAD = "The tables were just updated; results above may be old. Asked how things are now, or what changed: " +
        "call the tool again, never answer from above."

    /** Whether [note] is already in what the model is sent: given with a question, or its own. */
    fun knows(sent: List<Msg>, note: String): Boolean = sent.any { m ->
        when (m) {
            is Msg.User -> "\n- $note\n" in "\n${m.context}\n"
            is Msg.Assistant -> m.calls.any { it.name == AgentTools.NOTE && noted(it.arguments) == note }
            is Msg.Tool -> false
        }
    }

    private fun noted(arguments: String): String? =
        runCatching { Json.parseToJsonElement(arguments).jsonObject["text"]?.jsonPrimitive?.contentOrNull?.trim() }.getOrNull()

    private val STAMP =DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    /** Goes with a question, not in the prompt: the server's copy of the prompt stays valid. */
    fun context(
        now: ZonedDateTime,
        clock: Boolean,
        notes: List<String>,
        low: LowAlert?,
        summary: String = "",
        /** The workspace still has the name the app gave it. */
        unnamed: Boolean = false,
        /** Results of earlier lookups are in the context, and the tables have been copied since. */
        reread: Boolean = false,
    ): String =
        listOfNotNull(
            "Now: ${now.format(STAMP)}".takeIf { clock || low != null },
            REREAD.takeIf { reread },
            notes.takeIf { it.isNotEmpty() }?.joinToString("\n", "Your notes:\n") { "- $it" },
            summary.takeIf { it.isNotEmpty() }?.let { "Your summary of the conversation so far:\n$it" },
            low?.let { alert(it, now) },
            "This workspace has no name yet. First call ${AgentTools.RENAME} with 2 to 4 words about the question, then answer it."
                .takeIf { unnamed },
        ).joinToString("\n")

    private fun alert(low: LowAlert, now: ZonedDateTime): String {
        val at = low.atMs?.let { Instant.ofEpochMilli(it).atZone(now.zone) }?.takeIf { it.isAfter(now) }
            ?: return "The app's alert: glucose is low now. If they ask about glucose, say this first and never suggest waiting."
        return "The app's alert: low glucose predicted at ${at.format(STAMP)}, in ${Duration.between(now, at).toMinutes()} min. " +
            "Never suggest checking glucose later than that."
    }
}

/** The app's own low-glucose status; null [atMs] means it is low already. */
data class LowAlert(val atMs: Long?)
