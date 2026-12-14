package com.polyphemus.feature.analyze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StandardTest {
    @Test
    fun `percent never rounds to certainty`() {
        assertEquals("<1%", pct(0.004))
        assertEquals("1%", pct(0.006))
        assertEquals("54%", pct(0.5449))
        assertEquals(">99%", pct(0.996))
    }

    @Test
    fun `bands split the unit interval in thirds`() {
        assertEquals(Band.LOW, band(0.33))
        assertEquals(Band.MEDIUM, band(0.34))
        assertEquals(Band.MEDIUM, band(0.66))
        assertEquals(Band.HIGH, band(0.67))
        assertEquals(Band.MEDIUM, bandOfLogit(0.0))
    }

    @Test
    fun `bmi classes follow the WHO adult cut points`() {
        assertEquals(BmiClass.UNDER, bmiClass(18.4))
        assertEquals(BmiClass.NORMAL, bmiClass(18.5))
        assertEquals(BmiClass.OVER, bmiClass(25.0))
        assertEquals(BmiClass.OBESE, bmiClass(30.0))
    }

    @Test
    fun `top shares keep at most three and drop small ones`() {
        val race = listOf("a" to 0.02, "b" to 0.54, "c" to 0.33, "d" to 0.07, "e" to 0.04)
        assertEquals(listOf("b" to 0.54, "c" to 0.33, "d" to 0.07), topShares(race))
        assertEquals(listOf("b" to 0.54, "c" to 0.33), topShares(race, floor = 0.1))
        assertEquals(listOf("a" to 0.02), topShares(listOf("a" to 0.02), floor = 0.1))
    }

    @Test
    fun `ordinal levels come from the at-least probabilities`() {
        val p = ordinalLevels(listOf(0.8, 0.5, 0.1))
        assertEquals(4, p.size)
        listOf(0.2, 0.3, 0.4, 0.1).zip(p).forEach { (want, got) -> assertEquals(want, got, 1e-12) }
        assertEquals(1.0, p.sum(), 1e-12)
    }

    @Test
    fun `age gap is whole years and needs an entered age`() {
        assertEquals(3, ageGap(37.4, 34.2))
        assertEquals(-2, ageGap(32.0, 34.0))
        assertNull(ageGap(32.0, null))
    }
}
