package com.polyphemus.feature.workspace

import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Face
import com.polyphemus.agent.LowAlert
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.agent.saved
import com.polyphemus.agent.turns
import com.polyphemus.core.design.ExpressiveEye
import com.polyphemus.core.design.EyeMood
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.rememberPolyphemusHaptics
import kotlinx.coroutines.delay

/** What a question is about: part of a chart, or a photo. */
class Subject(val label: String, val words: String, val picture: ByteArray? = null)

class WorkspaceActions(
    val say: (text: String, subject: Subject?, clip: ByteArray?, photo: ByteArray?) -> Unit,
    val stop: () -> Unit,
    val retry: () -> Unit,
    val discard: (id: String) -> Unit,
    /** Keeps a reply in the Saved list. */
    val save: (text: String, from: String) -> Unit,
    val openStats: () -> Unit,
    val openServers: () -> Unit,
    val openList: () -> Unit,
    val openPrivacy: () -> Unit,
    val card: CardActions,
)

internal val WorkspaceState.ready: Boolean
    get() = workspace != null && !busy && trouble == null && (boot == null || boot == Boot.AWAKE)

private val EYE_ALONE = 148.dp
private val EYE_TALKING = 76.dp

/** The eye, then one column of questions and answers, then the box to ask in. */
@Composable
fun WorkspaceScreen(
    state: WorkspaceState,
    low: LowAlert?,
    actions: WorkspaceActions,
    /** The app's own camera, shown full screen; it hands back a JPEG or null. */
    camera: @Composable (onDone: (ByteArray?) -> Unit) -> Unit,
) {
    val id = state.workspace?.id
    var subject by remember(id) { mutableStateOf<Subject?>(null) }
    var draft by rememberSaveable(id) { mutableStateOf("") }
    var shooting by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    var savedOpen by remember { mutableStateOf(false) }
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
        Top(state, listening, if (turns.isEmpty()) EYE_ALONE else EYE_TALKING, actions) { savedOpen = true }
        low?.let { LowBar(it) }
        if (turns.isEmpty()) {
            Starters(state, Modifier.weight(1f).fillMaxWidth()) { actions.say(it, null, null, null) }
        } else {
            key(id) { Conversation(state, turns, actions, Modifier.weight(1f).fillMaxWidth()) { subject = it } }
        }
        state.trouble?.let { TroubleBar(it, actions) }
        Dock(
            state = state,
            text = draft,
            onText = { draft = it },
            subject = subject,
            onDropSubject = { subject = null },
            onSay = { text, clip ->
                actions.say(text, subject, clip, null)
                subject = null
                draft = ""
            },
            onStop = actions.stop,
            onCamera = { shooting = true },
            onListening = { listening = it },
        )
    }
    if (savedOpen) {
        SavedDialog(state.workspace?.saved.orEmpty(), actions.discard) { savedOpen = false }
    }
}

@Composable
private fun Top(state: WorkspaceState, listening: Boolean, eye: Dp, actions: WorkspaceActions, onSaved: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val size by animateDpAsState(eye, label = "eye")
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.workspace?.name.orEmpty(),
                style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Eye(state, listening, Modifier.size(size))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { Menu(actions, onSaved) }
        }
        val boot = state.boot?.takeIf { it != Boot.AWAKE }
        if (boot != null) {
            Text(stringResource(bootLabel(boot)), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
        } else if (state.serverName.isNotEmpty()) {
            // Always on show: what is said here leaves the phone.
            Text(
                stringResource(if (state.plainHttp) R.string.ws_remote_plain else R.string.ws_remote, state.serverName),
                style = MaterialTheme.typography.labelSmall, color = if (state.plainHttp) cs.error else cs.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Menu(actions: WorkspaceActions, onSaved: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        GlyphButton(Glyphs.More, stringResource(R.string.ws_menu)) { open = true }
        DropdownMenu(open, { open = false }) {
            listOf(
                R.string.ws_all to actions.openList,
                R.string.ws_saved to onSaved,
                R.string.ws_stats to actions.openStats,
                R.string.ws_servers to actions.openServers,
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
            ).forEach { q ->
                val words = stringResource(q)
                OutlinedButton(onClick = { onAsk(words) }, modifier = Modifier.fillMaxWidth()) { Text(words, textAlign = TextAlign.Center) }
            }
        }
    }
}

/** Poking it is answered here, without the model: a glare, a twitch, then it shuts. */
@Composable
private fun Eye(state: WorkspaceState, listening: Boolean, modifier: Modifier) {
    val haptics = rememberPolyphemusHaptics()
    var pokes by remember { mutableIntStateOf(0) }
    LaunchedEffect(pokes) {
        if (pokes == 0) return@LaunchedEffect
        delay(if (pokes >= 4) 4_500L else 1_700L)
        pokes = 0
    }
    val face = if (listening) Face.LISTENING else state.face
    val awake = state.boot == null || state.boot == Boot.AWAKE
    val mood = when {
        pokes >= 4 -> EyeMood.SHUT
        pokes > 0 -> EyeMood.ANNOYED
        else -> moodOf(face)
    }
    val name = faceLabel(if (pokes > 0) Face.ANNOYED else face)
    ExpressiveEye(
        mood = mood,
        description = stringResource(R.string.ws_eye, name),
        modifier = modifier.pointerInput(awake) {
            detectTapGestures {
                if (!awake) return@detectTapGestures
                haptics.perform(if (pokes >= 2) HapticEvent.Reject else HapticEvent.Warn)
                pokes = (pokes + 1).coerceAtMost(4)
            }
        },
        strength = if (mood == EyeMood.ANNOYED) 0.45f + 0.28f * pokes else 1f,
        // Down at what it is working on.
        look = Offset(0f, 0.8f).takeIf { state.tool != null && pokes == 0 },
        built = builtAt(state.boot),
    )
}

/** The app's own alert, above anything the model says. */
@Composable
private fun LowBar(low: LowAlert) {
    val cs = MaterialTheme.colorScheme
    val at = low.atMs
    Text(
        if (at == null) stringResource(R.string.ws_low_now) else stringResource(R.string.ws_low_at, clockText(at)),
        style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = cs.error,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
            .background(cs.error.copy(alpha = 0.14f)).semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = 14.dp, vertical = 10.dp),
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
