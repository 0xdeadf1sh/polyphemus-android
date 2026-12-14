package com.polyphemus.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private const val DEG_PER_RAD = (180.0 / Math.PI).toFloat()

/** Coil turns per spring; a fixed count, so compression shows as the coils bunching. */
private const val COILS = 7

/** Share of the coilover's length the damper body takes, from the top mount. */
private const val DAMPER_BODY = 0.42f

/** Wheel spin (rad/s) where the spokes start to blur, and where they are fully blurred. */
private const val BLUR_FROM = 12f
private const val BLUR_FULL = 28f

/** Tyre flattening at the bump stop, as a share of its radius. */
private const val TYRE_SQUASH = 0.06f

/** The beam's strength by day, as a share of its strength at night. */
private const val BEAM_DAY = 0.35f

/** How far full night darkens the paint. */
private const val NIGHT_SHADE = 0.30f

/** Glass over the cab, and the streak of sky across it. */
private const val GLASS_A = 0.36f
private const val GLINT_A = 0.26f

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
    if (!(world > 0f) || !(worldY > 0f)) return
    // Wheels from their solved poses; the body from its solved pose plus CarJuice's motion.
    val bodySx = (f.x - camLeft) * world
    val bodySy = floorPx - f.y * worldY
    val rearSx = (f.rearX - camLeft) * world
    val rearSy = floorPx - f.rearY * worldY
    val frontSx = (f.frontX - camLeft) * world
    val frontSy = floorPx - f.frontY * worldY

    // Hub x along the chassis: the pin-slot joint holds it fixed, so it is the arch's x too.
    val ca0 = cos(f.angle)
    val sa0 = sin(f.angle)
    val rearLx = ca0 * (f.rearX - f.x) + sa0 * (f.rearY - f.y)
    val frontLx = ca0 * (f.frontX - f.x) + sa0 * (f.frontY - f.y)
    if (!art.fit(rearLx, frontLx, f.run == 0)) return
    val axleOff = art.axleOffM(f)
    val bodyAngle = f.angle + f.bodyPitch

    val canvas = drawContext.canvas
    canvas.save()
    enterBody(canvas, f, bodySx, bodySy, world, worldY, bodyAngle, axleOff)
    // Back to front so each layer buries the last; what leaves the bodywork goes under it.
    drawUnderBody(art, f, skin)
    drawShell(art, f, skin)
    // Wells over the paint: the tyres tuck past the underside into shadow, never through it.
    drawWell(art, canvas, rearLx)
    drawWell(art, canvas, frontLx)
    canvas.restore()

    // In hub-centred metres, world-aligned: the wheels must not inherit the body's transform.
    val ca = cos(bodyAngle)
    val sa = sin(bodyAngle)
    for (wheel in 0..1) {
        val lx = if (wheel == 0) rearLx else frontLx
        val hubSx = if (wheel == 0) rearSx else frontSx
        val hubSy = if (wheel == 0) rearSy else frontSy
        val inward = if (lx < 0f) 1f else -1f
        // Car-local y-down from the collider centre, squashed about the axle line like the art.
        val mx = lx + inward * art.coilInM
        val my = axleOff + (art.coilY - axleOff) * f.squash + f.bodyDropM
        val px = lx + inward * art.armInM
        val py = axleOff + (art.armY - axleOff) * f.squash + f.bodyDropM
        canvas.save()
        canvas.translate(hubSx, hubSy)
        canvas.scale(world, worldY)
        // Body to solved hub: the arm's swing and the spring's length are the travel.
        drawSuspension(
            art, skin,
            (bodySx + (ca * mx + sa * my) * world - hubSx) / world,
            (bodySy - (sa * mx - ca * my) * worldY - hubSy) / worldY,
            (bodySx + (ca * px + sa * py) * world - hubSx) / world,
            (bodySy - (sa * px - ca * py) * worldY - hubSy) / worldY,
        )
        if (wheel == 0) {
            drawWheel(art, skin, canvas, f.rearAngle, f.rearOmega, f.rearContact, f.rearComp, f.restComp)
        } else {
            drawWheel(art, skin, canvas, f.frontAngle, f.frontOmega, f.frontContact, f.frontComp, f.restComp)
        }
        canvas.restore()
    }

    // Flares last: a tyre driven up into its arch goes behind the lip.
    canvas.save()
    enterBody(canvas, f, bodySx, bodySy, world, worldY, bodyAngle, axleOff)
    drawFlare(art, skin, canvas, rearLx)
    drawFlare(art, skin, canvas, frontLx)
    canvas.restore()
}

