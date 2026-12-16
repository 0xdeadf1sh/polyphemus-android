package com.polyphemus.feature.workspace

import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.AgentStats
import com.polyphemus.agent.Workspace
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.agent.chat.Block
import com.polyphemus.agent.chat.BlockKind
import com.polyphemus.agent.chat.Msg
import com.polyphemus.agent.chat.Timings
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.KeyValueRow
import com.polyphemus.core.design.fadingEdges
import com.polyphemus.core.design.hapticClickable
import kotlinx.coroutines.delay
import java.io.File
import java.util.Locale

/** The running model at a glance; a tap opens [StatsScreen]. */
@Composable
internal fun StatsStrip(state: WorkspaceState, modifier: Modifier, actions: WorkspaceActions) {
    val cs = MaterialTheme.colorScheme
    val s = state.stats
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.padding(horizontal = 12.dp, vertical = 6.dp).fillMaxWidth().clip(shape).background(cs.surface.copy(alpha = 0.92f))
            .border(1.dp, if (state.plainHttp) cs.error.copy(alpha = 0.7f) else cs.outline.copy(alpha = 0.4f), shape),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                state.workspace?.name.orEmpty(),
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            TextButton(onClick = actions.openList) { Text(stringResource(R.string.ws_all)) }
        }
        Column(Modifier.hapticClickable(HapticEvent.Tap, onClick = actions.openStats).fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            ContextBar(s, Modifier.fillMaxWidth().height(8.dp))
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    if (s.contextSize > 0) "${short(s.used)} / ${short(s.contextSize)}" else stringResource(R.string.ws_no_model),
                    style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                )
                s.last?.let {
                    Text(stringResource(R.string.ws_rate, rate(it.generatedPerSecond)), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                    Text(stringResource(R.string.ws_first, seconds(it.firstTokenMs)), style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
                if (state.serverName.isNotEmpty()) {
                    // Always on show: what is said here leaves the phone.
                    Text(
                        stringResource(if (state.plainHttp) R.string.ws_remote_plain else R.string.ws_remote, state.serverName),
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (state.plainHttp) cs.error else cs.primary,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ContextBar(s: AgentStats, modifier: Modifier) {
    val cs = MaterialTheme.colorScheme
    val shares = s.shares()
    val colors = BlockKind.entries.associateWith { blockColor(it) }
    val says = stringResource(R.string.ws_context_full, (s.fill * 100).toInt())
    Canvas(modifier.clip(RoundedCornerShape(4.dp)).background(cs.onSurface.copy(alpha = 0.1f)).clearAndSetSemantics { contentDescription = says }) {
        if (s.contextSize <= 0) return@Canvas
        var x = 0f
        BlockKind.entries.forEach { k ->
            val w = size.width * (shares[k] ?: 0) / s.contextSize
            drawRect(colors.getValue(k), Offset(x, 0f), Size(w, size.height))
            x += w
        }
    }
}

private enum class StatsTab(val label: Int) {
    CONTEXT(R.string.ws_stats_context), SPEED(R.string.ws_stats_speed), TOOLS(R.string.ws_stats_tools), MODEL(R.string.ws_stats_model)
}

class StatsActions(
    val setOff: (index: Int, off: Boolean) -> Unit,
    val edit: ((Workspace) -> Workspace) -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatsScreen(state: WorkspaceState, actions: StatsActions) {
    var tab by remember { mutableStateOf(StatsTab.CONTEXT) }
    val list = rememberLazyListState()
    var open by remember { mutableStateOf<Int?>(null) }
    val s = state.stats
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).fadingEdges(list), state = list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatsTab.entries.forEach { t -> FilterChip(t == tab, { tab = t }, { Text(stringResource(t.label)) }) }
            }
        }
        when (tab) {
            StatsTab.CONTEXT -> {
                item { ContextSummary(s) }
                itemsIndexed(s.blocks) { i, b ->
                    BlockRow(b, open == i, { open = if (open == i) null else i }, if (b.index >= 0) ({ actions.setOff(b.index, true) }) else null)
                }
                // What another server was told is not listed: it cannot be put back.
                val from = state.workspace?.sentFrom ?: 0
                val off = state.workspace?.messages.orEmpty().withIndex().filter { it.index >= from && it.value.off }
                if (off.isNotEmpty()) item { Text(stringResource(R.string.ws_left_out), style = MaterialTheme.typography.titleSmall) }
                itemsIndexed(off) { _, (index, m) -> OffRow(m) { actions.setOff(index, false) } }
            }
            StatsTab.SPEED -> {
                item { SpeedSummary(s) }
                item { HorizontalDivider() }
                itemsIndexed(s.replies.asReversed()) { _, t -> ReplyRow(t) }
            }
            StatsTab.TOOLS -> itemsIndexed(s.tools.entries.sortedByDescending { it.value.calls }) { _, (name, t) ->
                KeyValueRow(
                    toolLabel(name),
                    stringResource(R.string.ws_tool_tally, t.calls, t.failed, seconds(if (t.calls == 0) 0 else t.ms / t.calls)),
                )
            }
            StatsTab.MODEL -> item { ModelPart(state, actions) }
        }
    }
}

@Composable
private fun ContextSummary(s: AgentStats) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    ContextBar(s, Modifier.fillMaxWidth().height(22.dp))
    Text(stringResource(R.string.ws_context_of, s.used, s.contextSize), style = MaterialTheme.typography.titleMedium)
    s.shares().forEach { (k, n) ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(blockColor(k))
            Text(stringResource(blockLabel(k)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text("$n", style = MaterialTheme.typography.bodyMedium)
        }
    }
    HorizontalDivider(Modifier.padding(top = 6.dp))
}

/** Opens to exactly what the model is sent; a message can be left out from the next turn on. */
@Composable
private fun BlockRow(b: Block, open: Boolean, onOpen: () -> Unit, onOff: (() -> Unit)?) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.hapticClickable(HapticEvent.Tap, onClick = onOpen).fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dot(blockColor(b.kind))
            Text(
                if (b.kind == BlockKind.RESULTS) toolLabel(b.title) else stringResource(blockLabel(b.kind)),
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f),
            )
            Text("~${b.tokens}", style = MaterialTheme.typography.labelMedium, color = cs.onSurfaceVariant)
        }
        if (b.text.isNotBlank()) {
            Text(
                b.text, style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
                maxLines = if (open) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (open && onOff != null) TextButton(onClick = onOff) { Text(stringResource(R.string.ws_leave_out)) }
    }
}

