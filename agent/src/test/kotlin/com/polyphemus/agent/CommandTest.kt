package com.polyphemus.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CommandTest {
    private val today = LocalDate.of(2026, 12, 16)
    private fun read(s: String, diabetic: Boolean = true) = Command.read(s, diabetic, today)

    @Test fun everyExampleRuns() {
        Command.entries.forEach { assertTrue(it.example, (read(it.example) as? Typed.Run)?.command == it) }
    }

    @Test fun numbersAndWordsArePickedApart() {
        assertEquals(Typed.Run(Command.MEAL, "pasta al forno", 45.5), read("/meal 45,5g pasta al forno"))
        assertEquals("a word is not a unit", Typed.Run(Command.MEAL, "grapes", 45.0), read("/meal 45 grapes"))
        assertEquals(Typed.Run(Command.BP, "", 120.0, 80.0), read("/BP 120 80"))
        assertEquals(Typed.Run(Command.REPORT, "", 7.0), read("/report"))
        assertEquals(Typed.Run(Command.DAY, "2026-12-16"), read(" /day "))
        assertEquals(Typed.Run(Command.DAY, "2026-12-13"), read("/day 3"))
    }

    @Test fun whatMakesNoSenseIsNotRun() {
        assertNull(read("how was /day"))
        assertEquals(Typed.Unknown, read("/"))
        assertEquals(Typed.Unknown, read("/meall 45"))
        for (s in listOf("/meal", "/meal pasta", "/dose", "/dose lots", "/weight 70 80", "/bp 120", "/day 2026-12-17", "/day soon", "/report 1", "/clear all", "/rename")) {
            assertTrue(s, read(s) is Typed.Unfit)
        }
    }

    @Test fun generalModeHasNoGlucoseCommands() {
        assertEquals(Typed.Unknown, read("/dose 45", diabetic = false))
        assertTrue(Command.matching("/", false).none { it.diabetic })
        assertEquals(listOf(Command.REPORT), Command.matching("/rep", false))
        assertEquals(emptyList<Command>(), Command.matching("/rep 7", false))
        assertEquals(listOf(Command.MEAL), Command.matching("/meal 4", false))
    }
}
