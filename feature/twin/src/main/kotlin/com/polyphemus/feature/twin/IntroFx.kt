package com.polyphemus.feature.twin

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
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
internal class HudState(val step: IntroStep, val cm: Float, val kg: Float, val blocked: Boolean)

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

/** The measuring overlay, in the twin view's own pixels; [now] and [since] are seconds. */
@Composable
internal fun IntroHud(hud: HudState, stage: TwinStage, now: () -> Float, since: () -> Float, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(cacheSize = 64)
    val mono = LocalPolyphemusFonts.current.mono
    val small = TextStyle(color = cs.primary, fontFamily = mono, fontSize = 11.sp)
    val tag = TextStyle(color = cs.secondary, fontFamily = mono, fontSize = 15.sp)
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
            IntroStep.SCAN -> reticle(probe, bodyPx * 0.1f, t, reveal, if (hud.blocked) cs.error else cs.secondary)
            else -> Unit
        }
    }
}

/** Loops: a heartbeat is sealed on the phone, computed on by a blind server, opened back here. */
@Composable
internal fun SealedLoop(now: () -> Float, since: () -> Float, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val mono = LocalPolyphemusFonts.current.mono
    val hex = remember(mono) {
        val style = TextStyle(fontFamily = mono, fontSize = 13.sp)
        GLYPHS.map { measurer.measure(it.toString(), style) }
    }
    Canvas(modifier) {
        val t = now()
        val u = since()
        val line = cs.primary
        val accent = cs.secondary
        // Drawn for 340 x 250 dp and scaled to the room it is given.
        val k = minOf(size.width / 340.dp.toPx(), size.height / 250.dp.toPx()).coerceIn(0.6f, 1.7f)
        fun d(v: Float) = v.dp.toPx() * k
        fun glyph(a: Int, b: Int) = hex[(introHash(a, b) * hex.size).toInt().coerceIn(0, hex.size - 1)]
        val cy = size.height / 2f
        val enter = ease((u / 0.7f).coerceIn(0f, 1f))
        val s = u % SEAL_S
        val out = ((s - 0.6f) / 2f).coerceIn(0f, 1f)
        val work = ((s - SEAL_WORK_S) / (SEAL_BACK_S - SEAL_WORK_S)).coerceIn(0f, 1f)
        val back = ((s - SEAL_BACK_S) / 1.6f).coerceIn(0f, 1f)
        val busy = out >= 1f && work < 1f
        val opened = back >= 1f
        val fade = 1f - ((s - (SEAL_S - 0.4f)) / 0.4f).coerceIn(0f, 1f)

        val gap = d(22f)
        var gx = size.width % gap / 2f
        while (gx < size.width) {
            var gy = size.height % gap / 2f
            while (gy < size.height) {
                drawCircle(line.copy(alpha = 0.1f * enter), d(1f), Offset(gx, gy))
                gy += gap
            }
            gx += gap
        }

        val pw = d(44f)
        val ph = d(80f)
        val phone = Offset(size.width / 2f - d(118f), cy)
        drawRoundRect(
            line.copy(alpha = 0.9f * enter),
            topLeft = Offset(phone.x - pw, phone.y - ph),
            size = Size(pw * 2f, ph * 2f),
            cornerRadius = CornerRadius(d(10f)),
            style = Stroke(d(1.5f)),
        )
        drawLine(
            line.copy(alpha = 0.6f * enter),
            Offset(phone.x - pw * 0.25f, phone.y - ph + d(7f)),
            Offset(phone.x + pw * 0.25f, phone.y - ph + d(7f)),
            strokeWidth = d(2f),
            cap = StrokeCap.Round,
        )
        pulseTrace(Offset(phone.x, phone.y - ph * 0.45f), pw * 0.8f, ph * 0.22f, t, line.copy(alpha = enter))
        if (opened) {
            // The result, readable only here: bars rising where the sealed rows were.
            val rise = ease(((s - SEAL_BACK_S - 1.6f) / 0.6f).coerceIn(0f, 1f))
            for (i in 0 until 5) {
                val x = phone.x - pw * 0.64f + i * pw * 0.32f
                val h = ph * 0.46f * (0.35f + 0.65f * introHash(i, 3)) * rise
                drawLine(accent.copy(alpha = fade), Offset(x, phone.y + ph * 0.42f), Offset(x, phone.y + ph * 0.42f - h), strokeWidth = d(6f))
            }
            val ring = ((s - SEAL_BACK_S - 1.6f) / 0.8f).coerceIn(0f, 1f)
            drawRoundRect(
                accent.copy(alpha = (1f - ring) * 0.8f),
                topLeft = Offset(phone.x - pw - d(12f) * ring, phone.y - ph - d(12f) * ring),
                size = Size((pw + d(12f) * ring) * 2f, (ph + d(12f) * ring) * 2f),
                cornerRadius = CornerRadius(d(14f)),
                style = Stroke(d(2f)),
            )
        } else {
            for (i in 0 until 3) {
                val y = phone.y + ph * (0f + i * 0.17f)
                val x = phone.x - pw * 0.75f
                drawLine(line.copy(alpha = 0.3f * enter), Offset(x, y), Offset(x + pw * (1.5f - i * 0.35f), y), strokeWidth = d(2f))
            }
        }
        // The secret key never leaves the phone; it stirs as the result comes home.
        val turn = sin(3.1416f * ((s - SEAL_BACK_S - 1.2f) / 0.9f).coerceIn(0f, 1f))
        key(Offset(phone.x - d(3f), phone.y + ph * 0.72f), d(8f) * (1f + 0.4f * turn), accent.copy(alpha = enter))

        val sw = d(50f)
        val sh = d(72f)
        val server = Offset(size.width / 2f + d(112f), cy)
        val tone = if (busy) accent else line
        drawRoundRect(
            tone.copy(alpha = 0.9f * enter),
            topLeft = Offset(server.x - sw, server.y - sh),
            size = Size(sw * 2f, sh * 2f),
            cornerRadius = CornerRadius(d(5f)),
            style = Stroke(d(1.5f)),
        )
        shutEye(Offset(server.x, server.y - sh * 0.7f), d(15f), tone.copy(alpha = enter))
        val holds = out > 0.7f && back < 0.6f
        for (unit in 1..2) {
            val top = server.y - sh + sh * 2f / 3f * unit
            drawLine(tone.copy(alpha = 0.5f * enter), Offset(server.x - sw, top), Offset(server.x + sw, top), strokeWidth = d(1f))
            val y = top + sh / 3f
            for (j in 0..1) {
                val lit = if (busy) introHash(unit * 5 + j, (t * 9f).toInt()) else 0.35f
                drawCircle(tone.copy(alpha = lit * enter), d(2.5f), Offset(server.x - sw + d(10f) + j * d(9f), y))
            }
            for (j in 0 until 4) {
                val g = glyph(unit * 7 + j, (t * if (busy) 14f else 2f).toInt())
                val x = server.x - d(8f) + j * d(13f)
                drawText(g, color = tone, topLeft = Offset(x - g.size.width / 2f, y - g.size.height / 2f), alpha = (if (holds) fade else 0.2f) * enter)
            }
        }
        if (busy) {
            val y = server.y - sh + sh * 2f * (t * 0.9f % 1f)
            drawLine(accent.copy(alpha = 0.5f), Offset(server.x - sw, y), Offset(server.x + sw, y), strokeWidth = d(2f))
        }
        if (out >= 1f && back <= 0f) {
            val y = server.y + sh + d(12f)
            drawLine(line.copy(alpha = 0.25f), Offset(server.x - sw, y), Offset(server.x + sw, y), strokeWidth = d(3f))
            drawLine(accent, Offset(server.x - sw, y), Offset(server.x - sw + sw * 2f * work, y), strokeWidth = d(3f))
        }

        val from = phone.x + pw + d(6f)
        val to = server.x - sw - d(6f)
        val yOut = cy - d(30f)
        val yBack = cy + d(30f)
        val dash = PathEffect.dashPathEffect(floatArrayOf(d(4f), d(5f)))
        for (lane in 0..1) {
            val y = if (lane == 0) yOut else yBack
            val dir = if (lane == 0) 1f else -1f
            drawLine(line.copy(alpha = 0.3f * enter), Offset(from, y), Offset(to, y), strokeWidth = d(1f), pathEffect = dash)
            val tip = Offset((from + to) / 2f + dir * d(22f), y)
            drawLine(line.copy(alpha = 0.6f * enter), tip, Offset(tip.x - dir * d(5f), y - d(4f)), strokeWidth = d(1.5f))
            drawLine(line.copy(alpha = 0.6f * enter), tip, Offset(tip.x - dir * d(5f), y + d(4f)), strokeWidth = d(1.5f))
        }
        // The lock every packet passes on its way out.
        val gate = from + (to - from) * 0.28f
        padlock(Offset(gate, yOut), d(7f), accent.copy(alpha = enter))
        fun block(x: Float, y: Float, c: Color, n: Int) {
            drawRoundRect(c, Offset(x - d(8f), y - d(8f)), Size(d(16f), d(16f)), CornerRadius(d(3f)), style = Stroke(d(1.5f)))
            val g = glyph(n, (t * 10f).toInt())
            drawText(g, color = c, topLeft = Offset(x - g.size.width / 2f, y - g.size.height / 2f))
        }
        if (out > 0f && out < 1f) {
            for (n in 0 until PACKETS) {
                val q = (out * 1.6f - n * 0.1f).coerceIn(0f, 1f)
                if (q <= 0f || q >= 1f) continue
                val x = from + (to - from) * ease(q)
                if (abs(x - gate) < d(12f)) continue
                if (x < gate) drawCircle(line, d(3.5f), Offset(x, yOut)) else block(x, yOut, line, n)
            }
        }
        if (back > 0f && back < 1f) {
            for (n in 0 until PACKETS - 2) {
                val q = (back * 1.5f - n * 0.12f).coerceIn(0f, 1f)
                if (q > 0f && q < 1f) block(to - (to - from) * ease(q), yBack, accent, n + 20)
            }
        }
    }
}

