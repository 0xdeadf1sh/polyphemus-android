package com.polyphemus.feature.models

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.AgentFail
import com.polyphemus.agent.AgentServer
import com.polyphemus.agent.AgentState
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.RemoteModel
import com.polyphemus.agent.ServerDraft
import com.polyphemus.agent.ServerStatus
import com.polyphemus.core.common.cleartextHostOf
import com.polyphemus.core.common.serverUrlValid
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.fadingEdges
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics

class FoundationActions(
    val setRemote: (Boolean) -> Unit = {},
    val save: (ServerDraft) -> Unit = {},
    val remove: (String) -> Unit = {},
    val connect: (String) -> Unit = {},
    val pick: (serverId: String, model: String) -> Unit = { _, _ -> },
)

/** llama.cpp servers and what they offer. A server is contacted by Connect or Save alone. */
@Composable
internal fun FoundationModels(state: AgentState, remote: Boolean, offline: Boolean, actions: FoundationActions) {
    val servers = state.servers ?: return
    val haptics = rememberPolyphemusHaptics()
    val list = rememberLazyListState()
    // The server being edited; NEW adds one.
    var editing by remember { mutableStateOf<String?>(null) }
    val live = remote && !offline
    LazyColumn(Modifier.fillMaxSize().padding(16.dp).fadingEdges(list), state = list) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.models_remote), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(if (offline) R.string.models_remote_offline else R.string.models_remote_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = live,
                    enabled = !offline,
                    onCheckedChange = {
                        haptics.perform(if (it) HapticEvent.ToggleOn else HapticEvent.ToggleOff)
                        actions.setRemote(it)
                    },
                )
            }
            OutlinedButton(
                onClick = { haptics.perform(HapticEvent.Tap); editing = NEW },
                modifier = Modifier.padding(vertical = 8.dp),
            ) { Text(stringResource(R.string.models_server_add)) }
            HorizontalDivider()
        }
        if (servers.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.models_foundation_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
        }
        items(servers, key = { it.id }) { s ->
            ServerRow(
                server = s,
                status = state.status[s.id].takeIf { live },
                selected = s.id == state.selectedId,
                live = live,
                onEdit = { haptics.perform(HapticEvent.Tap); editing = s.id },
                onConnect = { haptics.perform(HapticEvent.Tap); actions.connect(s.id) },
                onPick = { m -> actions.pick(s.id, m) },
            )
            HorizontalDivider()
        }
    }
    editing?.let { id ->
        val server = servers.firstOrNull { it.id == id }
        ServerEditor(
            server = server,
            hasKey = id in state.keyed,
            onSave = { haptics.perform(HapticEvent.Confirm); editing = null; actions.save(it) },
            onRemove = { haptics.perform(HapticEvent.Commit); editing = null; actions.remove(id) },
            onDismiss = { haptics.perform(HapticEvent.Reject); editing = null },
        )
    }
}

private const val NEW = ""

