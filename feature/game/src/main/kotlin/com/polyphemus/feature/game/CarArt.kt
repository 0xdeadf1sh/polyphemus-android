package com.polyphemus.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import com.polyphemus.core.model.CarTuning
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val TAU = (2.0 * Math.PI).toFloat()
private const val DEG_PER_RAD = (180.0 / Math.PI).toFloat()

/** Arch radius and the flare's lip either side of it, in wheel radii. */
private const val ARCH_R = 1.06f
private const val FLARE_OUT = 0.15f
private const val FLARE_IN = 0.02f

/** Share of a wheel radius the solved hub x may wander before the shell is refitted to it. */
private const val FIT_EPS = 0.05f

private const val SPOKE_COUNT = 6
private const val LUGS = 18
private const val BOLTS = 12

/** Beam throw in chassis half-lengths and alpha at the lamp, wide and core. */
private const val BEAM_WIDE_LEN = 2.6f
private const val BEAM_CORE_LEN = 1.95f
private const val BEAM_WIDE_A = 0.20f
private const val BEAM_CORE_A = 0.36f

/** A trophy truck in collider-centred metres, y down, nose at +x; hub x comes through [fit]. */
class CarArt(tuning: CarTuning, skin: GameSkin) {
    internal val halfLen = tuning.chassisHalfLen
    internal val halfHeight = tuning.chassisHalfHeight
    internal val wheelRadius = tuning.wheelRadius
    private val r = wheelRadius

    /** The arch is centred where the hub sits on its bump stop, so a tucked tyre fills it. */
    internal val archY = halfHeight - tuning.suspensionBump
    internal val archR = r * ARCH_R
    private val und = halfHeight
    private val deck = archY - archR - r * 0.28f
    private val roof = deck - r * 0.82f
    private val split = und - r * 0.62f
    private val sill = deck - r * 0.10f
    private val head = roof + r * 0.16f

    /** Tints the skin does not carry: lower body, tyre wall, wheel dish, the driver's suit. */
    internal val trim: Color = mix(skin.bodyDeep, skin.carShade, 0.45f)
    internal val sidewall: Color = mix(skin.tyre, skin.rim, 0.25f)
    internal val dish: Color = mix(skin.rim, skin.carShade, 0.55f)
    internal val suit: Color = mix(skin.accent, skin.carShade, 0.25f)

    /** Rebuilt in place by [fit]: everything whose x hangs off the solved hub positions. */
    internal val shell = Path()
    internal val trimPath = Path()
    internal val stripe = Path()
    internal val seams = Path()
    internal val window = Path()
    internal val glint = Path()
    internal val torso = Path()
    internal val tubes = Path()
    internal val rimLight = Path()
    internal val pipe = Path()
    internal val tip = Path()

    /** Built once, about the hub (x = 0): the well, its flare, and the wheel's rotating parts. */
    internal val well = Path()
    internal val flare = Path()
    internal val flareShine = Path()
    internal val tread = Path()
    internal val bolts = Path()
    internal val spokes = Path()

    /** Unit teardrop along +x, scaled per frame; beams are authored about the lamp. */
    internal val flame = Path()
    internal val beamWide = Path()
    internal val beamCore = Path()

    /** Scratch for the spring, rewound every frame. */
    internal val coil = Path()

    internal val shellBrush: Brush = Brush.verticalGradient(
        0f to skin.bodyLight, 0.40f to skin.body, 1f to skin.bodyDeep,
        startY = roof, endY = und,
    )
    internal val trimBrush: Brush = Brush.verticalGradient(
        0f to trim, 1f to mix(trim, skin.carShade, 0.55f),
        startY = split, endY = und,
    )
    internal val wellBrush: Brush = Brush.radialGradient(
        0f to skin.cabin, 0.55f to skin.cabin, 1f to mix(skin.cabin, skin.carShade, 0.6f),
        center = Offset(0f, archY), radius = archR,
    )
    internal val beamWideBrush: Brush = Brush.horizontalGradient(
        0f to skin.lamp.copy(alpha = BEAM_WIDE_A), 1f to skin.lamp.copy(alpha = 0f),
        startX = 0f, endX = halfLen * BEAM_WIDE_LEN,
    )
    internal val beamCoreBrush: Brush = Brush.horizontalGradient(
        0f to skin.lamp.copy(alpha = BEAM_CORE_A), 1f to skin.lamp.copy(alpha = 0f),
        startX = 0f, endX = halfLen * BEAM_CORE_LEN,
    )
    internal val flameOuter: Brush = fading(skin.nitro)
    internal val flameMid: Brush = fading(skin.flame)
    internal val flameCore: Brush = fading(skin.flameCore)
    internal val flameGlow: Brush = halo(skin.flame)
    internal val lampGlow: Brush = halo(skin.lamp)
    internal val tailGlow: Brush = halo(skin.nitro)

