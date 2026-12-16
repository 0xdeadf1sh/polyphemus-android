package com.polyphemus.feature.workspace

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.polyphemus.agent.Boot
import com.polyphemus.agent.Card
import com.polyphemus.agent.Face
import com.polyphemus.agent.CardSize
import com.polyphemus.agent.Placed
import com.polyphemus.agent.TableDoc
import com.polyphemus.agent.Trouble
import com.polyphemus.agent.WorkspaceState
import com.polyphemus.core.design.ExpressiveEye
import com.polyphemus.core.design.EyeMood
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.LocalAnimationsEnabled
import com.polyphemus.core.design.hapticClickable
import com.polyphemus.core.design.rememberPolyphemusHaptics
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** What a question is about: something dragged onto the eye, or cut out of a card. */
class Subject(val label: String, val words: String, val picture: ByteArray? = null)

class WorkspaceActions(
    val say: (text: String, subject: Subject?, clip: ByteArray?, photo: ByteArray?) -> Unit,
    val stop: () -> Unit,
    val retry: () -> Unit,
    val move: (id: String, x: Float, y: Float) -> Unit,
    val pin: (id: String) -> Unit,
    val discard: (id: String) -> Unit,
    val clearUnpinned: () -> Unit,
    val keep: (Card, from: String) -> Unit,
    val openStats: () -> Unit,
    val openServers: () -> Unit,
    val openList: () -> Unit,
    val openPrivacy: () -> Unit,
    val card: CardActions,
)

private val EYE = 132.dp
private const val RING_X = 138f
private const val RING_Y = 122f

/** The canvas's centre sits this far down the screen, so cards have room below the eye. */
private const val EYE_AT = 0.27f

@Composable
fun WorkspaceScreen(
    state: WorkspaceState,
    actions: WorkspaceActions,
    /** The app's own camera, shown full screen; it hands back a JPEG or null. */
    camera: @Composable (onDone: (ByteArray?) -> Unit) -> Unit,
) {
    val density = LocalDensity.current
    val haptics = rememberPolyphemusHaptics()
    var pan by remember(state.workspace?.id) { mutableStateOf(Offset.Zero) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    var subject by remember(state.workspace?.id) { mutableStateOf<Subject?>(null) }
    var shown by remember(state.workspace?.id) { mutableStateOf<String?>(null) }
    var history by remember { mutableStateOf(false) }
    var shooting by remember { mutableStateOf(false) }
    var listening by remember { mutableStateOf(false) }
    val cards = state.workspace?.cards.orEmpty()
    val origin by remember { derivedStateOf { Offset(size.width / 2f, size.height * EYE_AT) + pan } }

    if (shooting) {
        var photo by remember { mutableStateOf<ByteArray?>(null) }
        val label = stringResource(R.string.ws_new_photo)
        camera { jpeg ->
            photo = jpeg
            if (jpeg != null) subject = Subject(label, "", jpeg)
            shooting = false
        }
        return
    }
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { size = it }) {
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectDragGestures { change, by -> change.consume(); pan += by }
            },
        )
        val docs = state.tables
        val spots = remember(docs) { orbit(docs) }
        val lit = spots.filter { (doc, _) -> doc.name in state.touched }
        Links(lit.map { it.second }, origin, active = state.tool != null)
        spots.forEach { (doc, at) ->
            key(doc.name) {
                val name = tableLabel(doc.name)
                DataObject(name, lit = doc.name in state.touched, origin, at) {
                    haptics.perform(HapticEvent.Commit)
                    subject = Subject(name, "About the ${doc.name} table: ")
                }
            }
        }
        cards.forEach { c ->
            key(c.id) {
                val title = cardTitle(c.card)
                CanvasCard(
                    c, origin, title, actions,
                    onOpen = { shown = c.id },
                    onAsk = { haptics.perform(HapticEvent.Commit); subject = c.subject(title) },
                )
            }
        }
        val looking = lit.firstOrNull()?.second?.takeIf { state.tool != null }?.let { Offset(it.x / RING_X, it.y / RING_Y) }
        Eye(state, listening, looking, Modifier.offset {
            val half = with(density) { EYE.toPx() / 2 }
            IntOffset((origin.x - half).roundToInt(), (origin.y - half).roundToInt())
        })
        Caption(state, Modifier.align(Alignment.TopCenter).padding(top = with(density) { (size.height * EYE_AT).toDp() } + EYE / 2 + 4.dp)) {
            if (state.saying.isNotBlank()) actions.keep(Card.Finding(state.saying), "")
        }
        StatsStrip(state, Modifier.align(Alignment.TopCenter), actions)
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            state.trouble?.let { TroubleBar(it, actions) }
            Dock(
                state = state,
                subject = subject,
                onDropSubject = { subject = null },
                onSay = { text, clip ->
                    val s = subject
                    subject = null
                    actions.say(text, s, clip, null)
                },
                onStop = actions.stop,
                onCamera = { shooting = true },
                onHistory = { history = true },
                onCentre = { pan = Offset.Zero },
                onClear = actions.clearUnpinned,
                onListening = { listening = it },
                canClear = cards.any { !it.pinned },
                moved = pan != Offset.Zero,
            )
        }
    }
    cards.firstOrNull { it.id == shown }?.let { c ->
        CardDialog(c, actions.card, onSaved = { actions.discard(c.id); shown = null }, onDismiss = { shown = null }) { cut ->
            subject = cut
            shown = null
        }
    }
    if (history) {
        HistoryDialog(state.workspace?.messages.orEmpty(), onKeep = { text, from -> actions.keep(Card.Finding(text), from) }) { history = false }
    }
}

