package com.polyphemus.feature.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.polyphemus.ui.game.GameTrack
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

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

/** Flame length in chassis half-lengths and half-width in wheel radii, at full strength. */
private const val FLAME_LEN = 0.55f
private const val FLAME_W = 0.30f

/** Ignition: seconds the burst lasts, and how far past its length the flame overshoots. */
private const val BURST_S = 0.28f
private const val BURST_GAIN = 0.7f

/** Afterburn behind the flame: puffs, life (s), cycles per second, eject speed, drag share. */
private const val TRAIL_PUFFS = 10
private const val TRAIL_S = 0.30f
private const val TRAIL_HZ = 3.3f
private const val TRAIL_EJECT_MS = 30f
private const val TRAIL_DRAG = 0.45f

/** Ignition sparks: count, life (s), speed (m/s), gravity, streak length (s), spread (rad). */
private const val NOS_SPARKS = 8
private const val NOS_SPARK_S = 0.35f
private const val NOS_SPARK_MS = 42f
private const val NOS_SPARK_G = 60f
private const val NOS_SPARK_TAIL_S = 0.03f
private const val NOS_SPREAD = 1.1f

/** Height above the ground, in wheel radii, at which the flame stops lighting it. */
private const val GROUND_GLOW_R = 4f

/** The flame's drawn strength: none once the run is over, whatever the last frame held. */
private fun burn(f: CarFrame): Float = if (f.run == 0 && f.boostK.isFinite()) f.boostK.coerceIn(0f, 1f) else 0f

/** Flame length (m) this frame: flicker off simulated time, so a hold freezes it. */
private fun flameLen(art: CarArt, f: CarFrame, k: Float): Float {
    val t = f.simS
    val flicker = 0.10f * sin(t * 61f) + 0.06f * sin(t * 37f + 1.3f)
    val age = f.boostAgeS
    val u = if (age >= 0f && age < BURST_S) 1f - age / BURST_S else 0f
    return art.halfLen * FLAME_LEN * k * (1f + flicker) * (1f + BURST_GAIN * u * u)
}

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
    // Nitro burns the plume clean: the flame takes over from the smoke.
    val clean = 1f - burn(f)
    if (f.run != 0 || load <= 0.02f || clean <= 0.02f || !art.fitted) return
    art.aimExhaust(f)
    val eject = PUFF_EJECT_MS * (0.4f + 0.6f * load)
    for (i in 0 until PUFFS) {
        // Puffs march outward as the phase advances, and recycle at the end.
        val u = ((f.exhaustPhase - floor(f.exhaustPhase)) + i) / PUFFS
        val age = u * PUFF_LIFE_S
        // Three terms: car motion since the puff left, throw along the pipe, and buoyancy.
        val px = art.mouthX - f.speedMs * PUFF_TRAIL * age + art.ejectX * eject * age
        val py = art.mouthY + art.ejectY * eject * age + PUFF_RISE_MS * age
        val rM = PUFF_R0_M + (PUFF_R1_M - PUFF_R0_M) * u
        // Fades faster than it grows, so the plume tapers.
        val fade = (1f - u) * (1f - u)
        val alpha = PUFF_MAX_A * fade * (0.35f + 0.65f * load) * clean
        if (alpha <= 0.004f) continue
        val cx = (px - camLeft) * world
        val cy = floorPx - py * worldY
        val rx = rM * world
        val ry = rM * worldY
        drawOval(skin.smoke, topLeft = Offset(cx - rx, cy - ry), size = Size(2f * rx, 2f * ry), alpha = alpha)
    }
}

/** Drawn before the car, world space: the flame's light on the ground and its afterburn. */
internal fun DrawScope.drawNitroTrail(
    art: CarArt,
    f: CarFrame,
    skin: GameSkin,
    track: GameTrack,
    camLeft: Float,
    floorPx: Float,
    world: Float,
    worldY: Float,
) {
    val k = burn(f)
    if (k <= 0.01f || !art.fitted) return
    art.aimExhaust(f)
    val r = art.wheelRadius
    val len = flameLen(art, f, k)
    val midX = art.mouthX + art.ejectX * len * 0.5f
    val midY = art.mouthY + art.ejectY * len * 0.5f
    val g = track.groundAt(midX)
    if (g.isFinite()) {
        val near = (1f - (midY - g) / (GROUND_GLOW_R * r)).coerceIn(0f, 1f)
        glow(
            art.flameGlow, (midX - camLeft) * world, floorPx - g * worldY,
            r * 2.4f * world, r * 0.45f * worldY, k * near * (0.22f + 0.30f * skin.night01),
        )
    }
    // Starts where the flame thins, so the two read as one plume.
    val x0 = art.mouthX + art.ejectX * len * 0.6f
    val y0 = art.mouthY + art.ejectY * len * 0.6f
    val phase = f.simS * TRAIL_HZ
    val base = phase - floor(phase)
    for (i in 0 until TRAIL_PUFFS) {
        val u = (base + i) / TRAIL_PUFFS
        val age = u * TRAIL_S
        val px = x0 - f.speedMs * TRAIL_DRAG * age + art.ejectX * TRAIL_EJECT_MS * age
        val py = y0 + art.ejectY * TRAIL_EJECT_MS * age
        val fade = (1f - u) * (1f - u)
        val alpha = 0.55f * k * fade
        if (alpha <= 0.004f) continue
        // Cools as it ages: flame, then the bottle's red, then smoke.
        val color = if (u < 0.4f) mix(skin.flame, skin.nitro, u / 0.4f) else mix(skin.nitro, skin.smoke, (u - 0.4f) / 0.6f)
        val rM = r * (0.28f + 0.70f * u)
        val cx = (px - camLeft) * world
        val cy = floorPx - py * worldY
        val rx = rM * world
        val ry = rM * worldY
        drawOval(color, topLeft = Offset(cx - rx, cy - ry), size = Size(2f * rx, 2f * ry), alpha = alpha)
    }
}

