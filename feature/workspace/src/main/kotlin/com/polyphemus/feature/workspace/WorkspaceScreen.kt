package com.polyphemus.feature.workspace

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.AgentNote
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Command
import com.polyphemus.agent.Face
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.Typed
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.agent.saved
import com.polyphemus.agent.turns
import com.polyphemus.core.design.ExpressiveEye
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What a question is about: part of a chart, or a photo. */
class Subject(val label: String, val words: String, val picture: ByteArray? = null)

class WorkspaceActions(
    val say: (text: String, subject: Subject?, clip: ByteArray?, photo: ByteArray?) -> Unit,
    /** Puts [text] in the place of question [at]; what followed it goes. */
    val rewrite: (at: Int, text: String) -> Unit,
    /** False when the command had nothing to show. [Command.COPY] never gets here. */
    val run: suspend (Typed.Run) -> Boolean,
    val create: () -> Unit,
    val stop: () -> Unit,
    val retry: () -> Unit,
    val discard: (id: String) -> Unit,
    /** Keeps a reply in the Saved list. */
    val save: (text: String, from: String) -> Unit,
    /** Null text deletes it; [own] is a note of this workspace alone. */
    val changeNote: (note: AgentNote, own: Boolean, text: String?) -> Unit,
    val openStats: () -> Unit,
    val openServers: () -> Unit,
    val openList: () -> Unit,
    val openPrivacy: () -> Unit,
    val openSettings: () -> Unit,
    val card: CardActions,
)

internal val WorkspaceState.ready: Boolean
    get() = workspace != null && !busy && trouble == null && (boot == null || boot == Boot.AWAKE)

private val EYE = 76.dp
private const val FACE_SHOWN_MS = 3_000L
private const val NEARLY_FULL = 0.85f

/** The eye, then one column of questions and answers, then the box to ask in. */
@Composable
fun WorkspaceScreen(
    state: WorkspaceState,
    /** The notes every workspace shares. */
    notes: List<AgentNote>,
    diabetic: Boolean,
    /** List what led to a reply. */
    showSteps: Boolean,
    actions: WorkspaceActions,
    /** The app's own camera, shown full screen; it hands back a JPEG or null. */
    camera: @Composable (onDone: (ByteArray?) -> Unit) -> Unit,
) {
    val id = state.workspace?.id
    var subject by remember(id) { mutableStateOf<Subject?>(null) }
    var draft by rememberSaveable(id, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    /** The place of the question being edited, or -1. */
    var editing by rememberSaveable(id) { mutableIntStateOf(-1) }
    var failed by remember(id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val blank = stringResource(R.string.ws_dose_blank)
    var shooting by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var savedOpen by remember { mutableStateOf(false) }
    var notesOpen by remember { mutableStateOf(false) }
    if (shooting) {
        val label = stringResource(R.string.ws_new_photo)
        camera { jpeg ->
            if (jpeg != null) subject = Subject(label, "", jpeg)
            shooting = false
        }
        return
    }
    val turns = remember(state.workspace?.messages, state.workspace?.cards) { state.workspace?.turns().orEmpty() }
    Column(Modifier.fillMaxSize()) {
        Top(state, listening, actions, { savedOpen = true }, { notesOpen = true })
        if (turns.isEmpty()) {
            Starters(state, Modifier.weight(1f).fillMaxWidth()) { actions.say(it, null, null, null) }
        } else {
            key(id) {
                Conversation(
                    state, turns, showSteps, actions, Modifier.weight(1f).fillMaxWidth(),
                    onEdit = { t ->
                        editing = t.at
                        subject = null
                        draft = TextFieldValue(t.question, TextRange(t.question.length))
                    },
                ) { subject = it }
            }
        }
        state.trouble?.let { TroubleBar(it, actions) }
        Dock(
            state = state,
            text = draft,
            onText = { draft = it; failed = false },
            subject = subject,
            onDropSubject = { subject = null },
            editing = editing >= 0,
            onDropEdit = { editing = -1; draft = TextFieldValue() },
            diabetic = diabetic,
            failed = failed,
            onCommand = { c ->
                draft = TextFieldValue()
                if (c.command == Command.COPY) {
                    val last = turns.lastOrNull { it.answer.isNotBlank() }
                    if (last == null) failed = true else copyReply(context, last.expired(blank))
                } else {
                    scope.launch { failed = !actions.run(c) }
                }
            },
            onSay = { text, clip ->
                if (editing >= 0) actions.rewrite(editing, text) else actions.say(text, subject, clip, null)
                editing = -1
                subject = null
                draft = TextFieldValue()
            },
            onStop = actions.stop,
            onCamera = { shooting = true },
            onListening = { listening = it },
        )
    }
    if (savedOpen) {
        SavedDialog(state.workspace?.saved.orEmpty(), actions.discard) { savedOpen = false }
    }
    if (notesOpen) {
        NotesDialog(state.workspace?.notes.orEmpty(), notes, actions.changeNote) { notesOpen = false }
    }
}

@Composable
private fun Top(
    state: WorkspaceState,
    listening: Boolean,
    actions: WorkspaceActions,
    onSaved: () -> Unit,
    onNotes: () -> Unit,
) {
    val boot = state.boot?.takeIf { it != Boot.AWAKE }
    val face = if (listening) Face.LISTENING else state.face
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(taps) {
        if (taps == 0) return@LaunchedEffect
        delay(FACE_SHOWN_MS)
        taps = 0
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) { Meter(state, actions.openStats) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            // Always one line high, so the eye does not jump when it is tapped.
            Text(
                if (taps > 0) faceLabel(face) else "", maxLines = 1,
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (boot == null) Eye(state, face, Modifier.size(EYE)) { taps++ } else Loading(boot)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
            GlyphButton(Glyphs.Add, stringResource(R.string.ws_cmd_new), onClick = actions.create)
            Menu(actions, onSaved, onNotes)
        }
    }
}

/** In the eye's place until there is something to ask. */
@Composable
private fun Loading(boot: Boot) {
    val says = stringResource(bootLabel(boot))
    Box(Modifier.size(EYE), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(44.dp).semantics { contentDescription = says })
    }
}

/** How full the model's context is, and which model; a tap opens the stats. */
@Composable
private fun Meter(state: WorkspaceState, onOpen: () -> Unit) {
    if (state.modelName.isBlank()) return
    val cs = MaterialTheme.colorScheme
    val fill = state.stats.fill
    val percent = (fill * 100).toInt()
    val says = stringResource(R.string.ws_context_full, percent)
    val color = if (fill >= NEARLY_FULL) cs.error else cs.primary
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).hapticClickable(HapticEvent.Tap, onClickLabel = stringResource(R.string.ws_stats), onClick = onOpen)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.clearAndSetSemantics { contentDescription = says },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Canvas(Modifier.size(20.dp)) {
                val line = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
                val inset = line.width / 2
                val box = Size(size.width - line.width, size.height - line.width)
                drawArc(cs.onSurface.copy(alpha = 0.15f), 0f, 360f, false, Offset(inset, inset), box, style = line)
                if (fill > 0f) drawArc(color, -90f, 360f * fill, false, Offset(inset, inset), box, style = line)
            }
            Text("$percent %", style = MaterialTheme.typography.labelLarge)
        }
        Text(
            state.modelName, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun Menu(actions: WorkspaceActions, onSaved: () -> Unit, onNotes: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlyphButton(Glyphs.Gear, stringResource(R.string.ws_menu)) { open = true }
        DropdownMenu(open, { open = false }) {
            listOf(
                R.string.ws_all to actions.openList,
                R.string.ws_saved to onSaved,
                R.string.ws_notes to onNotes,
                R.string.ws_stats to actions.openStats,
                R.string.ws_servers to actions.openServers,
                R.string.ws_settings to actions.openSettings,
            ).forEach { (label, go) -> DropdownMenuItem({ Text(stringResource(label)) }, { open = false; go() }) }
        }
    }
}

