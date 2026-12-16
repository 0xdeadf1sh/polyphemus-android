package com.polyphemus.app.agent

import androidx.annotation.StringRes
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.DoseGuard
import com.polyphemus.agent.DrawPart
import com.polyphemus.agent.Drawings
import com.polyphemus.agent.PartKind
import com.polyphemus.agent.Rows
import com.polyphemus.agent.ToolResult
import com.polyphemus.app.R
import com.polyphemus.app.agent.RecordCopy.Companion.stamp
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.SensitivityEstimate
import com.polyphemus.core.model.TargetRange
import com.polyphemus.core.model.displayed
import com.polyphemus.data.db.DoseKind
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Words the user sees on a card the app draws. */
enum class Term(@StringRes val id: Int) {
    REPLAY(R.string.app_review_replay),
    MEAL(R.string.app_review_meal),
    BOLUS(R.string.app_review_bolus),
    BASAL(R.string.app_review_basal),
    EXERCISE(R.string.app_review_exercise),
    FORECAST(R.string.app_review_forecast),
    DRIFT(R.string.app_review_drift),
    SENSITIVITY(R.string.app_review_sensitivity),
    HOURS(R.string.app_review_hours),
    PER_HOUR(R.string.app_review_per_hour),
    PER_UNIT(R.string.app_review_per_unit),
    MIDDLE(R.string.app_review_middle),
    DAYS(R.string.app_review_days),
    COUNT(R.string.app_review_count),
    SOURCE(R.string.app_review_source),
    RECORD(R.string.app_review_record),
    MODEL(R.string.app_review_model),
    COMPARED(R.string.app_review_compared),
    SINCE_MEAL(R.string.app_review_since_meal),
    WHEN(R.string.app_review_when),
    CARBS(R.string.app_review_carbs),
    UNITS(R.string.app_review_units),
    LEAD(R.string.app_review_lead),
    START(R.string.app_review_start),
    PEAK(R.string.app_review_peak),
    END(R.string.app_review_end),
    LOWEST(R.string.app_review_lowest),
    MIXED(R.string.app_review_mixed),
    YES(R.string.app_review_yes),
}

interface ReviewPorts {
    /** [exercise] false leaves [RecordSpan.bouts] null. */
    suspend fun span(fromMs: Long, toMs: Long, exercise: Boolean): RecordSpan

    /** What the model in use would have forecast then; null when it cannot say. */
    suspend fun forecastAt(ms: Long): ModelPrediction?
    suspend fun probe(): SensitivityEstimate?
    suspend fun target(): TargetRange
    fun term(t: Term, vararg with: Any): String
    fun nowMs(): Long
}

