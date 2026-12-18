package com.polyphemus.feature.models

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.polyphemus.core.design.LocalPolyphemusFonts
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.AgentState
import com.polyphemus.core.design.EmptyAction
import com.polyphemus.core.design.EmptyState
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.ScanKind
import com.polyphemus.core.design.rememberIconStyle
import com.polyphemus.core.design.rememberNavGlyph
import com.polyphemus.core.design.scanIcon
import com.polyphemus.core.design.fadingEdges
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics
import com.polyphemus.core.design.text
import com.polyphemus.core.model.BacktestRefusal
import com.polyphemus.core.model.ForecastStatus
import com.polyphemus.core.model.InferenceState
import com.polyphemus.core.model.ModelComparison
import com.polyphemus.core.model.ModelMeta
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.RunningModel
import com.polyphemus.core.design.label
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
fun ModelsScreen(
    state: InferenceState,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    diabetic: Boolean,
    onDelete: (String) -> Unit = {},
    onOpenAdapters: (String) -> Unit = {},
    importStatus: String? = null,
    onImport: () -> Unit = {},
    /** SPEC/zoo.md models: id to family; selectable, never for dosing. */
    zooModels: List<Pair<String, String>> = emptyList(),
    zooPredictions: List<ModelPrediction> = emptyList(),
    comparison: ModelComparison? = null,
    onCompare: (days: Int?) -> Unit = {},
    onCancelCompare: () -> Unit = {},
    catalog: Catalog = Catalog(),
    onDownload: (String) -> Unit = {},
    onRemoveRepo: (String) -> Unit = {},
    onSync: () -> Unit = {},
    agent: AgentState = AgentState(),
    /** The privacy switch: remote servers may be contacted. */
    remoteModels: Boolean = false,
    offline: Boolean = false,
    foundation: FoundationActions = FoundationActions(),
    embedders: List<EmbedderRow> = emptyList(),
    embedderSync: EmbedderSync = EmbedderSync(),
    onSyncEmbedders: () -> Unit = {},
    onUpdateEmbedder: (String) -> Unit = {},
    onCancelEmbedders: () -> Unit = {},
    speech: List<SpeechRow> = emptyList(),
    speechActions: SpeechActions = SpeechActions(),
    /** Null opens the tab the mode uses most. */
    startTab: ModelsTab? = null,
) {
    val haptics = rememberPolyphemusHaptics()
    var tab by rememberSaveable {
        mutableStateOf(startTab ?: if (diabetic) ModelsTab.FORECASTING else ModelsTab.FOUNDATION)
    }
    Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = tab.ordinal, containerColor = Color.Transparent, edgePadding = 16.dp) {
            ModelsTab.entries.forEach { t ->
                Tab(
                    selected = t == tab,
                    onClick = { haptics.perform(HapticEvent.SegmentTick); tab = t },
                    text = { Text(stringResource(t.label)) },
                )
            }
        }
        when {
            tab == ModelsTab.FOUNDATION -> FoundationModels(agent, remoteModels, offline, foundation)
            tab == ModelsTab.EMBEDDING -> EmbeddingModels(
                embedders, embedderSync, onSyncEmbedders, onUpdateEmbedder, onCancelEmbedders,
            )
            tab == ModelsTab.SPEECH -> SpeechModels(speech, offline, speechActions)
            else -> ForecastModels(
                state, onSelect, onOpen, onDelete, onOpenAdapters, importStatus, onImport,
                zooModels, zooPredictions, comparison, onCompare, onCancelCompare,
                catalog, onDownload, onRemoveRepo, onSync, diabetic,
            )
        }
    }
}

enum class ModelsTab(@StringRes val label: Int) {
    FOUNDATION(R.string.models_tab_foundation),
    FORECASTING(R.string.models_tab_forecasting),
    EMBEDDING(R.string.models_tab_embedding),
    SPEECH(R.string.models_tab_speech),
}

/** A photo embedder downloaded from the analysis server. */
data class EmbedderRow(
    val id: String,
    val name: String,
    /** Null when the server gave none. */
    val version: String?,
    val fetchedAt: Long,
    /** The server holds other files for it. */
    val update: Boolean,
    val bytes: Long,
    /** Input side in pixels; null when unknown. */
    val side: Int?,
    val dim: Int,
    val sha256: String,
)

