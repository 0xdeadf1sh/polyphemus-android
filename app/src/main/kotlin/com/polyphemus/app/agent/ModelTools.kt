package com.polyphemus.app.agent

import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Card
import com.polyphemus.agent.Goal
import com.polyphemus.agent.ModelScore
import com.polyphemus.agent.ModelScores
import com.polyphemus.agent.ToolResult
import com.polyphemus.core.model.AlarmFanEdges
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.displayed
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale
import kotlin.math.roundToInt

/** How an encrypted analysis went. */
sealed interface Analyzed {
    /** Rows as in the report table. */
    class Done(val rows: List<List<Any?>>) : Analyzed

    class Failed(val why: String) : Analyzed

    /** Sent, and still without an answer; it lands in the reports by itself. */
    data object Pending : Analyzed
}

/** The phone's forecast models, their scores, and the analysis server. */
interface ModelPorts {
    /** The last Compare; null when there is none that still describes the models. */
    suspend fun scores(): ModelScores? = null

    /** Every installed forecast model. */
    fun modelIds(): List<String> = emptyList()
    fun modelInUse(): String? = null

    /** [model] run now, beside the one in use; null when it cannot be. */
    suspend fun forecastBy(model: String): ModelPrediction? = null
    fun alarmEdges(): AlarmFanEdges? = null

    /** The user's low and high alarm, mg/dL. */
    suspend fun alarmLimits(): IntRange = 70..180

    /** The analysis server's own tools, read only. Throws an IOException. */
    suspend fun analysisServer(tool: String, args: Map<String, String> = emptyMap()): JsonObject = JsonObject(emptyMap())

    /** What the photo was taken for; null when there is no such photo. */
    suspend fun photoKind(id: String): String? = null

    /** The photo's newest report, or null. */
    suspend fun reportOf(photo: String): List<List<Any?>>? = null
    suspend fun analyze(photo: String): Analyzed = Analyzed.Failed("")

    /** The user lets the model start an analysis without a tap. */
    suspend fun autoAnalyze(): Boolean = false
}

/** Chooses between models by what they scored. Nothing here changes the model in use. */
class ModelTools(private val ports: ModelPorts, private val nowMs: () -> Long) {
    /** This question's alone: the toolbox is built anew for each. */
    private var runs = 0

    suspend fun rank(goalKey: String, horizon: Int): ToolResult {
        val goal = Goal.of(goalKey) ?: return ToolResult.error("goal must be one of ${Goal.KEYS.joinToString()}")
        val s = ports.scores() ?: return ToolResult.error(
            "the models have not been compared yet, or they changed since. The user can run Compare in Models. " +
                "Until then use forecast with the model in use.",
        )
        val at = s.nearest(horizon.takeIf { it > 0 } ?: USUAL_MIN) ?: return ToolResult.error("no model was scored")
        val r = s.rank(goal, at)
        val days = (nowMs() - s.atMs) / DAY_MS
        val head = "Scored ${if (days < 1) "today" else "$days days ago"} on ${s.days?.let { "the last $it days" } ?: "the whole record"}, " +
            "$at min ahead, the same ${s.shared} forecasts for each. Low is under ${s.lowMgdl}, high over ${s.highMgdl} mg/dL."
        val order = r.order.mapIndexed { i, m -> "${i + 1}. ${named(m.model)}: ${figures(m)}" }
        val out = r.out.map { (m, why) -> "passed over, $why: ${named(m.model)}: ${figures(m)}" }
        val missing = (ports.modelIds() - s.rows.map { it.model }.toSet()).takeIf { it.isNotEmpty() }?.let { "not compared: ${it.joinToString()}" }
        val close = "The first two are too close to tell apart on this much data.".takeIf { r.close }
        val none = "No model can be recommended for this.".takeIf { r.order.isEmpty() }
        return ToolResult(true, (listOfNotNull(head, none) + order + listOfNotNull(close) + out + listOfNotNull(missing)).joinToString("\n"))
    }

