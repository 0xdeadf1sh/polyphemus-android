package com.polyphemus.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import com.polyphemus.core.model.CarTuning
import com.polyphemus.ui.game.GameTrack
import com.polyphemus.ui.game.PropSet
import com.polyphemus.ui.game.WorldMap
import com.polyphemus.ui.game.WorldPaint
import com.polyphemus.ui.game.appendGroundLine
import com.polyphemus.ui.game.drawWorldPaint
import com.polyphemus.ui.graph.ChalkPens
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/** Built once per tuning, car-local metres, y already flipped; no geometry recomputed per frame. */
class CarArt(tuning: CarTuning) {
    internal val halfLen = tuning.chassisHalfLen
    internal val halfHeight = tuning.chassisHalfHeight
    internal val wheelRadius = tuning.wheelRadius

    /** Paths are authored about the rest axle line; [axleOffM] places it under the collider. */
    private val axleY = 0f
    private val undY = axleY - wheelRadius * 0.46f
    private val deckY = axleY - wheelRadius * 1.92f
    private val noseY = axleY - wheelRadius * 0.86f
    private val cageY = axleY - wheelRadius * 2.85f
    private val wingY = axleY - wheelRadius * 2.52f

    /** Three fills, not one shell: wheels fixed at ±0.90 half-length, car ~28m long. */
    internal val tub = Path()
    internal val nose = Path()
    internal val bay = Path()

    /** A recess, not a hole: a true cut-out would show TERRAIN through the car. Left empty. */
    internal val cockpit = Path()

    /** One stroke, because they are all the same tube. */
    internal val frame = Path()

    internal val wing = Path()
    internal val wingStruts = Path()

    internal val cage = Path()
    internal val windscreen = Path()
    internal val exhaust = Path()

    /** Wide soft wedge, narrow bright core; car-local so the beam sweeps with the chassis. */
    internal val beamWide = Path()
    internal val beamCore = Path()

    /** Car-local (y-down); mouth/direction share the pipe's own two draw points, never disagree. */
    private val pipeRootX = -halfLen * 0.90f
    private val pipeRootY = axleY - wheelRadius * 0.46f - wheelRadius * 0.40f
    internal val exhaustX = -halfLen * 1.16f
    internal val exhaustY = axleY - wheelRadius * 0.46f - wheelRadius * 0.16f
    internal val exhaustDirX: Float
    internal val exhaustDirY: Float

    /** Coilover top mount: inboard of the hub and above the collider underside (m). */
    internal val coilInM = halfLen * 0.11f
    internal val coilUpM = halfHeight + 0.4f
    internal val coilHalfW = wheelRadius * 0.13f

    /** Wheel well: a half disc on the art's underside line, and its lip. */
    internal val wellY = undY
    internal val wellR = wheelRadius * 0.98f
    internal val wellStroke = Stroke(width = WELL_LIP_M)

    internal val lampX = halfLen * 0.95f
    internal val lampY = noseY + wheelRadius * 0.06f
    internal val lampR = wheelRadius * 0.13f

    /** Hoisted: a `Stroke(...)` in the draw is an allocation at 60 Hz. */
    internal val railStroke = Stroke(width = RAIL_M, cap = StrokeCap.Round)
    internal val strutStroke = Stroke(width = STRUT_M, cap = StrokeCap.Round)
    internal val exhaustStroke = Stroke(width = EXHAUST_M, cap = StrokeCap.Round)
    internal val cageStroke = Stroke(width = CAGE_M, cap = StrokeCap.Round)

