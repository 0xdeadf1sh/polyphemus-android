package com.polyphemus.app.agent

import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.DoseGuard
import com.polyphemus.agent.DrawPart
import com.polyphemus.agent.Drawings
import com.polyphemus.agent.Drawn
import com.polyphemus.agent.PartKind
import com.polyphemus.agent.Quotes
import com.polyphemus.agent.Rows
import com.polyphemus.agent.ToolHost
import com.polyphemus.agent.ToolResult
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.sandbox.Sandbox
import com.polyphemus.agent.sandbox.SandboxReply
import com.polyphemus.analyze.client.ApiException
import com.polyphemus.analyze.client.McpException
import com.polyphemus.core.model.MeasurementType
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.displayed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import timber.log.Timber
import java.io.IOException
import java.util.Locale

/** What the tools need from the app; the toolbox itself holds no reference to it. */
interface AgentPorts : ReviewPorts, ModelPorts {
    fun forecast(): ModelPrediction?
    suspend fun doseAdvice(carbsG: Double): Card.Dose

    /** JPEG of a photo, or of a report's photo, scaled for a model; null when unknown. */
    suspend fun picture(id: String, groups: Set<DataGroup>): ByteArray?
    suspend fun keepPicture(jpeg: ByteArray): MediaRef
    suspend fun addNote(text: String)

    /** Tries the drawing out, so a mistake goes back to the model instead of to the user. */
    suspend fun draw(d: Card.Drawing): Drawn
}

