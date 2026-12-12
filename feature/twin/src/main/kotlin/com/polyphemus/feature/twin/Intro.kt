package com.polyphemus.feature.twin

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.LocalAnimationsEnabled
import com.polyphemus.core.design.LocalPolyphemusFonts
import com.polyphemus.core.design.LocalPolyphemusSemantics
import com.polyphemus.core.design.PolyphemusEye
import com.polyphemus.core.design.ServerUrlField
import com.polyphemus.core.design.rememberPolyphemusHaptics
import com.polyphemus.core.model.TwinScan
import com.polyphemus.core.model.TwinTrait
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import kotlin.math.sin

/** In order; [BOOT] and [OUT] play by themselves, the rest wait for the user. */
internal enum class IntroStep { BOOT, MODE, SEX, AGE, HEIGHT, WEIGHT, SYSTEMS, PRIVACY, SCAN, OUT }

/** Whether the analysis server answers now; [reason] is shown as is while [State.BLOCKED]. */
class IntroLink(val state: State, val reason: String = "") {
    enum class State { CHECKING, OK, BLOCKED }
}

class IntroState(
    val diabetic: Boolean,
    val latest: TwinScan?,
    val overrides: Map<String, Double>,
    val analyze: Boolean,
    val offline: Boolean,
    val serverUrl: String?,
    val cleartext: Boolean,
    /** A code is redeemed on this server, so its address is not offered for change. */
    val serverLocked: Boolean,
    val link: IntroLink,
)

class IntroActions(
    val setMode: (diabetic: Boolean) -> Unit,
    val setTrait: (key: String, value: Double) -> Unit,
    val setAnalyze: (Boolean) -> Unit,
    val setOffline: (Boolean) -> Unit,
    val saveServer: (url: String, allowCleartext: Boolean) -> Unit,
    /** Asks the server again; it answers through [IntroState.link]. */
    val checkLink: () -> Unit,
)

