package com.polyphemus.feature.game

import com.polyphemus.core.model.AlertThresholds
import com.polyphemus.core.model.Obstacle
import com.polyphemus.core.model.TerrainSpec
import com.polyphemus.core.model.UnitSpace
import com.polyphemus.ui.game.GameTrack
import com.polyphemus.ui.game.mgdlInUnit
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Chasm geometry; `game.rs` PAD_MIN_VX and its pad tests are tuned to exactly this. */
internal const val CHASM_W_M = 60f
internal const val CHASM_RISE_M = 6f
internal const val PAD_LAUNCH_MS = 34f
internal const val PAD_HALF_W_M = 5f
internal const val PAD_H_M = 1f

/** Pad centre this far before the lip, so a front wheel on it still has the rear on the ground. */
private const val PAD_LEAD_M = 8f

/** Level ground kept before a lip and after a landing; the blend back to the trace past each. */
private const val RUNUP_M = 40f
private const val LANDING_M = 50f
private const val BLEND_M = 20f

/** Most a stretch may climb or fall and still take a chasm; past it the cut reads as a cliff. */
private const val FLAT_TOL_M = 10f

/** Ground kept clear after the drop, and the spacing between chasms (±30 %). */
private const val START_CLEAR_M = 300f
private const val CHASM_EVERY_M = 650f

/** Bump height (m) in range, and the extra once [DEPTH_FULL_M] beyond a threshold. */
private const val ROUGH_BASE_M = 0.7f
private const val ROUGH_EXTRA_M = 3.6f
private const val DEPTH_FULL_M = 15f

/** Bump wavelengths: a swell and a short, steep chop. */
private const val SWELL_M = 12f
private const val CHOP_M = 4.5f

/** Rocks and logs: spacing (±40 %), tighter out of range; ground kept clear around a chasm. */
private const val HAZARD_EVERY_M = 120f
private const val HAZARD_OUT_SHARE = 0.55f
private const val HAZARD_CLEAR_M = 30f

/** Canister spacing (±30 %); each fills [CANISTER_FILL] of the tank. */
private const val CANISTER_EVERY_M = 230f
internal const val CANISTER_FILL = 0.34f

/** Height over the lip a pad's flight carries a canister at, mid-chasm. */
private const val ARC_CANISTER_M = 15f

/** Widest trace gap a pad jumps (m), and most its far lip may rise; the solver aims the throw. */
private const val GAP_JUMP_M = 240f
private const val GAP_RISE_M = 30f

/** Ground kept level either side of a bridge, so its deck meets the lips without a step. */
private const val BRIDGE_APRON_M = 10f

/** Two crossings of one kind closer than this are one excursion: sensor noise at the line. */
private const val ALERT_DEBOUNCE_M = 240f

/** Metres ahead of an excursion's start the car is told of it. */
internal const val ALERT_AHEAD_M = 260f

internal enum class CourseProp { Rock, Log, Pad }

/** The car's course over the trace: roughened ground, cut chasms, pads, hazards, alerts. */
internal class DriveCourse(
    val track: GameTrack,
    /** Every box the solver stands up: rocks, logs and pads, ascending x. */
    val obstacles: List<Obstacle>,
    /** [CourseProp.ordinal] per obstacle, parallel. */
    val kinds: IntArray,
    val canisters: PickupField,
    /** Chasm lips, ascending; [chasmEnds] the far lips. */
    val chasmStarts: FloatArray,
    val chasmEnds: FloatArray,
    /** Where each excursion out of range begins, ascending; true for a low. */
    val alertXs: FloatArray,
    val alertLow: BooleanArray,
    /** What the solver stands on: [track] with each bridge's deck laid over its gap. */
    val solverTerrain: TerrainSpec = track.terrain,
    /** Trace gaps too wide to jump, lip to far lip, ascending; [track] keeps them open. */
    val bridgeStarts: FloatArray = FloatArray(0),
    val bridgeEnds: FloatArray = FloatArray(0),
) {
    /** The nearest excursion start within [ALERT_AHEAD_M] ahead of [x]: 1 low, 2 high, 0 none. */
    fun alertAhead(x: Float): Int {
        val i = firstAtOrAfter(alertXs, x)
        if (i >= alertXs.size || alertXs[i] - x > ALERT_AHEAD_M) return 0
        return if (alertLow[i]) 1 else 2
    }

    companion object {
        fun bare(track: GameTrack) = DriveCourse(
            track, emptyList(), IntArray(0), PickupField.EMPTY,
            FloatArray(0), FloatArray(0), FloatArray(0), BooleanArray(0),
        )
    }
}

