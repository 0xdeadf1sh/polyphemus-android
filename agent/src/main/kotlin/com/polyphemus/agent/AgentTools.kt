package com.polyphemus.agent

import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.ToolSpec
import com.polyphemus.agent.chat.ToolSpec.Param
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.util.Locale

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
    ) : Card {
        /** As shown; a rescue advises carbs, so it gives no dose. */
        val quote: Quote
            get() = Quote(units?.takeIf { rescueCarbsG == null }?.let { "%.1f".format(Locale.ROOT, it).toDouble() } ?: 0.0, carbsG, atMs)
    }

    /** An entry form the user has yet to check and save. */
    @Serializable
    @SerialName("draft")
    data class Draft(val kind: String, val value: Double, val value2: Double?, val label: String, val atMs: Long) : Card

    @Serializable
    @SerialName("note")
    data class Note(val text: String) : Card

    /** A stored photo the model wants analyzed; nothing is sent until the user taps. */
    @Serializable
    @SerialName("analysis")
    data class Analysis(val photo: String, val kind: String, val atMs: Long) : Card

    /** Kept as what it was made from, so it follows the theme and the width of the page. */
    @Serializable
    @SerialName("drawing")
    data class Drawing(
        val title: String,
        val parts: List<DrawPart>,
        /** Made by the app from the record; the model wrote none of it. */
        val byApp: Boolean = false,
    ) : Card
}