/** The analysis server operation under way, or how the last one asked for here ended. */
data class EmbedderSync(
    val busy: Boolean = false,
    val step: String? = null,
    /** Null while the step has no measurable length. */
    val fraction: Float? = null,
    val error: String? = null,
    /** A sync ended and found no update. */
    val current: Boolean = false,
)

@Composable
private fun EmbeddingModels(
    embedders: List<EmbedderRow>,
    sync: EmbedderSync,
    onSync: () -> Unit,
    onUpdate: (String) -> Unit,
    onCancel: () -> Unit,
) {
    if (embedders.isEmpty()) {
        EmptyState(rememberNavGlyph("models"), stringResource(R.string.models_embedding_empty))
        return
    }
    val listState = rememberLazyListState()
    val haptics = rememberPolyphemusHaptics()
    val style = rememberIconStyle()
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    LazyColumn(Modifier.fillMaxSize().padding(16.dp).fadingEdges(listState), state = listState) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                SyncButton(sync.busy, onSync)
                if (sync.current) {
                    Text(stringResource(R.string.models_embedding_current), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (sync.busy) {
                sync.step?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                val fraction = sync.fraction
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                TextButton(onClick = { haptics.perform(HapticEvent.Reject); onCancel() }) {
                    Text(stringResource(R.string.models_cancel))
                }
            }
            sync.error?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            HorizontalDivider(Modifier.padding(top = 8.dp))
        }
        items(embedders, key = { it.id }) { e ->
            val about = embedderAbout(e.id)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(e.name, style = MaterialTheme.typography.titleMedium)
                    about?.let {
                        Text(
                            stringResource(it.text),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    EmbedderFacts(e, date, Modifier.padding(top = 12.dp))
                    if (e.update) {
                        OutlinedButton(
                            onClick = { haptics.perform(HapticEvent.Tap); onUpdate(e.id) },
                            enabled = !sync.busy,
                            modifier = Modifier.padding(top = 8.dp),
                        ) { Text(stringResource(R.string.models_update)) }
                    }
                }
                about?.let {
                    Icon(
                        remember(it, style) { scanIcon(it.icon, style) },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(48.dp),
                    )
                }
            }
            HorizontalDivider()
        }
    }
}

private enum class EmbedderAbout(val icon: ScanKind, @StringRes val text: Int) {
    FACE(ScanKind.FACE, R.string.models_embedding_face),
    FUNDUS(ScanKind.FUNDUS, R.string.models_embedding_fundus),
    EYE(ScanKind.EYE, R.string.models_embedding_eye),
    SKIN(ScanKind.SKIN, R.string.models_embedding_skin),
    TONGUE(ScanKind.TONGUE, R.string.models_embedding_tongue),
}

private fun embedderAbout(id: String): EmbedderAbout? = EmbedderAbout.entries.firstOrNull { it.name.lowercase() == id }

/** Version, date, size and hash: small and dim, apart from the description. */
@Composable
private fun EmbedderFacts(e: EmbedderRow, date: DateTimeFormatter, modifier: Modifier) {
    val day = Instant.ofEpochMilli(e.fetchedAt).atZone(ZoneId.systemDefault()).toLocalDate()
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier) {
        Text(
            listOfNotNull(
                e.version?.let { stringResource(R.string.models_embedding_version, it) },
                stringResource(R.string.models_embedding_fetched, date.format(day)),
            ).joinToString(" | "),
            style = MaterialTheme.typography.bodySmall,
            color = dim,
        )
        Text(
            listOfNotNull(
                fmtBytes(e.bytes),
                e.side?.let { "$it px" },
                stringResource(R.string.models_embedding_dim, e.dim),
            ).joinToString(" | "),
            style = MaterialTheme.typography.bodySmall,
            color = dim,
        )
        Text(
            "SHA-256 " + e.sha256.take(16),
            style = MaterialTheme.typography.bodySmall,
            fontFamily = LocalPolyphemusFonts.current.mono,
            color = dim,
        )
    }
}

/** The Hugging Face collection as the screen shows it. */
data class Catalog(
    val repos: List<String> = emptyList(),
    /** Repo to the model ids its download installed. */
    val installed: Map<String, List<String>> = emptyMap(),
    /** Repo to the fraction downloaded. */
    val downloading: Map<String, Float> = emptyMap(),
    val failed: Set<String> = emptySet(),
    val offline: Boolean = false,
    val syncing: Boolean = false,
)

