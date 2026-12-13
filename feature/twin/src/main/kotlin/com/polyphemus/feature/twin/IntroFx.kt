package com.polyphemus.feature.twin

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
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
    val beat: Int,
    /** The findings the analysis beat calls out, head to waist. */
    val labels: List<String>,
    val cm: Float,
    val kg: Float,
    val blocked: Boolean,
)

/** Text resolves left to right out of scrambled hex, once per new [text]. */
@Composable
internal fun DecodeText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    wrap: Boolean = false,
    align: TextAlign? = null,
) {
    val animate = LocalAnimationsEnabled.current
    val shown = remember { Animatable(0f) }
    LaunchedEffect(text) {
        if (!animate) {
            shown.snapTo(1f)
            return@LaunchedEffect
        }
        shown.snapTo(0f)
        shown.animateTo(1f, tween((200 + text.length * 22).coerceAtMost(if (wrap) 1500 else 720), easing = LinearEasing))
    }
    if (!wrap) {
        Text(scrambled(text, shown.value), modifier, style = style, color = color, maxLines = 1, softWrap = false)
        return
    }
    Box(modifier) {
        // The whole text holds the room, so the lines under it never move while it resolves.
        Text(text, style = style, color = Color.Transparent, textAlign = align)
        Text(scrambled(text, shown.value), style = style, color = color, textAlign = align)
    }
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

/** A start-up log typed out line by line; [since] is seconds since it began. */
@Composable
internal fun BootLog(since: () -> Float, modifier: Modifier = Modifier) {
    val typed by remember { derivedStateOf { (since() * BOOT_CPS).toInt() } }
    val style = TextStyle(fontFamily = LocalPolyphemusFonts.current.mono, fontSize = 11.sp, lineHeight = 17.sp)
    val color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)
    Column(modifier) {
        var before = 0
        BOOT_LINES.forEach { line ->
            val n = (typed - before).coerceIn(0, line.length)
            before += line.length
            if (n > 0) Text(if (n < line.length) line.substring(0, n) + "_" else line, style = style, color = color)
        }
    }
}

