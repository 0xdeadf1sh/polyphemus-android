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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.polyphemus.core.design.HapticEvent
import com.polyphemus.core.design.LocalAnimationsEnabled
import com.polyphemus.core.design.LocalPolyphemusFonts
import com.polyphemus.core.design.LocalPolyphemusSemantics
import com.polyphemus.core.design.PolyphemusEye
import com.polyphemus.core.design.rememberPolyphemusHaptics
import com.polyphemus.core.model.TwinScan
import com.polyphemus.core.model.TwinTrait
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import com.polyphemus.core.design.BirthDateField
import com.polyphemus.core.model.ageOn
import kotlinx.coroutines.launch
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.math.sin

/** In order. [BOOT] and [OUT] play alone; [PITCH] is the one screen that tells; the rest ask. */
internal enum class IntroStep { BOOT, PITCH, SEX, AGE, HEIGHT, WEIGHT, GLUCOSE, SCAN, OUT }

/** Whether the analysis server answers now; [reason] is shown as is while [State.BLOCKED]. */
class IntroLink(val state: State, val reason: String = "") {
    enum class State { CHECKING, OK, BLOCKED }
}

class IntroState(
    val diabetic: Boolean,
    val latest: TwinScan?,
    val overrides: Map<String, Double>,
    val link: IntroLink,
    val birthDate: LocalDate? = null,
)