    /** The named models run now, with the one in use beside them. */
    suspend fun forecast(names: List<String>, live: ModelPrediction?): ToolResult {
        val known = ports.modelIds()
        names.firstOrNull { it !in known }?.let { return ToolResult.error("there is no model $it; there are ${known.joinToString()}") }
        val own = ports.modelInUse()
        val others = names.distinct() - listOfNotNull(own).toSet()
        if (others.size > AgentTools.MAX_MODELS) return ToolResult.error("at most ${AgentTools.MAX_MODELS} models at once")
        val limits = ports.alarmLimits()
        val scores = ports.scores()
        val lines = (listOfNotNull(own?.let { it to live }) + others.map { it to ports.forecastBy(it) }).map { (id, p) ->
            val fit = p?.displayed()?.takeIf { usable(it, nowMs()) }
            val scored = scores?.let { s -> s.nearest(USUAL_MIN)?.let { h -> s.at(h).firstOrNull { it.model == id } } }
            "${named(id)}: " + (fit?.let { "${said(it, nowMs(), ports.alarmEdges())}. ${warning(it, limits)}" } ?: "no usable forecast now") +
                (scored?.let { " Scores ${it.horizonMin} min ahead: ${figures(it)}." } ?: " No scores.")
        }
        if (lines.all { "no usable forecast now" in it }) return ToolResult.error("no model has a usable forecast right now")
        return ToolResult(true, (lines + "The app's own low alert follows the model in use, whatever the others say.").joinToString("\n"))
    }

    private fun warning(p: ModelPrediction, limits: IntRange): String {
        val e = ports.alarmEdges()?.takeIf { it.fits(p) } ?: return ""
        fun first(hit: (Int) -> Boolean) = (0 until p.horizonSteps).firstOrNull(hit)?.let { (it + 1) * p.stepMs / MIN_MS }
        val low = first { p.bandsMgdl[it * p.nQuantiles + e.hypoIdx] < limits.first }
        val high = first { p.bandsMgdl[it * p.nQuantiles + e.hyperIdx] >= limits.last }
        return listOfNotNull(low?.let { "It warns of a low in $it min." }, high?.let { "It warns of a high in $it min." })
            .ifEmpty { listOf("It warns of nothing.") }.joinToString(" ")
    }

    private fun named(id: String) = if (id == ports.modelInUse()) "$id (in use)" else id

    private fun figures(m: ModelScore): String = listOfNotNull(
        event("lows", m.lowRecall, m.lowPrecision, m.lows),
        event("highs", m.highRecall, m.highPrecision, m.highs),
        m.rmse?.let { e -> "RMSE ${one(e)}" + m.rmseUnchanged?.let { " (${one(it)} if nothing changed)" }.orEmpty() },
        m.mard?.let { "MARD ${one(it)} percent" },
        m.cover90?.let { c -> "90 percent range held ${share(c)}" + m.width90?.let { ", ${one(it)} wide" }.orEmpty() },
    ).joinToString("; ")

    private fun event(what: String, recall: Double?, precision: Double?, n: Int): String? = recall?.let {
        "foresaw ${share(it)} of $n $what, " + (precision?.let { p -> "${share(p)} of its warnings right" } ?: "warned of none")
    }

