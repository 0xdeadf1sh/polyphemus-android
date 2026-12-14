package com.polyphemus.feature.game

import com.polyphemus.core.model.CarState
import com.polyphemus.core.model.CarTuning
import com.polyphemus.core.model.RunState
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Share of the solved suspension motion the body is drawn with; the wheels stay solved. */
private const val BODY_GAIN = 1.5f

/** The landing dip: an underdamped spring (rad/s, ratio) kicked at this speed per intensity. */
private const val DIP_OMEGA = 14f
private const val DIP_ZETA = 0.45f
private const val DIP_KICK_MS = 25f

/** Furthest the drawn body moves off its solved pose: down, and up, in wheel radii. */
private const val DROP_MAX_R = 0.35f
private const val LIFT_MAX_R = 0.15f

/** Most pitch added over the solved angle (rad), about 4 degrees. */
private const val PITCH_MAX = 0.07f

/** Clearance (m) the drawn body keeps above the bump stop. */
private const val STOP_CLEAR_M = 0.1f

/** Landing squash: share of body height at full intensity, and the seconds it eases out over. */
private const val SQUASH = 0.08f
private const val SQUASH_S = 0.15f

/** Nitro's drawn strength: seconds to swell, to die, and the strength a relight bursts below. */
private const val BOOST_IN_S = 0.06f
private const val BOOST_OUT_S = 0.18f
private const val BOOST_RELIGHT = 0.3f

private const val STEP_S = 1f / 120f
private const val MAX_DT_S = 0.25f


/** Game thread, simulated time: the body's drawn motion over its solved pose. Allocates nothing. */
internal class CarJuice(
    private val travelM: Float,
    bumpM: Float,
    private val wheelRadiusM: Float,
    private val gain: Float = BODY_GAIN,
) {
    constructor(t: CarTuning) : this(t.suspensionTravel, t.suspensionBump, t.wheelRadius)

    /** Metres along chassis-down: positive lowers the body toward the axles. */
    var dropM = 0f
        private set

    /** Radians added to the solved angle, counter-clockwise-positive. */
    var pitch = 0f
        private set

    /** Body y scale about the axle line, 1 at rest. */
    var squash = 1f
        private set

    /** Hub extension below the underside at rest (m). */
    var restExtM = 0f
        private set

    /** The nitro flame's strength in [0, 1], eased so it swells and dies instead of switching. */
    var boostK = 0f
        private set

    /** Simulated seconds since the flame last lit from cold; infinite until it has. */
    var boostAgeS = Float.POSITIVE_INFINITY
        private set

    /** Droop-to-stop travel (m): compression 0..1 spans it. */
    private val spanM = travelM + bumpM
    private var dip = 0f
    private var dipV = 0f
    private var landK = 0f
    private var landAgeS = Float.POSITIVE_INFINITY
    private var airborne = false
    private var burning = false

    fun start(s: CarState) {
        dip = 0f
        dipV = 0f
        landK = 0f
        landAgeS = Float.POSITIVE_INFINITY
        airborne = s.airborne
        boostK = 0f
        boostAgeS = Float.POSITIVE_INFINITY
        burning = false
        shape(s)
    }

    fun observe(s: CarState, dtS: Float) {
        if (!(dtS > 0f) || !dtS.isFinite()) return
        val dt = min(dtS, MAX_DT_S)
        if (airborne && !s.airborne && s.run != RunState.Crashed) {
            landK = FeelTracker.impactIntensity(s.impactImpulse)
            landAgeS = 0f
            dipV += DIP_KICK_MS * landK
        } else {
            landAgeS += dt
        }
        airborne = s.airborne
        if (s.boosting && !burning && boostK < BOOST_RELIGHT) boostAgeS = 0f else boostAgeS += dt
        burning = s.boosting
        boostK = if (s.boosting) min(1f, boostK + dt / BOOST_IN_S) else max(0f, boostK - dt / BOOST_OUT_S)
        var left = dt
        while (left > 0f) {
            val h = min(left, STEP_S)
            dipV += (-DIP_OMEGA * DIP_OMEGA * dip - 2f * DIP_ZETA * DIP_OMEGA * dipV) * h
            dip += dipV * h
            left -= h
        }
        val lim = DROP_MAX_R * wheelRadiusM
        if (dip > lim || dip < -lim) {
            dip = dip.coerceIn(-lim, lim)
            dipV = 0f
        }
        shape(s)
    }

    fun write(f: CarFrame) {
        f.bodyDropM = dropM
        f.bodyPitch = pitch
        f.squash = squash
        f.restExtM = restExtM
        f.boostK = boostK
        f.boostAgeS = boostAgeS
    }

    private fun shape(s: CarState) {
        val rest = s.restCompression.coerceIn(0f, 1f)
        restExtM = travelM - rest * spanM
        val devR = (s.rearCompression - rest) * spanM
        val devF = (s.frontCompression - rest) * spanM
        val extra = gain - 1f
        val down = DROP_MAX_R * wheelRadiusM
        val up = -LIFT_MAX_R * wheelRadiusM
        val extMin = travelM - spanM
        val nearest = travelM - max(s.rearCompression, s.frontCompression) * spanM
        val room = min(down, nearest - extMin - STOP_CLEAR_M).coerceAtLeast(up)
        val d = extra * 0.5f * (devR + devF) + dip
        dropM = if (d.isFinite()) d.coerceIn(up, room) else 0f

        val ca = cos(s.angle)
        val sa = sin(s.angle)
        val rx = ca * (s.rearX - s.x) + sa * (s.rearY - s.y)
        val fx = ca * (s.frontX - s.x) + sa * (s.frontY - s.y)
        val base = (fx - rx).coerceAtLeast(1f)
        val p = extra * (devR - devF) / base
        pitch = if (p.isFinite()) p.coerceIn(-PITCH_MAX, PITCH_MAX) else 0f

        squash = if (landAgeS < SQUASH_S) {
            val e = 1f - landAgeS / SQUASH_S
            1f - SQUASH * landK * e * e
        } else {
            1f
        }
    }
}
