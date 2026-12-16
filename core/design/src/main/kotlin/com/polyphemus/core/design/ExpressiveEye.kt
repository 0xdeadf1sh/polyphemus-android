package com.polyphemus.core.design

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

/** The eye acting [mood], easing from whatever it was doing. */
@Composable
fun ExpressiveEye(
    mood: EyeMood,
    description: String,
    modifier: Modifier = Modifier,
    /** 0 is neutral, 1 the mood in full. */
    strength: Float = 1f,
    /** Each axis -1..1: where to look instead, at an object it is reading. */
    look: Offset? = null,
    /** Below 1 it is half assembled: brackets, then iris, then scan lines, then the lid. */
    built: Float = 1f,
) {
    val cs = MaterialTheme.colorScheme
    val brackets = remember { EyeBrackets() }
    val animated = LocalAnimationsEnabled.current
    val target = EyeMood.NEUTRAL.pose.toward(mood.pose, strength.coerceIn(0f, 1.3f)).let { p ->
        if (look == null) {
            p
        } else {
            p.copy(gazeX = look.x.coerceIn(-1f, 1f) * 4f, gazeY = look.y.coerceIn(-1f, 1f) * 2.8f, wander = 0.2f)
        }
    }
    val goal by rememberUpdatedState(target)
    val goalBuilt by rememberUpdatedState(built)
    val motion = remember { EyeMotion(target, built) }
    val frame = remember { mutableLongStateOf(0L) }
    if (animated) {
        LaunchedEffect(Unit) {
            while (true) withFrameNanos { now ->
                motion.step(now, goal, goalBuilt)
                frame.longValue = now
            }
        }
    } else {
        SideEffect {
            motion.settle(target, built)
            frame.longValue++
        }
    }
    Canvas(modifier.semantics { contentDescription = description }) {
        // Read here alone, so a frame redraws the eye and recomposes nothing.
        frame.longValue
        val unit = size.minDimension / GRID
        translate((size.width - size.minDimension) / 2, (size.height - size.minDimension) / 2) {
            scale(unit, unit, pivot = Offset.Zero) {
                drawExpressive(brackets, motion, lerp(cs.primary, cs.error, motion.pose.alarm.coerceIn(0f, 1f)))
            }
        }
    }
}

/** Follows its goal by exponential easing, so a change half-way never jumps. */
private class EyeMotion(pose: EyePose, built: Float) {
    var pose = pose
        private set
    var built = built
        private set
    var t = 0f
        private set

    /** Phases are summed, not computed from the time: their speeds change with the mood. */
    var breath = 0f
        private set
    var scan = 0f
        private set
    var gaze = Offset(pose.gazeX, pose.gazeY)
        private set
    private var drift = Offset.Zero
    private var nextDrift = 0f
    private var nextBlink = 2f
    private var blinkAt = -1f
    private var seed = 7
    private var last = 0L

    fun settle(p: EyePose, b: Float) {
        pose = p
        built = b
        gaze = Offset(p.gazeX, p.gazeY)
    }

    fun step(now: Long, goal: EyePose, goalBuilt: Float) {
        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.1f)
        last = now
        t += dt
        pose = pose.toward(goal, 1f - exp(-dt * 7f))
        built += (goalBuilt - built) * (1f - exp(-dt * 3.5f))
        breath += dt / pose.breathS
        scan = (scan + dt * pose.scan) % SCAN_PITCH
        if (t >= nextDrift) {
            nextDrift = t + goal.wanderS * (0.6f + random() * 0.8f)
            drift = Offset((random() - 0.5f) * 2f, (random() - 0.5f) * 0.9f)
        }
        val want = Offset(pose.gazeX, pose.gazeY) + drift * pose.wander
        gaze += (want - gaze) * (1f - exp(-dt * 9f))
        // A long wait set by the last mood must not hold over into this one.
        nextBlink = minOf(nextBlink, t + goal.blinkS * 1.5f)
        if (t >= nextBlink) {
            blinkAt = t
            nextBlink = t + BLINK_S + goal.blinkS * (0.5f + random())
        }
    }

    /** 1 open, near 0 in the middle of a blink. */
    val open: Float
        get() {
            val d = t - blinkAt
            return if (blinkAt >= 0f && d in 0f..BLINK_S) 1f - 0.94f * sin(PI.toFloat() * d / BLINK_S) else 1f
        }

    private fun random(): Float {
        seed = seed * 1_103_515_245 + 12_345
        return ((seed ushr 8) and 0xFFFF) / 65_536f
    }
}

