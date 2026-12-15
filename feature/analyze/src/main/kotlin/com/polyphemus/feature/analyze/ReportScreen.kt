package com.polyphemus.feature.analyze

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.polyphemus.analyze.DecodedReport
import com.polyphemus.analyze.JobInfo
import com.polyphemus.analyze.MetricFamily
import com.polyphemus.analyze.MetricKey
import com.polyphemus.analyze.MetricSeries
import com.polyphemus.analyze.Outcome
import com.polyphemus.analyze.ReportMetrics
import com.polyphemus.analyze.face.Estimate
import com.polyphemus.analyze.face.FaceCovariates
import com.polyphemus.analyze.face.FaceDecode
import com.polyphemus.analyze.face.FaceResult
import com.polyphemus.analyze.face.Logit
import com.polyphemus.analyze.face.Sex
import com.polyphemus.analyze.face.SurvReading
import com.polyphemus.analyze.specialist.SpecialistModel
import com.polyphemus.analyze.specialist.TaskResult
import com.polyphemus.analyze.store.Report
import com.polyphemus.core.design.LocalPolyphemusFonts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Every report decoded, and each metric's series over them. */
class ReportData(val decoded: List<DecodedReport>, val series: Map<MetricKey, MetricSeries>) {
    fun byId(id: String): DecodedReport? = decoded.firstOrNull { it.report.id == id }

    /** One result per model and task, for how a task's trend reads. */
    internal val tasks: Map<Pair<String, String>, TaskResult> by lazy {
        decoded.mapNotNull { it.outcome as? Outcome.Specialist }.flatMap { o -> o.tasks.map { (o.model to it.task) to it } }.toMap()
    }
}

/** Decodes off the main thread; null until the first pass is done. */
@Composable
fun rememberReportData(reports: List<Report>?): ReportData? {
    val cache = remember { HashMap<String, DecodedReport>() }
    val data by produceState<ReportData?>(null, reports) {
        val list = reports ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val decoded = synchronized(cache) {
                cache.keys.retainAll(list.mapTo(HashSet()) { it.id })
                list.map { r -> cache.getOrPut(r.id) { ReportMetrics.decode(r) } }
            }
            ReportData(decoded, ReportMetrics.series(decoded).associateBy { it.key })
        }
    }
    return data
}

/** What the report screens can ask for; the app routes each to a store or the navigator. */
class ReportActions(
    val thumb: suspend (String) -> ByteArray?,
    val delete: (Set<String>) -> Unit,
    val openReport: (String) -> Unit,
    val openMetric: (MetricKey) -> Unit,
    val openCapture: (String) -> Unit,
)

/** One report, drawn in the current theme. */
@Composable
fun ReportScreen(
    id: String,
    data: ReportData,
    /** Captures still stored; a report whose photo is among them links to it. */
    captureIds: Set<String>,
    actions: ReportActions,
    mode: ReportMode,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val d = data.byId(id) ?: return
    val style = rememberReportStyle()
    var askDelete by remember { mutableStateOf(false) }
    val advanced = mode.advanced

    if (askDelete) {
        DiscardDialog(stringResource(R.string.report_delete_confirm, 1), onDismiss = { askDelete = false }) {
            actions.delete(setOf(id))
            onBack()
        }
    }

    LazyColumn(
        modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { ModeSwitch(mode, Modifier.fillMaxWidth()) }
        item { Header(style, d.report, actions.thumb) { askDelete = true } }
        when (val o = d.outcome) {
            null -> item { Card(style, stringResource(R.string.report_undecodable)) {} }
            is Outcome.Face -> {
                val series = data.series
                val open = actions.openMetric
                // Most reliable first: age, BMI, sex, mortality, race, visible signs, health.
                if (advanced) {
                    item { FaceHero(style, o.result, o.cov, series, open) }
                    o.result.ageEstimate?.let { e ->
                        item { SpreadCard(style, stringResource(R.string.analyze_res_age), e, o.cov.age) }
                    }
                    o.result.bmiEstimate?.let { e -> item { BmiSpread(style, e) } }
                    item { Survival(style, o.result, series, open) }
                    item { Race(style, o.result) }
                    item { Logits(style, R.string.analyze_res_spec, MetricFamily.SPEC, o.result.spec, series, open) }
                    item { Logits(style, R.string.analyze_res_health, MetricFamily.HEALTH, o.result.health, series, open) }
                } else {
                    item { FacePlain(style, o.result, o.cov, series, open) }
                    item { SurvivalPlain(style, o.result, series, open) }
                    item { RacePlain(style, o.result) }
                    item { Signals(style, R.string.std_spec, MetricFamily.SPEC, o.result.spec, id, series, open) }
                    item { Signals(style, R.string.std_health, MetricFamily.HEALTH, o.result.health, id, series, open) }
                }
                item { Entered(style, d.report, o.cov) }
            }
            is Outcome.Specialist -> {
                item { Tasks(style, o, id, data.series, actions.openMetric, advanced) }
                item { Entered(style, d.report, null) }
            }
        }
        if (d.report.capture in captureIds) {
            item {
                TextButton(onClick = { actions.openCapture(d.report.capture) }) {
                    Text(stringResource(R.string.report_photo))
                }
            }
        }
    }
}

