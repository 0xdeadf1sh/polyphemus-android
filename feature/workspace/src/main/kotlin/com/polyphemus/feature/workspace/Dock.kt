package com.polyphemus.feature.workspace

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.polyphemus.agent.Command
import com.polyphemus.agent.Typed
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics
import kotlinx.coroutines.launch
import java.time.LocalDate

private val BUTTON = 52.dp

/** Speech to text on the phone. */
class Dictation(
    /** A speech model is downloaded and chosen. */
    val ready: Boolean = false,
    /** A model that takes audio gets the recording itself, not its text. */
    val native: Boolean = true,
    val setNative: (Boolean) -> Unit = {},
    /** Starts loading the speech model while the user speaks. */
    val warm: () -> Unit = {},
    /** A WAV clip to text; null when nothing was heard. */
    val transcribe: suspend (ByteArray) -> String? = { null },
)

/** The box to ask in. The camera shows only for a model that takes images. */
@Composable
internal fun Dock(
    state: WorkspaceState,
    text: TextFieldValue,
    onText: (TextFieldValue) -> Unit,
    subject: Subject?,
    onDropSubject: () -> Unit,
    /** An earlier question is in the box, and sending replaces it. */
    editing: Boolean,
    onDropEdit: () -> Unit,
    /** The app's mode decides which commands there are. */
    diabetic: Boolean,
    /** The last command had nothing to show. */
    failed: Boolean,
    onCommand: (Typed.Run) -> Unit,
    onSay: (text: String, clip: ByteArray?) -> Unit,
    onStop: () -> Unit,
    onCamera: () -> Unit,
    onListening: (Boolean) -> Unit,
    dictation: Dictation,
) {
    val focus = LocalFocusManager.current
    val ready = state.ready
    val typed = text.text.isNotBlank()
    val something = typed || subject != null
    val guess = state.guess.takeIf { ready && it.isNotEmpty() && !something }
    val command = if (editing) null else Command.read(text.text, diabetic, LocalDate.now())
    // A command that stays on the phone works without the server.
    val sendable = if (command == null) ready && something else command is Typed.Run && state.workspace != null && !state.busy
    fun use(words: String) = onText(TextFieldValue(words, TextRange(words.length)))
    fun send() {
        if (guess != null) return use(guess)
        if (!sendable) return
        if (command is Typed.Run) onCommand(command) else onSay(text.text.trim(), null)
        focus.clearFocus()
    }
    val native = state.audio && dictation.native
    val mic = (state.audio || dictation.ready) && !typed && !editing
    val scope = rememberCoroutineScope()
    var transcribing by remember { mutableStateOf(false) }
    var unheard by remember { mutableStateOf(false) }
    val current by rememberUpdatedState(text)
    fun dictate(clip: ByteArray) {
        transcribing = true
        scope.launch {
            val words = dictation.transcribe(clip)
            transcribing = false
            unheard = words == null
            if (words != null) use(listOf(current.text.trimEnd(), words).filter { it.isNotEmpty() }.joinToString(" "))
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
        if (command != null) {
            val fitting = Command.matching(text.text.trimStart(), diabetic)
            if (fitting.isNotEmpty()) {
                CommandList(fitting) { c -> use("/${c.word}" + if (' ' in c.example) " " else "") }
            } else {
                Problem(R.string.ws_cmd_unknown)
            }
        }
        if (failed) Problem(R.string.ws_cmd_nothing)
        if (mic && !native && !dictation.ready) Problem(R.string.ws_no_speech_model)
        if (mic && unheard) Problem(R.string.ws_heard_nothing)
        if (editing) {
            InputChip(selected = true, onClick = onDropEdit, label = { Text(stringResource(R.string.ws_editing)) }, trailingIcon = { Text("✕") })
        }
        subject?.let {
            InputChip(selected = true, onClick = onDropSubject, label = { Text(stringResource(R.string.ws_about, it.label)) }, trailingIcon = { Text("✕") })
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.images) Round(Glyphs.Camera, stringResource(R.string.ws_camera), enabled = ready) { onCamera() }
            OutlinedTextField(
                text, onText,
                modifier = Modifier.weight(1f),
                placeholder = { Text(guess ?: stringResource(R.string.ws_ask), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                // The microphone has the place of Send, so the guess is taken from here.
                trailingIcon = if (guess != null && mic) {
                    { GlyphButton(Glyphs.Use, stringResource(R.string.ws_use_guess)) { use(guess) } }
                } else {
                    null
                },
                maxLines = 4,
                shape = RoundedCornerShape(26.dp),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { send() }),
            )
            if (mic && state.audio) {
                val label = stringResource(if (native) R.string.ws_voice_native else R.string.ws_voice_text)
                GlyphButton(if (native) Glyphs.Wave else Glyphs.Lines, label, Modifier.padding(bottom = 6.dp)) {
                    unheard = false
                    dictation.setNative(!native)
                }
            }
            when {
                state.busy -> Round(Glyphs.Stop, stringResource(R.string.ws_stop), strong = true) { onStop() }
                mic -> MicButton(
                    enabled = ready && (native || dictation.ready) && !transcribing,
                    busy = transcribing,
                    maxS = if (native) VoiceClip.MAX_S else VoiceClip.DICTATION_S,
                    onStart = { unheard = false; if (!native) dictation.warm() },
                    onListening = onListening,
                ) { clip -> if (native) onSay("", clip) else dictate(clip) }
                guess != null -> Round(Glyphs.Use, stringResource(R.string.ws_use_guess)) { use(guess) }
                else -> Round(Glyphs.Send, stringResource(R.string.ws_send), enabled = sendable, strong = true) { send() }
            }
        }
    }
}

@Composable
private fun Problem(@StringRes text: Int) = Text(
    stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
    modifier = Modifier.padding(start = 14.dp, bottom = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
)

/** A bare icon with a full-size touch area. */
@Composable
internal fun GlyphButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: () -> Unit,
) = Box(
    modifier.size(44.dp).clip(CircleShape).hapticClickable(HapticEvent.Tap, onClickLabel = label, onClick = onClick),
    contentAlignment = Alignment.Center,
) { Icon(icon, label, Modifier.size(22.dp), tint = tint) }

@Composable
private fun Round(icon: ImageVector, label: String, enabled: Boolean = true, strong: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val filled = strong && enabled
    Box(
        Modifier.padding(bottom = 2.dp).size(BUTTON).clip(CircleShape)
            .background(if (filled) cs.primary else cs.surface)
            .border(1.dp, cs.outline.copy(alpha = if (enabled) 0.6f else 0.25f), CircleShape)
            .hapticClickable(HapticEvent.Tap, enabled = enabled, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(24.dp), tint = (if (filled) cs.onPrimary else cs.onSurface).copy(alpha = if (enabled) 1f else 0.3f)) }
}

/** Records only while a finger is on it; sliding off or a call from the system discards it. */
@Composable
private fun MicButton(
    enabled: Boolean,
    busy: Boolean,
    maxS: Int,
    onStart: () -> Unit,
    onListening: (Boolean) -> Unit,
    onClip: (ByteArray) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberPolyphemusHaptics()
    val clip = remember { VoiceClip(scope) }
    val level by clip.level.collectAsState()
    var held by remember { mutableStateOf(false) }
    val listening by rememberUpdatedState(onListening)
    val done by rememberUpdatedState(onClip)
    val started by rememberUpdatedState(onStart)
    val limit by rememberUpdatedState(maxS)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    DisposableEffect(Unit) { onDispose { clip.cancel(); listening(false) } }
    val cs = MaterialTheme.colorScheme
    val label = stringResource(R.string.ws_hold_to_talk)
    Box(
        Modifier.padding(bottom = 2.dp).size(BUTTON).scale(if (held) 1.12f + 0.3f * level else 1f).clip(CircleShape)
            .background(if (held) cs.error else if (enabled) cs.primary else cs.surface)
            .border(1.dp, cs.outline.copy(alpha = if (enabled) 0.6f else 0.25f), CircleShape)
            .semantics { contentDescription = label }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onPress = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                        if (!granted) {
                            ask.launch(Manifest.permission.RECORD_AUDIO)
                            return@detectTapGestures
                        }
                        if (!clip.start(limit)) return@detectTapGestures
                        started()
                        held = true
                        listening(true)
                        haptics.perform(HapticEvent.ToggleOn)
                        val released = tryAwaitRelease()
                        held = false
                        listening(false)
                        haptics.perform(if (released) HapticEvent.ToggleOff else HapticEvent.Reject)
                        if (released) scope.launch { clip.stop()?.let(done) } else clip.cancel()
                    },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (held) cs.onError else if (enabled) cs.onPrimary else cs.onSurface.copy(alpha = 0.3f)
        if (busy) {
            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        } else {
            Icon(Glyphs.Mic, null, Modifier.size(24.dp), tint = tint)
        }
    }
}
