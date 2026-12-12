package com.polyphemus.feature.twin

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.LocalAnimationsEnabled
import com.polyphemus.core.design.LocalPolyphemusFonts
import com.polyphemus.core.design.rememberPolyphemusHaptics
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

/** What the overlay draws this frame; lengths in the unit the trait is stored in. */
internal class HudState(
    val step: IntroStep,
    val layer: Int,
    val label: String,
    val cm: Float,
    val kg: Float,
    val blocked: Boolean,
)

/** Text resolves left to right out of scrambled hex, once per new [text]. */
@Composable
internal fun DecodeText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
    val animate = LocalAnimationsEnabled.current
    val shown = remember { Animatable(0f) }
    LaunchedEffect(text) {
        if (!animate) {
            shown.snapTo(1f)
            return@LaunchedEffect
        }
        shown.snapTo(0f)
        shown.animateTo(1f, tween((200 + text.length * 26).coerceAtMost(720), easing = LinearEasing))
    }
    Text(scrambled(text, shown.value), modifier, style = style, color = color, maxLines = 1, softWrap = false)
}

/** [text] up to share [p], then up to three glyphs of noise where the next letters will be. */
internal fun scrambled(text: String, p: Float): String {
    if (p >= 1f) return text
    val n = (p * text.length).toInt().coerceIn(0, text.length)
    val seed = (p * 64f).toInt()
    return buildString {
        append(text, 0, n)
        repeat(minOf(text.length - n, 3)) { k ->
            append(if (text[n + k] == ' ') ' ' else GLYPHS[(introHash(seed, k) * GLYPHS.length).toInt().coerceIn(0, GLYPHS.length - 1)])
        }
    }
}

