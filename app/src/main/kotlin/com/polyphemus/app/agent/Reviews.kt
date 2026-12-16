package com.polyphemus.app.agent

import com.polyphemus.data.db.DoseKind
import kotlin.math.abs

/** A stretch of the record. Every list is oldest first. */
class RecordSpan(
    val fromMs: Long,
    val toMs: Long,
    val glucose: List<Reading>,
    val meals: List<Meal>,
    val shots: List<Shot>,
    /** Null when the server may not read exercise, so nothing can be left out for it. */
    val bouts: List<Bout>?,
) {
    /** [source] names the sensor; two sensors can disagree. */
    class Reading(val ms: Long, val mgdl: Double, val source: String?, val offsetMin: Int)
    class Meal(val ms: Long, val grams: Double, val name: String, val offsetMin: Int)
    class Shot(val ms: Long, val units: Double, val kind: DoseKind, val offsetMin: Int)
    class Bout(val ms: Long, val endMs: Long, val kind: String, val offsetMin: Int)

    val boluses: List<Shot> get() = shots.filter { it.kind == DoseKind.BOLUS }

    /** The reading closest to [ms], none further than [withinMs]. */
    fun near(ms: Long, withinMs: Long): Reading? {
        val at = glucose.binarySearchBy(ms) { it.ms }
        if (at >= 0) return glucose[at]
        val next = -at - 1
        return listOfNotNull(glucose.getOrNull(next - 1), glucose.getOrNull(next)).minByOrNull { abs(it.ms - ms) }
            ?.takeIf { abs(it.ms - ms) <= withinMs }
    }

    fun between(fromMs: Long, toMs: Long): List<Reading> {
        val start = glucose.binarySearchBy(fromMs) { it.ms }.let { if (it >= 0) it else -it - 1 }
        return glucose.subList(start, glucose.size).takeWhile { it.ms <= toMs }
    }

    fun active(fromMs: Long, toMs: Long): Boolean = bouts.orEmpty().any { it.ms <= toMs && it.endMs >= fromMs }
}

/** The median, the quarter on either side of it, and from how much it comes. */
data class Spread(val median: Double, val low: Double, val high: Double, val n: Int)

/** Figures worked out from the record by the app; the model only repeats them. */
object Reviews {
    const val MIN_MS = 60_000L
    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 24 * HOUR_MS

    /** How long a meal, a bolus or a bout is taken to act on glucose. */
    const val ACTS_MS = 4 * HOUR_MS
    const val LOW = 70.0

    /** Fewer days or corrections than this say nothing. */
    const val ENOUGH = 3
    const val BLOCK_H = 6

    private const val AFTER_LOW_MS = 2 * HOUR_MS
    private const val MAX_GAP_MS = 20 * MIN_MS
    private const val MIN_WINDOW_MS = 2 * HOUR_MS
    private const val NEAR_MS = 15 * MIN_MS
    private const val CORRECTS_FROM = 150.0
    private const val MIN_UNITS = 0.5
    private const val COVERED = 0.7
    private const val GRID_MS = 5 * MIN_MS

    fun spread(values: List<Double>): Spread {
        val s = values.sorted()
        fun at(q: Double): Double {
            val p = q * (s.size - 1)
            val i = p.toInt()
            return if (i + 1 < s.size) s[i] + (p - i) * (s[i + 1] - s[i]) else s[i]
        }
        return Spread(at(0.5), at(0.25), at(0.75), s.size)
    }

    /** Slopes in mg/dL per hour by quarter of the day, on basal alone; [Spread.n] counts days. */
    fun drift(r: RecordSpan): List<Spread?> {
        val busy = r.meals.map { it.ms..it.ms + ACTS_MS } + r.boluses.map { it.ms..it.ms + ACTS_MS } +
            r.bouts.orEmpty().map { it.ms..it.endMs + ACTS_MS } +
            r.glucose.filter { it.mgdl < LOW }.map { it.ms..it.ms + AFTER_LOW_MS }
        val covered = union(busy)
        val slopes = List(24 / BLOCK_H) { ArrayList<Pair<Long, Double>>() }
        var run = ArrayList<RecordSpan.Reading>()
        fun hours(x: RecordSpan.Reading) = Math.floorDiv(x.ms + x.offsetMin * MIN_MS, HOUR_MS)
        fun block(x: RecordSpan.Reading) = Math.floorDiv(hours(x), BLOCK_H.toLong())
        fun close() {
            if (run.size > 2 && run.last().ms - run.first().ms >= MIN_WINDOW_MS) {
                val b = block(run.first())
                slopes[Math.floorMod(b, slopes.size)] += Math.floorDiv(b, slopes.size.toLong()) to slope(run)
            }
            run = ArrayList()
        }
        var at = 0
        for (x in r.glucose) {
            while (at < covered.size && covered[at].last < x.ms) at++
            if (at < covered.size && x.ms in covered[at]) {
                close()
                continue
            }
            val before = run.lastOrNull()
            if (before != null && (x.ms - before.ms > MAX_GAP_MS || x.source != before.source || block(x) != block(before))) close()
            run += x
        }
        close()
        return slopes.map { s ->
            // One figure a day, so a day with two windows does not count twice.
            val days = s.groupBy({ it.first }, { it.second }).values.map { it.average() }
            if (days.size < ENOUGH) null else spread(days)
        }
    }

