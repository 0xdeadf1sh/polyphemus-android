package com.polyphemus.feature.workspace

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.AgentTools
import com.polyphemus.agent.Card
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.TrendChart
import com.polyphemus.core.design.hapticClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** The calculator's result is void after one grid step, as on its own screen. */
internal const val DOSE_TTL_MS = 5 * 60_000L

/** What a card can do beyond being looked at. */
class CardActions(
    val media: suspend (MediaRef) -> ByteArray?,
    val openCalculator: () -> Unit,
    /** True once saved; otherwise the draft stays open with the refusal shown. */
    val saveDraft: suspend (Card.Draft) -> Boolean,
    /** When insulin, a meal or exercise was last logged: a dose worked out before it is void. */
    val lastLogMs: StateFlow<Long?>,
)

@Composable
internal fun CardFrame(
    pinned: Boolean,
    onPin: () -> Unit,
    onClose: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .clip(shape)
            .background(cs.surface.copy(alpha = 0.94f))
            .border(1.dp, if (pinned) cs.primary else cs.outline.copy(alpha = 0.5f), shape),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title,
                style = MaterialTheme.typography.labelMedium,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            val pin = stringResource(if (pinned) R.string.ws_unpin else R.string.ws_pin)
            Text(
                if (pinned) "◆" else "◇",
                color = if (pinned) cs.primary else cs.onSurfaceVariant,
                modifier = Modifier.hapticClickable(HapticEvent.Tap, onClickLabel = pin, onClick = onPin).padding(8.dp),
            )
            Text(
                "✕",
                color = cs.onSurfaceVariant,
                modifier = Modifier
                    .hapticClickable(HapticEvent.Reject, onClickLabel = stringResource(R.string.ws_discard), onClick = onClose)
                    .padding(8.dp),
            )
        }
        Box(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) { content() }
    }
}

@Composable
internal fun cardTitle(c: Card): String = when (c) {
    is Card.Chart -> c.title
    is Card.Image -> stringResource(R.string.ws_card_photo)
    is Card.Finding -> stringResource(R.string.ws_card_finding)
    is Card.Dose -> stringResource(R.string.ws_card_dose)
    is Card.Draft -> stringResource(R.string.ws_card_draft)
    is Card.Note -> stringResource(R.string.ws_card_note)
}

@Composable
internal fun CardBody(c: Card, actions: CardActions, onSaved: () -> Unit) {
    when (c) {
        is Card.Chart -> ChartBody(c, Modifier.fillMaxSize())
        is Card.Image -> {
            val picture by rememberPicture(c.media, actions.media)
            picture?.let {
                Image(it, c.caption, Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            }
        }
        is Card.Finding -> Words(c.text)
        is Card.Note -> Words(c.text)
        is Card.Dose -> DoseBody(c, actions.lastLogMs, actions.openCalculator)
        is Card.Draft -> DraftBody(c, actions.saveDraft, onSaved)
    }
}

@Composable
private fun Words(text: String) =
    Text(text, style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis)

@Composable
internal fun ChartBody(c: Card.Chart, modifier: Modifier = Modifier) {
    val points = remember(c) { c.times.zip(c.values).mapNotNull { (t, v) -> v?.let { t to it } } }
    if (points.size < 2) return
    val whole = points.all { it.second == Math.floor(it.second) }
    TrendChart(points, { (if (whole) "%.0f %s" else "%.1f %s").format(Locale.ROOT, it, c.unit).trim() }, modifier)
}

@Composable
internal fun rememberPicture(ref: MediaRef, load: suspend (MediaRef) -> ByteArray?) = produceState<ImageBitmap?>(null, ref.id) {
    value = withContext(Dispatchers.IO) {
        load(ref)?.let { b -> BitmapFactory.decodeByteArray(b, 0, b.size)?.asImageBitmap() }
    }
}

/** Never offers to log the dose: that is done on the calculator's screen, behind its gate. */
@Composable
private fun DoseBody(c: Card.Dose, lastLogMs: StateFlow<Long?>, openCalculator: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val logged by lastLogMs.collectAsState()
    fun aged() = System.currentTimeMillis() - c.atMs !in 0 until DOSE_TTL_MS
    var old by remember(c.atMs) { mutableStateOf(aged()) }
    LaunchedEffect(c.atMs) {
        // A short tick: one long delay would stand still while the phone sleeps.
        while (!old) {
            delay(1_000)
            old = aged()
        }
    }
    val stale = old || logged?.let { it >= c.atMs } == true
    val rescue = c.rescueCarbsG
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            when {
                stale -> stringResource(R.string.ws_dose_expired)
                rescue != null -> stringResource(R.string.ws_dose_rescue, rescue.toInt())
                c.units == null -> stringResource(R.string.ws_dose_refused)
                else -> "%.1f U".format(LocalConfiguration.current.locales[0], c.units)
            },
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = if (stale || c.units == null) cs.onSurfaceVariant else cs.primary,
        )
        Text(
            stringResource(R.string.ws_dose_for, c.carbsG.toInt(), clockText(c.atMs)),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )
        if (!stale) {
            c.lines.firstOrNull()?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = cs.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        TextButton(onClick = openCalculator) { Text(stringResource(R.string.ws_dose_open)) }
    }
}

