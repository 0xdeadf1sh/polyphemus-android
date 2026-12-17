package com.polyphemus.app.agent

import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.TableDoc
import com.polyphemus.agent.sandbox.RecordTable
import com.polyphemus.analyze.MetricFamily
import com.polyphemus.analyze.ReportMetrics
import com.polyphemus.analyze.store.CaptureStore
import com.polyphemus.analyze.store.Report
import com.polyphemus.analyze.store.ReportStore
import com.polyphemus.core.model.Measurement
import com.polyphemus.core.model.MeasurementType
import com.polyphemus.core.model.ReadingProvenance
import com.polyphemus.data.PolyphemusRepository
import com.polyphemus.data.db.SampleWindowFingerprint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

interface RecordSource {
    /** The record as it stands at [nowMs]. */
    suspend fun build(groups: Set<DataGroup>, nowMs: Long): RecordCopy.Copy

    /** Drops whatever is kept between two copies. */
    fun forget()
}

/** The part of the record a server may be shown, copied out for the sandbox. Read only. */
class RecordCopy(
    private val repository: PolyphemusRepository,
    private val captures: CaptureStore,
    private val reports: ReportStore,
    private val cpu: CoroutineDispatcher,
    private val panels: PanelCopy,
) : RecordSource {
    /** Glucose and steps before yesterday: too many rows to read for each question. */
    private class Older(
        val span: LongRange,
        val zone: ZoneId,
        val mark: SampleWindowFingerprint,
        val bg: List<List<Any?>>?,
        val steps: List<List<Any?>>?,
    )

    @Volatile private var older: Older? = null

    override fun forget() {
        older = null
    }

    /** [insulin]: every logged amount and daily total, the only ones the model may repeat. */
    class Copy(val tables: List<RecordTable>, val docs: List<TableDoc>, val insulin: List<Double> = emptyList())

    /** Empty tables are left out, so the prompt never offers one. */
    override suspend fun build(groups: Set<DataGroup>, nowMs: Long): Copy = withContext(cpu) {
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        fun start(daysAgo: Long) = today.minusDays(daysAgo).atStartOfDay(zone).toInstant().toEpochMilli()
        val recent = start(1)..nowMs
        val old = older(start(BG_DAYS) until recent.first, zone, groups)
        val insulin = HashSet<Double>()
        val out = ArrayList<Pair<RecordTable, String>>()
        fun add(name: String, columns: String, about: String, rows: List<List<Any?>>) {
            if (rows.isNotEmpty()) out += RecordTable(name, columns.split(" "), rows) to about
        }
        if (DataGroup.GLUCOSE in groups) {
            add("bg", "ts mgdl", "glucose, every 5 minutes", old.bg.orEmpty() + bg(recent))
        }
        if (DataGroup.MEALS in groups) {
            val rows = repository.loggedMealsInRange(0L, nowMs).map {
                listOf(stamp(it.tsMs, it.tzOffsetMin), it.note, it.grams, it.proteinG, it.fatG, it.kcal)
            }
            add("meal", "ts name carbs_g protein_g fat_g kcal", "", rows)
        }
        if (DataGroup.INSULIN in groups) {
            val doses = repository.loggedDosesInRange(0L, nowMs)
            val rows = doses.map { listOf(stamp(it.tsMs, it.tzOffsetMin), it.kind.name.lowercase(), it.units) }
            add("insulin", "ts kind units", "kind is 'bolus' or 'basal'", rows)
            insulin += amounts(doses.map { Triple(stamp(it.tsMs, it.tzOffsetMin).take(10), it.kind.name, it.units) })
        }
        if (DataGroup.ACTIVITY in groups) {
            val bouts = repository.loggedExerciseInRange(0L, nowMs)
                .map { listOf(stamp(it.tsMs, it.tzOffsetMin), it.kind.lowercase(), it.durationMin) }
            add("exercise", "ts kind minutes", "", bouts)
            add("steps", "ts steps", "one row a day", old.steps.orEmpty() + steps(recent, zone))
        }
        if (DataGroup.MEASUREMENTS in groups) measurements(::add)
        if (DataGroup.MEDICATION in groups) medication(::add)
        photos(groups, ::add)
        panels.build(groups, nowMs, ::add)
        Copy(out.map { it.first }, out.map { (t, about) -> TableDoc(t.name, t.columns, about) }, insulin.toList())
    }

    /** Read again only when the stretch has moved on or a sample in it has changed. */
    private suspend fun older(span: LongRange, zone: ZoneId, groups: Set<DataGroup>): Older {
        // Taken before the rows: a change in between shows up at the next question.
        val mark = repository.sampleWindowFingerprint(span.first, span.last)
        val held = older?.takeIf { it.span == span && it.zone == zone && it.mark == mark }
        return Older(
            span, zone, mark,
            bg = held?.bg ?: if (DataGroup.GLUCOSE in groups) bg(span) else null,
            steps = held?.steps ?: if (DataGroup.ACTIVITY in groups) steps(span, zone) else null,
        ).also { older = it }
    }

    private suspend fun bg(span: LongRange): List<List<Any?>> = repository.samplesInRange(span.first, span.last)
        .filter { it.bgMgdl != null && it.bgProvenance == ReadingProvenance.MEASURED }
        .map { listOf(stamp(it.ts, it.tzOffsetMin), it.bgMgdl) }

    private suspend fun steps(span: LongRange, zone: ZoneId): List<List<Any?>> = repository.stepSeriesInRange(span.first, span.last)
        .groupBy { Instant.ofEpochMilli(it.ts).atZone(zone).toLocalDate() }
        .map { (day, b) -> listOf("$day 00:00", b.sumOf { it.steps }) }

    private suspend fun measurements(add: (String, String, String, List<List<Any?>>) -> Unit) {
        val byType = repository.observeMeasurements(MeasurementType.entries.map { it.key }).first().groupBy { it.kind }
        fun of(t: MeasurementType) = byType[t].orEmpty()
        fun one(rows: List<Measurement>) = rows.map { listOf(stamp(it.tsMs, it.tzOffsetMin), it.value) }
        add("weight", "ts kg", "", one(of(MeasurementType.WEIGHT)))
        add(
            "bp", "ts systolic diastolic", "blood pressure",
            of(MeasurementType.BLOOD_PRESSURE).map { listOf(stamp(it.tsMs, it.tzOffsetMin), it.value, it.value2) },
        )
        // Stored at bedtime in minutes; the model asks about the morning it belongs to.
        add(
            "sleep", "ts hours", "ts is the wake-up time",
            of(MeasurementType.SLEEP).map {
                listOf(stamp(it.tsMs + (it.value * 60_000).toLong(), it.tzOffsetMin), Math.round(it.value / 6.0) / 10.0)
            },
        )
        val other = MeasurementType.entries - MeasurementType.WEIGHT - MeasurementType.BLOOD_PRESSURE - MeasurementType.SLEEP
        val rows = other.flatMap { t -> of(t).map { listOf(stamp(it.tsMs, it.tzOffsetMin), t.key, it.value, t.canonical.symbol) } }
        val kinds = other.filter { of(it).isNotEmpty() }.joinToString { "'${it.key}'" }
        add("reading", "ts kind value unit", "kind is $kinds", rows)
    }

    private suspend fun medication(add: (String, String, String, List<List<Any?>>) -> Unit) {
        val all = repository.medications()
        val names = all.associate { it.id to it.name }
        add(
            "medication", "name dose times active", "",
            all.map { m ->
                val times = m.schedule.timesMin.joinToString(" ") { "%02d:%02d".format(it / 60, it % 60) }
                listOf(m.name, m.dose, times.ifEmpty { "as needed" }, if (m.active) 1 else 0)
            },
        )
        val taken = repository.observeIntakesSince(0L).first()
        add("intake", "ts medication status", "status is 'taken' or 'skipped'", taken.map { listOf(stamp(it.atMs, it.tzOffsetMin), names[it.medicationId], it.status) })
    }

    private suspend fun photos(groups: Set<DataGroup>, add: (String, String, String, List<List<Any?>>) -> Unit) {
        if (DataGroup.PHOTOS in groups) {
            captures.load()
            val rows = captures.items.value.orEmpty().map { listOf(it.id, stamp(it.takenAt), it.kind.id) }
            add("photo", "id ts kind", "open one with look", rows)
        }
        if (DataGroup.REPORTS in groups) {
            reports.load()
            val rows = reports.items.value.orEmpty().flatMap(::reportRows)
            add("report", "id ts model name value scale", "estimates from photos, not diagnoses", rows)
        }
    }

    companion object {
        private const val BG_DAYS = 400L
        private val FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        /** id, ts, model, name, value, scale. */
        fun reportRows(r: Report): List<List<Any?>> {
            val outcome = ReportMetrics.decode(r).outcome ?: return emptyList()
            return ReportMetrics.values(outcome).map { (k, v) ->
                val name = listOf(k.family.name.lowercase(), k.name, k.sub).filter { it.isNotEmpty() }.joinToString(" ")
                listOf(r.id, stamp(r.takenAt), r.model, name, v, scale(k.family))
            }
        }

        private fun scale(f: MetricFamily): String = when (f) {
            MetricFamily.AGE, MetricFamily.AGE_GAP -> "years"
            MetricFamily.BMI -> "kg/m2"
            MetricFamily.SURV -> "probability"
            MetricFamily.HEALTH, MetricFamily.SPEC -> "logit"
            MetricFamily.TASK -> "model score"
        }

        /** Each dose of (day, kind, units), with each day's total by kind and altogether. */
        fun amounts(doses: List<Triple<String, String, Double>>): Set<Double> =
            (doses.map { it.third } + doses.groupBy { it.first }.values.map { d -> d.sumOf { it.third } } +
                doses.groupBy { it.first to it.second }.values.map { d -> d.sumOf { it.third } }).toSet()

        /** The wall clock the row was lived in, by its own offset. */
        fun stamp(ms: Long, offsetMin: Int): String =
            Instant.ofEpochMilli(ms).atOffset(ZoneOffset.ofTotalSeconds(offsetMin * 60)).format(FORMAT)

        fun stamp(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(FORMAT)

        /** A `ts` the model selected back to an instant; a bare day is its midnight. */
        fun instant(ts: String, zone: ZoneId = ZoneId.systemDefault()): Long? = runCatching {
            val full = when (ts.length) {
                10 -> "$ts 00:00"
                13 -> "$ts:00"
                else -> ts.take(16)
            }
            LocalDateTime.parse(full, FORMAT).atZone(zone).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