/** A tape of unit ticks under a fixed needle; a drag slides the tape, one tick per unit. */
@Composable
internal fun Dial(value: Float, min: Float, max: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val haptics = rememberPolyphemusHaptics()
    val current by rememberUpdatedState(value)
    val measurer = rememberTextMeasurer(cacheSize = 24)
    val label = TextStyle(color = cs.primary, fontFamily = LocalPolyphemusFonts.current.mono, fontSize = 11.sp)
    val unitPx = with(LocalDensity.current) { DIAL_UNIT.toPx() }
    val drag = rememberDraggableState { dx ->
        val next = (current - dx / unitPx).coerceIn(min, max)
        if (next.roundToInt() != current.roundToInt()) {
            haptics.perform(if (next <= min || next >= max) HapticEvent.EdgeStop else HapticEvent.ScrubTick)
        }
        onChange(next)
    }
    Canvas(modifier.fillMaxWidth().height(76.dp).draggable(drag, Orientation.Horizontal)) {
        val cx = size.width / 2f
        val base = size.height - 6.dp.toPx()
        val from = floor(value - cx / unitPx).toInt().coerceAtLeast(min.toInt())
        val to = ceil(value + cx / unitPx).toInt().coerceAtMost(max.toInt())
        for (u in from..to) {
            val x = cx + (u - value) * unitPx
            val fade = (1f - abs(x - cx) / cx).coerceIn(0f, 1f)
            val major = u % 10 == 0
            val h = (if (major) 26.dp else if (u % 5 == 0) 17.dp else 9.dp).toPx()
            drawLine(
                cs.primary.copy(alpha = fade * if (major) 0.95f else 0.45f),
                Offset(x, base - h),
                Offset(x, base),
                strokeWidth = (if (major) 2.dp else 1.dp).toPx(),
            )
            if (major) {
                val l = measurer.measure(u.toString(), label)
                drawText(l, topLeft = Offset(x - l.size.width / 2f, base - h - l.size.height - 2.dp.toPx()), alpha = fade * 0.8f)
            }
        }
        drawLine(cs.primary.copy(alpha = 0.3f), Offset(0f, base), Offset(size.width, base), strokeWidth = 1.dp.toPx())
        drawLine(cs.secondary, Offset(cx, 0f), Offset(cx, base), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawCircle(cs.secondary, 4.dp.toPx(), Offset(cx, base))
        drawCircle(cs.secondary.copy(alpha = 0.25f), 10.dp.toPx(), Offset(cx, base))
    }
}

/** The measuring overlay, in the twin view's own pixels; [now] and [since] are seconds. */
@Composable
internal fun IntroHud(hud: HudState, stage: TwinStage, now: () -> Float, since: () -> Float, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val mono = LocalPolyphemusFonts.current.mono
    val small = TextStyle(color = cs.primary, fontFamily = mono, fontSize = 11.sp)
    val tag = TextStyle(color = cs.secondary, fontFamily = mono, fontSize = 15.sp)
    val hex = remember(cs.primary, mono) {
        val style = TextStyle(color = cs.primary, fontFamily = mono, fontSize = 13.sp)
        GLYPHS.map { measurer.measure(it.toString(), style) }
    }
    Canvas(modifier) {
        val t = now()
        val u = since()
        frame(t, cs.primary)
        if (!stage.marked) return@Canvas
        val m = stage.marks
        val floor = Offset((m[0] * 0.5f + 0.5f) * size.width, (0.5f - m[1] * 0.5f) * size.height)
        val crown = Offset((m[2] * 0.5f + 0.5f) * size.width, (0.5f - m[3] * 0.5f) * size.height)
        val probe = Offset((m[4] * 0.5f + 0.5f) * size.width, (0.5f - m[5] * 0.5f) * size.height)
        val bodyPx = floor.y - crown.y
        val reveal = (u / 0.6f).coerceIn(0f, 1f)
        when (hud.step) {
            IntroStep.HEIGHT -> ruler(floor, crown, hud.cm, reveal, cs.primary, cs.secondary, measurer, small, tag)
            IntroStep.WEIGHT -> girth(probe, bodyPx, hud.kg, t, reveal, cs.primary, cs.secondary)
            IntroStep.AGE -> reticle(probe, bodyPx * 0.085f, t, reveal, cs.primary)
            IntroStep.SYSTEMS -> callout(probe, scrambled(hud.label, (u / 0.5f).coerceIn(0f, 1f)), reveal, cs.secondary, measurer, tag)
            IntroStep.PRIVACY -> cipher(probe, bodyPx * 0.085f, t, u, cs.primary, cs.secondary, hex)
            IntroStep.SCAN -> reticle(probe, bodyPx * 0.1f, t, reveal, if (hud.blocked) cs.error else cs.secondary)
            else -> Unit
        }
    }
}

/** Which caption the privacy loop is on, 0..2, or -1 before the first. */
internal fun cipherPhase(u: Float): Int {
    val c = u % CIPHER_S
    return when {
        c < 1.4f -> -1
        c < 3.2f -> 0
        c < 5.0f -> 1
        else -> 2
    }
}

private fun DrawScope.frame(t: Float, c: Color) {
    val inset = 14.dp.toPx()
    val arm = 22.dp.toPx()
    val w = 1.5.dp.toPx()
    val a = c.copy(alpha = 0.5f)
    for (sx in 0..1) for (sy in 0..1) {
        val x = if (sx == 0) inset else size.width - inset
        val y = if (sy == 0) inset else size.height - inset
        drawLine(a, Offset(x, y), Offset(x + if (sx == 0) arm else -arm, y), strokeWidth = w)
        drawLine(a, Offset(x, y), Offset(x, y + if (sy == 0) arm else -arm), strokeWidth = w)
    }
    val y = (t * 0.11f % 1f) * size.height
    drawRect(c.copy(alpha = 0.05f), Offset(0f, y), Size(size.width, 2.dp.toPx()))
}

private fun DrawScope.ruler(
    floor: Offset,
    crown: Offset,
    cm: Float,
    reveal: Float,
    c: Color,
    accent: Color,
    measurer: TextMeasurer,
    small: TextStyle,
    tag: TextStyle,
) {
    val bodyPx = floor.y - crown.y
    val x = (crown.x - bodyPx * 0.3f).coerceAtLeast(40.dp.toPx())
    val top = floor.y - bodyPx * reveal
    val w = 1.5.dp.toPx()
    drawLine(c, Offset(x, floor.y), Offset(x, top), strokeWidth = w)
    var mark = 0
    while (mark <= cm) {
        val y = floor.y - bodyPx * mark / cm
        if (y < top) break
        val long = mark % 50 == 0
        drawLine(c.copy(alpha = if (long) 0.9f else 0.5f), Offset(x, y), Offset(x - (if (long) 12.dp else 6.dp).toPx(), y), strokeWidth = w)
        if (long && mark > 0) {
            val l = measurer.measure(mark.toString(), small)
            drawText(l, topLeft = Offset(x - 16.dp.toPx() - l.size.width, y - l.size.height / 2f), alpha = 0.7f)
        }
        mark += 10
    }
    if (reveal < 1f) return
    val dash = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))
    drawLine(accent, Offset(x, crown.y), Offset(crown.x, crown.y), strokeWidth = w, pathEffect = dash)
    drawLine(accent, Offset(x - 8.dp.toPx(), crown.y), Offset(x + 8.dp.toPx(), crown.y), strokeWidth = 2.dp.toPx())
    val l = measurer.measure("${cm.roundToInt()} cm", tag)
    drawText(l, topLeft = Offset((x - 14.dp.toPx() - l.size.width).coerceAtLeast(4.dp.toPx()), crown.y - l.size.height / 2f))
}