/** Screen pixels into the art's collider-centred metres; the squash pivots on the axle line. */
private fun enterBody(
    canvas: Canvas,
    f: CarFrame,
    bodySx: Float,
    bodySy: Float,
    world: Float,
    worldY: Float,
    bodyAngle: Float,
    axleOff: Float,
) {
    canvas.translate(bodySx, bodySy)
    canvas.scale(world, worldY)
    // World angles are counter-clockwise-positive; screen rotation is clockwise-positive.
    canvas.rotate(-bodyAngle * DEG_PER_RAD)
    canvas.translate(0f, f.bodyDropM + axleOff)
    canvas.scale(1f, f.squash)
    canvas.translate(0f, -axleOff)
}

/** A unit-radius halo brush drawn [rx] by [ry] about a point, in the current transform. */
internal fun DrawScope.glow(brush: Brush, x: Float, y: Float, rx: Float, ry: Float, alpha: Float) {
    if (!(alpha > 0.004f) || !(rx > 0f) || !(ry > 0f)) return
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(x, y)
    canvas.scale(rx, ry)
    drawCircle(brush, 1f, Offset.Zero, alpha = alpha.coerceAtMost(1f))
    canvas.restore()
}

/** Beam, spare, tubes, flame and tailpipe: everything the shell is drawn over. */
private fun DrawScope.drawUnderBody(art: CarArt, f: CarFrame, skin: GameSkin) {
    val canvas = drawContext.canvas
    val beam = BEAM_DAY + (1f - BEAM_DAY) * skin.night01
    canvas.save()
    canvas.translate(art.lampX, art.lampY)
    drawPath(art.beamWide, art.beamWideBrush, alpha = beam)
    drawPath(art.beamCore, art.beamCoreBrush, alpha = beam)
    canvas.restore()
    drawCircle(skin.tyre, art.spareR, Offset(art.spareX, art.spareY))
    drawCircle(art.dish, art.spareR * 0.5f, Offset(art.spareX, art.spareY))
    drawPath(art.tubes, skin.hub, style = art.tubeStroke)
    drawFlame(art, f, skin)
    drawPath(art.pipe, skin.hub, style = art.pipeStroke)
    val heat = if (f.run == 0) f.boostK else 0f
    if (heat > 0.01f) drawPath(art.tip, skin.flame, alpha = 0.7f * heat, style = art.pipeStroke)
}