@Composable
private fun Header(style: ReportStyle, r: Report, thumb: suspend (String) -> ByteArray?, onDiscard: () -> Unit) {
    Box(Modifier.fillMaxWidth().reportFrame(style).clipToBounds()) {
        ReportBackdrop(style, Modifier.matchParentSize())
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            FramedBox(style, 96.dp) { ReportThumb(r.id, thumb, Modifier.fillMaxSize()) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(modelTitle(r.model, r.modality), style = MaterialTheme.typography.titleLarge.copy(color = reportTitleColor(style)), maxLines = 1)
                Text(stamp(r.takenAt), style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalPolyphemusFonts.current.mono), maxLines = 1)
                Caveat()
                DiscardButton(onDiscard)
            }
        }
    }
}

/** One confirmation for every discard; [onConfirm] runs after the dialog closes. */
@Composable
internal fun DiscardDialog(text: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { Text(text) },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(stringResource(R.string.report_discard)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.analyze_cancel)) } },
    )
}

/** [compact] draws a cross that reads as Discard to a screen reader. */
@Composable
internal fun DiscardButton(onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val name = stringResource(R.string.report_discard)
    if (compact) {
        TextButton(onClick, modifier.semantics { contentDescription = name }, contentPadding = PaddingValues(0.dp)) {
            Text(Char(0xD7).toString(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.error)
        }
    } else {
        OutlinedButton(onClick, modifier) { Text(name, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
internal fun Caveat() = Text(stringResource(R.string.analyze_res_caveat), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)

@Composable
internal fun HeroNumber(text: String, textStyle: TextStyle, modifier: Modifier = Modifier) {
    Text(text, modifier, style = textStyle.copy(fontFamily = LocalPolyphemusFonts.current.mono), maxLines = 1)
}

@Composable
internal fun ReportThumb(id: String, load: suspend (String) -> ByteArray?, modifier: Modifier = Modifier) {
    val img by produceState<ImageBitmap?>(null, id) {
        value = withContext(Dispatchers.Default) { load(id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    }
    img?.let { Image(it, null, modifier, contentScale = ContentScale.Crop) }
}

@Composable
private fun Card(style: ReportStyle, title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().reportFrame(style).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = reportTitleColor(style))
        content()
    }
}

@Composable
private fun Note(text: String) = Text(text, style = MaterialTheme.typography.labelSmall)

/** [fraction]/[trend] null: no bar/arrow; [zero]: signed bar start; [valueWidth] null fits. */
@Composable
internal fun MetricRow(
    style: ReportStyle,
    label: String,
    value: String,
    fraction: Float?,
    series: MetricSeries?,
    onClick: (() -> Unit)?,
    zero: Float = 0f,
    valueWidth: Dp? = 50.dp,
    tint: Color? = null,
    trend: Int? = null,
) {
    Row(
        Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = tint ?: Color.Unspecified,
        )
        if (fraction != null) Bar(style, fraction, Modifier.width(80.dp), zero)
        Text(
            value,
            if (valueWidth != null) Modifier.width(valueWidth) else Modifier,
            textAlign = TextAlign.End,
            maxLines = 1,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalPolyphemusFonts.current.mono),
        )
        if (trend != null) TrendArrow(trend)
        Box(Modifier.size(38.dp, 14.dp)) {
            if (series != null && series.points.size >= 2) Sparkline(style, series.points.map { it.value }, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun TrendArrow(trend: Int) {
    Box(Modifier.width(10.dp), contentAlignment = Alignment.Center) {
        if (trend != 0) {
            Text(
                Char(if (trend > 0) 0x2191 else 0x2193).toString(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun FaceHero(
    style: ReportStyle,
    r: FaceResult,
    cov: FaceCovariates,
    series: Map<MetricKey, MetricSeries>,
    open: (MetricKey) -> Unit,
) {
    val age = MetricKey(MetricFamily.AGE, FACE)
    val gap = MetricKey(MetricFamily.AGE_GAP, FACE)
    val bmi = MetricKey(MetricFamily.BMI, FACE)
    val ageSpread = r.ageEstimate
    val bmiSpread = r.bmiEstimate
    Card(style, stringResource(R.string.analyze_res_output)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { open(age) }, contentAlignment = Alignment.Center) {
                Dial(style, r.ageYears, cov.age, 0.0, 100.0, 132.dp, ageSpread?.interval(Z68))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HeroNumber(f1(r.ageYears), MaterialTheme.typography.headlineMedium)
                    ageSpread?.let { SpreadNumber(spreadText(it)) }
                    Text(stringResource(R.string.analyze_res_age), style = MaterialTheme.typography.labelSmall)
                }
            }
            Column(Modifier.weight(1f).clickable { open(bmi) }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.analyze_res_bmi), style = MaterialTheme.typography.labelSmall)
                BmiNumber(r.bmi, bmiSpread)
                Gauge(style, r.bmi, BMI_LO, BMI_HI, BMI_CUTS, band = bmiSpread?.interval(Z68))
            }
        }
        val ageTint = style.reliabilityTint(Reliability.AGE)
        MetricRow(
            style, stringResource(R.string.analyze_res_age), withSpread(f1(r.ageYears), ageSpread), null, series[age], { open(age) },
            valueWidth = null, tint = ageTint,
        )
        cov.age?.let {
            MetricRow(
                style, stringResource(R.string.report_age_gap), withSpread(signed(r.ageYears - it), ageSpread), null, series[gap], { open(gap) },
                valueWidth = null, tint = ageTint,
            )
        }
        MetricRow(
            style, stringResource(R.string.analyze_res_bmi), withSpread(f1(r.bmi), bmiSpread), null, series[bmi], { open(bmi) },
            valueWidth = null, tint = style.reliabilityTint(Reliability.BMI),
        )
        MetricRow(
            style, stringResource(R.string.analyze_res_female), f2(r.pFemale), r.pFemale.toFloat(), null, null,
            tint = style.reliabilityTint(Reliability.SEX),
        )
    }
}

@Composable
internal fun SpreadNumber(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.labelLarge.copy(fontFamily = LocalPolyphemusFonts.current.mono), maxLines = 1)
}

@Composable
private fun BmiNumber(bmi: Double, spread: Estimate?) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        HeroNumber(f1(bmi), MaterialTheme.typography.headlineSmall, Modifier.alignByBaseline())
        spread?.let { SpreadNumber(spreadText(it), Modifier.alignByBaseline()) }
    }
}

/** The estimate's curve with its 68% and 95% ranges in numbers. */
@Composable
private fun SpreadCard(
    style: ReportStyle,
    title: String,
    e: Estimate,
    mark: Double?,
    cuts: List<Double> = emptyList(),
    extra: @Composable () -> Unit = {},
) {
    Card(style, title) {
        Note(stringResource(R.string.analyze_res_spread))
        DensityChart(style, e, mark, cuts = cuts)
        MetricRow(style, P68, rangeText(e, Z68), null, null, null, valueWidth = null)
        MetricRow(style, P95, rangeText(e, Z95), null, null, null, valueWidth = null)
        mark?.let { MetricRow(style, stringResource(R.string.analyze_res_entered), f1(it), null, null, null, valueWidth = null) }
        extra()
    }
}

@Composable
private fun BmiSpread(style: ReportStyle, e: Estimate) {
    SpreadCard(style, stringResource(R.string.analyze_res_bmi), e, null, BMI_CUTS) {
        bmiOdds(e).forEach { (c, p) -> MetricRow(style, stringResource(c.text), pct(p), p.toFloat(), null, null) }
    }
}

@Composable
private fun Race(style: ReportStyle, r: FaceResult) {
    val tint = style.reliabilityTint(Reliability.RACE)
    Card(style, stringResource(R.string.analyze_res_race)) {
        r.race.forEach { (k, v) -> MetricRow(style, label(raceText(k), k), f2(v), v.toFloat(), null, null, tint = tint) }
    }
}

@Composable
private fun Survival(style: ReportStyle, r: FaceResult, series: Map<MetricKey, MetricSeries>, open: (MetricKey) -> Unit) {
    Card(style, stringResource(R.string.analyze_res_surv)) {
        Note(
            stringResource(
                when {
                    !r.survCalibrated -> R.string.analyze_res_uncal
                    r.survReading == SurvReading.PROBABILITY -> R.string.analyze_res_prob
                    r.survReading == SurvReading.RANKING -> R.string.analyze_res_rank
                    else -> R.string.analyze_res_risk
                },
            ),
        )
        if (r.survival.isEmpty()) return@Card
        val points = r.survival.map { (t, s) -> ChartPoint(t, s, f3(s), ReportMetrics.horizon(t)) }
        LineChart(style, points, 0.0..1.0, Modifier.height(150.dp))
        val tracked = r.survReading == SurvReading.PROBABILITY
        r.survival.forEach { (t, s) ->
            val key = MetricKey(MetricFamily.SURV, FACE, sub = ReportMetrics.horizon(t))
            MetricRow(
                style, stringResource(R.string.analyze_res_years, t.toInt()), f3(s), s.toFloat(),
                series[key].takeIf { tracked }, if (tracked) ({ open(key) }) else null,
                tint = style.reliabilityTint(Reliability.MORTALITY),
            )
        }
    }
}

/** The test score of one face group's output. */
private fun groupScore(family: MetricFamily, group: String): Double? =
    if (family == MetricFamily.SPEC) Reliability.spec(group) else Reliability.HEALTH

/** Most reliable first, then highest; bars are signed around zero on the largest magnitude. */
@Composable
private fun Logits(
    style: ReportStyle,
    title: Int,
    family: MetricFamily,
    logits: List<Logit>,
    series: Map<MetricKey, MetricSeries>,
    open: (MetricKey) -> Unit,
) {
    if (logits.isEmpty()) return
    val ranked = remember(logits) {
        logits.sortedWith(compareBy(Reliability.ORDER) { l: Logit -> groupScore(family, l.group) }.thenByDescending { it.logit })
    }
    val scale = remember(logits) { logits.maxOf { abs(it.logit) }.takeIf { it > 0.0 } ?: 1.0 }
    Card(style, stringResource(title)) {
        Note(stringResource(R.string.analyze_res_rank))
        ranked.forEach { l ->
            val key = MetricKey(family, FACE, name = l.group)
            MetricRow(
                style, label(groupText(l.group), l.group), f2(l.logit), (0.5 + 0.5 * l.logit / scale).toFloat(),
                series[key], { open(key) }, zero = 0.5f, tint = style.reliabilityTint(groupScore(family, l.group)),
            )
        }
    }
}

@Composable
private fun FacePlain(style: ReportStyle, r: FaceResult, cov: FaceCovariates, series: Map<MetricKey, MetricSeries>, open: (MetricKey) -> Unit) {
    val age = MetricKey(MetricFamily.AGE, FACE)
    val gap = MetricKey(MetricFamily.AGE_GAP, FACE)
    val bmi = MetricKey(MetricFamily.BMI, FACE)
    val cls = bmiClass(r.bmi)
    val female = r.pFemale >= 0.5
    val ageSpread = r.ageEstimate
    val bmiSpread = r.bmiEstimate
    Card(style, stringResource(R.string.analyze_res_output)) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.clickable { open(age) }, contentAlignment = Alignment.Center) {
                Dial(style, r.ageYears, cov.age, 0.0, 100.0, 132.dp, ageSpread?.interval(Z68))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    HeroNumber(f1(r.ageYears), MaterialTheme.typography.headlineMedium)
                    ageSpread?.let { SpreadNumber(stringResource(R.string.std_years, spreadText(it))) }
                    Text(stringResource(R.string.std_age), style = MaterialTheme.typography.labelSmall)
                }
            }
            Column(Modifier.weight(1f).clickable { open(bmi) }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.analyze_res_bmi), style = MaterialTheme.typography.labelSmall)
                BmiNumber(r.bmi, bmiSpread)
                Text(
                    stringResource(cls.text) + (bmiSpread?.let { e -> SEP + pct(bmiOdds(e).first { it.first == cls }.second) } ?: ""),
                    style = MaterialTheme.typography.titleSmall,
                    color = if (cls == BmiClass.NORMAL) style.primary else MaterialTheme.colorScheme.error,
                )
                Gauge(style, r.bmi, BMI_LO, BMI_HI, BMI_CUTS, band = bmiSpread?.interval(Z68))
            }
        }
        if (ageSpread != null || bmiSpread != null) Note(stringResource(R.string.std_spread))
        ageGap(r.ageYears, cov.age)?.let { g ->
            MetricRow(
                style, stringResource(R.string.std_age_gap), withSpread(gapText(g), ageSpread), null, series[gap], { open(gap) },
                valueWidth = null,
            )
        }
        MetricRow(
            style,
            stringResource(R.string.std_sex),
            stringResource(if (female) R.string.std_female else R.string.std_male) + SEP + pct(if (female) r.pFemale else 1 - r.pFemale),
            null, null, null, valueWidth = null,
        )
    }
}

