package com.polyphemus.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import com.polyphemus.ui.game.GameTrack
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** Seconds a touchdown's dust hangs, puffs per wheel, and how far the hardest one throws them. */
private const val DUST_S = 0.55f
private const val DUST_PUFFS = 5
private const val DUST_THROW_M = 9f
private const val DUST_R_M = 2.6f

/** Seconds an award floats over the car, and the dp it climbs. */
private const val POP_S = 0.9f
private const val POP_RISE_DP = 34f

/** Confetti: pieces, seconds aloft, launch speed in dp/s, and the gravity that brings them down. */
private const val CONFETTI = 36
private const val CONFETTI_S = 2.0f
private const val CONFETTI_SPEED_DP = 300f
private const val CONFETTI_G_DP = 420f
private const val CONFETTI_W_DP = 5f

/** Roost off the driven wheel: speed (m/s) it starts and peaks at, puffs, rate, throw, size. */
private const val ROOST_FROM_MS = 15f
private const val ROOST_FULL_MS = 45f
private const val ROOST_PUFFS = 8
private const val ROOST_HZ = 5f
private const val ROOST_THROW_M = 10f
private const val ROOST_LIFT_M = 3.5f
private const val ROOST_R_M = 1.8f

/** Sparks: count, life (s), speed (m/s) at full strength, gravity, streak length (s), width (m). */
private const val SPARKS = 10
private const val SPARK_S = 0.3f
private const val SPARK_SPEED_MS = 28f
private const val SPARK_G = 60f
private const val SPARK_TAIL_S = 0.03f
private const val SPARK_W_M = 0.18f

/** Speed lines: speed (m/s) they appear at and peak at, count, sweeps per second, length share. */
private const val LINES_FROM_MS = 25f
private const val LINES_FULL_MS = 60f
private const val LINES = 12
private const val LINE_RATE = 1.6f
private const val LINE_LEN = 0.22f

/** Ground slope dy/dx at [x], central difference over a metre either side; 0 off the ground. */
private fun slopeAt(track: GameTrack, x: Float): Float {
    val a = track.groundAt(x - 1f)
    val b = track.groundAt(x + 1f)
    return if (a.isFinite() && b.isFinite()) 0.5f * (b - a) else 0f
}

/** Stateless: each puff's place is a function of the touchdown's age, so nothing is stored. */
internal fun DrawScope.drawDust(
    f: CarFrame,
    art: CarArt,
    skin: GameSkin,
    track: GameTrack,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
) {
    val age = f.fxS - f.dustAtS
    if (!(age >= 0f) || age > DUST_S || f.dustK <= 0f) return
    val k = age / DUST_S
    val out = 1f - (1f - k) * (1f - k)
    val alpha = (1f - k) * 0.5f * f.dustK
    for (wheel in 0..1) {
        val wx = if (wheel == 0) f.rearX else f.frontX
        val g = track.groundAt(wx)
        val gy = if (g.isFinite()) g else (if (wheel == 0) f.rearY else f.frontY) - art.wheelRadius
        val m = slopeAt(track, wx)
        val tx = 1f / sqrt(1f + m * m)
        val ty = m * tx
        for (i in 0 until DUST_PUFFS) {
            // Fanned low to both sides: dust is thrown along the ground, not up.
            val side = if (i % 2 == 0) -1f else 1f
            val reach = side * DUST_THROW_M * f.dustK * (0.35f + 0.65f * hash01(i * 7 + wheel)) * out
            val lift = DUST_R_M * (0.4f + hash01(i * 13 + 3)) * out
            val px = wx + reach * tx - ty * lift
            val py = gy + reach * ty + tx * lift
            drawCircle(
                skin.dust,
                (DUST_R_M * (0.5f + 0.9f * k)) * pxX,
                Offset((px - camLeft) * pxX, floorPx - py * pxY),
                alpha = alpha,
            )
        }
    }
}

