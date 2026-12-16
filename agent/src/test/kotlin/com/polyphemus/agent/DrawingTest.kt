package com.polyphemus.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawingTest {
    private val line = """{"mark":"line"}"""
    private fun bg(vararg at: String) = Rows(listOf("ts", "mgdl"), at.map { listOf("2026-12-15 $it", "120") })

    @Test fun aReportIsCutAtItsFences() {
        val parts = Drawings.blocks("# Week\nText\n```chart\n{\"a\":1}\n```\nMore\n```sql\nSELECT 1\n```\n```mermaid\nflowchart TD")
        assertEquals(
            listOf(PartKind.TEXT, PartKind.CHART, PartKind.TEXT, PartKind.TABLE, PartKind.DIAGRAM), parts.map { it.kind },
        )
        assertEquals("flowchart TD", parts.last().text)
        assertEquals("{\"a\":1}", parts[1].text)
    }

    @Test fun furtherQueriesAreNamed() {
        val q = Drawings.named("meals: SELECT ts, name FROM meal;\nwalks: select ts from exercise\nwhere kind = 'walk: long'")
        assertEquals(setOf("meals", "walks"), q.keys)
        assertEquals("SELECT ts, name FROM meal", q["meals"])
        assertTrue(q.getValue("walks").endsWith("'walk: long'"))
        assertTrue(Drawings.named("").isEmpty())
    }

    @Test fun aLineStopsWhereReadingsStop() {
        val t = bg("08:00", "08:05", "08:10", "11:00", "11:05")
        val rows = Drawings.gapped(t, line).rows
        assertEquals(listOf("2026-12-15 08:15", null), rows[3])
        assertEquals(6, rows.size)
        assertEquals("bars have no line to break", t, Drawings.gapped(t, """{"mark":"bar"}"""))
        assertEquals("a count would count it", t, Drawings.gapped(t, """{"mark":"line","y":{"aggregate":"count"}}"""))
        assertEquals("a row a day is no gap", 2, Drawings.gapped(bg("08:00", "20:00"), line).rows.size)
    }

    @Test fun insulinIsReadNotMadeUp() {
        assertTrue(Drawings.inventsInsulin("SELECT 5 AS recommended_units", listOf("recommended_units")))
        assertTrue(Drawings.inventsInsulin("SELECT 5 AS dose FROM bg", listOf("dose")))
        assertFalse(Drawings.inventsInsulin("SELECT date(ts) AS day, sum(units) AS units FROM insulin GROUP BY day", listOf("day", "units")))
        assertFalse(Drawings.inventsInsulin("SELECT ts, mgdl FROM bg", listOf("ts", "mgdl")))
    }

    @Test fun theJobCarriesNumbersAsNumbers() {
        val d = Card.Drawing("t", listOf(DrawPart(PartKind.CHART, line, mapOf("main" to Rows(listOf("ts", "v"), listOf(listOf("2026-12-15", "1.5"), listOf("x", null)))))))
        val part = Json.parseToJsonElement(Drawings.job(d, DrawLook.paper(true), 340)).jsonObject.getValue("parts").jsonArray[0].jsonObject
        assertEquals("""[{"ts":"2026-12-15","v":1.5},{"ts":"x","v":null}]""", part.getValue("data").jsonObject.getValue("main").toString())
        assertEquals(line, part.getValue("spec").toString())
    }

    @Test fun aResultIsReadOrRefused() {
        val ok = Drawn.parse("""{"ok":true,"html":"<p>a</p>","style":"","height":12,"notes":["n"]}""")
        assertNull(ok.error)
        assertEquals(12, ok.height)
        assertTrue("default-src 'none'" in ok.page())
        assertEquals("no column x", Drawn.parse("""{"ok":false,"error":"no column x"}""").error)
        assertEquals("nothing was drawn", Drawn.parse("null").error)
    }
}
