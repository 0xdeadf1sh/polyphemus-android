package com.polyphemus.feature.workspace

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.Card
import com.polyphemus.agent.Placed
import com.polyphemus.agent.Step
import com.polyphemus.agent.Turn
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.agent.chat.MediaKind
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.agent.saved
import com.polyphemus.agent.words
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.hapticClickable

/** Oldest at the top. The list is laid out from its end, so a growing reply stays in view. */
@Composable
internal fun Conversation(
    state: WorkspaceState,
    turns: List<Turn>,
    actions: WorkspaceActions,
    modifier: Modifier,
    onAbout: (Subject) -> Unit,
) {
    val list = rememberLazyListState()
    var open by remember { mutableStateOf<Placed?>(null) }
    LaunchedEffect(turns.size) { list.scrollToItem(0) }
    val saved = state.workspace?.saved.orEmpty()
    LazyColumn(
        modifier, list, PaddingValues(horizontal = 16.dp, vertical = 12.dp), reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.Top),
    ) {
        itemsIndexed(turns.asReversed(), key = { i, _ -> turns.size - i }) { i, t ->
            // A saved reply outlives any dose in it, so it is saved without.
            val lasting = t.expired(stringResource(R.string.ws_dose_blank))
            val kept = saved.firstOrNull { (it.card as Card.Finding).words == lasting }
            TurnView(
                t, state.takeIf { i == 0 }, actions, kept != null, onOpen = { open = it },
                onSave = { if (kept == null) actions.save(lasting, t.question) else actions.discard(kept.id) },
            )
        }
    }
    open?.let { c -> CardDialog(c, actions.card, onDismiss = { open = null }) { open = null; onAbout(it) } }
}

/** [live] is the session, for the newest turn alone. */
@Composable
private fun TurnView(
    t: Turn,
    live: WorkspaceState?,
    actions: WorkspaceActions,
    saved: Boolean,
    onOpen: (Placed) -> Unit,
    onSave: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Question(t, actions.card.media)
        val busy = live?.busy == true
        val lastSaid = t.steps.indexOfLast { it is Step.Said }
        t.steps.forEachIndexed { i, s ->
            when (s) {
                is Step.Thought -> key(i) { ThoughtLine(s) }
                // While it runs, the line at the end says so.
                is Step.Used -> if (s.result != null || !busy) key(i) { UsedLine(s, actions) }
                is Step.Shown -> key(s.card.id) { Shown(s.card, actions, onOpen) }
                is Step.Said -> key(i) {
                    Column(Modifier.fillMaxWidth()) {
                        val old = s.quote?.let { expired(it, actions.card.lastLogMs) } == true
                        val words = if (old) s.expired(stringResource(R.string.ws_dose_blank)) else s.text
                        SelectionContainer { Text(words, style = MaterialTheme.typography.bodyLarge) }
                        if (i == lastSaid && !busy) {
                            GlyphButton(
                                if (saved) Glyphs.Saved else Glyphs.Save,
                                stringResource(if (saved) R.string.ws_unsave else R.string.ws_save_reply),
                                Modifier.align(Alignment.End),
                                tint = if (saved) cs.primary else cs.onSurfaceVariant,
                                onClick = onSave,
                            )
                        }
                    }
                }
            }
        }
        if (live != null && busy) {
            if (live.thoughtMs > 0) StepLine(stringResource(R.string.ws_thought_for, took(live.thoughtMs)), null)
            if (live.saying.isNotBlank()) Text(live.saying, style = MaterialTheme.typography.bodyLarge)
            working(live)?.let {
                Text(
                    it, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        if (live?.doseRemoved == true) {
            Text(stringResource(R.string.ws_dose_removed), style = MaterialTheme.typography.bodySmall, color = cs.error)
        }
    }
}

/** What it is doing, or null while its words are arriving. */
@Composable
private fun working(s: WorkspaceState): String? {
    val tool = s.tool
    return when {
        tool != null -> toolLabel(tool)
        s.thinking -> stringResource(R.string.ws_thinking)
        s.saying.isBlank() -> stringResource(R.string.ws_reading)
        else -> null
    }
}

@Composable
private fun Shown(c: Placed, actions: WorkspaceActions, onOpen: (Placed) -> Unit) = CardFrame(
    title = cardTitle(c.card),
    onOpen = if (c.card is Card.Chart || c.card is Card.Image || c.card is Card.Drawing) ({ onOpen(c) }) else null,
    onClose = { actions.discard(c.id) },
) { CardBody(c.card, actions.card, onOpen = { onOpen(c) }, onSaved = { actions.discard(c.id) }) }

@Composable
private fun ThoughtLine(s: Step.Thought) {
    val label = stringResource(R.string.ws_thought_for, took(s.ms))
    if (s.text.isBlank() && !s.cut) return StepLine(label, null)
    StepLine(label) {
        if (s.text.isNotBlank()) Detail(s.text)
        if (s.cut) {
            Text(
                stringResource(R.string.ws_thought_cut),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun UsedLine(s: Step.Used, actions: WorkspaceActions) = StepLine(usedLabel(s)) {
    val old = s.quote?.let { expired(it, actions.card.lastLogMs) } == true
    val asked = remember(s) { s.asked }
    val result = if (old) s.expired(stringResource(R.string.ws_dose_blank)) else s.result.orEmpty()
    if (asked.isNotBlank()) Detail(asked, FontFamily.Monospace)
    if (result.isNotBlank()) Detail(result, FontFamily.Monospace)
}

/** One thing it did; a tap shows [details] below. */
@Composable
private fun StepLine(label: String, details: (@Composable () -> Unit)?) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val tap = if (details == null) {
            Modifier
        } else {
            Modifier.hapticClickable(HapticEvent.Tap, onClickLabel = stringResource(R.string.ws_details)) { open = !open }
        }
        Row(tap.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = color, modifier = Modifier.weight(1f, fill = false))
            if (details != null) Icon(Glyphs.Chevron, null, Modifier.size(18.dp).rotate(if (open) 90f else 0f), tint = color)
        }
        if (open) details?.invoke()
    }
}

@Composable
private fun Detail(text: String, font: FontFamily? = null) = SelectionContainer {
    Text(
        text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontFamily = font,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface)
            .heightIn(max = 280.dp).verticalScroll(rememberScrollState()).padding(10.dp),
    )
}

@Composable
private fun Question(t: Turn, media: suspend (MediaRef) -> ByteArray?) {
    val words = listOfNotNull(
        stringResource(R.string.ws_you_spoke).takeIf { t.media.any { it.kind == MediaKind.AUDIO } },
        t.question.takeIf { it.isNotBlank() },
    ).joinToString("\n")
    val photos = t.media.filter { it.kind == MediaKind.IMAGE }
    if (words.isEmpty() && photos.isEmpty()) return
    Box(Modifier.fillMaxWidth().padding(start = 48.dp), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier.clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            photos.forEach { ref ->
                val picture by rememberPicture(ref, media)
                picture?.let {
                    Image(
                        it, stringResource(R.string.ws_card_photo), contentScale = ContentScale.Fit,
                        modifier = Modifier.heightIn(max = 160.dp).clip(RoundedCornerShape(10.dp)),
                    )
                }
            }
            if (words.isNotEmpty()) Text(words, style = MaterialTheme.typography.bodyLarge)
        }
    }
}
