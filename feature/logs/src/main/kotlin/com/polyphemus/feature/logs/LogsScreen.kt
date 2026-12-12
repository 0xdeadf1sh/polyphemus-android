package com.polyphemus.feature.logs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Card
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.core.design.DeleteLogDialog
import com.polyphemus.core.design.EditLogDialog
import com.polyphemus.core.design.EmptyState
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.emptyActions
import com.polyphemus.core.design.rememberNavGlyph
import com.polyphemus.core.design.LogEdit
import com.polyphemus.core.design.fadingEdges
import com.polyphemus.core.design.logAmountLabel
import com.polyphemus.core.design.logDetailLabel
import com.polyphemus.core.design.logTimeLabel
import com.polyphemus.core.design.text
import com.polyphemus.core.design.panelCardColors
import com.polyphemus.core.design.rememberPolyphemusHaptics
import com.polyphemus.core.model.InsulinChoice
import com.polyphemus.core.model.LoggedEntry

@Composable
fun LogsScreen(
    entries: List<LoggedEntry> = emptyList(),
    onDelete: (LoggedEntry) -> Unit = {},
    onEdit: (LoggedEntry, LogEdit) -> Unit = { _, _ -> },
    insulins: List<InsulinChoice> = emptyList(),
    /** Position of the first of [entries] in the whole log, from 0. */
    firstRow: Int = 0,
    hasNext: Boolean = false,
    onPrev: () -> Unit = {},
    onNext: () -> Unit = {},
    onLogMeal: (() -> Unit)? = null,
    onLogInsulin: (() -> Unit)? = null,
) {
    // Held here, not per-row: the confirmation outlives the row once the list re-sorts under it.
    var pending by remember { mutableStateOf<LoggedEntry?>(null) }
    var editing by remember { mutableStateOf<LoggedEntry?>(null) }

    val listState = rememberLazyListState()
    // A new page opens at its first row.
    LaunchedEffect(firstRow) { listState.scrollToItem(0) }
    if (entries.isEmpty()) {
        EmptyState(
            glyph = rememberNavGlyph("logs"),
            text = stringResource(R.string.logs_empty),
            actions = emptyActions(
                stringResource(R.string.logs_log_meal) to onLogMeal,
                stringResource(R.string.logs_log_insulin) to onLogInsulin,
            ),
        )
        return
    }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp).fadingEdges(listState),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 16.dp),
        ) {
            // `clientId` is unique across BOTH tables, so the key needs no kind.
            items(entries, key = { it.clientId }) { entry ->
                EntryRow(entry, onDelete = { pending = entry }, onEdit = { editing = entry })
            }
        }
        if (entries.isNotEmpty() && (firstRow > 0 || hasNext)) {
            PageBar(firstRow, entries.size, hasNext, onPrev, onNext)
        }
    }

    pending?.let { entry ->
        DeleteLogDialog(
            entry = entry,
            onConfirm = { pending = null; onDelete(entry) },
            onDismiss = { pending = null },
        )
    }

    editing?.let { entry ->
        EditLogDialog(
            entry = entry,
            insulins = insulins,
            onConfirm = { edit -> editing = null; onEdit(entry, edit) },
            onDismiss = { editing = null },
        )
    }
}

@Composable
private fun PageBar(firstRow: Int, rows: Int, hasNext: Boolean, onPrev: () -> Unit, onNext: () -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { haptics.perform(HapticEvent.Tap); onPrev() }, enabled = firstRow > 0) {
            Text("<", style = MaterialTheme.typography.titleLarge)
        }
        Text("${firstRow + 1}-${firstRow + rows}", style = MaterialTheme.typography.labelLarge)
        TextButton(onClick = { haptics.perform(HapticEvent.Tap); onNext() }, enabled = hasNext) {
            Text(">", style = MaterialTheme.typography.titleLarge)
        }
    }
}

@Composable
private fun EntryRow(entry: LoggedEntry, onDelete: () -> Unit, onEdit: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Card(Modifier.fillMaxWidth(), colors = panelCardColors()) {
        // panelCardColors guarantees this ink clears AA; cs.onSurface is the role it may reject.
        val ink = LocalContentColor.current
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    logTimeLabel(entry.tsMs, entry.tzOffsetMin),
                    style = MaterialTheme.typography.labelSmall,
                    color = ink.copy(alpha = 0.6f),
                )
                Text(
                    logAmountLabel(entry).text(),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                logDetailLabel(entry)?.let {
                    Text(
                        it.text(),
                        style = MaterialTheme.typography.bodySmall,
                        color = ink.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (entry.edited) {
                Text(
                    stringResource(R.string.logs_edited),
                    style = MaterialTheme.typography.labelSmall,
                    color = ink.copy(alpha = 0.6f),
                    maxLines = 1,
                )
            }
            val haptics = rememberPolyphemusHaptics()
            TextButton(onClick = { haptics.perform(HapticEvent.Tap); onEdit() }) { Text(stringResource(R.string.logs_edit)) }
            TextButton(onClick = { haptics.perform(HapticEvent.Warn); onDelete() }) {
                Text(stringResource(R.string.logs_delete))
            }
        }
    }
}
