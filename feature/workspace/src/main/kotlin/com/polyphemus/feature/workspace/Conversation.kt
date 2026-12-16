package com.polyphemus.feature.workspace

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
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
    showSteps: Boolean,
    actions: WorkspaceActions,
    modifier: Modifier,
    onEdit: (Turn) -> Unit,
    onAbout: (Subject) -> Unit,
) {
    val list = rememberLazyListState()
    val context = LocalContext.current
    var open by remember { mutableStateOf<Placed?>(null) }
    LaunchedEffect(turns.size, state.workspace?.cards?.size) { list.scrollToItem(0) }
    val saved = state.workspace?.saved.orEmpty()
    // The first question the model can still see; -1 when it sees none of them.
    val from = state.workspace?.sentFrom ?: 0
    val seen = if (from == 0) 0 else turns.indexOfFirst { it.at >= from }
    val summed = state.workspace?.summary?.isNotEmpty() == true
    LazyColumn(
        modifier, list, PaddingValues(horizontal = 16.dp, vertical = 12.dp), reverseLayout = true,
        verticalArrangement = Arrangement.spacedBy(24.dp, Alignment.Top),
    ) {
        itemsIndexed(turns.asReversed(), key = { i, _ -> turns.size - i }) { i, t ->
            // A saved reply outlives any dose in it, so it is saved without.
            val lasting = t.expired(stringResource(R.string.ws_dose_blank))
            val kept = saved.firstOrNull { (it.card as Card.Finding).words == lasting }
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                if (seen > 0 && seen == turns.size - 1 - i) CutLine(summed)
                TurnView(
                    t, state.takeIf { i == 0 }, showSteps, actions, kept != null, onOpen = { open = it },
                    onSave = { if (kept == null) actions.save(lasting, t.question) else actions.discard(kept.id) },
                    onCopy = { copyReply(context, lasting) },
                    onEdit = if (t.at >= 0 && t.question.isNotBlank() && !state.busy) ({ onEdit(t) }) else null,
                )
                if (seen < 0 && i == 0) CutLine(summed)
            }
        }
    }
    open?.let { c -> CardDialog(c, actions.card, onDismiss = { open = null }) { open = null; onAbout(it) } }
}

/** The model no longer sees what is above this; [summed] if it has a summary instead. */
@Composable
private fun CutLine(summed: Boolean) = Row(
    Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    HorizontalDivider(Modifier.weight(1f))
    Text(
        stringResource(if (summed) R.string.ws_cut_summed else R.string.ws_cut_unseen),
        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    HorizontalDivider(Modifier.weight(1f))
}

/** [live] is the session, for the newest turn alone. */
@Composable
private fun TurnView(
    t: Turn,
    live: WorkspaceState?,
    showSteps: Boolean,
    actions: WorkspaceActions,
    saved: Boolean,
    onOpen: (Placed) -> Unit,
    onSave: () -> Unit,
    onCopy: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    val cs = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Question(t, actions.card.media, onEdit)
        val busy = live?.busy == true
        val lastSaid = t.steps.indexOfLast { it is Step.Said }
        t.steps.forEachIndexed { i, s ->
            when (s) {
                is Step.Thought -> if (showSteps) key(i) { ThoughtLine(s) }
                // While it runs, the line at the end says so.
                is Step.Used -> if (showSteps && (s.result != null || !busy)) key(i) { UsedLine(s, actions) }
                is Step.Shown -> key(s.card.id) { Shown(s.card, actions, onOpen) }
                is Step.Said -> key(i) {
                    Column(Modifier.fillMaxWidth()) {
                        val old = s.quote?.let { expired(it, actions.card.lastLogMs) } == true
                        val words = if (old) s.expired(stringResource(R.string.ws_dose_blank)) else s.text
                        SelectionContainer { Text(words, style = MaterialTheme.typography.bodyLarge) }
                        if (i == lastSaid && !busy) {
                            Row(Modifier.align(Alignment.End)) {
                                GlyphButton(Glyphs.Copy, stringResource(R.string.ws_cmd_copy), onClick = onCopy)
                                GlyphButton(
                                    if (saved) Glyphs.Saved else Glyphs.Save,
                                    stringResource(if (saved) R.string.ws_unsave else R.string.ws_save_reply),
                                    tint = if (saved) cs.primary else cs.onSurfaceVariant,
                                    onClick = onSave,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (live != null && busy) {
            if (showSteps && live.thoughtMs > 0) StepLine(Act.THINK, stringResource(R.string.ws_thought_for, took(live.thoughtMs)), null)
            if (live.saying.isNotBlank()) Text(live.saying, style = MaterialTheme.typography.bodyLarge)
            working(live)?.let { (act, label) ->
                Row(
                    Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
                ) {
                    StepIcon(act, running = true)
                    Text(label, style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant)
                }
            }
        }
        if (live?.doseRemoved == true) {
            Text(stringResource(R.string.ws_dose_removed), style = MaterialTheme.typography.bodySmall, color = cs.error)
        }
    }
}

/** What it is doing, or null while its words are arriving. */
@Composable
private fun working(s: WorkspaceState): Pair<Act, String>? {
    val tool = s.tool
    return when {
        s.compacting -> Act.COMPACT to stringResource(R.string.ws_compacting)
        tool != null -> Act.of(tool) to toolLabel(tool)
        s.thinking -> Act.THINK to stringResource(R.string.ws_thinking)
        s.saying.isBlank() -> Act.READ to stringResource(R.string.ws_reading)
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
    if (s.text.isBlank() && !s.cut) return StepLine(Act.THINK, label, null)
    StepLine(Act.THINK, label) {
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
private fun UsedLine(s: Step.Used, actions: WorkspaceActions) = StepLine(Act.of(s.tool), usedLabel(s)) {
    val old = s.quote?.let { expired(it, actions.card.lastLogMs) } == true
    val asked = remember(s) { s.asked }
    val result = if (old) s.expired(stringResource(R.string.ws_dose_blank)) else s.result.orEmpty()
    if (asked.isNotBlank()) Detail(asked, FontFamily.Monospace)
    if (result.isNotBlank()) Detail(result, FontFamily.Monospace)
}

/** One thing it did; a tap shows [details] below. */
@Composable
private fun StepLine(act: Act, label: String, details: (@Composable () -> Unit)?) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    var open by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val tap = if (details == null) {
            Modifier
        } else {
            Modifier.hapticClickable(HapticEvent.Tap, onClickLabel = stringResource(R.string.ws_details)) { open = !open }
        }
        Row(tap.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            StepIcon(act, running = false, Modifier.padding(end = 8.dp))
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
private fun Question(t: Turn, media: suspend (MediaRef) -> ByteArray?, onEdit: (() -> Unit)?) {
    val words = listOfNotNull(
        stringResource(R.string.ws_you_spoke).takeIf { t.media.any { it.kind == MediaKind.AUDIO } },
        t.question.takeIf { it.isNotBlank() },
    ).joinToString("\n")
    val photos = t.media.filter { it.kind == MediaKind.IMAGE }
    if (words.isEmpty() && photos.isEmpty()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        // The space stays while a reply runs, so the question keeps its width.
        if (onEdit != null) GlyphButton(Glyphs.Edit, stringResource(R.string.ws_note_edit), onClick = onEdit) else Spacer(Modifier.width(44.dp))
        Column(
            Modifier.weight(1f, fill = false).clip(RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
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