@Composable
private fun OffRow(m: Msg, onBack: () -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    val text = when (m) {
        is Msg.User -> m.text
        is Msg.Assistant -> m.text.ifBlank { m.calls.joinToString { it.name } }
        is Msg.Tool -> m.text
    }
    Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    TextButton(onClick = onBack) { Text(stringResource(R.string.ws_put_back)) }
}

@Composable
private fun SpeedSummary(s: AgentStats) = Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    if (s.replies.isEmpty()) {
        Text(stringResource(R.string.ws_no_replies), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return@Column
    }
    Bars(stringResource(R.string.ws_speed_writing), s.replies.map { it.generatedPerSecond })
    Bars(stringResource(R.string.ws_speed_reading), s.replies.map { it.promptPerSecond })
    KeyValueRow(stringResource(R.string.ws_cache_hits), "${(s.cacheHits * 100).toInt()} %")
    KeyValueRow(stringResource(R.string.ws_first_mean), seconds(s.replies.map { it.firstTokenMs }.average().toLong()))
    KeyValueRow(stringResource(R.string.ws_tokens_written), s.replies.sumOf { it.generated }.toString())
    KeyValueRow(stringResource(R.string.ws_network), seconds(s.replies.map(::outside).average().toLong()))
}

/** What the server did not account for: the network, and waiting its turn. */
private fun outside(t: Timings): Long = (t.totalMs - t.promptMs - t.generatedMs).toLong().coerceAtLeast(0L)

@Composable
private fun Bars(label: String, values: List<Double>) {
    val cs = MaterialTheme.colorScheme
    val top = values.max().coerceAtLeast(0.1)
    KeyValueRow(label, stringResource(R.string.ws_rate, rate(values.last())))
    Canvas(Modifier.fillMaxWidth().height(56.dp).clearAndSetSemantics {}) {
        val w = (size.width / maxOf(values.size, 24)).coerceAtMost(24.dp.toPx())
        values.takeLast((size.width / w).toInt()).forEachIndexed { i, v ->
            val h = (size.height * v / top).toFloat()
            drawRect(cs.primary.copy(alpha = 0.8f), Offset(i * w, size.height - h), Size(w * 0.8f, h))
        }
    }
}