/** The first-run sequence on the live twin; [onDone] gets true when a face scan should follow. */
@Composable
fun TwinIntro(state: IntroState, actions: IntroActions, onDone: (scan: Boolean) -> Unit, modifier: Modifier = Modifier) {
    val animate = LocalAnimationsEnabled.current
    val haptics = rememberPolyphemusHaptics()
    val cs = MaterialTheme.colorScheme
    val bg = LocalPolyphemusSemantics.current.background
    val mono = LocalPolyphemusFonts.current.mono
    var step by rememberSaveable { mutableStateOf(IntroStep.BOOT) }
    var layer by rememberSaveable { mutableIntStateOf(0) }
    var touring by rememberSaveable { mutableStateOf(true) }
    var scanAfter by remember { mutableStateOf(false) }
    var twinOn by remember { mutableStateOf(true) }
    val stage = remember { TwinStage() }
    val d = remember { Director() }
    val clock = remember { mutableFloatStateOf(0f) }
    val stepAt = remember { mutableFloatStateOf(0f) }
    val draft = remember { mutableStateMapOf<String, Double>() }
    val known = state.latest?.outputs.orEmpty() + state.overrides
    fun value(t: TwinTrait): Double = draft[t.key] ?: known[t.key] ?: DEFAULTS.getValue(t)
    val linked = state.link.state == IntroLink.State.OK

    SideEffect { stage.probe = probeOf(step, layer) }

    LaunchedEffect(animate) {
        val start = withFrameNanos { it }
        val from = clock.floatValue
        while (true) {
            withFrameNanos {
                val t = from + (it - start) / 1e9f
                if (animate) clock.floatValue = t
                d.direct(stage, if (animate) t else 0f)
            }
        }
    }

    LaunchedEffect(step, layer) {
        stepAt.floatValue = clock.floatValue
        when (step) {
            IntroStep.BOOT -> {
                d.boot(animate) { stage.pulses++ }
                step = IntroStep.MODE
            }
            IntroStep.OUT -> {
                coroutineScope {
                    launch { d.ui.go(0f, 260, animate) }
                    launch { d.layers(REST, 400, animate) }
                }
                // The shell's twin takes the renderer over once this view's surface is gone.
                twinOn = false
                repeat(2) { withFrameNanos { } }
                onDone(scanAfter)
            }
            else -> {
                stage.pulses++
                coroutineScope {
                    launch { d.ui.go(1f, 320, animate) }
                    launch { d.scene(sceneOf(step, layer), animate) }
                }
                if (step == IntroStep.SYSTEMS && touring) {
                    delay(LAYER_MS)
                    layer = (layer + 1) % LAYERS.size
                }
            }
        }
    }

    LaunchedEffect(step, linked, animate) {
        if (!animate) {
            d.sweep.snapTo(-1f)
            return@LaunchedEffect
        }
        when {
            step == IntroStep.HEIGHT -> {
                d.sweep.snapTo(0f)
                d.sweep.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
            }
            step == IntroStep.SCAN && linked -> while (true) {
                d.sweep.snapTo(0.86f)
                d.sweep.animateTo(0.995f, tween(1300, easing = LinearEasing))
                d.sweep.animateTo(0.86f, tween(1300, easing = LinearEasing))
            }
            else -> d.sweep.snapTo(-1f)
        }
    }

    LaunchedEffect(step) {
        if (step == IntroStep.PRIVACY || step == IntroStep.SCAN) actions.checkLink()
    }

    fun leave(scan: Boolean) {
        scanAfter = scan
        step = IntroStep.OUT
    }

    fun commit() {
        val t = TRAIT_OF[step] ?: return
        val v = value(t).roundToInt().toDouble()
        draft[t.key] = v
        actions.setTrait(t.key, v)
    }

    fun advance() {
        haptics.perform(HapticEvent.Tap)
        commit()
        if (step == IntroStep.SCAN) leave(false) else step = IntroStep.entries[step.ordinal + 1]
    }

    BackHandler(enabled = step != IntroStep.BOOT && step != IntroStep.OUT) {
        if (step > IntroStep.MODE) step = IntroStep.entries[step.ordinal - 1]
    }

    Box(modifier.fillMaxSize().background(bg)) {
        if (twinOn) {
            TwinView(effectiveScan(state.latest, state.overrides, draft), Modifier.fillMaxSize(), stage = stage)
        }
        // Over the view, not an alpha on it: a TextureView's own alpha is not dependable.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - d.veil.value }.background(bg))
        IntroHud(
            HudState(
                step,
                layer,
                stringResource(LAYERS[layer]),
                value(TwinTrait.HEIGHT).toFloat(),
                value(TwinTrait.WEIGHT).toFloat(),
                state.link.state == IntroLink.State.BLOCKED,
            ),
            stage,
            now = { clock.floatValue },
            since = { if (animate) clock.floatValue - stepAt.floatValue else SETTLED_S },
            Modifier.fillMaxSize().graphicsLayer { alpha = d.ui.value },
        )
        if (step == IntroStep.BOOT) {
            Box(
                Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { step = IntroStep.MODE },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier.graphicsLayer {
                        alpha = d.logo.value
                        scaleX = 0.82f + 0.18f * d.logo.value
                        scaleY = scaleX
                    },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PolyphemusEye(120.dp)
                    Spacer(Modifier.height(24.dp))
                    DecodeText(BRAND, TextStyle(fontFamily = mono, fontSize = 22.sp, letterSpacing = 7.sp), cs.primary)
                }
            }
        } else if (step != IntroStep.OUT) {
            Column(Modifier.fillMaxSize().systemBarsPadding().graphicsLayer { alpha = d.ui.value }) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Pips(step.ordinal - 1, IntroStep.OUT.ordinal - 1, Modifier.weight(1f))
                    TextButton(onClick = { leave(false) }) { Text(stringResource(R.string.twin_intro_skip)) }
                }
                Spacer(Modifier.weight(1f))
                Panel(step, bg) {
                    when (step) {
                        IntroStep.MODE -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            listOf(false, true).forEach { diabetic ->
                                Choice(
                                    stringResource(if (diabetic) R.string.twin_intro_mode_diabetic else R.string.twin_intro_mode_general),
                                    stringResource(if (diabetic) R.string.twin_intro_mode_diabetic_sub else R.string.twin_intro_mode_general_sub),
                                    state.diabetic == diabetic,
                                    Modifier.weight(1f),
                                ) {
                                    haptics.perform(HapticEvent.Tap)
                                    stage.pulses++
                                    actions.setMode(diabetic)
                                }
                            }
                        }
                        IntroStep.SEX -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val p = draft[TwinTrait.SEX.key] ?: known[TwinTrait.SEX.key]
                            listOf(0.0, 1.0).forEach { male ->
                                Choice(
                                    stringResource(if (male > 0.5) R.string.twin_intro_sex_male else R.string.twin_intro_sex_female),
                                    null,
                                    p != null && p != 0.5 && (p > 0.5) == (male > 0.5),
                                    Modifier.weight(1f),
                                ) {
                                    haptics.perform(HapticEvent.Tap)
                                    stage.pulses++
                                    draft[TwinTrait.SEX.key] = male
                                    actions.setTrait(TwinTrait.SEX.key, male)
                                }
                            }
                        }
                        IntroStep.AGE, IntroStep.HEIGHT, IntroStep.WEIGHT -> {
                            val t = TRAIT_OF.getValue(step)
                            val v = value(t).toFloat()
                            val unit = if (t == TwinTrait.AGE) stringResource(R.string.twin_unit_years) else t.unit
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    v.roundToInt().toString(),
                                    style = TextStyle(fontFamily = mono, fontSize = 60.sp, fontWeight = FontWeight.Bold),
                                    color = cs.primary,
                                )
                                Text(
                                    unit,
                                    Modifier.padding(start = 8.dp, bottom = 12.dp),
                                    style = TextStyle(fontFamily = mono, fontSize = 18.sp),
                                    color = cs.primary.copy(alpha = 0.7f),
                                )
                            }
                            Dial(v, t.min.toFloat(), t.max.toFloat(), { draft[t.key] = it.toDouble() })
                        }
                        IntroStep.SYSTEMS -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            LAYERS.forEachIndexed { i, label ->
                                Choice(stringResource(label), null, layer == i, Modifier.weight(1f), compact = true) {
                                    haptics.perform(HapticEvent.Tap)
                                    touring = false
                                    layer = i
                                }
                            }
                        }
                        IntroStep.PRIVACY -> {
                            val phase by remember {
                                derivedStateOf { if (animate) cipherPhase(clock.floatValue - stepAt.floatValue) else 0 }
                            }
                            // Its room is kept while empty, so the switches below never shift.
                            Box(Modifier.height(22.dp)) {
                                if (phase >= 0) {
                                    DecodeText(stringResource(CAPTIONS[phase]), MaterialTheme.typography.titleSmall, cs.secondary)
                                }
                            }
                            SwitchRow(stringResource(R.string.twin_intro_analyze), state.analyze, actions.setAnalyze)
                            if (state.analyze && !state.serverLocked) {
                                ServerUrlField(
                                    url = state.serverUrl,
                                    cleartext = state.cleartext,
                                    label = stringResource(R.string.twin_intro_server),
                                    enabled = true,
                                    locked = false,
                                    lockedText = "",
                                    onSave = actions.saveServer,
                                )
                            }
                            SwitchRow(stringResource(R.string.twin_intro_offline), state.offline, actions.setOffline)
                            LinkRow(state.link) { clock.floatValue }
                        }
                        IntroStep.SCAN -> {
                            LinkRow(state.link) { clock.floatValue }
                            when (state.link.state) {
                                IntroLink.State.OK -> PanelButton(stringResource(R.string.twin_intro_scan_go), true, Modifier.fillMaxWidth()) {
                                    haptics.perform(HapticEvent.Tap)
                                    leave(true)
                                }
                                IntroLink.State.BLOCKED -> PanelButton(stringResource(R.string.twin_intro_retry), false, Modifier.fillMaxWidth()) {
                                    haptics.perform(HapticEvent.Tap)
                                    actions.checkLink()
                                }
                                IntroLink.State.CHECKING -> Unit
                            }
                        }
                        else -> Unit
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (step > IntroStep.MODE) {
                            PanelButton(stringResource(R.string.twin_intro_back), false, Modifier.weight(1f)) {
                                haptics.perform(HapticEvent.Tap)
                                step = IntroStep.entries[step.ordinal - 1]
                            }
                        }
                        val last = step == IntroStep.SCAN
                        PanelButton(
                            stringResource(if (last) R.string.twin_intro_done else R.string.twin_intro_next),
                            // On the last step the scan, when offered, is the main action.
                            !(last && linked),
                            Modifier.weight(2f),
                        ) { advance() }
                    }
                }
            }
        }
    }
}

