package com.polyphemus.feature.workspace

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.AgentTools
import com.polyphemus.core.design.LocalAnimationsEnabled
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** What the model can be seen doing, one icon each. */
internal enum class Act {
    THINK, READ, QUERY, COMPUTE, DRAW, WRITE, FORECAST, REPLAY, COMPARE, DOSE, LOOK, NOTE, FORM, NAME, SELF, COMPACT, OTHER;

    companion object {
        fun of(tool: String): Act = when (tool) {
            AgentTools.SQL -> QUERY
            AgentTools.RUN, AgentTools.ESTIMATE -> COMPUTE
            AgentTools.PLOT, AgentTools.CHART, AgentTools.DIAGRAM -> DRAW
            AgentTools.REPORT -> WRITE
            AgentTools.FORECAST -> FORECAST
            AgentTools.REPLAY -> REPLAY
            AgentTools.COMPARE, AgentTools.RANK -> COMPARE
            AgentTools.DOSE -> DOSE
            AgentTools.PHOTO_MODELS -> QUERY
            AgentTools.LOOK, AgentTools.ANALYZE -> LOOK
            AgentTools.NOTE -> NOTE
            AgentTools.DRAFT -> FORM
            AgentTools.RENAME -> NAME
            AgentTools.SELF -> SELF
            else -> OTHER
        }
    }
}

/** Moves while [running], and stands still once the step is over. */
@Composable
internal fun StepIcon(act: Act, running: Boolean, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    val color = if (running) cs.primary else cs.onSurfaceVariant
    if (running && LocalAnimationsEnabled.current) {
        val t by rememberInfiniteTransition(label = "step").animateFloat(
            0f, 1f, infiniteRepeatable(tween(1_800, easing = LinearEasing)), label = "step",
        )
        Canvas(modifier.size(20.dp)) { step(act, t, color) }
    } else {
        Canvas(modifier.size(20.dp)) { step(act, null, color) }
    }
}

private const val GRID = 24f
private val LINE = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)

/** 0..1..0 once per cycle; [rest] when nothing moves. */
private fun wave(t: Float?, rest: Float, phase: Float = 0f): Float =
    if (t == null) rest else (1f - cos(2 * PI.toFloat() * (t + phase))) / 2

/** How far the [i]th of [n] parts drawn one after another has come; all of them at rest. */
private fun part(t: Float?, i: Int, n: Int): Float = if (t == null) 1f else (t * (n + 1) - i).coerceIn(0f, 1f)