    init {
        val l = halfLen
        val r = wheelRadius
        // Angled down as well as back, so a nose-up climb blows the smoke downward.
        val pdx = exhaustX - pipeRootX
        val pdy = exhaustY - pipeRootY
        val plen = kotlin.math.hypot(pdx, pdy).coerceAtLeast(1e-4f)
        exhaustDirX = pdx / plen
        exhaustDirY = pdy / plen
        // Layout above is already canvas (y-down) sense, which the per-frame transform expects.
        val tubR = -l * 0.46f
        val tubF = l * 0.34f

        tub.moveTo(tubR, undY)
        tub.lineTo(tubF, undY)
        tub.lineTo(tubF + l * 0.06f, deckY + r * 0.30f)
        tub.lineTo(l * 0.02f, deckY + r * 0.06f)
        tub.lineTo(-l * 0.34f, deckY)
        tub.lineTo(tubR - l * 0.04f, deckY + r * 0.26f)
        tub.close()

        nose.moveTo(tubF, undY - r * 0.06f)
        nose.lineTo(l * 0.86f, undY - r * 0.16f)
        nose.lineTo(l * 1.05f, undY - r * 0.38f)
        nose.lineTo(l * 1.02f, noseY - r * 0.02f)
        nose.lineTo(l * 0.62f, noseY - r * 0.10f)
        nose.lineTo(tubF + l * 0.04f, deckY + r * 0.44f)
        nose.close()

        bay.moveTo(tubR, deckY + r * 0.24f)
        bay.lineTo(-l * 0.52f, deckY - r * 0.04f)
        bay.lineTo(-l * 0.98f, deckY + r * 0.30f)
        bay.lineTo(-l * 1.02f, undY - r * 0.24f)
        bay.lineTo(tubR, undY - r * 0.10f)
        bay.close()

        cockpit.moveTo(-l * 0.40f, deckY + r * 0.10f)
        cockpit.lineTo(-l * 0.02f, deckY + r * 0.22f)
        cockpit.lineTo(-l * 0.04f, deckY + r * 0.78f)
        cockpit.lineTo(-l * 0.42f, deckY + r * 0.66f)
        cockpit.close()

        frame.moveTo(-l * 1.02f, undY - r * 0.04f)
        frame.lineTo(l * 1.02f, undY - r * 0.30f)
        frame.moveTo(-l * 0.96f, deckY + r * 0.34f)
        frame.lineTo(-l * 0.50f, deckY + r * 0.06f)
        frame.moveTo(-l * 0.86f, undY - r * 0.14f)
        frame.lineTo(-l * 0.62f, deckY + r * 0.18f)
        frame.moveTo(-l * 1.00f, undY - r * 0.16f)
        frame.lineTo(-l * 0.90f, deckY + r * 0.36f)
        frame.moveTo(l * 0.52f, undY - r * 0.22f)
        frame.lineTo(l * 0.72f, noseY - r * 0.06f)
        frame.moveTo(l * 0.98f, undY - r * 0.34f)
        frame.lineTo(l * 1.14f, undY - r * 0.46f)
        frame.lineTo(l * 1.16f, noseY + r * 0.16f)
        frame.lineTo(l * 1.02f, noseY)

        wing.moveTo(-l * 1.20f, wingY + r * 0.10f)
        wing.lineTo(-l * 0.76f, wingY - r * 0.06f)
        wing.lineTo(-l * 0.76f, wingY + r * 0.14f)
        wing.lineTo(-l * 1.20f, wingY + r * 0.30f)
        wing.close()
        // Runs past the deck line, buried by the bay; stopping at the outline leaves a hairline.
        wingStruts.moveTo(-l * 1.12f, wingY + r * 0.20f)
        wingStruts.lineTo(-l * 1.01f, deckY + r * 0.44f)
        wingStruts.moveTo(-l * 0.82f, wingY + r * 0.06f)
        wingStruts.lineTo(-l * 0.76f, deckY + r * 0.22f)

        // One stroke with round caps; subpaths only where a real cage would be welded.
        cage.moveTo(-l * 0.80f, deckY + r * 0.42f)
        cage.lineTo(-l * 0.60f, cageY)
        cage.lineTo(l * 0.06f, cageY + r * 0.10f)
        cage.lineTo(l * 0.40f, deckY + r * 0.36f)
        cage.moveTo(-l * 0.54f, cageY + r * 0.62f)
        cage.lineTo(l * 0.00f, cageY + r * 0.68f)
        cage.moveTo(-l * 0.60f, cageY)
        cage.lineTo(-l * 0.94f, deckY + r * 0.34f)

        // A narrow band on the A-pillar, a screen edge-on; drawn wide it reads as a second wing.
        windscreen.moveTo(l * 0.05f, cageY + r * 0.14f)
        windscreen.lineTo(l * 0.38f, deckY + r * 0.34f)
        windscreen.lineTo(l * 0.27f, deckY + r * 0.32f)
        windscreen.lineTo(-l * 0.04f, cageY + r * 0.20f)
        windscreen.close()

        exhaust.moveTo(pipeRootX, pipeRootY)
        exhaust.lineTo(exhaustX, exhaustY)

        // Throw in car half-lengths; long, so at settled zoom the panel shows ~3 car lengths.
        beamWide.moveTo(lampX, lampY - r * 0.16f)
        beamWide.lineTo(lampX + l * 2.60f, lampY - r * 1.85f)
        beamWide.lineTo(lampX + l * 2.60f, lampY + r * 2.05f)
        beamWide.lineTo(lampX, lampY + r * 0.20f)
        beamWide.close()

        beamCore.moveTo(lampX, lampY - r * 0.09f)
        beamCore.lineTo(lampX + l * 1.95f, lampY - r * 0.78f)
        beamCore.lineTo(lampX + l * 1.95f, lampY + r * 0.92f)
        beamCore.lineTo(lampX, lampY + r * 0.13f)
        beamCore.close()
    }

