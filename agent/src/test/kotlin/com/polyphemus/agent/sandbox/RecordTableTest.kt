package com.polyphemus.agent.sandbox

import org.junit.Assert.assertEquals
import org.junit.Test

class RecordTableTest {
    private fun bg(vararg v: Int?, columns: List<String> = listOf("ts", "mgdl")) =
        RecordTable("bg", columns, v.mapIndexed { i, mgdl -> listOf("t$i", mgdl) })

    @Test fun onlyTheRowsBothBeginWithAreKept() {
        assertEquals(2, bg(100, 101, 102).shared(bg(100, 101)))
        assertEquals("shorter than before", 1, bg(100).shared(bg(100, 101)))
        assertEquals("one was changed", 1, bg(100, 99, 102).shared(bg(100, 101, 102)))
        assertEquals(0, bg(100).shared(null))
        assertEquals(0, bg(100).shared(bg(100, columns = listOf("ts", "other"))))
    }

    @Test fun keptRowsAreNotSentAgain() {
        assertEquals("""{"name":"bg","columns":["ts","mgdl"],"keep":1,"rows":[["t1",null]]}""", bg(100, null).toJson(1).toString())
    }
}