/** Dirt thrown back off the driven wheel under power at speed. Stateless: phase is sim time. */
internal fun DrawScope.drawRoost(
    f: CarFrame,
    skin: GameSkin,
    track: GameTrack,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
) {
    if (f.run != 0 || !f.rearContact) return
    val pace = ((abs(f.speedMs) - ROOST_FROM_MS) / (ROOST_FULL_MS - ROOST_FROM_MS)).coerceIn(0f, 1f)
    val power = ((f.throttleApplied - 0.3f) / 0.7f).coerceIn(0f, 1f)
    val k = pace * power
    if (k <= 0.01f) return
    val g = track.groundAt(f.rearX)
    if (!g.isFinite()) return
    val m = slopeAt(track, f.rearX)
    val tx = 1f / sqrt(1f + m * m)
    val ty = m * tx
    val back = if (f.speedMs >= 0f) -1f else 1f
    for (i in 0 until ROOST_PUFFS) {
        val p = f.simS * ROOST_HZ + i.toFloat() / ROOST_PUFFS
        val u = p - floor(p)
        val reach = back * ROOST_THROW_M * u * (0.6f + 0.4f * hash01(i * 5 + 1))
        val lift = ROOST_LIFT_M * u * (1f - 0.5f * u) * (0.5f + hash01(i * 3 + 7))
        val px = f.rearX + reach * tx - ty * lift
        val py = g + reach * ty + tx * lift
        val fade = (1f - u) * (1f - u)
        drawCircle(
            skin.dust,
            ROOST_R_M * (0.4f + 0.8f * u) * pxX,
            Offset((px - camLeft) * pxX, floorPx - py * pxY),
            alpha = 0.35f * k * fade,
        )
    }
}

/** Streaks thrown back and up off a scrape or a hard landing, falling as they fade. */
internal fun DrawScope.drawSparks(
    f: CarFrame,
    skin: GameSkin,
    track: GameTrack,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
) {
    val t = f.fxS - f.sparkAtS
    if (!(t >= 0f) || t > SPARK_S || f.sparkK <= 0f) return
    val g = track.groundAt(f.sparkX)
    if (!g.isFinite()) return
    val m = slopeAt(track, f.sparkX)
    val tx = 1f / sqrt(1f + m * m)
    val ty = m * tx
    val back = if (f.sparkVx >= 0f) -1f else 1f
    val bx = back * tx
    val by = back * ty
    val alpha = 1f - t / SPARK_S
    for (i in 0 until SPARKS) {
        // Backward along the ground, tipped up toward the normal by a hashed spread.
        val a = 0.15f + 0.9f * hash01(i * 7 + 2)
        val dx = cos(a) * bx - sin(a) * ty
        val dy = cos(a) * by + sin(a) * tx
        val v = SPARK_SPEED_MS * f.sparkK * (0.5f + 0.5f * hash01(i * 11 + 4))
        val x0 = f.sparkX + dx * v * t
        val y0 = g + dy * v * t - 0.5f * SPARK_G * t * t
        val x1 = x0 - dx * v * SPARK_TAIL_S
        val y1 = y0 - (dy * v - SPARK_G * t) * SPARK_TAIL_S
        drawLine(
            skin.gemLight,
            Offset((x0 - camLeft) * pxX, floorPx - y0 * pxY),
            Offset((x1 - camLeft) * pxX, floorPx - y1 * pxY),
            strokeWidth = (SPARK_W_M * pxY).coerceAtLeast(1f),
            cap = StrokeCap.Round,
            alpha = alpha,
        )
    }
}

/** Screen-space streaks across the car's band at speed; animations-off draws none. */
internal fun DrawScope.drawSpeedLines(f: CarFrame, skin: GameSkin, carSy: Float, dpPx: Float) {
    if (!f.motion || f.run != 0) return
    val k = ((abs(f.speedMs) - LINES_FROM_MS) / (LINES_FULL_MS - LINES_FROM_MS)).coerceIn(0f, 1f)
    if (k <= 0f) return
    val w = size.width
    val h = size.height
    val ahead = f.speedMs >= 0f
    for (i in 0 until LINES) {
        val y = carSy + (hash01(i * 13 + 1) - 0.5f) * h * 0.6f
        val p = f.simS * LINE_RATE * (0.6f + 0.8f * hash01(i * 7 + 3)) + hash01(i * 3 + 5)
        val u = p - floor(p)
        val len = w * LINE_LEN * k * (0.5f + 0.5f * hash01(i * 17 + 9))
        // Lines sweep against the travel; the tail trails behind the head.
        val x = if (ahead) w * (1.1f - 1.3f * u) else w * (-0.1f + 1.3f * u)
        val tail = if (ahead) x + len else x - len
        drawLine(
            skin.ink,
            Offset(x, y),
            Offset(tail, y),
            strokeWidth = 1.5f * dpPx,
            cap = StrokeCap.Round,
            alpha = 0.18f * k,
        )
    }
}