private fun DrawScope.drawExpressive(brackets: EyeBrackets, m: EyeMotion, line: Color) {
    val p = m.pose
    val breath = 0.5f + 0.5f * sin(m.breath * TAU)
    val jitter = if (p.shake > 0.01f) Offset(sin(m.t * 71f), sin(m.t * 83f)) * p.shake else Offset.Zero
    val hop = -abs(sin(m.t * 5.5f)) * p.bounce
    val frame = part(m.built, 0f, 0.35f)
    val ball = part(m.built, 0.3f, 0.6f)
    val lines = part(m.built, 0.55f, 0.85f)
    val lid = part(m.built, 0.8f, 1f)
    fun tint(alpha: Float) = line.copy(alpha = (alpha * p.glow).coerceIn(0f, 1f))

    withTransform({
        translate(jitter.x, jitter.y)
        rotate(p.bracketTilt, CENTRE)
        val s = p.bracketScale + 0.012f * breath
        scale(s, s, CENTRE)
    }) { brackets.draw(this, frame, tint(0.55f + 0.45f * breath)) }
    if (ball <= 0f) return
    val open = m.open * (0.04f + 0.96f * lid)
    val outline = lidPath(p.upper * open, p.lower * open, p.brow * open)
    translate(jitter.x, jitter.y + hop) {
        drawPath(outline, tint((0.12f + 0.2f * breath) * ball), style = Stroke(4f, join = StrokeJoin.Round))
        drawPath(outline, tint(ball), style = Stroke(1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        if (lid < 0.05f) {
            // Still being assembled: the iris is drawn whole, so it can be seen forming.
            scanLines(m.scan, tint(0.4f * lines * (1f - part(m.built, 0.75f, 0.8f))))
            iris(m, ball, tint(0.8f * ball * (if (m.built < 0.8f) 1f else 0f)))
        } else {
            clipPath(outline) {
                scanLines(m.scan, tint(p.scanGlow * lines))
                iris(m, ball, tint(ball))
            }
        }
    }
}

private fun DrawScope.iris(m: EyeMotion, ball: Float, color: Color) {
    val r = 5.2f * m.pose.iris * ball
    if (r < 0.1f || color.alpha <= 0.01f) return
    val c = CENTRE + m.gaze
    val w = 0.9f * m.pose.slit * m.pose.iris * ball
    val h = r * 0.85f
    drawPath(
        Path().apply {
            fillType = PathFillType.EvenOdd
            addOval(Rect(c, r))
            addOval(Rect(c.x - w, c.y - h, c.x + w, c.y + h))
        },
        color,
    )
}

private fun DrawScope.scanLines(phase: Float, color: Color) {
    if (color.alpha <= 0.01f) return
    var y = 6f - phase
    while (y < 27f) {
        drawLine(color, Offset(2f, y), Offset(30f, y), strokeWidth = 0.9f)
        y += SCAN_PITCH
    }
}

/** At rest this is the hexagon of [PolyphemusEye]; moods move its two flat edges. */
private fun lidPath(upper: Float, lower: Float, brow: Float): Path = Path().apply {
    moveTo(2f, 16f)
    lineTo(9f, 16f - 7f * upper + brow)
    lineTo(23f, 16f - 7f * upper - brow)
    lineTo(30f, 16f)
    lineTo(23f, 16f + 7f * lower)
    lineTo(9f, 16f + 7f * lower)
    close()
}

/** The four corners, drawn one after another while the eye is assembled. */
private class EyeBrackets {
    private val measures = listOf(
        listOf(Offset(1f, 4f), Offset(1f, 1f), Offset(5f, 1f)),
        listOf(Offset(27f, 1f), Offset(31f, 1f), Offset(31f, 5f)),
        listOf(Offset(31f, 28f), Offset(31f, 31f), Offset(27f, 31f)),
        listOf(Offset(5f, 31f), Offset(1f, 31f), Offset(1f, 28f)),
    ).map { pts ->
        val corner = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            pts.drop(1).forEach { lineTo(it.x, it.y) }
        }
        PathMeasure().apply { setPath(corner, false) }
    }
    private val piece = Path()

    fun draw(scope: DrawScope, shown: Float, color: Color) = measures.forEachIndexed { i, pm ->
        val own = (shown * measures.size - i).coerceIn(0f, 1f)
        if (own > 0f) {
            piece.reset()
            pm.getSegment(0f, pm.length * own, piece, true)
            scope.drawPath(piece, color, style = Stroke(1.4f))
        }
    }
}

private fun part(built: Float, from: Float, to: Float): Float = ((built - from) / (to - from)).coerceIn(0f, 1f)

private const val GRID = 32f
private val CENTRE = Offset(16f, 16f)
private const val TAU = (2 * PI).toFloat()
private const val BLINK_S = 0.26f
private const val SCAN_PITCH = 2f