    /** Hoisted: a `Stroke(...)` in the draw is an allocation at 60 Hz. Widths in metres. */
    internal val lineStroke = Stroke(width = r * 0.045f, join = StrokeJoin.Round)
    internal val seamStroke = Stroke(width = r * 0.035f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    internal val tubeStroke = Stroke(width = r * 0.085f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    internal val shineStroke = Stroke(width = r * 0.05f, cap = StrokeCap.Round)
    internal val pipeStroke = Stroke(width = r * 0.11f)
    internal val ringStroke = Stroke(width = r * 0.07f)
    internal val coilStroke = Stroke(width = r * 0.05f, cap = StrokeCap.Round, join = StrokeJoin.Round)
    internal val wallStroke = Stroke(width = r * 0.06f)
    internal val treadStroke: Stroke
    internal val boltStroke: Stroke

    /** Fitted hub x, rear and front; meaningless until [fitted]. */
    private var xr = 0f
    private var xf = 0f
    internal var fitted = false
        private set

    /** Exhaust mouth and unit flow direction, car-local; the mouth's x moves with the fit. */
    internal var exhaustX = 0f
        private set
    internal val exhaustY = und - r * 0.30f
    internal val exhaustDirX: Float
    internal val exhaustDirY: Float
    internal val exhaustDeg: Float

    /** Lamps, light bar, spare, driver and crease: x set by the fit, the rest fixed. */
    internal var lampX = 0f
        private set
    internal var lampY = 0f
        private set
    internal var headX = 0f
        private set
    internal val headY = deck + r * 0.68f
    internal val headW = r * 0.42f
    internal val headH = r * 0.30f
    internal var tailX = 0f
        private set
    internal val tailY = deck + r * 0.64f
    internal val tailW = r * 0.24f
    internal val tailH = r * 0.38f
    internal var barX = 0f
        private set
    internal val barY = roof - r * 0.15f
    internal val barW = r * 0.60f
    internal val barH = r * 0.17f
    internal var spareX = 0f
        private set
    internal val spareY = deck + r * 0.30f
    internal val spareR = r * 0.80f
    internal var helmetX = 0f
        private set
    internal val helmetY = head + r * 0.30f
    internal val helmetR = r * 0.19f
    internal var creaseX = 0f
        private set
    internal var creaseW = 0f
        private set
    internal val creaseY = deck + r * 0.50f
    internal val creaseLitH = r * 0.07f
    internal val creaseShadeH = r * 0.09f
    internal val sillY = sill

    /** Coilover top mount and arm pivot: metres inboard of the hub, and car-local y. */
    internal val coilInM = r * 0.25f
    internal val coilY = archY - archR * 0.72f
    internal val coilHalfW = r * 0.13f
    internal val armInM = r * 1.9f
    internal val armY = und - r * 0.15f

    /** Scratch written by [aimExhaust]: the mouth and flow direction in world metres, y up. */
    internal var mouthX = 0f
        private set
    internal var mouthY = 0f
        private set
    internal var ejectX = 0f
        private set
    internal var ejectY = 0f
        private set

    init {
        // Angled down as well as back, so a nose-up climb blows the plume downward.
        val pdx = -r * 1.0f
        val pdy = r * 0.2f
        val plen = hypot(pdx, pdy).coerceAtLeast(1e-4f)
        exhaustDirX = pdx / plen
        exhaustDirY = pdy / plen
        exhaustDeg = atan2(pdy, pdx) * DEG_PER_RAD

        val treadR = r * 0.95f
        val lug = TAU * treadR / LUGS
        treadStroke = Stroke(
            width = r * 0.10f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(lug * 0.58f, lug * 0.42f)),
        )
        tread.addOval(Rect(Offset.Zero, treadR))
        val boltR = r * 0.575f
        val bolt = TAU * boltR / BOLTS
        boltStroke = Stroke(
            width = r * 0.06f,
            cap = StrokeCap.Round,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(bolt * 0.01f, bolt * 0.99f)),
        )
        bolts.addOval(Rect(Offset.Zero, boltR))
        for (k in 0 until SPOKE_COUNT) {
            val t = k * TAU / SPOKE_COUNT
            val c = cos(t)
            val s = sin(t)
            val r0 = r * 0.10f
            val r1 = r * 0.53f
            val w0 = r * 0.085f
            val w1 = r * 0.045f
            spokes.moveTo(c * r0 + s * w0, s * r0 - c * w0)
            spokes.lineTo(c * r1 + s * w1, s * r1 - c * w1)
            spokes.lineTo(c * r1 - s * w1, s * r1 + c * w1)
            spokes.lineTo(c * r0 - s * w0, s * r0 + c * w0)
            spokes.close()
        }

        // Each arc ends on the underside line, so nothing of the arch hangs below the belly.
        val bump = tuning.suspensionBump
        val outR = archR + r * FLARE_OUT
        val inR = archR - r * FLARE_IN
        val th = chordDeg(bump, archR)
        well.arcTo(Rect(Offset(0f, archY), archR), 180f - th, 180f + 2f * th, true)
        well.close()
        val thOut = chordDeg(bump, outR)
        val thIn = chordDeg(bump, inR)
        flare.arcTo(Rect(Offset(0f, archY), outR), 180f - thOut, 180f + 2f * thOut, true)
        flare.arcTo(Rect(Offset(0f, archY), inR), 360f + thIn, -(180f + 2f * thIn), false)
        flare.close()
        flareShine.arcTo(Rect(Offset(0f, archY), archR + r * 0.09f), 205f, 70f, true)

        flame.moveTo(0f, -0.7f)
        flame.cubicTo(0.18f, -1.25f, 0.55f, -0.55f, 1f, 0f)
        flame.cubicTo(0.55f, 0.55f, 0.18f, 1.25f, 0f, 0.7f)
        flame.close()

        val wide = halfLen * BEAM_WIDE_LEN
        beamWide.moveTo(0f, -r * 0.16f)
        beamWide.lineTo(wide, -r * 1.85f)
        beamWide.lineTo(wide, r * 2.05f)
        beamWide.lineTo(0f, r * 0.20f)
        beamWide.close()
        val core = halfLen * BEAM_CORE_LEN
        beamCore.moveTo(0f, -r * 0.09f)
        beamCore.lineTo(core, -r * 0.78f)
        beamCore.lineTo(core, r * 0.92f)
        beamCore.lineTo(0f, r * 0.13f)
        beamCore.close()
    }