@Composable
internal fun gapText(years: Int): String = when {
    years > 0 -> stringResource(R.string.std_older, years)
    years < 0 -> stringResource(R.string.std_younger, -years)
    else -> stringResource(R.string.std_same_age)
}

@Composable
private fun RacePlain(style: ReportStyle, r: FaceResult) {
    Card(style, stringResource(R.string.std_race)) {
        topShares(r.race).forEach { (k, v) -> MetricRow(style, label(raceText(k), k), pct(v), v.toFloat(), null, null) }
    }
}

/** S(T) is the chance of death within T years; only a calibrated probability shows as one. */
@Composable
private fun SurvivalPlain(style: ReportStyle, r: FaceResult, series: Map<MetricKey, MetricSeries>, open: (MetricKey) -> Unit) {
    if (r.survival.isEmpty()) return
    val prob = r.survCalibrated && r.survReading == SurvReading.PROBABILITY
    Card(style, stringResource(R.string.std_mortality)) {
        Note(stringResource(if (prob) R.string.std_mortality_prob else R.string.std_relative))
        r.survival.forEach { (t, s) ->
            val key = MetricKey(MetricFamily.SURV, FACE, sub = ReportMetrics.horizon(t))
            MetricRow(
                style, stringResource(R.string.std_within, t.toInt()), if (prob) pct(s) else stringResource(band(s).text), s.toFloat(),
                series[key].takeIf { prob }, if (prob) ({ open(key) }) else null, valueWidth = 64.dp,
            )
        }
    }
}

