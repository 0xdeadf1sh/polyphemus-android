package com.polyphemus.feature.models

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.fadingEdges
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics

enum class SpeechFailure { NETWORK, SPACE, CORRUPT }

/** An offline speech-to-text model, downloaded or not. */
data class SpeechRow(
    val id: String,
    val title: String,
    /** Hugging Face repo id. */
    val repo: String,
    /** Null: English only. */
    val languages: Int?,
    val bytes: Long,
    val license: String,
    val installed: Boolean,
    /** The microphone transcribes with it. */
    val chosen: Boolean,
    /** Fraction downloaded; null when no download runs. */
    val progress: Float?,
    val failure: SpeechFailure?,
)

class SpeechActions(
    val download: (String) -> Unit = {},
    val cancel: (String) -> Unit = {},
    val remove: (String) -> Unit = {},
    val choose: (String) -> Unit = {},
)

@Composable
internal fun SpeechModels(rows: List<SpeechRow>, offline: Boolean, actions: SpeechActions) {
    val listState = rememberLazyListState()
    var removing by remember { mutableStateOf<SpeechRow?>(null) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp).fadingEdges(listState), state = listState) {
        if (offline) {
            item {
                Text(
                    stringResource(R.string.models_remote_offline),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        items(rows, key = { it.id }) { SpeechModelRow(it, offline, actions) { removing = it } }
    }
    removing?.let { r ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.models_remove_title)) },
            text = { Text(r.title) },
            confirmButton = {
                TextButton(onClick = { actions.remove(r.id); removing = null }) {
                    Text(stringResource(R.string.models_remove), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.models_cancel)) } },
        )
    }
}

@Composable
private fun SpeechModelRow(r: SpeechRow, offline: Boolean, actions: SpeechActions, onRemove: () -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    val facts = listOf(
        r.languages?.let { stringResource(R.string.models_speech_languages, it) } ?: stringResource(R.string.models_speech_english),
        fmtBytes(r.bytes),
        r.license,
    )
    val pick = if (r.installed && !r.chosen) Modifier.hapticClickable(HapticEvent.SegmentTick) { actions.choose(r.id) } else Modifier
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row(pick.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = r.chosen, onClick = null, enabled = r.installed, modifier = Modifier.padding(12.dp))
            Column(Modifier.weight(1f)) {
                Text(r.title, style = MaterialTheme.typography.bodyMedium)
                Text(
                    facts.joinToString(" | "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (r.failure != null && r.progress == null) {
                    Text(
                        stringResource(
                            when (r.failure) {
                                SpeechFailure.NETWORK -> R.string.models_download_failed
                                SpeechFailure.SPACE -> R.string.models_speech_no_space
                                SpeechFailure.CORRUPT -> R.string.models_speech_corrupt
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            when {
                r.progress != null -> TextButton(onClick = { haptics.perform(HapticEvent.Reject); actions.cancel(r.id) }) {
                    Text(stringResource(R.string.models_cancel))
                }
                r.installed -> TextButton(onClick = { haptics.perform(HapticEvent.Tap); onRemove() }) {
                    Text(stringResource(R.string.models_remove), color = MaterialTheme.colorScheme.error)
                }
                else -> OutlinedButton(enabled = !offline, onClick = { haptics.perform(HapticEvent.Tap); actions.download(r.id) }) {
                    Text(stringResource(R.string.models_download))
                }
            }
            HfCardButton(r.repo)
        }
        r.progress?.let { p ->
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp))
        }
    }
}
