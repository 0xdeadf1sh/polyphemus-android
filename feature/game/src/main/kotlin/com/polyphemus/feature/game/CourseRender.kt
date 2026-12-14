package com.polyphemus.feature.game

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.polyphemus.core.model.CarTuning

/** A warning sign stands this far before an excursion's start: the banner's first warning. */
private const val SIGN_LEAD_M = 110f

/** Sign post height and the diamond's half-diagonal, world metres. */
private const val SIGN_POST_M = 12f
private const val SIGN_HALF_M = 4.2f

/** Bridge, in metres: deck thickness, truss depth under it, panel length, member width. */
private const val BRIDGE_DECK_M = 1.2f
private const val BRIDGE_TRUSS_M = 4f
private const val BRIDGE_PANEL_M = 8f
private const val BRIDGE_BEAM_M = 0.5f

/** Widest a prop reaches past its x, for culling. */
private const val CULL_M = 12f

/** Rocks, logs and pads where the solver stands their boxes; then each excursion's sign. */
internal fun DrawScope.drawCourse(
    course: DriveCourse,
    tuning: CarTuning,
    skin: GameSkin,
    path: Path,
    camLeft: Float,
    camWidth: Float,
    pxX: Float,
    pxY: Float,
    floorPx: Float,
    dpPx: Float,
) {
    val obs = course.obstacles
    val track = course.track
    val right = camLeft + camWidth + CULL_M
    for (b in course.bridgeStarts.indices) {
        val x0 = course.bridgeStarts[b]
        val x1 = course.bridgeEnds[b]
        if (x1 < camLeft - CULL_M || x0 > right) continue
        val y0 = track.groundAt(x0)
        val y1 = track.groundAt(x1)
        if (y0.isFinite() && y1.isFinite()) drawBridge(skin, x0, y0, x1, y1, camLeft, right, pxX, pxY, floorPx, dpPx)
    }
    var lo = 0
    var hi = obs.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (obs[mid].x < camLeft - CULL_M) lo = mid + 1 else hi = mid
    }
    var i = lo
    while (i < obs.size && obs[i].x <= right) {
        val o = obs[i]
        val g = track.groundAt(o.x)
        if (g.isFinite()) {
            // Exactly the solver's outline: what the car hits is what is drawn.
            val sx = (o.x - camLeft) * pxX
            val sy = floorPx - (g + o.lift) * pxY
            val hw = o.halfW * pxX
            val h = o.h * pxY
            val r = tuning.obstacleRound * minOf(o.halfW, o.h * 0.5f)
            val corner = CornerRadius(r * pxX, r * pxY)
            when (course.kinds[i]) {
                CourseProp.Rock.ordinal -> drawRock(skin, sx, sy, hw, h, corner, o.x)
                CourseProp.Log.ordinal -> drawLog(skin, sx, sy, hw, h, corner)
                else -> drawPad(skin, path, sx, sy, hw, h, minOf(tuning.padRamp, o.halfW) * pxX, dpPx)
            }
        }
        i++
    }

    var a = firstAtOrAfter(course.alertXs, camLeft + SIGN_LEAD_M - CULL_M)
    while (a < course.alertXs.size && course.alertXs[a] - SIGN_LEAD_M <= right) {
        val x = course.alertXs[a] - SIGN_LEAD_M
        val g = track.groundAt(x)
        if (g.isFinite()) {
            drawWarning(skin, path, (x - camLeft) * pxX, floorPx - g * pxY, pxX, pxY, course.alertLow[a], dpPx)
        }
        a++
    }
}

/** A truss bridge over a trace gap: its deck top is the solver's surface, the truss hangs under. */
private fun DrawScope.drawBridge(
    skin: GameSkin,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    camLeft: Float,
    right: Float,
    pxX: Float,
    pxY: Float,
    floorPx: Float,
    dpPx: Float,
) {
    fun sx(x: Float) = (x - camLeft) * pxX
    fun sy(x: Float) = floorPx - (y0 + (y1 - y0) * ((x - x0) / (x1 - x0))) * pxY
    val beam = (BRIDGE_BEAM_M * pxY).coerceAtLeast(1.5f * dpPx)
    val truss = BRIDGE_TRUSS_M * pxY
    val deck = BRIDGE_DECK_M * pxY
    val panels = maxOf(1, ((x1 - x0) / BRIDGE_PANEL_M).toInt())
    val step = (x1 - x0) / panels
    for (k in 0 until panels) {
        val a = x0 + k * step
        val b = a + step
        if (b < camLeft - CULL_M || a > right) continue
        val ta = sy(a)
        val tb = sy(b)
        val down = k % 2 == 0
        drawLine(skin.rockDeep, Offset(sx(a), ta + truss), Offset(sx(b), tb + truss), beam)
        drawLine(skin.rockDeep, Offset(sx(a), ta), Offset(sx(a), ta + truss), beam)
        drawLine(
            skin.rockDeep,
            Offset(sx(a), if (down) ta else ta + truss),
            Offset(sx(b), if (down) tb + truss else tb),
            beam,
        )
        drawLine(skin.wood, Offset(sx(a), ta + deck * 0.5f), Offset(sx(b), tb + deck * 0.5f), deck)
        drawLine(skin.bark, Offset(sx(a), ta), Offset(sx(b), tb), (0.25f * pxY).coerceAtLeast(dpPx))
    }
    drawLine(skin.rockDeep, Offset(sx(x1), sy(x1)), Offset(sx(x1), sy(x1) + truss), beam)
}