/** Ranking scores read as bands after the sigmoid; each with its move since the last scan. */
@Composable
private fun Signals(
    style: ReportStyle,
    title: Int,
    family: MetricFamily,
    logits: List<Logit>,
    report: String,
    series: Map<MetricKey, MetricSeries>,
    open: (MetricKey) -> Unit,
) {
    if (logits.isEmpty()) return
    val shown = remember(logits) {
        logits.map { it to FaceDecode.sigmoid(it.logit) }
            .sortedWith(compareBy(Reliability.ORDER) { (l, _): Pair<Logit, Double> -> groupScore(family, l.group) }.thenByDescending { it.second })
    }
    Card(style, stringResource(title)) {
        Note(stringResource(R.string.std_not_diagnosis))
        shown.forEach { (l, p) ->
            val key = MetricKey(family, FACE, name = l.group)
            MetricRow(
                style, label(groupText(l.group), l.group), stringResource(band(p).text), p.toFloat(), series[key], { open(key) },
                valueWidth = 64.dp, trend = trend(series[key], report, TREND_STEP, FaceDecode::sigmoid),
            )
        }
    }
}

@Composable
private fun Tasks(
    style: ReportStyle,
    o: Outcome.Specialist,
    report: String,
    series: Map<MetricKey, MetricSeries>,
    open: (MetricKey) -> Unit,
    advanced: Boolean,
) {
    val ranked = remember(o) { o.tasks.sortedWith(compareBy(Reliability.ORDER) { t: TaskResult -> Reliability.task(o.model, o.token, t.task) }) }
    Card(style, stringResource(R.string.analyze_res_output)) {
        if (!advanced) {
            ranked.forEach { t -> TaskPlain(style, o, t, report, series, open) }
            return@Card
        }
        if (o.tasks.any { it.calibrated }) Note(stringResource(R.string.analyze_res_specialist_note))
        ranked.forEach { t -> Task(style, o, t, series, open, style.reliabilityTint(Reliability.task(o.model, o.token, t.task))) }
    }
}

