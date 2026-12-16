package com.polyphemus.app.agent

import com.polyphemus.agent.AgentEvent
import com.polyphemus.agent.AgentException
import com.polyphemus.agent.AgentFail
import com.polyphemus.agent.AgentLoop
import com.polyphemus.agent.AgentNote
import com.polyphemus.agent.AgentServer
import com.polyphemus.agent.AgentServers
import com.polyphemus.agent.AgentSetup
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Audience
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Card
import com.polyphemus.agent.CardSize
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.Face
import com.polyphemus.agent.LlamaClient
import com.polyphemus.agent.Placed
import com.polyphemus.agent.Prompt
import com.polyphemus.agent.RemoteModel
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.Workspace
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.agent.chat.ChatRequest
import com.polyphemus.agent.chat.Delta
import com.polyphemus.agent.chat.Engine
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Reply
import com.polyphemus.agent.chat.withOff
import com.polyphemus.agent.sandbox.Sandbox
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/** A picture or a clip on its way to the model. */
class Attachment(val kind: MediaKind, val mime: String, val bytes: ByteArray)

/** The one open workspace: wakes the model, runs its turns, keeps what they produce. */
@OptIn(DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WorkspaceSession(
    private val store: WorkspaceStore,
    private val servers: AgentServers,
    private val client: LlamaClient,
    private val sandbox: Sandbox,
    /** [RecordCopy.build]. */
    private val record: suspend (Set<DataGroup>, Long) -> RecordCopy.Copy,
    /** Built per workspace, so a photo is stored with the cards that use it. */
    private val ports: (keep: suspend (ByteArray) -> MediaRef, note: suspend (String) -> Unit) -> AgentPorts,
    private val scope: CoroutineScope,
    /** Diabetes mode: without it the app has no calculator screen to show. */
    private val calculatorOffered: suspend () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private class Ready(
        val loop: AgentLoop,
        val setup: AgentSetup,
        val day: LocalDate,
        val server: AgentServer,
        /** When the record was copied; readings keep arriving after it. */
        val atMs: Long,
    )

    private val _state = MutableStateFlow(WorkspaceState())
    val state: StateFlow<WorkspaceState> = _state.asStateFlow()

    private val jobs = Any()
    @Volatile private var job: Job? = null
    @Volatile private var ready: Ready? = null
    private val saves = Mutex()

    /** Opens [id] and connects. A workspace with nothing in it gets the waking turn. */
    fun open(id: String, openedFrom: String?) {
        // Before the job starts: the screen that follows must not see a session with nothing open.
        job?.cancel()
        _state.value = WorkspaceState(boot = Boot.CONNECTING, face = Face.SLEEPING)
        replaceJob {
            ready = null
            val w = store.open(id) ?: run { _state.value = WorkspaceState(); return@replaceJob }
            _state.value = WorkspaceState(workspace = w, saying = lastWords(w), boot = Boot.CONNECTING, face = Face.SLEEPING)
            wake(openedFrom)
        }
    }

    /** After a failure, or when a switch that was in the way has changed. */
    fun retry() = replaceJob {
        if (_state.value.workspace == null) return@replaceJob
        ready = null
        _state.update { it.copy(boot = Boot.CONNECTING, trouble = null, face = Face.SLEEPING) }
        if (wake(null)) return@replaceJob
        val r = ready ?: return@replaceJob
        val sent = _state.value.workspace?.sent.orEmpty().filter { !it.off }
        // A question, or a tool's result, that no reply has followed.
        if (sent.lastOrNull().let { it is Msg.User || it is Msg.Tool }) {
            turn(r, sent.filterIsInstance<Msg.User>().lastOrNull()?.takeIf { !it.briefing }?.text.orEmpty())
        }
    }

    /** Runs to its end even when another workspace is opened meanwhile; that one waits for it. */
    fun close(): Job = synchronized(jobs) {
        val was = job
        was?.cancel()
        scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) {
                was?.join()
                sandbox.close()
                ready = null
                saves.withLock {
                    val w = _state.value.workspace ?: return@withLock
                    try {
                        store.sweep(w)
                    } catch (e: Exception) {
                        Timber.w("workspace not swept: %s", e.javaClass.simpleName)
                    }
                    _state.update { if (it.workspace?.id == w.id) WorkspaceState() else it }
                }
            }
        }.also { job = it }
    }

    /** The workspace could not even be created; leaving the page and coming back tries again. */
    fun cannotOpen() = fail(Trouble.SANDBOX)

    /** Nothing may be sent any more: whatever is under way ends now. */
    fun blocked(why: Trouble) {
        val s = _state.value
        if (s.workspace == null || (!s.busy && (s.boot == null || s.boot == Boot.AWAKE))) return
        job?.cancel()
        fail(why)
    }

    /** [now] is the server as it stands; a reply allowed by what it was before ends. */
    fun serverChanged(now: AgentServer?) {
        val r = ready ?: return
        if (_state.value.busy && r.server != now) stop()
    }

    fun say(text: String, attachments: List<Attachment> = emptyList()) {
        if (text.isBlank() && attachments.isEmpty()) return
        replaceJob {
            val w = _state.value.workspace ?: return@replaceJob
            _state.update { it.copy(busy = true, trouble = null, face = Face.THINKING, saying = "", doseRemoved = false) }
            val refs = attachments.map { store.addMedia(w.id, it.kind, it.mime, it.bytes) }
            val now = clock()
            val quiet = now - (w.messages.filterIsInstance<Msg.User>().lastOrNull()?.atMs ?: 0L) > CLOCK_GAP_MS
            val said = if (quiet) Prompt.timed(local(now), text) else text
            add(Msg.User(said.trim(), refs, now))
            val r = current() ?: return@replaceJob
            turn(r, question = text)
        }
    }

    /** Ends the reply under way; what it had already done is kept. */
    fun stop() {
        job?.cancel()
        _state.update { it.copy(busy = false, tool = null, boot = it.boot?.let { Boot.AWAKE }, face = Face.NEUTRAL) }
    }

    fun edit(change: (Workspace) -> Workspace) {
        _state.update { s -> s.copy(workspace = s.workspace?.let(change)) }
        scope.launch { persist() }
    }

    fun card(id: String, change: (Placed) -> Placed) =
        edit { w -> w.copy(cards = w.cards.map { if (it.id == id) change(it) else it }) }

    /** Leaves one message out of the context, or puts it back; a call goes with its result. */
    fun setOff(index: Int, off: Boolean) = edit { w ->
        val callId = when (val m = w.messages.getOrNull(index)) {
            is Msg.Tool -> m.callId
            is Msg.Assistant -> m.calls.firstOrNull()?.id
            else -> null
        }
        w.copy(
            messages = w.messages.mapIndexed { i, m ->
                val paired = callId != null && when (m) {
                    is Msg.Tool -> m.callId == callId
                    is Msg.Assistant -> m.calls.any { it.id == callId }
                    is Msg.User -> false
                }
                if (i != index && !paired) m else m.withOff(off)
            },
        )
    }

    fun place(card: Card, from: String = "") = edit { w -> w.copy(cards = w.cards + placed(w, card, from)) }

    suspend fun media(ref: MediaRef): ByteArray? = _state.value.workspace?.let { store.mediaBytes(it.id, ref) }

    /** True when it ran the waking turn: nothing said so far may be sent to this server. */
    private suspend fun wake(openedFrom: String?): Boolean {
        val r = current() ?: return false
        val w = _state.value.workspace ?: return false
        if (w.messages.size > w.sentFrom) {
            _state.update { it.copy(boot = Boot.AWAKE, face = Face.NEUTRAL) }
            return false
        }
        _state.update { it.copy(boot = Boot.READING) }
        val reader = Audience.of(r.server)
        val notes = (if (w.privateNotes) w.notes else store.notes()).filter { reader.mayRead(it.by) }.map { it.text }
        val now = local(clock())
        // A page name can give away a group that is switched off.
        val page = openedFrom?.takeIf { reader.groups.containsAll(DataGroup.DEFAULT) }
        val text = Prompt.briefing(now, WhatIsNew(sandbox, r.setup.tools.map { it.name }.toSet()).facts(tables()), notes.takeLast(MAX_NOTES), page)
        add(Msg.User(text, atMs = clock(), briefing = true))
        turn(r, question = "")
        return true
    }

    private fun tables(): Set<String> = _state.value.tables.map { it.name }.toSet()

    /** Connects, loads the record and builds the prompt; again when the day has changed. */
    private suspend fun current(): Ready? {
        val today = local(clock()).toLocalDate()
        ready?.let { if (it.day == today && it.server == chosen() && clock() - it.atMs < RECORD_TTL_MS) return it }
        return try {
            prepare(today).also { ready = it }
        } catch (e: AgentException) {
            fail(trouble(e))
            null
        }
    }

    private suspend fun chosen(): AgentServer? = servers.selectedId()?.let { id -> servers.all().firstOrNull { it.id == id } }

    private suspend fun prepare(today: LocalDate): Ready? {
        val server = chosen()?.takeIf { it.model != null } ?: run { fail(Trouble.NO_SERVER); return null }
        val model = client.models(server).firstOrNull { it.id == server.model } ?: RemoteModel(server.model.orEmpty())
        _state.update {
            it.copy(
                serverName = server.name, modelName = model.label, plainHttp = server.cleartextHost != null,
                images = model.image, audio = model.audio, boot = if (it.boot == null || it.boot == Boot.AWAKE) it.boot else Boot.GATHERING,
            )
        }
        val copy = record(server.groups, clock())
        sandbox.load(copy.tables)?.let { why -> Timber.w("sandbox: %s", why); fail(Trouble.SANDBOX); return null }
        val w = _state.value.workspace ?: return null
        val calculator = calculatorOffered()
        val tools = AgentTools.specs(server.groups, model.image, calculator)
        val setup = AgentSetup(
            system = Prompt.system(tools, copy.docs, today),
            tools = tools,
            contextSize = model.context ?: FALLBACK_CONTEXT,
            sampling = w.sampling,
            media = { ref -> store.mediaBytes(w.id, ref) },
        )
        val audience = Audience.of(server)
        _state.update { it.copy(tables = copy.docs, trouble = null, workspace = it.workspace?.admit(audience)) }
        val toolbox = Toolbox(
            sandbox, ports({ store.addMedia(w.id, MediaKind.IMAGE, "image/jpeg", it) }, { note(it, audience) }), server.groups, calculator,
        )
        return Ready(AgentLoop(checked(server), toolbox, clock) { copy.insulin }, setup, today, server, clock())
    }

    /** [server] as an engine that asks before every request whether it still is as it was. */
    private fun checked(server: AgentServer): Engine {
        val engine = client.engine(server)
        return object : Engine {
            override suspend fun complete(request: ChatRequest, on: (Delta) -> Unit): Reply {
                if (chosen() != server) {
                    stop()
                    throw CancellationException("the server or its rights changed")
                }
                return engine.complete(request, on)
            }
        }
    }

    private suspend fun turn(r: Ready, question: String) {
        val w = _state.value.workspace ?: return
        _state.update { it.copy(busy = true, trouble = null, face = if (it.boot == Boot.READING) Face.WAKING else Face.THINKING, saying = "", doseRemoved = false, touched = emptySet()) }
        val setup = AgentSetup(r.setup.system, r.setup.tools, r.setup.contextSize, w.sampling, r.setup.media)
        try {
            r.loop.turn(w.sent, setup, on = { heard(it, question) }, live = ::glimpsed)
            _state.update { it.copy(boot = Boot.AWAKE) }
        } catch (e: AgentException) {
            fail(trouble(e))
        } finally {
            _state.update { it.copy(busy = false, tool = null) }
            withContext(NonCancellable) { persist() }
        }
    }

    private fun glimpsed(e: AgentEvent) = _state.update { s ->
        when (e) {
            is AgentEvent.Saying ->
                s.copy(saying = e.text, doseRemoved = e.doseRemoved, face = e.face ?: Face.SPEAKING, boot = Boot.AWAKE)
            is AgentEvent.Thinking -> if (s.boot == Boot.READING) s.copy(boot = Boot.AWAKE, face = Face.THINKING) else s
            else -> s
        }
    }

    private suspend fun heard(e: AgentEvent, question: String) {
        when (e) {
            is AgentEvent.Asking -> _state.update { it.copy(stats = it.stats.planned(e.plan)) }
            is AgentEvent.Measured -> _state.update { it.copy(stats = it.stats.measured(e.timings)) }
            is AgentEvent.Added -> add(e.message)
            is AgentEvent.Saying ->
                _state.update { it.copy(saying = e.text, doseRemoved = e.doseRemoved, face = e.face ?: Face.NEUTRAL) }
            is AgentEvent.ToolStarted -> _state.update { s ->
                s.copy(tool = e.call.name, face = Face.THINKING, touched = touched(e.call.name, e.call.arguments, s))
            }
            is AgentEvent.ToolEnded -> {
                _state.update { it.copy(tool = null, stats = it.stats.ran(e.call.name, e.result.ok, e.ms)) }
                e.result.card?.let { c -> edit { w -> w.copy(cards = w.cards + placed(w, c, question)) } }
            }
            is AgentEvent.Thinking -> Unit
        }
    }

    /** Which objects around the eye a call reads: the tables its text names. */
    private fun touched(tool: String, args: String, s: WorkspaceState): Set<String> = when (tool) {
        AgentTools.FORECAST, AgentTools.DOSE -> setOf("bg", "meal", "insulin")
        AgentTools.LOOK -> setOf("photo", "report")
        else -> s.tables.map { it.name }.filter { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(args) }.toSet()
    }

    private fun placed(w: Workspace, card: Card, from: String): Placed {
        val (x, y) = CardLayout.next(w.cards, CardSize.height(card))
        return Placed(UUID.randomUUID().toString(), card, x, y, clock(), from = from)
    }

    private suspend fun note(text: String, by: Audience) {
        val w = _state.value.workspace ?: return
        val note = AgentNote(text, by)
        if (w.privateNotes) edit { it.copy(notes = it.notes + note) } else store.setNotes(store.notes() + note)
    }

    private suspend fun add(m: Msg) {
        _state.update { s -> s.copy(workspace = s.workspace?.let { it.copy(messages = it.messages + m, updatedMs = clock()) }) }
        persist()
    }

    /** Saves whatever is current; the lock keeps an older copy from landing last. */
    private suspend fun persist() = saves.withLock {
        val w = _state.value.workspace ?: return@withLock
        try {
            store.save(w)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Timber.w("workspace not saved: %s", e.javaClass.simpleName)
        }
    }

    private fun fail(t: Trouble) = _state.update {
        it.copy(trouble = t, busy = false, tool = null, boot = null, face = if (t == Trouble.NO_SERVER) Face.SLEEPING else Face.CONFUSED)
    }

    private fun replaceJob(work: suspend () -> Unit) = synchronized(jobs) {
        val was = job
        was?.cancel()
        // Atomic: cancelled before it starts, it still has to wait for the one before it.
        job = scope.launch(start = CoroutineStart.ATOMIC) {
            withContext(NonCancellable) { was?.join() }
            try {
                ensureActive()
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Errors too: nothing else on this scope would stop one from ending the process.
                Timber.w("workspace session: %s", e.javaClass.simpleName)
                fail(Trouble.REPLY)
            }
        }
    }

    private fun local(ms: Long): ZonedDateTime = Instant.ofEpochMilli(ms).atZone(zone())

    companion object {
        private const val CLOCK_GAP_MS = 10 * 60_000L
        private const val RECORD_TTL_MS = 5 * 60_000L
        private const val MAX_NOTES = 12
        private const val FALLBACK_CONTEXT = 4_096

        fun lastWords(w: Workspace): String =
            w.messages.filterIsInstance<Msg.Assistant>().lastOrNull { it.calls.isEmpty() }?.let { Face.split(it.text).second }.orEmpty()

        fun trouble(e: AgentException): Trouble = when (e.why) {
            AgentFail.OFF -> Trouble.OFF
            AgentFail.OFFLINE -> Trouble.OFFLINE
            AgentFail.KEY -> Trouble.KEY
            AgentFail.LOADING -> Trouble.LOADING
            AgentFail.UNREACHABLE, AgentFail.BAD_URL, AgentFail.CLEARTEXT -> Trouble.UNREACHABLE
            AgentFail.HTTP, AgentFail.BAD_REPLY -> Trouble.REPLY
        }
    }
}