/** A tape of unit ticks under a fixed needle; a drag slides the tape, one tick per unit. */
@Composable
internal fun Dial(
    value: Float,
    min: Float,
    max: Float,
    onChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val haptics = rememberPolyphemusHaptics()
    val current by rememberUpdatedState(value)
    val done by rememberUpdatedState(onDone)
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
    Canvas(modifier.fillMaxWidth().height(76.dp).draggable(drag, Orientation.Horizontal, onDragStopped = { done() })) {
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

/** The corner brackets and the slow scan line alone, for the start-up screen. */
@Composable
internal fun IntroFrame(now: () -> Float, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme.primary
    Canvas(modifier) { frame(now(), c) }
}

/** The intro's overlay, in the twin view's own pixels; [now] and [since] are seconds. */
@Composable
internal fun IntroHud(hud: HudState, stage: TwinStage, now: () -> Float, since: () -> Float, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val mono = LocalPolyphemusFonts.current.mono
    val small = TextStyle(color = cs.primary, fontFamily = mono, fontSize = 11.sp)
    val tag = TextStyle(color = cs.secondary, fontFamily = mono, fontSize = 15.sp)
    val hex = remember(mono) {
        val style = TextStyle(fontFamily = mono, fontSize = 13.sp)
        GLYPHS.map { measurer.measure(it.toString(), style) }
    }
    val ink = Ink(cs.primary, cs.secondary, cs.error)
    Canvas(modifier) {
        val t = now()
        val u = since()
        frame(t, cs.primary)
        if (hud.step == IntroStep.PITCH) {
            pitch(hud.beat, t, u, ink, hex)
            return@Canvas
        }
        if (hud.step == IntroStep.FEATURES && hud.beat == FEATURE_FORECAST) {
            forecast(t, u, ink)
            return@Canvas
        }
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
            IntroStep.SCAN -> reticle(probe, bodyPx * 0.1f, t, reveal, if (hud.blocked) cs.error else cs.secondary)
            IntroStep.FEATURES -> when (hud.beat) {
                FEATURE_ANALYSIS -> hud.labels.forEachIndexed { i, label ->
                    val own = u - 0.3f - i * FINDING_GAP_S
                    if (own <= 0f) return@forEachIndexed
                    val at = Offset(floor.x + (crown.x - floor.x) * FINDING_AT[i], floor.y - bodyPx * FINDING_AT[i])
                    val text = scrambled(label, ((own - 0.4f) / 0.7f).coerceIn(0f, 1f))
                    callout(at, text, (own / 0.4f).coerceIn(0f, 1f), i % 2 == 0, cs.secondary, measurer, tag)
                }
                FEATURE_SCAN -> reticle(probe, bodyPx * 0.1f, t, reveal, cs.secondary)
                else -> Unit
            }
            else -> Unit
        }
    }
}

private class Ink(val line: Color, val accent: Color, val bad: Color)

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

private fun DrawScope.callout(
    anchor: Offset,
    text: String,
    reveal: Float,
    right: Boolean,
    c: Color,
    measurer: TextMeasurer,
    tag: TextStyle,
) {
    val dir = if (right) 1f else -1f
    val elbow = Offset(anchor.x + dir * 40.dp.toPx() * reveal, anchor.y - 26.dp.toPx() * reveal)
    val end = Offset(elbow.x + dir * 26.dp.toPx() * reveal, elbow.y)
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

/** Three beats: a phone holding a heartbeat, a server that reads it, a server that cannot. */
private fun DrawScope.pitch(beat: Int, t: Float, u: Float, ink: Ink, hex: List<TextLayoutResult>) {
    val cy = size.height * 0.31f
    val away = if (beat == 0) 0f else if (beat == 1) ease((u / 0.8f).coerceIn(0f, 1f)) else 1f
    val phone = Offset(size.width * (0.5f - 0.24f * away), cy)
    val server = Offset(size.width * 0.77f, cy)
    val enter = if (beat == 0) ease((u / 0.7f).coerceIn(0f, 1f)) else 1f
    val pw = 50.dp.toPx() * (1.25f - 0.25f * away)
    val ph = pw * 1.75f
    val s = if (beat == 2) u % SEAL_S else 0f
    val out = ((s - 0.5f) / 1.7f).coerceIn(0f, 1f)
    val back = ((s - 4f) / 1.4f).coerceIn(0f, 1f)
    val busy = beat == 2 && out >= 1f && back <= 0f
    val opened = beat == 2 && back >= 1f
    val fade = if (beat == 2) 1f - ((s - (SEAL_S - 0.4f)) / 0.4f).coerceIn(0f, 1f) else 1f

    drawRoundRect(
        ink.line.copy(alpha = 0.9f * enter),
        topLeft = Offset(phone.x - pw, phone.y - ph),
        size = Size(pw * 2f, ph * 2f),
        cornerRadius = CornerRadius(10.dp.toPx()),
        style = Stroke(1.5.dp.toPx()),
    )
    drawLine(
        ink.line.copy(alpha = 0.6f * enter),
        Offset(phone.x - pw * 0.25f, phone.y - ph + 7.dp.toPx()),
        Offset(phone.x + pw * 0.25f, phone.y - ph + 7.dp.toPx()),
        strokeWidth = 2.dp.toPx(),
        cap = StrokeCap.Round,
    )
    pulseTrace(Offset(phone.x, phone.y - ph * 0.28f), pw * 0.8f, ph * 0.3f, t, ink.line.copy(alpha = enter))
    for (k in 0 until 3) {
        val y = phone.y + ph * (0.3f + k * 0.17f)
        val x = phone.x - pw * 0.75f
        val len = pw * (1.5f - k * 0.35f)
        if (opened) {
            drawLine(ink.accent.copy(alpha = fade), Offset(x, y), Offset(x + len, y), strokeWidth = 4.dp.toPx())
        } else {
            drawLine(ink.line.copy(alpha = 0.3f * enter), Offset(x, y), Offset(x + len, y), strokeWidth = 2.dp.toPx())
        }
    }
    if (opened) {
        val grow = 14.dp.toPx() * ((s - 5.4f) / 0.8f).coerceIn(0f, 1f)
        drawRoundRect(
            ink.accent.copy(alpha = (1f - grow / 14.dp.toPx()) * 0.8f),
            topLeft = Offset(phone.x - pw - grow, phone.y - ph - grow),
            size = Size((pw + grow) * 2f, (ph + grow) * 2f),
            cornerRadius = CornerRadius(14.dp.toPx()),
            style = Stroke(2.dp.toPx()),
        )
    }
    if (beat == 0) return

    val box = 36.dp.toPx()
    val shown = away
    val reads = beat == 1
    val tone = if (reads) ink.bad else if (busy) ink.accent else ink.line
    drawRoundRect(
        tone.copy(alpha = 0.9f * shown),
        topLeft = Offset(server.x - box, server.y - box),
        size = Size(box * 2f, box * 2f),
        cornerRadius = CornerRadius(4.dp.toPx()),
        style = Stroke(1.5.dp.toPx()),
    )
    eye(Offset(server.x, server.y - box * 0.3f), box * 0.5f, reads, tone.copy(alpha = shown))
    if (reads) {
        // The server holds a copy of what it was sent: it has read it.
        val seen = ((u - 1.6f) / 0.9f).coerceIn(0f, 1f)
        pulseTrace(Offset(server.x, server.y + box * 0.5f), box * 0.75f, box * 0.32f, t, ink.bad.copy(alpha = seen))
    } else if (out > 0.6f) {
        for (k in 0 until 4) {
            val g = hex[(introHash(k, (t * if (busy) 14f else 3f).toInt()) * hex.size).toInt().coerceIn(0, hex.size - 1)]
            val x = server.x + (k - 1.5f) * 13.dp.toPx()
            drawText(g, color = tone, topLeft = Offset(x - g.size.width / 2f, server.y + box * 0.5f - g.size.height / 2f), alpha = fade)
        }
    }
    if (busy) {
        rotate(t * 90f, server) {
            drawCircle(
                ink.accent.copy(alpha = 0.7f),
                box * 1.4f,
                server,
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx(), 9.dp.toPx()))),
            )
        }
    }

    val from = phone.x + pw + 6.dp.toPx()
    val to = server.x - box - 6.dp.toPx()
    drawLine(ink.line.copy(alpha = 0.25f * shown), Offset(from, cy), Offset(to, cy), strokeWidth = 1.dp.toPx())
    if (shown < 1f) return
    if (reads) {
        for (n in 0 until PACKETS) {
            val q = (t * 0.45f + n / PACKETS.toFloat()) % 1f
            drawCircle(ink.line.copy(alpha = sin(q * 3.1416f)), 3.dp.toPx(), Offset(from + (to - from) * q, cy))
        }
        return
    }
    // The lock every packet passes on its way out.
    val gate = from + 10.dp.toPx()
    drawLine(ink.accent, Offset(gate, cy - 12.dp.toPx()), Offset(gate, cy + 12.dp.toPx()), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    val going = out > 0f && out < 1f
    val coming = back > 0f && back < 1f
    if (!going && !coming) return
    for (n in 0 until PACKETS) {
        val k = if (going) out else back
        val q = (k * 1.5f - n * 0.08f).coerceIn(0f, 1f)
        if (q <= 0f || q >= 1f) continue
        val x = if (going) from + (to - from) * ease(q) else to - (to - from) * ease(q)
        if (going && x < gate) {
            drawCircle(ink.line, 3.dp.toPx(), Offset(x, cy))
        } else {
            val g = hex[(introHash(n, (t * 10f).toInt()) * hex.size).toInt().coerceIn(0, hex.size - 1)]
            drawText(g, color = if (going) ink.line else ink.accent, topLeft = Offset(x - g.size.width / 2f, cy - g.size.height / 2f))
        }
    }
}

