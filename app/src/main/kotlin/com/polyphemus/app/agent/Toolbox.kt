package com.polyphemus.app.agent

import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.DoseGuard
import com.polyphemus.agent.ToolHost
import com.polyphemus.agent.ToolResult
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.sandbox.Sandbox
import com.polyphemus.agent.sandbox.SandboxReply
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.MeasurementType
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.displayed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.Locale
import kotlin.math.roundToInt

/** What the tools need from the app; the toolbox itself holds no reference to it. */
interface AgentPorts {
    fun forecast(): ModelPrediction?
    suspend fun doseAdvice(carbsG: Double): Card.Dose

    /** JPEG of a photo, or of a report's photo, scaled for a model; null when unknown. */
    suspend fun picture(id: String, groups: Set<DataGroup>): ByteArray?
    suspend fun keepPicture(jpeg: ByteArray): MediaRef
    suspend fun addNote(text: String)
    fun nowMs(): Long
}

/** The model's tools. None writes to the record: a draft is a form the user saves. */
class Toolbox(
    private val sandbox: Sandbox,
    private val ports: AgentPorts,
    private val groups: Set<DataGroup>,
    private val calculator: Boolean = true,
) : ToolHost {
    override suspend fun call(name: String, args: JsonObject): ToolResult = when (name) {
        AgentTools.SQL -> {
            val q = args.text("query")
            if (q == null) missing("query") else plain(sandbox.query(q, SQL_ROWS), "only the first $SQL_ROWS rows; aggregate in SQL")
        }
        AgentTools.RUN -> {
            val code = args.text("code")
            if (code == null) missing("code") else plain(sandbox.run(code), "output cut; print less")
        }
        AgentTools.PLOT -> plot(args)
        AgentTools.FORECAST -> if (DataGroup.GLUCOSE in groups) forecast() else unknown(name)
        AgentTools.DOSE ->
            if (calculator && DataGroup.INSULIN in groups && DataGroup.GLUCOSE in groups) dose(args) else unknown(name)
        AgentTools.LOOK -> look(args)
        AgentTools.NOTE -> note(args)
        AgentTools.DRAFT -> draft(args)
        else -> unknown(name)
    }

    private fun plain(r: SandboxReply, cut: String): ToolResult = when {
        !r.ok -> ToolResult.error(r.text.take(MAX_CHARS))
        r.text.length > MAX_CHARS -> ToolResult(true, r.text.take(MAX_CHARS).substringBeforeLast('\n') + "\n($cut)")
        r.more -> ToolResult(true, r.text + "\n($cut)")
        else -> ToolResult(true, r.text)
    }

    private suspend fun plot(args: JsonObject): ToolResult {
        val query = args.text("query") ?: return missing("query")
        val r = sandbox.query(query, PLOT_ROWS)
        if (!r.ok) return ToolResult.error(r.text)
        if (r.columns.size < 2) return ToolResult.error("the query must return ts and one value")
        val points = r.rows.mapNotNull { row ->
            val t = row[0]?.let { RecordCopy.instant(it) } ?: return@mapNotNull null
            t to row[1]?.toDoubleOrNull()
        }.sortedBy { it.first }
        val values = points.mapNotNull { it.second }
        if (values.size < 2) {
            return ToolResult.error("fewer than two points; the first column must be ts, the second a number")
        }
        val title = harmless(args.text("title")) ?: harmless(r.columns[1]) ?: ""
        val card = Card.Chart(title, unit(r.columns[1]), points.map { it.first }, points.map { it.second })
        // The shape in words, so the model can speak about a chart it cannot see.
        val about = "shown to the user: ${values.size} points, first ${num(values.first())}, " +
            "last ${num(values.last())}, lowest ${num(values.min())}, highest ${num(values.max())}"
        return ToolResult(true, about + if (r.more) " (only the first $PLOT_ROWS rows)" else "", card = card)
    }

    private fun unit(column: String): String = when (column) {
        "mgdl" -> "mg/dL"
        "kg", "hours", "steps", "minutes", "units" -> column
        else -> ""
    }

    private fun forecast(): ToolResult {
        val p = ports.forecast()?.displayed() ?: return ToolResult.error("there is no forecast right now")
        val age = (ports.nowMs() - p.anchorTsMs) / 60_000L
        if (p.status != ForecastStatus.OK || p.stale || age > STALE_MIN || p.stepMs <= 0L) {
            return ToolResult.error("the forecast is not usable right now")
        }
        val steps = listOf(30, 60, 90, 120).mapNotNull { min ->
            val i = (min * 60_000L / p.stepMs).toInt() - 1
            val mid = p.medianBg.getOrNull(i) ?: return@mapNotNull null
            val low = p.bandsMgdl[i * p.nQuantiles].roundToInt()
            val high = p.bandsMgdl[i * p.nQuantiles + p.nQuantiles - 1].roundToInt()
            "in $min min ${mid.roundToInt()} (likely $low to $high)"
        }
        return ToolResult(true, "$age min ago ${p.lastBg.roundToInt()}; ${steps.joinToString("; ")} mg/dL")
    }

    /** The number stays on the card: the model hears that there is one, never what it is. */
    private suspend fun dose(args: JsonObject): ToolResult {
        val carbs = args.number("carbs_g") ?: return missing("carbs_g")
        if (carbs !in 0.0..MAX_CARBS) return ToolResult.error("carbs_g must be 0 to ${MAX_CARBS.toInt()}")
        val card = ports.doseAdvice(carbs)
        val said = when {
            card.units == null -> "the calculator refused. The card shows why."
            card.rescueCarbsG != null -> "the calculator advises fast carbs now, not insulin. The card shows how much."
            card.units == 0.0 -> "the calculator advises no insulin. The card shows why."
            else -> "the card shows the dose and its warnings. Tell the user to read it there."
        }
        return ToolResult(true, said, card = card)
    }

    private suspend fun look(args: JsonObject): ToolResult {
        val id = args.text("id") ?: return missing("id")
        val jpeg = ports.picture(id, groups) ?: return ToolResult.error("no photo with that id")
        val ref = ports.keepPicture(jpeg)
        return ToolResult(true, "here it is", listOf(ref), Card.Image(id, ref))
    }

    private suspend fun note(args: JsonObject): ToolResult {
        val text = args.text("text")?.take(MAX_NOTE) ?: return missing("text")
        // A note is read back in every later session, where an amount would look like a fact.
        if (harmless(text) == null) return ToolResult.error("leave insulin amounts out of notes")
        ports.addNote(text)
        return ToolResult(true, "saved", card = Card.Note(text))
    }

    private fun draft(args: JsonObject): ToolResult {
        val kind = args.text("kind") ?: return missing("kind")
        val value = args.number("value") ?: return missing("value")
        val second = args.number("value2")?.takeIf { it > 0.0 }
        if (kind == AgentTools.MEAL) {
            if (value <= 0.0 || value > MAX_CARBS) return ToolResult.error("carbs must be 1 to ${MAX_CARBS.toInt()} g")
        } else {
            val type = MeasurementType.forKey(kind)?.takeIf { kind in AgentTools.DRAFT_KINDS }
                ?: return ToolResult.error("kind must be one of ${AgentTools.DRAFT_KINDS.joinToString()}")
            if (type.refusal(canonical(type, value), second.takeIf { type.usesValue2 }) != null) {
                return ToolResult.error("that is not a possible ${kind.replace('_', ' ')}")
            }
        }
        val card = Card.Draft(kind, value, second, harmless(args.text("label"))?.take(MAX_LABEL).orEmpty(), ports.nowMs())
        return ToolResult(true, "form opened. It is not saved until the user taps Save.", card = card)
    }

    /** Text of the model's that lands on a card; null when it names an insulin amount. */
    private fun harmless(text: String?): String? = text?.takeIf { !DoseGuard.check(it, emptyList(), false).removed }

    private fun missing(arg: String) = ToolResult.error("$arg is missing")
    private fun unknown(name: String) = ToolResult.error("there is no tool called $name")

    companion object {
        private const val SQL_ROWS = 40
        private const val PLOT_ROWS = 4_000
        private const val MAX_CHARS = 1_800
        private const val MAX_NOTE = 200
        private const val MAX_LABEL = 80
        const val MAX_CARBS = 300.0
        private const val STALE_MIN = 15L

        /** Sleep is given in hours and stored in minutes; every other draft is canonical. */
        fun canonical(type: MeasurementType, value: Double): Double =
            if (type == MeasurementType.SLEEP) value * 60 else value

        private fun num(v: Double): String =
            if (v == v.toLong().toDouble()) v.toLong().toString() else "%.1f".format(Locale.ROOT, v)

        private fun JsonObject.text(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

        private fun JsonObject.number(key: String): Double? = text(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }
    }
}