class IntroActions(
    val setMode: (diabetic: Boolean) -> Unit,
    val setTrait: (key: String, value: Double) -> Unit,
    val setBirthDate: (LocalDate) -> Unit,
    /** Asks the server; it answers through [IntroState.link]. */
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

    SideEffect { stage.probe = if (step == IntroStep.WEIGHT) WAIST_AT else FACE_AT }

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

    fun leave(scan: Boolean) {
        scanAfter = scan
        step = IntroStep.OUT
    }

    fun forward() {
        if (step == IntroStep.SCAN) leave(false) else step = IntroStep.entries[step.ordinal + 1]
    }

    fun back() {
        if (step > IntroStep.PITCH) step = IntroStep.entries[step.ordinal - 1]
    }

    LaunchedEffect(step) {
        stepAt.floatValue = clock.floatValue
        when (step) {
            IntroStep.BOOT -> {
                d.boot(animate) { stage.pulses++ }
                step = IntroStep.PITCH
            }
            IntroStep.OUT -> {
                coroutineScope {
                    launch { d.ui.go(0f, 260, animate) }
                    launch { d.veil.go(1f, 400, animate) }
                    launch { d.layers(REST, 400, animate) }
                    launch { d.cut(HANDOFF, HANDOFF_MS, animate) }
                }
                d.veil.go(0f, 280, animate)
                // The shell's twin takes the renderer over once this view's surface is gone.
                twinOn = false
                repeat(2) { withFrameNanos { } }
                onDone(scanAfter)
            }
            else -> {
                if (step > IntroStep.PITCH) stage.pulses++
                coroutineScope {
                    launch { d.ui.go(1f, 320, animate) }
                    launch { d.scene(sceneOf(step), animate) }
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
        if (step == IntroStep.SCAN) actions.checkLink()
    }

    fun commit() {
        val t = TRAIT_OF[step] ?: return
        val v = value(t).roundToInt().toDouble()
        draft[t.key] = v
        actions.setTrait(t.key, v)
    }

    BackHandler(enabled = step != IntroStep.BOOT && step != IntroStep.OUT) { back() }

    Box(modifier.fillMaxSize().background(bg)) {
        if (twinOn) {
            TwinView(effectiveScan(state.latest, state.overrides, draft), Modifier.fillMaxSize(), stage = stage)
        }
        // Over the view, not an alpha on it: a TextureView's own alpha is not dependable.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - d.veil.value }.background(bg))
        IntroHud(
            HudState(
                step,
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
            val welcome by remember { derivedStateOf { d.logo.value > 0f } }
            Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { step = IntroStep.PITCH }) {
                IntroFrame({ clock.floatValue }, Modifier.fillMaxSize().graphicsLayer { alpha = 1f - d.veil.value })
                if (welcome) {
                    Column(
                        Modifier.align(Alignment.Center).graphicsLayer {
                            alpha = d.logo.value
                            scaleX = 0.82f + 0.18f * d.logo.value
                            scaleY = scaleX
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PolyphemusEye(120.dp)
                        Spacer(Modifier.height(28.dp))
                        DecodeText(
                            stringResource(R.string.twin_intro_welcome),
                            TextStyle(fontFamily = mono, fontSize = 13.sp, letterSpacing = 5.sp),
                            cs.onBackground.copy(alpha = 0.8f),
                        )
                        Spacer(Modifier.height(8.dp))
                        DecodeText(
                            BRAND,
                            TextStyle(fontFamily = mono, fontSize = 26.sp, letterSpacing = 8.sp, fontWeight = FontWeight.Bold),
                            cs.primary,
                        )
                    }
                }
            }
        } else if (step != IntroStep.OUT) {
            // The panel pads the navigation bar itself, so its black runs to the screen's edge.
            Column(Modifier.fillMaxSize().statusBarsPadding().graphicsLayer { alpha = d.ui.value }) {
                // The pitch is not one of the questions the pips count.
                Pips(
                    step.ordinal - IntroStep.SEX.ordinal,
                    IntroStep.OUT.ordinal - IntroStep.SEX.ordinal,
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 24.dp, end = 24.dp, top = 22.dp)
                        .graphicsLayer { alpha = if (step == IntroStep.PITCH) 0f else 1f },
                )
                val since = { if (animate) clock.floatValue - stepAt.floatValue else SETTLED_S }
                if (step == IntroStep.PITCH) {
                    // The eye looks about in all the room the panel leaves.
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                        PolyphemusEye((minOf(maxWidth, maxHeight) * 0.78f).coerceIn(72.dp, 260.dp))
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Panel(step.ordinal, TITLES[step], bg) {
                    when (step) {
                        IntroStep.PITCH -> {
                            Text(
                                stringResource(R.string.twin_intro_pitch),
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                style = MaterialTheme.typography.titleLarge,
                                color = cs.onBackground,
                                textAlign = TextAlign.Center,
                            )
                            FEATURES.forEachIndexed { i, (title, sub) ->
                                Row(
                                    Modifier.graphicsLayer {
                                        // Each row arrives after the one above it.
                                        val k = ((since() - FEATURES_AT_S - i * FEATURE_GAP_S) / 0.4f).coerceIn(0f, 1f)
                                        alpha = k
                                        translationX = (1f - k) * 24.dp.toPx()
                                    },
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    FeatureGlyph(i, { clock.floatValue }, Modifier.size(34.dp))
                                    Column {
                                        Text(stringResource(title), style = MaterialTheme.typography.titleMedium, color = cs.primary)
                                        Text(
                                            stringResource(sub),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = cs.onBackground.copy(alpha = 0.75f),
                                        )
                                    }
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
                        IntroStep.AGE -> {
                            val age = state.birthDate?.let { ageOn(it, LocalDate.now()) }
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    age?.toInt()?.toString() ?: "--",
                                    style = TextStyle(fontFamily = mono, fontSize = 60.sp, fontWeight = FontWeight.Bold),
                                    color = cs.primary,
                                )
                                Text(
                                    stringResource(R.string.twin_unit_years),
                                    Modifier.padding(start = 8.dp, bottom = 12.dp),
                                    style = TextStyle(fontFamily = mono, fontSize = 18.sp),
                                    color = cs.primary.copy(alpha = 0.7f),
                                )
                            }
                            BirthDateField(state.birthDate, { d ->
                                haptics.perform(HapticEvent.Tap)
                                stage.pulses++
                                draft[TwinTrait.AGE.key] = ageOn(d, LocalDate.now()).coerceIn(TwinTrait.AGE.min, TwinTrait.AGE.max)
                                actions.setBirthDate(d)
                            })
                        }
                        IntroStep.HEIGHT, IntroStep.WEIGHT -> {
                            val t = TRAIT_OF.getValue(step)
                            val v = value(t).toFloat()
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    v.roundToInt().toString(),
                                    style = TextStyle(fontFamily = mono, fontSize = 60.sp, fontWeight = FontWeight.Bold),
                                    color = cs.primary,
                                )
                                Text(
                                    t.unit,
                                    Modifier.padding(start = 8.dp, bottom = 12.dp),
                                    style = TextStyle(fontFamily = mono, fontSize = 18.sp),
                                    color = cs.primary.copy(alpha = 0.7f),
                                )
                            }
                            Dial(v, t.min.toFloat(), t.max.toFloat(), { draft[t.key] = it.toDouble() })
                        }
                        IntroStep.GLUCOSE -> Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            listOf(true, false).forEach { diabetic ->
                                Choice(
                                    stringResource(if (diabetic) R.string.twin_intro_yes else R.string.twin_intro_no),
                                    stringResource(if (diabetic) R.string.twin_intro_glucose_yes else R.string.twin_intro_glucose_no),
                                    state.diabetic == diabetic,
                                    Modifier.weight(1f),
                                ) {
                                    haptics.perform(HapticEvent.Tap)
                                    stage.pulses++
                                    actions.setMode(diabetic)
                                }
                            }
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
                        if (step > IntroStep.PITCH) {
                            PanelButton(stringResource(R.string.twin_intro_back), false, Modifier.weight(1f)) {
                                haptics.perform(HapticEvent.Tap)
                                back()
                            }
                        }
                        val last = step == IntroStep.SCAN
                        PanelButton(
                            stringResource(if (last) R.string.twin_intro_done else R.string.twin_intro_next),
                            // On the last step the scan, when offered, is the main action.
                            !(last && linked),
                            Modifier.weight(2f),
                        ) {
                            haptics.perform(HapticEvent.Tap)
                            commit()
                            forward()
                        }
                    }
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { leave(false) }
                            .padding(horizontal = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.twin_intro_skip),
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onBackground.copy(alpha = 0.6f),
                        )
                    }
                }
            }
        }
    }
}

/** A step's title and controls, rising in over a scrim that fades the twin out behind them. */
@Composable
private fun Panel(key: Int, title: Int?, bg: Color, content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    val animate = LocalAnimationsEnabled.current
    val enter = remember { Animatable(0f) }
    LaunchedEffect(key) {
        enter.snapTo(0f)
        enter.go(1f, 420, animate)
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(0f to Color.Transparent, 0.14f to bg.copy(alpha = 0.94f), 0.3f to bg, 1f to bg))
            .navigationBarsPadding()
            .padding(start = 24.dp, end = 24.dp, top = 40.dp, bottom = 4.dp)
            .graphicsLayer {
                alpha = enter.value
                translationY = (1f - enter.value) * 28.dp.toPx()
            }
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (title != null) {
            DecodeText(stringResource(title), MaterialTheme.typography.headlineSmall, MaterialTheme.colorScheme.primary)
        }
        content()
    }
}

