package com.polyphemus.feature.workspace

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.Card
import com.polyphemus.agent.CardSize
import com.polyphemus.agent.Placed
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

/** Every workspace, each shown as a miniature of its own canvas. */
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
        LazyVerticalGrid(
            GridCells.Adaptive(160.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(shown, key = { it.id }) { w ->
                Tile(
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
private fun Tile(w: WorkspaceSummary, onOpen: () -> Unit, onRename: () -> Unit, onDuplicate: () -> Unit, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.clip(shape).background(cs.surface).border(1.dp, cs.outline.copy(alpha = 0.5f), shape).hapticClickable(HapticEvent.NavSwitch, onClick = onOpen)) {
        Miniature(w.cards, Modifier.fillMaxWidth().height(118.dp))
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(w.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(
                        DateUtils.getRelativeTimeSpanString(w.updatedMs).toString(),
                        pluralStringResource(R.plurals.ws_cards, w.cards.size, w.cards.size),
                    ).joinToString(" | "),
                    style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                TextButton(onClick = { menu = true }) { Text("⋮", color = cs.onSurfaceVariant) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.ws_rename)) }, { menu = false; onRename() })
                    DropdownMenuItem({ Text(stringResource(R.string.ws_duplicate)) }, { menu = false; onDuplicate() })
                    DropdownMenuItem({ Text(stringResource(R.string.ws_delete), color = cs.error) }, { menu = false; onDelete() })
                }
            }
        }
    }
}

/** The eye and its cards to scale, charts with their real line. */
@Composable
private fun Miniature(cards: List<Placed>, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    Canvas(modifier.background(cs.background).clearAndSetSemantics {}) {
        val left = minOf(-230f, cards.minOfOrNull { it.x } ?: 0f) - 20f
        val right = maxOf(230f, cards.maxOfOrNull { it.x + W } ?: 0f) + 20f
        val top = minOf(-150f, cards.minOfOrNull { it.y } ?: 0f) - 20f
        val bottom = maxOf(220f, cards.maxOfOrNull { it.y + CardSize.height(it.card) } ?: 0f) + 20f
        val k = minOf(size.width / (right - left), size.height / (bottom - top))
        val dx = (size.width - (right - left) * k) / 2 - left * k
        val dy = (size.height - (bottom - top) * k) / 2 - top * k
        fun at(x: Float, y: Float) = Offset(x * k + dx, y * k + dy)
        val line = Stroke(1.5.dp.toPx())
        val eye = Path().apply {
            listOf(-56f to 0f, -28f to -28f, 28f to -28f, 56f to 0f, 28f to 28f, -28f to 28f)
                .forEachIndexed { i, (x, y) -> at(x, y).let { if (i == 0) moveTo(it.x, it.y) else lineTo(it.x, it.y) } }
            close()
        }
        drawPath(eye, cs.primary, style = line)
        drawCircle(cs.primary, 18f * k, at(0f, 0f))
        cards.forEach { c ->
            drawRoundRect(if (c.pinned) cs.primary else cs.outline, at(c.x, c.y), Size(W * k, CardSize.height(c.card) * k), CornerRadius(12f * k), style = line)
            (c.card as? Card.Chart)?.let { chart ->
                val v = chart.values.filterNotNull()
                val lo = v.minOrNull() ?: return@let
                val span = (v.max() - lo).takeIf { it > 0 } ?: 1.0
                val path = Path()
                v.forEachIndexed { i, y ->
                    val p = at(c.x + 14f + (W - 28f) * i / (v.size - 1).coerceAtLeast(1), c.y + H - 18f - ((H - 50f) * (y - lo) / span).toFloat())
                    if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
                }
                drawPath(path, cs.primary.copy(alpha = 0.8f), style = line)
            }
        }
    }
}

private const val W = CardSize.W
private const val H = CardSize.H