private fun DrawScope.step(act: Act, t: Float?, color: Color) = scale(size.minDimension / GRID, Offset.Zero) {
    val angle = 2 * PI.toFloat() * (t ?: 0f)
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, alpha: Float = 1f) =
        drawLine(color, Offset(x1, y1), Offset(x2, y2), LINE.width, StrokeCap.Round, alpha = alpha)
    fun grown(x1: Float, y1: Float, x2: Float, y2: Float, by: Float) {
        if (by > 0f) line(x1, y1, x1 + (x2 - x1) * by, y1 + (y2 - y1) * by)
    }
    fun ring(x: Float, y: Float, r: Float) = drawCircle(color, r, Offset(x, y), style = LINE)
    fun dot(x: Float, y: Float, r: Float) = drawCircle(color, r, Offset(x, y))
    when (act) {
        Act.THINK -> for (i in 0..2) {
            val up = wave(t, 0f, -i * 0.16f)
            dot(5.5f + i * 6.5f, 14f - 5f * up, 1.8f + 0.5f * up)
        }
        Act.READ -> for (i in 0..2) line(4f, 7f + i * 5f, if (i == 2) 14f else 20f, 7f + i * 5f, 0.3f + 0.7f * wave(t, 1f, -i * 0.2f))
        Act.QUERY -> translate(if (t == null) 0f else 2f * cos(angle), if (t == null) 0f else 2f * sin(angle)) {
            ring(10.5f, 10.5f, 5.5f)
            line(14.7f, 14.7f, 19.5f, 19.5f)
        }
        // A quarter turn of eight teeth ends as it began.
        Act.COMPUTE -> rotate(90f * (t ?: 0f), Offset(12f, 12f)) {
            ring(12f, 12f, 5f)
            for (i in 0..7) rotate(45f * i, Offset(12f, 12f)) { line(12f, 4.8f, 12f, 3f) }
        }
        Act.DRAW -> {
            line(3.5f, 20.5f, 20.5f, 20.5f)
            listOf(0.45f, 1f, 0.7f).forEachIndexed { i, h -> line(6.5f + i * 5.5f, 17f, 6.5f + i * 5.5f, 17f - 12.5f * wave(t, h, i * 0.25f)) }
        }
        Act.WRITE -> {
            drawRoundRect(color, Offset(4.5f, 3f), Size(15f, 18f), CornerRadius(2f), LINE)
            for (i in 0..2) grown(8f, 8f + i * 4f, if (i == 2) 13f else 16f, 8f + i * 4f, part(t, i, 3))
        }
        Act.FORECAST -> {
            line(3f, 15f, 7.5f, 9f)
            line(7.5f, 9f, 12f, 13f)
            listOf(Offset(14.2f, 11.2f), Offset(17f, 9f), Offset(19.8f, 6.8f)).forEachIndexed { i, o -> part(t, i, 3).let { if (it > 0f) dot(o.x, o.y, 1.2f * it) } }
        }
        Act.REPLAY -> {
            ring(12f, 12f, 8.5f)
            rotate(-360f * (t ?: 0f), Offset(12f, 12f)) { line(12f, 12f, 12f, 6.8f) }
            line(12f, 12f, 15.5f, 14f)
        }
        Act.COMPARE -> {
            val w = wave(t, 1f)
            line(4f, 8.5f, 10f + 10f * w, 8.5f)
            line(4f, 15.5f, 10f + 10f * (if (t == null) 0.3f else 1f - w), 15.5f)
        }
        Act.DOSE -> {
            val drop = Path().apply {
                moveTo(12f, 3f); cubicTo(15f, 7.5f, 18f, 10.5f, 18f, 14.5f)
                cubicTo(18f, 18.2f, 15.3f, 20.8f, 12f, 20.8f); cubicTo(8.7f, 20.8f, 6f, 18.2f, 6f, 14.5f)
                cubicTo(6f, 10.5f, 9f, 7.5f, 12f, 3f); close()
            }
            val top = 20.8f - 13f * wave(t, 0.5f)
            clipPath(drop) { drawRect(color, Offset(0f, top), Size(GRID, GRID - top), alpha = 0.45f) }
            drawPath(drop, color, style = LINE)
        }
        Act.LOOK -> {
            val lids = Path().apply { moveTo(2.5f, 12f); quadraticTo(12f, 1.5f, 21.5f, 12f); quadraticTo(12f, 22.5f, 2.5f, 12f); close() }
            drawPath(lids, color, style = LINE)
            dot(12f + if (t == null) 0f else 3.2f * sin(angle), 12f, 2.6f)
        }
        Act.NOTE -> {
            translate(if (t == null) 0f else 2.5f * sin(angle), 0f) {
                val pen = Path().apply { moveTo(6f, 17f); lineTo(7f, 13f); lineTo(16f, 4f); lineTo(19f, 7f); lineTo(10f, 16f); close() }
                drawPath(pen, color, style = LINE)
            }
            line(4f, 21f, 20f, 21f)
        }
        Act.FORM -> {
            drawRoundRect(color, Offset(4f, 4f), Size(16f, 16f), CornerRadius(2.5f), LINE)
            grown(8f, 12.2f, 11f, 15.2f, part(t, 0, 2))
            grown(11f, 15.2f, 16.3f, 8.8f, part(t, 1, 2))
        }
        Act.NAME -> rotate(if (t == null) 0f else 12f * sin(angle), Offset(7.5f, 7.5f)) {
            val tag = Path().apply { moveTo(4f, 4f); lineTo(12f, 4f); lineTo(20.5f, 12.5f); lineTo(12.5f, 20.5f); lineTo(4f, 12f); close() }
            drawPath(tag, color, style = LINE)
            dot(8.2f, 8.2f, 1.4f)
        }
        Act.SELF -> {
            drawArc(color, 180f, 180f, false, Offset(3.5f, 7f), Size(17f, 17f), style = LINE)
            rotate(-65f + 130f * wave(t, 0.7f), Offset(12f, 15.5f)) { line(12f, 15.5f, 12f, 10.5f) }
            dot(12f, 15.5f, 1.5f)
        }
        Act.COMPACT -> {
            val d = 2.5f * wave(t, 0.6f)
            line(4f, 12f, 20f, 12f)
            line(12f, 1.5f + d, 12f, 6f + d); line(9.5f, 3.7f + d, 12f, 6.2f + d); line(14.5f, 3.7f + d, 12f, 6.2f + d)
            line(12f, 22.5f - d, 12f, 18f - d); line(9.5f, 20.3f - d, 12f, 17.8f - d); line(14.5f, 20.3f - d, 12f, 17.8f - d)
        }
        Act.OTHER -> drawArc(color, 360f * (t ?: 0f), if (t == null) 360f else 270f, false, Offset(4.5f, 4.5f), Size(15f, 15f), style = LINE)
    }
}