/** Evenly around the eye, leaving the space under it for the caption and the cards. */
private fun orbit(docs: List<TableDoc>): List<Pair<TableDoc, Offset>> {
    if (docs.isEmpty()) return emptyList()
    val from = 160.0
    val sweep = 220.0
    return docs.mapIndexed { i, d ->
        val share = if (docs.size == 1) 0.5 else i / (docs.size - 1.0)
        val a = (from + sweep * share) * PI / 180.0
        d to Offset((RING_X * cos(a)).toFloat(), (RING_Y * sin(a)).toFloat())
    }
}

@Composable
private fun Links(targets: List<Offset>, origin: Offset, active: Boolean) {
    if (targets.isEmpty()) return
    val color = MaterialTheme.colorScheme.primary
    val flow = if (active && LocalAnimationsEnabled.current) {
        rememberInfiniteTransition(label = "links").animateFloat(
            0f, -24f, infiniteRepeatable(tween(500, easing = androidx.compose.animation.core.LinearEasing), RepeatMode.Restart), label = "flow",
        )
    } else {
        null
    }
    Canvas(Modifier.fillMaxSize()) {
        targets.forEach { t ->
            val end = origin + Offset(t.x.dp.toPx(), t.y.dp.toPx())
            val dir = end - origin
            val start = origin + dir * 0.46f
            drawLine(
                color.copy(alpha = if (active) 0.9f else 0.3f), start, origin + dir * 0.84f, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f), flow?.value ?: 0f),
            )
        }
    }
}