class ToolResult(
    val ok: Boolean,
    val text: String,
    val media: List<MediaRef> = emptyList(),
    val card: Card? = null,
    /** Insulin the app itself read from the record for this result; may be told as history. */
    val amounts: List<Double> = emptyList(),
) {
    companion object {
        const val ERROR = "error:"

        fun error(text: String) = ToolResult(false, "$ERROR $text")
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
    const val CHART = "chart"
    const val DIAGRAM = "diagram"
    const val REPORT = "report"
    const val FORECAST = "forecast"
    const val DOSE = "dose_calc"
    const val NOTE = "note"
    const val DRAFT = "draft_entry"
    const val REPLAY = "day_replay"
    const val ESTIMATE = "estimate"
    const val COMPARE = "compare_meals"
    const val RENAME = "rename_workspace"
    const val SELF = "self_check"
    const val RANK = "rank_models"
    const val PHOTO_MODELS = "photo_models"
    const val ANALYZE = "analyze_photo"

    const val BASAL = "basal"
    const val SENSITIVITY = "sensitivity"

    /** What [ESTIMATE] and [COMPARE] read. */
    val DOSE_GROUPS = setOf(DataGroup.GLUCOSE, DataGroup.MEALS, DataGroup.INSULIN)

    /** Models [FORECAST] runs beside the one in use. */
    const val MAX_MODELS = 3

    const val MEAL = "meal"
    val DRAFT_KINDS = listOf(MEAL,"blood_pressure", "weight", "sleep", "temperature", "pulse", "ketone", "spo2")

    /** What [RANK] reads, and [FORECAST] by a named model. */
    val MODEL_GROUPS = setOf(DataGroup.GLUCOSE, DataGroup.MODELS)

    /** [ANALYZE] takes a photo's id and gives its report. */
    val ANALYZE_GROUPS = setOf(DataGroup.PHOTOS, DataGroup.REPORTS)

    /** [images]: the model can see. [calculator]: diabetic mode. [off]: the user's choice. */
    fun specs(
        groups: Set<DataGroup>,
        images: Boolean,
        calculator: Boolean = true,
        off: Set<String> = emptySet(),
        /** The phone has access to an analysis server. */
        analysis: Boolean = true,
    ): List<ToolSpec> = all(groups, images, calculator, analysis).filter { it.name !in off }

    private fun all(groups: Set<DataGroup>, images: Boolean, calculator: Boolean, analysis: Boolean): List<ToolSpec> = buildList {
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
        add(
            ToolSpec(
                CHART,
                "Draw any chart with Vega-Lite: bars, scatter, histogram, heatmap, box plot, bands, layers, panels. " +
                    "The app runs the query and fills in the data. Fields are the query's columns; ts is temporal. " +
                    "Example spec: {\"mark\":\"bar\",\"encoding\":{\"x\":{\"field\":\"day\",\"type\":\"ordinal\"}," +
                    "\"y\":{\"field\":\"mean\",\"type\":\"quantitative\",\"title\":\"mg/dL\"}}}. " +
                    "A layer may use another query with \"data\":{\"name\":\"meals\"}. Shade a range with a rect layer " +
                    "and \"y\":{\"datum\":70},\"y2\":{\"datum\":180}. Do not set colors, sizes or fonts.",
                listOf(
                    Param("title", "string"),
                    Param("query", "string", "one SQLite SELECT"),
                    Param("more", "string", "further queries, one a line, as name: SELECT ...; or empty"),
                    Param("spec", "object", "Vega-Lite without data"),
                ),
            ),
        )
        add(
            ToolSpec(
                DIAGRAM,
                "Draw a flowchart, timeline, mind map, sequence or gantt chart in Mermaid.",
                listOf(Param("title", "string"), Param("code", "string", "Mermaid code, starting with its type")),
            ),
        )
        add(
            ToolSpec(
                REPORT,
                "Write a full page: Markdown headings, text and lists, with charts, tables and diagrams between them. " +
                    "A chart: ```chart, then {\"query\":\"SELECT ...\",\"more\":\"\",\"spec\":{...}} as in chart, then ```. " +
                    "A table: ```table, then one SELECT, then ```. A diagram: ```mermaid, then the code, then ```. " +
                    "Look the numbers up first; insulin amounts only in tables and charts.",
                listOf(Param("title", "string"), Param("body", "string")),
            ),
        )
        if (DataGroup.GLUCOSE in groups) {
            if (groups.containsAll(MODEL_GROUPS)) {
                add(
                    ToolSpec(
                        RANK,
                        "Rank the phone's forecast models by how well they did on the user's own past data, with every score. " +
                            "The order is a default; choose another model, or several, when the scores give a reason.",
                        listOf(
                            Param("goal", "string", "lows or highs foreseen, smallest error, or most honest range", Goal.KEYS),
                            Param("horizon_min", "number", "how far ahead matters: 30, 60 or 120"),
                        ),
                    ),
                )
                add(
                    ToolSpec(
                        FORECAST,
                        "Read the current glucose forecast of the model in use, or run up to $MAX_MODELS others now and compare them with it.",
                        listOf(Param("models", "string", "model ids from rank_models, separated by commas; empty for the one in use")),
                    ),
                )
            } else {
                add(ToolSpec(FORECAST, "Read the current glucose forecast."))
            }
            add(
                ToolSpec(
                    REPLAY,
                    "Show one day again: glucose with its meals, doses and exercise on one chart. " +
                        "With a time, also what the forecast would have been then.",
                    listOf(Param("date", "string", "YYYY-MM-DD"), Param("at", "string", "HH:MM for a forecast, or empty")),
                ),
            )
        }
        if (calculator && groups.containsAll(DOSE_GROUPS)) {
            add(
                ToolSpec(
                    ESTIMATE,
                    "Work out from the record how glucose drifts on basal insulin alone, or how far one unit lowers it.",
                    listOf(
                        Param("kind", "string", choices = listOf(BASAL, SENSITIVITY)),
                        Param("days", "number", "how far back; 0 for the usual"),
                    ),
                ),
            )
            add(
                ToolSpec(
                    COMPARE,
                    "Set similar past meals side by side: carbs, dose, timing and the glucose that followed.",
                    listOf(Param("name", "string", "part of the meal's name, or empty"), Param("carbs_g", "number", "0 when a name is given")),
                ),
            )
        }
        if (calculator && DataGroup.INSULIN in groups && DataGroup.GLUCOSE in groups) {
            add(
                ToolSpec(
                    DOSE,
                    "Run the app's bolus calculator. The app shows the result, and you may repeat its exact amount.",
                    listOf(Param("carbs_g", "number", "0 for a correction alone")),
                ),
            )
        }
        if (images && (DataGroup.PHOTOS in groups || DataGroup.REPORTS in groups)) {
            add(ToolSpec(LOOK, "Open a photo or a report's photo by its id.", listOf(Param("id", "string"))))
        }
        if (analysis && groups.containsAll(ANALYZE_GROUPS)) {
            add(
                ToolSpec(
                    PHOTO_MODELS,
                    "List the analysis server's photo models: what each is for, which photo it needs and how well it did in tests. " +
                        "Name one for a score per output and its limits.",
                    listOf(Param("model", "string", "a model's name, or empty for the list")),
                ),
            )
            add(
                ToolSpec(
                    ANALYZE,
                    "Have a stored photo analyzed, encrypted, by the model for its kind. Uses up one analysis, or shows the user a card to start it.",
                    listOf(Param("id", "string", "an id from the photo table")),
                ),
            )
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
        add(ToolSpec(RENAME, "Give this workspace another name, shown at the top of the screen.", listOf(Param("name", "string", "2 to 4 words"))))
        add(ToolSpec(SELF, "Read your own state: model, speed, context, thinking limit, temperature, tools and the app's mode."))
    }
}
