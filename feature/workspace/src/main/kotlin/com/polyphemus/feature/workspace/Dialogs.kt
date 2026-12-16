package com.polyphemus.feature.workspace

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.polyphemus.agent.AgentNote
import com.polyphemus.agent.Card
import com.polyphemus.agent.Placed
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.words
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A card at full width. Part of a chart or a photo can be marked and asked about. */
@Composable
internal fun CardDialog(c: Placed, actions: CardActions, onDismiss: () -> Unit, onAsk: (Subject) -> Unit) {
    (c.card as? Card.Drawing)?.let { return DrawingDialog(it, actions.render, onDismiss, onAsk) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(cardTitle(c.card), style = MaterialTheme.typography.titleMedium)
                if (c.from.isNotBlank()) {
                    Text(c.from, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (val card = c.card) {
                    is Card.Chart -> MarkChart(card, onAsk)
                    is Card.Image -> MarkPhoto(card, actions, onAsk)
                    else -> Unit
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.ws_close)) }
            }
        }
    }
}

@Composable
private fun MarkChart(c: Card.Chart, onAsk: (Subject) -> Unit) {
    var range by remember(c) { mutableStateOf(0f..1f) }
    val from = c.times.first()
    val span = (c.times.last() - from).coerceAtLeast(1L)
    fun at(f: Float) = from + (span * f.toDouble()).toLong()
    val cut = remember(c, range) {
        val keep = c.times.indices.filter { c.times[it] in at(range.start)..at(range.endInclusive) }
        if (keep.size < 2) c else c.copy(times = keep.map { c.times[it] }, values = keep.map { c.values[it] })
    }
    ChartBody(cut, Modifier.fillMaxWidth().height(260.dp))
    RangeSlider(range, { range = it })
    val format = remember { DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm") }
    fun stamp(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(format)
    val label = stringResource(R.string.ws_card_part, c.title)
    Button(
        onClick = {
            onAsk(Subject(label, "About the chart \"${c.title}\" between '${stamp(cut.times.first())}' and '${stamp(cut.times.last())}': "))
        },
    ) { Text(stringResource(R.string.ws_ask_part)) }
}

@Composable
private fun MarkPhoto(c: Card.Image, actions: CardActions, onAsk: (Subject) -> Unit) {
    val bytes by produceState<ByteArray?>(null, c.media.id) { value = actions.media(c.media) }
    val picture by rememberPicture(c.media, actions.media)
    val scope = rememberCoroutineScope()
    var mark by remember(c) { mutableStateOf<Rect?>(null) }
    val color = MaterialTheme.colorScheme.primary
    val shown = picture ?: return
    Image(
        shown, c.caption, contentScale = ContentScale.FillBounds,
        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp).aspectRatio(shown.width.toFloat() / shown.height)
            .clip(RoundedCornerShape(10.dp))
            .pointerInput(c.media.id) {
                var start = Offset.Zero
                detectDragGestures(onDragStart = { start = it; mark = null }) { change, _ ->
                    change.consume()
                    val p = change.position
                    // Kept as fractions, so the mark holds for the full-size picture too.
                    mark = Rect(
                        (minOf(start.x, p.x) / size.width).coerceIn(0f, 1f), (minOf(start.y, p.y) / size.height).coerceIn(0f, 1f),
                        (maxOf(start.x, p.x) / size.width).coerceIn(0f, 1f), (maxOf(start.y, p.y) / size.height).coerceIn(0f, 1f),
                    )
                }
            }
            .drawWithContent {
                drawContent()
                mark?.let { m ->
                    drawRect(
                        color, Offset(m.left * size.width, m.top * size.height), Size(m.width * size.width, m.height * size.height),
                        style = Stroke(3.dp.toPx()),
                    )
                }
            },
    )
    val label = stringResource(R.string.ws_card_part, stringResource(R.string.ws_card_photo))
    val whole = stringResource(R.string.ws_card_photo)
    Button(
        enabled = bytes != null,
        onClick = {
            val all = bytes ?: return@Button
            val m = mark?.takeIf { it.width > 0.04f && it.height > 0.04f }
            scope.launch {
                val cut = if (m == null) all else withContext(Dispatchers.Default) { crop(all, m) } ?: all
                onAsk(Subject(if (m == null) whole else label, "", cut))
            }
        },
    ) { Text(stringResource(if (mark == null) R.string.ws_ask_photo else R.string.ws_ask_part)) }
}

private fun crop(jpeg: ByteArray, m: Rect): ByteArray? = runCatching {
    val all = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
    val x = (m.left * all.width).toInt()
    val y = (m.top * all.height).toInt()
    val part = Bitmap.createBitmap(
        all, x, y, (m.width * all.width).toInt().coerceIn(1, all.width - x), (m.height * all.height).toInt().coerceIn(1, all.height - y),
    )
    ByteArrayOutputStream().also { part.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
}.getOrNull()

/** Replies the user saved in this workspace. */
@Composable
internal fun SavedDialog(saved: List<Placed>, onRemove: (String) -> Unit, onDismiss: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.ws_saved), style = MaterialTheme.typography.titleMedium)
                if (saved.isEmpty()) Text(stringResource(R.string.ws_list_empty), color = cs.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 520.dp)) {
                    itemsIndexed(saved, key = { _, c -> c.id }) { i, c ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (c.from.isNotBlank()) Text(c.from, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                                (c.card as? Card.Finding)?.let { Text(it.words, style = MaterialTheme.typography.bodyMedium) }
                            }
                            GlyphButton(Glyphs.Close, stringResource(R.string.ws_unsave)) { onRemove(c.id) }
                        }
                        if (i < saved.lastIndex) HorizontalDivider()
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.ws_close)) }
            }
        }
    }
}

