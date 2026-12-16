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
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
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
import com.polyphemus.agent.Card
import com.polyphemus.agent.Face
import com.polyphemus.agent.Placed
import com.polyphemus.agent.chat.Msg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A card at full width. Part of a chart or a photo can be marked and asked about. */
@Composable
internal fun CardDialog(c: Placed, actions: CardActions, onSaved: () -> Unit, onDismiss: () -> Unit, onAsk: (Subject) -> Unit) {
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
                    else -> Box(Modifier.fillMaxWidth().heightIn(max = 360.dp)) { CardBody(card, actions, onSaved) }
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

private class Turn(val question: String, val spoken: Boolean, val pictured: Boolean, val answer: String, val tools: List<String>)

private fun turns(all: List<Msg>): List<Turn> {
    val out = ArrayList<Turn>()
    var ask: Msg.User? = null
    var tools = ArrayList<String>()
    for (m in all) when (m) {
        is Msg.User -> { ask = m; tools = ArrayList() }
        is Msg.Tool -> tools += m.name
        is Msg.Assistant -> if (m.calls.isEmpty()) {
            val q = ask
            val words = if (q == null || q.briefing) "" else q.text.replace(CLOCK, "")
            out += Turn(
                words, q?.media?.any { it.mime.startsWith("audio") } == true, q?.media?.any { it.mime.startsWith("image") } == true,
                Face.split(m.text).second, tools,
            )
        }
    }
    return out
}

/** The clock the app puts before a message sent after a pause. */
private val CLOCK = Regex("""^\(It is [0-9: -]+\.\) """)

/** Every turn of the workspace, newest first; one can be kept on the canvas. */
@Composable
internal fun HistoryDialog(messages: List<Msg>, onKeep: (text: String, from: String) -> Unit, onDismiss: () -> Unit) {
    val all = remember(messages) { turns(messages).asReversed() }
    val cs = MaterialTheme.colorScheme
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(16.dp), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(stringResource(R.string.ws_history), style = MaterialTheme.typography.titleMedium)
                if (all.isEmpty()) Text(stringResource(R.string.ws_history_empty), color = cs.onSurfaceVariant)
                LazyColumn(Modifier.heightIn(max = 520.dp)) {
                    itemsIndexed(all) { i, t ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val asked = listOfNotNull(
                                stringResource(R.string.ws_you_spoke).takeIf { t.spoken },
                                stringResource(R.string.ws_you_showed).takeIf { t.pictured },
                                t.question.takeIf { it.isNotBlank() },
                            ).joinToString(" | ").ifEmpty { stringResource(R.string.ws_woke_up) }
                            Text(asked, style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
                            Text(t.answer, style = MaterialTheme.typography.bodyMedium)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    t.tools.map { toolLabel(it) }.joinToString(" > "),
                                    style = MaterialTheme.typography.labelSmall, color = cs.primary, modifier = Modifier.weight(1f),
                                )
                                if (t.answer.isNotBlank()) {
                                    TextButton(onClick = { onKeep(t.answer, t.question) }) { Text(stringResource(R.string.ws_keep)) }
                                }
                            }
                        }
                        if (i < all.lastIndex) HorizontalDivider()
                    }
                }
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.ws_close)) }
            }
        }
    }
}

@Composable
internal fun Dot(color: androidx.compose.ui.graphics.Color) =
    Box(Modifier.padding(end = 6.dp).clip(RoundedCornerShape(3.dp)).background(color).padding(5.dp))