/** "+N" over the car, rising and fading; in the world's translate, so it rides the camera. */
internal fun DrawScope.drawPop(
    f: CarFrame,
    digits: DigitStrip,
    skin: GameSkin,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
    liftM: Float,
    dpPx: Float,
) = with(digits) {
    val age = f.fxS - f.popAtS
    if (!(age >= 0f) || age > POP_S || f.popPoints <= 0) return@with
    val k = age / POP_S
    val alpha = if (k < 0.7f) 1f else (1f - k) / 0.3f
    val cx = (f.x - camLeft) * pxX
    val top = floorPx - (f.y + liftM) * pxY - height - POP_RISE_DP * dpPx * (1f - (1f - k) * (1f - k))
    val w = widthOf(f.popPoints)
    val left = drawNumber(f.popPoints, cx + w * 0.5f + cell * 0.3f, top, skin.gemLight, alpha)
    drawPlus(left, top, skin.gemLight, alpha)
}

/** A burst from a world point: screen-space ballistics, so it reads the same at any zoom. */
internal fun DrawScope.drawConfetti(
    f: WorldFrame,
    skin: GameSkin,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
    dpPx: Float,
) {
    val t = f.fxS - f.burstAtS
    if (!(t >= 0f) || t > CONFETTI_S) return
    val ox = (f.burstX - camLeft) * pxX
    val oy = floorPx - f.burstY * pxY
    val fade = if (t < CONFETTI_S * 0.6f) 1f else (CONFETTI_S - t) / (CONFETTI_S * 0.4f)
    val w = CONFETTI_W_DP * dpPx
    for (i in 0 until CONFETTI) {
        val a = -PI.toFloat() * (0.15f + 0.7f * hash01(i * 3 + 1))
        val v = CONFETTI_SPEED_DP * dpPx * (0.45f + 0.55f * hash01(i * 5 + 2))
        // Drag as a time squash: quick out, then floating.
        val tt = t / (1f + 0.6f * t)
        val x = ox + cos(a) * v * tt
        val y = oy + sin(a) * v * tt + 0.5f * CONFETTI_G_DP * dpPx * t * t * 0.5f
        val color = skin.confetti(i)
        rotate(degrees = (hash01(i * 11) * 360f + t * (200f + 400f * hash01(i * 17))), pivot = Offset(x, y)) {
            drawRect(color, Offset(x - w * 0.5f, y - w * 0.3f), Size(w, w * 0.6f), alpha = fade)
        }
    }
}

/** Metres over its resting height at which a body's shadow has faded out. */
private const val SHADOW_FADE_M = 45f

/** A body's shadow on the ground under it, lying along the slope; fainter the higher it rides. */
internal fun DrawScope.drawGroundShadow(
    skin: GameSkin,
    track: GameTrack,
    x: Float,
    y: Float,
    restM: Float,
    halfWPx: Float,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
) {
    val ground = track.groundAt(x)
    if (ground.isNaN()) return
    val up = ((y - restM - ground) / SHADOW_FADE_M).coerceIn(0f, 1f)
    if (up >= 1f) return
    val spanM = halfWPx / pxX.coerceAtLeast(1e-3f)
    val a = track.groundAt(x - spanM)
    val b = track.groundAt(x + spanM)
    val deg = if (a.isNaN() || b.isNaN()) 0f else -atan2((b - a) * pxY, 2f * spanM * pxX) * DEG_PER_RAD
    val w = halfWPx * (1f - 0.35f * up)
    val h = (w * 0.14f).coerceAtLeast(1.5f)
    val cx = (x - camLeft) * pxX
    val cy = floorPx - ground * pxY
    rotate(degrees = deg, pivot = Offset(cx, cy)) {
        drawOval(skin.shadow, Offset(cx - w, cy - h * 0.5f), Size(2f * w, h), alpha = 1f - up)
    }
}

private const val DEG_PER_RAD = (180.0 / PI).toFloat()

/** The ball's wake, oldest first: each point smaller and fainter than the one after it. */
internal fun DrawScope.drawTrail(
    trail: BallTrail,
    skin: GameSkin,
    camLeft: Float,
    floorPx: Float,
    pxX: Float,
    pxY: Float,
    dyPx: Float,
    rPx: Float,
) {
    val n = trail.count
    if (n < 2) return
    val cap = BallTrail.TRAIL_POINTS
    val head = trail.head
    for (k in 0 until n - 1) {
        val i = ((head - n + k) % cap + cap) % cap
        val t = (k + 1f) / n
        drawCircle(
            skin.ball,
            rPx * (0.25f + 0.6f * t),
            Offset((trail.xs[i] - camLeft) * pxX, floorPx - trail.ys[i] * pxY + dyPx),
            alpha = 0.4f * t,
        )
    }
}

/** The burst's colours, cycled: the skin's warm marks and its lights. */
internal fun GameSkin.confetti(i: Int): Color = when (i % 4) {
    0 -> gem
    1 -> accent
    2 -> gemDeep
    else -> gemLight
}
