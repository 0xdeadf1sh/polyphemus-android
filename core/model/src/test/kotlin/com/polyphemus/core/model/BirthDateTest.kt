package com.polyphemus.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class BirthDateTest {
    @Test
    fun `whole years land on the birthday`() {
        assertEquals(34.0, ageOn(LocalDate.of(1990, 5, 12), LocalDate.of(2024, 5, 12)), 0.0)
        assertEquals(33 + 365.0 / 366, ageOn(LocalDate.of(1990, 5, 12), LocalDate.of(2024, 5, 11)), 1e-12)
    }

    @Test
    fun `half a year in reads as about a half`() {
        assertEquals(34.5, ageOn(LocalDate.of(1990, 1, 1), LocalDate.of(2024, 7, 2)), 0.01)
    }

    @Test
    fun `a leap-day birthday ages one year per year`() {
        assertEquals(4.0, ageOn(LocalDate.of(2000, 2, 29), LocalDate.of(2004, 2, 29)), 0.0)
        assertEquals(1.0, ageOn(LocalDate.of(2000, 2, 29), LocalDate.of(2001, 2, 28)), 0.0)
    }

    @Test
    fun `parse takes ISO only`() {
        assertEquals(LocalDate.of(1990, 5, 12), parseBirthDate("1990-05-12"))
        assertNull(parseBirthDate("12.05.1990"))
        assertNull(parseBirthDate(null))
    }
}