/** Paint, trim, crease, livery, seams, cab and driver, lamps, then the light on top of it. */
private fun DrawScope.drawShell(art: CarArt, f: CarFrame, skin: GameSkin) {
    val r = art.wheelRadius
    val night = skin.night01
    drawPath(art.shell, art.shellBrush)
    drawPath(art.trimPath, art.trimBrush)
    // A lit strip over a shaded one reads as a pressed shoulder line.
    drawRect(
        skin.bodyLight, Offset(art.creaseX, art.creaseY), Size(art.creaseW, art.creaseLitH),
        alpha = 0.55f,
    )
    drawRect(
        skin.bodyDeep, Offset(art.creaseX, art.creaseY + art.creaseLitH),
        Size(art.creaseW, art.creaseShadeH), alpha = 0.6f,
    )
    drawPath(art.stripe, skin.accent)
    drawPath(art.seams, skin.carLine, alpha = 0.6f, style = art.seamStroke)

    // The cab is opaque behind the glass: a true cut-out would show terrain through the car.
    val hx = art.helmetX
    val hy = art.helmetY
    drawPath(art.window, skin.cabin)
    drawPath(art.torso, art.suit)
    drawLine(
        skin.hub, Offset(hx + r * 0.62f, art.sillY), Offset(hx + r * 0.46f, hy + r * 0.12f),
        strokeWidth = r * 0.05f, cap = StrokeCap.Round,
    )
    drawCircle(skin.lamp, art.helmetR, Offset(hx, hy))
    drawOval(skin.cabin, Offset(hx + r * 0.01f, hy - r * 0.08f), Size(r * 0.17f, r * 0.12f))
    drawPath(art.window, skin.glass, alpha = GLASS_A)
    drawPath(art.glint, skin.ball, alpha = GLINT_A)
    drawPath(art.window, skin.carLine, style = art.seamStroke)

    // Warm at dawn and dusk, sunk toward the paint at night.
    val edge = mix(mix(skin.bodyLight, skin.flame, 0.5f * skin.low.coerceIn(0f, 1f)), skin.body, 0.6f * night)
    drawPath(art.rimLight, edge, style = art.shineStroke)
    drawPath(art.shell, skin.carLine, style = art.lineStroke)
    // One fill over static brushes, instead of rebuilding them as the hour turns.
    if (night > 0.01f) drawPath(art.shell, skin.carShade, alpha = NIGHT_SHADE * night)

    // Lamps after the shade, so night does not dim them.
    drawRect(skin.hub, Offset(art.barX, art.barY), Size(art.barW, art.barH))
    drawRect(
        skin.lamp, Offset(art.barX + art.barW * 0.5f, art.barY + art.barH * 0.2f),
        Size(art.barW * 0.44f, art.barH * 0.6f), alpha = 0.55f + 0.45f * night,
    )
    drawRect(
        skin.carLine, Offset(art.headX - r * 0.04f, art.headY - r * 0.04f),
        Size(art.headW + r * 0.04f, art.headH + r * 0.08f),
    )
    drawRect(skin.lamp, Offset(art.headX, art.headY), Size(art.headW, art.headH))
    val brake = if (f.run == 0) f.brake.coerceIn(0f, 1f) else 0f
    drawRect(skin.nitroDeep, Offset(art.tailX, art.tailY), Size(art.tailW, art.tailH))
    if (brake > 0.01f) {
        drawRect(skin.nitro, Offset(art.tailX, art.tailY), Size(art.tailW, art.tailH), alpha = brake)
    }
    glow(art.lampGlow, art.lampX, art.lampY, r * 0.9f, r * 0.9f, 0.6f * night)
    glow(art.lampGlow, art.barX + art.barW, art.barY + art.barH * 0.5f, r * 0.7f, r * 0.7f, 0.5f * night)
    glow(art.tailGlow, art.tailX, art.tailY + art.tailH * 0.5f, r * 0.8f, r * 0.8f, 0.6f * brake)
}

/** In the body's transform: the arch's dark interior over the hub's x. */
private fun DrawScope.drawWell(art: CarArt, canvas: Canvas, lx: Float) {
    canvas.save()
    canvas.translate(lx, 0f)
    drawPath(art.well, art.wellBrush)
    canvas.restore()
}

/** In the body's transform: the fender lip around the arch, lit along its crown. */
private fun DrawScope.drawFlare(art: CarArt, skin: GameSkin, canvas: Canvas, lx: Float) {
    canvas.save()
    canvas.translate(lx, 0f)
    drawPath(art.flare, art.trim)
    drawPath(art.flare, skin.carLine, style = art.seamStroke)
    drawPath(art.flareShine, skin.bodyLight, alpha = 0.5f, style = art.shineStroke)
    canvas.restore()
}

