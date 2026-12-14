package com.polyphemus.feature.analyze

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReliabilityTest {
    @Test
    fun `the tint spans the lowest to the highest per-task score`() {
        assertEquals(0f, Reliability.fraction(Reliability.spec("thyroid")!!))
        assertEquals(1f, Reliability.fraction(Reliability.task("eye", "slit_lamp", "pseudophakia")!!))
        assertEquals(1f, Reliability.fraction(Reliability.AGE))
    }

    @Test
    fun `unscored modalities and groups have no score`() {
        assertNull(Reliability.task("eye", "external", "strabismus"))
        assertNull(Reliability.task("skin", "clinical", "malignant"))
        assertNull(Reliability.spec("hiv_aids"))
    }

    @Test
    fun `order puts the best first and the unscored last`() {
        assertEquals(listOf(0.9, 0.6, null), listOf(0.6, null, 0.9).sortedWith(Reliability.ORDER))
    }
}
