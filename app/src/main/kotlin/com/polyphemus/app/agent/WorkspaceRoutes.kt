package com.polyphemus.app.agent

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.polyphemus.agent.AgentPrefs
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Card
import com.polyphemus.agent.Command
import com.polyphemus.agent.Typed
import com.polyphemus.agent.Workspace
import com.polyphemus.agent.changed
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.analyze.store.CaptureStore
import com.polyphemus.app.di.AppContainer
import com.polyphemus.feature.analyze.AnalyzeCamera
import com.polyphemus.feature.analyze.CameraShot
import com.polyphemus.feature.workspace.AnalysisActions
import com.polyphemus.feature.workspace.CardActions
import com.polyphemus.feature.workspace.Dictation
import com.polyphemus.feature.workspace.ListActions
import com.polyphemus.feature.workspace.StatsActions
import com.polyphemus.feature.workspace.StatsScreen
import com.polyphemus.feature.workspace.Subject
import com.polyphemus.feature.workspace.WorkspaceActions
import com.polyphemus.feature.workspace.WorkspaceListScreen
import com.polyphemus.feature.workspace.WorkspaceScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import timber.log.Timber

const val WORKSPACE_ROUTE = "workspace"
const val WORKSPACE_LIST_ROUTE = "workspace/list"
const val WORKSPACE_STATS_ROUTE = "workspace/stats"

/** The workspace last used, or a new one. [go] navigates. */
@Composable
fun WorkspaceRoute(container: AppContainer, go: (String) -> Unit) {
    val session = container.workspaceSession
    val state by session.state.collectAsState()
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val s = session.state.value
        if (s.workspace != null || s.boot != null) {
            // Back from choosing a server, or from the switch that was off.
            if (s.trouble != null) session.retry()
            return@LaunchedEffect
        }
        val opened = attempt("open") {
            val store = container.workspaceStore.also { it.load() }
            session.open(store.items.value?.firstOrNull()?.id ?: container.newWorkspace(context, ""))
        }
        if (opened == null) session.cannotOpen()
    }
    LaunchedEffect(Unit) {
        // A switch that was in the way has moved, or another model was picked.
        val ss = container.settingsStore
        combine(ss.agentRemote, ss.offline, container.agentController.state) { on, off, a ->
            Triple(on, off, a.servers?.firstOrNull { it.id == a.selectedId })
        }.distinctUntilChanged().drop(1).collect { if (session.state.value.trouble != null) session.retry() }
    }
    val actions = remember(session) {
        WorkspaceActions(
            say = { text, subject, clip, photo -> session.say(words(text, subject), attachments(subject, clip, photo)) },
            rewrite = { at, text -> session.rewrite(at, text) },
            run = { c -> attempt("command") { container.carryOut(context, c, go) } == true },
            create = { container.appScope.launch { attempt("create") { session.open(container.newWorkspace(context, "")) } } },
            stop = session::stop,
            retry = { session.retry() },
            discard = session::discard,
            save = { text, from -> session.place(Card.Finding(text), from) },
            changeNote = { note, own, text ->
                if (own) {
                    session.edit { it.copy(notes = it.notes.changed(note, text)) }
                } else {
                    container.appScope.launch { attempt("note") { container.workspaceStore.changeNotes { it.changed(note, text) } } }
                }
            },
            openStats = { go(WORKSPACE_STATS_ROUTE) },
            openServers = { container.modelsOnServers = true; go("models") },
            openList = { go(WORKSPACE_LIST_ROUTE) },
            openPrivacy = { go("settings/privacy") },
            openSettings = { go("settings/agent") },
            card = CardActions(
                media = session::media,
                render = container.drawEngine::render,
                openCalculator = { go("insulin/bolusCalc") },
                saveDraft = { d ->
                    // Outlives the screen, so an entry is never saved with its form left open.
                    container.appScope.async {
                        val saved = attempt("draft") { ContainerPorts.saveDraft(container, d) } == true
                        if (saved) session.edit { w -> w.copy(cards = w.cards.filter { c -> (c.card as? Card.Draft)?.let { it.atMs == d.atMs && it.kind == d.kind } != true }) }
                        saved
                    }.await()
                },
                lastLogMs = container.lastCurveWriteMs,
                analysis = AnalysisActions(
                    thumb = { container.captureStore.thumbBytes(it) },
                    reported = container.photoRuns.reported,
                    run = { photo ->
                        // Outlives the screen: the server may already have charged for it.
                        when (val r = container.appScope.async { attempt("analysis") { container.photoRuns.run(photo) } }.await()) {
                            is Analyzed.Done -> null
                            is Analyzed.Failed -> r.why
                            Analyzed.Pending, null -> context.getString(com.polyphemus.feature.workspace.R.string.ws_analysis_later)
                        }
                    },
                ),
            ),
        )
    }
    val notes by container.workspaceStore.shared.collectAsState()
    LaunchedEffect(Unit) { attempt("notes") { container.workspaceStore.notes() } }
    val diabetic by container.settingsStore.diabeticMode.collectAsState(false)
    val prefs by container.settingsStore.agentPrefs.collectAsState(AgentPrefs())
    val speech by container.speechStore.state.collectAsState()
    LaunchedEffect(Unit) { container.speechStore.load() }
    val scope = rememberCoroutineScope()
    val dictation = Dictation(
        ready = speech.active != null,
        native = prefs.nativeAudio,
        setNative = { on ->
            scope.launch {
                val ss = container.settingsStore
                ss.setAgentPrefs(ss.agentPrefs.first().copy(nativeAudio = on))
            }
        },
        warm = container.transcriber::warm,
        transcribe = container.transcriber::transcribe,
    )
    WorkspaceScreen(state, notes, diabetic, prefs.showSteps, actions, dictation) { onDone ->
        val scope = rememberCoroutineScope()
        AnalyzeCamera(
            front = false, square = false,
            onCaptured = { shot -> scope.launch { onDone(jpeg(shot)) } },
            onError = { onDone(null) },
            onCancel = { onDone(null) },
            modifier = Modifier,
        )
    }
}

