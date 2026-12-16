package com.polyphemus.feature.workspace

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.Command
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.hapticClickable

/** What can follow a slash. A tap fills the box and runs nothing. */
@Composable
internal fun CommandList(commands: List<Command>, onPick: (Command) -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    LazyColumn(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).heightIn(max = 260.dp).clip(shape).background(cs.surface)
            .border(1.dp, cs.outline.copy(alpha = 0.5f), shape),
    ) {
        items(commands, key = { it.name }) { c ->
            Column(
                Modifier.fillMaxWidth().hapticClickable(HapticEvent.Tap) { onPick(c) }.padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(c.example, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, color = cs.primary)
                Text(stringResource(commandLabel(c)), style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
            }
        }
    }
}

@StringRes
private fun commandLabel(c: Command): Int = when (c) {
    Command.COMPACT -> R.string.ws_cmd_compact
    Command.CLEAR -> R.string.ws_cmd_clear
    Command.NEW -> R.string.ws_cmd_new
    Command.RENAME -> R.string.ws_cmd_rename
    Command.RETRY -> R.string.ws_cmd_retry
    Command.COPY -> R.string.ws_cmd_copy
    Command.NOTE -> R.string.ws_cmd_note
    Command.STATS -> R.string.ws_cmd_stats
    Command.REPORT -> R.string.ws_cmd_report
    Command.MEAL -> R.string.ws_cmd_meal
    Command.WEIGHT -> R.string.ws_cmd_weight
    Command.SLEEP -> R.string.ws_cmd_sleep
    Command.BP -> R.string.ws_cmd_bp
    Command.DOSE -> R.string.ws_cmd_dose
    Command.FORECAST -> R.string.ws_cmd_forecast
    Command.DAY -> R.string.ws_cmd_day
    Command.BASAL -> R.string.ws_cmd_basal
}

/** Marked sensitive, so the keyboard and the system do not show what it says. */
internal fun copyReply(context: Context, text: String) {
    val clip = ClipData.newPlainText("Polyphemus", text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
}