/** A part of the record. Dragged onto the eye, or tapped, it becomes what you ask about. */
@Composable
private fun DataObject(name: String, lit: Boolean, origin: Offset, at: Offset, onAsk: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    var drag by remember { mutableStateOf(Offset.Zero) }
    var own by remember { mutableStateOf(IntSize.Zero) }
    val ask by rememberUpdatedState(onAsk)
    val shape = RoundedCornerShape(50)
    Text(
        name,
        style = MaterialTheme.typography.labelMedium,
        color = if (lit) cs.onPrimary else cs.onSurface,
        modifier = Modifier
            .offset {
                val x = origin.x + at.x.dp.toPx() + drag.x - own.width / 2f
                val y = origin.y + at.y.dp.toPx() + drag.y - own.height / 2f
                IntOffset(x.roundToInt(), y.roundToInt())
            }
            .onSizeChanged { own = it }
            .clip(shape)
            .background(if (lit) cs.primary else cs.surface.copy(alpha = 0.9f))
            .border(1.dp, if (lit) cs.primary else cs.outline.copy(alpha = 0.6f), shape)
            .pointerInput(at) {
                detectDragGestures(
                    onDragEnd = {
                        val end = Offset(at.x.dp.toPx(), at.y.dp.toPx()) + drag
                        if (hypot(end.x, end.y) < with(density) { EYE.toPx() } * 0.6f) ask()
                        drag = Offset.Zero
                    },
                    onDragCancel = { drag = Offset.Zero },
                ) { change, by -> change.consume(); drag += by }
            }
            .hapticClickable(HapticEvent.Tap, onClick = onAsk)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun CanvasCard(
    c: Placed,
    origin: Offset,
    title: String,
    actions: WorkspaceActions,
    onOpen: () -> Unit,
    onAsk: () -> Unit,
) {
    val density = LocalDensity.current
    var drag by remember(c.x, c.y) { mutableStateOf(Offset.Zero) }
    val ask by rememberUpdatedState(onAsk)
    val open by rememberUpdatedState(onOpen)
    val eye = with(density) { EYE.toPx() }
    val tall = CardSize.height(c.card)
    CardFrame(
        pinned = c.pinned,
        onPin = { actions.pin(c.id) },
        onClose = { actions.discard(c.id) },
        title = title,
        modifier = Modifier
            .offset { IntOffset((origin.x + c.x.dp.toPx() + drag.x).roundToInt(), (origin.y + c.y.dp.toPx() + drag.y).roundToInt()) }
            .size(CardSize.W.dp, tall.dp)
            .graphicsLayer { if (drag != Offset.Zero) { scaleX = 1.03f; scaleY = 1.03f; alpha = 0.92f } }
            .pointerInput(c.id, c.x, c.y) {
                detectDragGestures(
                    onDragEnd = {
                        val middle = Offset((c.x + CardSize.W / 2).dp.toPx(), (c.y + tall / 2).dp.toPx()) + drag
                        if (hypot(middle.x, middle.y) < eye * 0.75f) {
                            drag = Offset.Zero
                            ask()
                        } else {
                            actions.move(c.id, c.x + drag.x.toDp().value, c.y + drag.y.toDp().value)
                        }
                    },
                    onDragCancel = { drag = Offset.Zero },
                ) { change, by -> change.consume(); drag += by }
            }
            .pointerInput(c.id) { detectTapGestures { open() } },
    ) { CardBody(c.card, actions.card, onSaved = { actions.discard(c.id) }) }
}

private fun Placed.subject(title: String): Subject = when (val c = card) {
    is Card.Chart -> Subject(title, "About the chart \"${c.title}\": ")
    is Card.Finding -> Subject(title, "You said earlier: \"${c.text}\" ")
    is Card.Note -> Subject(title, "About your note \"${c.text}\": ")
    is Card.Image -> Subject(title, "About the photo ${c.caption}: ")
    is Card.Dose -> Subject(title, "About the dose card for ${c.carbsG.toInt()} g: ")
    is Card.Draft -> Subject(title, "About the draft entry \"${c.label.ifBlank { c.kind }}\": ")
}

/** Poking it is answered here, without the model: a glare, a twitch, then it shuts. */
@Composable
private fun Eye(state: WorkspaceState, listening: Boolean, look: Offset?, modifier: Modifier) {
    val haptics = rememberPolyphemusHaptics()
    var pokes by remember { mutableIntStateOf(0) }
    LaunchedEffect(pokes) {
        if (pokes == 0) return@LaunchedEffect
        delay(if (pokes >= 4) 4_500L else 1_700L)
        pokes = 0
    }
    val face = if (listening) Face.LISTENING else state.face
    val awake = state.boot == null || state.boot == Boot.AWAKE
    val mood = when {
        pokes >= 4 -> EyeMood.SHUT
        pokes > 0 -> EyeMood.ANNOYED
        else -> moodOf(face)
    }
    val name = faceLabel(if (pokes > 0) Face.ANNOYED else face)
    ExpressiveEye(
        mood = mood,
        description = stringResource(R.string.ws_eye, name),
        modifier = modifier.size(EYE).pointerInput(awake) {
            detectTapGestures {
                if (!awake) return@detectTapGestures
                haptics.perform(if (pokes >= 2) HapticEvent.Reject else HapticEvent.Warn)
                pokes = (pokes + 1).coerceAtMost(4)
            }
        },
        strength = if (mood == EyeMood.ANNOYED) 0.45f + 0.28f * pokes else 1f,
        look = look.takeIf { pokes == 0 },
        built = builtAt(state.boot),
    )
}

/** Its words, and while it works what it is doing. A tap keeps them as a card. */
@Composable
private fun Caption(state: WorkspaceState, modifier: Modifier, onKeep: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val boot = state.boot?.takeIf { it != Boot.AWAKE }
    val text = when {
        state.trouble != null && state.saying.isBlank() -> ""
        boot != null -> stringResource(bootLabel(boot))
        state.tool != null -> toolLabel(state.tool!!)
        state.doseRemoved -> listOf(state.saying, stringResource(R.string.ws_dose_removed)).filter { it.isNotBlank() }.joinToString("\n")
        else -> state.saying
    }
    val speaks = boot == null && state.tool == null
    AnimatedVisibility(text.isNotBlank(), modifier) {
        Text(
            text,
            style = if (speaks) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge,
            color = if (speaks) cs.onBackground else cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .widthIn(max = 420.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(cs.background.copy(alpha = 0.72f))
                .semantics { liveRegion = LiveRegionMode.Polite }
                .hapticClickable(HapticEvent.Tap, enabled = speaks && !state.busy, onClickLabel = stringResource(R.string.ws_keep), onClick = onKeep)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun TroubleBar(t: Trouble, actions: WorkspaceActions) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(12.dp)).background(cs.surface)
            .border(1.dp, cs.error.copy(alpha = 0.6f), RoundedCornerShape(12.dp)).padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(troubleLabel(t)), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        when (t) {
            Trouble.NO_SERVER, Trouble.KEY -> OutlinedButton(onClick = actions.openServers) { Text(stringResource(R.string.ws_servers)) }
            Trouble.OFF, Trouble.OFFLINE -> OutlinedButton(onClick = actions.openPrivacy) { Text(stringResource(R.string.ws_privacy)) }
            else -> OutlinedButton(onClick = actions.retry) { Text(stringResource(R.string.ws_retry)) }
        }
    }
}
