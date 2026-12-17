package com.polyphemus.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** What the agent may do, and what a new workspace starts with. */
data class AgentOptions(
    val showSteps: Boolean = true,
    /** Tokens; -1 is no limit. */
    val thinking: Int = 128,
    val temperature: Double = 1.0,
    val privateNotes: Boolean = false,
    val lookup: Boolean = true,
    val draw: Boolean = true,
    val photos: Boolean = true,
    val notes: Boolean = true,
    val forms: Boolean = true,
    val rename: Boolean = true,
    val self: Boolean = true,
    val replay: Boolean = true,
    val forecast: Boolean = true,
    val review: Boolean = true,
    val dose: Boolean = true,
    val analyze: Boolean = true,
    /** Off: each analysis waits for a tap. */
    val autoAnalyze: Boolean = false,
)

@Composable
fun AgentSettingsScreen(
    options: AgentOptions,
    onChange: (AgentOptions) -> Unit,
    /** General mode withholds the glucose and insulin tools whatever is set here. */
    diabetic: Boolean,
    onOpenServers: () -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    val o = options
    SettingsScaffold(SettingsScreenKey.AGENT) {
        SettingsNavRow(stringResource(R.string.settings_agent_servers), onClick = onOpenServers)
        SettingsNavRow(stringResource(R.string.settings_crumb_privacy),stringResource(R.string.settings_agent_privacy_sub), onClick = onOpenPrivacy)
        ToggleRow(agentSteps, o.showSteps) { onChange(o.copy(showSteps = it)) }

        SettingsSectionHeader(R.string.settings_agent_new_sec)
        ChipPicker(
            agentThinking,
            listOf(64, 128, 256, 1_024, -1).map { it to if (it < 0) stringResource(R.string.settings_agent_no_limit) else "$it" },
            selected = o.thinking,
        ) { onChange(o.copy(thinking = it)) }
        ChipPicker(agentTemperature, listOf(0.2, 0.5, 0.8, 1.0).map { it to "$it" }, selected = o.temperature) { onChange(o.copy(temperature = it)) }
        ToggleRow(agentPrivateNotes, o.privateNotes) { onChange(o.copy(privateNotes = it)) }

        SettingsSectionHeader(R.string.settings_agent_tools_sec)
        ToggleRow(agentLookup, o.lookup) { onChange(o.copy(lookup = it)) }
        ToggleRow(agentDraw, o.draw) { onChange(o.copy(draw = it)) }
        ToggleRow(agentPhotos, o.photos) { onChange(o.copy(photos = it)) }
        ToggleRow(agentAnalyze, o.analyze) { onChange(o.copy(analyze = it)) }
        ToggleRow(agentAutoAnalyze, o.autoAnalyze && o.analyze, enabled = o.analyze) { onChange(o.copy(autoAnalyze = it)) }
        ToggleRow(agentNotes, o.notes) { onChange(o.copy(notes = it)) }
        ToggleRow(agentForms, o.forms) { onChange(o.copy(forms = it)) }
        ToggleRow(agentRename, o.rename) { onChange(o.copy(rename = it)) }
        ToggleRow(agentSelf, o.self) { onChange(o.copy(self = it)) }
        ToggleRow(agentReplay, o.replay && diabetic, enabled = diabetic) { onChange(o.copy(replay = it)) }
        ToggleRow(agentForecast, o.forecast && diabetic, enabled = diabetic) { onChange(o.copy(forecast = it)) }
        ToggleRow(agentReview, o.review && diabetic, enabled = diabetic) { onChange(o.copy(review = it)) }
        ToggleRow(agentDose, o.dose && diabetic, enabled = diabetic) { onChange(o.copy(dose = it)) }
        if (!diabetic) SettingsNote(R.string.settings_agent_general_note)
    }
}

private fun knob(id: String, label: Int, subtitle: Int, vararg synonyms: String, section: Int = R.string.settings_agent_tools_sec) =
    SettingsKnob("agent.$id", SettingsScreenKey.AGENT, section, label, subtitle, synonyms.toList())

private val agentSteps = knob(
    "steps", R.string.settings_agent_steps_label, R.string.settings_agent_steps_sub,
    "thoughts", "thinking", "tool calls", "agent", section = R.string.settings_agent_sec,
)
private val agentThinking = knob(
    "thinking", R.string.settings_agent_thinking_label, R.string.settings_agent_thinking_sub,
    "reasoning", "tokens", "budget", "agent", section = R.string.settings_agent_new_sec,
)
private val agentTemperature = knob(
    "temperature", R.string.settings_agent_temperature_label, R.string.settings_agent_temperature_sub,
    "sampling", "randomness", "agent", section = R.string.settings_agent_new_sec,
)
private val agentPrivateNotes = knob(
    "private_notes", R.string.settings_agent_private_label, R.string.settings_agent_private_sub,
    "memory", "agent", section = R.string.settings_agent_new_sec,
)
private val agentLookup = knob("lookup", R.string.settings_agent_lookup_label, R.string.settings_agent_lookup_sub, "sql", "query", "script", "starlark")
private val agentDraw = knob("draw", R.string.settings_agent_draw_label, R.string.settings_agent_draw_sub, "plot", "diagram", "vega", "mermaid")
private val agentPhotos = knob("photos", R.string.settings_agent_photos_label, R.string.settings_agent_photos_sub, "image", "vision", "agent")
private val agentAnalyze = knob("analyze", R.string.settings_agent_analyze_label, R.string.settings_agent_analyze_sub, "encrypted", "fhe", "mcp", "agent")
private val agentAutoAnalyze = knob("auto_analyze", R.string.settings_agent_auto_label, R.string.settings_agent_auto_sub, "automatic", "confirm", "agent")
private val agentNotes = knob("notes", R.string.settings_agent_notes_label, R.string.settings_agent_notes_sub, "memory", "remember", "agent")
private val agentForms = knob("forms", R.string.settings_agent_forms_label, R.string.settings_agent_forms_sub, "draft", "entry", "agent")
private val agentRename = knob("rename", R.string.settings_agent_rename_label, R.string.settings_agent_rename_sub, "workspace name", "title")
private val agentSelf = knob("self", R.string.settings_agent_self_label, R.string.settings_agent_self_sub, "metacognition", "introspection", "self")
private val agentReplay = knob("replay", R.string.settings_agent_replay_label, R.string.settings_agent_replay_sub, "day replay", "agent")
private val agentForecast = knob("forecast", R.string.settings_agent_forecast_label, R.string.settings_agent_forecast_sub, "agent")
private val agentReview = knob("review", R.string.settings_agent_review_label, R.string.settings_agent_review_sub, "compare meals", "agent")
private val agentDose = knob("dose", R.string.settings_agent_dose_label, R.string.settings_agent_dose_sub, "agent")

internal val settingsAgentKnobs = listOf(
    agentSteps, agentThinking, agentTemperature, agentPrivateNotes, agentLookup, agentDraw, agentPhotos, agentAnalyze, agentAutoAnalyze,
    agentNotes, agentForms, agentRename, agentSelf, agentReplay, agentForecast, agentReview, agentDose,
)
