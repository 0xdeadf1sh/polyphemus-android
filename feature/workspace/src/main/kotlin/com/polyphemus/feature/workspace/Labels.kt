package com.polyphemus.feature.workspace

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Face
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.chat.BlockKind
import com.polyphemus.core.design.EyeMood

internal fun moodOf(f: Face): EyeMood = EyeMood.valueOf(f.name)

@Composable
internal fun tableLabel(table: String): String = tableName(table)?.let { stringResource(it) } ?: table

@StringRes
private fun tableName(table: String): Int? = when (table) {
    "bg" -> R.string.ws_data_bg
    "meal" -> R.string.ws_data_meal
    "insulin" -> R.string.ws_data_insulin
    "exercise" -> R.string.ws_data_exercise
    "steps" -> R.string.ws_data_steps
    "weight" -> R.string.ws_data_weight
    "bp" -> R.string.ws_data_bp
    "sleep" -> R.string.ws_data_sleep
    "reading" -> R.string.ws_data_reading
    "medication", "intake" -> R.string.ws_data_medication
    "photo" -> R.string.ws_data_photo
    "report" -> R.string.ws_data_report
    else -> null
}

@Composable
internal fun toolLabel(tool: String): String = when (tool) {
    AgentTools.SQL -> stringResource(R.string.ws_tool_sql)
    AgentTools.RUN -> stringResource(R.string.ws_tool_run)
    AgentTools.PLOT -> stringResource(R.string.ws_tool_plot)
    AgentTools.FORECAST -> stringResource(R.string.ws_tool_forecast)
    AgentTools.DOSE -> stringResource(R.string.ws_tool_dose)
    AgentTools.LOOK -> stringResource(R.string.ws_tool_look)
    AgentTools.NOTE -> stringResource(R.string.ws_tool_note)
    AgentTools.DRAFT -> stringResource(R.string.ws_tool_draft)
    else -> stringResource(R.string.ws_tool_unknown)
}

@StringRes
internal fun bootLabel(b: Boot): Int = when (b) {
    Boot.CONNECTING -> R.string.ws_boot_connecting
    Boot.GATHERING -> R.string.ws_boot_gathering
    Boot.READING, Boot.AWAKE -> R.string.ws_boot_reading
}

/** How much of the eye is assembled at each step; the lid opens with the first word. */
internal fun builtAt(b: Boot?): Float = when (b) {
    Boot.CONNECTING -> 0.3f
    Boot.GATHERING -> 0.58f
    Boot.READING -> 0.78f
    Boot.AWAKE, null -> 1f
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
        Face.ANNOYED -> R.string.ws_face_annoyed
    },
)
