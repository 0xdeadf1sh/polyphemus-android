package com.polyphemus.feature.workspace

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics
import kotlinx.coroutines.launch

/** Hold the microphone, show it something, or type. Typing stays folded until asked for. */
@Composable
internal fun Dock(
    state: WorkspaceState,
    subject: Subject?,
    onDropSubject: () -> Unit,
    onSay: (text: String, clip: ByteArray?) -> Unit,
    onStop: () -> Unit,
    onCamera: () -> Unit,
    onHistory: () -> Unit,
    onCentre: () -> Unit,
    onClear: () -> Unit,
    onListening: (Boolean) -> Unit,
    canClear: Boolean,
    moved: Boolean,
) {
    var typing by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val ready = state.workspace != null && !state.busy && state.trouble == null && state.boot?.let { it.ordinal >= 3 } != false
    fun send() {
        if (text.isBlank() && subject == null) return
        onSay(text.trim(), null)
        text = ""
        typing = false
    }
    LaunchedEffect(typing) { if (typing) runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 12.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        subject?.let {
            InputChip(selected = true, onClick = onDropSubject, label = { Text(stringResource(R.string.ws_about, it.label)) }, trailingIcon = { Text("✕") })
        }
        if (typing) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it },
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    maxLines = 4,
                    shape = RoundedCornerShape(24.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { if (ready) send() }),
                )
                Round(Glyphs.Send, stringResource(R.string.ws_send), 48.dp, enabled = ready && (text.isNotBlank() || subject != null)) { send() }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Round(Glyphs.History, stringResource(R.string.ws_history), 44.dp) { onHistory() }
            Round(Glyphs.Camera, stringResource(R.string.ws_camera), 48.dp, enabled = ready && state.images) { onCamera() }
            if (state.busy) {
                Round(Glyphs.Stop, stringResource(R.string.ws_stop), 72.dp, strong = true) { onStop() }
            } else {
                MicButton(enabled = ready && state.audio, onListening = onListening) { clip -> onSay("", clip) }
            }
            Round(Glyphs.Keyboard, stringResource(R.string.ws_type), 48.dp, enabled = ready || typing) { typing = !typing }
            if (moved || !canClear) {
                Round(Glyphs.Centre, stringResource(R.string.ws_centre), 44.dp, enabled = moved) { onCentre() }
            } else {
                Round(Glyphs.Broom, stringResource(R.string.ws_clear), 44.dp) { onClear() }
            }
        }
    }
}

@Composable
private fun Round(icon: ImageVector, label: String, size: Dp, enabled: Boolean = true, strong: Boolean = false, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val tint = if (strong) cs.onPrimary else cs.onSurface
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(if (strong) cs.primary else cs.surface.copy(alpha = 0.92f))
            .border(1.dp, cs.outline.copy(alpha = if (enabled) 0.6f else 0.25f), CircleShape)
            .hapticClickable(HapticEvent.Tap, enabled = enabled, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, Modifier.size(size * 0.46f), tint = tint.copy(alpha = if (enabled) 1f else 0.3f)) }
}

/** Records only while a finger is on it; sliding off or a call from the system discards it. */
@Composable
private fun MicButton(enabled: Boolean, onListening: (Boolean) -> Unit, onClip: (ByteArray) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberPolyphemusHaptics()
    val clip = remember { VoiceClip(scope) }
    val level by clip.level.collectAsState()
    var held by remember { mutableStateOf(false) }
    val listening by rememberUpdatedState(onListening)
    val done by rememberUpdatedState(onClip)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    DisposableEffect(Unit) { onDispose { clip.cancel(); listening(false) } }
    val cs = MaterialTheme.colorScheme
    val label = stringResource(R.string.ws_hold_to_talk)
    Box(
        Modifier.size(72.dp).scale(if (held) 1.08f + 0.3f * level else 1f).clip(CircleShape)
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
                        if (!clip.start()) return@detectTapGestures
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
        Icon(Glyphs.Mic, null, Modifier.size(32.dp), tint = tint)
    }
}
