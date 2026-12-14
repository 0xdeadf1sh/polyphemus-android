package com.polyphemus.calc

import com.polyphemus.core.model.Forecast
import com.polyphemus.core.model.GraphInput
import com.polyphemus.core.model.ModelDescriptor
import com.polyphemus.core.model.UiText
import com.polyphemus.inference.backend.GraphTensors
import com.polyphemus.inference.backend.GraphOutput

/** SPEC §3.2: run MUST confine the blocking forward to the single-thread inference dispatcher. */
interface SelectedModelHandle {
    val descriptor: ModelDescriptor
    val backendInfo: BackendInfo
    suspend fun run(input: GraphTensors): GraphOutput

    /** head_raw with adapter applied; null=frozen, never to paper over an apply failure. */
    suspend fun adapt(out: GraphOutput, gi: GraphInput): List<Double>? = null

    /** head_raw -> fan through this model's own head (§8.1); throws when it has none. */
    suspend fun decode(headRaw: List<Double>, anchor: Double, carrySpread: List<Double>): Forecast
}

/** null ⇒ no runnable model, and the forecast is MISSING. */
fun interface SelectedModelProvider {
    suspend fun current(): SelectedModelHandle?
}

/** Why a blind model ([ModelDescriptor.blind]) weighs no dose: every candidate draws one fan. */
val BLIND_MODEL_REFUSAL: UiText = UiText.res(R.string.calc_blind_model)