    /** Collider centre to rest axle line, car-local y-down metres. */
    internal fun axleOffM(f: CarFrame): Float = halfHeight + f.restExtM
}

private const val TAU = (2.0 * Math.PI).toFloat()
private const val DEG_PER_RAD = (180.0 / Math.PI).toFloat()
private const val SPOKES = 3

/** Stroke widths in CAR-LOCAL METRES; the same `scale` that sizes the body sizes these. */
private const val CAGE_M = 0.14f
private const val SUSPENSION_M = 0.12f
private const val STRUT_M = 0.08f
private const val RAIL_M = 0.22f
private const val EXHAUST_M = 0.16f
private const val COIL_M = 0.16f
private const val WELL_LIP_M = 0.24f

/** Coil turns per spring; a fixed count, so compression shows as the coils bunching. */
private const val COILS = 7

/** Wheel spin (rad/s) where the spokes start to blur, and where they are fully blurred. */
private const val BLUR_FROM = 12f
private const val BLUR_FULL = 28f

/** Tyre flattening at the bump stop, as a share of its radius. */
private const val TYRE_SQUASH = 0.06f

/** Constant, both layers: deliberately not a function of throttle. */
private const val BEAM_WIDE_A = 0.10f
private const val BEAM_CORE_A = 0.20f

/** Puffs alive at once, and how long one lives. */
private const val PUFFS = 14
private const val PUFF_LIFE_S = 0.6f

/** Puff radius new/spent, eject/rise speed; PUFF_TRAIL under 1 or full trail hides other terms. */
private const val PUFF_R0_M = 0.7f
private const val PUFF_R1_M = 3.4f
private const val PUFF_EJECT_MS = 24f
private const val PUFF_RISE_MS = 1.0f
private const val PUFF_TRAIL = 0.35f
private const val PUFF_MAX_A = 0.30f

/** Matches GlucoseGraph's, so the curve is identical in either mode. */
private const val TRACE_W = 2.2f
private val TRACE_STROKE = Stroke(width = TRACE_W, cap = StrokeCap.Round)