private fun DrawScope.girth(centre: Offset, bodyPx: Float, kg: Float, t: Float, reveal: Float, c: Color, accent: Color) {
    val rx = bodyPx * (0.17f + (kg - 40f) / 110f * 0.12f) * (0.6f + 0.4f * reveal)
    for (k in 0 until 3) {
        val r = rx * (1f + k * 0.16f)
        val ry = r * 0.24f
        val phase = t * (if (k % 2 == 0) 26f else -18f)
        drawOval(
            (if (k == 1) accent else c).copy(alpha = (0.85f - k * 0.22f) * reveal),
            topLeft = Offset(centre.x - r, centre.y - ry),
            size = Size(r * 2f, ry * 2f),
            style = Stroke(
                (2f - k * 0.4f).dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf((14 + k * 8).dp.toPx(), (8 + k * 5).dp.toPx()), phase),
            ),
        )
    }
}

private fun DrawScope.reticle(centre: Offset, half: Float, t: Float, reveal: Float, c: Color) {
    val h = half * (1.5f - 0.5f * reveal) * (1f + 0.03f * sin(t * 3f))
    val arm = h * 0.35f
    val w = 2.dp.toPx()
    for (sx in -1..1 step 2) for (sy in -1..1 step 2) {
        val p = Offset(centre.x + sx * h, centre.y + sy * h)
        drawLine(c.copy(alpha = c.alpha * reveal), p, Offset(p.x - sx * arm, p.y), strokeWidth = w)
        drawLine(c.copy(alpha = c.alpha * reveal), p, Offset(p.x, p.y - sy * arm), strokeWidth = w)
    }
    rotate(t * 20f, centre) {
        drawCircle(
            c.copy(alpha = c.alpha * 0.35f * reveal),
            h * 1.25f,
            centre,
            style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 14.dp.toPx()))),
        )
    }
}

private fun DrawScope.callout(anchor: Offset, text: String, reveal: Float, c: Color, measurer: TextMeasurer, tag: TextStyle) {
    val right = anchor.x < size.width * 0.5f + 1f
    val dir = if (right) 1f else -1f
    val elbow = Offset(anchor.x + dir * 34.dp.toPx() * reveal, anchor.y - 34.dp.toPx() * reveal)
    val end = Offset(elbow.x + dir * 30.dp.toPx() * reveal, elbow.y)
    val w = 1.5.dp.toPx()
    drawCircle(c, 3.dp.toPx(), anchor)
    drawCircle(c.copy(alpha = 0.3f), 9.dp.toPx() * reveal, anchor)
    drawLine(c, anchor, elbow, strokeWidth = w)
    drawLine(c, elbow, end, strokeWidth = w)
    if (reveal < 1f || text.isEmpty()) return
    val l = measurer.measure(text, tag)
    val x = if (right) end.x + 8.dp.toPx() else end.x - 8.dp.toPx() - l.size.width
    drawText(l, topLeft = Offset(x.coerceIn(0f, size.width - l.size.width), end.y - l.size.height / 2f))
}

