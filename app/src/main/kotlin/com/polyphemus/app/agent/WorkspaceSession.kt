package com.polyphemus.app.agent

import com.polyphemus.agent.AgentEvent
import com.polyphemus.agent.AgentException
import com.polyphemus.agent.AgentFail
import com.polyphemus.agent.AgentLoop
import com.polyphemus.agent.AgentNote
import com.polyphemus.agent.AgentPrefs
import com.polyphemus.agent.AgentServer
import com.polyphemus.agent.AgentServers
import com.polyphemus.agent.AgentSetup
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Audience
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.Face
import com.polyphemus.agent.LlamaClient
import com.polyphemus.agent.LowAlert
import com.polyphemus.agent.Placed
import com.polyphemus.agent.Prompt
import com.polyphemus.agent.Quotes
import com.polyphemus.agent.RemoteModel
import com.polyphemus.agent.SelfReport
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import timber.log.Timber
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/** A picture or a clip on its way to the model. */
class Attachment(val kind: MediaKind, val mime: String, val bytes: ByteArray)

/** The one open workspace: connects, runs its turns, keeps what they produce. */
@OptIn(DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WorkspaceSession(
    private val store: WorkspaceStore,
    private val servers: AgentServers,
    private val client: LlamaClient,
    private val sandbox: Sandbox,
    private val record: RecordSource,
    /** Built per workspace, so a photo is stored with the cards that use it. */
    private val ports: (keep: suspend (ByteArray) -> MediaRef, note: suspend (String) -> Unit) -> AgentPorts,
    private val scope: CoroutineScope,
    /** The app's mode; general mode has no glucose, insulin or calculator. */
    private val diabetic: suspend () -> Boolean,
    private val prefs: suspend () -> AgentPrefs,
    private val lowAlert: suspend () -> LowAlert?,
    private val guessAllowed: suspend () -> Boolean,
    /** When insulin, a meal or exercise was last logged; voids a dose worked out before it. */
    private val lastLogMs: () -> Long?,
    /** Whether an analysis server can be used now. */
    private val analysis: suspend () -> Boolean = { false },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    /** What the prompt and the tools were made for. */
    private data class Basis(val day: LocalDate, val server: AgentServer, val diabetic: Boolean, val toolsOff: Set<String>)

    private class Ready(
        val loop: AgentLoop,
        val setup: AgentSetup,
        val basis: Basis,
        val audience: Audience,
        val model: RemoteModel,
        /** When the server was asked for [model]. */
        val modelMs: Long,
    )

    private val _state = MutableStateFlow(WorkspaceState())
    val state: StateFlow<WorkspaceState> = _state.asStateFlow()

    private val jobs = Any()
    @Volatile private var job: Job? = null
    @Volatile private var ready: Ready? = null
    private val saves = Mutex()

    /** Opens [id] and connects. */
    fun open(id: String) {
        // Before the job starts: the screen that follows must not see a session with nothing open.
        job?.cancel()
        _state.value = WorkspaceState(boot = Boot.CONNECTING, face = Face.SLEEPING)
        replaceJob {
            ready = null
            val w = store.open(id) ?: run { _state.value = WorkspaceState(); return@replaceJob }
            _state.value = WorkspaceState(workspace = w, boot = Boot.CONNECTING, face = Face.SLEEPING)
            connect()
        }
    }

    /** After a failure, or when a switch that was in the way has changed. */
    fun retry() = replaceJob {
        if (_state.value.workspace == null) return@replaceJob
        ready = null
        _state.update { it.copy(boot = Boot.CONNECTING, trouble = null, face = Face.SLEEPING) }
        val r = connect() ?: return@replaceJob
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
                record.forget()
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
        if (s.guessing) job?.cancel()
        if (s.workspace == null || (!s.busy && (s.boot == null || s.boot == Boot.AWAKE))) return
        job?.cancel()
        fail(why)
    }

    /** [now] is the server as it stands; a reply allowed by what it was before ends. */
    fun serverChanged(now: AgentServer?) {
        val r = ready ?: return
        if (_state.value.let { it.busy || it.guessing } && r.basis.server != now) stop()
    }

    fun say(text: String, attachments: List<Attachment> = emptyList()) {
        if (text.isBlank() && attachments.isEmpty()) return
        replaceJob {
            val w = _state.value.workspace ?: return@replaceJob
            _state.update { it.starting() }
            val refs = attachments.map { store.addMedia(w.id, it.kind, it.mime, it.bytes) }
            add(Msg.User(text.trim(), refs, clock()))
            val r = connect() ?: return@replaceJob
            turn(r, question = text)
        }
    }

    /** Asks question [at] again as [text]; everything after it goes, saved replies excepted. */
    fun rewrite(at: Int, text: String) = replaceJob {
        val old = _state.value.workspace?.messages?.getOrNull(at) as? Msg.User ?: return@replaceJob
        if (text.isBlank() && old.media.isEmpty()) return@replaceJob
        _state.update { s -> s.starting().copy(workspace = s.workspace?.before(at)) }
        add(Msg.User(text.trim(), old.media, clock()))
        val r = connect() ?: return@replaceJob
        turn(r, question = text)
    }

    /** The last question once more; false when there is none. */
    fun again(): Boolean {
        val all = _state.value.workspace?.messages ?: return false
        val at = all.indexOfLast { it is Msg.User && !it.briefing }
        if (at < 0) return false
        rewrite(at, (all[at] as Msg.User).text)
        return true
    }

    /** The model sums the conversation up and goes on from that; the screen keeps all of it. */
    fun compact() = replaceJob {
        if (_state.value.workspace?.sent.orEmpty().all { it.off }) return@replaceJob
        _state.update { it.starting().copy(compacting = true) }
        try {
            val r = connect() ?: return@replaceJob
            val w = _state.value.workspace ?: return@replaceJob
            // Another server, or other rights, and there is nothing left to sum up.
            if (w.sent.all { it.off }) return@replaceJob
            val words = r.loop.summary(w.sent, setup(r, w)) ?: return@replaceJob fail(Trouble.REPLY)
            _state.update { s -> s.copy(workspace = s.workspace?.compacted(words), stats = s.stats.emptied()) }
        } catch (e: AgentException) {
            fail(trouble(e))
        } finally {
            _state.update { it.copy(busy = false, compacting = false, face = if (it.trouble == null) Face.NEUTRAL else it.face) }
            withContext(NonCancellable) { persist() }
        }
    }

    /** Empties the screen and the context. */
    fun clear() = replaceJob {
        _state.update { s ->
            s.settled().copy(workspace = s.workspace?.cleared(), stats = s.stats.emptied(), busy = false, tool = null, guess = "", doseRemoved = false)
        }
        persist()
    }

    fun rename(name: String) = edit { it.copy(name = name, named = true) }

    /** A note in the user's own words. It tells nothing of the record, so either mode reads it. */
    suspend fun userNote(text: String): Boolean {
        val server = chosen() ?: return false
        note(text, Audience.of(server).copy(groups = emptySet()))
        return true
    }

    /** Runs [tool] for the user, on the phone alone; false when it has nothing to show. */
    suspend fun runHere(tool: String, args: JsonObject): Boolean {
        if (_state.value.workspace == null) return false
        val mode = diabetic()
        val box = Toolbox(sandbox, ports({ error("no picture is kept here") }, {}), DataGroup.readable(DataGroup.DEFAULT, mode), mode)
        val card = box.forUser(tool, args).card ?: return false
        place(card, call = Placed.BY_USER)
        return true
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

    fun place(card: Card, from: String = "", call: String = "") =
        edit { w -> w.copy(cards = w.cards + Placed(UUID.randomUUID().toString(), card, clock(), from, call)) }

    fun discard(id: String) = edit { w -> w.copy(cards = w.cards.filter { it.id != id }) }

    suspend fun media(ref: MediaRef): ByteArray? = _state.value.workspace?.let { store.mediaBytes(it.id, ref) }

    /** Asks the server for its model only; nothing of the record is sent before a question. */
    private suspend fun connect(): Ready? {
        val r = current() ?: return null
        _state.update { it.copy(boot = Boot.AWAKE, face = if (it.busy) Face.THINKING else Face.NEUTRAL) }
        return r
    }

    /** Written anew on a retry: the clock has moved, and the server may be another one. */
    private suspend fun brief(r: Ready) {
        val w = _state.value.workspace ?: return
        val ask = (w.messages.lastOrNull() as? Msg.User)?.takeIf { !it.briefing } ?: return
        val before = w.messages.drop(w.sentFrom).dropLast(1).filterIsInstance<Msg.User>().lastOrNull()
        val told = w.sent.dropLast(1).filter { !it.off }
        val notes = if (w.privateNotes) w.notes else store.notes()
        val now = clock()
        val context = Prompt.context(
            now = local(now),
            clock = before == null || now - before.atMs > CLOCK_GAP_MS,
            notes = notes.filter { r.audience.mayRead(it.by) }.map { it.text }.takeLast(MAX_NOTES).filterNot { Prompt.knows(told, it) },
            low = if (DataGroup.GLUCOSE in r.audience.groups) lowAlert() else null,
            summary = if (before == null) w.summary else "",
            reread = told.any { it is Msg.Tool } || (before == null && w.summary.isNotEmpty()),
            unnamed = before == null && !w.named && r.setup.tools.any { it.name == AgentTools.RENAME },
        )
        _state.update { s -> s.copy(workspace = s.workspace?.let { it.copy(messages = it.messages.dropLast(1) + ask.copy(context = context)) }) }
    }

    /** Copies the record anew for every question; asks for the model again only now and then. */
    private suspend fun current(): Ready? {
        val server = chosen()?.takeIf { it.model != null } ?: run { fail(Trouble.NO_SERVER); return null }
        val basis = Basis(local(clock()).toLocalDate(), server, diabetic(), prefs().toolsOff)
        val known = ready?.takeIf { it.basis == basis && clock() - it.modelMs < MODEL_TTL_MS }
        return try {
            prepare(basis, known).also { ready = it }
        } catch (e: AgentException) {
            fail(trouble(e))
            null
        }
    }

    private suspend fun chosen(): AgentServer? = servers.selectedId()?.let { id -> servers.all().firstOrNull { it.id == id } }

    /** [ask] once the server has its model loaded; the spinner shows until then. */
    private suspend fun <T> loaded(ask: suspend () -> T): T {
        val until = clock() + LOAD_WAIT_MS
        val boot = _state.value.boot
        while (true) {
            try {
                return ask().also { _state.update { it.copy(boot = boot) } }
            } catch (e: AgentException) {
                if (e.why != AgentFail.LOADING || clock() >= until) throw e
            }
            _state.update { it.copy(boot = Boot.CONNECTING) }
            delay(LOAD_POLL_MS)
        }
    }

    private suspend fun prepare(basis: Basis, known: Ready?): Ready? {
        val server = basis.server
        val modelMs = known?.modelMs ?: clock()
        val model = known?.model
            ?: loaded { client.models(server) }.firstOrNull { it.id == server.model } ?: RemoteModel(server.model.orEmpty())
        _state.update {
            it.copy(
                serverName = server.name, modelName = model.label,
                images = model.image, audio = model.audio, boot = if (it.boot == null || it.boot == Boot.AWAKE) it.boot else Boot.GATHERING,
                face = if (it.boot == Boot.CONNECTING) Face.WAKING else it.face,
            )
        }
        val groups = DataGroup.readable(server.groups, basis.diabetic)
        val began = System.nanoTime()
        val copy = record.build(groups, clock())
        val built = System.nanoTime()
        sandbox.load(copy.tables)?.let { why -> Timber.w("sandbox: %s", why); fail(Trouble.SANDBOX); return null }
        Timber.i("record copied in %d ms, loaded in %d ms", (built - began) / 1_000_000, (System.nanoTime() - built) / 1_000_000)
        val w = _state.value.workspace ?: return null
        val tools = AgentTools.specs(groups, model.image, basis.diabetic, basis.toolsOff, analysis())
        val setup = AgentSetup(
            system = Prompt.system(tools, copy.docs, basis.day, basis.diabetic),
            tools = tools,
            contextSize = model.context ?: FALLBACK_CONTEXT,
            sampling = w.sampling,
            media = { ref -> store.mediaBytes(w.id, ref) },
        )
        val audience = Audience.of(server).copy(groups = groups)
        _state.update {
            it.copy(
                tables = copy.docs, trouble = null, workspace = it.workspace?.admit(audience),
                stats = it.stats.copy(contextSize = setup.contextSize),
            )
        }
        val toolbox = Toolbox(
            sandbox, ports({ store.addMedia(w.id, MediaKind.IMAGE, "image/jpeg", it) }, { note(it, audience) }), groups, basis.diabetic,
            heard = { Quotes.of(_state.value.workspace?.messages.orEmpty()) { false } },
            rename = ::rename,
            self = { SelfReport.text(_state.value, model, tools.map { it.name }, basis.diabetic) },
            contextSize = setup.contextSize,
        )
        val loop = AgentLoop(checked(server), toolbox, clock, insulinLog = { copy.insulin }, fresh = { it.fresh(clock(), lastLogMs()) })
        return Ready(loop, setup, basis, audience, model, modelMs)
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
        _state.update { it.starting() }
        brief(r)
        val answered = try {
            loaded {
                // Read anew: what was done before the server went away is in it.
                val w = _state.value.workspace ?: return@loaded
                r.loop.turn(w.sent, setup(r, w), on = { heard(it, question) }, live = ::glimpsed)
            }
            true
        } catch (e: AgentException) {
            fail(trouble(e))
            false
        } finally {
            _state.update { it.settled().copy(busy = false, tool = null) }
            withContext(NonCancellable) { persist() }
        }
        if (answered) guess(r)
    }

    private fun setup(r: Ready, w: Workspace) = AgentSetup(r.setup.system, r.setup.tools, r.setup.contextSize, w.sampling, r.setup.media)

    /** Same server, same conversation. A failure shows nothing: the reply itself arrived. */
    private suspend fun guess(r: Ready) {
        if (!guessAllowed()) return
        val w = _state.value.workspace ?: return
        _state.update { it.copy(guessing = true) }
        try {
            val next = r.loop.guess(w.sent, setup(r, w)).orEmpty()
            _state.update { it.copy(guess = next) }
        } catch (e: AgentException) {
            Timber.w("no guess: %s", e.why)
        } finally {
            _state.update { it.copy(guessing = false) }
        }
    }

    /** The switch went off: a guess under way ends and the one on show goes. */
    fun guessOff() {
        if (_state.value.guessing) job?.cancel()
        _state.update { it.copy(guess = "") }
    }

    private fun glimpsed(e: AgentEvent) = _state.update { s ->
        when (e) {
            is AgentEvent.Thinking -> s.copy(thinking = true)
            is AgentEvent.Thought -> s.copy(thinking = false, thoughtMs = e.ms)
            is AgentEvent.Saying ->
                s.copy(saying = e.text, doseRemoved = s.doseRemoved || e.doseRemoved, face = e.face ?: Face.SPEAKING)
            is AgentEvent.Calling -> s.copy(tool = e.tool, face = Face.THINKING)
            else -> s
        }.copy(boot = Boot.AWAKE)
    }

    private suspend fun heard(e: AgentEvent, question: String) {
        when (e) {
            is AgentEvent.Asking -> _state.update { it.copy(stats = it.stats.planned(e.plan)) }
            is AgentEvent.Measured -> _state.update { it.copy(stats = it.stats.measured(e.timings)) }
            is AgentEvent.Added -> add(e.message)
            is AgentEvent.Saying ->
                _state.update { it.copy(tool = null, doseRemoved = it.doseRemoved || e.doseRemoved, face = e.face ?: Face.NEUTRAL) }
            is AgentEvent.ToolStarted -> _state.update { it.copy(tool = e.call.name, face = Face.THINKING) }
            is AgentEvent.ToolEnded -> {
                _state.update { it.copy(tool = null, stats = it.stats.ran(e.call.name, e.result.ok, e.ms)) }
                e.result.card?.let { place(it, question, e.call.id) }
            }
            is AgentEvent.Thinking, is AgentEvent.Thought, is AgentEvent.Calling -> Unit
        }
    }

    private suspend fun note(text: String, by: Audience) {
        val w = _state.value.workspace ?: return
        val note = AgentNote(text, by)
        if (w.privateNotes) edit { it.copy(notes = it.notes + note) } else store.changeNotes { it + note }
    }

    private fun WorkspaceState.starting() =
        copy(busy = true, trouble = null, face = Face.THINKING, saying = "", doseRemoved = false, guess = "")

    /** Nothing of a message is under way any more. */
    private fun WorkspaceState.settled() = copy(saying = "", thinking = false, thoughtMs = 0L)

    private suspend fun add(m: Msg) {
        _state.update { s ->
            val now = s.copy(workspace = s.workspace?.let { it.copy(messages = it.messages + m, updatedMs = clock()) })
            // In one step with the message, or it would be on screen twice.
            if (m is Msg.Assistant) now.settled() else now
        }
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
        private const val MODEL_TTL_MS = 5 * 60_000L
        private const val LOAD_POLL_MS = 1_500L
        private const val LOAD_WAIT_MS = 5 * 60_000L
        private const val MAX_NOTES = 12
        private const val FALLBACK_CONTEXT = 4_096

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