/** Drawn before the car. Stateless: puff i's age is i intervals ago, nothing stored. */
internal fun DrawScope.drawSmoke(
    art: CarArt,
    f: CarFrame,
    skin: GameSkin,
    camLeft: Float,
    floorPx: Float,
    world: Float,
    worldY: Float,
) {
    val load = f.throttleApplied.coerceIn(0f, 1f)
    if (f.run != 0 || load <= 0.02f) return
    // Car-local (y-down) into world (y-up): negate y, then rotate; applies to mouth and pipe dir.
    val ca = cos(f.angle + f.bodyPitch)
    val sa = sin(f.angle + f.bodyPitch)
    val ex = art.exhaustX
    val ey = -(art.axleOffM(f) + art.exhaustY * f.squash + f.bodyDropM)
    val mouthX = f.x + ca * ex - sa * ey
    val mouthY = f.y + sa * ex + ca * ey
    val dx = art.exhaustDirX
    val dy = -art.exhaustDirY
    val ejectX = ca * dx - sa * dy
    val ejectY = sa * dx + ca * dy
    val eject = PUFF_EJECT_MS * (0.4f + 0.6f * load)
    for (i in 0 until PUFFS) {
        // Puffs march outward as the phase advances, and recycle at the end.
        val u = ((f.exhaustPhase - floor(f.exhaustPhase)) + i) / PUFFS
        val age = u * PUFF_LIFE_S
        // Three terms: car motion since the puff left, throw along the pipe, and buoyancy.
        val px = mouthX - f.speedMs * PUFF_TRAIL * age + ejectX * eject * age
        val py = mouthY + ejectY * eject * age + PUFF_RISE_MS * age
        val rM = PUFF_R0_M + (PUFF_R1_M - PUFF_R0_M) * u
        // Fades faster than it grows, so the plume tapers.
        val fade = (1f - u) * (1f - u)
        val alpha = PUFF_MAX_A * fade * (0.35f + 0.65f * load)
        if (alpha <= 0.004f) continue
        val cx = (px - camLeft) * world
        val cy = floorPx - py * worldY
        val rx = rM * world
        val ry = rM * worldY
        drawOval(
            skin.smoke.copy(alpha = alpha),
            topLeft = Offset(cx - rx, cy - ry),
            size = androidx.compose.ui.geometry.Size(2f * rx, 2f * ry),
        )
    }
}

