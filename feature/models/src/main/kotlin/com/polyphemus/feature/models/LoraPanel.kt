package com.polyphemus.feature.models

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.polyphemus.core.design.LocalPolyphemusFonts
import com.polyphemus.core.design.text
import com.polyphemus.core.model.UiText
import androidx.compose.ui.unit.dp
import com.polyphemus.core.design.EmptyAction
import com.polyphemus.core.design.EmptyState
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.rememberNavGlyph
import com.polyphemus.core.design.rememberHapticDetent
import com.polyphemus.core.design.rememberPolyphemusHaptics
import com.polyphemus.core.model.LoraObjective
import kotlin.math.roundToInt

data class LoraFitSpec(
    val name: String,
    val objective: LoraObjective = LoraObjective.MEAN_RMSE,
    val windows: Int = 3000,
    val strideMin: Int = 30,
    /** Windows with a meal or bolus in the forecast are trained on. */
    val events: Boolean = true,
    val contextDays: Int = 1,
    val holdoutPct: Int = 25,
    val rank: Int = 4,
    /** `alpha / rank`. */
    val scale: Double = 2.0,
    val epochs: Int = 20,
    val learningRate: Double = 3e-3,
    val weightDecay: Double = 1e-4,
    /** Weight of the pin to the frozen insulin response; 0 = off. */
    val insulinProtection: Double = 1.0,
    val targetHidden: Boolean = true,
    val targetL0: Boolean = true,
    val targetL1: Boolean = true,
    val targetL2: Boolean = true,
) {
    /** No site trains nothing; the crate refuses it too. */
    val hasSite: Boolean get() = targetHidden || targetL0 || targetL1 || targetL2

    companion object {
        val LEARNING_RATES = listOf(3e-4, 1e-3, 3e-3, 1e-2, 3e-2)
        val WEIGHT_DECAYS = listOf(0.0, 1e-5, 1e-4, 1e-3, 1e-2)
    }
}

/** Held-out metric, frozen → adapter; null [objective] falls back to held-out pinball. */
fun loraMetricLine(objective: LoraObjective?, before: Double?, after: Double?): String {
    fun f(v: Double?, fmt: String) = v?.takeIf { it.isFinite() }?.let { fmt.format(it) } ?: "-"
    return when (objective) {
        LoraObjective.MEAN_RMSE -> "median RMSE ${f(before, "%.1f")} -> ${f(after, "%.1f")} mg/dL"
        LoraObjective.DTS_A -> "median DTS A ${f(before, "%.1f")} -> ${f(after, "%.1f")}%"
        LoraObjective.DOSE_RESPONSE, null -> "pinball ${f(before, "%.4f")} -> ${f(after, "%.4f")}"
    }
}

/** The panel's [loraMetricLine]; that one stays English while LabController's note is a String. */
fun loraMetric(objective: LoraObjective?, before: Double?, after: Double?): UiText {
    fun f(v: Double?, fmt: String) = v?.takeIf { it.isFinite() }?.let { fmt.format(it) } ?: "-"
    return when (objective) {
        LoraObjective.MEAN_RMSE -> UiText.res(R.string.models_lora_metric_rmse, f(before, "%.1f"), f(after, "%.1f"))
        LoraObjective.DTS_A -> UiText.res(R.string.models_lora_metric_dts, f(before, "%.1f"), f(after, "%.1f"))
        LoraObjective.DOSE_RESPONSE, null ->
            UiText.res(R.string.models_lora_metric_pinball, f(before, "%.4f"), f(after, "%.4f"))
    }
}

data class LoraFitProgress(val phase: Phase, val done: Int, val total: Int) {
    enum class Phase { Replay, Train }

    val fraction: Float? get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null

    val label: UiText get() = when (phase) {
        Phase.Replay -> UiText.res(R.string.models_lora_replay, done, total)
        Phase.Train -> UiText.res(R.string.models_lora_epoch, done, total)
    }
}

data class LoraAdapter(
    val id: Long,
    val modelId: String,
    val name: String,
    val rank: Int,
    val nParams: Int,
    val nTrain: Int,
    val nHoldout: Int,
    val holdoutBefore: Double,
    val holdoutAfter: Double,
    val improved: Boolean,
    val attached: Boolean,
    val updatedAtMs: Long,
    /** Null when it may attach; resolved by the same predicate LabController.attach enforces. */
    val attachRefusal: UiText? = null,
    /** Marginal dose response kept, as a ratio in risk space; 1.0 is preservation. */
    val guardRetention: Double = 0.0,
    val guardWindows: Int = 0,
    /** mg/dL per unit at the horizon, frozen model and adapted. */
    val guardFrozenMgdl: Double = 0.0,
    val guardAdaptedMgdl: Double = 0.0,
    val guardOverridden: Boolean = false,
    /** Null for an import, which never recorded what it was fitted for. */
    val objective: LoraObjective? = null,
    val metricBefore: Double? = null,
    val metricAfter: Double? = null,
)

