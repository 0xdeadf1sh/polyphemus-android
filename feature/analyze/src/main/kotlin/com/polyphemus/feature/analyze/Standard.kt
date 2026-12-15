package com.polyphemus.feature.analyze

import androidx.annotation.StringRes
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.polyphemus.analyze.MetricSeries
import com.polyphemus.analyze.face.FaceDecode
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** Standard reads outputs in plain words; Advanced shows them as the model gives them. */
class ReportMode(val advanced: Boolean, val setAdvanced: (Boolean) -> Unit)

/** A score with no calibrated meaning, read on the 0..1 scale in thirds. */
internal enum class Band(@StringRes val text: Int) {
    LOW(R.string.std_low),
    MEDIUM(R.string.std_medium),
    HIGH(R.string.std_high),
}

internal fun band(p: Double): Band = when {
    p < 1.0 / 3 -> Band.LOW
    p < 2.0 / 3 -> Band.MEDIUM
    else -> Band.HIGH
}

internal fun bandOfLogit(logit: Double): Band = band(FaceDecode.sigmoid(logit))

/** Whole percent; the ends read as <1% and >99% so a rounded 0 or 100 never claims certainty. */
internal fun pct(p: Double): String = when {
    p < 0.005 -> "<1%"
    p > 0.995 -> ">99%"
    else -> "${(p * 100).roundToInt()}%"
}

/** WHO adult classes. */
internal enum class BmiClass(@StringRes val text: Int) {
    UNDER(R.string.std_bmi_under),
    NORMAL(R.string.std_bmi_normal),
    OVER(R.string.std_bmi_over),
    OBESE(R.string.std_bmi_obese),
}

/** WHO adult BMI class boundaries; a boundary belongs to the class above it. */
internal val BMI_CUTS = listOf(18.5, 25.0, 30.0)

internal fun bmiClass(bmi: Double): BmiClass = BmiClass.entries[BMI_CUTS.count { bmi >= it }]

/** The [n] largest shares at or above [floor], largest first; the largest is kept even below it. */
internal fun topShares(shares: List<Pair<String, Double>>, n: Int = 3, floor: Double = 0.05): List<Pair<String, Double>> {
    val sorted = shares.sortedByDescending { it.second }
    return sorted.take(n).filterIndexed { i, (_, v) -> i == 0 || v >= floor }
}

/** P(level = k) for k = 0..K from the running-minimum P(level >= k), k = 1..K. */
internal fun ordinalLevels(atLeast: List<Double>): List<Double> =
    (0..atLeast.size).map { k ->
        val ge = if (k == 0) 1.0 else atLeast[k - 1]
        val next = atLeast.getOrElse(k) { 0.0 }
        (ge - next).coerceAtLeast(0.0)
    }

/** Whole years between the estimate and the age entered; null without an entered age. */
internal fun ageGap(estimate: Double, entered: Double?): Int? = entered?.let { (estimate - it).roundToInt() }

/** +1 or -1 when [report] moved at least [step] from the scan before it in [s], else 0. */
internal fun trend(s: MetricSeries?, report: String, step: Double, map: (Double) -> Double = { it }): Int {
    val pts = s?.points ?: return 0
    val i = pts.indexOfFirst { it.report == report }
    if (i < 1) return 0
    val d = map(pts[i].value) - map(pts[i - 1].value)
    return if (abs(d) < step) 0 else sign(d).toInt()
}

/** Smallest change in a 0..1 score that draws an arrow. */
internal const val TREND_STEP = 0.05

@Composable
internal fun ModeSwitch(mode: ReportMode, modifier: Modifier = Modifier) {
    SingleChoiceSegmentedButtonRow(modifier) {
        listOf(false to R.string.report_mode_standard, true to R.string.report_mode_advanced).forEachIndexed { i, (adv, text) ->
            SegmentedButton(
                selected = mode.advanced == adv,
                onClick = { mode.setAdvanced(adv) },
                shape = SegmentedButtonDefaults.itemShape(i, 2),
                icon = {},
            ) { Text(stringResource(text)) }
        }
    }
}