/** True scale: ground's own scale, legible because GameZoom drives it to the car's own scale. */
fun DrawScope.drawCar(
    art: CarArt,
    f: CarFrame,
    skin: GameSkin,
    camLeft: Float,
    floorPx: Float,
    world: Float,
    /** Vertical pixels/world metre, distinct from world: value maps height independent of time. */
    worldY: Float = world,
) {
    // Wheels from their solved poses; the body from its solved pose plus CarJuice's motion.
    val bodySx = (f.x - camLeft) * world
    val bodySy = floorPx - f.y * worldY
    val rearSx = (f.rearX - camLeft) * world
    val rearSy = floorPx - f.rearY * worldY
    val frontSx = (f.frontX - camLeft) * world
    val frontSy = floorPx - f.frontY * worldY

    // Hub x along the chassis: the pin-slot joint holds it fixed, so it is the mount's x too.
    val ca0 = cos(f.angle)
    val sa0 = sin(f.angle)
    val rearLx = ca0 * (f.rearX - f.x) + sa0 * (f.rearY - f.y)
    val frontLx = ca0 * (f.frontX - f.x) + sa0 * (f.frontY - f.y)
    val axleOff = art.axleOffM(f)
    val bodyAngle = f.angle + f.bodyPitch

    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(bodySx, bodySy)
    canvas.scale(world, worldY)
    // World angles are counter-clockwise-positive; screen rotation is clockwise-positive.
    canvas.rotate(-bodyAngle * DEG_PER_RAD)
    canvas.translate(0f, f.bodyDropM + axleOff)
    // The art's origin is the rest axle line, so the squash pivots there.
    canvas.scale(1f, f.squash)
    // Back to front so each layer buries the last; beam first so nose draws over its root.
    val beam = BEAM_DAY + (1f - BEAM_DAY) * skin.night01
    drawPath(art.beamWide, skin.lamp.copy(alpha = BEAM_WIDE_A * beam), style = Fill)
    drawPath(art.beamCore, skin.lamp.copy(alpha = BEAM_CORE_A * beam), style = Fill)
    drawPath(art.frame, skin.hub, style = art.railStroke)
    drawPath(art.wingStruts, skin.hub, style = art.strutStroke)
    drawPath(art.wing, skin.accent, style = Fill)
    drawPath(art.exhaust, skin.hub, style = art.exhaustStroke)
    drawPath(art.bay, skin.bodyDeep, style = Fill)
    drawPath(art.nose, skin.body, style = Fill)
    drawPath(art.tub, skin.body, style = Fill)
    drawPath(art.cockpit, skin.bodyDeep, style = Fill)
    drawPath(art.cage, skin.bodyDeep, style = art.cageStroke)
    drawPath(art.windscreen, skin.glass, style = Fill)
    drawCircle(skin.lamp, art.lampR, Offset(art.lampX, art.lampY))
    // Wells the tyres tuck into: past the underside on the bump, never through bare paint.
    drawWell(art, rearLx, skin)
    drawWell(art, frontLx, skin)
    canvas.restore()

    // After restore: wheels are already in screen space, must not inherit the tub's transform.
    drawWheel(
        art, rearSx, rearSy, f.rearAngle, f.rearOmega, f.rearContact, f.rearComp, f.restComp,
        skin, world, worldY,
    )
    drawWheel(
        art, frontSx, frontSy, f.frontAngle, f.frontOmega, f.frontContact, f.frontComp, f.restComp,
        skin, world, worldY,
    )

    // Coilovers over the wheels, from the drawn body to the solved hub: their length is the travel.
    val ca = cos(bodyAngle)
    val sa = sin(bodyAngle)
    for (wheel in 0..1) {
        val lx = if (wheel == 0) rearLx else frontLx
        val hubSx = if (wheel == 0) rearSx else frontSx
        val hubSy = if (wheel == 0) rearSy else frontSy
        val mx = lx - (if (lx < 0f) -1f else 1f) * art.coilInM
        // Car-local y-down from the collider centre, squashed about the axle line like the art.
        val my = axleOff + (art.halfHeight - art.coilUpM - axleOff) * f.squash + f.bodyDropM
        val sx = bodySx + (ca * mx + sa * my) * world
        val sy = bodySy - (sa * mx - ca * my) * worldY
        drawCoilover(art, sx, sy, hubSx, hubSy, skin, world, worldY)
    }
}

/** The beam's strength by day, as a share of its strength at night. */
private const val BEAM_DAY = 0.35f

/** In the body's transform: a dark half disc over the hub's x, on the art's underside line. */
private fun DrawScope.drawWell(art: CarArt, lx: Float, skin: GameSkin) {
    val r = art.wellR
    val topLeft = Offset(lx - r, art.wellY - r)
    val size = androidx.compose.ui.geometry.Size(2f * r, 2f * r)
    drawArc(skin.tyre, 180f, 180f, useCenter = true, topLeft = topLeft, size = size, alpha = 0.55f)
    drawArc(
        skin.bodyDeep, 180f, 180f, useCenter = false, topLeft = topLeft, size = size,
        style = art.wellStroke,
    )
}

/** Damper shaft plus a fixed count of coil turns, so a short leg shows them bunched. */
private fun DrawScope.drawCoilover(
    art: CarArt,
    mx: Float,
    my: Float,
    hx: Float,
    hy: Float,
    skin: GameSkin,
    world: Float,
    worldY: Float,
) {
    val dx = hx - mx
    val dy = hy - my
    val len = kotlin.math.hypot(dx, dy)
    if (!(len > 1f)) return
    val shaftW = SUSPENSION_M * worldY
    drawLine(skin.hub, Offset(mx, my), Offset(hx, hy), strokeWidth = shaftW, cap = StrokeCap.Round)
    val w = art.coilHalfW * world
    val px = -dy / len * w
    val py = dx / len * w
    val n = 2 * COILS
    var ax = mx
    var ay = my
    for (i in 1..n) {
        val t = i.toFloat() / n
        val side = if (i == n) 0f else if (i % 2 == 0) -1f else 1f
        val bx = mx + dx * t + px * side
        val by = my + dy * t + py * side
        drawLine(
            skin.accent, Offset(ax, ay), Offset(bx, by),
            strokeWidth = COIL_M * worldY, cap = StrokeCap.Round,
        )
        ax = bx
        ay = by
    }
}