/** Loops: the face is sampled, sealed into hex, sent to a blind server, and opened back here. */
private fun DrawScope.cipher(face: Offset, half: Float, t: Float, u: Float, c: Color, accent: Color, hex: List<TextLayoutResult>) {
    val s = u % CIPHER_S
    val sample = (s / 1.4f).coerceIn(0f, 1f)
    val seal = ((s - 1.4f) / 0.9f).coerceIn(0f, 1f)
    val out = ((s - 2.6f) / 1.3f).coerceIn(0f, 1f)
    val back = ((s - 4.6f) / 1.3f).coerceIn(0f, 1f)
    val fade = 1f - ((s - (CIPHER_S - 0.5f)) / 0.5f).coerceIn(0f, 1f)
    reticle(face, half, t, 1f, c.copy(alpha = 0.8f * fade))

    val cols = 6
    val grid = half * 2f / (cols - 1)
    val cellW = 16.dp.toPx()
    val rowY = face.y + half * 1.5f
    val rowX = face.x - cellW * ROW / 2f
    for (i in 0 until ROW) {
        val gx = face.x - half + (i % cols) * grid
        val gy = face.y - half * 0.6f + (i / cols) * grid * 1.6f
        val lit = sample * ROW > i
        val home = Offset(rowX + (i + 0.5f) * cellW, rowY)
        val p = if (seal <= 0f) Offset(gx, gy) else Offset(gx + (home.x - gx) * ease(seal), gy + (home.y - gy) * ease(seal))
        if (lit && seal < 1f) drawCircle(c.copy(alpha = fade), 2.5.dp.toPx(), p)
    }
    if (seal >= 1f) {
        val opened = back >= 1f
        for (i in 0 until ROW) {
            val x = rowX + i * cellW
            if (opened) {
                val h = (6f + introHash(i, 9) * 18f).dp.toPx()
                drawRect(accent.copy(alpha = fade), Offset(x + 3.dp.toPx(), rowY + 10.dp.toPx() - h), Size(cellW - 6.dp.toPx(), h))
            } else {
                val g = hex[(introHash(i, (t * 12f).toInt()) * hex.size).toInt().coerceIn(0, hex.size - 1)]
                drawText(g, topLeft = Offset(x + (cellW - g.size.width) / 2f, rowY - g.size.height / 2f), alpha = fade)
            }
        }
        val pad = 6.dp.toPx()
        drawRoundRect(
            (if (opened) accent else c).copy(alpha = 0.7f * fade),
            topLeft = Offset(rowX - pad, rowY - 16.dp.toPx()),
            size = Size(cellW * ROW + pad * 2f, 32.dp.toPx()),
            cornerRadius = CornerRadius(3.dp.toPx()),
            style = Stroke(1.5.dp.toPx()),
        )
    }

    val box = 30.dp.toPx()
    val server = Offset(size.width - 58.dp.toPx(), (face.y - half * 2.6f).coerceAtLeast(96.dp.toPx()))
    val busy = out >= 1f && back <= 0f
    val shown = (seal * fade).coerceIn(0f, 1f)
    drawRoundRect(
        (if (busy) accent else c).copy(alpha = 0.85f * shown),
        topLeft = Offset(server.x - box, server.y - box),
        size = Size(box * 2f, box * 2f),
        cornerRadius = CornerRadius(4.dp.toPx()),
        style = Stroke(1.5.dp.toPx()),
    )
    // A shut eye: the server holds the data and sees none of it.
    val lid = box * 0.55f
    drawArc(
        c.copy(alpha = shown),
        startAngle = 20f,
        sweepAngle = 140f,
        useCenter = false,
        topLeft = Offset(server.x - lid, server.y - lid * 0.9f),
        size = Size(lid * 2f, lid * 1.2f),
        style = Stroke(2.dp.toPx(), cap = StrokeCap.Round),
    )
    for (k in -2..2) {
        val x = server.x + k * lid * 0.36f
        drawLine(c.copy(alpha = shown), Offset(x, server.y + lid * 0.32f), Offset(x + k * 1.5.dp.toPx(), server.y + lid * 0.62f), strokeWidth = 1.5.dp.toPx())
    }
    if (busy) {
        rotate(t * 90f, server) {
            drawCircle(
                accent.copy(alpha = 0.7f * fade),
                box * 1.35f,
                server,
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx(), 9.dp.toPx()))),
            )
        }
    }

    val start = Offset(rowX + cellW * ROW + 6.dp.toPx(), rowY)
    val bend = Offset(server.x, rowY)
    val stop = Offset(server.x, server.y + box)
    val wire = c.copy(alpha = 0.25f * shown)
    drawLine(wire, start, bend, strokeWidth = 1.dp.toPx())
    drawLine(wire, bend, stop, strokeWidth = 1.dp.toPx())
    val legA = bend.x - start.x
    val total = legA + (bend.y - stop.y)
    val moving = (out > 0f && out < 1f) || (back > 0f && back < 1f)
    if (moving && total > 0f) {
        val going = out < 1f
        val k = if (going) out else 1f - back
        for (n in 0 until PACKETS) {
            val q = (k * 1.4f - n * 0.07f).coerceIn(0f, 1f)
            if (q <= 0f || q >= 1f) continue
            val d = ease(q) * total
            val p = if (d < legA) Offset(start.x + d, start.y) else Offset(bend.x, bend.y - (d - legA))
            drawRect((if (going) c else accent).copy(alpha = fade), Offset(p.x - 3.dp.toPx(), p.y - 3.dp.toPx()), Size(6.dp.toPx(), 6.dp.toPx()))
        }
    }
}

private fun ease(x: Float): Float = x * x * (3f - 2f * x)

/** Deterministic 0..1 per (a, b), so noise changes on a beat rather than every frame. */
internal fun introHash(a: Int, b: Int): Float {
    var h = a * 374761393 + b * 668265263
    h = (h xor (h ushr 13)) * 1274126177
    return ((h xor (h ushr 16)) and 0xFFFFFF) / 16777215f
}

private const val GLYPHS = "0123456789abcdef"
private val DIAL_UNIT = 13.dp
private const val CIPHER_S = 7.4f
private const val ROW = 12
private const val PACKETS = 7

/** Heart, vessels, nerves, brain: where each callout lands, as a share of stature. */
internal val LAYER_AT = floatArrayOf(0.72f, 0.46f, 0.3f, 0.95f)

/** The middle of the face, as a share of stature. */
internal const val FACE_AT = 0.935f
