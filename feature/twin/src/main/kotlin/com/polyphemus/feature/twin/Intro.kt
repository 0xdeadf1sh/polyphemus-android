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
import androidx.compose.foundation.layout.systemBarsPadding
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
import androidx.compose.ui.draw.drawBehind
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
import com.polyphemus.core.model.TwinVital
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** In order. [BOOT] and [OUT] play alone; [PITCH] and [FEATURES] run in beats; the rest ask. */
internal enum class IntroStep { BOOT, PITCH, FEATURES, SEX, AGE, HEIGHT, WEIGHT, GLUCOSE, SCAN, OUT }

/** Whether the analysis server answers now; [reason] is shown as is while [State.BLOCKED]. */
class IntroLink(val state: State, val reason: String = "") {
    enum class State { CHECKING, OK, BLOCKED }
}

class IntroState(
    val diabetic: Boolean,
    val latest: TwinScan?,
    val overrides: Map<String, Double>,
    val link: IntroLink,
)

class IntroActions(
    val setMode: (diabetic: Boolean) -> Unit,
    val setTrait: (key: String, value: Double) -> Unit,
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
    var beat by rememberSaveable { mutableIntStateOf(0) }
    // Beats play on by themselves until the user steps back through them.
    var auto by rememberSaveable { mutableStateOf(true) }
    var scanAfter by remember { mutableStateOf(false) }
    var twinOn by remember { mutableStateOf(true) }
    val stage = remember { TwinStage() }
    val d = remember { Director() }
    val clock = remember { mutableFloatStateOf(0f) }
    val stepAt = remember { mutableFloatStateOf(0f) }
    val draft = remember { mutableStateMapOf<String, Double>() }
    // Shapes the twin shows off with; never stored.
    val demo = remember { mutableStateMapOf<String, Double>() }
    val known = state.latest?.outputs.orEmpty() + state.overrides
    fun value(t: TwinTrait): Double = draft[t.key] ?: known[t.key] ?: DEFAULTS.getValue(t)
    val linked = state.link.state == IntroLink.State.OK
    val faceBeat = step == IntroStep.FEATURES && beat == FEATURE_SCAN
    val twinBeat = step == IntroStep.FEATURES && beat == FEATURE_TWIN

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
        when {
            beat < beatsOf(step) - 1 -> beat++
            step == IntroStep.SCAN -> leave(false)
            else -> {
                step = IntroStep.entries[step.ordinal + 1]
                beat = 0
            }
        }
    }

    fun back() {
        auto = false
        if (beat > 0) {
            beat--
        } else if (step > IntroStep.PITCH) {
            step = IntroStep.entries[step.ordinal - 1]
            beat = beatsOf(step) - 1
        }
    }

    LaunchedEffect(step, beat) {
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
                    launch { d.scene(sceneOf(step, beat), animate) }
                }
                val hold = holdOf(step, beat)
                if (auto && animate && hold > 0) {
                    delay((hold - CUT_MS).toLong())
                    forward()
                }
            }
        }
    }

    LaunchedEffect(step, faceBeat, linked, animate) {
        if (!animate) {
            d.sweep.snapTo(-1f)
            return@LaunchedEffect
        }
        when {
            step == IntroStep.HEIGHT -> {
                d.sweep.snapTo(0f)
                d.sweep.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
            }
            faceBeat || (step == IntroStep.SCAN && linked) -> while (true) {
                d.sweep.snapTo(0.86f)
                d.sweep.animateTo(0.995f, tween(1300, easing = LinearEasing))
                d.sweep.animateTo(0.86f, tween(1300, easing = LinearEasing))
            }
            else -> d.sweep.snapTo(-1f)
        }
    }

    LaunchedEffect(twinBeat, animate) {
        if (!twinBeat || !animate) return@LaunchedEffect
        try {
            coroutineScope {
                launch {
                    // The cut into this beat owns the yaw until it lands.
                    delay(CUT_MS + 50L)
                    while (true) d.yaw.animateTo(d.yaw.value + TURN, tween(TURN_MS, easing = LinearEasing))
                }
                var i = 0
                while (true) {
                    delay(if (i == 0) 500L else SHAPE_MS)
                    demo.putAll(SHAPES[i % SHAPES.size])
                    i++
                }
            }
        } finally {
            demo.clear()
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

    val findings = listOf(
        stringResource(R.string.twin_trend_age),
        TwinVital.HEART_RATE.label,
        stringResource(R.string.twin_trend_body_fat),
    )

    Box(modifier.fillMaxSize().background(bg)) {
        if (twinOn) {
            TwinView(effectiveScan(state.latest, state.overrides, draft + demo), Modifier.fillMaxSize(), stage = stage)
        }
        // Over the view, not an alpha on it: a TextureView's own alpha is not dependable.
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - d.veil.value }.background(bg))
        IntroHud(
            HudState(
                step,
                beat,
                findings,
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
                BootLog(
                    { clock.floatValue - stepAt.floatValue },
                    Modifier.systemBarsPadding().padding(28.dp).graphicsLayer { alpha = 1f - d.veil.value },
                )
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
            Column(Modifier.fillMaxSize().systemBarsPadding().graphicsLayer { alpha = d.ui.value }) {
                val asked = step.ordinal - IntroStep.SEX.ordinal
                Pips(
                    if (asked < 0) beat else asked,
                    if (asked < 0) beatsOf(step) else IntroStep.OUT.ordinal - IntroStep.SEX.ordinal,
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 22.dp),
                )
                Spacer(Modifier.weight(1f))
                Panel(step.ordinal * 8 + beat, TITLES[step], bg) {
                    when (step) {
                        IntroStep.PITCH -> DecodeText(
                            stringResource(PITCH[beat]),
                            MaterialTheme.typography.headlineSmall,
                            cs.onBackground,
                            Modifier.fillMaxWidth(),
                            wrap = true,
                            align = TextAlign.Center,
                        )
                        IntroStep.FEATURES -> {
                            DecodeText(stringResource(FEATURES[beat].first), MaterialTheme.typography.headlineSmall, cs.primary)
                            Text(
                                stringResource(FEATURES[beat].second),
                                style = MaterialTheme.typography.bodyLarge,
                                color = cs.onBackground.copy(alpha = 0.8f),
                            )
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
                        if (step > IntroStep.PITCH || beat > 0) {
                            PanelButton(stringResource(R.string.twin_intro_back), false, Modifier.weight(1f)) {
                                haptics.perform(HapticEvent.Tap)
                                back()
                            }
                        }
                        val last = step == IntroStep.SCAN
                        val hold = holdOf(step, beat)
                        PanelButton(
                            stringResource(if (last) R.string.twin_intro_done else R.string.twin_intro_next),
                            // On the last step the scan, when offered, is the main action.
                            !(last && linked),
                            Modifier.weight(2f),
                            // How much of an unattended beat has played.
                            progress = if (auto && animate && hold > 0) {
                                { (clock.floatValue - stepAt.floatValue) * 1000f / hold }
                            } else {
                                null
                            },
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

/** A beat's title and controls, rising in over a scrim that fades the twin out behind them. */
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

/** [progress], when given, fills the button left to right as 0..1. */
@Composable
private fun PanelButton(
    label: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    progress: (() -> Float)? = null,
    onClick: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(4.dp)
    Box(
        modifier
            .height(52.dp)
            .clip(shape)
            .background(if (primary) cs.primary.copy(alpha = 0.2f) else Color.Transparent)
            .drawBehind {
                val p = progress?.invoke()?.coerceIn(0f, 1f) ?: return@drawBehind
                drawRect(cs.primary.copy(alpha = 0.22f), size = Size(size.width * p, size.height))
            }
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

/** One segment per beat or question: done, current, ahead. */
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
        // A turn left over from the twin's showing-off is unwound the short way.
        val turns = (yaw.value / TURN).roundToInt()
        if (turns != 0) yaw.snapTo(yaw.value - turns * TURN)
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

    /** The log, the eye and its welcome, then the body forming as the camera swings in. */
    suspend fun boot(animate: Boolean, onFormed: () -> Unit) {
        if (!animate) return
        focus.snapTo(WIDE.focus)
        zoom.snapTo(WIDE.zoom)
        yaw.snapTo(WIDE.yaw)
        pitch.snapTo(WIDE.pitch)
        delay((BOOT_LOG_S * 1000f).toLong() + 250L)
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

private fun beatsOf(step: IntroStep): Int = when (step) {
    IntroStep.PITCH -> PITCH.size
    IntroStep.FEATURES -> FEATURES.size
    else -> 1
}

/** How long a beat plays before the next one starts by itself, in ms; 0 for a question. */
private fun holdOf(step: IntroStep, beat: Int): Int = when (step) {
    IntroStep.PITCH -> if (beat == PITCH.lastIndex) 9000 else 4800
    IntroStep.FEATURES -> if (beat == FEATURE_TWIN) 7000 else 5200
    else -> 0
}

private fun sceneOf(step: IntroStep, beat: Int): Scene = when (step) {
    IntroStep.PITCH -> Scene(Shot(0.5f, 1.7f, 0.5f, 0.1f), twin = 0.16f)
    IntroStep.FEATURES -> when (beat) {
        FEATURE_ANALYSIS -> Scene(Shot(FULL.focus, FULL.zoom, 0.2f, FULL.pitch))
        FEATURE_SCAN -> FACE
        FEATURE_TWIN -> Scene(FULL)
        else -> Scene(FULL, twin = 0.2f)
    }
    IntroStep.SEX -> Scene(Shot(FULL.focus, FULL.zoom, 0.3f, FULL.pitch))
    IntroStep.AGE -> Scene(Shot(0.835f, 0.42f, 0.35f, 0.05f))
    IntroStep.HEIGHT -> Scene(Shot(FULL.focus, FULL.zoom, -0.15f, FULL.pitch))
    IntroStep.WEIGHT -> Scene(Shot(0.4f, 0.8f, -0.5f, 0.1f))
    IntroStep.GLUCOSE -> Scene(Shot(FULL.focus, FULL.zoom, 0.35f, FULL.pitch))
    IntroStep.SCAN -> FACE
    else -> Scene(FULL)
}

private const val BRAND = "POLYPHEMUS"
private const val LOGO_HOLD_MS = 1700L
private const val FORM_MS = 2600
private const val FORMED_HOLD_MS = 400L
private const val CUT_MS = 950
private const val SCENE_MS = 500
private const val LAYER_FADE_MS = 700
private const val HANDOFF_MS = 650
private const val SWAY_RAD = 0.06f
private const val WAIST_AT = 0.57f

/** One full turn, and how long the twin takes over it while it shows off. */
private const val TURN = (2 * PI).toFloat()
private const val TURN_MS = 9000
private const val SHAPE_MS = 1500L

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

private val PITCH = listOf(R.string.twin_intro_pitch_data, R.string.twin_intro_pitch_read, R.string.twin_intro_pitch_blind)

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

/** The bodies the twin turns into while it shows off. */
private val SHAPES = listOf(
    mapOf(TwinTrait.WEIGHT.key to 58.0, TwinTrait.HEIGHT.key to 164.0, TwinTrait.SEX.key to 0.0),
    mapOf(TwinTrait.WEIGHT.key to 104.0, TwinTrait.HEIGHT.key to 184.0, TwinTrait.SEX.key to 1.0),
    mapOf(TwinTrait.WEIGHT.key to 72.0, TwinTrait.HEIGHT.key to 196.0, TwinTrait.SEX.key to 1.0),
    mapOf(TwinTrait.WEIGHT.key to 84.0, TwinTrait.HEIGHT.key to 158.0, TwinTrait.SEX.key to 0.0),
)