@Composable
private fun Choice(title: String, sub: String?, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val on by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "choice")
    val shape = RoundedCornerShape(4.dp)
    Column(
        modifier
            .heightIn(min = 76.dp)
            .clip(shape)
            .background(cs.secondary.copy(alpha = 0.18f * on))
            .border((1f + on).dp, lerpColor(cs.primary.copy(alpha = 0.5f), cs.secondary, on), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = lerpColor(cs.primary, cs.secondary, on), maxLines = 1)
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

/** One segment per question: done, current, ahead. */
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

/** [twin]: how much of the body shows through, 0..1. */
private class Scene(val shot: Shot, val layers: Layers = REST, val twin: Float = 1f)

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
    }

    /** Also finishes whatever the boot left undone, so a skipped boot lands whole. */
    suspend fun scene(s: Scene, animate: Boolean) = coroutineScope {
        launch { build.go(1f, 350, animate) }
        launch { veil.go(s.twin, SCENE_MS, animate) }
        launch { logo.go(0f, 200, animate) }
        launch { cut(s.shot, CUT_MS, animate) }
        launch { layers(s.layers, LAYER_FADE_MS, animate) }
    }

    /** The eye and its welcome, then the body forming as the camera swings in. */
    suspend fun boot(animate: Boolean, onFormed: () -> Unit) {
        if (!animate) return
        focus.snapTo(WIDE.focus)
        zoom.snapTo(WIDE.zoom)
        yaw.snapTo(WIDE.yaw)
        pitch.snapTo(WIDE.pitch)
        delay(LOGO_WAIT_MS)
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
        delay(FORMED_HOLD_MS)
    }
}

