package com.polyphemus.feature.analyze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloseUpTest {
    private val w = 64
    private val h = 48

    private fun checker(lo: Int, hi: Int) = IntArray(w * h) { i -> if ((i % w / 8 + i / w / 8) % 2 == 0) lo else hi }

    private fun issue(luma: IntArray, prev: IntArray? = null) = frameIssue(luma, w, h, prev, blocks(luma, w, h))

    @Test
    fun `a sharp, lit, still frame passes`() {
        val f = checker(80, 200)
        assertNull(issue(f, blocks(f, w, h)))
    }

    @Test
    fun `each check trips in scan order`() {
        assertEquals(LiveIssue.DARK, issue(checker(10, 40)))
        assertEquals(LiveIssue.GLARE, issue(checker(80, 255)))
        assertEquals(LiveIssue.SHAKE, issue(checker(80, 200), blocks(checker(200, 80), w, h)))
        assertEquals(LiveIssue.FOCUS, issue(IntArray(w * h) { 128 }))
    }

    @Test
    fun `the gate needs three frames to raise and to clear`() {
        val g = IssueGate()
        assertNull(g.update(LiveIssue.FOCUS))
        assertNull(g.update(LiveIssue.FOCUS))
        assertEquals(LiveIssue.FOCUS, g.update(LiveIssue.FOCUS))
        assertEquals(LiveIssue.FOCUS, g.update(null))
        assertEquals(LiveIssue.FOCUS, g.update(null))
        assertNull(g.update(null))
    }

    @Test
    fun `crops map onto the 3 by 4 portrait frame`() {
        val (ex, ey) = Framing.EYE.uprightFractions()
        val (sx, sy) = Framing.SKIN.uprightFractions()
        assertEquals(0.9f, ex, 1e-6f)
        assertEquals(0.50625f, ey, 1e-6f)
        assertEquals(0.9f, sx, 1e-6f)
        assertEquals(0.675f, sy, 1e-6f)
    }
}