@Composable
private fun Placeholder(@StringRes text: Int, modifier: Modifier = Modifier.padding(16.dp)) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

@Composable
private fun SyncButton(syncing: Boolean, onClick: () -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    OutlinedButton(onClick = { haptics.perform(HapticEvent.Tap); onClick() }, enabled = !syncing) {
        Text(stringResource(R.string.models_sync))
    }
}

private sealed interface Removal {
    val name: String
    data class Model(override val name: String) : Removal
    data class Repo(override val name: String) : Removal
}

@Composable
private fun ForecastModels(
    state: InferenceState,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenAdapters: (String) -> Unit,
    importStatus: String?,
    onImport: () -> Unit,
    zooModels: List<Pair<String, String>>,
    zooPredictions: List<ModelPrediction>,
    comparison: ModelComparison?,
    onCompare: (days: Int?) -> Unit,
    onCancelCompare: () -> Unit,
    catalog: Catalog,
    onDownload: (String) -> Unit,
    onRemoveRepo: (String) -> Unit,
    onSync: () -> Unit,
    // False: the collection can be synced and downloaded, but no model is listed, selected or run.
    diabetic: Boolean,
) {
    // Hoisted to the screen: a row recycling out of the viewport would drop a per-row confirmation.
    var confirmDelete by remember { mutableStateOf<Removal?>(null) }
    val haptics = rememberPolyphemusHaptics()
    val listState = rememberLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    val family = remember(zooModels) { zooModels.toMap() }
    val fromCatalog = remember(catalog.installed) { catalog.installed.values.flatten().toSet() }
    val shownRepos = remember(query, catalog, family) {
        catalog.repos.filter { repo ->
            matches(query, repo) || catalog.installed[repo].orEmpty().any { id -> matches(query, id, family[id].orEmpty()) }
        }
    }
    val shownZoo = remember(query, zooModels, fromCatalog, diabetic) {
        if (!diabetic) emptyList()
        else zooModels.filter { (id, family) -> id !in fromCatalog && matches(query, id, family) }
    }
    val shownRunning = remember(query, state.running, fromCatalog, diabetic) {
        if (!diabetic) emptyList()
        else state.running.filter { it.modelId !in fromCatalog && matches(query, it.modelId) }
    }
    if (catalog.repos.isEmpty() && (!diabetic || (state.running.isEmpty() && zooModels.isEmpty()))) {
        Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!diabetic) Placeholder(R.string.models_forecasting_needs_diabetic, Modifier)
            state.note?.let {
                Text(it.text(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            importStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (catalog.offline) {
                Text(
                    stringResource(R.string.models_catalog_offline),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            val actions = buildList {
                add(EmptyAction(stringResource(R.string.models_sync), onSync, enabled = !catalog.syncing))
                if (diabetic) add(EmptyAction(stringResource(R.string.models_import_zip), onImport))
            }
            EmptyState(
                rememberNavGlyph("models"),
                stringResource(R.string.models_none_installed),
                Modifier.weight(1f),
                actions = actions,
            )
        }
        return
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().padding(16.dp).fadingEdges(listState),
            state = listState,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                if (!diabetic) {
                    Placeholder(R.string.models_forecasting_needs_diabetic, Modifier.padding(bottom = 8.dp))
                } else {
                    val installed = state.running.size + zooModels.size
                    Text(
                        pluralStringResource(R.plurals.models_installed_count, installed, installed),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    state.note?.let {
                        Text(it.text(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SyncButton(catalog.syncing, onSync)
                    if (diabetic) {
                        OutlinedButton(onClick = { haptics.perform(HapticEvent.Tap); onImport() }) {
                            Text(stringResource(R.string.models_import_zip))
                        }
                    }
                }
                importStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (catalog.offline) {
                    Text(
                        stringResource(R.string.models_catalog_offline),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }

            if (diabetic) item { CompareSection(comparison, onCompare, onCancelCompare) }

            if (catalog.repos.size + state.running.size + zooModels.size > 1) {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(R.string.models_search_label)) },
                        singleLine = true,
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                TextButton(onClick = { haptics.perform(HapticEvent.Reject); query = "" }) { Text("x") }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotBlank() && shownRepos.isEmpty() && shownZoo.isEmpty() && shownRunning.isEmpty()) {
                    item {
                        Text(
                            stringResource(R.string.models_search_no_match, query.trim()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        )
                    }
                }
            }

            items(shownRepos, key = { "repo:$it" }) { repo ->
                val installedIds = catalog.installed[repo]
                val ids = installedIds?.filter { it in family }
                RepoRow(
                    repo = repo,
                    installed = installedIds != null,
                    progress = catalog.downloading[repo],
                    failed = repo in catalog.failed,
                    onDownload = onDownload,
                    onRequestRemove = { confirmDelete = Removal.Repo(it) },
                )
                if (diabetic) ids?.forEach { id ->
                    ZooRow(
                        id = id,
                        family = family.getValue(id),
                        selected = state.selectedModelId == id,
                        prediction = zooPredictions.firstOrNull { it.modelId == id },
                        onSelect = onSelect,
                        onOpen = onOpen,
                        onRequestDelete = null,
                    )
                }
                if (diabetic && installedIds != null) {
                    state.running.filter { it.modelId in installedIds }.forEach { model ->
                        ModelRow(
                            model = model,
                            prediction = state.predictions.firstOrNull { it.modelId == model.modelId },
                            meta = state.metaOf(model.modelId),
                            onSelect = onSelect,
                            onOpen = onOpen,
                            onRequestDelete = null,
                            onOpenAdapters = onOpenAdapters,
                        )
                    }
                }
                HorizontalDivider()
            }

            items(shownZoo, key = { "zoo:" + it.first }) { (id, family) ->
                ZooRow(
                    id = id,
                    family = family,
                    selected = state.selectedModelId == id,
                    prediction = zooPredictions.firstOrNull { it.modelId == id },
                    onSelect = onSelect,
                    onOpen = onOpen,
                    onRequestDelete = { confirmDelete = Removal.Model(it) },
                )
                HorizontalDivider()
            }

            items(shownRunning, key = { it.modelId }) { model ->
                ModelRow(
                    model = model,
                    prediction = state.predictions.firstOrNull { it.modelId == model.modelId },
                    meta = state.metaOf(model.modelId),
                    onSelect = onSelect,
                    onOpen = onOpen,
                    onRequestDelete = { confirmDelete = Removal.Model(it) },
                    onOpenAdapters = onOpenAdapters,
                )
                HorizontalDivider()
            }
        }
        confirmDelete?.let { target ->
            LaunchedEffect(target) { haptics.perform(HapticEvent.Warn) }
            AlertDialog(
                onDismissRequest = { haptics.perform(HapticEvent.Reject); confirmDelete = null },
                title = { Text(stringResource(R.string.models_remove_title)) },
                text = { Text(stringResource(R.string.models_remove_body, target.name)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            haptics.perform(HapticEvent.Commit)
                            when (target) {
                                is Removal.Model -> onDelete(target.name)
                                is Removal.Repo -> onRemoveRepo(target.name)
                            }
                            confirmDelete = null
                        },
                    ) {
                        Text(stringResource(R.string.models_remove), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { haptics.perform(HapticEvent.Reject); confirmDelete = null },
                    ) { Text(stringResource(R.string.models_cancel)) }
                },
            )
        }
    }
}

/** Every whitespace-separated term must appear in one of [fields], case ignored. */
internal fun matches(query: String, vararg fields: String): Boolean =
    query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        .all { term -> fields.any { it.contains(term, ignoreCase = true) } }

@Composable
private fun ModelRow(
    model: RunningModel,
    prediction: ModelPrediction?,
    meta: ModelMeta?,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onRequestDelete: ((String) -> Unit)?,
    onOpenAdapters: (String) -> Unit = {},
) {
    val haptics = rememberPolyphemusHaptics()
    Column(
        Modifier
            .fillMaxWidth()
            .hapticClickable(HapticEvent.NavSwitch) { onOpen(model.modelId) }
            .padding(vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            // §3.6-E — the dosing model picker, not a nav affordance.
            RadioButton(
                selected = model.selected,
                onClick = { haptics.perform(HapticEvent.SegmentTick); onSelect(model.modelId) },
                modifier = Modifier.size(28.dp),
            )
            Text(
                model.modelId,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (model.selected) FontWeight.Bold else FontWeight.Normal,
                fontFamily = LocalPolyphemusFonts.current.mono,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            StatusText(prediction, model.selected)
            onRequestDelete?.let { RemoveButton { it(model.modelId) } }
        }
        Text(
            // label() already ends in the precision; appending the enum repeats it.
            model.backend.label() +
                (prediction?.let { " | " + stringResource(R.string.models_anchor, it.lastBg.toInt()) } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        meta?.let { m ->
            Text(
                metaLine(LocalContext.current.resources, m),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = LocalPolyphemusFonts.current.mono,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        OutlinedButton(
            onClick = { haptics.perform(HapticEvent.Tap); onOpenAdapters(model.modelId) },
        ) { Text(stringResource(R.string.models_adapters)) }
    }
}

@Composable
private fun ZooRow(
    id: String,
    family: String,
    selected: Boolean,
    prediction: ModelPrediction?,
    onSelect: (String) -> Unit,
    onOpen: (String) -> Unit,
    onRequestDelete: ((String) -> Unit)?,
) {
    val haptics = rememberPolyphemusHaptics()
    Column(
        Modifier
            .fillMaxWidth()
            .hapticClickable(HapticEvent.NavSwitch) { onOpen(id) }
            .padding(vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(
                selected = selected,
                onClick = { haptics.perform(HapticEvent.SegmentTick); onSelect(id) },
                modifier = Modifier.size(28.dp),
            )
            Text(
                id,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                fontFamily = LocalPolyphemusFonts.current.mono,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            StatusText(prediction, selected)
            onRequestDelete?.let { RemoveButton { it(id) } }
        }
        Text(
            stringResource(R.string.models_zoo_line, family) +
                (prediction?.medianBg?.getOrNull(5)?.let { " | " + stringResource(R.string.models_zoo_30min, it.toInt()) } ?: ""),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 36.dp),
        )
    }
}

@Composable
private fun RemoveButton(onClick: () -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    TextButton(onClick = { haptics.perform(HapticEvent.Tap); onClick() }) {
        Text(stringResource(R.string.models_remove), color = MaterialTheme.colorScheme.error)
    }
}

/** One collection repo: its name, then Download, progress, or Remove. */
@Composable
private fun RepoRow(
    repo: String,
    installed: Boolean,
    progress: Float?,
    failed: Boolean,
    onDownload: (String) -> Unit,
    onRequestRemove: (String) -> Unit,
) {
    val haptics = rememberPolyphemusHaptics()
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(
                repo.substringAfter('/'),
                style = MaterialTheme.typography.titleSmall,
                fontFamily = LocalPolyphemusFonts.current.mono,
            )
            if (failed && progress == null) {
                Text(
                    stringResource(R.string.models_download_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        when {
            progress != null -> Text(
                stringResource(R.string.models_downloading, (progress * 100).toInt()),
                style = MaterialTheme.typography.labelMedium,
            )
            installed -> RemoveButton { onRequestRemove(repo) }
            else -> OutlinedButton(onClick = { haptics.perform(HapticEvent.Tap); onDownload(repo) }) {
                Text(stringResource(R.string.models_download))
            }
        }
        HfCardButton(repo)
    }
}

@Composable
private fun CompareSection(comparison: ModelComparison?, onCompare: (Int?) -> Unit, onCancel: () -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.models_compare),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f),
            )
            if (comparison is ModelComparison.Running) {
                TextButton(onClick = { haptics.perform(HapticEvent.Reject); onCancel() }) {
                    Text(stringResource(R.string.models_stop))
                }
            } else {
                for (d in COMPARE_DAYS) {
                    OutlinedButton(onClick = { haptics.perform(HapticEvent.Tap); onCompare(d) }) {
                        Text(stringResource(R.string.models_days_short, d))
                    }
                }
            }
        }
        when (comparison) {
            null -> {}
            is ModelComparison.Running -> Text(
                "${comparison.model}/${comparison.models} | ${comparison.modelId}",
                style = MaterialTheme.typography.bodySmall,
            )
            is ModelComparison.Refused -> Text(
                stringResource(
                    when (comparison.refusal) {
                        BacktestRefusal.BUSY -> R.string.models_refusal_busy_lc
                        BacktestRefusal.NOT_LOADED -> R.string.models_refusal_not_loaded_lc
                        BacktestRefusal.NO_ARTIFACT -> R.string.models_refusal_no_artifact_lc
                        BacktestRefusal.NO_SENSOR -> R.string.models_refusal_no_sensor_lc
                        BacktestRefusal.NO_HISTORY -> R.string.models_refusal_no_history_lc
                        BacktestRefusal.FAILED -> R.string.models_refusal_failed_lc
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            is ModelComparison.Done -> CompareTable(comparison)
        }
    }
}

@Composable
private fun CompareTable(done: ModelComparison.Done) {
    Text(
        stringResource(R.string.models_compare_shared, done.nShared),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    fun at(r: ModelComparison.Row, min: Int) = r.metrics.suite.horizons.firstOrNull { it.horizonMin == min }
    val rows = done.rows.sortedBy { r -> at(r, 30)?.medianLine?.rmsePoint?.takeIf { it.isFinite() } ?: Double.MAX_VALUE }
    val header = listOf(stringResource(R.string.models_col_model)) + COMPARE_HORIZONS.map { "$it" } + listOf("A 30")
    CompareLine(header, bold = true)
    for (r in rows) {
        val cells = COMPARE_HORIZONS.map { h -> at(r, h)?.medianLine?.rmsePoint.fmt1() }
        CompareLine(listOf(r.modelId + if (r.zoo) "" else " *") + cells + at(r, 30)?.medianLine?.clarkeA.fmt1(), bold = false)
    }
    Text(stringResource(R.string.models_transformer_note), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CompareLine(cells: List<String>, bold: Boolean) {
    Row(Modifier.fillMaxWidth()) {
        cells.forEachIndexed { i, c ->
            Text(
                c,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = LocalPolyphemusFonts.current.mono,
                fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
                maxLines = 1,
                modifier = if (i == 0) Modifier.weight(2.4f) else Modifier.weight(1f),
            )
        }
    }
}

private fun Double?.fmt1(): String = if (this == null || !isFinite()) "-" else "%.1f".format(this)

private val COMPARE_DAYS = listOf(7, 30)
private val COMPARE_HORIZONS = listOf(30, 60, 120)

internal fun metaLine(res: Resources, m: ModelMeta): String {
    val parts = buildList {
        m.paramCount?.let { add(res.getString(R.string.models_meta_params, fmtParams(it))) }
        m.diskBytes?.let { add(fmtBytes(it)) }
        val dims = listOfNotNull(
            m.dModel?.let { "d$it" },
            m.nLayers?.let { "L$it" },
            m.nHeads?.let { "H$it" },
        )
        if (dims.isNotEmpty()) add(dims.joinToString(" "))
    }
    return if (parts.isEmpty()) res.getString(R.string.models_meta_na) else parts.joinToString(" | ")
}

internal fun fmtParams(n: Long): String = when {
    n >= 1_000_000_000 -> "%.1fB".format(n / 1_000_000_000.0)
    n >= 1_000_000 -> "%.2fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.1fk".format(n / 1_000.0)
    else -> n.toString()
}

internal fun fmtBytes(b: Long): String = when {
    b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
    b >= 1L shl 20 -> "%.1f MB".format(b / (1L shl 20).toDouble())
    b >= 1L shl 10 -> "%.1f KB".format(b / (1L shl 10).toDouble())
    else -> "$b B"
}

@Composable
private fun statusColor(p: ModelPrediction?) = when {
    p == null -> MaterialTheme.colorScheme.onSurfaceVariant
    p.stale || p.status != ForecastStatus.OK -> MaterialTheme.colorScheme.error
    else -> MaterialTheme.colorScheme.tertiary
}

@Composable
private fun StatusText(p: ModelPrediction?, selected: Boolean) {
    val shown = p.takeIf { selected }
    Text(
        if (selected) statusLabel(shown) else stringResource(R.string.models_status_off),
        style = MaterialTheme.typography.labelMedium,
        color = statusColor(shown),
    )
}

@Composable
private fun statusLabel(p: ModelPrediction?): String = when {
    p == null -> stringResource(R.string.models_status_no_forecast)
    p.stale -> stringResource(R.string.models_status_stale)
    p.status != ForecastStatus.OK -> p.status.name
    else -> stringResource(R.string.models_status_ok)
}