/** The model's tools. None writes to the record: a draft is a form the user saves. */
class Toolbox(
    private val sandbox: Sandbox,
    private val ports: AgentPorts,
    private val groups: Set<DataGroup>,
    private val calculator: Boolean = true,
    /** Doses the conversation has heard; the model's own text on a card may not name one. */
    private val heard: () -> Quotes = { Quotes.NONE },
    private val rename: (String) -> Unit = {},
    private val self: () -> String = { "" },
    /** The model's context in tokens: a large one is given longer results. */
    contextSize: Int = 0,
) : ToolHost {
    private val reviews = ReviewTools(ports, groups)
    private val models = ModelTools(ports, ports::nowMs)
    private val room = if (contextSize >= LARGE_CONTEXT) LARGE_CHARS else MAX_CHARS
    private val sqlRows = if (contextSize >= LARGE_CONTEXT) LARGE_ROWS else SQL_ROWS

    /** A tool the user runs with a command. The forecast is drawn, where a model gets figures. */
    suspend fun forUser(name: String, args: JsonObject): ToolResult = when {
        name != AgentTools.FORECAST -> call(name, args)
        DataGroup.GLUCOSE in groups -> reviews.ahead().tried()
        else -> unknown(name)
    }

    override suspend fun call(name: String, args: JsonObject): ToolResult = when (name) {
        AgentTools.SQL -> {
            val q = args.text("query")
            if (q == null) missing("query") else plain(sandbox.query(q, sqlRows), "only the first $sqlRows rows; aggregate in SQL")
        }
        AgentTools.RUN -> {
            val code = args.text("code")
            if (code == null) missing("code") else plain(sandbox.run(code), "output cut; print less")
        }
        AgentTools.PLOT -> plot(args)
        AgentTools.CHART -> chart(args)
        AgentTools.DIAGRAM -> diagram(args)
        AgentTools.REPORT -> report(args)
        AgentTools.FORECAST -> if (DataGroup.GLUCOSE in groups) forecast(args) else unknown(name)
        AgentTools.RANK ->
            if (groups.containsAll(AgentTools.MODEL_GROUPS)) {
                models.rank(args.text("goal") ?: "", args.number("horizon_min")?.toInt() ?: 0)
            } else {
                unknown(name)
            }
        AgentTools.PHOTO_MODELS -> if (mayAnalyze()) reaching { models.photoModels(args.text("model") ?: "") } else unknown(name)
        AgentTools.ANALYZE -> {
            val id = args.text("id")
            if (!mayAnalyze()) unknown(name) else if (id == null) missing("id") else reaching { models.analyze(id) }
        }
        AgentTools.DOSE ->
            if (calculator && DataGroup.INSULIN in groups && DataGroup.GLUCOSE in groups) dose(args) else unknown(name)
        AgentTools.REPLAY ->
            if (DataGroup.GLUCOSE in groups) reviews.replay(args.text("date") ?: "", args.text("at") ?: "").tried() else unknown(name)
        AgentTools.ESTIMATE ->
            if (mayReview()) reviews.estimate(args.text("kind") ?: "", args.number("days")?.toInt() ?: 0).tried() else unknown(name)
        AgentTools.COMPARE ->
            if (mayReview()) reviews.compare(args.text("name") ?: "", args.number("carbs_g") ?: 0.0).tried() else unknown(name)
        AgentTools.LOOK -> look(args)
        AgentTools.NOTE -> note(args)
        AgentTools.DRAFT -> draft(args)
        AgentTools.RENAME -> name(args)
        AgentTools.SELF -> ToolResult(true, self())
        else -> unknown(name)
    }

    private fun mayReview() = calculator && groups.containsAll(AgentTools.DOSE_GROUPS)

    /** The figures stand without the picture, so a drawing that fails only leaves the card out. */
    private suspend fun ToolResult.tried(): ToolResult {
        val failed = (card as? Card.Drawing)?.let { ports.draw(it).error } ?: return this
        Timber.w("review not drawn: %s", failed)
        return ToolResult(ok, "$text\n(No card could be drawn; tell the user the figures.)", amounts = amounts)
    }

    private fun plain(r: SandboxReply, cut: String): ToolResult = when {
        !r.ok -> ToolResult.error(r.text.take(MAX_CHARS))
        r.more && r.text.length <= room -> ToolResult(true, r.text + "\n($cut)")
        else -> ToolResult(true, fitted(r.text, cut))
    }

    private fun fitted(text: String, cut: String): String =
        if (text.length <= room) text else text.take(room).substringBeforeLast('\n') + "\n($cut)"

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

    private suspend fun chart(args: JsonObject): ToolResult = drawing(args) { listOf(chartPart(args)) }

    private suspend fun diagram(args: JsonObject): ToolResult = drawing(args) {
        listOf(diagramPart(args.text("code") ?: throw Unfit("code is missing")))
    }

    private suspend fun report(args: JsonObject): ToolResult = drawing(args) {
        val blocks = Drawings.blocks(args.text("body") ?: throw Unfit("body is missing"))
        if (blocks.size > MAX_PARTS) throw Unfit("at most $MAX_PARTS parts; leave some out")
        blocks.mapIndexed { i, b ->
            try {
                when (b.kind) {
                    PartKind.TEXT -> DrawPart(PartKind.TEXT, b.text.also(::noDose))
                    PartKind.DIAGRAM -> diagramPart(b.text)
                    PartKind.TABLE -> DrawPart(PartKind.TABLE, data = mapOf(Drawings.MAIN to rows(b.text, TABLE_ROWS)))
                    PartKind.CHART -> chartPart(Drawings.json(JsonPrimitive(b.text)) ?: throw Unfit("that is not valid JSON"))
                }
            } catch (e: Unfit) {
                throw Unfit("${b.kind.name.lowercase()} ${i + 1}: ${e.message}")
            }
        }
    }

    /** What the model got wrong, in words it can act on. */
    private class Unfit(why: String) : Exception(why)

    private suspend fun drawing(args: JsonObject, parts: suspend () -> List<DrawPart>): ToolResult {
        val card = try {
            Card.Drawing(harmless(args.text("title"))?.take(MAX_LABEL).orEmpty(), parts())
        } catch (e: Unfit) {
            return ToolResult.error(e.message.orEmpty())
        }
        if (card.parts.isEmpty()) return ToolResult.error("there is nothing to draw")
        val drawn = ports.draw(card)
        drawn.error?.let { return ToolResult.error(it.take(MAX_CHARS)) }
        val about = card.parts.flatMap { it.data.entries }.joinToString("") { (name, t) ->
            "\n$name: ${t.rows.size} rows" + t.rows.firstOrNull()?.let { r -> ", first ${t.columns.zip(r).joinToString { (c, v) -> "$c $v" }}" }.orEmpty()
        }
        val notes = drawn.notes.joinToString("") { "\nwarning: $it" }
        return ToolResult(true, ("shown to the user$about$notes").take(MAX_CHARS), card = card)
    }

    private suspend fun chartPart(args: JsonObject): DrawPart {
        val spec = Drawings.json(args["spec"]) ?: throw Unfit("spec must be a Vega-Lite object")
        Drawings.strings(spec).forEach(::noDose)
        val words = spec.toString()
        val more = when (val m = args["more"]) {
            is JsonObject -> m.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
            else -> Drawings.named(args.text("more").orEmpty())
        }
        if (more.size > MAX_QUERIES) throw Unfit("at most $MAX_QUERIES further queries")
        val queries = mapOf(Drawings.MAIN to (args.text("query") ?: throw Unfit("query is missing"))) + (more - Drawings.MAIN)
        return DrawPart(PartKind.CHART, words, queries.mapValues { (_, q) -> Drawings.gapped(rows(q, PLOT_ROWS), words) })
    }

    private fun diagramPart(code: String): DrawPart = DrawPart(PartKind.DIAGRAM, code.also(::noDose))

    private suspend fun rows(query: String, most: Int): Rows {
        val r = sandbox.query(query, most)
        if (!r.ok) throw Unfit(r.text)
        if (r.rows.isEmpty()) throw Unfit("the query returned no rows: ${query.take(MAX_LABEL)}")
        // Cut short it would look complete.
        if (r.more) throw Unfit("more than $most rows; aggregate in SQL")
        if (Drawings.inventsInsulin(query, r.columns)) throw Unfit("insulin amounts have to come from the insulin table")
        r.columns.forEach(::noDose)
        val words = r.rows.asSequence().flatten().filterNotNull().filter { it.toDoubleOrNull() == null }.toSet()
        val cut = words.filterTo(HashSet()) { harmless(it) == null }
        return Rows(r.columns, if (cut.isEmpty()) r.rows else r.rows.map { row -> row.map { if (it in cut) REMOVED else it } })
    }

    private fun noDose(text: String) {
        val bad = text.split('\n').firstOrNull { REMOVED in it || harmless(it) == null } ?: return
        throw Unfit("an insulin amount does not belong in the text; use a table of the insulin table instead: ${bad.take(MAX_LABEL)}")
    }

    private fun unit(column: String): String = when (column) {
        "mgdl" -> "mg/dL"
        "kg", "hours", "steps", "minutes", "units" -> column
        else -> ""
    }

    private suspend fun forecast(args: JsonObject): ToolResult {
        val named = args.text("models")?.split(',', '\n')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        if (named.isNotEmpty() && DataGroup.MODELS in groups) return models.forecast(named, ports.forecast())
        val p = ports.forecast()?.displayed() ?: return ToolResult.error("there is no forecast right now")
        if (!ModelTools.usable(p, ports.nowMs())) return ToolResult.error("the forecast is not usable right now")
        return ToolResult(true, ModelTools.said(p, ports.nowMs()))
    }

    /** What went wrong on the way to the analysis server, in words for the model. */
    private suspend fun reaching(ask: suspend () -> ToolResult): ToolResult = try {
        val r = ask()
        ToolResult(r.ok, fitted(r.text, "cut"), card = r.card)
    } catch (e: McpException) {
        ToolResult.error("the analysis server refused: ${e.message}")
    } catch (e: ApiException) {
        ToolResult.error(if (e.status == 404) "the analysis server does not offer this yet" else "the analysis server answered with an error")
    } catch (e: IOException) {
        Timber.w("analysis server: %s", e.javaClass.simpleName)
        ToolResult.error("the analysis server cannot be reached")
    }

    private fun mayAnalyze() = groups.containsAll(AgentTools.ANALYZE_GROUPS)

    /** [DoseGuard] lets the model repeat this one amount, and only while the card holds it. */
    private suspend fun dose(args: JsonObject): ToolResult {
        val carbs = args.number("carbs_g") ?: return missing("carbs_g")
        if (carbs !in 0.0..MAX_CARBS) return ToolResult.error("carbs_g must be 0 to ${MAX_CARBS.toInt()}")
        val card = ports.doseAdvice(carbs)
        val said = when {
            card.units == null -> "the calculator refused. The card shows why."
            card.rescueCarbsG != null -> "the calculator advises fast carbs now, not insulin. The card shows how much."
            card.units == 0.0 -> "the calculator advises no insulin. The card shows why."
            else -> {
                val dose = card.quote
                // A warning that names another amount stays on the card.
                val warnings = card.lines.filter { !DoseGuard.check(it, emptyList(), false).removed }
                "the calculator gives ${num(dose.units)} units for ${num(carbs)} g of carbs, good for 5 minutes. " +
                    "Say that exact amount and point to the card. It comes from the forecast model and not from a carb ratio." +
                    warnings.joinToString("") { "\nwarning: $it" }
            }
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

    private fun name(args: JsonObject): ToolResult {
        val name = args.text("name")?.lines()?.first()?.trim(' ', '"', '\'', '.')?.take(MAX_NAME)?.ifBlank { null } ?: return missing("name")
        if (harmless(name) == null) return ToolResult.error("leave insulin amounts out of the name")
        rename(name)
        return ToolResult(true, "renamed. Now answer the user.")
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
    private fun harmless(text: String?): String? = text?.takeIf { !DoseGuard.check(it, emptyList(), false, heard()).removed }

    private fun missing(arg: String) = ToolResult.error("$arg is missing")
    private fun unknown(name: String) = ToolResult.error("there is no tool called $name")

    companion object {
        private const val SQL_ROWS = 40
        private const val PLOT_ROWS = 4_000
        private const val TABLE_ROWS = 60
        private const val MAX_PARTS = 24
        private const val MAX_QUERIES = 4
        private const val REMOVED = "(removed)"
        private const val MAX_CHARS = 1_800
        private const val MAX_NOTE = 200
        private const val MAX_NAME = 60
        private const val MAX_LABEL = 80
        const val MAX_CARBS = 300.0
        private const val LARGE_CONTEXT = 32_768
        private const val LARGE_CHARS = 12_000
        private const val LARGE_ROWS = 300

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