private fun DrawScope.drawWheel(
    art: CarArt,
    cx: Float,
    cy: Float,
    angle: Float,
    omega: Float,
    contact: Boolean,
    comp: Float,
    restComp: Float,
    skin: GameSkin,
    world: Float,
    worldY: Float,
) {
    // Ellipse, not circle: tyre's bottom is checked against the curve, needs the vertical scale.
    val rx = art.wheelRadius * world
    val ry = art.wheelRadius * worldY
    fun oval(color: androidx.compose.ui.graphics.Color, k: Float, alpha: Float = 1f) = drawOval(
        color,
        topLeft = Offset(cx - rx * k, cy - ry * k),
        size = androidx.compose.ui.geometry.Size(2f * rx * k, 2f * ry * k),
        alpha = alpha,
    )
    // Loaded past rest, the tyre bulges; its bottom stays on the ground the solver stood it on.
    val load = if (contact && restComp < 1f) ((comp - restComp) / (1f - restComp)).coerceIn(0f, 1f) else 0f
    val s = TYRE_SQUASH * load
    drawOval(
        skin.tyre,
        topLeft = Offset(cx - rx * (1f + 0.5f * s), cy - ry * (1f - 2f * s)),
        size = androidx.compose.ui.geometry.Size(2f * rx * (1f + 0.5f * s), 2f * ry * (1f - s)),
    )
    // Contact colour is information: the only visible sign of the solver's per-wheel contact flag.
    oval(if (contact) skin.rim else skin.hub, 0.52f)
    val spin = if (omega.isFinite()) kotlin.math.abs(omega) else 0f
    val blur = ((spin - BLUR_FROM) / (BLUR_FULL - BLUR_FROM)).coerceIn(0f, 1f)
    if (blur > 0f) oval(skin.tyre, 0.52f, alpha = 0.35f * blur)
    oval(skin.tyre, 0.16f)

    // Not negated unlike chassis: spin is forward-positive (slip = spin*r - v_t, game.rs).
    val spokeA = 1f - 0.85f * blur
    for (k in 0 until SPOKES) {
        val t = angle + k * (TAU / SPOKES)
        val c = cos(t)
        val d = sin(t)
        drawLine(
            skin.tyre,
            Offset(cx, cy),
            Offset(cx + c * rx * 0.52f, cy + d * ry * 0.52f),
            strokeWidth = ry * 0.10f,
            alpha = spokeA,
        )
    }
}

