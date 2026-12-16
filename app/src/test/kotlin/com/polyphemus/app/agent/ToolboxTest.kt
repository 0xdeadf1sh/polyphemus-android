package com.polyphemus.app.agent

import com.polyphemus.agent.Card
import com.polyphemus.agent.CardSize
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.Placed
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.sandbox.RecordTable
import com.polyphemus.agent.sandbox.Sandbox
import com.polyphemus.agent.sandbox.SandboxReply
import com.polyphemus.core.model.BackendId
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.ModelPrediction
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class ToolboxTest {
    private var reply = SandboxReply(true, "ok")
    private var prediction: ModelPrediction? = null
    private var dose = Card.Dose(4.5, null, 45.0, listOf("Skipped 5.0 U"), NOW)
    private val notes = mutableListOf<String>()

    private val sandbox = object : Sandbox {
        override suspend fun load(tables: List<RecordTable>): String? = null
        override suspend fun query(sql: String, maxRows: Int) = reply
        override suspend fun run(code: String) = reply
        override fun close() = Unit
    }
    private val ports = object : AgentPorts {
        override fun forecast() = prediction
        override suspend fun doseAdvice(carbsG: Double) = dose
        override suspend fun picture(id: String, groups: Set<DataGroup>) =
            if (id == "eye1" && DataGroup.PHOTOS in groups) byteArrayOf(1) else null
        override suspend fun keepPicture(jpeg: ByteArray) = MediaRef("m", MediaKind.IMAGE, "image/jpeg")
        override suspend fun addNote(text: String) { notes += text }
        override fun nowMs() = NOW
    }

    private fun box(groups: Set<DataGroup> = DataGroup.entries.toSet()) = Toolbox(sandbox, ports, groups)
    private fun args(vararg a: Pair<String, Any>) =
        JsonObject(a.associate { (k, v) -> k to if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) })

    private fun fan(status: ForecastStatus = ForecastStatus.OK, ageMin: Long = 2) = ModelPrediction(
        modelId = "m", cycleTsMs = NOW, anchorTsMs = NOW - ageMin * 60_000, stepMs = 300_000,
        medianBg = List(24) { 120.0 + it }, bandsMgdl = List(24 * 3) { listOf(90.0, 120.0, 170.0)[it % 3] }, nQuantiles = 3,
        lastBg = 119.0, status = status, backend = BackendId.entries.first(), selected = true, stale = false, latencyMs = null,
    )

    @Test fun theModelNeverHearsTheDose() = runTest {
        val r = box().call("dose_calc", args("carbs_g" to 45))
        assertEquals(dose, r.card)
        assertFalse("4.5" in r.text || "5.0" in r.text)
        dose = dose.copy(units = null, lines = listOf("Reading 18 min old"))
        assertTrue("refused" in box().call("dose_calc", args("carbs_g" to 0)).text)
        dose = dose.copy(units = 0.0, rescueCarbsG = 15.0)
        val rescue = box().call("dose_calc", args("carbs_g" to 0)).text
        assertTrue("fast carbs" in rescue)
        assertFalse("15" in rescue)
    }

    @Test fun aSwitchedOffGroupHasNoTool() = runTest {
        val shut = box(DataGroup.entries.toSet() - DataGroup.INSULIN)
        assertFalse(shut.call("dose_calc", args("carbs_g" to 45)).ok)
        assertFalse(box(emptySet()).call("forecast", args()).ok)
        assertFalse(box(DataGroup.DEFAULT).call("look", args("id" to "eye1")).ok)
        assertTrue(box().call("look", args("id" to "eye1")).media.isNotEmpty())
    }

    @Test fun aStaleOrRefusedForecastIsWithheld() = runTest {
        assertFalse(box().call("forecast", args()).ok)
        prediction = fan()
        assertTrue("in 120 min 143 (likely 90 to 170)" in box().call("forecast", args()).text)
        prediction = fan(ageMin = 20)
        assertFalse(box().call("forecast", args()).ok)
        prediction = fan(status = ForecastStatus.entries.first { it != ForecastStatus.OK })
        assertFalse(box().call("forecast", args()).ok)
    }

    @Test fun aChartIsDescribedInWords() = runTest {
        reply = SandboxReply(
            true, "", columns = listOf("ts", "mgdl"),
            rows = listOf(listOf("2026-12-15 08:05", "140"), listOf("2026-12-15 08:00", "90"), listOf("bad", "1")),
        )
        val r = box().call("plot", args("query" to "q", "title" to "Morning"))
        assertEquals("shown to the user: 2 points, first 90, last 140, lowest 90, highest 140", r.text)
        assertEquals(listOf(90.0, 140.0), (r.card as Card.Chart).values)
        reply = SandboxReply(true, "", columns = listOf("ts", "v"), rows = listOf(listOf("2026-12-15", "1")))
        assertFalse(box().call("plot", args("query" to "q")).ok)
    }

    @Test fun aDraftIsCheckedButNeverSaved() = runTest {
        val bp = box().call("draft_entry", args("kind" to "blood_pressure", "value" to 128, "value2" to 82))
        assertEquals(Card.Draft("blood_pressure", 128.0, 82.0, "", NOW), bp.card)
        assertTrue("not saved" in bp.text)
        assertFalse(box().call("draft_entry", args("kind" to "blood_pressure", "value" to 82, "value2" to 128)).ok)
        assertFalse(box().call("draft_entry", args("kind" to "weight", "value" to 900, "value2" to 0)).ok)
        assertFalse(box().call("draft_entry", args("kind" to "insulin", "value" to 4, "value2" to 0)).ok)
        assertTrue(box().call("draft_entry", args("kind" to "sleep", "value" to 7.5, "value2" to 0)).ok)
        assertTrue(box().call("draft_entry", args("kind" to "meal", "value" to 27, "label" to "banana")).ok)
    }

    @Test fun longResultsAreCutOnALine() = runTest {
        reply = SandboxReply(true, (1..900).joinToString("\n") { "row $it" })
        val text = box().call("sql", args("query" to "q")).text
        assertTrue(text.length < 1_900 && "aggregate in SQL" in text)
        reply = SandboxReply(false, "no such table: x")
        assertEquals("error: no such table: x", box().call("sql", args("query" to "q")).text)
        assertFalse(box().call("sql", args()).ok)
        assertFalse(box().call("rm", args()).ok)
    }

    @Test fun notesAreKept() = runTest {
        box().call("note", args("text" to "Runs on Tuesdays"))
        assertFalse(box().call("note", args("text" to "Should take 6 units at dinner")).ok)
        assertEquals(listOf("Runs on Tuesdays"), notes)
    }

    @Test fun timesReadBothWays() {
        val utc = ZoneId.of("UTC")
        assertEquals(1_765_785_900_000L, RecordCopy.instant("2025-12-15 08:05", utc))
        assertEquals("2025-12-15 12:05", RecordCopy.stamp(1_765_785_900_000L, 240))
        assertEquals(RecordCopy.instant("2025-12-15 00:00", utc), RecordCopy.instant("2025-12-15", utc))
        assertNull(RecordCopy.instant("Tuesday", utc))
    }

    @Test fun newCardsNeverOverlap() {
        val cards = mutableListOf<Placed>()
        repeat(9) {
            val card = if (it % 3 == 0) Card.Draft("meal", 1.0, null, "", 0L) else Card.Note("n")
            val (x, y) = CardLayout.next(cards, CardSize.height(card))
            cards += Placed("$it", card, x, y, 0L)
        }
        for (a in cards) for (b in cards) if (a !== b && a.y <= b.y) {
            assertTrue(kotlin.math.abs(a.x - b.x) >= CardSize.W || b.y - a.y >= CardSize.height(a.card))
        }
    }

    @Test fun onlyLoggedAmountsAndDailyTotalsMayBeRepeated() {
        val doses = listOf(Triple("d1", "BOLUS", 4.0), Triple("d1", "BOLUS", 7.0), Triple("d1", "BASAL", 12.0), Triple("d2", "BOLUS", 3.0))
        assertEquals(setOf(4.0, 7.0, 12.0, 3.0, 23.0, 11.0), RecordCopy.amounts(doses))
    }

    @Test fun modelTextOnACardNamesNoDose() = runTest {
        val meal = box().call("draft_entry", args("kind" to "meal", "value" to 27, "label" to "take 12 units now"))
        assertEquals("", (meal.card as Card.Draft).label)
        reply = SandboxReply(
            true, "", columns = listOf("ts", "take 12 units"),
            rows = listOf(listOf("2026-12-15 08:05", "140"), listOf("2026-12-15 08:00", "90")),
        )
        assertEquals("", (box().call("plot", args("query" to "q", "title" to "Bolus 9")).card as Card.Chart).title)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