/** Which part of the sealed exchange is on at [u] seconds: 0 sealing, 1 computing, 2 opening. */
internal fun sealPhase(u: Float): Int {
    val s = u % SEAL_S
    return if (s < SEAL_WORK_S) 0 else if (s < SEAL_BACK_S) 1 else 2
}

/** A small moving mark for one feature row, in the order of the FEATURE_ indices. */
@Composable
internal fun FeatureGlyph(kind: Int, now: () -> Float, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Canvas(modifier) {
        val t = now()
        val c = cs.primary
        val accent = cs.secondary
        val mid = Offset(size.width / 2f, size.height / 2f)
        val r = size.minDimension / 2f
        val w = 1.5.dp.toPx()
        when (kind) {
            FEATURE_ANALYSIS -> {
                padlock(Offset(mid.x, mid.y + r * 0.1f), r * 0.5f, c)
                rotate(t * 60f, mid) {
                    val dash = PathEffect.dashPathEffect(floatArrayOf(r * 0.5f, r * 0.4f))
                    drawCircle(accent.copy(alpha = 0.8f), r * 0.94f, mid, style = Stroke(w, pathEffect = dash))
                }
            }
            FEATURE_SCAN -> {
                val h = r * 0.82f
                val arm = h * 0.4f
                for (sx in -1..1 step 2) for (sy in -1..1 step 2) {
                    val p = Offset(mid.x + sx * h, mid.y + sy * h)
                    drawLine(c, p, Offset(p.x - sx * arm, p.y), strokeWidth = w)
                    drawLine(c, p, Offset(p.x, p.y - sy * arm), strokeWidth = w)
                }
                drawOval(c, Offset(mid.x - r * 0.36f, mid.y - r * 0.48f), Size(r * 0.72f, r * 0.96f), style = Stroke(w))
                val y = mid.y + h * 0.8f * sin(t * 2.4f)
                drawLine(accent, Offset(mid.x - h, y), Offset(mid.x + h, y), strokeWidth = 2.dp.toPx())
            }
            FEATURE_TWIN -> {
                // A torso that breathes between narrow and wide, as the twin does between bodies.
                val k = 0.5f + 0.5f * sin(t * 1.8f)
                val half = r * (0.26f + 0.2f * k)
                drawCircle(c, r * 0.2f, Offset(mid.x, mid.y - r * 0.68f), style = Stroke(w))
                drawRoundRect(
                    c,
                    topLeft = Offset(mid.x - half, mid.y - r * 0.38f),
                    size = Size(half * 2f, r * 0.8f),
                    cornerRadius = CornerRadius(r * 0.16f),
                    style = Stroke(w),
                )
                for (sx in -1..1 step 2) {
                    val x = mid.x + sx * half * 0.5f
                    drawLine(c, Offset(x, mid.y + r * 0.42f), Offset(x, mid.y + r * 0.95f), strokeWidth = w, cap = StrokeCap.Round)
                }
                drawLine(accent, Offset(mid.x - half, mid.y), Offset(mid.x + half, mid.y), strokeWidth = 2.dp.toPx())
            }
            else -> {
                fun level(f: Float) = mid.y - r * 0.5f * sin(f * 5f + t * 1.2f)
                val past = Path()
                val ahead = Path()
                for (i in 0..12) {
                    val f = i / 12f
                    val x = mid.x - r + f * r * 2f
                    if (i <= 7) {
                        if (i == 0) past.moveTo(x, level(f)) else past.lineTo(x, level(f))
                    }
                    if (i >= 7) {
                        if (i == 7) ahead.moveTo(x, level(f)) else ahead.lineTo(x, level(f))
                    }
                }
                drawPath(past, c, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                val dash = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()))
                drawPath(ahead, accent, style = Stroke(2.dp.toPx(), pathEffect = dash))
                drawCircle(accent, 2.5.dp.toPx(), Offset(mid.x - r + 7f / 12f * r * 2f, level(7f / 12f)))
            }
        }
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

/** A shut eye [half] wide each side of [centre]: one lid and its lashes. */
private fun DrawScope.shutEye(centre: Offset, half: Float, c: Color) {
    val lid = Size(half * 2f, half * 1.5f)
    drawArc(c, 20f, 140f, false, Offset(centre.x - half, centre.y - half * 1.1f), lid, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    for (k in -2..2) {
        val x = centre.x + k * half * 0.36f
        val y = centre.y + half * (0.38f - abs(k) * 0.07f)
        drawLine(c, Offset(x, y), Offset(x + k * 1.5.dp.toPx(), y + half * 0.32f), strokeWidth = 1.5.dp.toPx(), cap = StrokeCap.Round)
    }
}

/** A padlock [half] wide each side of [centre]: a filled body under a shackle. */
private fun DrawScope.padlock(centre: Offset, half: Float, c: Color) {
    drawRoundRect(c, Offset(centre.x - half, centre.y - half * 0.2f), Size(half * 2f, half * 1.5f), CornerRadius(half * 0.25f))
    drawArc(
        c,
        180f,
        180f,
        false,
        Offset(centre.x - half * 0.6f, centre.y - half * 1.1f),
        Size(half * 1.2f, half * 1.6f),
        style = Stroke(half * 0.3f),
    )
}

/** A key about [r] long: a ring, a shaft to its right, and two teeth. */
private fun DrawScope.key(centre: Offset, r: Float, c: Color) {
    val w = r * 0.3f
    drawCircle(c, r * 0.55f, Offset(centre.x - r * 0.8f, centre.y), style = Stroke(w))
    drawLine(c, Offset(centre.x - r * 0.25f, centre.y), Offset(centre.x + r * 1.4f, centre.y), strokeWidth = w)
    for (x in listOf(0.8f, 1.3f)) {
        drawLine(c, Offset(centre.x + r * x, centre.y), Offset(centre.x + r * x, centre.y + r * 0.55f), strokeWidth = w)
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
private const val PACKETS = 6
private const val TRACE_N = 56

/** One round of the sealed exchange: out, computed on, back, opened. */
private const val SEAL_S = 8.2f

/** When in a round the server starts computing, and when the result starts back, in s. */
private const val SEAL_WORK_S = 2.6f
private const val SEAL_BACK_S = 5f

private val BEAT_X = floatArrayOf(0f, 0.08f, 0.13f, 0.18f, 0.22f, 0.25f, 0.29f, 0.33f, 0.42f, 0.5f, 0.58f, 1f)
private val BEAT_Y = floatArrayOf(0f, 0f, 0.16f, 0f, -0.18f, 1f, -0.38f, 0f, 0f, 0.26f, 0f, 0f)

internal const val FEATURE_ANALYSIS = 0
internal const val FEATURE_SCAN = 1
internal const val FEATURE_TWIN = 2
internal const val FEATURE_FORECAST = 3

/** The middle of the face, as a share of stature. */
internal const val FACE_AT = 0.935f
