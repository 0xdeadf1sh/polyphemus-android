package com.polyphemus.feature.models

import com.polyphemus.core.model.LoraObjective
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoraFitSpecTest {

    private val spec = LoraFitSpec(name = "a")

    @Test
    fun defaults_are_the_measured_best_head_only_fit() {
        assertEquals(LoraObjective.MEAN_RMSE, spec.objective)
        assertEquals(3000, spec.windows)
        assertEquals(30, spec.strideMin)
        assertEquals(4, spec.rank)
        assertTrue(spec.events)
        assertEquals(1.0, spec.insulinProtection, 0.0)
    }

    @Test
    fun default_rates_sit_on_a_slider_stop() {
        assertTrue(spec.learningRate in LoraFitSpec.LEARNING_RATES)
        assertTrue(spec.weightDecay in LoraFitSpec.WEIGHT_DECAYS)
    }

    @Test
    fun a_spec_with_every_site_off_trains_nothing() {
        assertTrue(spec.hasSite)
        val none = spec.copy(targetHidden = false, targetL0 = false, targetL1 = false, targetL2 = false)
        assertFalse(none.hasSite)
    }
}