private suspend fun Animatable<Float, AnimationVector1D>.go(to: Float, ms: Int, animate: Boolean) {
    if (animate) animateTo(to, tween(ms, easing = FastOutSlowInEasing)) else snapTo(to)
}

private fun sceneOf(step: IntroStep): Scene = when (step) {
    IntroStep.PITCH -> Scene(Shot(0.5f, 1.7f, 0.5f, 0.1f), twin = 0.14f)
    IntroStep.SEX -> Scene(Shot(FULL.focus, FULL.zoom, 0.3f, FULL.pitch))
    IntroStep.AGE -> Scene(Shot(0.835f, 0.42f, 0.35f, 0.05f))
    IntroStep.HEIGHT -> Scene(Shot(FULL.focus, FULL.zoom, -0.15f, FULL.pitch))
    IntroStep.WEIGHT -> Scene(Shot(0.4f, 0.8f, -0.5f, 0.1f))
    IntroStep.GLUCOSE -> Scene(Shot(FULL.focus, FULL.zoom, 0.35f, FULL.pitch))
    IntroStep.SCAN -> FACE
    else -> Scene(FULL)
}

private const val BRAND = "POLYPHEMUS"
private const val LOGO_WAIT_MS = 350L
private const val LOGO_HOLD_MS = 1700L

/** When the first feature row arrives on the pitch, and the gap to each next one, in s. */
private const val FEATURES_AT_S = 1.5f
private const val FEATURE_GAP_S = 0.3f
private const val FORM_MS = 2600
private const val FORMED_HOLD_MS = 400L
private const val CUT_MS = 950
private const val SCENE_MS = 500
private const val LAYER_FADE_MS = 700
private const val HANDOFF_MS = 650
private const val SWAY_RAD = 0.06f
private const val WAIST_AT = 0.57f

/** Stands in for the time since a step began when nothing animates: every reveal is done. */
private const val SETTLED_S = 10f

/** Whole body, lifted clear of the panel that covers the screen's lower third. */
private val FULL = Shot(0.23f, 1.44f, 0f, 0.12f)
private val WIDE = Shot(0.3f, 2.2f, -1.2f, 0.42f)

/** Close to where the panel's own camera rests, so the renderer has little left to ease. */
private val HANDOFF = Shot(0.5f, 1f, 0f, 0.12f)
private val REST = Layers(1f, 1f, 0f, 0f)

/** The chest dimmed, so nothing under a face shot outshines the face. */
private val FACE = Scene(Shot(0.82f, 0.5f, 0f, 0.05f), Layers(0.25f, 0.4f, 0f, 0f))

/** Title and one line under it, in the order of the FEATURE_ indices. */
private val FEATURES = listOf(
    R.string.twin_intro_analysis to R.string.twin_intro_analysis_sub,
    R.string.twin_intro_scan to R.string.twin_intro_scan_sub,
    R.string.twin_intro_twin to R.string.twin_intro_twin_sub,
    R.string.twin_intro_forecast to R.string.twin_intro_forecast_sub,
)

private val TITLES = mapOf(
    IntroStep.SEX to R.string.twin_intro_sex,
    IntroStep.AGE to R.string.twin_trend_age,
    IntroStep.HEIGHT to R.string.twin_trend_height,
    IntroStep.WEIGHT to R.string.twin_trend_weight,
    IntroStep.GLUCOSE to R.string.twin_intro_glucose,
    IntroStep.SCAN to R.string.twin_intro_scan,
)

private val TRAIT_OF = mapOf(
    IntroStep.HEIGHT to TwinTrait.HEIGHT,
    IntroStep.WEIGHT to TwinTrait.WEIGHT,
)

/** What an untouched dial reads: the shape the neutral body already has. */
private val DEFAULTS = mapOf(
    TwinTrait.AGE to TwinMorphs.REF_AGE,
    TwinTrait.HEIGHT to TwinMorphs.REF_CM,
    TwinTrait.WEIGHT to TwinMorphs.REF_KG,
)