private class NoteRow(val note: AgentNote, val own: Boolean)

/** Everything the model has noted about the user, newest first; each can be reworded or deleted. */
@Composable
internal fun NotesDialog(
    own: List<AgentNote>,
    shared: List<AgentNote>,
    onChange: (note: AgentNote, own: Boolean, text: String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val rows = own.asReversed().map { NoteRow(it, true) } + shared.asReversed().map { NoteRow(it, false) }
    var editing by remember { mutableStateOf<NoteRow?>(null) }
    var removing by remember { mutableStateOf<NoteRow?>(null) }
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.ws_notes), style = MaterialTheme.typography.titleMedium)
                if (rows.isEmpty()) Text(stringResource(R.string.ws_list_empty), color = cs.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 520.dp)) {
                    itemsIndexed(rows) { i, r ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.note.text, style = MaterialTheme.typography.bodyMedium)
                                if (r.own) Text(stringResource(R.string.ws_note_here), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                            }
                            GlyphButton(Glyphs.Edit, stringResource(R.string.ws_note_edit)) { editing = r }
                            GlyphButton(Glyphs.Close, stringResource(R.string.ws_delete)) { removing = r }
                        }
                        if (i < rows.lastIndex) HorizontalDivider()
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.ws_close)) }
            }
        }
    }
    editing?.let { r ->
        var text by remember(r) { mutableStateOf(r.note.text) }
        AlertDialog(
            onDismissRequest = { editing = null },
            text = { OutlinedTextField(text, { text = it.take(AgentNote.MAX_CHARS) }, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                Button(onClick = { editing = null; onChange(r.note, r.own, text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.ws_save)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.ws_cancel)) } },
        )
    }
    removing?.let { r ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.ws_note_delete_title)) },
            text = { Text(r.note.text) },
            confirmButton = {
                TextButton(onClick = { removing = null; onChange(r.note, r.own, null) }) { Text(stringResource(R.string.ws_delete), color = cs.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.ws_cancel)) } },
        )
    }
}

/** Shown instead of the workspace while it cannot reach a model. */
@Composable
fun WorkspaceBlockedDialog(why: Trouble, onServers: () -> Unit, onPrivacy: () -> Unit, onDismiss: () -> Unit) {
    val setup = why == Trouble.NO_SERVER
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (setup) R.string.ws_setup_title else troubleLabel(why))) },
        text = if (setup) ({ Text(stringResource(R.string.ws_setup_body)) }) else null,
        confirmButton = {
            Button(onClick = if (setup) onServers else onPrivacy) { Text(stringResource(if (setup) R.string.ws_servers else R.string.ws_privacy)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ws_cancel)) } },
    )
}

@Composable
internal fun Dot(color: androidx.compose.ui.graphics.Color) =
    Box(Modifier.padding(end = 6.dp).clip(RoundedCornerShape(3.dp)).background(color).padding(5.dp))