/** Hub-centred metres. Arm from its pivot, then damper, shaft and a fixed count of coils. */
private fun DrawScope.drawSuspension(
    art: CarArt,
    skin: GameSkin,
    mx: Float,
    my: Float,
    px: Float,
    py: Float,
) {
    val r = art.wheelRadius
    if (px.isFinite() && py.isFinite()) {
        drawLine(skin.carLine, Offset(px, py), Offset.Zero, strokeWidth = r * 0.17f, cap = StrokeCap.Round)
        drawLine(skin.hub, Offset(px, py), Offset.Zero, strokeWidth = r * 0.09f, cap = StrokeCap.Round)
    }
    val len = hypot(mx, my)
    if (!(len > 0.05f * r) || !len.isFinite()) return
    drawLine(skin.rim, Offset(mx, my), Offset.Zero, strokeWidth = r * 0.035f)
    drawLine(
        skin.hub, Offset(mx, my), Offset(mx * (1f - DAMPER_BODY), my * (1f - DAMPER_BODY)),
        strokeWidth = r * 0.10f,
    )
    // Perpendicular to the leg; the last point lands on the hub.
    val nx = my / len * art.coilHalfW
    val ny = -mx / len * art.coilHalfW
    val n = 2 * COILS
    val coil = art.coil
    coil.rewind()
    coil.moveTo(mx, my)
    for (i in 1..n) {
        val t = 1f - i.toFloat() / n
        val side = if (i == n) 0f else if (i % 2 == 0) -1f else 1f
        coil.lineTo(mx * t + nx * side, my * t + ny * side)
    }
    drawPath(coil, skin.accent, style = art.coilStroke)
}

/** Hub-centred metres. The tyre bulges under load with its bottom held; the rim stays true. */
private fun DrawScope.drawWheel(
    art: CarArt,
    skin: GameSkin,
    canvas: Canvas,
    angle: Float,
    omega: Float,
    contact: Boolean,
    comp: Float,
    restComp: Float,
) {
    val r = art.wheelRadius
    val turn = if (angle.isFinite()) angle * DEG_PER_RAD else 0f
    // Loaded past rest, the tyre bulges; its bottom stays on the ground the solver stood it on.
    val load = if (contact && restComp < 1f) ((comp - restComp) / (1f - restComp)).coerceIn(0f, 1f) else 0f
    val s = TYRE_SQUASH * load
    canvas.save()
    canvas.translate(0f, r)
    canvas.scale(1f + 0.5f * s, 1f - s)
    canvas.translate(0f, -r)
    drawCircle(skin.tyre, r * 0.93f, Offset.Zero)
    // Not negated unlike chassis: spin is forward-positive (slip = spin*r - v_t, game.rs).
    canvas.rotate(turn)
    drawPath(art.tread, skin.tyre, style = art.treadStroke)
    canvas.restore()

    drawCircle(art.sidewall, r * 0.74f, Offset.Zero, style = art.wallStroke)
    drawCircle(skin.rim, r * 0.62f, Offset.Zero)
    drawCircle(art.dish, r * 0.53f, Offset.Zero)
    val spin = if (omega.isFinite()) abs(omega) else 0f
    val blur = ((spin - BLUR_FROM) / (BLUR_FULL - BLUR_FROM)).coerceIn(0f, 1f)
    val spokeA = 1f - 0.85f * blur
    canvas.save()
    canvas.rotate(turn)
    drawPath(art.spokes, skin.rim, alpha = spokeA)
    drawPath(art.bolts, skin.hub, alpha = spokeA, style = art.boltStroke)
    canvas.restore()
    if (blur > 0f) drawCircle(skin.rim, r * 0.53f, Offset.Zero, alpha = 0.4f * blur)
    // Contact colour is information: the only visible sign of the solver's per-wheel contact flag.
    drawCircle(if (contact) skin.accent else skin.hub, r * 0.15f, Offset.Zero)
    drawCircle(art.dish, r * 0.06f, Offset.Zero)

    // Fixed to the light, not the wheel: these do not turn, which is what makes the wheel read lit.
    arc(skin.ball, r * 0.84f, 205f, 55f, 0.30f, art)
    arc(skin.ball, r * 0.62f, 210f, 45f, 0.55f, art)
    arc(skin.carShade, r * 0.84f, 25f, 60f, 0.28f, art)
}

private fun DrawScope.arc(
    color: androidx.compose.ui.graphics.Color,
    radius: Float,
    start: Float,
    sweep: Float,
    alpha: Float,
    art: CarArt,
) {
    drawArc(
        color, start, sweep, useCenter = false,
        topLeft = Offset(-radius, -radius), size = Size(2f * radius, 2f * radius),
        alpha = alpha, style = art.shineStroke,
    )
}
