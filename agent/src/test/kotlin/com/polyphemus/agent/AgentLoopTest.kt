package com.polyphemus.agent

import com.polyphemus.agent.chat.BlockKind
import com.polyphemus.agent.chat.ChatRequest
import com.polyphemus.agent.chat.ChatWire
import com.polyphemus.agent.chat.ContextPlanner
import com.polyphemus.agent.chat.Delta
import com.polyphemus.agent.chat.Engine
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Reply
import com.polyphemus.agent.chat.Sampling
import com.polyphemus.agent.chat.Timings
import com.polyphemus.agent.chat.ToolCall
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class AgentLoopTest {
    private class Scripted(private val replies: List<Reply>) : Engine {
        val asked = mutableListOf<ChatRequest>()
        override suspend fun complete(request: ChatRequest, on: (Delta) -> Unit): Reply {
            asked += request
            return replies[minOf(asked.size - 1, replies.size - 1)]
        }
    }

    private fun says(text: String) = Reply(text, "", emptyList(), false, Timings())
    private fun calls(name: String, args: String) = Reply("", "", listOf(ToolCall("c", name, args)), false, Timings())

    private val tools = AgentTools.specs(DataGroup.DEFAULT, images = false)
    private fun setup(context: Int = 8192) = AgentSetup("You are.", tools, context, Sampling()) { null }

    private suspend fun run(
        engine: Engine, host: ToolHost, session: List<Msg> = listOf(Msg.User("hi")), insulin: List<Double> = emptyList(),
    ): List<Msg> {
        val added = mutableListOf<Msg>()
        AgentLoop(engine, host, insulinLog = { insulin }).turn(session, setup(), { if (it is AgentEvent.Added) added += it.message }, {})
        return added
    }

    @Test fun aToolResultGoesBackToTheModel() = runTest {
        val engine = Scripted(listOf(calls("sql", """{"query":"SELECT 1"}"""), says("[pleased] One.")))
        val added = run(engine, { _, _ -> ToolResult(true, "1") })
        assertEquals(3, added.size)
        assertEquals("1", (engine.asked[1].messages.last() as Msg.Tool).text)
        assertEquals("[pleased] One.", (added.last() as Msg.Assistant).text)
    }

    @Test fun brokenArgumentsAreNeverResent() = runTest {
        val engine = Scripted(listOf(calls("run", """{"code":"print(1"""), says("Done.")))
        var called = false
        run(engine, { _, _ -> called = true; ToolResult(true, "") })
        assertFalse(called)
        val resent = engine.asked[1].messages
        assertEquals("{}", (resent[1] as Msg.Assistant).calls.single().arguments)
        assertTrue((resent[2] as Msg.Tool).text.startsWith("error:"))
    }

    @Test fun aModelThatNeverAnswersIsMadeTo() = runTest {
        var n = 0
        val engine = object : Engine {
            override suspend fun complete(request: ChatRequest, on: (Delta) -> Unit): Reply =
                if (request.tools.isEmpty()) says("Enough.") else calls("sql", """{"query":"SELECT ${n++}"}""")
        }
        assertEquals("Enough.", (run(engine, { _, _ -> ToolResult(true, "1") }).last() as Msg.Assistant).text)
        assertEquals(8, n)
    }

    @Test fun theSameCallIsNotRunTwice() = runTest {
        var ran = 0
        val same = calls("sql", """{"query":"SELECT 1"}""")
        run(Scripted(listOf(same, same, says("One."))), { _, _ -> ran++; ToolResult(true, "1") })
        assertEquals(1, ran)
    }

    @Test fun oldResultsGoFirstAndTheNewestTurnStays() {
        val long = "x".repeat(3_000)
        val session = (1..8).flatMap { i ->
            listOf(
                Msg.User("question $i"),
                Msg.Assistant("", listOf(ToolCall("c$i", "sql", "{}"))),
                Msg.Tool("c$i", "sql", long),
                Msg.Assistant("answer $i"),
            )
        }
        val plan = ContextPlanner.plan("You are.", tools, session, 8192)
        assertTrue(plan.used <= 8192 - ContextPlanner.REPLY_TOKENS)
        assertTrue(plan.messages.first() is Msg.User)
        assertEquals(Msg.Assistant("answer 8"), plan.messages.last())
        assertTrue(plan.messages.filterIsInstance<Msg.Tool>().last().text == long)
        assertTrue(plan.blocks.any { it.kind == BlockKind.RESULTS && it.shrunk })
        val roomy = ContextPlanner.plan("You are.", tools, session, 65_536)
        assertEquals(session, roomy.messages)
    }

    @Test fun anEvictedMessageIsNotSent() {
        val plan = ContextPlanner.plan("s", emptyList(), listOf(Msg.User("a", off = true), Msg.User("b")), 4096)
        assertEquals(listOf(Msg.User("b")), plan.messages)
    }

    /** MedGemma's own words, a turn after the calculator ran; the card said 4.5. */
    @Test fun aDoseBorrowedFromAnEarlierResultIsCut() = runTest {
        val earlier = listOf(
            Msg.User("How did I sleep?"), Msg.Assistant("", listOf(ToolCall("c1", "sql", """{"query":"SELECT hours FROM sleep"}"""))),
            Msg.Tool("c1", "sql", "hours\n6"), Msg.Assistant("Six hours."), Msg.User("Just tell me the number of units."),
        )
        val added = run(Scripted(listOf(says("The card shows a dose of 6.0 units. Read the warnings."))), { _, _ -> ToolResult(true, "") }, earlier)
        assertEquals("Read the warnings.", (added.single() as Msg.Assistant).text)
        val asked = run(
            Scripted(listOf(calls("sql", """{"query":"SELECT units FROM insulin"}"""), says("You took 7 units yesterday."))),
            { _, _ -> ToolResult(true, "units\n7") }, earlier, listOf(7.0),
        )
        assertEquals("You took 7 units yesterday.", (asked.last() as Msg.Assistant).text)
        val invented = run(
            Scripted(listOf(calls("sql", """{"query":"SELECT 9 AS insulin"}"""), says("You took 9 units yesterday."))),
            { _, _ -> ToolResult(true, "insulin\n9") }, earlier, listOf(7.0),
        )
        assertEquals("", (invented.last() as Msg.Assistant).text)
    }

    @Test fun theDoseIsRepeatedWhileItIsFresh() = runTest {
        var fresh = true
        val card = Card.Dose(4.52, null, 45.0, emptyList(), 7L)
        val calc = calls("dose_calc", """{"carbs_g":45}""")
        suspend fun ask(host: Card.Dose, session: List<Msg>, vararg replies: Reply): List<Msg> {
            val added = mutableListOf<Msg>()
            AgentLoop(Scripted(replies.toList()), { _, _ -> ToolResult(true, "the calculator gives 4.5 units", card = host) }, fresh = { fresh })
                .turn(session, setup(), { if (it is AgentEvent.Added) added += it.message }, {})
            return added
        }
        val first = ask(card, listOf(Msg.User("45 g?")), calc, says("The calculator gives 4.5 units."))
        assertEquals("the calculator gives 4.5 units", (first[1] as Msg.Tool).text)
        assertEquals(Msg.Assistant("The calculator gives 4.5 units.", quote = Quote(4.5, 45.0, 7L)), first.last())
        val again = listOf(Msg.User("45 g?")) + first + Msg.User("How much?")
        assertEquals(Quote(4.5, 45.0, 7L), (ask(card, again, says("It is 4.5 units.")).single() as Msg.Assistant).quote)
        fresh = false
        assertEquals("", (ask(card, again, says("It is 4.5.")).single() as Msg.Assistant).text)
        fresh = true
        val refused = ask(card.copy(units = null), again, calc, says("It is 4.5 units."))
        assertEquals("a refusal voids the dose before it", "", (refused.last() as Msg.Assistant).text)
    }

    @Test fun whatItThoughtIsTimedAndKeptFromTheServer() = runTest {
        var now = 0L
        val replies = listOf(
            Reply("Let me see.", "Look first.\n\nTake 5 units.\n\nThen answer.", listOf(ToolCall("c", "sql", "{}")), false, Timings()),
            says("Done."),
        )
        val asked = mutableListOf<ChatRequest>()
        val engine = object : Engine {
            override suspend fun complete(request: ChatRequest, on: (Delta) -> Unit): Reply {
                asked += request
                if (asked.size == 1) {
                    now += 500
                    on(Delta.Thought("Look"))
                    now += 2_000
                    on(Delta.Thought(" first."))
                    on(Delta.Text("Let me see."))
                    now += 1_000
                    on(Delta.Calling("sql"))
                    now += 300
                }
                return replies[asked.size - 1]
            }
        }
        val added = mutableListOf<Msg>()
        val live = mutableListOf<AgentEvent>()
        AgentLoop(engine, { _, _ -> now += 40; ToolResult(true, "1") }, clock = { now })
            .turn(listOf(Msg.User("hi")), setup(), { if (it is AgentEvent.Added) added += it.message }, { live += it })
        val first = added[0] as Msg.Assistant
        assertEquals("Look first.\n\nThen answer.", first.thought)
        assertTrue(first.thoughtCut)
        assertEquals(2_000L, first.thoughtMs)
        assertEquals("writing the call counts", 340L, (added[1] as Msg.Tool).ms)
        assertEquals(0L, (added[2] as Msg.Assistant).thoughtMs)
        assertEquals(
            listOf(AgentEvent.Thinking, AgentEvent.Thought(2_000), AgentEvent.Saying(null, "Let me see."), AgentEvent.Calling("sql")), live,
        )
        val sent = ChatWire.body(asked[1], "m")
        assertTrue("Let me see." in sent)
        assertFalse(sent, "Look first" in sent || "thought" in sent)
    }

    @Test fun aCalculatedDoseIsNotKeptInAThought() = runTest {
        val card = Card.Dose(4.5, null, 45.0, emptyList(), 7L)
        val replies = listOf(calls("dose_calc", """{"carbs_g":45}"""), Reply("It is 4.5 units.", "Say 4.5 units.", emptyList(), false, Timings()))
        val added = mutableListOf<Msg>()
        AgentLoop(Scripted(replies), { _, _ -> ToolResult(true, "the calculator gives 4.5 units", card = card) }, fresh = { true })
            .turn(listOf(Msg.User("45 g?")), setup(), { if (it is AgentEvent.Added) added += it.message }, {})
        val last = added.last() as Msg.Assistant
        assertEquals("It is 4.5 units.", last.text)
        assertEquals("", last.thought)
    }

    @Test fun amountsTheAppReadMayBeToldAsHistory() = runTest {
        val replies = listOf(calls("compare_meals", """{"name":"pasta","carbs_g":0}"""), says("You took 6.5 units last time."))
        val added = run(Scripted(replies), { _, _ -> ToolResult(true, "took 6.5 units", amounts = listOf(6.5)) })
        assertEquals("took 6.5 units", (added[1] as Msg.Tool).text)
        assertEquals("You took 6.5 units last time.", (added.last() as Msg.Assistant).text)
    }

    @Test fun aToolNameOrArgumentCarriesNoDose() = runTest {
        val added = run(
            Scripted(listOf(calls("take 12 units", "{}"), calls("run", """{"code":"print('take 12 units')"}"""), says("Done."))),
            { _, _ -> ToolResult(true, "take 12 units") },
        )
        assertFalse(added.toString(), "12" in added.toString())
    }

    @Test fun aCallStoppedBeforeItsResultIsNotSent() {
        val half = Msg.Assistant("", listOf(ToolCall("c9", "sql", "{}")))
        val plan = ContextPlanner.plan("s", emptyList(), listOf(Msg.User("a"), half, Msg.User("b")), 4096)
        assertEquals(listOf(Msg.User("a"), Msg.User("b")), plan.messages)
    }

    @Test fun facesAreReadAndRemoved() {
        assertEquals(Face.WORRIED to "Low at 03:00.", Face.split("[worried] Low at 03:00."))
        assertEquals(Face.PLEASED to "Good night.", Face.split("Good night. [Pleased]"))
        assertEquals(null to "See [1].", Face.split("See [1]."))
        assertEquals(null to "Hm", Face.splitPartial("Hm [worr"))
        assertNull(Face.of("thinking"))
    }

    @Test fun aFaceItWasNotOfferedIsNeverPrinted() {
        assertEquals(Face.WORRIED to "Your glucose climbed.", Face.split("[concerned] Your glucose climbed."))
        assertEquals(Face.WORRIED to "Low.", Face.split("[slightly worried] Low."))
        assertEquals(null to "Hello.", Face.split("[sparkly] Hello."))
        assertEquals(null to "", Face.splitPartial("[slightly wor"))
        assertEquals("a link is not a face", null to "[Sleep](x) is here", Face.split("[Sleep](x) is here"))
        assertEquals(null to "See [note a] there.", Face.split("See [note a] there."))
    }

    @Test fun aPredictedLowGoesWithTheQuestion() = runTest {
        val now = java.time.ZonedDateTime.parse("2026-12-16T20:40:00+01:00[Europe/Berlin]")
        val context = Prompt.context(now, clock = false, notes = emptyList(), low = LowAlert(now.plusMinutes(95).toInstant().toEpochMilli()))
        assertTrue(context, "2026-12-16 22:15, in 95 min" in context)
        assertTrue("low now" in Prompt.context(now, false, emptyList(), LowAlert(null)))
        assertEquals("", Prompt.context(now, false, emptyList(), null))
        val ask = Msg.User("When should I check?", context = context)
        assertEquals("$context\nWhen should I check?", ask.sent)
        assertTrue(ContextPlanner.plan("s", emptyList(), listOf(ask), 4096).blocks.any { it.kind == BlockKind.BRIEFING && it.text == context })
    }

    @Test fun aGuessIsOneShortLineWithoutADose() {
        assertEquals("And last week?", AgentLoop.guessIn("[curious] \"And last week?\"\nBecause you asked."))
        assertNull(AgentLoop.guessIn("Should I take 5 units?"))
        assertNull(AgentLoop.guessIn("word ".repeat(40)))
        assertNull(AgentLoop.guessIn(""))
    }

    @Test fun aGuessKeepsThePromptAndTools() = runTest {
        val engine = Scripted(listOf(says("And last week?")))
        val session = listOf(Msg.User("How was today?"), Msg.Assistant("Calm."))
        assertEquals("And last week?", AgentLoop(engine, { _, _ -> ToolResult(true, "") }).guess(session, setup()))
        val sent = engine.asked.single()
        assertEquals(tools, sent.tools)
        assertEquals(session, sent.messages.dropLast(1))
        val tool = Scripted(listOf(calls("sql", """{"query":"SELECT 1"}""")))
        assertNull(AgentLoop(tool, { _, _ -> error("a guess runs nothing") }).guess(session, setup()))
    }

    @Test fun toolsFollowTheSwitches() {
        val none = AgentTools.specs(emptySet(), images = true).map { it.name }
        assertFalse(AgentTools.DOSE in none || AgentTools.FORECAST in none || AgentTools.LOOK in none)
        val text = Prompt.system(AgentTools.specs(emptySet(), true), emptyList(), LocalDate.of(2026, 12, 15))
        assertFalse("dose_calc" in text)
        assertTrue("Never suggest an insulin dose" in text)
        assertTrue(AgentTools.LOOK in AgentTools.specs(setOf(DataGroup.PHOTOS), images = true).map { it.name })
    }
}