/** The step's title and controls, rising in over a scrim that fades the twin out behind them. */
@Composable
private fun Panel(step: IntroStep, bg: Color, content: @Composable () -> Unit) {
    val animate = LocalAnimationsEnabled.current
    val enter = remember { Animatable(0f) }
    LaunchedEffect(step) {
        enter.snapTo(0f)
        enter.go(1f, 420, animate)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .imePadding()
            .background(Brush.verticalGradient(0f to Color.Transparent, 0.14f to bg.copy(alpha = 0.94f), 0.3f to bg, 1f to bg))
            .padding(start = 24.dp, end = 24.dp, top = 40.dp, bottom = 16.dp)
            .graphicsLayer {
                alpha = enter.value
                translationY = (1f - enter.value) * 28.dp.toPx()
            }
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DecodeText(
            stringResource(TITLES.getValue(step)),
            MaterialTheme.typography.headlineSmall,
            MaterialTheme.colorScheme.primary,
        )
        content()
    }
}

@Composable
private fun Choice(
    title: String,
    sub: String?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val on by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "choice")
    val shape = RoundedCornerShape(4.dp)
    Column(
        modifier
            .heightIn(min = if (compact) 52.dp else 76.dp)
            .clip(shape)
            .background(cs.secondary.copy(alpha = 0.18f * on))
            .border((1f + on).dp, lerpColor(cs.primary.copy(alpha = 0.5f), cs.secondary, on), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = if (compact) 4.dp else 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = if (compact) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Text(
            title,
            style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
            color = lerpColor(cs.primary, cs.secondary, on),
            maxLines = 1,
        )
        if (sub != null) Text(sub, style = MaterialTheme.typography.bodySmall, color = cs.onBackground.copy(alpha = 0.7f))
    }
}