internal fun firstAtOrAfter(xs: FloatArray, x: Float): Int {
    var lo = 0
    var hi = xs.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (xs[mid] < x) lo = mid + 1 else hi = mid
    }
    return lo
}

/** Deterministic in the trace: the same day lays the same course. BG decides the roughness. */
internal fun buildDriveCourse(
    track: GameTrack,
    dropX: Float,
    unit: UnitSpace,
    kovatchevF: ((Double) -> Double)?,
    thresholds: AlertThresholds?,
): DriveCourse {
    if (!track.isPlayable || !dropX.isFinite()) return DriveCourse.bare(track)
    val base = track.heights
    val n = base.size
    val dx = track.dx
    val map = track.map
    val lowY = thresholds?.let { map.worldYOf(mgdlInUnit(it.lowMgdl, unit, kovatchevF)) } ?: Float.NaN
    val highY = thresholds?.let { map.worldYOf(mgdlInUnit(it.highMgdl, unit, kovatchevF)) } ?: Float.NaN
    val h = base.copyOf()
    val keep = BooleanArray(n)
    val obstacles = ArrayList<Obstacle>()
    val kinds = ArrayList<Int>()
    val cansX = ArrayList<Float>()
    val cansY = ArrayList<Float>()
    val starts = ArrayList<Float>()
    val ends = ArrayList<Float>()

    fun idx(x: Float): Int = floor(x / dx).toInt()
    fun inRange(v: Float): Boolean = (lowY.isNaN() || v >= lowY) && (highY.isNaN() || v < highY)

    // Chasms: on in-range, near-level stretches only, each with its pad.
    var x = dropX + START_CLEAR_M
    var k = 0
    while (true) {
        val a = idx(x - RUNUP_M - BLEND_M)
        val lip = idx(x)
        val far = idx(x + CHASM_W_M)
        val b = idx(x + CHASM_W_M + LANDING_M + BLEND_M)
        if (b >= n) break
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        var ok = a >= 0
        if (ok) {
            for (i in a..b) {
                val v = base[i]
                if (!v.isFinite() || !inRange(v)) { ok = false; break }
                lo = min(lo, v)
                hi = max(hi, v)
            }
        }
        if (!ok || hi - lo > FLAT_TOL_M) {
            x += 10f
            continue
        }
        val lipY = base[lip]
        val landY = lipY + CHASM_RISE_M
        val runup = idx(x - RUNUP_M)
        val landEnd = idx(x + CHASM_W_M + LANDING_M)
        for (i in a..b) {
            keep[i] = true
            h[i] = when {
                i < runup -> blend(base[i], lipY, (i - a).toFloat() / (runup - a).coerceAtLeast(1))
                i < lip -> lipY
                i < far -> Float.NaN
                i < landEnd -> landY
                else -> blend(landY, base[i], (i - landEnd).toFloat() / (b - landEnd).coerceAtLeast(1))
            }
        }
        val lipX = lip * dx
        starts.add(lipX)
        ends.add(far * dx)
        obstacles.add(Obstacle(lipX - PAD_LEAD_M, PAD_HALF_W_M, PAD_H_M, 0f, PAD_LAUNCH_MS))
        kinds.add(CourseProp.Pad.ordinal)
        cansX.add(lipX + CHASM_W_M * 0.5f)
        cansY.add(lipY + RIDE_M + ARC_CANISTER_M)
        k++
        x = far * dx + CHASM_EVERY_M * (1f + 0.3f * (2f * hash01(k * 7 + 1) - 1f))
    }

    // Gaps in the trace itself: a pad before each one a jump clears, a bridge over the rest.
    val bridgeLips = ArrayList<Int>()
    val bridgeFars = ArrayList<Int>()
    var gap = 1
    while (gap < n) {
        if (!base[gap].isNaN() || base[gap - 1].isNaN()) {
            gap++
            continue
        }
        val lip = gap - 1
        var far = gap
        while (far < n && base[far].isNaN()) far++
        if (far >= n) break
        val lipX = lip * dx
        val farX = far * dx
        val padX = lipX - PAD_LEAD_M
        val padFrom = idx(padX - PAD_HALF_W_M)
        val footed = padFrom >= 0 && (padFrom..lip).all { base[it].isFinite() }
        if (farX - lipX <= GAP_JUMP_M && base[far] - base[lip] <= GAP_RISE_M && footed) {
            for (j in max(0, idx(lipX - RUNUP_M))..min(n - 1, idx(farX + LANDING_M))) keep[j] = true
            obstacles.add(Obstacle(padX, PAD_HALF_W_M, PAD_H_M, 0f, PAD_LAUNCH_MS))
            kinds.add(CourseProp.Pad.ordinal)
            starts.add(lipX)
            ends.add(farX)
            cansX.add(0.5f * (lipX + farX))
            cansY.add(base[lip] + RIDE_M + ARC_CANISTER_M)
        } else {
            for (j in max(0, idx(lipX - BRIDGE_APRON_M))..min(n - 1, idx(farX + BRIDGE_APRON_M))) keep[j] = true
            bridgeLips.add(lip)
            bridgeFars.add(far)
        }
        gap = far
    }

    roughen(h, keep, dx, lowY, highY)
    val course = track.withHeights(h)
    val deck = h.copyOf()
    for (b in bridgeLips.indices) {
        val lip = bridgeLips[b]
        val far = bridgeFars[b]
        for (j in lip + 1 until far) deck[j] = h[lip] + (h[far] - h[lip]) * (j - lip) / (far - lip).toFloat()
    }

    // Rocks and logs: on footed ground, clear of every chasm's run-up and landing.
    x = dropX + START_CLEAR_M * 0.5f
    k = 0
    while (x < track.length) {
        k++
        val i = idx(x)
        val g = course.groundAt(x)
        val footed = g.isFinite() && course.groundAt(x - 4f).isFinite() && course.groundAt(x + 4f).isFinite()
        val clear = (max(0, idx(x - HAZARD_CLEAR_M))..min(n - 1, idx(x + HAZARD_CLEAR_M))).none { keep[it] }
        val out = i in 0 until n && base[i].isFinite() && !inRange(base[i])
        if (footed && clear) {
            if (hash01(k * 13 + 5) < 0.6f) {
                obstacles.add(Obstacle(x, 1.6f + 1.0f * hash01(k * 3), 1.4f + 1.0f * hash01(k * 5), 0f))
                kinds.add(CourseProp.Rock.ordinal)
            } else {
                obstacles.add(Obstacle(x, 1.2f, 2.2f, 0f))
                kinds.add(CourseProp.Log.ordinal)
            }
        }
        val step = HAZARD_EVERY_M * (if (out) HAZARD_OUT_SHARE else 1f)
        x += step * (0.6f + 0.8f * hash01(k * 11 + 2))
    }

    // Canisters at riding height, wherever there is ground under them.
    x = dropX + CANISTER_EVERY_M * 0.5f
    k = 0
    while (x < track.length) {
        k++
        val g = course.groundAt(x)
        if (g.isFinite()) {
            cansX.add(x)
            cansY.add(g + RIDE_M)
        }
        x += CANISTER_EVERY_M * (1f + 0.3f * (2f * hash01(k * 17 + 3) - 1f))
    }

    val (alertXs, alertLow) = alerts(base, dx, lowY, highY)
    val canOrder = cansX.indices.sortedBy { cansX[it] }
    val obsOrder = obstacles.indices.sortedBy { obstacles[it].x }
    val chasmOrder = starts.indices.sortedBy { starts[it] }
    return DriveCourse(
        track = course,
        obstacles = obsOrder.map { obstacles[it] },
        kinds = IntArray(obsOrder.size) { kinds[obsOrder[it]] },
        canisters = PickupField(
            FloatArray(canOrder.size) { cansX[canOrder[it]] },
            FloatArray(canOrder.size) { cansY[canOrder[it]] },
        ),
        chasmStarts = FloatArray(chasmOrder.size) { starts[chasmOrder[it]] },
        chasmEnds = FloatArray(chasmOrder.size) { ends[chasmOrder[it]] },
        alertXs = alertXs,
        alertLow = alertLow,
        solverTerrain = if (bridgeLips.isEmpty()) course.terrain else course.withHeights(deck).terrain,
        bridgeStarts = FloatArray(bridgeLips.size) { bridgeLips[it] * dx },
        bridgeEnds = FloatArray(bridgeFars.size) { bridgeFars[it] * dx },
    )
}