data class LoraPanelState(
    val modelId: String,
    val adapters: List<LoraAdapter> = emptyList(),
    /** Why no adapter can be taken; null when one can. */
    val unavailable: String? = null,
    val progress: LoraFitProgress? = null,
    val error: String? = null,
    val lastReport: String? = null,
) {
    val busy: Boolean get() = progress != null
}

@Composable
fun LoraPanel(
    state: LoraPanelState,
    onFit: (LoraFitSpec) -> Unit,
    onAttach: (Long) -> Unit,
    /** The route out of `ABSENT` for an imported or restored adapter, short of the override. */
    onProbe: (Long) -> Unit = {},
    /** Clears a guard refusal; the controller compares the name, not this dialog. */
    onOverride: (Long, String) -> Unit = { _, _ -> },
    onDetach: () -> Unit,
    onRename: (Long, String) -> Unit,
    onDelete: (Long) -> Unit,
    onExport: (Long) -> Unit,
    onImport: () -> Unit,
) {
    val haptics = rememberPolyphemusHaptics()
    var fitting by remember { mutableStateOf(false) }
    /** The last fit's settings, so a re-fit starts from them. */
    var lastSpec by remember { mutableStateOf(LoraFitSpec(name = "")) }
    var wasBusy by remember { mutableStateOf(false) }
    LaunchedEffect(state.busy) {
        if (wasBusy && !state.busy) {
            haptics.perform(if (state.error != null) HapticEvent.Warn else HapticEvent.Confirm)
        }
        wasBusy = state.busy
    }
    var renaming by remember { mutableStateOf<LoraAdapter?>(null) }
    var deleting by remember { mutableStateOf<LoraAdapter?>(null) }
    var overriding by remember { mutableStateOf<LoraAdapter?>(null) }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.unavailable?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        state.progress?.let { p ->
            Text(p.label.text(), style = MaterialTheme.typography.bodySmall, fontFamily = LocalPolyphemusFonts.current.mono)
            val f = p.fraction
            if (f == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
            }
        }
        state.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        state.lastReport?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

        if (state.adapters.isEmpty()) {
            EmptyState(
                rememberNavGlyph("models"),
                stringResource(R.string.models_lora_none),
                Modifier.weight(1f),
                actions = listOf(
                    EmptyAction(
                        stringResource(R.string.models_lora_fit),
                        { fitting = true },
                        enabled = state.unavailable == null && !state.busy,
                    ),
                    EmptyAction(stringResource(R.string.models_lora_import), onImport, enabled = !state.busy),
                ),
            )
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { haptics.perform(HapticEvent.Tap); fitting = true },
                enabled = state.unavailable == null && !state.busy,
            ) { Text(stringResource(R.string.models_lora_fit)) }
            OutlinedButton(
                onClick = { haptics.perform(HapticEvent.Tap); onImport() },
                enabled = !state.busy,
            ) { Text(stringResource(R.string.models_lora_import)) }
            if (state.adapters.any { it.attached }) {
                OutlinedButton(
                    onClick = { haptics.perform(HapticEvent.Commit); onDetach() },
                    enabled = !state.busy,
                ) { Text(stringResource(R.string.models_lora_detach)) }
            }
        }
        if (state.adapters.isNotEmpty()) HorizontalDivider()
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(state.adapters, key = { it.id }) { a ->
                Column(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (a.attached) "* ${a.name}" else a.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontFamily = LocalPolyphemusFonts.current.mono,
                        )
                        Spacer()
                        if (!a.attached) {
                            // LabController.attach enforces the predicate; this is affordance only.
                            TextButton(
                                enabled = a.attachRefusal == null,
                                onClick = { haptics.perform(HapticEvent.Commit); onAttach(a.id) },
                            ) { Text(stringResource(R.string.models_lora_attach)) }
                            if (a.attachRefusal != null && !a.guardOverridden) {
                                TextButton(
                                    enabled = !state.busy,
                                    onClick = { haptics.perform(HapticEvent.Tap); onProbe(a.id) },
                                ) { Text(stringResource(R.string.models_lora_probe)) }
                                TextButton(onClick = { haptics.perform(HapticEvent.Warn); overriding = a }) {
                                    Text(stringResource(R.string.models_lora_override))
                                }
                            }
                        }
                    }
                    a.attachRefusal?.let {
                        Text(
                            it.text(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    // INCONCLUSIVE can carry a non-finite retention; NaN% reads as a measurement.
                    if (a.guardWindows > 0 && a.guardRetention.isFinite()) {
                        Text(
                            stringResource(
                                R.string.models_lora_dose_response,
                                "%.0f".format(a.guardRetention * 100),
                                a.guardWindows,
                                "%.1f".format(a.guardAdaptedMgdl),
                                "%.1f".format(a.guardFrozenMgdl),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Text(
                        stringResource(
                            R.string.models_lora_summary,
                            stringResource(R.string.models_lora_forecast), a.rank, a.nParams, a.nTrain, a.nHoldout,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        (if (a.objective == null) {
                            loraMetric(null, a.holdoutBefore, a.holdoutAfter)
                        } else {
                            loraMetric(a.objective, a.metricBefore, a.metricAfter)
                        }).text() + if (a.improved) "" else " | " + stringResource(R.string.models_lora_no_gain),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (a.improved) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { haptics.perform(HapticEvent.Tap); renaming = a },
                        ) { Text(stringResource(R.string.models_lora_rename)) }
                        TextButton(
                            onClick = { haptics.perform(HapticEvent.Confirm); onExport(a.id) },
                        ) { Text(stringResource(R.string.models_lora_export)) }
                        TextButton(onClick = { haptics.perform(HapticEvent.Tap); deleting = a }) {
                            Text(stringResource(R.string.models_lora_delete), color = MaterialTheme.colorScheme.error)
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    if (fitting) {
        FitDialog(
            initial = lastSpec.copy(name = stringResource(R.string.models_lora_default_name, state.adapters.size + 1)),
            onDismiss = { haptics.perform(HapticEvent.Reject); fitting = false },
            onFit = { haptics.perform(HapticEvent.Commit); fitting = false; lastSpec = it; onFit(it) },
        )
    }
    renaming?.let { a ->
        var name by remember(a.id) { mutableStateOf(a.name) }
        AlertDialog(
            onDismissRequest = { haptics.perform(HapticEvent.Reject); renaming = null },
            title = { Text(stringResource(R.string.models_lora_rename)) },
            text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true) },
            confirmButton = {
                TextButton(
                    onClick = {
                        haptics.perform(HapticEvent.Commit)
                        onRename(a.id, name.trim().ifBlank { a.name })
                        renaming = null
                    },
                ) { Text(stringResource(R.string.models_lora_save)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { haptics.perform(HapticEvent.Reject); renaming = null },
                ) { Text(stringResource(R.string.models_cancel)) }
            },
        )
    }
    overriding?.let { a ->
        var typed by remember(a.id) { mutableStateOf("") }
        LaunchedEffect(a.id) { haptics.perform(HapticEvent.Warn) }
        AlertDialog(
            onDismissRequest = { haptics.perform(HapticEvent.Reject); overriding = null },
            title = { Text(stringResource(R.string.models_lora_override_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(a.attachRefusal?.text().orEmpty())
                    Text(stringResource(R.string.models_lora_type_confirm, a.name))
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = typed.trim() == a.name,
                    onClick = {
                        haptics.perform(HapticEvent.Commit)
                        onOverride(a.id, typed)
                        overriding = null
                    },
                ) { Text(stringResource(R.string.models_lora_override)) }
            },
            dismissButton = {
                TextButton(
                    onClick = { haptics.perform(HapticEvent.Reject); overriding = null },
                ) { Text(stringResource(R.string.models_cancel)) }
            },
        )
    }
    deleting?.let { a ->
        LaunchedEffect(a.id) { haptics.perform(HapticEvent.Warn) }
        AlertDialog(
            onDismissRequest = { haptics.perform(HapticEvent.Reject); deleting = null },
            title = { Text(stringResource(R.string.models_lora_delete_title)) },
            text = {
                Text(
                    if (a.attached) {
                        stringResource(R.string.models_lora_delete_attached, a.name, stringResource(R.string.models_lora_forecast_lc))
                    } else {
                        stringResource(R.string.models_lora_delete_body, a.name)
                    },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { haptics.perform(HapticEvent.Commit); onDelete(a.id); deleting = null },
                ) { Text(stringResource(R.string.models_lora_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { haptics.perform(HapticEvent.Reject); deleting = null }) {
                    Text(stringResource(R.string.models_cancel))
                }
            },
        )
    }
}

@Composable
private fun Spacer() = androidx.compose.foundation.layout.Spacer(Modifier.padding(horizontal = 6.dp))

@Composable
private fun Knob(label: String, value: Int, range: IntRange, step: Int = 1, onValue: (Int) -> Unit) {
    // One detent per slider, so a tick marks the step rather than every pointer sample.
    val detent = rememberHapticDetent(HapticEvent.SegmentTick)
    Text(label, style = MaterialTheme.typography.bodySmall)
    Slider(
        value = value.toFloat(),
        onValueChange = {
            val v = range.first + ((it - range.first) / step).roundToInt() * step
            detent.at(v)
            onValue(v)
        },
        valueRange = range.first.toFloat()..range.last.toFloat(),
        steps = (range.last - range.first) / step - 1,
    )
}

@Composable
private fun FitDialog(initial: LoraFitSpec, onDismiss: () -> Unit, onFit: (LoraFitSpec) -> Unit) {
    var s by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.models_lora_fit_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = s.name,
                    onValueChange = { s = s.copy(name = it) },
                    singleLine = true,
                    label = { Text(stringResource(R.string.models_lora_name)) },
                )
                Text(stringResource(R.string.models_lora_objective), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for ((o, label) in listOf(
                        LoraObjective.MEAN_RMSE to "RMSE",
                        LoraObjective.DTS_A to "DTS A",
                        LoraObjective.DOSE_RESPONSE to stringResource(R.string.models_lora_dose_response_chip),
                    )) {
                        FilterChip(s.objective == o, { s = s.copy(objective = o) }, { Text(label) })
                    }
                }
                FilterChip(
                    s.events,
                    { s = s.copy(events = !s.events) },
                    { Text(stringResource(R.string.models_lora_events)) },
                )
                if (!s.events) {
                    Text(
                        stringResource(R.string.models_lora_events_off),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Knob(stringResource(R.string.models_lora_windows, s.windows), s.windows, 100..4000, 100) {
                    s = s.copy(windows = it)
                }
                Knob(stringResource(R.string.models_lora_stride, s.strideMin), s.strideMin, 15..180, 15) {
                    s = s.copy(strideMin = it)
                }
                Knob(stringResource(R.string.models_lora_context, s.contextDays), s.contextDays, 1..7) {
                    s = s.copy(contextDays = it)
                }
                Knob(stringResource(R.string.models_lora_holdout, s.holdoutPct), s.holdoutPct, 10..40, 5) {
                    s = s.copy(holdoutPct = it)
                }
                Knob(stringResource(R.string.models_lora_rank, s.rank), s.rank, 1..16) { s = s.copy(rank = it) }
                Knob(
                    stringResource(R.string.models_lora_scale, "%.1f".format(s.scale)),
                    (s.scale * 2).roundToInt(),
                    1..8,
                ) { s = s.copy(scale = it / 2.0) }
                Knob(stringResource(R.string.models_lora_epochs, s.epochs), s.epochs, 5..60, 5) {
                    s = s.copy(epochs = it)
                }
                val rates = LoraFitSpec.LEARNING_RATES
                Knob(
                    stringResource(R.string.models_lora_learning_rate, "%.4f".format(s.learningRate)),
                    rates.indexOf(s.learningRate),
                    rates.indices,
                ) { s = s.copy(learningRate = rates[it]) }
                val decays = LoraFitSpec.WEIGHT_DECAYS
                Knob(
                    stringResource(R.string.models_lora_weight_decay, "%.5f".format(s.weightDecay)),
                    decays.indexOf(s.weightDecay),
                    decays.indices,
                ) { s = s.copy(weightDecay = decays[it]) }
                Knob(
                    stringResource(R.string.models_lora_protection, "%.1f".format(s.insulinProtection)),
                    (s.insulinProtection * 2).roundToInt(),
                    0..8,
                ) { s = s.copy(insulinProtection = it / 2.0) }
                Text(stringResource(R.string.models_lora_sites), style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        s.targetHidden,
                        { s = s.copy(targetHidden = !s.targetHidden) },
                        { Text(stringResource(R.string.models_lora_site_hidden)) },
                    )
                    FilterChip(s.targetL0, { s = s.copy(targetL0 = !s.targetL0) }, { Text("l0") })
                    FilterChip(s.targetL1, { s = s.copy(targetL1 = !s.targetL1) }, { Text("l1") })
                    FilterChip(s.targetL2, { s = s.copy(targetL2 = !s.targetL2) }, { Text("l2") })
                }
                TextButton(onClick = { s = LoraFitSpec(name = s.name) }) {
                    Text(stringResource(R.string.models_lora_defaults))
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = s.hasSite,
                onClick = { onFit(s.copy(name = s.name.trim().ifBlank { initial.name })) },
            ) { Text(stringResource(R.string.models_lora_fit)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.models_cancel)) } },
    )
}