/** A boulder: the collider's rounded box, its lit face up and to the left. */
private fun DrawScope.drawRock(
    skin: GameSkin,
    cx: Float,
    base: Float,
    hw: Float,
    h: Float,
    corner: CornerRadius,
    seed: Float,
) {
    val j = hash01(seed.toInt() * 7 + 3) * 0.25f
    drawRoundRect(skin.rockDeep, Offset(cx - hw, base - h), Size(hw * 2f, h), corner)
    drawRoundRect(
        skin.rock, Offset(cx - hw * 0.82f, base - h * 0.92f), Size(hw * (1.05f + j), h * 0.48f),
        CornerRadius(corner.x * 0.7f, corner.y * 0.7f),
    )
}

/** A log seen end-on: the collider's near-round box in bark, the cut face, its rings. */
private fun DrawScope.drawLog(skin: GameSkin, cx: Float, base: Float, hw: Float, h: Float, corner: CornerRadius) {
    val c = Offset(cx, base - h * 0.5f)
    drawRoundRect(skin.bark, Offset(cx - hw, base - h), Size(hw * 2f, h), corner)
    drawRoundRect(
        skin.wood, Offset(c.x - hw * 0.78f, c.y - h * 0.39f), Size(hw * 1.56f, h * 0.78f),
        CornerRadius(corner.x * 0.78f, corner.y * 0.78f),
    )
    val ring = Stroke(width = (hw * 0.08f).coerceAtLeast(1f))
    drawOval(skin.bark, Offset(c.x - hw * 0.5f, c.y - h * 0.25f), Size(hw, h * 0.5f), alpha = 0.55f, style = ring)
    drawOval(skin.bark, Offset(c.x - hw * 0.22f, c.y - h * 0.11f), Size(hw * 0.44f, h * 0.22f), alpha = 0.55f, style = ring)
}

/** A launch ramp: the collider's trapezoid, ramp on the approach side, mat on its face. */
private fun DrawScope.drawPad(
    skin: GameSkin,
    path: Path,
    cx: Float,
    base: Float,
    hw: Float,
    h: Float,
    ramp: Float,
    dpPx: Float,
) {
    val top = base - h
    val left = cx - hw
    val right = cx + hw
    path.rewind()
    path.moveTo(left, base)
    path.lineTo(left + ramp, top)
    path.lineTo(right, top)
    path.lineTo(right, base)
    path.close()
    drawPath(path, skin.padFrame)
    val mat = (h * 0.3f).coerceAtLeast(2f * dpPx)
    drawLine(skin.padMat, Offset(left, base), Offset(left + ramp, top), mat, StrokeCap.Round)
    drawLine(skin.padMat, Offset(left + ramp, top), Offset(right, top), mat, StrokeCap.Round)
    // Chevrons on the face: it throws you on, not just up.
    val leg = (hw * 0.04f).coerceAtLeast(1.5f * dpPx)
    val my = base - h * 0.45f
    val a = (h * 0.22f).coerceAtLeast(2f * dpPx)
    for (k in 0..2) {
        val x = left + ramp + (right - left - ramp) * (0.25f + 0.25f * k)
        drawLine(skin.signText, Offset(x - a, my - a), Offset(x, my), leg, StrokeCap.Round)
        drawLine(skin.signText, Offset(x - a, my + a), Offset(x, my), leg, StrokeCap.Round)
    }
}

/** A diamond on a post, an arrow down into a low or up into a high. */
private fun DrawScope.drawWarning(
    skin: GameSkin,
    path: Path,
    sx: Float,
    base: Float,
    pxX: Float,
    pxY: Float,
    low: Boolean,
    dpPx: Float,
) {
    val top = base - SIGN_POST_M * pxY
    val s = (SIGN_HALF_M * pxX).coerceAtLeast(7f * dpPx)
    drawLine(skin.marker, Offset(sx, base), Offset(sx, top + s), (s * 0.12f).coerceAtLeast(1.5f * dpPx))
    val fill = if (low) skin.signLow else skin.signHigh
    path.rewind()
    path.moveTo(sx, top - s)
    path.lineTo(sx + s, top)
    path.lineTo(sx, top + s)
    path.lineTo(sx - s, top)
    path.close()
    drawPath(path, fill)
    drawPath(path, skin.signText, style = Stroke(width = s * 0.08f))
    val dir = if (low) 1f else -1f
    val a = s * 0.45f
    val w = s * 0.14f
    drawLine(skin.signText, Offset(sx, top - a * dir), Offset(sx, top + a * dir), w, StrokeCap.Round)
    drawLine(skin.signText, Offset(sx - a * 0.6f, top + a * 0.25f * dir), Offset(sx, top + a * dir), w, StrokeCap.Round)
    drawLine(skin.signText, Offset(sx + a * 0.6f, top + a * 0.25f * dir), Offset(sx, top + a * dir), w, StrokeCap.Round)
}