    private fun union(all: List<LongRange>): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (x in all.sortedBy { it.first }) {
            val last = out.lastOrNull()
            if (last != null && x.first <= last.last) out[out.size - 1] = last.first..maxOf(last.last, x.last) else out += x
        }
        return out
    }

    private fun slope(run: List<RecordSpan.Reading>): Double {
        val x = run.map { (it.ms - run.first().ms).toDouble() / HOUR_MS }
        val mx = x.average()
        val my = run.map { it.mgdl }.average()
        return x.indices.sumOf { (x[it] - mx) * (run[it].mgdl - my) } / x.sumOf { (it - mx) * (it - mx) }
    }

    /** Fall in mg/dL per unit, four hours after each correction that stood alone. */
    fun corrections(r: RecordSpan): List<Double> {
        val shots = together(r.boluses.map { Timed(it.ms, it.units) })
        return shots.mapNotNull { s ->
            val end = s.ms + ACTS_MS
            val alone = shots.none { it !== s && abs(it.ms - s.ms) < ACTS_MS } && r.meals.none { abs(it.ms - s.ms) < ACTS_MS } &&
                !r.active(s.ms - ACTS_MS, end)
            if (!alone || s.amount < MIN_UNITS || end > r.toMs) return@mapNotNull null
            val start = r.near(s.ms, NEAR_MS) ?: return@mapNotNull null
            val after = r.near(end, NEAR_MS) ?: return@mapNotNull null
            // A low was most likely treated, and the rise would hide the rest of the fall.
            if (start.mgdl < CORRECTS_FROM || start.source != after.source || r.between(s.ms, end).any { it.mgdl < LOW }) return@mapNotNull null
            (start.mgdl - after.mgdl) / s.amount
        }
    }

    class Timed(val ms: Long, val amount: Double)

    /** Entries made within a quarter of an hour are one, at the time of the first. */
    private fun together(all: List<Timed>): List<Timed> {
        val out = ArrayList<Timed>()
        for (x in all) {
            val last = out.lastOrNull()
            if (last != null && x.ms - last.ms <= NEAR_MS) out[out.size - 1] = Timed(last.ms, last.amount + x.amount) else out += x
        }
        return out
    }

    /** A past meal and the four hours after it. Glucose is null where readings are missing. */
    class Eaten(
        val ms: Long,
        val offsetMin: Int,
        val names: String,
        val grams: Double,
        val units: Double,
        /** Minutes from the first bolus to the meal; negative when it came after. */
        val leadMin: Long?,
        val start: Double?,
        val peak: Double?,
        val peakMin: Long?,
        val end: Double?,
        val lowest: Double?,
        /** Another meal, bolus or bout fell close enough to blur the result. */
        val mixed: Boolean,
        val curve: List<RecordSpan.Reading>,
    )

    private const val BOLUS_BEFORE_MS = 45 * MIN_MS
    private const val BOLUS_AFTER_MS = 60 * MIN_MS
    private const val SAME_CARBS = 0.2
    private const val SAME_CARBS_G = 5.0

    /** Meals like [name], or of about [grams]; newest first, at most [most]. */
    fun meals(r: RecordSpan, name: String, grams: Double, most: Int): List<Eaten> {
        val groups = ArrayList<ArrayList<RecordSpan.Meal>>()
        for (m in r.meals) {
            val last = groups.lastOrNull()
            if (last != null && m.ms - last.first().ms <= NEAR_MS) last += m else groups += arrayListOf(m)
        }
        val near = maxOf(grams * SAME_CARBS, SAME_CARBS_G)
        return groups.filter { g ->
            g.first().ms + ACTS_MS <= r.toMs &&
                if (name.isNotEmpty()) g.any { it.name.contains(name, ignoreCase = true) } else abs(g.sumOf { it.grams } - grams) <= near
        }.takeLast(most).asReversed().map { g -> eaten(r, g, groups) }
    }

    private fun eaten(r: RecordSpan, g: List<RecordSpan.Meal>, all: List<List<RecordSpan.Meal>>): Eaten {
        val at = g.first().ms
        val end = at + ACTS_MS
        val (own, other) = r.boluses.filter { it.ms in at - ACTS_MS..end }.partition { it.ms in at - BOLUS_BEFORE_MS..at + BOLUS_AFTER_MS }
        val curve = r.between(at, end)
        val whole = curve.size >= COVERED * (ACTS_MS / GRID_MS)
        val peak = curve.takeIf { whole }?.maxByOrNull { it.mgdl }
        return Eaten(
            ms = at,
            offsetMin = g.first().offsetMin,
            names = g.map { it.name }.filter { it.isNotBlank() }.distinct().joinToString(),
            grams = g.sumOf { it.grams },
            units = own.sumOf { it.units },
            leadMin = own.firstOrNull()?.let { (at - it.ms) / MIN_MS },
            start = r.near(at, NEAR_MS)?.mgdl,
            peak = peak?.mgdl,
            peakMin = peak?.let { (it.ms - at) / MIN_MS },
            end = r.near(end, NEAR_MS)?.mgdl,
            lowest = curve.takeIf { whole }?.minOf { it.mgdl },
            mixed = other.isNotEmpty() || all.any { it !== g && abs(it.first().ms - at) < ACTS_MS } || r.active(at - ACTS_MS, end),
            curve = curve,
        )
    }
}