/** Day replay, estimates and meal comparison. The app does the sums; nothing here advises. */
class ReviewTools(
    private val ports: ReviewPorts,
    private val groups: Set<DataGroup>,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** Today so far and the forecast from now; an error when there is no current one. */
    suspend fun ahead(): ToolResult {
        val now = Instant.ofEpochMilli(ports.nowMs()).atZone(zone())
        return replay(now.toLocalDate().toString(), CLOCK.format(now), current = true)
    }

    /** [current]: without a forecast made from a recent reading there is nothing to show. */
    suspend fun replay(date: String, at: String, current: Boolean = false): ToolResult {
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: return ToolResult.error("date must be YYYY-MM-DD")
        val from = day.atStartOfDay(zone()).toInstant().toEpochMilli()
        val to = minOf(day.plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli() - 1, ports.nowMs())
        if (to < from) return ToolResult.error("that day has not happened yet")
        val asked = if (at.isEmpty()) null else {
            val time = runCatching { LocalTime.parse(at) }.getOrNull() ?: return ToolResult.error("at must be HH:MM, or empty")
            day.atTime(time).atZone(zone()).toInstant().toEpochMilli()
        }
        if (asked != null && asked > to) return ToolResult.error("that time has not happened yet")
        // Past midnight too: what followed a late meal or forecast is on the next day.
        val r = ports.span(from, minOf(to + AFTER_MS, ports.nowMs()), exercise = DataGroup.ACTIVITY in groups)
        val measured = r.between(from, to)
        if (measured.size < 2) return ToolResult.error("there is no glucose on $date")
        val target = ports.target()
        val entries = entries(r, from, to)
        val then = asked?.let { ports.forecastAt(it) }?.displayed()?.takeIf { it.status == ForecastStatus.OK && it.stepMs > 0L }
        if (current && (then == null || ports.nowMs() - then.anchorTsMs > FRESH_MS)) return ToolResult.error("there is no forecast right now")
        val forecastText = if (asked == null) null else then?.let { compared(it, at, r) } ?: "no forecast could be made for $at"
        val end = then?.let { maxOf(to, it.anchorTsMs + it.horizonSteps * it.stepMs) } ?: to
        val parts = listOfNotNull(
            dayChart(r, r.between(from, end), entries, then, target), then?.let { DrawPart(PartKind.TEXT, ports.term(Term.FORECAST, at)) },
        )
        val card = Card.Drawing(ports.term(Term.REPLAY, date), parts, byApp = true)
        val v = measured.map { it.mgdl }
        val low = measured.minBy { it.mgdl }
        val high = measured.maxBy { it.mgdl }
        val inRange = 100.0 * v.count { it >= target.lowMgdl && it <= target.highMgdl } / v.size
        val summary = "$date: mean ${whole(v.average())} mg/dL, lowest ${whole(low.mgdl)} at ${clock(low.ms, low.offsetMin)}, " +
            "highest ${whole(high.mgdl)} at ${clock(high.ms, high.offsetMin)}, ${whole(inRange)} percent in ${target.lowMgdl} to ${target.highMgdl}. " +
            "The chart is shown to the user."
        val told = entries.take(MAX_ENTRIES).map { e ->
            val before = r.near(e.ms, NEAR_MS)?.let { ", glucose ${whole(it.mgdl)}" }.orEmpty()
            val after = r.near(e.ms + 2 * Reviews.HOUR_MS, NEAR_MS)?.let { ", 2 hours later ${whole(it.mgdl)}" }.orEmpty()
            "${clock(e.ms, e.offsetMin)} ${e.said}$before$after"
        }
        val cut = if (entries.size > MAX_ENTRIES) "(${entries.size - MAX_ENTRIES} more entries)" else null
        return ToolResult(
            true, (listOfNotNull(summary, forecastText) + told + listOfNotNull(cut)).joinToString("\n"),
            card = card, amounts = if (DataGroup.INSULIN in groups) r.shots.filter { it.ms in from..to }.map { it.units } else emptyList(),
        )
    }

    /** One thing logged: [said] to the model, [shown] on the chart. */
    private class Entry(val ms: Long, val offsetMin: Int, val kind: Term, val said: String, val shown: String)

    private fun entries(r: RecordSpan, from: Long, to: Long): List<Entry> {
        val meals = if (DataGroup.MEALS !in groups) emptyList() else r.meals.map {
            Entry(it.ms, it.offsetMin, Term.MEAL, "ate ${short(it.grams)} g carbs" + named(it.name), "${short(it.grams)} g")
        }
        val shots = if (DataGroup.INSULIN !in groups) emptyList() else r.shots.map {
            val kind = if (it.kind == DoseKind.BOLUS) Term.BOLUS else Term.BASAL
            Entry(it.ms, it.offsetMin, kind, "${it.kind.name.lowercase()} ${short(it.units)} units", "${short(it.units)} U")
        }
        val bouts = r.bouts.orEmpty().map {
            val min = (it.endMs - it.ms) / Reviews.MIN_MS
            Entry(it.ms, it.offsetMin, Term.EXERCISE, "${it.kind} $min min", "$min min")
        }
        return (meals + shots + bouts).filter { it.ms in from..to }.sortedBy { it.ms }
    }

    private fun compared(p: ModelPrediction, at: String, r: RecordSpan): String {
        val offset = r.near(p.anchorTsMs, Reviews.HOUR_MS)?.offsetMin ?: r.glucose.last().offsetMin
        val steps = listOf(30, 60, 90, 120).mapNotNull { min ->
            val i = (min * Reviews.MIN_MS / p.stepMs).toInt() - 1
            val mid = p.medianBg.getOrNull(i) ?: return@mapNotNull null
            val due = p.anchorTsMs + min * Reviews.MIN_MS
            val was = r.near(due, NEAR_MS)?.let { "measured ${whole(it.mgdl)}" } ?: if (due > ports.nowMs()) "still to come" else "not measured"
            val band = "likely ${whole(p.bandsMgdl[i * p.nQuantiles])} to ${whole(p.bandsMgdl[(i + 1) * p.nQuantiles - 1])}"
            "for ${clock(due, offset)} it said ${whole(mid)} ($band), $was"
        }
        return "Forecast made at $at by today's model, when glucose was ${whole(p.lastBg)}: ${steps.joinToString("; ")}"
    }

    private fun dayChart(
        r: RecordSpan, glucose: List<RecordSpan.Reading>, entries: List<Entry>, then: ModelPrediction?, target: TargetRange,
    ): DrawPart {
        val offset = then?.let { r.near(it.anchorTsMs, Reviews.HOUR_MS) }?.offsetMin ?: glucose.last().offsetMin
        val line = Rows(listOf("ts", "mgdl"), glucose.map { listOf(stamp(it.ms, it.offsetMin), short(it.mgdl)) })
        // A dose is written under its mark and the rest over it: both are often logged together.
        val (under, over) = entries.partition { it.kind == Term.BOLUS || it.kind == Term.BASAL }
        fun marks(e: List<Entry>) = Rows(
            listOf("ts", "mgdl", "kind", "label"),
            e.map { listOf(stamp(it.ms, it.offsetMin), short(r.near(it.ms, Reviews.HOUR_MS)?.mgdl ?: target.highMgdl.toDouble()), ports.term(it.kind), it.shown) },
        )
        val fan = then?.let { p ->
            Rows(
                listOf("ts", "low", "mid", "high"),
                p.medianBg.mapIndexed { i, mid ->
                    val ms = p.anchorTsMs + (i + 1) * p.stepMs
                    listOf(stamp(ms, offset), short(p.bandsMgdl[i * p.nQuantiles]), short(mid), short(p.bandsMgdl[(i + 1) * p.nQuantiles - 1]))
                },
            )
        }
        val layers = listOfNotNull(
            """{"mark":{"type":"rect","opacity":0.1},"encoding":{"y":{"datum":${target.lowMgdl}},"y2":{"datum":${target.highMgdl}}}}""",
            fan?.let { """{"data":{"name":"fan"},"mark":{"type":"area","opacity":0.25},"encoding":{$TIME,"y":{"field":"low","type":"quantitative"},"y2":{"field":"high"}}}""" },
            fan?.let { """{"data":{"name":"fan"},"mark":{"type":"line","strokeDash":[4,3]},"encoding":{$TIME,"y":{"field":"mid","type":"quantitative"}}}""" },
            """{"mark":"line","encoding":{$TIME,$LEVEL}}""",
            over.takeIf { it.isNotEmpty() }?.let { marked("over", -12) },
            under.takeIf { it.isNotEmpty() }?.let { marked("under", 14) },
        )
        val data = listOfNotNull(
            Drawings.MAIN to Drawings.gapped(line, "\"line\""), fan?.let { "fan" to it },
            over.takeIf { it.isNotEmpty() }?.let { "over" to marks(it) }, under.takeIf { it.isNotEmpty() }?.let { "under" to marks(it) },
        ).toMap()
        return DrawPart(PartKind.CHART, """{"height":260,"layer":[${layers.joinToString(",")}]}""", data)
    }

    private fun marked(data: String, dy: Int): String =
        """{"data":{"name":"$data"},"encoding":{$TIME,$LEVEL},"layer":[""" +
            """{"mark":"point","encoding":{"color":{"field":"kind","type":"nominal"}}},{"mark":{"type":"text","dy":$dy},"encoding":{"text":{"field":"label"}}}]}"""

    suspend fun estimate(kind: String, days: Int): ToolResult = when (kind) {
        AgentTools.BASAL -> drift(if (days <= 0) DRIFT_DAYS else days.coerceIn(MIN_DAYS, MAX_DAYS))
        AgentTools.SENSITIVITY -> sensitivity(if (days <= 0) SENSITIVITY_DAYS else days.coerceIn(MIN_DAYS, MAX_DAYS))
        else -> ToolResult.error("kind must be ${AgentTools.BASAL} or ${AgentTools.SENSITIVITY}")
    }

    private suspend fun back(days: Int): RecordSpan =
        ports.nowMs().let { ports.span(it - days * Reviews.DAY_MS, it, exercise = DataGroup.ACTIVITY in groups) }

    private suspend fun drift(days: Int): ToolResult {
        val r = back(days)
        val found = Reviews.drift(r)
        if (found.all { it == null }) {
            return ToolResult.error("not enough: it takes ${Reviews.ENOUGH} days with two quiet hours, at least 4 hours after any meal or bolus")
        }
        val names = found.indices.map { "%02d:00-%02d:00".format(Locale.ROOT, it * Reviews.BLOCK_H, (it + 1) * Reviews.BLOCK_H) }
        val rows = found.mapIndexedNotNull { i, s -> s?.let { listOf(names[i], signed(it.median), "${signed(it.low)} … ${signed(it.high)}", "${it.n}") } }
        val lines = found.mapIndexed { i, s ->
            if (s == null) "${names[i]}: not enough quiet time"
            else "${names[i]}: ${signed(s.median)} mg/dL per hour (middle half ${signed(s.low)} to ${signed(s.high)}), ${s.n} days"
        }
        val text = "Glucose drift on basal insulin alone, last $days days, at least 4 hours after any meal or bolus. ${unseen(r)}\n" +
            lines.joinToString("\n") + "\nAbove 0 it rises, below 0 it falls. Meals that were not logged would distort this. " +
            "Say what it shows; never name a new basal dose."
        return ToolResult(true, text, card = table(Term.DRIFT, listOf(Term.HOURS, Term.PER_HOUR, Term.MIDDLE, Term.DAYS), rows))
    }

    private suspend fun sensitivity(days: Int): ToolResult {
        val r = back(days)
        val found = Reviews.corrections(r)
        val own = if (found.size < Reviews.ENOUGH) null else Reviews.spread(found)
        val probe = ports.probe()
        if (own == null && probe == null) return ToolResult.error("not enough: ${few(found.size, days)}, and the forecast model gives no figure")
        val rows = listOfNotNull(
            own?.let { listOf(ports.term(Term.RECORD), whole(it.median), "${whole(it.low)} … ${whole(it.high)}", "${it.n}") },
            probe?.let { listOf(ports.term(Term.MODEL), whole(it.isfMgdlPerU), null, null) },
        )
        val text = listOfNotNull(
            own?.let {
                "From the record, last $days days: ${whole(it.median)} mg/dL per unit, middle half ${whole(it.low)} to ${whole(it.high)} mg/dL, " +
                    "from ${it.n} corrections that stood alone for 4 hours. ${unseen(r)}"
            } ?: "The record is not enough: ${few(found.size, days)}.",
            probe?.let {
                val hours = short(it.horizonMs.toDouble() / Reviews.HOUR_MS)
                "The forecast model's own figure: ${whole(it.isfMgdlPerU)} mg/dL per unit after $hours hours. It has no error range." +
                    if (it.isfMgdlPerU <= 0.0) " It is not believable." else ""
            } ?: "The forecast model gives no figure now.",
            "Say it as mg/dL per unit. Never work out a dose from it.",
        ).joinToString("\n")
        return ToolResult(true, text, card = table(Term.SENSITIVITY, listOf(Term.SOURCE, Term.PER_UNIT, Term.MIDDLE, Term.COUNT), rows))
    }

    private fun few(n: Int, days: Int) =
        "$n corrections from above 150 mg/dL stood alone for 4 hours in $days days, and it takes ${Reviews.ENOUGH}"

    private fun unseen(r: RecordSpan) = if (r.bouts == null) "Exercise was not taken into account." else "Hours near exercise are left out."

    private fun table(title: Term, columns: List<Term>, rows: List<List<String?>>) = Card.Drawing(
        ports.term(title), listOf(DrawPart(PartKind.TABLE, data = mapOf(Drawings.MAIN to Rows(columns.map { ports.term(it) }, rows)))), byApp = true,
    )

    suspend fun compare(name: String, grams: Double): ToolResult {
        if (name.isEmpty() && grams <= 0.0) return ToolResult.error("give a name or carbs_g")
        val r = back(COMPARE_DAYS)
        val found = Reviews.meals(r, name, grams, MAX_MEALS)
        if (found.isEmpty()) return ToolResult.error("no such meal in the last $COMPARE_DAYS days that is 4 hours old")
        fun n(v: Double?) = v?.let(::whole)
        val rows = found.map { m ->
            listOf(
                label(m), short(m.grams), short(m.units), m.leadMin?.toString(), n(m.start), n(m.peak), n(m.end), n(m.lowest),
                if (m.mixed) ports.term(Term.YES) else null,
            )
        }
        val columns = listOf(Term.WHEN, Term.CARBS, Term.UNITS, Term.LEAD, Term.START, Term.PEAK, Term.END, Term.LOWEST, Term.MIXED)
        val table = DrawPart(PartKind.TABLE, data = mapOf(Drawings.MAIN to Rows(columns.map { ports.term(it) }, rows)))
        val curves = curves(found)
        val card = Card.Drawing(ports.term(Term.COMPARED), listOfNotNull(curves, table), byApp = true)
        val told = found.map { m ->
            listOf(
                stamp(m.ms, m.offsetMin), short(m.grams), short(m.units), m.leadMin ?: "-", n(m.start) ?: "-", n(m.peak) ?: "-",
                m.peakMin ?: "-", n(m.end) ?: "-", n(m.lowest) ?: "-", if (m.mixed) "yes" else "no", harmless(m.names),
            ).joinToString("\t")
        }
        val text = "ts\tcarbs_g\tbolus_units\tbolus_minutes_before_meal\tstart\tpeak\tpeak_after_min\tat_4_hours\tlowest\tmixed\tname\n" +
            told.joinToString("\n") + "\nmixed: another meal, bolus or exercise was close, so the result is not this dose's alone. " +
            "Describe what happened; never say which dose to take. The table is shown to the user."
        return ToolResult(true, text, card = card, amounts = found.map { it.units })
    }

    /** Without the year, so three fit in a row of the legend. */
    private fun label(m: Reviews.Eaten) = stamp(m.ms, m.offsetMin).drop(5)

    private fun curves(found: List<Reviews.Eaten>): DrawPart? {
        val rows = found.flatMap { m ->
            val label = label(m)
            m.curve.flatMapIndexed { i, x ->
                val hours = "%.2f".format(Locale.ROOT, (x.ms - m.ms).toDouble() / Reviews.HOUR_MS)
                val gap = i > 0 && x.ms - m.curve[i - 1].ms > NEAR_MS
                listOfNotNull(if (gap) listOf(hours, null, label) else null, listOf(hours, short(x.mgdl), label))
            }
        }
        if (rows.isEmpty()) return null
        val title = JsonPrimitive(ports.term(Term.SINCE_MEAL))
        val spec = """{"mark":"line","encoding":{"x":{"field":"hours","type":"quantitative","title":$title},$LEVEL,"color":{"field":"meal","type":"nominal"}}}"""
        return DrawPart(PartKind.CHART, spec, mapOf(Drawings.MAIN to Rows(listOf("hours", "mgdl", "meal"), rows)))
    }

    private fun named(name: String) = harmless(name).let { if (it.isEmpty()) "" else " ($it)" }

    /** A meal's name is free text; one that names a dose would read like the record's word. */
    private fun harmless(name: String): String =
        name.replace(Regex("\\s+"), " ").take(MAX_NAME).takeIf { !DoseGuard.check(it, emptyList(), false).removed }.orEmpty()

    private fun clock(ms: Long, offsetMin: Int) = stamp(ms, offsetMin).takeLast(5)
    private fun whole(v: Double) = v.roundToInt().toString()
    private fun signed(v: Double) = v.roundToInt().let { if (it > 0) "+$it" else "$it" }
    private fun short(v: Double): String = "%.2f".format(Locale.ROOT, v).trimEnd('0').trimEnd('.')

    private companion object {
        const val NEAR_MS = 15 * Reviews.MIN_MS
        const val AFTER_MS = 3 * Reviews.HOUR_MS
        const val FRESH_MS = 15 * Reviews.MIN_MS
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
        const val MAX_ENTRIES = 18
        const val MAX_NAME = 40
        const val DRIFT_DAYS = 14
        const val SENSITIVITY_DAYS = 90
        const val COMPARE_DAYS = 180
        const val MIN_DAYS = 7
        const val MAX_DAYS = 180
        const val MAX_MEALS = 6
        const val TIME = """"x":{"field":"ts","type":"temporal","title":null}"""
        const val LEVEL = """"y":{"field":"mgdl","type":"quantitative","title":"mg/dL","scale":{"zero":false}}"""
    }
}
