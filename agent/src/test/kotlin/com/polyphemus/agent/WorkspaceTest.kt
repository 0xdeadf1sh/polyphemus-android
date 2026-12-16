package com.polyphemus.agent

import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Timings
import com.polyphemus.agent.chat.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceTest {
    private val all = DataGroup.entries.toSet()
    private val home = AgentServer("a", "home", "http://10.0.0.2:8080", groups = all)
    private val old = listOf(Msg.User("briefing", briefing = true), Msg.Assistant("You took 7 units."))
    private val with = Workspace("w", "W", 0, 0, old).admit(Audience.of(home))

    private fun sent(w: Workspace) = w.sent.filter { !it.off }

    @Test fun theSameServerKeepsTheConversation() {
        assertEquals(old, sent(with.admit(Audience.of(home))))
        val less = AgentServer("a", "home", home.url, groups = all - DataGroup.PHOTOS)
        val narrow = Workspace("w", "W", 0, 0, old).admit(Audience.of(less))
        assertEquals("more rights lose nothing", old, sent(narrow.admit(Audience.of(home))))
    }

    @Test fun anotherServerOrFewerRightsStartOver() {
        for (next in listOf(home.copy(id = "b"), home.copy(url = "https://elsewhere.example"), home.copy(groups = all - DataGroup.INSULIN))) {
            val w = with.admit(Audience.of(next))
            assertTrue(sent(w).isEmpty())
            assertEquals("still shown to the user", old, w.messages)
            assertTrue("rights given back do not bring it back", sent(w.admit(Audience.of(home))).isEmpty())
        }
    }

    @Test fun aWaitingQuestionGoesAlong() {
        val asked = with.copy(messages = old + Msg.User("And today?"))
        assertEquals(listOf(Msg.User("And today?")), sent(asked.admit(Audience.of(home.copy(id = "b")))))
    }

    @Test fun everyCardSitsUnderItsQuestion() {
        val chart = Placed("c", Card.Note("n"), atMs = 25)
        val kept = Placed("k", Card.Finding("[concerned] Second."), atMs = 26)
        val w = Workspace(
            "w", "W", 0, 0,
            listOf(
                Msg.User("briefing", briefing = true, atMs = 1), Msg.Assistant("[curious] Hello."),
                Msg.User("(It is 2026-12-16 20:40.) One?", atMs = 10), Msg.Assistant("[concerned] First."),
                Msg.User("Two?", atMs = 20), Msg.Assistant("", listOf(ToolCall("t", "sql", "{}"))), Msg.Tool("t", "sql", "1"), Msg.Assistant("Second."),
                Msg.User("Three?", atMs = 30),
            ),
            listOf(chart, kept),
        )
        val turns = w.turns()
        assertEquals(listOf("", "One?", "Two?", "Three?"), turns.map { it.question })
        assertEquals(listOf("Hello.", "First.", "Second.", ""), turns.map { it.answer })
        assertEquals(listOf(chart), turns[2].cards)
        assertEquals("a saved reply is not repeated", 1, turns.sumOf { it.cards.size })
        assertEquals("Second.", (w.saved.single().card as Card.Finding).words)
    }

    @Test fun everythingItDidIsKeptInOrder() {
        val quote = Quote(4.5, 45.0, 7L)
        val made = Placed("c", Card.Note("n"), atMs = 25, call = "t")
        val older = Placed("o", Card.Note("n"), atMs = 25)
        val call = ToolCall("t", "dose_calc", """{"carbs_g":45,"why":"a \"b\""}""")
        val turn = Workspace(
            "w", "W", 0, 0,
            listOf(
                Msg.User("How much?", atMs = 10),
                Msg.Assistant("[curious] First.\n\nStill first.", listOf(call), thought = "Hm.", thoughtMs = 1_200),
                Msg.Tool("t", "dose_calc", "the calculator gives 4.5 units", quote = quote, ms = 400),
                Msg.Assistant("", listOf(ToolCall("u", "sql", "{}"))), Msg.Tool("u", "sql", "error: no such table"),
                Msg.Assistant("It gives 4.5 units.", quote = quote),
                Msg.Assistant("", listOf(ToolCall("v", "sql", "{}"))),
            ),
            listOf(made, older),
        ).turns().single()
        val used = turn.steps.filterIsInstance<Step.Used>()
        assertEquals(
            listOf(
                Step.Thought("Hm.", 1_200, false), Step.Said("First.\n\nStill first.", null), used[0], Step.Shown(made), used[1],
                Step.Said("It gives 4.5 units.", quote), used[2], Step.Shown(older),
            ),
            turn.steps,
        )
        assertEquals("First.\n\nStill first.\n\nIt gives 4.5 units.", turn.answer)
        assertEquals("First.\n\nStill first.\n\nIt gives (expired) units.", turn.expired("(expired)"))
        assertEquals("carbs_g: 45\nwhy: a \"b\"", used[0].asked)
        assertEquals("the calculator gives (expired) units", used[0].expired("(expired)"))
        assertEquals(listOf(false, true, false), used.map { it.failed })
        assertEquals("stopped", null, used[2].result)
    }

    private val long = Workspace(
        "w", "W", 0, 0,
        listOf(Msg.User("One?", atMs = 10), Msg.Assistant("1."), Msg.User("Two?", atMs = 20), Msg.Assistant("2.")),
        listOf(Placed("a", Card.Note("a"), 15), Placed("b", Card.Note("b"), 25), Placed("k", Card.Finding("2."), 26)),
    )

    @Test fun aSummaryStandsForWhatItCovers() {
        val w = long.compacted("They asked twice.")
        assertTrue(sent(w).isEmpty())
        assertEquals("the screen keeps it", 4, w.messages.size)
        val on = w.copy(messages = w.messages + Msg.User("Three?", atMs = 30) + Msg.Assistant("3."))
        assertEquals("an edit after it keeps it", "They asked twice.", on.before(4).summary)
        val back = on.before(2)
        assertEquals("an edit before it brings the messages back", long.messages.take(2), sent(back))
        assertEquals("", back.summary)
        assertEquals("", on.admit(Audience.of(home)).admit(Audience.of(home.copy(id = "b"))).summary)
        assertEquals("twice over, too", long.messages.take(2), sent(on.compacted("All.").before(2)))
    }

    @Test fun anEditNeverBringsBackWhatAnotherServerHeard() {
        val moved = long.admit(Audience.of(home)).admit(Audience.of(home.copy(id = "b")))
        assertTrue(sent(moved.before(2)).isEmpty())
        val after = moved.copy(messages = moved.messages + Msg.User("Three?", atMs = 30)).compacted("Three.")
        assertTrue(sent(after.before(2)).isEmpty())
    }

    @Test fun editingAQuestionDropsWhatFollowedButNotWhatWasSaved() {
        val w = long.before(2)
        assertEquals(long.messages.take(2), w.messages)
        assertEquals(listOf("a", "k"), w.cards.map { it.id })
        assertEquals(listOf("k"), long.cleared().cards.map { it.id })
        assertTrue(long.cleared().messages.isEmpty())
        assertEquals(listOf(0, 2), long.turns().map { it.at })
    }

    @Test fun aCardTheUserAskedForComesLast() {
        val w = long.copy(cards = listOf(Placed("u", Card.Note("u"), 30, call = Placed.BY_USER), Placed("o", Card.Note("o"), 25)))
        assertEquals(listOf("o", "2.", "u"), w.turns().last().steps.map { (it as? Step.Shown)?.card?.id ?: (it as Step.Said).text })
    }

    @Test fun itsOwnStateIsReadable() {
        val stats = AgentStats(contextSize = 8_192)
            .measured(Timings(prompt = 100, cached = 900, promptMs = 100.0, generated = 60, generatedMs = 2_000.0, firstTokenMs = 400))
        val model = RemoteModel("/m/medgemma.gguf", context = 8_192, params = 7_000_000_000)
        val text = SelfReport.text(WorkspaceState(long, stats = stats, serverName = "SECRET"), model, listOf("sql"), diabetic = false)
        for (s in listOf("app mode: general", "medgemma, 7.0 billion", "1060 of 8192", "writes 30.0 tokens", "thinking limit: 128", "temperature 1.0", "90 percent")) {
            assertTrue("$s in $text", s in text)
        }
        assertFalse("SECRET" in text)
        assertEquals("no line reads as a dose", text, DoseGuard.scrub(text, emptyList()))
    }

    @Test fun settingsSurviveStorage() {
        val p = AgentPrefs(off = setOf(ToolGroup.DRAW, ToolGroup.SELF), showSteps = false)
        assertEquals(p, AgentPrefs.decode(p.encode()))
        assertEquals(AgentPrefs(), AgentPrefs.decode("broken"))
        val names = AgentTools.specs(all, images = true, off = p.toolsOff).map { it.name }
        assertTrue(p.toolsOff.none { it in names })
        assertTrue(AgentTools.SQL in names)
        assertEquals("each tool has a switch", AgentTools.specs(all, true).map { it.name }.toSet(), ToolGroup.entries.flatMap { it.tools }.toSet())
    }

    @Test fun generalModeKnowsNoGlucose() {
        val groups = DataGroup.readable(all, diabetic = false)
        val tools = AgentTools.specs(groups, images = true, calculator = false)
        assertTrue(tools.none { it.name in listOf(AgentTools.FORECAST, AgentTools.REPLAY, AgentTools.DOSE, AgentTools.ESTIMATE, AgentTools.COMPARE) })
        val text = Prompt.system(tools, emptyList(), java.time.LocalDate.of(2026, 12, 16), diabetic = false)
        assertTrue("general mode" in text && "Never suggest an insulin dose" in text)
        assertFalse("mg/dL" in text)
        assertEquals(all, DataGroup.readable(all, diabetic = true))
    }

    @Test fun aNoteIsReadOnlyWhereItWasMade() {
        val by = Audience.of(home)
        assertTrue(by.mayRead(by))
        assertFalse(Audience.of(home.copy(id = "b")).mayRead(by))
        assertFalse(Audience.of(home.copy(groups = emptySet())).mayRead(by))
    }
}
