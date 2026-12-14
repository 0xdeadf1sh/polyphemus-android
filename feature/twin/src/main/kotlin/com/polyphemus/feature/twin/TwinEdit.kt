package com.polyphemus.feature.twin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polyphemus.core.design.BirthDateField
import com.polyphemus.core.design.LocalPolyphemusFonts
import com.polyphemus.core.design.LocalPolyphemusSemantics
import com.polyphemus.core.model.TwinScan
import com.polyphemus.core.model.TwinSource
import com.polyphemus.core.model.TwinTrait
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToLong

/** The traits a user may hand-tune; each reshapes the body. */
internal val EDITABLE = listOf(TwinTrait.HEIGHT, TwinTrait.AGE, TwinTrait.SEX, TwinTrait.WEIGHT, TwinTrait.MUSCLE)

/** [scan] under [overrides], then [draft]; with no scan, the hand-set values stand alone. */
internal fun effectiveScan(scan: TwinScan?, overrides: Map<String, Double>, draft: Map<String, Double>): TwinScan? {
    if (overrides.isEmpty() && draft.isEmpty()) return scan
    val base = scan ?: TwinScan(HAND_SET_ID, 0L, TwinSource.USER, emptyMap())
    return base.copy(outputs = base.outputs + overrides + draft)
}

/** Never a stored row's id. */
private const val HAND_SET_ID = -1L

/** Where an unset trait's dial starts: the neutral body's own value, else the middle. */
internal fun TwinTrait.start(): Double = when (this) {
    TwinTrait.HEIGHT -> TwinMorphs.REF_CM
    TwinTrait.WEIGHT -> TwinMorphs.REF_KG
    TwinTrait.AGE -> TwinMorphs.REF_AGE
    else -> (min + max) / 2
}

/** Dial ticks per unit: a 0..1 trait is set in hundredths. */
private fun TwinTrait.ticks(): Double = if (max - min <= 1.0) 100.0 else 1.0

/** [v] on the nearest dial tick. */
internal fun TwinTrait.snap(v: Double): Double = (v * ticks()).roundToLong() / ticks()

/** The picked trait's dial, under the trait row; live via [onDrag], stored on release. */
@Composable
internal fun TwinEditPanel(
    selected: TwinTrait,
    value: Double,
    edited: Set<String>,
    onDrag: (Double) -> Unit,
    onCommit: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
    birthDate: LocalDate? = null,
    onBirthDate: (LocalDate) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val bg = LocalPolyphemusSemantics.current.background
    val mono = LocalPolyphemusFonts.current.mono
    val ticks = selected.ticks().toFloat()
    Column(
        modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to bg, 0.7f to bg.copy(alpha = 0.9f), 1f to Color.Transparent))
            .padding(start = 20.dp, end = 8.dp, bottom = 28.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                traitName(selected),
                Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                color = cs.onBackground.copy(alpha = 0.7f),
            )
            TextButton(onClick = onReset, enabled = edited.isNotEmpty()) { Text(stringResource(R.string.twin_reset)) }
        }
        Text(
            editValue(selected, value),
            style = TextStyle(fontFamily = mono, fontSize = 40.sp, fontWeight = FontWeight.Bold),
            color = if (selected.key in edited) cs.secondary else cs.primary,
        )
        if (selected == TwinTrait.AGE) {
            BirthDateField(birthDate, onBirthDate, Modifier.padding(vertical = 8.dp))
        } else {
            Dial(
                (value * ticks).toFloat(),
                (selected.min * ticks).toFloat(),
                (selected.max * ticks).toFloat(),
                { onDrag(it.toDouble() / ticks) },
                Modifier.padding(end = 12.dp),
                onDone = onCommit,
            )
        }
    }
}

@Composable
internal fun traitName(t: TwinTrait): String = when (t) {
    TwinTrait.HEIGHT -> stringResource(R.string.twin_trend_height)
    TwinTrait.AGE -> stringResource(R.string.twin_trend_age)
    TwinTrait.SEX -> stringResource(R.string.twin_intro_sex)
    TwinTrait.WEIGHT -> stringResource(R.string.twin_trend_weight)
    TwinTrait.MUSCLE -> stringResource(R.string.twin_trend_muscle)
    else -> t.label
}

private fun editValue(t: TwinTrait, v: Double): String = when (t) {
    TwinTrait.SEX -> "%.2f".format(Locale.ROOT, v)
    TwinTrait.MUSCLE -> "%.2f".format(Locale.ROOT, v)
    else -> "%.0f %s".format(Locale.ROOT, v, t.unit)
}