private fun blend(a: Float, b: Float, t: Float): Float {
    val s = t.coerceIn(0f, 1f)
    return a + (b - a) * s * s * (3f - 2f * s)
}

/** Zero-mean bumps, taller and choppier the further out of range; tapered into kept ground. */
private fun roughen(h: FloatArray, keep: BooleanArray, dx: Float, lowY: Float, highY: Float) {
    val n = h.size
    // Metres to the nearest kept sample, either way.
    val dist = FloatArray(n)
    var last = Float.NEGATIVE_INFINITY
    for (i in 0 until n) {
        if (keep[i]) last = i * dx
        dist[i] = i * dx - last
    }
    last = Float.POSITIVE_INFINITY
    for (i in n - 1 downTo 0) {
        if (keep[i]) last = i * dx
        dist[i] = min(dist[i], last - i * dx)
    }
    for (i in 0 until n) {
        val v = h[i]
        if (keep[i] || !v.isFinite()) continue
        val depth = max(if (lowY.isNaN()) 0f else lowY - v, if (highY.isNaN()) 0f else v - highY)
        val out = (depth / DEPTH_FULL_M).coerceIn(0f, 1f)
        val x = i * dx
        val swell = valueNoise(x / SWELL_M, 1)
        val chop = valueNoise(x / CHOP_M, 2)
        val amp = ROUGH_BASE_M + ROUGH_EXTRA_M * out
        val bump = amp * ((1f - 0.5f * out) * swell + (0.35f + 0.5f * out) * chop)
        val taper = (dist[i] / BLEND_M).coerceIn(0f, 1f)
        h[i] = max(0f, v + bump * taper)
    }
}

