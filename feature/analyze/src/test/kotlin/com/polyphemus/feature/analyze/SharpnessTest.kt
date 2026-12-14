package com.polyphemus.feature.analyze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SharpnessTest {
    private val w = 64
    private val h = 48

    private fun checker(cell: Int) = IntArray(w * h) { i -> if ((i % w / cell + i / w / cell) % 2 == 0) 40 else 200 }

    private fun boxBlur(src: IntArray, r: Int): IntArray = IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        var s = 0
        var n = 0
        for (dy in -r..r) for (dx in -r..r) {
            val xx = (x + dx).coerceIn(0, w - 1)
            val yy = (y + dy).coerceIn(0, h - 1)
            s += src[yy * w + xx]
            n++
        }
        s / n
    }

    @Test
    fun `flat and linear images have no laplacian variance`() {
        assertEquals(0.0, laplacianVariance(IntArray(w * h) { 128 }, w, h), 1e-9)
        assertEquals(0.0, laplacianVariance(IntArray(w * h) { i -> i % w * 2 }, w, h), 1e-9)
    }

    @Test
    fun `sharp edges pass and a defocused copy fails`() {
        val sharp = checker(16)
        assertTrue(laplacianVariance(sharp, w, h) > SHARP_MIN * 10)
        assertTrue(laplacianVariance(boxBlur(sharp, 6), w, h) < SHARP_MIN)
    }
}
