package com.polyphemus.feature.analyze

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polyphemus.analyze.face.Estimate
import com.polyphemus.core.design.LocalPolyphemusFonts
import kotlin.math.max
import kotlin.math.min

/** Standard deviations either side that hold 68% and 95% of a normal estimate. */
internal const val Z68 = 1.0
internal const val Z95 = 1.96

private const val PLUS_MINUS = "±"
private const val EN_DASH = "–"

internal fun spreadText(e: Estimate): String = "$PLUS_MINUS ${f1(e.plusMinus)}"

internal fun withSpread(value: String, e: Estimate?): String = if (e == null) value else "$value ${spreadText(e)}"

/** What an eye must have for [task] to mean anything; contract_specialists section 8. */
@StringRes
internal fun taskCondition(task: String): Int? = when (task) {
    "keratitis_type" -> R.string.analyze_only_keratitis
    "strabismus_type" -> R.string.analyze_only_strabismus
    else -> null
}

/** Neither age nor BMI goes below zero, so the low end stops there. */
internal fun rangeText(e: Estimate, z: Double): String =
    e.interval(z).let { f1(max(0.0, it.start)) + EN_DASH + f1(max(0.0, it.endInclusive)) }

/** The chance of each WHO class; the four add up to 1. */
internal fun bmiOdds(e: Estimate): List<Pair<BmiClass, Double>> {
    val below = listOf(0.0) + BMI_CUTS.map(e::below) + 1.0
    return BmiClass.entries.mapIndexed { i, c -> c to (below[i + 1] - below[i]).coerceIn(0.0, 1.0) }
}

/** The x range drawn: the estimate's bulk, widened to reach [mark], never below zero. */
internal fun densityDomain(e: Estimate, mark: Double?): ClosedFloatingPointRange<Double> {
    val bulk = e.interval(DRAWN_Z)
    val pad = (bulk.endInclusive - bulk.start) * 0.04
    val lo = min(bulk.start, mark?.minus(pad) ?: bulk.start)
    return max(0.0, lo)..max(bulk.endInclusive, mark?.plus(pad) ?: bulk.endInclusive)
}

private const val DRAWN_Z = 3.0
private const val STEPS = 120

/** The estimate's density: 68% shaded, 95% dashed, [mark] as a tick, [cuts] as faint lines. */
@Composable
internal fun DensityChart(
    style: ReportStyle,
    e: Estimate,
    mark: Double?,
    modifier: Modifier = Modifier,
    cuts: List<Double> = emptyList(),
) {
    val measurer = rememberTextMeasurer(cacheSize = 16)
    val mono = LocalPolyphemusFonts.current.mono
    val value = TextStyle(color = style.ink, fontSize = 10.sp, fontFamily = mono)
    val axis = value.copy(color = style.muted)
    val marked = value.copy(color = style.secondary)
    val span = remember(e, mark) { densityDomain(e, mark) }
    Canvas(modifier.fillMaxWidth().height(if (cuts.isEmpty()) 150.dp else 164.dp)) {
        val edge = 6.dp.toPx()
        val row = 14.dp.toPx()
        val top = row * 2
        val bottom = size.height - row * (if (cuts.isEmpty()) 1 else 2) - 2.dp.toPx()
        val width = size.width - 2 * edge
        fun px(v: Double) = edge + width * ((v - span.start) / (span.endInclusive - span.start)).coerceIn(0.0, 1.0).toFloat()
        val xs = (0..STEPS).map { span.start + (span.endInclusive - span.start) * it / STEPS }
        val peak = max(xs.maxOf(e::density), e.density(e.center))
        fun py(v: Double) = bottom - (bottom - top) * (e.density(v) / peak).toFloat()

        val curve = linePath(xs.map { Offset(px(it), py(it)) }, smooth = false)
        val inner = e.interval(Z68)
        val band = (0..STEPS).map { max(span.start, inner.start) + (inner.endInclusive - max(span.start, inner.start)) * it / STEPS }
        val area = Path().apply {
            addPath(linePath(band.map { Offset(px(it), py(it)) }, smooth = false))
            lineTo(px(band.last()), bottom)
            lineTo(px(band.first()), bottom)
            close()
        }
        val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))

        cuts.filter { it in span }.forEach { c ->
            drawLine(style.grid, Offset(px(c), top), Offset(px(c), bottom), 1f)
            label(measurer, trim(c), axis, px(c), bottom + row)
        }
        if (style.frame == Frame.PLAIN) {
            clipPath(area) {
                val gap = 5.dp.toPx()
                var x = px(band.first())
                while (x <= px(band.last())) {
                    drawLine(style.ink, Offset(x, top), Offset(x, bottom), 1f)
                    x += gap
                }
            }
        } else {
            drawPath(area, style.primary.copy(alpha = 0.32f))
        }
        drawLine(style.muted, Offset(edge, bottom), Offset(size.width - edge, bottom), 1f)
        e.interval(Z95).let { listOf(it.start, it.endInclusive) }.filter { it in span }.forEach { v ->
            drawLine(style.muted, Offset(px(v), (bottom + top) / 2), Offset(px(v), bottom), 1.5f, pathEffect = dash)
        }
        themedLine(style, curve, 2.dp.toPx())
        drawLine(style.ink, Offset(px(e.center), py(e.center)), Offset(px(e.center), bottom), 1.5f)
        label(measurer, f1(e.center), value, px(e.center), row)
        listOf(inner.start, inner.endInclusive).filter { it in span }.forEach { label(measurer, f1(it), value, px(it), bottom + 1f) }
        mark?.let {
            drawLine(style.secondary, Offset(px(it), row), Offset(px(it), bottom), 2.dp.toPx())
            label(measurer, f1(it), marked, px(it), 0f)
        }
    }
}
