package com.polyphemus.feature.workspace

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Face
import com.polyphemus.agent.Step
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.chat.BlockKind
import com.polyphemus.core.design.EyeMood

internal fun moodOf(f: Face): EyeMood = EyeMood.valueOf(f.name)

@Composable
internal fun toolLabel(tool: String): String = when (tool) {
    AgentTools.SQL -> stringResource(R.string.ws_tool_sql)
    AgentTools.RUN, AgentTools.ESTIMATE -> stringResource(R.string.ws_tool_run)
    AgentTools.REPLAY -> stringResource(R.string.ws_tool_replay)
    AgentTools.COMPARE -> stringResource(R.string.ws_tool_compare)
    AgentTools.PLOT, AgentTools.CHART, AgentTools.DIAGRAM -> stringResource(R.string.ws_tool_plot)
    AgentTools.REPORT -> stringResource(R.string.ws_tool_report)
    AgentTools.FORECAST -> stringResource(R.string.ws_tool_forecast)
    AgentTools.DOSE -> stringResource(R.string.ws_tool_dose)
    AgentTools.LOOK -> stringResource(R.string.ws_tool_look)
    AgentTools.NOTE -> stringResource(R.string.ws_tool_note)
    AgentTools.DRAFT -> stringResource(R.string.ws_tool_draft)
    AgentTools.RENAME -> stringResource(R.string.ws_tool_name)
    AgentTools.SELF -> stringResource(R.string.ws_tool_self)
    AgentTools.RANK -> stringResource(R.string.ws_tool_rank)
    AgentTools.PHOTO_MODELS -> stringResource(R.string.ws_tool_photo_models)
    AgentTools.ANALYZE -> stringResource(R.string.ws_photo_analysis)
    else -> stringResource(R.string.ws_tool_unknown)
}

/** A tool call that is over: what it did, or that it failed or was stopped. */
@Composable
internal fun usedLabel(s: Step.Used): String {
    val ms = s.ms
    return when {
        s.result == null -> stringResource(R.string.ws_used_stopped, toolLabel(s.tool))
        s.failed -> stringResource(R.string.ws_used_failed, toolLabel(s.tool))
        else -> doneLabel(s.tool)
    }.let { if (ms == null) it else stringResource(R.string.ws_used_time, it, took(ms)) }
}

@Composable
private fun doneLabel(tool: String): String = when (tool) {
    AgentTools.SQL -> stringResource(R.string.ws_did_sql)
    AgentTools.RUN, AgentTools.ESTIMATE -> stringResource(R.string.ws_did_run)
    AgentTools.REPLAY -> stringResource(R.string.ws_did_replay)
    AgentTools.COMPARE -> stringResource(R.string.ws_did_compare)
    AgentTools.PLOT, AgentTools.CHART, AgentTools.DIAGRAM -> stringResource(R.string.ws_did_plot)
    AgentTools.REPORT -> stringResource(R.string.ws_did_report)
    AgentTools.FORECAST -> stringResource(R.string.ws_did_forecast)
    AgentTools.DOSE -> stringResource(R.string.ws_did_dose)
    AgentTools.LOOK -> stringResource(R.string.ws_did_look)
    AgentTools.NOTE -> stringResource(R.string.ws_did_note)
    AgentTools.DRAFT -> stringResource(R.string.ws_did_draft)
    AgentTools.RENAME -> stringResource(R.string.ws_did_name)
    AgentTools.SELF -> stringResource(R.string.ws_did_self)
    AgentTools.RANK -> stringResource(R.string.ws_did_rank)
    AgentTools.PHOTO_MODELS -> stringResource(R.string.ws_did_photo_models)
    AgentTools.ANALYZE -> stringResource(R.string.ws_photo_analysis)
    else -> stringResource(R.string.ws_tool_unknown)
}

@Composable
internal fun took(ms: Long): String = when {
    ms < 100 -> stringResource(R.string.ws_seconds, "<${"%.1f".format(0.1)}")
    ms < 10_000 -> stringResource(R.string.ws_seconds, "%.1f".format(ms / 1_000.0))
    ms < 60_000 -> stringResource(R.string.ws_seconds, "${ms / 1_000}")
    else -> stringResource(R.string.ws_minutes, (ms / 60_000).toInt(), (ms / 1_000 % 60).toInt())
}

@StringRes
internal fun bootLabel(b: Boot): Int = when (b) {
    Boot.CONNECTING -> R.string.ws_boot_connecting
    Boot.GATHERING, Boot.AWAKE -> R.string.ws_boot_gathering
}

@StringRes
internal fun troubleLabel(t: Trouble): Int = when (t) {
    Trouble.NO_SERVER -> R.string.ws_trouble_no_server
    Trouble.OFF -> R.string.ws_trouble_off
    Trouble.OFFLINE -> R.string.ws_trouble_offline
    Trouble.UNREACHABLE -> R.string.ws_trouble_unreachable
    Trouble.KEY -> R.string.ws_trouble_key
    Trouble.LOADING -> R.string.ws_trouble_loading
    Trouble.REPLY -> R.string.ws_trouble_reply
    Trouble.SANDBOX -> R.string.ws_trouble_sandbox
}

@StringRes
internal fun blockLabel(k: BlockKind): Int = when (k) {
    BlockKind.PROMPT -> R.string.ws_block_prompt
    BlockKind.TOOLS -> R.string.ws_block_tools
    BlockKind.BRIEFING -> R.string.ws_block_briefing
    BlockKind.CHAT -> R.string.ws_block_chat
    BlockKind.RESULTS -> R.string.ws_block_results
    BlockKind.MEDIA -> R.string.ws_block_media
}

/** One colour per kind, all from the theme, so every palette keeps them apart. */
@Composable
internal fun blockColor(k: BlockKind): Color {
    val cs = MaterialTheme.colorScheme
    return when (k) {
        BlockKind.PROMPT -> cs.outline
        BlockKind.TOOLS -> cs.outline.copy(alpha = 0.55f)
        BlockKind.BRIEFING -> cs.tertiary
        BlockKind.CHAT -> cs.primary
        BlockKind.RESULTS -> cs.secondary
        BlockKind.MEDIA -> cs.error
    }
}

@Composable
internal fun faceLabel(f: Face): String = stringResource(
    when (f) {
        Face.NEUTRAL -> R.string.ws_face_neutral
        Face.CURIOUS -> R.string.ws_face_curious
        Face.CONFUSED -> R.string.ws_face_confused
        Face.SKEPTICAL -> R.string.ws_face_skeptical
        Face.SURPRISED -> R.string.ws_face_surprised
        Face.WORRIED -> R.string.ws_face_worried
        Face.PLEASED -> R.string.ws_face_pleased
        Face.EXCITED -> R.string.ws_face_excited
        Face.AMUSED -> R.string.ws_face_amused
        Face.APOLOGETIC -> R.string.ws_face_apologetic
        Face.DETERMINED -> R.string.ws_face_determined
        Face.WAKING -> R.string.ws_face_waking
        Face.LISTENING -> R.string.ws_face_listening
        Face.THINKING -> R.string.ws_face_thinking
        Face.SPEAKING -> R.string.ws_face_speaking
        Face.SLEEPING -> R.string.ws_face_sleeping
    },
)