@Composable
private fun PanelButton(label: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier
            .height(52.dp)
            .clip(shape)
            .background(if (primary) cs.primary.copy(alpha = 0.2f) else Color.Transparent)
            .border(if (primary) 2.dp else 1.dp, cs.primary.copy(alpha = if (primary) 1f else 0.5f), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = cs.primary, maxLines = 1)
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val haptics = rememberPolyphemusHaptics()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
        Switch(checked, {
            haptics.perform(if (it) HapticEvent.ToggleOn else HapticEvent.ToggleOff)
            onChange(it)
        })
    }
}

/** A lamp and one line: steady when the server answers, breathing while asked, red when not. */
@Composable
private fun LinkRow(link: IntroLink, now: () -> Float) {
    val cs = MaterialTheme.colorScheme
    val color = when (link.state) {
        IntroLink.State.OK -> cs.primary
        IntroLink.State.CHECKING -> cs.onBackground
        IntroLink.State.BLOCKED -> cs.error
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Canvas(Modifier.size(14.dp)) {
            val breath = if (link.state == IntroLink.State.CHECKING) 0.35f + 0.65f * (0.5f + 0.5f * sin(now() * 5f)) else 1f
            drawCircle(color.copy(alpha = 0.25f * breath), size.minDimension / 2f)
            drawCircle(color.copy(alpha = breath), size.minDimension / 4f)
        }
        Text(
            when (link.state) {
                IntroLink.State.OK -> stringResource(R.string.twin_intro_link_ok)
                IntroLink.State.CHECKING -> stringResource(R.string.twin_intro_link_checking)
                IntroLink.State.BLOCKED -> link.reason
            },
            style = MaterialTheme.typography.bodyMedium,
            color = color,
        )
    }
}

/** One segment per step: done, current, ahead. */
@Composable
private fun Pips(current: Int, count: Int, modifier: Modifier = Modifier) {
    val cs = MaterialTheme.colorScheme
    Canvas(modifier.height(4.dp)) {
        val gap = 4.dp.toPx()
        val w = (size.width - gap * (count - 1)) / count
        for (i in 0 until count) {
            val c = when {
                i < current -> cs.primary
                i == current -> cs.secondary
                else -> cs.primary.copy(alpha = 0.2f)
            }
            drawRect(c, Offset(i * (w + gap), 0f), Size(w, size.height))
        }
    }
}

