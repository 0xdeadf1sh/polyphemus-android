package com.polyphemus.app.agent

import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.DrawLook
import com.polyphemus.agent.Drawings
import com.polyphemus.agent.PartKind
import com.polyphemus.core.model.BackendId
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.SensitivityEstimate
import com.polyphemus.core.model.TargetRange
import com.polyphemus.data.db.DoseKind
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class ReviewsTest {
    private val start = LocalDate.of(2026, 12, 1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    private fun at(day: Int, hour: Double) = start + day * Reviews.DAY_MS + (hour * Reviews.HOUR_MS).toLong()

    private fun glucose(days: Int, level: (day: Int, hour: Double) -> Double?) = (0 until days * 288).mapNotNull { i ->
        val ms = start + i * 5 * Reviews.MIN_MS
        level(i / 288, (i % 288) / 12.0)?.let { RecordSpan.Reading(ms, it, "s", 0) }
    }

    private fun meal(day: Int, hour: Double, grams: Double = 45.0, name: String = "Pasta") = RecordSpan.Meal(at(day, hour), grams, name, 0)
    private fun bolus(day: Int, hour: Double, units: Double) = RecordSpan.Shot(at(day, hour), units, DoseKind.BOLUS, 0)
    private fun span(
        days: Int, glucose: List<RecordSpan.Reading>, meals: List<RecordSpan.Meal> = emptyList(),
        shots: List<RecordSpan.Shot> = emptyList(), bouts: List<RecordSpan.Bout>? = emptyList(),
    ) = RecordSpan(start, at(days, 0.0), glucose, meals, shots, bouts)

    @Test fun aSpreadIsTheMedianAndItsMiddleHalf() {
        assertEquals(Spread(3.0, 2.0, 4.0, 5), Reviews.spread(listOf(5.0, 1.0, 3.0, 2.0, 4.0)))
        assertEquals(2.5, Reviews.spread(listOf(1.0, 2.0, 3.0, 4.0)).median, 1e-9)
    }

    @Test fun driftIsReadOnlyFromQuietHours() {
        // Rises 5 an hour at night; meals at 8, 13 and 19 keep the rest of the day busy.
        val bg = glucose(4) { _, h -> if (h < 6) 100 + 5 * h else 250 - h }
        val meals = (0 until 4).flatMap { d -> listOf(8.0, 12.0, 16.0, 20.0).map { meal(d, it) } }
        val found = Reviews.drift(span(4, bg, meals))
        assertEquals(5.0, found[0]!!.median, 1e-6)
        assertEquals(4, found[0]!!.n)
        assertEquals(-1.0, Reviews.drift(span(4, bg))[1]!!.median, 1e-6)
        assertNull(found[2])
        assertNull("too few days", Reviews.drift(span(2, glucose(2) { _, _ -> 120.0 }))[0])
    }

    @Test fun aLowOrASensorChangeEndsAQuietStretch() {
        val low = glucose(4) { _, h -> if (h < 6) (if (h < 1.5) 69.0 else 69 + 30 * h) else null }
        assertNull("the rebound is left out, and what is left is short", Reviews.drift(span(4, low.filter { it.ms % Reviews.DAY_MS < 5 * Reviews.HOUR_MS }))[0])
        val swapped = glucose(4) { _, h -> if (h < 3.5) 120.0 else null }
            .map { RecordSpan.Reading(it.ms, it.mgdl, if (it.ms % Reviews.DAY_MS < 1.8 * Reviews.HOUR_MS) "a" else "b", 0) }
        assertNull(Reviews.drift(span(4, swapped))[0])
    }

    @Test fun onlyLoneCorrectionsCount() {
        val fall = { _: Int, h: Double -> if (h < 10) 220.0 else maxOf(220 - 25 * (h - 10), 100.0) }
        val shots = (0 until 5).map { bolus(it, 10.0, 2.0) }
        assertEquals(List(5) { 50.0 }, Reviews.corrections(span(5, glucose(5, fall), shots = shots)))
        assertEquals("a meal on day 0", 4, Reviews.corrections(span(5, glucose(5, fall), listOf(meal(0, 11.0)), shots)).size)
        assertEquals("a second bolus on day 1", 4, Reviews.corrections(span(5, glucose(5, fall), shots = (shots + bolus(1, 12.0, 1.0)).sortedBy { it.ms })).size)
        val run = RecordSpan.Bout(at(2, 8.0), at(2, 9.0), "run", 0)
        assertEquals(4, Reviews.corrections(span(5, glucose(5, fall), shots = shots, bouts = listOf(run))).size)
        assertEquals("not a correction", 0, Reviews.corrections(span(5, glucose(5) { _, _ -> 120.0 }, shots = shots)).size)
        val low = glucose(5) { _, h -> if (h in 11.0..11.5) 60.0 else 200.0 }
        assertEquals(0, Reviews.corrections(span(5, low, shots = shots)).size)
    }

    @Test fun aMealIsMeasuredWithItsOwnBolus() {
        val bg = glucose(3) { _, h -> if (h < 12 || h > 16) 110.0 else 110 + 80 - 40 * Math.abs(h - 14) }
        val r = span(
            3, bg, listOf(meal(0, 12.0), meal(1, 12.0, 30.0, "Salad"), meal(1, 12.1, 14.0, "pasta bake"), meal(2, 23.0)),
            listOf(bolus(0, 11.75, 4.0), bolus(1, 12.0, 3.0), bolus(1, 12.5, 1.0), bolus(1, 14.0, 1.0)),
        )
        val found = Reviews.meals(r, "pasta", 0.0, 6)
        assertEquals("newest first, the unfinished one left out", listOf(at(1, 12.0), at(0, 12.0)), found.map { it.ms })
        val old = found[1]
        assertEquals(4.0, old.units, 1e-9)
        assertEquals(15L, old.leadMin)
        assertEquals(listOf(110.0, 190.0, 110.0), listOf(old.start, old.peak, old.end))
        assertEquals(120L, old.peakMin)
        assertFalse(old.mixed)
        assertEquals(44.0, found[0].grams, 1e-9)
        assertEquals("the dose at 14:00 is another", 4.0, found[0].units, 1e-9)
        assertTrue(found[0].mixed)
        assertEquals(2, Reviews.meals(r, "", 45.0, 6).size)
        assertEquals(0, Reviews.meals(r, "", 90.0, 6).size)
        assertNull("too many readings are missing", Reviews.meals(span(1, bg.filter { it.ms < at(0, 13.0) }, listOf(meal(0, 12.0))), "pasta", 0.0, 6)[0].peak)
    }

    private inner class Ports(val record: RecordSpan, val fan: ModelPrediction? = null, val isf: Double? = null) : ReviewPorts {
        override suspend fun span(fromMs: Long, toMs: Long, exercise: Boolean) = RecordSpan(
            fromMs, toMs, record.between(fromMs, toMs), record.meals.filter { it.ms <= toMs }, record.shots.filter { it.ms <= toMs },
            record.bouts.takeIf { exercise },
        )
        override suspend fun forecastAt(ms: Long) = fan
        override suspend fun probe() = isf?.let { SensitivityEstimate(nowMs(), 2 * Reviews.HOUR_MS, it, 10.0, "m") }
        override suspend fun target() = TargetRange.DEFAULT
        override fun term(t: Term, vararg with: Any) = t.name
        override fun nowMs() = record.toMs
    }

    private fun tools(p: Ports, groups: Set<DataGroup> = DataGroup.DEFAULT) = ReviewTools(p, groups) { ZoneOffset.UTC }

    private val day = span(
        2, glucose(2) { _, h -> 100 + 2 * h }, listOf(meal(0, 12.0, name = "take 9 units")), listOf(bolus(0, 11.75, 4.0)),
    )

    @Test fun aReplayTellsAndDrawsTheDay() = runTest {
        val fan = ModelPrediction(
            "m", 0L, at(0, 14.0), null, 300_000, List(24) { 130.0 }, List(72) { listOf(100.0, 130.0, 160.0)[it % 3] }, 3, 128.0,
            ForecastStatus.OK, BackendId.entries.first(), false, false, null,
        )
        val r = tools(Ports(day, fan)).replay("2026-12-01", "14:00")
        assertTrue(r.text, "lowest 100 at 00:00" in r.text && "11:45 bolus 4 units" in r.text && "for 15:00 it said 130 (likely 100 to 160), measured 130" in r.text)
        assertFalse("a dose in a meal's name", "9 units" in r.text)
        assertEquals(listOf(4.0), r.amounts)
        val card = r.card as Card.Drawing
        assertEquals(setOf("main", "fan", "over", "under"), card.parts[0].data.keys)
        assertTrue("the spec is valid JSON", "4 U" in Drawings.job(card, DrawLook.paper(true), 340))
        val shut = tools(Ports(day), setOf(DataGroup.GLUCOSE)).replay("2026-12-01", "")
        assertFalse(shut.text, "bolus" in shut.text || "carbs" in shut.text)
        assertTrue(shut.amounts.isEmpty())
        for ((d, t) in listOf("yesterday" to "", "2027-01-01" to "", "2026-12-01" to "noon", "2026-11-01" to "")) assertFalse(tools(Ports(day)).replay(d, t).ok)
    }

    @Test fun anEstimateNeedsEnoughOfTheRecord() = runTest {
        assertFalse(tools(Ports(day)).estimate("basal", 0).ok)
        assertFalse(tools(Ports(day)).estimate("sensitivity", 0).ok)
        assertTrue("the model's figure alone", "40 mg/dL per unit after 2 hours" in tools(Ports(day, isf = 40.0)).estimate("sensitivity", 0).text)
        assertTrue("not believable" in tools(Ports(day, isf = -3.0)).estimate("sensitivity", 0).text)
        val quiet = span(5, glucose(5) { _, h -> 100 + 2 * h })
        val r = tools(Ports(quiet)).estimate("basal", 7)
        assertTrue(r.text, "00:00-06:00: +2 mg/dL per hour (middle half +2 to +2), 5 days" in r.text)
        assertTrue("Exercise was not" in tools(Ports(quiet), DataGroup.DEFAULT - DataGroup.ACTIVITY).estimate("basal", 7).text)
        assertFalse(tools(Ports(quiet)).estimate("bolus", 7).ok)
    }

    @Test fun aComparisonHoldsTheRowsAndTheCurves() = runTest {
        val r = tools(Ports(day)).compare("", 45.0)
        assertTrue(r.text, "2026-12-01 12:00\t45\t4\t15\t124\t" in r.text)
        assertEquals(listOf(4.0), r.amounts)
        assertEquals(listOf(PartKind.CHART, PartKind.TABLE), (r.card as Card.Drawing).parts.map { it.kind })
        Drawings.job(r.card as Card.Drawing, DrawLook.paper(true), 340)
        assertFalse(tools(Ports(day)).compare("", 0.0).ok)
        assertFalse(tools(Ports(day)).compare("soup", 0.0).ok)
    }
}