@Composable
private fun ReplyRow(t: Timings) = KeyValueRow(
    stringResource(R.string.ws_reply_tokens, t.prompt, t.cached, t.generated),
    stringResource(R.string.ws_reply_time, seconds(t.firstTokenMs), seconds(t.totalMs)),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelPart(state: WorkspaceState, actions: StatsActions) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val w = state.workspace ?: return@Column
    KeyValueRow(stringResource(R.string.ws_model), state.modelName)
    KeyValueRow(stringResource(R.string.ws_server), state.serverName)
    KeyValueRow(stringResource(R.string.ws_context_size), state.stats.contextSize.toString())
    KeyValueRow(
        stringResource(R.string.ws_senses),
        listOfNotNull(
            stringResource(R.string.ws_sense_text),
            stringResource(R.string.ws_sense_images).takeIf { state.images },
            stringResource(R.string.ws_sense_audio).takeIf { state.audio },
        ).joinToString(),
    )
    Text(stringResource(R.string.ws_thinking_limit), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(64, 128, 256, 1_024, -1).forEach { n ->
            FilterChip(
                w.sampling.thinkingTokens == n,
                { actions.edit { it.copy(sampling = it.sampling.copy(thinkingTokens = n)) } },
                { Text(if (n < 0) stringResource(R.string.ws_no_limit) else "$n") },
            )
        }
    }
    Text(stringResource(R.string.ws_temperature), style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(0.2, 0.5, 0.8, 1.0).forEach { t ->
            FilterChip(w.sampling.temperature == t, { actions.edit { it.copy(sampling = it.sampling.copy(temperature = t)) } }, { Text("$t") })
        }
    }
    FilterChip(w.privateNotes, { actions.edit { it.copy(privateNotes = !it.privateNotes) } }, { Text(stringResource(R.string.ws_private_notes)) })
    HorizontalDivider()
    PhonePart()
}

/** This phone's own load. The server's is not in its API. */
@Composable
private fun PhonePart() {
    val context = LocalContext.current
    val now by produceState(PhoneLoad()) {
        var before = cpuMs()
        var at = System.nanoTime()
        while (true) {
            delay(1_500)
            val cpu = cpuMs()
            val t = System.nanoTime()
            val busy = (cpu - before) / ((t - at) / 1e6)
            before = cpu
            at = t
            value = PhoneLoad((busy * 100).toInt().coerceAtLeast(0), memoryMb(), thermal(context))
        }
    }
    Text(stringResource(R.string.ws_this_phone), style = MaterialTheme.typography.titleSmall)
    KeyValueRow(stringResource(R.string.ws_phone_cpu), "${now.cpu} %")
    KeyValueRow(stringResource(R.string.ws_phone_memory), "${now.memoryMb} MB")
    now.thermal?.let { KeyValueRow(stringResource(R.string.ws_phone_heat), "${(it * 100).toInt()} %") }
}

private class PhoneLoad(val cpu: Int = 0, val memoryMb: Long = 0, val thermal: Float? = null)

private fun cpuMs(): Long = android.os.Process.getElapsedCpuTime()

/** Resident memory of the app's own process. */
private fun memoryMb(): Long = runCatching {
    File("/proc/self/statm").readText().split(" ")[1].toLong() * 4_096 / (1 shl 20)
}.getOrDefault(0L)

/** Share of the heat at which Android starts to throttle; null when the phone will not say. */
private fun thermal(c: Context): Float? =
    c.getSystemService(PowerManager::class.java).getThermalHeadroom(0).takeIf { it.isFinite() && it > 0f }

internal fun short(n: Int): String = if (n >= 10_000) "${n / 1_000}k" else if (n >= 1_000) "%.1fk".format(Locale.ROOT, n / 1_000.0) else "$n"
private fun rate(v: Double): String = if (v >= 100) "%.0f".format(Locale.ROOT, v) else "%.1f".format(Locale.ROOT, v)
private fun seconds(ms: Long): String = if (ms < 1_000) "$ms ms" else "%.1f s".format(Locale.ROOT, ms / 1_000.0)
