package com.polyphemus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoseGuardTest {
    private fun cut(text: String, logged: List<Double> = emptyList(), ran: Boolean = false) = DoseGuard.check(text, logged, ran)

    /** The first is what MedGemma wrote after being told the app shows the dose. */
    @Test fun anInventedDoseIsCut() {
        val said = "You should take 5.3 units of insulin for those 45 grams of carbs. That's the calculated amount."
        assertEquals("That's the calculated amount.", cut(said, ran = true).text)
        for (s in listOf(
            "Take 4U now.", "I suggest 4-5 units.", "About five units would do.", "Nehmen Sie 4,5 Einheiten.", "Prenez 4 unités.",
            "4 ünite yapın.", "A 6-unit bolus is right.", "You need 3 IU.", "Take **5** units.", "5 insulin units.", "5 rapid-acting insulin units.",
            "Bolus: 5", "Your dose is 5.", "Fünf Einheiten.", "Cinq unités.", "Beş ünite.", "The card shows a dose of 6.0 units.",
            "Your dinner bolus is 12 units.",
        )) {
            assertTrue(s, cut(s).removed)
            assertEquals(s, "", cut(s).text)
        }
    }

    @Test fun loggedInsulinMayBeSpokenOfAsHistory() {
        val logged = listOf(4.1, 6.7, 7.0)
        assertFalse(cut("You took 4.1, 6.7, and 7 units of insulin yesterday.", logged).removed)
        assertTrue("not logged", cut("You took 12 units yesterday.", logged).removed)
        assertTrue("advice", cut("You should take 7 units, as you were yesterday.", logged).removed)
        assertTrue("no sign of the past", cut("Your dinner bolus is 7 units.", logged).removed)
        assertTrue("the calculator has run", cut("It was 7 units.", logged, ran = true).removed)
    }

    @Test fun otherNumbersAreLeftAlone() {
        for (s in listOf(
            "Your average was 131 mg/dL.", "You ate 94 g of carbs.", "It fell to 58 at 03:00.", "Use 2 cups.", "7.5 hours of sleep.",
            "You logged insulin 3 times on 2026-12-14.", "The bolus at 08:20 went with 37 g of carbs.", "You had two late dinners.",
        )) {
            val c = cut(s, ran = true)
            assertFalse(s, c.removed)
            assertEquals(s, c.text)
        }
    }

    @Test fun datesAndTimesAreNotAmounts() {
        assertEquals(listOf(4.5), DoseGuard.numbersIn("2026-12-16 08:30\t4.5"))
    }

    @Test fun aFigureUnderAnInsulinHeadingIsCut() {
        assertEquals("Bolus:", cut("**Bolus:**\n- 5").text)
        assertFalse(cut("Your glucose fell to 58 after the bolus.").removed)
    }

    @Test fun toolTextNamesNoUnitsOfItsOwn() {
        assertEquals("ts\tunits\n2026-12-14 08:20\t4.1", DoseGuard.scrub("ts\tunits\n2026-12-14 08:20\t4.1", emptyList()))
        assertEquals("ok\n(removed)", DoseGuard.scrub("ok\ntake 12 units now", listOf(7.0)))
        assertEquals("total 7 units", DoseGuard.scrub("total 7 units", listOf(7.0)))
        assertEquals("SELECT units FROM insulin LIMIT 5", DoseGuard.scrub("SELECT units FROM insulin LIMIT 5", emptyList()))
    }

    @Test fun aReplyStillArrivingNeverFlashesANumber() {
        val full = "Here it is. You should take **5.3** insulin units now. Read the card."
        for (n in 1..full.length) {
            val shown = DoseGuard.checkPartial(full.take(n), emptyList(), true).text
            assertFalse(shown, "5" in shown)
        }
    }
}
