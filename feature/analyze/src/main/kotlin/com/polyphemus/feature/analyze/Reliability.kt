package com.polyphemus.feature.analyze

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

/** Test-split scores from polyphemus-backend reports/metrics/metrics.tex; null where unscored. */
internal object Reliability {
    // AUROC unless noted; age and BMI have only an MAE, so they rank with the best.
    private const val TOP = 1.0
    const val AGE = TOP
    const val BMI = TOP
    const val SEX = 0.998
    const val MORTALITY = 0.855

    /** Top-choice accuracy, not AUROC. */
    const val RACE = 0.833

    /** Mean over the groups; no group is scored alone. */
    const val HEALTH = 0.679

    private val SPEC = mapOf(
        "cancer_skin" to 0.911, "acne_rosacea" to 0.892, "pigmentary" to 0.880, "eye_strabismus" to 0.826,
        "facial_palsy" to 0.812, "chromosomal" to 0.803, "cleft" to 0.777, "dermatologic_other" to 0.763,
        "craniofacial_syndrome" to 0.762, "eye_other" to 0.739, "infection_sepsis" to 0.727,
        "pituitary_adrenal" to 0.646, "cancer_other" to 0.541, "thyroid" to 0.538,
    )

    /** Model, token, task; outer eye was scored on slit-lamp only, skin on dermoscopic only. */
    private val TASKS = mapOf(
        "fundus" to mapOf(
            "all" to mapOf(
                "myopia_path" to 0.987, "laser" to 0.984, "cataract" to 0.980, "erm" to 0.976, "rvo" to 0.961,
                "glaucoma_referable" to 0.958, "amd" to 0.952, "dr_grade" to 0.951, "drusen" to 0.951,
                "optic_disc" to 0.951, "dr_referable" to 0.946, "tessellation" to 0.934, "normal" to 0.916,
                "dr" to 0.905, "hypertensive" to 0.902, "glaucoma" to 0.884,
            ),
        ),
        "eye" to mapOf(
            "slit_lamp" to mapOf(
                "pseudophakia" to 0.993, "normal" to 0.956, "cataract" to 0.936, "keratitis" to 0.821,
                "red_eye" to 0.818, "keratitis_type" to 0.801,
            ),
        ),
        "skin" to mapOf("dermoscopic" to mapOf("melanocytic" to 0.958, "dx" to 0.943, "malignant" to 0.926)),
        "tongue" to mapOf(
            "all" to mapOf(
                "peeled_coating" to 0.979, "yellow_coating" to 0.948, "cracked" to 0.944, "red_dots" to 0.932,
                "white_coating" to 0.910, "red" to 0.904, "tooth_marked" to 0.895,
            ),
        ),
    )

    fun spec(group: String): Double? = SPEC[group]

    fun task(model: String, token: String, task: String): Double? = TASKS[model]?.get(token)?.get(task)

    /** As on the landing page's chart: the lowest per-task score is red, the highest green. */
    private val SPAN: ClosedFloatingPointRange<Double> = run {
        val all = SPEC.values + TASKS.values.flatMap { m -> m.values.flatMap { it.values } }
        all.min()..all.max()
    }

    fun fraction(score: Double): Float = ((score - SPAN.start) / (SPAN.endInclusive - SPAN.start)).coerceIn(0.0, 1.0).toFloat()

    /** Best first; unscored last. */
    val ORDER: Comparator<Double?> = compareByDescending { it ?: Double.NEGATIVE_INFINITY }
}

/** [score] null: no tint. */
internal fun ReportStyle.reliabilityTint(score: Double?): Color? = score?.let { lerp(bad, good, Reliability.fraction(it)) }