private fun lerpColor(a: Color, b: Color, k: Float) = androidx.compose.ui.graphics.lerp(a, b, k)

/** Camera: the height looked at as a share of stature, zoom, yaw and pitch. */
private class Shot(val focus: Float, val zoom: Float, val yaw: Float, val pitch: Float)

/** Gains on the heart and vessels, and how far the nerves and the brain show. */
private class Layers(val heart: Float, val vessels: Float, val nerves: Float, val brain: Float)

private class Scene(val shot: Shot, val layers: Layers = REST)

/** Every animated quantity of the intro; [direct] copies them to the renderer once per frame. */
private class Director {
    val build = Animatable(0f)
    val veil = Animatable(0f)
    val logo = Animatable(0f)
    val ui = Animatable(0f)
    val focus = Animatable(FULL.focus)
    val zoom = Animatable(FULL.zoom)
    val yaw = Animatable(FULL.yaw)
    val pitch = Animatable(FULL.pitch)
    val heart = Animatable(0f)
    val vessels = Animatable(0f)
    val nerves = Animatable(0f)
    val brain = Animatable(0f)
    val sweep = Animatable(-1f)

    fun direct(stage: TwinStage, t: Float) {
        stage.build = build.value
        stage.focus = focus.value
        stage.zoom = zoom.value
        // A slow sway, so a held shot is never a still.
        stage.yaw = yaw.value + sin(t * 0.4f) * SWAY_RAD
        stage.pitch = pitch.value
        stage.heart = heart.value
        stage.vessels = vessels.value
        stage.nerves = nerves.value
        stage.brain = brain.value
        stage.sweep = sweep.value
    }

    suspend fun cut(s: Shot, ms: Int, animate: Boolean) = coroutineScope {
        launch { focus.go(s.focus, ms, animate) }
        launch { zoom.go(s.zoom, ms, animate) }
        launch { yaw.go(s.yaw, ms, animate) }
        launch { pitch.go(s.pitch, ms, animate) }
    }

    suspend fun layers(l: Layers, ms: Int, animate: Boolean) = coroutineScope {
        launch { heart.go(l.heart, ms, animate) }
        launch { vessels.go(l.vessels, ms, animate) }
        launch { nerves.go(l.nerves, ms, animate) }
        launch { brain.go(l.brain, ms, animate) }
    }

    /** Also finishes whatever the boot left undone, so a skipped boot lands whole. */
    suspend fun scene(s: Scene, animate: Boolean) = coroutineScope {
        launch { build.go(1f, 350, animate) }
        launch { veil.go(1f, 350, animate) }
        launch { logo.go(0f, 200, animate) }
        launch { cut(s.shot, CUT_MS, animate) }
        launch { layers(s.layers, LAYER_FADE_MS, animate) }
    }

    /** The eye, then the body forming from the floor up as the camera swings in. */
    suspend fun boot(animate: Boolean, onFormed: () -> Unit) {
        if (!animate) return
        focus.snapTo(WIDE.focus)
        zoom.snapTo(WIDE.zoom)
        yaw.snapTo(WIDE.yaw)
        pitch.snapTo(WIDE.pitch)
        logo.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
        delay(LOGO_HOLD_MS)
        coroutineScope {
            launch { logo.animateTo(0f, tween(500)) }
            launch { veil.animateTo(1f, tween(700)) }
            launch { cut(FULL, FORM_MS + 500, true) }
            launch {
                build.animateTo(1f, tween(FORM_MS, easing = LinearEasing))
                onFormed()
                layers(REST, 800, true)
            }
        }
    }
}

private suspend fun Animatable<Float, AnimationVector1D>.go(to: Float, ms: Int, animate: Boolean) {
    if (animate) animateTo(to, tween(ms, easing = FastOutSlowInEasing)) else snapTo(to)
}