/** Order is load-bearing, :ui:game's contract: paint under ground buried, above reads as sky. */
fun DrawScope.drawGameWorld(
    track: GameTrack,
    paint: WorldPaint,
    skin: GameSkin,
    camLeft: Float,
    camWidth: Float,
    pxPerWorld: Float,
    floorPx: Float,
    groundPath: Path,
    paintPath: Path,
    chalk: ChalkPens,
    /** Vertical pixels per world metre; time and value scale independently of one another. */
    pxPerWorldY: Float = pxPerWorld,
    /** Scenery, both games; null draws the bare trace. [simS]: simulated seconds, held on hold. */
    props: PropSet? = null,
    propArt: PropArt? = null,
    simS: Float = 0f,
    /** Local hour of day at the camera's centre, for sun, moon and stars; NaN skips them. */
    hour: Float = Float.NaN,
    plotTop: Float = 0f,
    plotBottom: Float = 0f,
    /** Sky, hills and filled ground; null draws the bare trace over whatever is behind. */
    scene: SceneArt? = null,
    /** False where the game plants its own flag at the end, as Golf does at the cup. */
    finishFlag: Boolean = true,
) {
    skin.at(hour)
    if (scene != null) {
        drawBackdrop(scene, skin, camLeft, camWidth * pxPerWorld, plotTop, plotBottom, hour, simS)
    }
    if (props != null && propArt != null) {
        drawSkyProps(props, propArt, skin, track.length, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, simS)
        // Before the ground: a stand's foot is buried by the fill, so it never floats on a slope.
        drawGroundProps(props, propArt, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, simS)
    }
    if (scene != null) {
        drawGround(scene, skin, track, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, plotBottom)
    }
    // Over the ground: a stroke the user drew below the trace must not vanish into it.
    drawWorldPaint(paint, camLeft, camWidth, pxPerWorld, floorPx, paintPath, chalk, pxPerWorldY)

    // The BG trace is the ground's top edge, in its own light and weight.
    track.appendGroundLine(groundPath, camLeft, camWidth, pxPerWorld, floorPx, pxPerWorldY)
    drawPath(groundPath, skin.trace, style = TRACE_STROKE)

    if (props != null && propArt != null) {
        drawSigns(props, propArt, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx)
    }
    val dp = scene?.dpPx ?: 1f
    drawEndPost(0f, false, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, track, dp, simS)
    if (finishFlag) {
        drawEndPost(track.length, true, skin, camLeft, camWidth, pxPerWorld, pxPerWorldY, floorPx, track, dp, simS)
    }
}

/** Local hour of the day, [0, 24), at a world x; sun and moon ride the camera's centre. */
internal fun hourAt(map: WorldMap, tzOffsetMin: Int, worldX: Float): Float {
    if (!worldX.isFinite()) return Float.NaN
    val ms = map.tsMsAt(worldX) + tzOffsetMin * 60_000L
    return ((ms % DAY_MS + DAY_MS) % DAY_MS) / 3_600_000f
}

private const val DAY_MS = 86_400_000L

/** The start line is a bare post; the present moment flies a chequered flag. Sized in dp. */
private fun DrawScope.drawEndPost(
    worldX: Float,
    flag: Boolean,
    skin: GameSkin,
    camLeft: Float,
    camWidth: Float,
    pxX: Float,
    pxY: Float,
    floorPx: Float,
    track: GameTrack,
    dp: Float,
    tS: Float,
) {
    val reach = FLAG_W_DP * dp / pxX.coerceAtLeast(1e-3f)
    if (worldX < camLeft - reach || worldX > camLeft + camWidth + reach) return
    val ground = track.groundAt(worldX)
    if (!ground.isFinite()) return
    val sx = (worldX - camLeft) * pxX
    val baseY = floorPx - ground * pxY
    val top = baseY - POST_H_DP * dp
    drawLine(skin.marker, Offset(sx, baseY), Offset(sx, top), 2f * dp, StrokeCap.Round)
    drawCircle(if (flag) skin.finish else skin.marker, 2.2f * dp, Offset(sx, top))
    if (!flag) return
    val cw = FLAG_W_DP * dp / FLAG_COLS
    val ch = FLAG_H_DP * dp / FLAG_ROWS
    for (c in 0 until FLAG_COLS) {
        // Each column rides the same wave a beat behind the one nearer the pole.
        val wave = sin(tS * 5f - c * 0.9f) * 1.4f * dp * (c + 1) / FLAG_COLS
        for (r in 0 until FLAG_ROWS) {
            drawRect(
                if ((c + r) % 2 == 0) skin.flagLight else skin.figure,
                Offset(sx - (c + 1) * cw, top + 2f * dp + r * ch + wave),
                androidx.compose.ui.geometry.Size(cw + 0.5f, ch + 0.5f),
            )
        }
    }
}

private const val POST_H_DP = 34f
private const val FLAG_W_DP = 20f
private const val FLAG_H_DP = 12f
private const val FLAG_COLS = 5
private const val FLAG_ROWS = 3