    /** Collider centre to rest axle line, car-local y-down metres. */
    internal fun axleOffM(f: CarFrame): Float = halfHeight + f.restExtM

    /** Fits the shell to the solved hubs; false while there is nothing to draw yet. */
    internal fun fit(rearLx: Float, frontLx: Float, running: Boolean): Boolean {
        if (!rearLx.isFinite() || !frontLx.isFinite() || frontLx - rearLx < 2f * archR) return fitted
        // A wreck may throw a hub anywhere; the shell keeps the shape it was driven in.
        if (fitted && !running) return true
        if (fitted && abs(rearLx - xr) < FIT_EPS * r && abs(frontLx - xf) < FIT_EPS * r) return true
        xr = rearLx
        xf = frontLx
        build()
        fitted = true
        return true
    }

    /** Car-local (y down) into world (y up), with the body's drawn drop, pitch and squash. */
    internal fun aimExhaust(f: CarFrame) {
        val ang = f.angle + f.bodyPitch
        val ca = cos(ang)
        val sa = sin(ang)
        val off = axleOffM(f)
        val ey = -(off + (exhaustY - off) * f.squash + f.bodyDropM)
        mouthX = f.x + ca * exhaustX - sa * ey
        mouthY = f.y + sa * exhaustX + ca * ey
        val dy = -exhaustDirY
        ejectX = ca * exhaustDirX - sa * dy
        ejectY = sa * exhaustDirX + ca * dy
    }