/** Where a new card goes: the first free cell on a spiral below and around the eye. */
object CardLayout {
    private const val GAP = 16f
    private const val TOP = 210f
    private val COLUMNS = floatArrayOf(-CardSize.W / 2, -CardSize.W * 1.5f - GAP, CardSize.W / 2 + GAP)

    fun next(cards: List<Placed>, height: Float = CardSize.H): Pair<Float, Float> {
        fun taken(x: Float, y: Float) = cards.any {
            kotlin.math.abs(it.x - x) < CardSize.W && it.y < y + height && y < it.y + CardSize.height(it.card)
        }
        var row = 0
        while (true) {
            val y = TOP + row * (CardSize.H + GAP)
            COLUMNS.firstOrNull { x -> !taken(x, y) }?.let { return it to y }
            row++
        }
    }
}

/** Facts for the briefing, worked out by the app so the model starts from something true. */
class WhatIsNew(private val sandbox: Sandbox, private val tools: Set<String>) {
    suspend fun facts(tables: Set<String>): List<String> {
        val out = ArrayList<String>()
        suspend fun ask(table: String, sql: String, say: (List<String>) -> String?) {
            if (table !in tables) return
            val row = sandbox.query(sql, 1).takeIf { it.ok }?.rows?.firstOrNull() ?: return
            if (row.any { it == null }) return
            say(row.filterNotNull())?.let(out::add)
        }
        val day = "ts >= strftime('%Y-%m-%d %H:%M', (SELECT max(ts) FROM bg), '-1 day')"
        ask("bg", "SELECT ts, mgdl FROM bg ORDER BY ts DESC LIMIT 1") { "latest glucose ${it[1]} mg/dL at ${it[0]}" }
        ask("bg", "SELECT count(*), round(avg(mgdl)), min(mgdl), max(mgdl), sum(mgdl < 70), sum(mgdl > 180) FROM bg WHERE $day") {
            "last 24 h of glucose: average ${it[1].toDouble().toInt()}, lowest ${it[2]}, highest ${it[3]}, " +
                "${it[4]} of ${it[0]} readings below 70, ${it[5]} above 180"
        }
        ask("meal", "SELECT ts, carbs_g, ifnull(name, 'unnamed') FROM meal ORDER BY ts DESC LIMIT 1") { "last meal: ${it[2]}, ${it[1]} g carbs, ${it[0]}" }
        ask("sleep", "SELECT ts, hours, round((SELECT avg(hours) FROM sleep), 1) FROM sleep ORDER BY ts DESC LIMIT 1") {
            "last sleep ${it[1]} h, woke ${it[0]} (usual ${it[2]} h)"
        }
        ask("bp", "SELECT ts, systolic, diastolic FROM bp ORDER BY ts DESC LIMIT 1") { "last blood pressure ${it[1]}/${it[2]} at ${it[0]}" }
        ask("weight", "SELECT ts, kg, round((SELECT avg(kg) FROM weight), 1) FROM weight ORDER BY ts DESC LIMIT 1") {
            "last weight ${it[1]} kg at ${it[0]} (average ${it[2]})"
        }
        ask("steps", "SELECT ts, steps FROM steps ORDER BY ts DESC LIMIT 1") { "${it[1]} steps on ${it[0].take(10)}" }
        ask("report", "SELECT max(ts), count(DISTINCT id) FROM report") { "${it[1]} photo reports, newest ${it[0]}" }
        if (AgentTools.LOOK in tools) ask("photo", "SELECT id, ts, kind FROM photo ORDER BY ts DESC LIMIT 1") { "newest photo: ${it[2]}, id ${it[0]}, ${it[1]}" }
        return out
    }
}