/** In the body's transform, under the tailpipe: halo, three nested tongues, beads, the ring. */
internal fun DrawScope.drawFlame(art: CarArt, f: CarFrame, skin: GameSkin) {
    val k = burn(f)
    if (k <= 0.01f) return
    val r = art.wheelRadius
    val t = f.simS
    val len = flameLen(art, f, k)
    val wid = r * FLAME_W * (0.8f + 0.2f * k) * (1f + 0.08f * sin(t * 53f + 0.7f))
    val ex = art.exhaustX
    val ey = art.exhaustY
    val halo = r * (1.1f + 0.6f * skin.night01)
    glow(art.flameGlow, ex, ey, halo, halo, 0.5f * k)
    val canvas = drawContext.canvas
    canvas.save()
    canvas.translate(ex, ey)
    canvas.rotate(art.exhaustDeg)
    canvas.scale(len, wid)
    drawPath(art.flame, art.flameOuter, alpha = 0.75f * k)
    canvas.save()
    canvas.scale(0.78f, 0.64f)
    drawPath(art.flame, art.flameMid, alpha = k)
    canvas.scale(0.62f, 0.52f)
    drawPath(art.flame, art.flameCore, alpha = k)
    canvas.restore()
    // Shock beads past the core, pulsing out of step with one another.
    for (i in 0..2) {
        val x = 0.46f + 0.13f * i
        val pulse = 0.6f + 0.4f * sin(t * 43f + i * 2.1f)
        val h = 0.34f * (1f - x)
        drawOval(
            skin.flameCore, Offset(x - 0.03f, -h), Size(0.06f, 2f * h),
            alpha = (0.8f * k * pulse * (1f - x)).coerceIn(0f, 1f),
        )
    }
    canvas.restore()
    val age = f.boostAgeS
    if (age >= 0f && age < BURST_S) {
        val u = age / BURST_S
        drawCircle(
            skin.flameCore, r * (0.3f + 1.5f * u), Offset(ex, ey),
            alpha = (1f - u) * (1f - u), style = art.ringStroke,
        )
    }
}

/** Drawn after the car, world space: streaks thrown back off the pipe as the nitro lights. */
internal fun DrawScope.drawNitroSparks(
    art: CarArt,
    f: CarFrame,
    skin: GameSkin,
    camLeft: Float,
    floorPx: Float,
    world: Float,
    worldY: Float,
) {
    val t = f.boostAgeS
    if (f.run != 0 || !(t >= 0f) || t > NOS_SPARK_S || !art.fitted) return
    art.aimExhaust(f)
    val alpha = 1f - t / NOS_SPARK_S
    val w = (art.wheelRadius * 0.05f * worldY).coerceAtLeast(1f)
    for (i in 0 until NOS_SPARKS) {
        // A hashed cone about the pipe's own direction.
        val a = (hash01(i * 7 + 5) - 0.5f) * NOS_SPREAD
        val dx = cos(a) * art.ejectX - sin(a) * art.ejectY
        val dy = sin(a) * art.ejectX + cos(a) * art.ejectY
        val v = NOS_SPARK_MS * (0.5f + 0.5f * hash01(i * 11 + 3))
        val x0 = art.mouthX + dx * v * t
        val y0 = art.mouthY + dy * v * t - 0.5f * NOS_SPARK_G * t * t
        val x1 = x0 - dx * v * NOS_SPARK_TAIL_S
        val y1 = y0 - (dy * v - NOS_SPARK_G * t) * NOS_SPARK_TAIL_S
        drawLine(
            skin.flameCore,
            Offset((x0 - camLeft) * world, floorPx - y0 * worldY),
            Offset((x1 - camLeft) * world, floorPx - y1 * worldY),
            strokeWidth = w,
            cap = StrokeCap.Round,
            alpha = alpha,
        )
    }
}