    private fun build() {
        val wb = xf - xr
        val a = archR
        val rearEnd = xr - a - r * 0.34f
        val frontEnd = xf + a + r * 0.22f
        val cabRear = xr + wb * 0.30f
        val roofRear = cabRear + r * 0.14f
        val roofFront = xr + wb * 0.50f
        val wsBase = xr + wb * 0.61f
        val cowlY = deck - r * 0.06f

        // Clockwise from the rear arch: belly, nose, hood, screen, roof, bed, tail.
        shell.rewind()
        shell.moveTo(xr - a, und)
        shell.lineTo(xf + a, und)
        shell.quadraticTo(frontEnd - r * 0.05f, und, frontEnd, split)
        shell.lineTo(frontEnd - r * 0.06f, deck + r * 0.62f)
        shell.quadraticTo(frontEnd - r * 0.10f, deck + r * 0.20f, frontEnd - r * 0.75f, deck + r * 0.12f)
        shell.lineTo(wsBase + r * 0.5f, deck - r * 0.02f)
        shell.lineTo(wsBase, cowlY)
        shell.lineTo(wsBase + (roofFront - wsBase) * 0.9f, cowlY + (roof - cowlY) * 0.9f)
        shell.quadraticTo(roofFront, roof, roofFront - r * 0.30f, roof)
        shell.lineTo(roofRear + r * 0.25f, roof + r * 0.03f)
        shell.quadraticTo(roofRear, roof + r * 0.05f, roofRear - r * 0.03f, roof + r * 0.30f)
        shell.lineTo(cabRear, deck - r * 0.04f)
        shell.lineTo(rearEnd + r * 0.5f, deck + r * 0.06f)
        shell.quadraticTo(rearEnd, deck + r * 0.08f, rearEnd, deck + r * 0.55f)
        shell.lineTo(rearEnd + r * 0.04f, split)
        shell.quadraticTo(rearEnd + r * 0.08f, und, xr - a, und)
        shell.close()

        // Rocker between the hubs, its ends buried by the wells, and a skid at each corner.
        trimPath.rewind()
        trimPath.moveTo(xr, split)
        trimPath.lineTo(xf, split)
        trimPath.lineTo(xf, und)
        trimPath.lineTo(xr, und)
        trimPath.close()
        trimPath.moveTo(xf + a, und)
        trimPath.quadraticTo(frontEnd - r * 0.05f, und, frontEnd, split)
        trimPath.lineTo(xf + a, split)
        trimPath.close()
        trimPath.moveTo(rearEnd + r * 0.04f, split)
        trimPath.quadraticTo(rearEnd + r * 0.08f, und, xr - a, und)
        trimPath.lineTo(xr - a, split)
        trimPath.close()

        creaseX = rearEnd + r * 0.15f
        creaseW = frontEnd - r * 0.45f - creaseX

        val stripeTop = creaseY + r * 0.20f
        stripe.rewind()
        stripe.moveTo(xr + wb * 0.360f, split)
        stripe.lineTo(xr + wb * 0.440f, split)
        stripe.lineTo(xr + wb * 0.500f, stripeTop)
        stripe.lineTo(xr + wb * 0.420f, stripeTop)
        stripe.close()
        stripe.moveTo(xr + wb * 0.455f, split)
        stripe.lineTo(xr + wb * 0.475f, split)
        stripe.lineTo(xr + wb * 0.535f, stripeTop)
        stripe.lineTo(xr + wb * 0.515f, stripeTop)
        stripe.close()

        // Door edges, hood cut, bed seam, door handle.
        seams.rewind()
        seams.moveTo(cabRear + r * 0.10f, deck)
        seams.lineTo(cabRear + r * 0.10f, split)
        seams.moveTo(wsBase, deck - r * 0.02f)
        seams.lineTo(wsBase + r * 0.12f, split)
        seams.moveTo(wsBase + r * 0.62f, deck)
        seams.lineTo(wsBase + r * 0.66f, creaseY)
        seams.moveTo(cabRear - r * 0.30f, deck + r * 0.02f)
        seams.lineTo(cabRear - r * 0.30f, creaseY)
        seams.moveTo(cabRear + r * 0.32f, creaseY + r * 0.38f)
        seams.lineTo(cabRear + r * 0.70f, creaseY + r * 0.38f)

        window.rewind()
        window.moveTo(cabRear + r * 0.24f, sill)
        window.lineTo(roofRear + r * 0.14f, head)
        window.lineTo(roofFront - r * 0.04f, head)
        window.lineTo(wsBase - r * 0.24f, sill)
        window.close()

        glint.rewind()
        glint.moveTo(cabRear + r * 0.50f, head)
        glint.lineTo(cabRear + r * 0.74f, head)
        glint.lineTo(cabRear + r * 0.62f, sill)
        glint.lineTo(cabRear + r * 0.38f, sill)
        glint.close()

        helmetX = cabRear + (roofFront - cabRear) * 0.62f
        val hx = helmetX
        val hy = helmetY
        torso.rewind()
        torso.moveTo(hx - r * 0.34f, sill)
        torso.quadraticTo(hx - r * 0.30f, hy + r * 0.10f, hx - r * 0.05f, hy + r * 0.12f)
        torso.lineTo(hx + r * 0.12f, hy + r * 0.14f)
        torso.quadraticTo(hx + r * 0.30f, hy + r * 0.16f, hx + r * 0.34f, sill)
        torso.close()

        // Drawn under the shell, so each tube shows only where it leaves the bodywork.
        val barTopX = roofRear + r * 0.05f
        val barTopY = roof + r * 0.14f
        val barEndX = rearEnd + r * 0.70f
        val barEndY = deck + r * 0.12f
        tubes.rewind()
        tubes.moveTo(barTopX, barTopY)
        tubes.lineTo(barEndX, barEndY)
        tubes.moveTo(0.5f * (barTopX + barEndX), 0.5f * (barTopY + barEndY))
        tubes.lineTo(0.5f * (barTopX + barEndX), barEndY)
        tubes.moveTo(frontEnd - r * 0.15f, und - r * 0.12f)
        tubes.lineTo(frontEnd + r * 0.30f, und - r * 0.42f)
        tubes.lineTo(frontEnd + r * 0.30f, split - r * 0.08f)
        tubes.lineTo(frontEnd - r * 0.02f, split - r * 0.14f)
        tubes.moveTo(rearEnd + r * 0.20f, und - r * 0.15f)
        tubes.lineTo(rearEnd - r * 0.24f, und - r * 0.45f)
        tubes.lineTo(rearEnd - r * 0.24f, split - r * 0.08f)
        tubes.lineTo(rearEnd + r * 0.04f, split - r * 0.14f)

        // Inset from the edge, so the outline does not bury it.
        val e = r * 0.06f
        rimLight.rewind()
        rimLight.moveTo(roofRear + r * 0.30f, roof + r * 0.04f + e)
        rimLight.lineTo(roofFront - r * 0.30f, roof + e)
        rimLight.moveTo(wsBase + r * 0.60f, deck - r * 0.02f + e)
        rimLight.lineTo(frontEnd - r * 0.85f, deck + r * 0.11f + e)
        rimLight.moveTo(rearEnd + r * 0.60f, deck + r * 0.06f + e)
        rimLight.lineTo(cabRear - r * 0.15f, deck - r * 0.03f + e)

        // Mouth and direction share the pipe's own two points, so they never disagree.
        exhaustX = rearEnd - r * 0.30f
        val rootX = exhaustX - exhaustDirX * r
        val rootY = exhaustY - exhaustDirY * r
        pipe.rewind()
        pipe.moveTo(rootX, rootY)
        pipe.lineTo(exhaustX, exhaustY)
        tip.rewind()
        tip.moveTo(exhaustX + (rootX - exhaustX) * 0.3f, exhaustY + (rootY - exhaustY) * 0.3f)
        tip.lineTo(exhaustX, exhaustY)

        headX = frontEnd - r * 0.50f
        lampX = headX + headW
        lampY = headY + 0.5f * headH
        tailX = rearEnd + r * 0.03f
        barX = roofFront - r * 0.95f
        spareX = cabRear - r * 0.95f
    }

    /** A colour held to 55% of the unit length, then faded out to the tip. */
    private fun fading(c: Color): Brush = Brush.horizontalGradient(
        0f to c, 0.55f to c, 1f to c.copy(alpha = 0f),
        startX = 0f, endX = 1f,
    )

    /** A unit-radius soft disc, scaled where it is drawn. */
    private fun halo(c: Color): Brush = Brush.radialGradient(
        0f to c, 1f to c.copy(alpha = 0f),
        center = Offset.Zero, radius = 1f,
    )

    /** Degrees below the horizontal at which a circle of [radius] meets a chord [drop] under it. */
    private fun chordDeg(drop: Float, radius: Float): Float =
        asin((drop / radius).coerceIn(-1f, 1f)) * DEG_PER_RAD
}