private fun sceneOf(step: IntroStep, layer: Int): Scene = when (step) {
    IntroStep.SEX -> Scene(Shot(FULL.focus, FULL.zoom, 0.3f, FULL.pitch))
    IntroStep.AGE -> Scene(Shot(0.835f, 0.42f, 0.35f, 0.05f))
    IntroStep.HEIGHT -> Scene(Shot(FULL.focus, FULL.zoom, -0.15f, FULL.pitch))
    IntroStep.WEIGHT -> Scene(Shot(0.4f, 0.8f, -0.5f, 0.1f))
    IntroStep.SYSTEMS -> LAYER_SCENES[layer]
    IntroStep.PRIVACY -> Scene(Shot(0.7f, 0.66f, 0f, 0.05f), FACE_LAYERS)
    IntroStep.SCAN -> Scene(Shot(0.82f, 0.5f, 0f, 0.05f), FACE_LAYERS)
    else -> Scene(FULL)
}

/** The height the overlay's anchor sits at, as a share of stature. */
private fun probeOf(step: IntroStep, layer: Int): Float = when (step) {
    IntroStep.WEIGHT -> 0.57f
    IntroStep.SYSTEMS -> LAYER_AT[layer]
    else -> FACE_AT
}

private const val BRAND = "POLYPHEMUS"
private const val LOGO_HOLD_MS = 1000L
private const val FORM_MS = 2800
private const val CUT_MS = 950
private const val LAYER_FADE_MS = 700
private const val LAYER_MS = 3200L
private const val SWAY_RAD = 0.06f

/** Stands in for the time since a step began when nothing animates: every reveal is done. */
private const val SETTLED_S = 10f

/** Whole body, lifted clear of the panel that covers the screen's lower third. */
private val FULL = Shot(0.23f, 1.44f, 0f, 0.12f)
private val WIDE = Shot(0.3f, 2.2f, -1.2f, 0.42f)
private val REST = Layers(1f, 1f, 0f, 0f)

/** The chest dimmed, so nothing under a face shot outshines the face. */
private val FACE_LAYERS = Layers(0.25f, 0.4f, 0f, 0f)

private val LAYERS = listOf(
    R.string.twin_intro_layer_heart,
    R.string.twin_intro_layer_vessels,
    R.string.twin_intro_layer_nerves,
    R.string.twin_intro_layer_brain,
)

private val LAYER_SCENES = listOf(
    Scene(Shot(0.58f, 0.6f, 0.3f, 0.08f), Layers(1.7f, 0.35f, 0f, 0f)),
    Scene(Shot(FULL.focus, FULL.zoom, -0.35f, FULL.pitch), Layers(1f, 2f, 0f, 0f)),
    Scene(Shot(FULL.focus, FULL.zoom, 0.5f, FULL.pitch), Layers(0.5f, 0.2f, 1f, 0f)),
    Scene(Shot(0.855f, 0.34f, 0.6f, 0.04f), Layers(0f, 0.3f, 1f, 1f)),
)

private val TITLES = mapOf(
    IntroStep.MODE to R.string.twin_intro_mode,
    IntroStep.SEX to R.string.twin_intro_sex,
    IntroStep.AGE to R.string.twin_trend_age,
    IntroStep.HEIGHT to R.string.twin_trend_height,
    IntroStep.WEIGHT to R.string.twin_trend_weight,
    IntroStep.SYSTEMS to R.string.twin_intro_layers,
    IntroStep.PRIVACY to R.string.twin_intro_privacy,
    IntroStep.SCAN to R.string.twin_intro_scan,
)

private val CAPTIONS = listOf(
    R.string.twin_intro_cipher_phone,
    R.string.twin_intro_cipher_server,
    R.string.twin_intro_cipher_back,
)

private val TRAIT_OF = mapOf(
    IntroStep.AGE to TwinTrait.AGE,
    IntroStep.HEIGHT to TwinTrait.HEIGHT,
    IntroStep.WEIGHT to TwinTrait.WEIGHT,
)

/** What an untouched dial reads: the shape the neutral body already has. */
private val DEFAULTS = mapOf(
    TwinTrait.AGE to TwinMorphs.REF_AGE,
    TwinTrait.HEIGHT to TwinMorphs.REF_CM,
    TwinTrait.WEIGHT to TwinMorphs.REF_KG,
)
