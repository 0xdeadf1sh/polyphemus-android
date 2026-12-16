package com.polyphemus.agent

import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.ToolSpec
import com.polyphemus.agent.chat.ToolSpec.Param
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** Something a tool put on the workspace; the model is told it is there, not what it looks like. */
@Serializable
sealed interface Card {
    /** [values] follow [times], epoch ms; a null value is a gap. */
    @Serializable
    @SerialName("chart")
    data class Chart(val title: String, val unit: String, val times: List<Long>, val values: List<Double?>) : Card

    @Serializable
    @SerialName("image")
    data class Image(val caption: String, val media: MediaRef) : Card

    @Serializable
    @SerialName("text")
    data class Finding(val text: String) : Card

    /** The calculator's own words, with what went in. [units] is null when it refused. */
    @Serializable
    @SerialName("dose")
    data class Dose(
        val units: Double?,
        val rescueCarbsG: Double?,
        val carbsG: Double,
        val lines: List<String>,
        val atMs: Long,
    ) : Card

    /** An entry form the user has yet to check and save. */
    @Serializable
    @SerialName("draft")
    data class Draft(val kind: String, val value: Double, val value2: Double?, val label: String, val atMs: Long) : Card

    @Serializable
    @SerialName("note")
    data class Note(val text: String) : Card
}

class ToolResult(val ok: Boolean, val text: String, val media: List<MediaRef> = emptyList(), val card: Card? = null) {
    companion object {
        fun error(text: String) = ToolResult(false, "error: $text")
    }
}

/** Runs one tool. An exception is the caller's bug; a model's mistake is an error result. */
fun interface ToolHost {
    suspend fun call(name: String, args: JsonObject): ToolResult
}

object AgentTools {
    const val SQL = "sql"
    const val RUN = "run"
    const val LOOK = "look"
    const val PLOT = "plot"
    const val FORECAST = "forecast"
    const val DOSE = "dose_calc"
    const val NOTE = "note"
    const val DRAFT = "draft_entry"

    const val MEAL = "meal"
    val DRAFT_KINDS = listOf(MEAL,"blood_pressure", "weight", "sleep", "temperature", "pulse", "ketone", "spo2")

    /** [images]: the model can see. [calculator]: the app has its dose calculator on. */
    fun specs(groups: Set<DataGroup>, images: Boolean, calculator: Boolean = true): List<ToolSpec> = buildList {
        add(ToolSpec(SQL, "Run one SQLite SELECT on the record.", listOf(Param("query", "string"))))
        add(
            ToolSpec(
                RUN,
                "Run a short Starlark script. It looks like Python but has no import, pandas, while, try or class. " +
                    "sql(query) returns a list of dicts. Built in: sum, mean, median, stdev, correlation(xs, ys), " +
                    "round, sqrt, min, max, sorted, len. print() the answer. Keep it under 12 lines. " +
                    "Example: rows = sql(\"SELECT hours FROM sleep\"); print(mean([r['hours'] for r in rows]))",
                listOf(Param("code", "string")),
            ),
        )
        add(
            ToolSpec(
                PLOT,
                "Draw a line chart for the user from a query returning ts and one value.",
                listOf(Param("query", "string"), Param("title", "string")),
            ),
        )
        if (DataGroup.GLUCOSE in groups) add(ToolSpec(FORECAST, "Read the current glucose forecast."))
        if (calculator && DataGroup.INSULIN in groups && DataGroup.GLUCOSE in groups) {
            add(
                ToolSpec(
                    DOSE,
                    "Run the app's bolus calculator. The app shows the result to the user.",
                    listOf(Param("carbs_g", "number", "0 for a correction alone")),
                ),
            )
        }
        if (images && (DataGroup.PHOTOS in groups || DataGroup.REPORTS in groups)) {
            add(ToolSpec(LOOK, "Open a photo or a report's photo by its id.", listOf(Param("id", "string"))))
        }
        add(ToolSpec(NOTE, "Save a short fact about the user for later sessions.", listOf(Param("text", "string"))))
        add(
            ToolSpec(
                DRAFT,
                "Fill in an entry form. The user checks it and saves it.",
                listOf(
                    Param("kind", "string", choices = DRAFT_KINDS),
                    Param("value", "number", "grams of carbs, systolic, kg, hours, degrees C or the reading"),
                    Param("value2", "number", "diastolic for blood_pressure, else 0"),
                    Param("label", "string", "what was eaten, or empty"),
                ),
            ),
        )
    }
}
