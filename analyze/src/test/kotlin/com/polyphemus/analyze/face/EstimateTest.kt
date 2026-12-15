package com.polyphemus.analyze.face

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sinh

class EstimateTest {
    private val age = Estimate.of(25.3, 3.2 * 3.2)!!
    private val bmi = Estimate.of(ln(25.9), 0.176 * 0.176, log = true)!!

    @Test
    fun `a normal estimate spreads evenly`() {
        assertEquals(25.3, age.center, 1e-12)
        assertEquals(3.2, age.plusMinus, 1e-12)
        assertEquals(22.1, age.interval(1.0).start, 1e-12)
        assertEquals(28.5, age.interval(1.0).endInclusive, 1e-12)
        assertEquals(-8.7, age.minus(34.0).center, 1e-12)
        assertEquals(3.2, age.minus(34.0).plusMinus, 1e-12)
    }

    @Test
    fun `a log-normal estimate spreads further up than down`() {
        assertEquals(25.9, bmi.center, 1e-9)
        assertEquals(25.9 * exp(0.176), bmi.interval(1.0).endInclusive, 1e-9)
        assertEquals(25.9 * exp(-0.176), bmi.interval(1.0).start, 1e-9)
        assertEquals(25.9 * sinh(0.176), bmi.plusMinus, 1e-9)
        assertEquals(0.0, bmi.density(0.0), 0.0)
        assertEquals(0.0, bmi.below(-1.0), 0.0)
    }

    @Test
    fun `the cdf matches the normal table`() {
        assertEquals(0.5, Estimate.normalCdf(0.0), 1e-7)
        assertEquals(0.8413447461, Estimate.normalCdf(1.0), 1e-7)
        assertEquals(0.0249978951, Estimate.normalCdf(-1.96), 1e-7)
        for (e in listOf(age, bmi)) assertEquals(0.6826894921, e.between(e.at(-1.0), e.at(1.0)), 2e-7)
    }

    @Test
    fun `the density integrates to the cdf`() {
        for (e in listOf(age, bmi)) {
            val a = e.at(-2.0)
            val b = e.at(1.5)
            val n = 20_000
            val h = (b - a) / n
            val area = (0 until n).sumOf { e.density(a + (it + 0.5) * h) } * h
            assertEquals(e.between(a, b), area, 1e-6)
        }
    }

    @Test
    fun `a variance without a finite positive spread gives no estimate`() {
        for (v in listOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) assertNull("$v", Estimate.of(25.0, v))
        assertNull(Estimate.of(1e6, 0.04, log = true))
        assertTrue(Estimate.of(3.2, 0.04, log = true) != null)
    }
}