/** The id of a new workspace. One without a [name] gets a number until the model names it. */
private suspend fun AppContainer.newWorkspace(context: Context, name: String): String {
    workspaceStore.load()
    val numbered = context.getString(com.polyphemus.feature.workspace.R.string.ws_default_name, workspaceStore.items.value.orEmpty().size + 1)
    val chosen = name.isNotBlank() && name != numbered
    return workspaceStore.create(if (chosen) name else numbered, chosen, settingsStore.agentPrefs.first()).id
}

/** False when there is nothing to show for it. */
private suspend fun AppContainer.carryOut(context: Context, c: Typed.Run, go: (String) -> Unit): Boolean {
    val session = workspaceSession
    fun args(vararg a: Pair<String, Any?>) = JsonObject(
        a.mapNotNull { (k, v) -> v?.let { k to if (it is Number) JsonPrimitive(it) else JsonPrimitive(it.toString()) } }.toMap(),
    )
    suspend fun form(kind: String) =
        session.runHere(AgentTools.DRAFT, args("kind" to kind, "value" to c.value, "value2" to c.second, "label" to c.text.ifEmpty { null }))
    return when (c.command) {
        Command.COMPACT -> { session.compact(); true }
        Command.CLEAR -> { session.clear(); true }
        Command.NEW -> { session.open(newWorkspace(context, c.text)); true }
        Command.RENAME -> { session.rename(c.text); true }
        Command.RETRY -> session.again()
        Command.NOTE -> session.userNote(c.text)
        Command.STATS -> { go(WORKSPACE_STATS_ROUTE); true }
        Command.REPORT -> {
            session.say(context.getString(com.polyphemus.feature.workspace.R.string.ws_ask_report, (c.value ?: 7.0).toInt()))
            true
        }
        Command.MEAL -> form(AgentTools.MEAL)
        Command.WEIGHT -> form("weight")
        Command.SLEEP -> form("sleep")
        Command.BP -> form("blood_pressure")
        Command.DOSE -> session.runHere(AgentTools.DOSE, args("carbs_g" to c.value))
        Command.FORECAST -> session.runHere(AgentTools.FORECAST, args())
        Command.DAY -> session.runHere(AgentTools.REPLAY, args("date" to c.text))
        Command.BASAL -> session.runHere(AgentTools.ESTIMATE, args("kind" to AgentTools.BASAL))
        Command.COPY -> false
    }
}