    suspend fun photoModels(model: String): ToolResult {
        if (model.isNotEmpty()) {
            val d = ports.analysisServer("model_details", mapOf("model" to model))
            val outputs = d.list("outputs").map { o ->
                val scores = listOfNotNull(
                    o.number("test")?.let { "${two(it)} in tests" }, o.number("external")?.let { "${two(it)} on other sources" },
                    o.number("mae")?.let { "off by ${two(it)} on average" },
                )
                "- ${o.text("name")}: ${o.text("means")}" + o.text("photo")?.let { " [$it photo]" }.orEmpty() +
                    " | ${scores.joinToString().ifEmpty { "not measured" }}"
            }
            val limits = (d["limits"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val head = listOfNotNull(
                "$model: ${d.text("for")}", d.text("photo")?.let { "needs: $it" }, d.text("scores_cover")?.let { "scores cover: $it" },
                d.text("metric")?.let { "score: $it" },
            )
            return ToolResult(true, (head + outputs + limits.map { "limit: $it" }).joinToString("\n"))
        }
        val list = ports.analysisServer("list_models").list("models").map { m ->
            val score = listOfNotNull(
                m.number("mean_auroc_test")?.let { "mean AUROC ${two(it)} in tests" },
                m.number("mean_auroc_external")?.let { "${two(it)} on other sources" },
            ).joinToString().ifEmpty { "not measured" }
            "- ${m.text("model")}: ${m.text("for")} Needs ${m.text("photo")}. $score" +
                m.text("scores_cover")?.let { " ($it)" }.orEmpty() + if (m.flag("available")) "" else " Not running now."
        }
        val a = ports.analysisServer("account")
        val left = "${a.number("analyses_left")?.toInt() ?: 0} analyses left" + if (a.flag("keys_ready")) "" else "; the keys are not set up"
        return ToolResult(true, (list + "$left. The app can photograph a face, an eye and skin.").joinToString("\n"))
    }

    /** A photo with a report is never sent again: each run uses up one analysis. */
    suspend fun analyze(photo: String): ToolResult {
        val kind = ports.photoKind(photo) ?: return ToolResult.error("no photo with that id; the photo table has them")
        ports.reportOf(photo)?.let { return ToolResult(true, "This photo was analyzed before.\n${told(it)}") }
        if (!ports.autoAnalyze() || runs >= MAX_RUNS) {
            return ToolResult(
                true, "a card is shown. The analysis starts when the user taps it, and its result is in the report table at the next question. " +
                    "Ask the user to tap it, and do not guess the result.",
                card = Card.Analysis(photo, kind, nowMs()),
            )
        }
        runs++
        return when (val r = ports.analyze(photo)) {
            is Analyzed.Done -> ToolResult(true, told(r.rows))
            is Analyzed.Failed -> ToolResult.error("the analysis did not run: ${r.why}")
            Analyzed.Pending -> ToolResult(true, "sent, but there is no result yet. It will be in the report table at a later question.")
        }
    }

    private fun told(rows: List<List<Any?>>): String {
        val lines = rows.map { r -> "${r[NAME]}: ${(r[VALUE] as? Double)?.let(::two)} ${r[SCALE]}" }
        return "Estimates, not diagnoses; a logit only ranks people and is no probability.\n" + lines.joinToString("\n")
    }

    companion object {
        private const val USUAL_MIN = 60
        private const val MIN_MS = 60_000L
        private const val DAY_MS = 86_400_000L
        private const val STALE_MIN = 15L

        /** Without a tap, in one question. */
        const val MAX_RUNS = 2

        /** Columns of a report row. */
        private const val NAME = 3
        private const val VALUE = 4
        private const val SCALE = 5

        fun usable(p: ModelPrediction, nowMs: Long): Boolean =
            p.status == ForecastStatus.OK && !p.stale && (nowMs - p.anchorTsMs) / MIN_MS <= STALE_MIN && p.stepMs > 0L

        /** [edges]: adds the low line, the one the scores for lows are about. */
        fun said(p: ModelPrediction, nowMs: Long, edges: AlarmFanEdges? = null): String {
            val steps = listOf(30, 60, 90, 120).mapNotNull { min ->
                val i = (min * MIN_MS / p.stepMs).toInt() - 1
                val mid = p.medianBg.getOrNull(i) ?: return@mapNotNull null
                val row = i * p.nQuantiles
                val line = edges?.takeIf { it.fits(p) }?.let { ", low line ${p.bandsMgdl[row + it.hypoIdx].roundToInt()}" }.orEmpty()
                "in $min min ${mid.roundToInt()} (likely ${p.bandsMgdl[row].roundToInt()} to ${p.bandsMgdl[row + p.nQuantiles - 1].roundToInt()}$line)"
            }
            return "${(nowMs - p.anchorTsMs) / MIN_MS} min ago ${p.lastBg.roundToInt()}; ${steps.joinToString("; ")} mg/dL"
        }

        private fun AlarmFanEdges.fits(p: ModelPrediction) = hypoIdx in 0 until p.nQuantiles && hyperIdx in 0 until p.nQuantiles

        private fun share(v: Double) = "${(v * 100).roundToInt()} percent"
        private fun one(v: Double) = "%.1f".format(Locale.ROOT, v)
        private fun two(v: Double) = "%.2f".format(Locale.ROOT, v)

        private fun JsonObject.list(key: String) = (this[key] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull
        private fun JsonObject.flag(key: String) = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    }
}