/** Calibrated: a percent; uncalibrated: a band; an ordinal task: its likeliest level. */
@Composable
private fun TaskPlain(
    style: ReportStyle,
    o: Outcome.Specialist,
    t: TaskResult,
    report: String,
    series: Map<MetricKey, MetricSeries>,
    open: (MetricKey) -> Unit,
) {
    fun key(sub: String = "") = MetricKey(MetricFamily.TASK, o.model, o.token, t.task, sub)
    val name = label(taskText(t.task), t.task)
    val bands = Band.entries.associateWith { stringResource(it.text) }
    fun chance(p: Double) = if (t.calibrated) pct(p) else bands.getValue(band(p))
    when (t.kind) {
        "binary" -> {
            val v = t.values[0].second
            MetricRow(
                style, name, chance(v), v.toFloat(), series[key()], { open(key()) },
                valueWidth = 64.dp, trend = trend(series[key()], report, TREND_STEP),
            )
        }
        "regression" -> MetricRow(style, name, f1(t.values[0].second), null, series[key()], { open(key()) })
        "ordinal" -> {
            val levels = ordinalLevels(t.values.map { it.second })
            val k = levels.indices.maxBy { levels[it] }
            val text = stringResource(R.string.std_level, k) + if (t.calibrated) SEP + pct(levels[k]) else ""
            MetricRow(style, name, text, null, series[key()], { open(key()) }, valueWidth = null, trend = trend(series[key()], report, ORDINAL_STEP))
        }
        else -> {
            Text(name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
            taskCondition(t.task)?.let { Note(stringResource(it)) }
            topShares(t.values).forEach { (k, v) ->
                MetricRow(
                    style, idLabel(k), chance(v), v.toFloat(), series[key(k)], { open(key(k)) },
                    valueWidth = 64.dp, trend = trend(series[key(k)], report, TREND_STEP),
                )
            }
        }
    }
}

@Composable
private fun Task(
    style: ReportStyle,
    o: Outcome.Specialist,
    t: TaskResult,
    series: Map<MetricKey, MetricSeries>,
    open: (MetricKey) -> Unit,
    tint: Color?,
) {
    fun key(sub: String = "") = MetricKey(MetricFamily.TASK, o.model, o.token, t.task, sub)
    val name = label(taskText(t.task), t.task)
    @Composable
    fun Heading() = Text(name, style = MaterialTheme.typography.labelLarge, color = tint ?: Color.Unspecified, modifier = Modifier.padding(top = 6.dp))
    when (t.kind) {
        "binary" -> {
            val v = t.values[0].second
            MetricRow(style, name, f3(v), v.toFloat(), series[key()], { open(key()) }, tint = tint)
        }
        "regression" -> MetricRow(style, name, f2(t.values[0].second), null, series[key()], { open(key()) }, tint = tint)
        "ordinal" -> {
            Heading()
            t.values.forEach { (k, v) ->
                MetricRow(style, stringResource(R.string.analyze_res_level, k.toInt()), f3(v), v.toFloat(), null, null)
            }
            ordinalLevels(t.values.map { it.second }).forEachIndexed { k, p ->
                MetricRow(style, stringResource(R.string.std_level, k), f3(p), p.toFloat(), null, null)
            }
            t.expected?.let { MetricRow(style, stringResource(R.string.analyze_res_expected), f2(it), null, series[key()], { open(key()) }) }
        }
        else -> {
            Heading()
            taskCondition(t.task)?.let { Note(stringResource(it)) }
            t.values.forEach { (k, v) ->
                MetricRow(style, idLabel(k), f3(v), v.toFloat(), series[key(k)], { open(key(k)) })
            }
        }
    }
    if (!t.calibrated) Note(stringResource(R.string.analyze_res_not_cal))
}

@Composable
private fun Entered(style: ReportStyle, r: Report, cov: FaceCovariates?) {
    val unknown = stringResource(R.string.analyze_sex_unknown)
    Card(style, stringResource(R.string.analyze_res_entered)) {
        JobLine(JobInfo(r.model, r.modality, r.job.submittedAt, resumed = false, capture = r.capture))
        Plain(stringResource(R.string.report_received), stamp(r.at))
        if (cov != null) {
            Plain(stringResource(R.string.analyze_res_date), cov.capture.iso() ?: unknown)
            Plain(stringResource(R.string.analyze_age_photo), cov.age?.let { f2(it).trimEnd('0').trimEnd('.') } ?: unknown)
            Plain(
                stringResource(R.string.report_sex),
                when (cov.sex) {
                    Sex.FEMALE -> stringResource(R.string.analyze_sex_f)
                    Sex.MALE -> stringResource(R.string.analyze_sex_m)
                    null -> unknown
                },
            )
            cov.revealed.forEach { (g, yes) ->
                Plain(label(groupText(g), g), stringResource(if (yes) R.string.analyze_cond_yes else R.string.analyze_cond_no))
            }
        }
        if (!r.stored) Note(stringResource(R.string.report_not_saved))
    }
}

@Composable
private fun Plain(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(k, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(v, style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalPolyphemusFonts.current.mono))
    }
}