/** Smooth value noise in [-1, 1]; [salt] keeps the octaves unrelated. */
private fun valueNoise(u: Float, salt: Int): Float {
    val i = floor(u).toInt()
    val f = u - i
    val a = 2f * hash01(i * 31 + salt * 977) - 1f
    val b = 2f * hash01((i + 1) * 31 + salt * 977) - 1f
    return a + (b - a) * f * f * (3f - 2f * f)
}

/** Where the trace leaves range, read on the raw trace so a bump never raises a false alert. */
private fun alerts(h: FloatArray, dx: Float, lowY: Float, highY: Float): Pair<FloatArray, BooleanArray> {
    if (lowY.isNaN() || highY.isNaN()) return FloatArray(0) to BooleanArray(0)
    val xs = ArrayList<Float>()
    val lows = ArrayList<Boolean>()
    var lastLow = Float.NEGATIVE_INFINITY
    var lastHigh = Float.NEGATIVE_INFINITY
    for (i in 1 until h.size) {
        val p = h[i - 1]
        val v = h[i]
        if (!p.isFinite() || !v.isFinite()) continue
        val x = i * dx
        if (p >= lowY && v < lowY) {
            if (x - lastLow >= ALERT_DEBOUNCE_M) { xs.add(x); lows.add(true) }
            lastLow = x
        } else if (p < highY && v >= highY) {
            if (x - lastHigh >= ALERT_DEBOUNCE_M) { xs.add(x); lows.add(false) }
            lastHigh = x
        }
    }
    return xs.toFloatArray() to lows.toBooleanArray()
}