@Composable
private fun DraftBody(c: Card.Draft, save: suspend (Card.Draft) -> Boolean, onSaved: () -> Unit) {
    fun shown(v: Double?) = v?.let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() }.orEmpty()
    var value by remember(c) { mutableStateOf(shown(c.value)) }
    var second by remember(c) { mutableStateOf(shown(c.value2)) }
    var label by remember(c) { mutableStateOf(c.label) }
    var refused by remember(c) { mutableStateOf(false) }
    var saving by remember(c) { mutableStateOf<Card.Draft?>(null) }
    LaunchedEffect(saving) {
        val d = saving ?: return@LaunchedEffect
        if (save(d)) onSaved() else { refused = true; saving = null }
    }
    fun number(t: String) = t.trim().replace(',', '.').toDoubleOrNull()
    val pair = c.kind == "blood_pressure"
    val number = number(value)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(dayClockText(c.atMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            DraftField(value, draftUnit(c.kind), Modifier.weight(1f)) { value = it; refused = false }
            if (pair) {
                Spacer(Modifier.width(6.dp))
                DraftField(second, "", Modifier.weight(1f)) { second = it; refused = false }
            }
        }
        if (c.kind == AgentTools.MEAL) {
            OutlinedTextField(
                label, { label = it }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().height(48.dp),
            )
        }
        if (refused) {
            Text(stringResource(R.string.ws_draft_refused), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        Button(
            enabled = saving == null && number != null && (!pair || number(second) != null),
            onClick = { number?.let { saving = c.copy(value = it, value2 = number(second), label = label) } },
        ) { Text(stringResource(R.string.ws_save)) }
    }
}

@Composable
private fun DraftField(text: String, unit: String, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    text, onChange, singleLine = true,
    suffix = if (unit.isEmpty()) null else ({ Text(unit) }),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
    textStyle = MaterialTheme.typography.bodyMedium,
    modifier = modifier.height(52.dp),
)

@Composable
private fun draftUnit(kind: String): String = when (kind) {
    AgentTools.MEAL -> stringResource(R.string.ws_unit_carbs)
    "blood_pressure" -> "mmHg"
    "weight" -> "kg"
    "sleep" -> "h"
    "temperature" -> "°C"
    "pulse" -> "bpm"
    "ketone" -> "mmol/L"
    "spo2" -> "%"
    else -> ""
}

/** A draft is saved at this time, so the day matters as much as the hour. */
@Composable
private fun dayClockText(ms: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(ms, locale) {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale)
            .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    }
}

@Composable
internal fun clockText(ms: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(ms, locale) {
        DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))
    }
}