/** Nothing is sent until one of these is tapped or something is asked. */
@Composable
private fun Starters(state: WorkspaceState, modifier: Modifier, onAsk: (String) -> Unit) {
    val tables = state.tables.map { it.name }.toSet()
    Column(modifier.padding(horizontal = 24.dp), Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (state.ready) {
            listOfNotNull(
                R.string.ws_start_today,
                R.string.ws_start_glucose.takeIf { "bg" in tables },
                R.string.ws_start_forecast.takeIf { "bg" in tables },
                R.string.ws_start_sleep.takeIf { "sleep" in tables },
                // Only where glucose has left room for it.
                R.string.ws_start_active.takeIf { "bg" !in tables && ("steps" in tables || "workout" in tables) },
                R.string.ws_start_meals.takeIf { "bg" !in tables && "meal" in tables },
            ).forEach { q ->
                val words = stringResource(q)
                OutlinedButton(onClick = { onAsk(words) }, modifier = Modifier.fillMaxWidth()) { Text(words, textAlign = TextAlign.Center) }
            }
        }
    }
}

@Composable
private fun Eye(state: WorkspaceState, face: Face, modifier: Modifier, onTap: () -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    val tapped by rememberUpdatedState(onTap)
    ExpressiveEye(
        mood = moodOf(face),
        description = stringResource(R.string.ws_eye, faceLabel(face)),
        modifier = modifier.pointerInput(Unit) {
            detectTapGestures {
                haptics.perform(HapticEvent.Tap)
                tapped()
            }
        },
        // Down at what it is working on.
        look = Offset(0f, 0.8f).takeIf { state.tool != null },
    )
}

@Composable
private fun TroubleBar(t: Trouble, actions: WorkspaceActions) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).clip(RoundedCornerShape(12.dp)).background(cs.surface)
            .border(1.dp, cs.error.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(troubleLabel(t)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        when (t) {
            Trouble.NO_SERVER, Trouble.KEY -> OutlinedButton(onClick = actions.openServers) { Text(stringResource(R.string.ws_servers)) }
            Trouble.OFF, Trouble.OFFLINE -> OutlinedButton(onClick = actions.openPrivacy) { Text(stringResource(R.string.ws_privacy)) }
            else -> OutlinedButton(onClick = actions.retry) { Text(stringResource(R.string.ws_retry)) }
        }
    }
}