@Composable
private fun ServerRow(
    server: AgentServer,
    status: ServerStatus?,
    selected: Boolean,
    live: Boolean,
    onEdit: () -> Unit,
    onConnect: () -> Unit,
    onPick: (String) -> Unit,
) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(server.name, style = MaterialTheme.typography.titleMedium)
                Text(server.url, style = MaterialTheme.typography.bodySmall, color = dim)
            }
            TextButton(onClick = onEdit) { Text(stringResource(R.string.models_server_edit)) }
            OutlinedButton(onClick = onConnect, enabled = live && status != ServerStatus.Checking) {
                Text(stringResource(R.string.models_server_connect))
            }
        }
        if (server.cleartextHost != null) {
            Text(
                stringResource(R.string.models_server_plain),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        when (status) {
            ServerStatus.Checking -> Text(
                stringResource(R.string.models_server_checking),
                style = MaterialTheme.typography.bodySmall,
                color = dim,
            )
            is ServerStatus.Down -> Text(
                failText(status),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            is ServerStatus.Up -> if (status.models.isEmpty()) {
                Text(stringResource(R.string.models_server_no_models), style = MaterialTheme.typography.bodySmall, color = dim)
            } else {
                status.models.forEach { m ->
                    ModelRow(m, picked = selected && m.id == server.model, onPick = { onPick(m.id) })
                }
            }
            null -> server.model?.takeIf { selected }?.let {
                Text(RemoteModel(it).label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
private fun ModelRow(m: RemoteModel, picked: Boolean, onPick: () -> Unit) {
    val facts = listOfNotNull(
        m.params?.let { stringResource(R.string.models_meta_params, fmtParams(it)) },
        m.bytes?.let(::fmtBytes),
        m.context?.let { stringResource(R.string.models_server_context, it) },
        if (m.image) stringResource(R.string.models_server_images) else null,
        if (m.audio) stringResource(R.string.models_server_audio) else null,
        if (!m.loaded) stringResource(R.string.models_server_unloaded) else null,
    )
    Row(
        Modifier.fillMaxWidth().hapticClickable(HapticEvent.SegmentTick, onClick = onPick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = picked, onClick = null, modifier = Modifier.padding(12.dp))
        Column {
            Text(m.label, style = MaterialTheme.typography.bodyMedium)
            if (facts.isNotEmpty()) {
                Text(
                    facts.joinToString(" | "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun failText(d: ServerStatus.Down): String = when (d.why) {
    AgentFail.OFF -> stringResource(R.string.models_server_fail_off)
    AgentFail.OFFLINE -> stringResource(R.string.models_remote_offline)
    AgentFail.BAD_URL -> stringResource(R.string.models_server_fail_url)
    AgentFail.CLEARTEXT -> stringResource(R.string.models_server_fail_plain)
    AgentFail.UNREACHABLE -> stringResource(R.string.models_server_fail_unreachable)
    AgentFail.KEY -> stringResource(R.string.models_server_fail_key)
    AgentFail.LOADING -> stringResource(R.string.models_server_fail_loading)
    AgentFail.HTTP -> stringResource(R.string.models_server_fail_http, d.httpStatus ?: 0)
    AgentFail.BAD_REPLY -> stringResource(R.string.models_server_fail_reply)
}

@Composable
private fun ServerEditor(
    server: AgentServer?,
    hasKey: Boolean,
    onSave: (ServerDraft) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(server?.name.orEmpty()) }
    var url by remember { mutableStateOf(server?.url.orEmpty()) }
    var key by remember { mutableStateOf("") }
    var clearKey by remember { mutableStateOf(false) }
    // The tick belongs to one host: typing another host shows it unticked.
    var allowedHost by remember { mutableStateOf(server?.cleartextHost) }
    var removing by remember { mutableStateOf(false) }
    var groups by remember { mutableStateOf(server?.groups ?: DataGroup.DEFAULT) }
    val typed = url.trim()
    val invalid = typed.isNotEmpty() && !serverUrlValid(typed)
    val host = cleartextHostOf(typed)
    val allow = host != null && host == allowedHost

    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.models_server_remove_title)) },
            text = { Text(server?.name.orEmpty()) },
            confirmButton = { TextButton(onClick = onRemove) { Text(stringResource(R.string.models_remove)) } },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.models_cancel)) } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (server == null) R.string.models_server_add else R.string.models_server_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(R.string.models_server_url)) },
                    singleLine = true,
                    isError = invalid,
                    supportingText = if (invalid) ({ Text(stringResource(R.string.models_server_fail_url)) }) else null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (host != null) {
                    TickRow(allow, stringResource(R.string.models_server_allow_plain)) { allowedHost = if (it) host else null }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.models_server_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it; if (it.isNotEmpty()) clearKey = false },
                    label = { Text(stringResource(if (hasKey) R.string.models_server_key_stored else R.string.models_server_key)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasKey && key.isEmpty()) {
                    TickRow(clearKey, stringResource(R.string.models_server_key_clear)) { clearKey = it }
                }
                Text(stringResource(R.string.models_server_may_read), style = MaterialTheme.typography.titleSmall)
                DataGroup.entries.forEach { g ->
                    TickRow(g in groups, stringResource(groupLabel(g))) { groups = if (it) groups + g else groups - g }
                }
                if (server != null) {
                    TextButton(onClick = { removing = true }) {
                        Text(stringResource(R.string.models_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = typed.isNotEmpty() && !invalid,
                onClick = { onSave(ServerDraft(server?.id, name, typed, allow, key, clearKey, groups)) },
            ) { Text(stringResource(R.string.models_server_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.models_cancel)) } },
    )
}

@StringRes
private fun groupLabel(g: DataGroup): Int = when (g) {
    DataGroup.GLUCOSE -> R.string.models_group_glucose
    DataGroup.MEALS -> R.string.models_group_meals
    DataGroup.INSULIN -> R.string.models_group_insulin
    DataGroup.ACTIVITY -> R.string.models_group_activity
    DataGroup.MEASUREMENTS -> R.string.models_group_measurements
    DataGroup.MEDICATION -> R.string.models_group_medication
    DataGroup.PHOTOS -> R.string.models_group_photos
    DataGroup.REPORTS -> R.string.models_group_reports
    DataGroup.STATS -> R.string.models_group_stats
    DataGroup.TWIN -> R.string.models_group_twin
    DataGroup.ROUTES -> R.string.models_group_routes
    DataGroup.BASAL -> R.string.models_group_basal
    DataGroup.MODELS -> R.string.models_group_models
    DataGroup.SENSORS -> R.string.models_group_sensors
    DataGroup.LINK -> R.string.models_group_link
    DataGroup.SETTINGS -> R.string.models_group_settings
}

@Composable
private fun TickRow(checked: Boolean, text: String, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange)
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
