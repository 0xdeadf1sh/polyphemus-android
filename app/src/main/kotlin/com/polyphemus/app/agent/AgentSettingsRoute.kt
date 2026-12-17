package com.polyphemus.app.agent

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.polyphemus.agent.AgentPrefs
import com.polyphemus.agent.ToolGroup
import com.polyphemus.app.di.AppContainer
import com.polyphemus.feature.settings.AgentOptions
import com.polyphemus.feature.settings.AgentSettingsScreen
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
fun AgentSettingsRoute(container: AppContainer, go: (String) -> Unit) {
    val ss = container.settingsStore
    // Null until read: a switch moved before that would overwrite what is stored.
    val prefs by ss.agentPrefs.collectAsState(null)
    val diabetic by ss.diabeticMode.collectAsState(false)
    val now = prefs ?: return
    AgentSettingsScreen(
        options = now.options(),
        onChange = { o -> container.appScope.launch { ss.setAgentPrefs(now.with(o)) } },
        diabetic = diabetic,
        onOpenServers = { container.modelsOnServers = true; go("models") },
        onOpenPrivacy = { go("settings/privacy") },
    )
}

/** The open workspace's name, alone: the rest of the state changes with every word that arrives. */
@Composable
fun workspaceName(container: AppContainer): String? {
    val state = container.workspaceSession.state
    val name by remember(state) { state.map { it.workspace?.name }.distinctUntilChanged() }.collectAsState(state.value.workspace?.name)
    return name
}

internal fun AgentPrefs.options() = AgentOptions(
    showSteps = showSteps,
    thinking = sampling.thinkingTokens,
    temperature = sampling.temperature,
    privateNotes = privateNotes,
    lookup = ToolGroup.LOOKUP !in off,
    draw = ToolGroup.DRAW !in off,
    photos = ToolGroup.LOOK !in off,
    notes = ToolGroup.NOTES !in off,
    forms = ToolGroup.FORMS !in off,
    rename = ToolGroup.RENAME !in off,
    self = ToolGroup.SELF !in off,
    replay = ToolGroup.REPLAY !in off,
    forecast = ToolGroup.FORECAST !in off,
    review = ToolGroup.REVIEW !in off,
    dose = ToolGroup.DOSE !in off,
    analyze = ToolGroup.ANALYZE !in off,
    autoAnalyze = autoAnalyze,
)

internal fun AgentPrefs.with(o: AgentOptions) = copy(
    off = ToolGroup.entries.filterNot { g ->
        when (g) {
            ToolGroup.LOOKUP -> o.lookup
            ToolGroup.DRAW -> o.draw
            ToolGroup.LOOK -> o.photos
            ToolGroup.NOTES -> o.notes
            ToolGroup.FORMS -> o.forms
            ToolGroup.RENAME -> o.rename
            ToolGroup.SELF -> o.self
            ToolGroup.REPLAY -> o.replay
            ToolGroup.FORECAST -> o.forecast
            ToolGroup.REVIEW -> o.review
            ToolGroup.DOSE -> o.dose
            ToolGroup.ANALYZE -> o.analyze
        }
    }.toSet(),
    sampling = sampling.copy(thinkingTokens = o.thinking, temperature = o.temperature),
    privateNotes = o.privateNotes,
    showSteps = o.showSteps,
    autoAnalyze = o.autoAnalyze,
)
