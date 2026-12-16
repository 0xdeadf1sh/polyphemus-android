package com.polyphemus.feature.workspace

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.WorkspaceSummary
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.hapticClickable

class ListActions(
    val open: (String) -> Unit,
    val create: (String) -> Unit,
    val rename: (id: String, name: String) -> Unit,
    val duplicate: (id: String, name: String) -> Unit,
    val delete: (String) -> Unit,
)

/** Every workspace, newest first, with the last thing said in it. */
@Composable
fun WorkspaceListScreen(items: List<WorkspaceSummary>?, actions: ListActions) {
    val all = items ?: return
    var find by remember { mutableStateOf("") }
    var naming by remember { mutableStateOf<Naming?>(null) }
    var removing by remember { mutableStateOf<WorkspaceSummary?>(null) }
    val shown = all.filter { find.isBlank() || it.name.contains(find.trim(), ignoreCase = true) }
    val fresh = stringResource(R.string.ws_default_name, all.size + 1)
    val copy = stringResource(R.string.ws_copy_name)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                find, { find = it }, label = { Text(stringResource(R.string.ws_search)) }, singleLine = true, modifier = Modifier.weight(1f),
            )
            Button(onClick = { naming = Naming(null, fresh) }) { Text(stringResource(R.string.ws_new)) }
        }
        if (shown.isEmpty()) {
            Text(
                stringResource(if (all.isEmpty()) R.string.ws_list_empty else R.string.ws_search_none),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(shown, key = { it.id }) { w ->
                Entry(
                    w,
                    onOpen = { actions.open(w.id) },
                    onRename = { naming = Naming(w.id, w.name) },
                    onDuplicate = { actions.duplicate(w.id, copy.format(w.name)) },
                    onDelete = { removing = w },
                )
            }
        }
    }
    naming?.let { n ->
        NameDialog(n, onDismiss = { naming = null }) { name ->
            naming = null
            if (n.id == null) actions.create(name) else actions.rename(n.id, name)
        }
    }
    removing?.let { w ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.ws_delete_title)) },
            text = { Text(stringResource(R.string.ws_delete_body, w.name)) },
            confirmButton = {
                TextButton(onClick = { removing = null; actions.delete(w.id) }) {
                    Text(stringResource(R.string.ws_delete), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.ws_cancel)) } },
        )
    }
}

private class Naming(val id: String?, val name: String)

@Composable
private fun NameDialog(n: Naming, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember(n) { mutableStateOf(n.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (n.id == null) R.string.ws_new else R.string.ws_rename)) },
        text = { OutlinedTextField(name, { name = it.take(60) }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
        confirmButton = { Button(onClick = { onDone(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.ws_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ws_cancel)) } },
    )
}

@Composable
private fun Entry(w: WorkspaceSummary, onOpen: () -> Unit, onRename: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(cs.surface).border(1.dp, cs.outline.copy(alpha = 0.5f), shape)
            .hapticClickable(HapticEvent.NavSwitch, onClick = onOpen).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(w.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (w.preview.isNotBlank()) {
                Text(w.preview, style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(
                DateUtils.getRelativeTimeSpanString(w.updatedMs).toString(),
                style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
            )
        }
        Box {
            GlyphButton(Glyphs.More, stringResource(R.string.ws_menu)) { menu = true }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text(stringResource(R.string.ws_rename)) }, { menu = false; onRename() })
                DropdownMenuItem({ Text(stringResource(R.string.ws_duplicate)) }, { menu = false; onDuplicate() })
                DropdownMenuItem({ Text(stringResource(R.string.ws_delete), color = cs.error) }, { menu = false; onDelete() })
            }
        }
    }
}