/** A heartbeat trace running right to left through a box [halfW] by [amp] around [centre]. */
private fun DrawScope.pulseTrace(centre: Offset, halfW: Float, amp: Float, t: Float, c: Color) {
    if (c.alpha <= 0f) return
    val path = Path()
    for (i in 0..TRACE_N) {
        val f = i / TRACE_N.toFloat()
        val x = centre.x - halfW + f * halfW * 2f
        val y = centre.y - amp * beatShape((f * 1.6f + t * 0.7f) % 1f)
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    drawPath(path, c, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** One heartbeat over 0..1: a small wave, the spike and its dip, a slow wave, then flat. */
private fun beatShape(p: Float): Float {
    for (i in 1 until BEAT_X.size) {
        if (p <= BEAT_X[i]) {
            val k = (p - BEAT_X[i - 1]) / (BEAT_X[i] - BEAT_X[i - 1])
            return BEAT_Y[i - 1] + (BEAT_Y[i] - BEAT_Y[i - 1]) * k
        }
    }
    return 0f
}

/** An eye [half] wide each side of [centre]: open with a pupil, or shut with lashes. */
private fun DrawScope.eye(centre: Offset, half: Float, open: Boolean, c: Color) {
    val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
    val lid = Size(half * 2f, half * 1.5f)
    // The lower lid: the bottom of an oval that sits above the centre.
    drawArc(c, 20f, 140f, false, Offset(centre.x - half, centre.y - half * 1.1f), lid, style = stroke)
    if (open) {
        drawArc(c, 200f, 140f, false, Offset(centre.x - half, centre.y - half * 0.4f), lid, style = stroke)
        drawCircle(c, half * 0.26f, centre)
        return
    }
    for (k in -2..2) {
        val x = centre.x + k * half * 0.36f
        val y = centre.y + half * (0.38f - abs(k) * 0.07f)
        drawLine(c, Offset(x, y), Offset(x + k * 1.5.dp.toPx(), y + half * 0.32f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
    }
}

/** A glucose trace drawn in from the left, then its forecast fanning out past now. */
private fun DrawScope.forecast(t: Float, u: Float, ink: Ink) {
    val left = 34.dp.toPx()
    val right = size.width - 34.dp.toPx()
    val mid = size.height * 0.34f
    val amp = size.height * 0.09f
    val nowAt = 0.58f
    val drawn = ease((u / 1.4f).coerceIn(0f, 1f))
    val fan = ease(((u - 1.4f) / 1.1f).coerceIn(0f, 1f))
    val dots = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 6.dp.toPx()))
    for (k in -1..1 step 2) {
        val y = mid + k * amp * 1.5f
        drawLine(ink.line.copy(alpha = 0.3f), Offset(left, y), Offset(right, y), strokeWidth = 1.dp.toPx(), pathEffect = dots)
    }
    fun x(f: Float) = left + (right - left) * f
    fun level(f: Float) = mid - amp * (0.75f * sin(f * 5.2f + 0.6f) + 0.35f * sin(f * 11f))
    val past = Path()
    val steps = 60
    for (i in 0..(drawn * steps).toInt()) {
        val f = i / steps.toFloat() * nowAt
        if (i == 0) past.moveTo(x(f), level(f)) else past.lineTo(x(f), level(f))
    }
    drawPath(past, ink.line, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (drawn < 1f) return
    val at = Offset(x(nowAt), level(nowAt))
    drawLine(ink.line.copy(alpha = 0.4f), Offset(at.x, mid - amp * 2f), Offset(at.x, mid + amp * 2f), strokeWidth = 1.dp.toPx())
    drawCircle(ink.accent, 4.dp.toPx(), at)
    drawCircle(ink.accent.copy(alpha = 0.3f), (8f + 3f * sin(t * 4f)).dp.toPx(), at)
    val ahead = 40
    val reach = (fan * ahead).toInt()
    if (reach < 1) return
    val band = Path()
    val line = Path()
    line.moveTo(at.x, at.y)
    band.moveTo(at.x, at.y)
    for (i in 1..reach) {
        val g = i / ahead.toFloat()
        val f = nowAt + g * (1f - nowAt)
        line.lineTo(x(f), level(f))
        band.lineTo(x(f), level(f) - amp * 0.9f * g)
    }
    for (i in reach downTo 1) {
        val g = i / ahead.toFloat()
        val f = nowAt + g * (1f - nowAt)
        band.lineTo(x(f), level(f) + amp * 0.9f * g)
    }
    band.close()
    drawPath(band, ink.accent.copy(alpha = 0.16f))
    val dash = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 6.dp.toPx()))
    drawPath(line, ink.accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, pathEffect = dash))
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
private const val PACKETS = 6
private const val TRACE_N = 56

/** One round of the sealed exchange: out, computed on, back, opened. */
private const val SEAL_S = 6.8f

private val BEAT_X = floatArrayOf(0f, 0.08f, 0.13f, 0.18f, 0.22f, 0.25f, 0.29f, 0.33f, 0.42f, 0.5f, 0.58f, 1f)
private val BEAT_Y = floatArrayOf(0f, 0f, 0.16f, 0f, -0.18f, 1f, -0.38f, 0f, 0f, 0.26f, 0f, 0f)

private const val BOOT_CPS = 70f
private val BOOT_LINES = listOf(
    "> CORE ......... OK",
    "> OPTICS ....... OK",
    "> CIPHER ....... OK",
    "> KEYS ......... LOCAL",
    "> TWIN ......... OK",
)

/** Seconds the start-up log takes to type out. */
internal val BOOT_LOG_S = BOOT_LINES.sumOf { it.length } / BOOT_CPS

internal const val FEATURE_ANALYSIS = 0
internal const val FEATURE_SCAN = 1
internal const val FEATURE_TWIN = 2
internal const val FEATURE_FORECAST = 3

/** Where each finding is called out, as a share of stature, and the gap between them. */
private val FINDING_AT = floatArrayOf(0.935f, 0.72f, 0.55f)
private const val FINDING_GAP_S = 0.55f

/** The middle of the face, as a share of stature. */
internal const val FACE_AT = 0.935f