@Composable
fun WorkspaceListRoute(container: AppContainer, openWorkspace: () -> Unit) {
    val context = LocalContext.current
    val store = container.workspaceStore
    val items by store.items.collectAsState()
    val scope = container.appScope
    LaunchedEffect(Unit) { attempt("list") { store.load() } }
    fun show(id: String) {
        container.workspaceSession.open(id)
        openWorkspace()
    }
    val session = container.workspaceSession
    WorkspaceListScreen(
        items,
        ListActions(
            open = { id -> if (session.state.value.workspace?.id == id) openWorkspace() else show(id) },
            create = { name -> scope.launch(Dispatchers.Main) { attempt("create") { container.newWorkspace(context, name) }?.let(::show) } },
            rename = { id, name ->
                // The open one is renamed in the session, or its next save would undo it.
                if (session.state.value.workspace?.id == id) {
                    session.rename(name)
                } else {
                    scope.launch { attempt("rename") { store.rename(id, name) } }
                }
            },
            duplicate = { id, name -> scope.launch { attempt("duplicate") { store.duplicate(id, name) } } },
            delete = { id ->
                scope.launch {
                    attempt("delete") {
                        if (session.state.value.workspace?.id == id) session.close().join()
                        store.delete(id)
                    }
                }
            },
        ),
    )
}

@Composable
fun WorkspaceStatsRoute(container: AppContainer) {
    val session = container.workspaceSession
    val state by session.state.collectAsState()
    StatsScreen(state, remember(session) { StatsActions(setOff = session::setOff, edit = { change: (Workspace) -> Workspace -> session.edit(change) }) })
}

/** Lets the sandbox and the record copy go once no workspace screen is on the stack. */
@Composable
fun CloseWorkspaceWhenLeft(container: AppContainer, route: String?) {
    val inside = route?.startsWith(WORKSPACE_ROUTE) == true
    DisposableEffect(inside) {
        onDispose { if (inside) container.workspaceLeft() }
    }
    LaunchedEffect(inside) { if (inside) container.workspaceEntered() }
}

/** Null when it failed: a full disk or a locked Keystore must not end the CGM service. */
private suspend fun <T> attempt(what: String, work: suspend () -> T): T? = try {
    work()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Timber.w("workspace %s failed: %s", what, e.javaClass.simpleName)
    null
}

private fun words(text: String, s: Subject?): String = when {
    s == null || s.words.isEmpty() -> text.ifBlank { if (s?.picture != null) "What do you see?" else "" }
    else -> s.words + text.ifBlank { "tell me the most important thing." }
}

private fun attachments(s: Subject?, clip: ByteArray?, photo: ByteArray?): List<Attachment> = listOfNotNull(
    (photo ?: s?.picture)?.let { Attachment(MediaKind.IMAGE, "image/jpeg", it) },
    clip?.let { Attachment(MediaKind.AUDIO, "audio/wav", it) },
)

/** Upright and no larger than a model can use; the original is not kept. */
private suspend fun jpeg(shot: CameraShot): ByteArray? = withContext(Dispatchers.Default) {
    runCatching {
        val raw = shot.jpeg ?: CaptureStore.encode(shot.bitmap ?: error("no image"), 95)
        val b = CaptureStore.decode(raw, ContainerPorts.MAX_SIDE, shot.rotation)
        try { CaptureStore.encode(b, ContainerPorts.QUALITY) } finally { b.recycle() }
    }.getOrNull()
}
