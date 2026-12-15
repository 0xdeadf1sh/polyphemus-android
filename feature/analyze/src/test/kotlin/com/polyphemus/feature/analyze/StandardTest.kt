package com.polyphemus.feature.analyze

import com.polyphemus.analyze.face.Estimate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ln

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
    fun `a spread reads as plus-minus and as a range`() {
        val age = Estimate(25.3, 3.2)
        assertEquals("25.3 ± 3.2", withSpread(f1(age.center), age))
        assertEquals("25.3", withSpread("25.3", null))
        assertEquals("22.1–28.5", rangeText(age, Z68))
        assertEquals("0.0–9.9", rangeText(Estimate(4.0, 3.0), Z95))
        assertEquals("21.7–30.9", rangeText(Estimate(ln(25.9), 0.176, log = true), Z68))
    }

    @Test
    fun `bmi class chances follow the cut points and add up to 1`() {
        val odds = bmiOdds(Estimate(ln(25.0), 0.176, log = true))
        assertEquals(BmiClass.entries.toList(), odds.map { it.first })
        assertEquals(1.0, odds.sumOf { it.second }, 1e-12)
        assertEquals(0.5, odds.take(2).sumOf { it.second }, 1e-6)
    }

    @Test
    fun `the density chart reaches the entered age and stops at zero`() {
        val age = Estimate(25.0, 5.0)
        assertTrue(70.0 in densityDomain(age, 70.0))
        assertEquals(10.0, densityDomain(age, null).start, 1e-9)
        assertEquals(0.0, densityDomain(Estimate(5.0, 5.0), null).start, 0.0)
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
