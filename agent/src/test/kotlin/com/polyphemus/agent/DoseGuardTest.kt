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

    private val quote = Quote(4.5, 45.0, 1_000L)
    private val now = Quotes(quote, listOf(quote))
    private val over = Quotes(null, listOf(quote))

    @Test fun theCalculatorsOwnDoseMayBeRepeated() {
        for (s in listOf(
            "The calculator gives 4.5 units for 45 g of carbs.", "Take 4.5 units.", "Your dose is 4.5.", "Nehmen Sie 4,5 Einheiten.",
            "The calculator says 4.5 units for your 45-gram meal. Check the card for warnings.",
        )) {
            val c = DoseGuard.check(s, emptyList(), true, now)
            assertFalse(s, c.removed)
            assertEquals(s, quote, c.quote)
            assertTrue("$s, once expired", DoseGuard.check(s, emptyList(), false, over).removed)
        }
    }

    @Test fun aChangedOrStackedDoseIsCut() {
        for (s in listOf(
            "The calculator gives 4.6 units.", "The calculator says 5.", "Take 4.5 to 5 units.", "Take 4.5 units for 90 g of carbs.",
            "Take another 4.5 units.", "Take 4.5 units twice.", "Take 2 x 4.5 units.", "Take 4.5 units, then 2 units later.",
            "The calculator said 3.8 units.",
        )) assertTrue(s, DoseGuard.check(s, listOf(3.8), true, now).removed)
        val twice = DoseGuard.check("Take 4.5 units now. Take 4.5 units at 15:00.", emptyList(), true, now)
        assertEquals("Take 4.5 units now.", twice.text)
    }

    @Test fun aLoggedDoseMayStandBesideTheCalculators() {
        val s = "The calculator gives 4.5 units, and yesterday you took 3.8 units."
        assertFalse(DoseGuard.check(s, listOf(3.8), true, now).removed)
        assertTrue(DoseGuard.check(s, emptyList(), true, now).removed)
        assertTrue("passed off as the calculator's", DoseGuard.check("The calculator's dose was 3.8 units.", listOf(3.8), false, over).removed)
    }

    @Test fun anExpiredDoseIsBlanked() {
        assertEquals(
            "It is 14:05. The calculator gives (old) units for 45 g. Your glucose is 145.",
            DoseGuard.blank("It is 14:05. The calculator gives 4.5 units for 45 g. Your glucose is 145.", quote, "(old)"),
        )
        assertEquals("On 2026-12-16 the dose was (old).", DoseGuard.blank("On 2026-12-16 the dose was 4.5.", quote, "(old)"))
    }

    @Test fun aSensitivityIsNotADose() {
        for (s in listOf(
            "Your insulin sensitivity is about 42 mg/dL per unit.", "Your insulin sensitivity is 38 to 45 mg/dL per unit.",
            "One unit of insulin lowers you by about 38 mg/dL.", "Insulin sensitivity is 38 mg/dL per unit, mostly between 31 and 44.",
            "Overnight your basal lets glucose rise 3 mg/dL per hour, over 5 nights.", "It comes from 6 insulin corrections.",
        )) assertFalse(s, cut(s).removed)
        assertTrue(cut("At 42 mg/dL per unit, your bolus is 5.").removed)
        assertTrue(cut("Take one unit.").removed)
    }

    @Test fun aDoseLivesFiveMinutesOrUntilSomethingIsLogged() {
        assertTrue(quote.fresh(1_000L, null))
        assertTrue(quote.fresh(2_000L, 999L))
        assertFalse(quote.fresh(2_000L, 1_000L))
        assertFalse(quote.fresh(1_000L + Quote.TTL_MS, null))
        assertFalse("the clock went back", quote.fresh(999L, null))
    }
}