/** Model name, with the modality where a model has more than one. */
@Composable
internal fun modelTitle(model: String, modality: String): String {
    val multi = (SpecialistModel.of(model)?.modalities?.size ?: 0) > 1
    return stringResource(modelText(model)) + if (multi && modality.isNotEmpty()) SEP + stringResource(modalityText(modality)) else ""
}

@Composable
internal fun metricLabel(k: MetricKey): String = when (k.family) {
    MetricFamily.AGE -> stringResource(R.string.analyze_res_age)
    MetricFamily.AGE_GAP -> stringResource(R.string.report_age_gap)
    MetricFamily.BMI -> stringResource(R.string.analyze_res_bmi)
    MetricFamily.SURV -> stringResource(R.string.report_surv, k.sub.toIntOrNull() ?: 0)
    MetricFamily.HEALTH -> label(groupText(k.name), k.name)
    MetricFamily.SPEC -> label(groupText(k.name), k.name) + SEP + stringResource(R.string.analyze_res_spec)
    MetricFamily.TASK -> modelTitle(k.model, k.modality) + SEP + label(taskText(k.name), k.name) + if (k.sub.isNotEmpty()) SEP + idLabel(k.sub) else ""
}

internal fun metricValue(k: MetricKey, v: Double): String = when (k.family) {
    MetricFamily.AGE, MetricFamily.BMI -> f1(v)
    MetricFamily.AGE_GAP -> signed(v)
    MetricFamily.HEALTH, MetricFamily.SPEC -> f2(v)
    MetricFamily.SURV, MetricFamily.TASK -> f3(v)
}

internal fun signed(v: Double): String = (if (v >= 0) "+" else "") + f1(v)

internal fun stamp(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT))

internal fun dayText(ms: Long): String =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yy-MM-dd", Locale.ROOT))

internal const val SEP = " | "
private const val FACE = "face"
private const val P68 = "68%"
private const val P95 = "95%"
private const val BMI_LO = 15.0

/** Half a level of the expected ordinal level. */
private const val ORDINAL_STEP = 0.5
private const val BMI_HI = 45.0
