package com.polyphemus.app.agent

import com.polyphemus.agent.AgentKeys
import com.polyphemus.agent.AgentNote
import com.polyphemus.agent.AgentPrefs
import com.polyphemus.agent.AgentServer
import com.polyphemus.agent.AgentServers
import com.polyphemus.agent.Audience
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.Drawn
import com.polyphemus.agent.LlamaClient
import com.polyphemus.agent.LowAlert
import com.polyphemus.agent.ServerDraft
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.agent.changed
import com.polyphemus.agent.turns
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.ToolCall
import com.polyphemus.agent.sandbox.RecordTable
import com.polyphemus.agent.Prompt
import com.polyphemus.agent.TableDoc
import com.polyphemus.agent.sandbox.Sandbox
import com.polyphemus.agent.sandbox.SandboxReply
import com.polyphemus.analyze.store.Sealer
import com.polyphemus.core.model.TargetRange
import com.polyphemus.sync.InMemoryTokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

class WorkspaceSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    private class XorSealer : Sealer {
        private var key = false
        private fun x(b: ByteArray) = ByteArray(b.size) { (b[it].toInt() xor 0x5a).toByte() }
        override fun seal(plain: ByteArray) = x(plain).also { key = true }
        override fun open(sealed: ByteArray) = x(sealed)
        override fun hasKey() = key
        override fun destroy() { key = false }
    }

    private val web = MockWebServer()
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var says = "Hello."
    @Volatile private var hang = false
    @Volatile private var hangFrom = Int.MAX_VALUE

    private val kv = ConcurrentHashMap<String, String>()
    private val servers = AgentServers({ kv[it] }, { k, v, _ -> kv[k] = v }, InMemoryTokenStore())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sandbox = object : Sandbox {
        override suspend fun load(tables: List<RecordTable>): String? {
            held = tables
            return null
        }
        override suspend fun query(sql: String, maxRows: Int) = SandboxReply(false, "")
        override suspend fun run(code: String) = SandboxReply(false, "")
        override fun close() = Unit
    }
    private val ports = object : AgentPorts {
        override fun forecast() = null
        override suspend fun doseAdvice(carbsG: Double) = Card.Dose(null, null, carbsG, emptyList(), 0L)
        override suspend fun picture(id: String, groups: Set<DataGroup>): ByteArray? = null
        override suspend fun keepPicture(jpeg: ByteArray) = MediaRef("m", MediaKind.IMAGE, "image/jpeg")
        override suspend fun addNote(text: String) = Unit
        override suspend fun draw(d: Card.Drawing) = Drawn.failed("")
        override fun nowMs() = 0L
        override suspend fun span(fromMs: Long, toMs: Long, exercise: Boolean) =
            RecordSpan(fromMs, toMs, emptyList(), emptyList(), emptyList(), null)
        override suspend fun forecastAt(ms: Long) = null
        override suspend fun probe() = null
        override suspend fun target() = TargetRange.DEFAULT
        override fun term(t: Term, vararg with: Any) = t.name
    }
    @Volatile private var low: LowAlert? = null
    @Volatile private var guesses = false
    @Volatile private var diabetic = true

    /** The next reply is a call of the sql tool. */
    @Volatile private var looksUp = false

    /** What the record holds now, and what the sandbox was last given. */
    @Volatile private var models = listOf("first")
    @Volatile private var held = emptyList<RecordTable>()
    @Volatile private var kept = true
    private val record = object : RecordSource {
        override suspend fun build(groups: Set<DataGroup>, nowMs: Long): RecordCopy.Copy {
            kept = true
            val t = RecordTable("model", listOf("id"), models.map { listOf(it) })
            return RecordCopy.Copy(listOf(t), listOf(TableDoc("model", t.columns)))
        }
        override fun forget() {
            kept = false
        }
    }

    /** How many requests still find the server loading its model. */
    @Volatile private var loading = 0
    private lateinit var store: WorkspaceStore
    private lateinit var session: WorkspaceSession

    @Before fun start() {
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                loading > 0 -> { loading--; MockResponse().setResponseCode(503) }
                request.path.orEmpty().startsWith("/v1/models") -> MockResponse().setBody("""{"data":[{"id":"m"}]}""")
                request.path.orEmpty().startsWith("/props") -> MockResponse().setBody("""{"default_generation_settings":{"n_ctx":8192}}""")
                else -> {
                    asked += request.body.readUtf8()
                    if (hang || asked.size >= hangFrom) {
                        MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    } else if (looksUp) {
                        looksUp = false
                        val call = """{"index":0,"id":"c1","function":{"name":"sql","arguments":"{\"query\":\"SELECT 1\"}"}}"""
                        MockResponse().setBody("""data: {"choices":[{"delta":{"tool_calls":[$call]}}]}""" + "\n\ndata: [DONE]\n\n")
                    } else {
                        MockResponse().setBody("""data: {"choices":[{"delta":{"content":"$says"}}]}""" + "\n\ndata: [DONE]\n\n")
                    }
                }
            }
        }
        web.start()
        store = WorkspaceStore(tmp.newFolder("workspaces"), XorSealer())
        kv[AgentKeys.REMOTE] = "1"
        val client = LlamaClient({ kv[AgentKeys.REMOTE] == "1" }, { false }, servers::apiKey)
        session = WorkspaceSession(
            store, servers, client, sandbox, record,
            { _, _ -> ports }, scope, { diabetic }, { AgentPrefs() }, { low }, { guesses }, { null },
        )
    }

    @After fun stop() {
        scope.cancel()
        web.shutdown()
    }

    private suspend fun add(id: String?, groups: Set<DataGroup>): AgentServer {
        val s = servers.save(ServerDraft(id, "s", "http://${web.hostName}:${web.port}", true, groups = groups))!!
        servers.pick(s.id, "m")
        return s
    }

    private suspend fun until(what: (WorkspaceState) -> Boolean) = withTimeout(10_000) { session.state.first(what) }
    private suspend fun rest() = until { it.boot == Boot.AWAKE && !it.busy }

    private suspend fun ask(q: String) {
        val n = asked.size
        session.say(q)
        requests(n + 1)
        until { !it.busy }
    }

    /** The server's count is not part of the state, so it is polled. */
    private suspend fun requests(n: Int) = withTimeout(10_000) { while (asked.size < n) delay(10) }

    @Test fun anotherServerNeverSeesTheConversation() = runBlocking {
        add(null, DataGroup.DEFAULT)
        says = "SECRET answer."
        session.open(store.create("w").id)
        rest()
        ask("SECRET question")
        ask("SECRET too")
        assertTrue("the same server keeps it", "SECRET answer" in asked.last())
        add(null, DataGroup.DEFAULT)
        says = "Hi."
        ask("And now?")
        assertFalse("SECRET" in asked.last())
        assertTrue("And now?" in asked.last())
        assertTrue("still in the history", session.state.value.workspace.toString().contains("SECRET question"))
    }

    @Test fun aReplyIsOnShowOnceAndItsStepsAreStored() = runBlocking {
        add(null, DataGroup.DEFAULT)
        val id = store.create("w").id
        session.open(id)
        rest()
        ask("Well?")
        val s = session.state.value
        assertEquals("", s.saying)
        assertEquals("Hello.", s.workspace!!.turns().single().answer)
        val steps = listOf(
            Msg.Assistant("", listOf(ToolCall("c", "sql", "{}")), thought = "Hm.", thoughtMs = 900L, thoughtCut = true),
            Msg.Tool("c", "sql", "1", ms = 40L),
        )
        store.save(s.workspace!!.copy(messages = s.workspace!!.messages + steps))
        assertEquals(steps, store.open(id)!!.messages.takeLast(2))
    }

    @Test fun anEditedQuestionReplacesWhatFollowed() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("w").id)
        rest()
        ask("First?")
        ask("SECRET question")
        session.rewrite(2, "Better question")
        requests(3)
        until { !it.busy }
        assertEquals(listOf("First?", "Better question"), session.state.value.workspace!!.turns().map { it.question })
        assertTrue("First?" in asked.last() && "Better question" in asked.last())
        assertFalse("SECRET" in asked.last())
        assertTrue(session.again())
        requests(4)
        until { !it.busy }
        assertEquals(2, session.state.value.workspace!!.turns().size)
    }

    @Test fun compactingLeavesTheSummaryInTheContext() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("w").id)
        rest()
        ask("SECRET question")
        says = "They asked one thing."
        session.compact()
        requests(2)
        until { !it.busy && it.workspace?.summary == "They asked one thing." }
        assertEquals("still on the screen", 1, session.state.value.workspace!!.turns().size)
        ask("And now?")
        assertTrue("They asked one thing." in asked.last())
        assertFalse("SECRET" in asked.last())
        session.clear()
        until { it.workspace?.messages?.isEmpty() == true }
        ask("Afresh?")
        assertFalse("They asked one thing.\\nAfresh" in asked.last() || "summary of the conversation" in asked.last())
    }

    @Test fun generalModeTellsNothingOfGlucose() = runBlocking {
        add(null, DataGroup.DEFAULT)
        low = LowAlert(null)
        session.open(store.create("w").id)
        rest()
        ask("SECRET glucose")
        assertTrue("diabetic mode" in asked.last() && "glucose is low now" in asked.last() && "dose_calc" in asked.last())
        diabetic = false
        ask("And now?")
        assertTrue("general mode" in asked.last())
        assertFalse("SECRET" in asked.last() || "glucose is low now" in asked.last() || "dose_calc" in asked.last())
        assertFalse(session.runHere("dose_calc", kotlinx.serialization.json.JsonObject(emptyMap())))
    }

    @Test fun aServerStillLoadingIsWaitedFor() = runBlocking {
        add(null, DataGroup.DEFAULT)
        loading = 1
        session.open(store.create("w").id)
        rest()
        assertNull(session.state.value.trouble)
        loading = 1
        ask("Well?")
        until { !it.busy && it.workspace?.turns()?.single()?.answer == "Hello." }
        assertEquals(Boot.AWAKE, session.state.value.boot)
    }

    @Test fun onlyANameTheAppMadeUpIsForTheModelToReplace() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("SECRET 1", named = false).id)
        rest()
        ask("Sleep?")
        assertTrue("no name yet" in asked.last())
        assertFalse("the name itself is not sent", "SECRET" in asked.last())
        session.rename("Sleep")
        session.rewrite(0, "Sleep?")
        requests(2)
        until { !it.busy }
        assertFalse("no name yet" in asked.last())
    }

    @Test fun everyQuestionSeesTheRecordAsItIsThen() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("w").id)
        rest()
        looksUp = true
        session.say("How many models?")
        requests(2)
        until { !it.busy }
        assertEquals(1, held.single().rows.size)
        assertFalse("nothing was looked up before it", Prompt.REREAD in asked.last())

        models = listOf("first", "second", "third")
        ask("And now?")
        assertEquals(3, held.single().rows.size)
        assertEquals("said with the later question alone", 2, asked.last().split(Prompt.REREAD).size)

        models = listOf("first")
        assertTrue(session.again())
        requests(4)
        until { !it.busy }
        assertEquals(1, held.single().rows.size)
        session.close().join()
        assertFalse("nothing is kept once it is closed", kept)
    }

    @Test fun aNoteAddedMidwayGoesWithTheNextQuestionOnce() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("w").id)
        rest()
        session.userNote("I run on Mondays")
        ask("One?")
        session.userNote("I run")
        ask("Two?")
        ask("Three?")
        val last = asked.last()
        assertEquals(2, last.split("- I run on Mondays").size)
        assertEquals(2, last.split("- I run\\n").size)
    }

    @Test fun openingAsksTheModelNothing() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("w").id)
        rest()
        delay(200)
        assertTrue(asked.isEmpty())
        assertTrue(session.state.value.workspace!!.messages.isEmpty())
    }

    @Test fun aGuessFollowsAReplyAndLeavesNoTrace() = runBlocking {
        add(null, DataGroup.DEFAULT)
        guesses = true
        says = "And last week?"
        session.open(store.create("w").id)
        rest()
        session.say("How was today?")
        until { it.guess == "And last week?" && !it.guessing }
        assertEquals(2, asked.size)
        assertEquals("not kept in the conversation", 2, session.state.value.workspace!!.messages.size)
        session.guessOff()
        assertEquals("", session.state.value.guess)
    }

    @Test fun withoutTheSwitchNothingIsSentAfterTheReply() = runBlocking {
        add(null, DataGroup.DEFAULT)
        session.open(store.create("w").id)
        rest()
        ask("How was today?")
        delay(200)
        assertEquals(1, asked.size)
        assertEquals("", session.state.value.guess)
    }

    @Test fun switchingGuessesOffEndsTheOneUnderWay() = runBlocking {
        add(null, DataGroup.DEFAULT)
        guesses = true
        session.open(store.create("w").id)
        rest()
        hangFrom = 2
        session.say("How was today?")
        requests(2)
        until { it.guessing }
        session.guessOff()
        until { !it.guessing }
        assertEquals("", session.state.value.guess)
        assertNull("the reply itself stands", session.state.value.trouble)
    }

    @Test fun sharedNotesAreRewordedAndDeleted() = runBlocking {
        val by = Audience("s http://s", DataGroup.DEFAULT)
        val (a, b) = listOf("a", "b").map { AgentNote(it, by) }
        store.changeNotes { it + a + b }
        store.changeNotes { it.changed(a, " c ") }
        assertEquals(listOf("c", "b"), store.notes().map { it.text })
        assertEquals("its readers stay the same", by, store.notes().first().by)
        store.changeNotes { it.changed(b, null) }
        assertEquals(listOf("c"), store.shared.value.map { it.text })
        store.changeNotes { it.changed(b, "gone already") }
        assertEquals(1, store.notes().size)
    }

    @Test fun aPredictedLowIsToldOnlyWithGlucoseAllowed() = runBlocking {
        val s = add(null, DataGroup.DEFAULT)
        low = LowAlert(System.currentTimeMillis() + 95 * 60_000L)
        session.open(store.create("w").id)
        rest()
        ask("When should I check?")
        assertTrue("low glucose predicted" in asked.last())
        assertEquals("When should I check?", session.state.value.workspace!!.turns().single().question)
        add(s.id, DataGroup.DEFAULT - DataGroup.GLUCOSE)
        ask("And now?")
        assertFalse("low glucose predicted" in asked.last())
    }

    @Test fun aGroupSwitchedOffTakesWhatWasSaidWithIt() = runBlocking {
        val s = add(null, DataGroup.DEFAULT)
        says = "SECRET answer."
        session.open(store.create("w").id)
        rest()
        ask("SECRET question")
        add(s.id, DataGroup.DEFAULT - DataGroup.INSULIN)
        ask("And now?")
        assertFalse("SECRET" in asked.last())
    }

    @Test fun aReplyUnderWayEndsWithTheSwitch() = runBlocking {
        add(null, DataGroup.DEFAULT)
        hang = true
        session.open(store.create("w").id)
        rest()
        session.say("Well?")
        requests(1)
        session.blocked(Trouble.OFFLINE)
        until { !it.busy && it.trouble == Trouble.OFFLINE }
        val changed = add(servers.selectedId(), emptySet())
        session.retry()
        requests(2)
        session.serverChanged(changed)
        assertTrue("its own rights are no reason to stop", session.state.value.busy)
        session.serverChanged(changed.copy(url = "https://elsewhere.example"))
        until { !it.busy }
        Unit
    }

    @Test fun openingRightAfterClosingKeepsTheNewWorkspace() = runBlocking {
        add(null, DataGroup.DEFAULT)
        val a = store.create("a").id
        val b = store.create("b").id
        repeat(20) {
            session.open(a)
            session.close()
            session.open(b)
            assertEquals(b, rest().workspace?.id)
        }
        session.close().join()
        assertNull(session.state.value.workspace)
    }

    @Test fun workspacesAreSealedAndDeletedWhole() = runBlocking {
        val w = store.create("SECRET name")
        val ref = store.addMedia(w.id, MediaKind.IMAGE, "image/jpeg", "SECRET".toByteArray())
        val dir = tmp.root.resolve("workspaces")
        assertTrue(dir.listFiles().orEmpty().none { "SECRET" in String(it.readBytes(), Charsets.ISO_8859_1) })
        val copy = store.duplicate(w.id, "copy")!!
        store.delete(w.id)
        assertNull(store.open(w.id))
        assertNull(store.mediaBytes(w.id, ref))
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith(w.id) })
        assertEquals("copy", store.open(copy.id)?.name)
        store.wipe()
        assertTrue(dir.listFiles().orEmpty().isEmpty())
    }
}
