package com.polyphemus.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoraWindowPlanTest {

    private val min = 60_000L

    @Test
    fun onsets_within_15_min_chain_into_one_event_and_16_min_splits_them() {
        val on = longArrayOf(0, 10 * min, 25 * min, 41 * min)
        assertEquals(listOf(0L..25 * min, 41 * min..41 * min), eventClusters(on, 15 * min))
    }

    @Test
    fun no_onsets_no_events() {
        assertEquals(emptyList<LongRange>(), eventClusters(LongArray(0), 15 * min))
    }

    @Test
    fun a_forecast_opens_on_the_step_after_the_last_onset() {
        val shape = loraSpanShape(8, 6, 24, 2)!!
        val w = eventWindowStart(shape, lastStep = 103)
        assertEquals(104, w + shape.spanOff)
        assertEquals(103, boundaryStep(shape, w))
        assertEquals("the target is the horizon alone", 24, shape.spanLen)
        assertEquals("the window holds the lookahead's doses", 48 + 24 + 12, shape.winLen)
    }

    @Test
    fun a_horizon_holding_a_meal_is_kept_only_when_events_are_wanted() {
        assertTrue(horizonAdmissible(onsets = 2, measured = 24, spanLen = 24, events = true))
        assertFalse(horizonAdmissible(onsets = 2, measured = 24, spanLen = 24, events = false))
        assertTrue(horizonAdmissible(onsets = 0, measured = 24, spanLen = 24, events = false))
    }

    @Test
    fun a_horizon_with_a_gap_is_never_kept() {
        assertFalse(horizonAdmissible(onsets = 0, measured = 23, spanLen = 24, events = true))
    }

    @Test
    fun context_stays_inside_the_models_range() {
        assertEquals(48, loraContextPatches(24, 6, 48, 336))
        assertEquals(336, loraContextPatches(168, 6, 48, 336))
        assertEquals(48, loraContextPatches(1, 6, 48, 336))
        assertEquals(336, loraContextPatches(500, 6, 48, 336))
    }

    @Test
    fun stride_is_whole_steps_and_never_zero() {
        assertEquals(6, loraStrideSteps(30))
        assertEquals(1, loraStrideSteps(0))
    }

    @Test
    fun a_model_that_forecasts_nothing_poses_no_window() {
        assertNull(loraSpanShape(8, 6, 0, 2))
    }
}
