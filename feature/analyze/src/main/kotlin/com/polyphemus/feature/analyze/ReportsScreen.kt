package com.polyphemus.feature.analyze

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.polyphemus.analyze.DecodedReport
import com.polyphemus.analyze.MetricFamily
import com.polyphemus.analyze.MetricKey
import com.polyphemus.analyze.MetricPoint
import com.polyphemus.analyze.MetricSeries
import com.polyphemus.analyze.Outcome
import com.polyphemus.core.design.EmptyState
import com.polyphemus.core.design.LocalPolyphemusFonts
import com.polyphemus.core.design.rememberIconStyle
import com.polyphemus.core.design.reportsIcon
import com.polyphemus.analyze.specialist.TaskResult
import android.content.res.Resources
import java.util.Locale
import kotlin.math.roundToInt

/** Reports to discard, and whether the request came from a trend. */
private class Discard(val ids: Set<String>, val trend: Boolean)

@Composable
private fun DiscardPrompt(d: Discard, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val text = stringResource(if (d.trend) R.string.trend_discard_confirm else R.string.report_delete_confirm, d.ids.size)
    DiscardDialog(text, onDismiss, onConfirm)
}

/** Every report, newest first, and every metric's trend; a long press starts a selection. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReportsScreen(data: ReportData, actions: ReportActions, mode: ReportMode, modifier: Modifier = Modifier) {
    val style = rememberReportStyle()
    val plain = rememberPlainFormat(data).takeUnless { mode.advanced }
    var trends by rememberSaveable { mutableStateOf(false) }
    var model by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var ask by remember { mutableStateOf<Discard?>(null) }
    val models = remember(data) { data.decoded.map { it.report.model }.distinct() }
    val shown = data.decoded.filter { model == null || it.report.model == model }

    ask?.let { d ->
        DiscardPrompt(d, onDismiss = { ask = null }) {
            actions.delete(d.ids)
            selected = selected - d.ids
        }
    }

    if (data.decoded.isEmpty()) {
        val iconStyle = rememberIconStyle()
        EmptyState(remember(iconStyle) { reportsIcon(iconStyle) }, stringResource(R.string.reports_empty), modifier)
        return
    }
    Column(modifier.fillMaxSize()) {
        if (selected.isNotEmpty()) {
            BackHandler { selected = emptySet() }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.captures_selected, selected.size), Modifier.weight(1f))
                TextButton(onClick = { selected = shown.mapTo(HashSet()) { it.report.id } }) { Text(stringResource(R.string.captures_all)) }
                DiscardButton({ ask = Discard(selected, trend = false) })
            }
        } else {
            ModeSwitch(mode, Modifier.fillMaxWidth().padding(horizontal = 12.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(!trends, { trends = false }, { Text(stringResource(R.string.reports_tab_list)) })
                FilterChip(trends, { trends = true }, { Text(stringResource(R.string.reports_tab_trends)) })
                if (models.size > 1) {
                    models.forEach { m ->
                        FilterChip(model == m, { model = if (model == m) null else m }, { Text(stringResource(modelText(m))) })
                    }
                }
            }
        }
        if (trends) {
            val groups = remember(data, model, plain) {
                trendGroups(data.series.values.filter { model == null || it.key.model == model })
                    .filter { plain == null || (it.section != Section.HEALTH && it.section != Section.SPEC) }
            }
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(groups, key = { it.id }) { g ->
                    Column(Modifier.fillMaxWidth().reportFrame(style).padding(14.dp)) {
                        Text(groupTitle(g, plain != null), style = MaterialTheme.typography.titleSmall, color = reportTitleColor(style))
                        if (g.section == Section.HEALTH || g.section == Section.SPEC) {
                            Text(stringResource(R.string.analyze_res_rank), style = MaterialTheme.typography.labelSmall)
                        }
                        g.series.forEach { s ->
                            TrendRow(style, s, plain, { actions.openMetric(s.key) }) { ask = Discard(s.reports, trend = true) }
                        }
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.report.id }) { d ->
                    val id = d.report.id
                    val on = id in selected
                    val toggle = { selected = if (on) selected - id else selected + id }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .combinedClickable(onClick = { if (selected.isEmpty()) actions.openReport(id) else toggle() }, onLongClick = toggle)
                            .reportFrame(style)
                            .then(if (on) Modifier.border(3.dp, MaterialTheme.colorScheme.secondary) else Modifier)
                            .padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FramedBox(style, 56.dp) { ReportThumb(id, actions.thumb, Modifier.fillMaxSize()) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(modelTitle(d.report.model, d.report.modality), style = MaterialTheme.typography.titleSmall, color = reportTitleColor(style))
                            Text(stamp(d.report.takenAt), style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalPolyphemusFonts.current.mono))
                            headline(d, plain)?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        }
                        if (selected.isEmpty()) DiscardButton({ ask = Discard(setOf(id), trend = false) }, Modifier.size(40.dp), compact = true)
                    }
                }
            }
        }
    }
}

/** A face report's age and BMI; a specialist report's first binary task. */
@Composable
private fun headline(d: DecodedReport, plain: PlainFormat?): String? = when (val o = d.outcome) {
    null -> stringResource(R.string.report_undecodable)
    is Outcome.Face -> if (plain != null) {
        stringResource(R.string.std_age) + " " + withSpread(f1(o.result.ageYears), o.result.ageEstimate) + SEP + stringResource(bmiClass(o.result.bmi).text)
    } else {
        stringResource(R.string.analyze_res_age) + " " + withSpread(f1(o.result.ageYears), o.result.ageEstimate) + SEP +
            stringResource(R.string.analyze_res_bmi) + " " + withSpread(f1(o.result.bmi), o.result.bmiEstimate)
    }
    is Outcome.Specialist -> o.tasks.firstOrNull { it.kind == "binary" }?.let {
        val v = it.values[0].second
        label(taskText(it.task), it.task) + " " + if (plain == null) f3(v) else if (it.calibrated) pct(v) else stringResource(band(v).text)
    }
}

private enum class Section { OUTPUT, SURV, HEALTH, SPEC, TASK }

private class TrendGroup(val model: String, val modality: String, val section: Section, val series: List<MetricSeries>) {
    val id: String get() = "$model|$modality|$section"
}

private fun sectionOf(f: MetricFamily) = when (f) {
    MetricFamily.AGE, MetricFamily.AGE_GAP, MetricFamily.BMI -> Section.OUTPUT
    MetricFamily.SURV -> Section.SURV
    MetricFamily.HEALTH -> Section.HEALTH
    MetricFamily.SPEC -> Section.SPEC
    MetricFamily.TASK -> Section.TASK
}

/** Face first, then each specialist model and modality; within a group, by family and name. */
private fun trendGroups(series: List<MetricSeries>): List<TrendGroup> =
    series.sortedWith(SERIES_ORDER)
        .groupBy { Triple(it.key.model, it.key.modality, sectionOf(it.key.family)) }
        .map { (k, v) -> TrendGroup(k.first, k.second, k.third, v.sortedWith(compareBy(Reliability.ORDER) { s -> seriesScore(s.key) })) }

/** The test score of the output a metric tracks; null where unscored. */
internal fun seriesScore(k: MetricKey): Double? = when (k.family) {
    MetricFamily.AGE, MetricFamily.AGE_GAP -> Reliability.AGE
    MetricFamily.BMI -> Reliability.BMI
    MetricFamily.SURV -> Reliability.MORTALITY
    MetricFamily.HEALTH -> Reliability.HEALTH
    MetricFamily.SPEC -> Reliability.spec(k.name)
    MetricFamily.TASK -> Reliability.task(k.model, k.modality, k.name)
}

@Composable
private fun groupTitle(g: TrendGroup, plain: Boolean): String {
    val section = when (g.section) {
        Section.OUTPUT -> R.string.analyze_res_output
        Section.SURV -> if (plain) R.string.std_mortality else R.string.analyze_res_surv
        Section.HEALTH -> R.string.analyze_res_health
        Section.SPEC -> R.string.analyze_res_spec
        Section.TASK -> null
    }
    return modelTitle(g.model, g.modality) + (section?.let { SEP + stringResource(it) } ?: "")
}

/** The label inside a group, where the group title already names the model and family. */
@Composable
private fun shortLabel(k: MetricKey, plain: Boolean): String = when (k.family) {
    MetricFamily.HEALTH, MetricFamily.SPEC -> label(groupText(k.name), k.name)
    MetricFamily.TASK -> label(taskText(k.name), k.name) + if (k.sub.isNotEmpty()) SEP + idLabel(k.sub) else ""
    MetricFamily.SURV -> if (plain) stringResource(R.string.std_within, k.sub.toIntOrNull() ?: 0) else metricLabel(k)
    else -> if (plain) plainLabel(k) else metricLabel(k)
}

/** A metric's name in Standard mode, standing alone. */
@Composable
internal fun plainLabel(k: MetricKey): String = when (k.family) {
    MetricFamily.AGE -> stringResource(R.string.std_age)
    MetricFamily.AGE_GAP -> stringResource(R.string.std_age_gap)
    MetricFamily.SURV -> stringResource(R.string.std_within_title, k.sub.toIntOrNull() ?: 0)
    else -> metricLabel(k)
}

/** How a metric reads in Standard mode; [delta] null where a change has no plain reading. */
internal class PlainFormat(private val res: Resources, private val data: ReportData) {
    private fun task(k: MetricKey): TaskResult? = data.tasks[k.model to k.name]

    fun value(k: MetricKey, v: Double): String = when (k.family) {
        MetricFamily.AGE -> f1(v)
        MetricFamily.AGE_GAP -> v.roundToInt().let {
            when {
                it > 0 -> res.getString(R.string.std_older, it)
                it < 0 -> res.getString(R.string.std_younger, -it)
                else -> res.getString(R.string.std_same_age)
            }
        }
        MetricFamily.BMI -> f1(v)
        MetricFamily.SURV -> pct(v)
        MetricFamily.HEALTH, MetricFamily.SPEC -> res.getString(bandOfLogit(v).text)
        MetricFamily.TASK -> when (task(k)?.kind) {
            "regression" -> f1(v)
            "ordinal" -> res.getString(R.string.std_level, v.roundToInt())
            else -> if (task(k)?.calibrated == true) pct(v) else res.getString(band(v).text)
        }
    }

    fun delta(k: MetricKey, d: Double): String? = when (k.family) {
        MetricFamily.AGE_GAP -> String.format(Locale.ROOT, "%+d", d.roundToInt())
        MetricFamily.AGE, MetricFamily.BMI -> String.format(Locale.ROOT, "%+.1f", d)
        MetricFamily.SURV -> points(d)
        MetricFamily.HEALTH, MetricFamily.SPEC -> null
        MetricFamily.TASK -> when (task(k)?.kind) {
            "regression", "ordinal" -> String.format(Locale.ROOT, "%+.1f", d)
            else -> if (task(k)?.calibrated == true) points(d) else null
        }
    }

    /** A change in probability as signed whole percent. */
    private fun points(d: Double) = String.format(Locale.ROOT, "%+d%%", (d * 100).roundToInt())
}

@Composable
internal fun rememberPlainFormat(data: ReportData): PlainFormat {
    val res = LocalContext.current.resources
    return remember(res, data) { PlainFormat(res, data) }
}

/** A signed difference in the metric's own precision. */
internal fun metricDelta(k: MetricKey, d: Double): String {
    val digits = when (k.family) {
        MetricFamily.AGE, MetricFamily.AGE_GAP, MetricFamily.BMI -> 1
        MetricFamily.HEALTH, MetricFamily.SPEC -> 2
        MetricFamily.SURV, MetricFamily.TASK -> 3
    }
    return String.format(Locale.ROOT, "%+.${digits}f", d)
}

@Composable
private fun TrendRow(style: ReportStyle, s: MetricSeries, plain: PlainFormat?, onClick: () -> Unit, onDiscard: () -> Unit) {
    val mono = LocalPolyphemusFonts.current.mono
    val values = s.points.map { it.value }
    val delta = if (values.size < 2) null else (values.last() - values[values.size - 2]).let { d ->
        if (plain == null) metricDelta(s.key, d) else plain.delta(s.key, d)
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            shortLabel(s.key, plain != null), Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = (if (plain == null) style.reliabilityTint(seriesScore(s.key)) else null) ?: Color.Unspecified,
        )
        Sparkline(style, values, Modifier.size(84.dp, 30.dp), fill = true)
        Column(Modifier.widthIn(min = 54.dp), horizontalAlignment = Alignment.End) {
            Text(
                plain?.value(s.key, values.last()) ?: metricValue(s.key, values.last()),
                maxLines = 1,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
            )
            delta?.let { Text(it, maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono, color = style.muted)) }
        }
        DiscardButton(onDiscard, Modifier.size(40.dp), compact = true)
    }
}

private val SERIES_ORDER: Comparator<MetricSeries> =
    compareBy<MetricSeries>({ it.key.model != "face" }, { it.key.model }, { it.key.modality }, { it.key.family.ordinal }, { it.key.sub.toIntOrNull() ?: 0 }, { it.key.name }, { it.key.sub })

/** One metric over time: touch the chart to read a point; a row opens its report. */
@Composable
fun MetricScreen(key: MetricKey, data: ReportData, actions: ReportActions, mode: ReportMode, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val style = rememberReportStyle()
    val plain = rememberPlainFormat(data).takeUnless { mode.advanced }
    val fmt: (Double) -> String = { v -> plain?.value(key, v) ?: metricValue(key, v) }
    val delta: (Double) -> String? = { d -> if (plain == null) metricDelta(key, d) else plain.delta(key, d) }
    val series = data.series[key]
    val points = series?.points.orEmpty()
    if (points.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(stringResource(R.string.reports_empty)) }
        return
    }
    var picked by remember(points.size) { mutableStateOf<Int?>(null) }
    var ask by remember { mutableStateOf<Discard?>(null) }
    val at = (picked ?: points.lastIndex).coerceIn(0, points.lastIndex)

    ask?.let { d ->
        DiscardPrompt(d, onDismiss = { ask = null }) {
            actions.delete(d.ids)
            if (d.ids.size >= points.size) onBack()
        }
    }

    LazyColumn(modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { ModeSwitch(mode, Modifier.fillMaxWidth()) }
        item { TrendHeader(style, key, points, at, plain != null, fmt, delta) { ask = Discard(series?.reports.orEmpty(), trend = true) } }
        item {
            Column(Modifier.fillMaxWidth().reportFrame(style).padding(horizontal = 6.dp, vertical = 10.dp)) {
                val chart = remember(points, plain) { points.map { ChartPoint(it.t.toDouble(), it.value, fmt(it.value), dayText(it.t), it.spread?.takeIf { plain == null }?.interval(Z68)) } }
                LineChart(
                    style, chart, if (key.family == MetricFamily.SURV) 0.0..1.0 else null, Modifier.height(240.dp),
                    labelEvery = (points.size + MAX_LABELS - 1) / MAX_LABELS,
                    guides = true, selected = picked, onSelect = { picked = it },
                )
            }
        }
        item {
            Column(Modifier.fillMaxWidth().reportFrame(style).padding(horizontal = 14.dp, vertical = 8.dp)) {
                points.indices.reversed().forEach { i ->
                    PointRow(style, points, i, i == picked, fmt, delta, { actions.openReport(points[i].report) }) {
                        ask = Discard(setOf(points[i].report), trend = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun TrendHeader(
    style: ReportStyle,
    key: MetricKey,
    points: List<MetricPoint>,
    at: Int,
    plain: Boolean,
    fmt: (Double) -> String,
    delta: (Double) -> String?,
    onDiscard: () -> Unit,
) {
    val mono = LocalPolyphemusFonts.current.mono
    val shown = points[at]
    val values = points.map { it.value }
    val none = "-"
    Box(Modifier.fillMaxWidth().reportFrame(style).clipToBounds()) {
        ReportBackdrop(style, Modifier.matchParentSize())
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (plain) plainLabel(key) else metricLabel(key), style = MaterialTheme.typography.titleSmall, color = reportTitleColor(style))
            if (key.family == MetricFamily.HEALTH || key.family == MetricFamily.SPEC) {
                Text(stringResource(if (plain) R.string.std_not_diagnosis else R.string.analyze_res_rank), style = MaterialTheme.typography.labelSmall)
            }
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                HeroNumber(fmt(shown.value), MaterialTheme.typography.displaySmall)
                if (plain && key.family == MetricFamily.BMI) {
                    Text(stringResource(bmiClass(shown.value).text), Modifier.padding(bottom = 6.dp), style = MaterialTheme.typography.titleSmall)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                shown.spread?.let { SpreadNumber(spreadText(it)) }
                Text(stamp(shown.t), style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono))
            }
            Row(Modifier.fillMaxWidth()) {
                Stat(style, R.string.trend_prev, if (at > 0) delta(shown.value - values[at - 1]) ?: none else none)
                Stat(style, R.string.trend_first, if (at > 0) delta(shown.value - values[0]) ?: none else none)
                Stat(style, R.string.trend_n, points.size.toString())
            }
            if (!plain) {
                Row(Modifier.fillMaxWidth()) {
                    Stat(style, R.string.trend_min, fmt(values.min()))
                    Stat(style, R.string.trend_max, fmt(values.max()))
                    Stat(style, R.string.trend_mean, fmt(values.average()))
                }
            }
            DiscardButton(onDiscard)
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.Stat(style: ReportStyle, label: Int, value: String) {
    Column(Modifier.weight(1f)) {
        Text(stringResource(label), maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(color = style.muted))
        Text(value, maxLines = 1, style = MaterialTheme.typography.bodyMedium.copy(fontFamily = LocalPolyphemusFonts.current.mono))
    }
}

@Composable
private fun PointRow(
    style: ReportStyle,
    points: List<MetricPoint>,
    i: Int,
    picked: Boolean,
    fmt: (Double) -> String,
    delta: (Double) -> String?,
    onClick: () -> Unit,
    onDiscard: () -> Unit,
) {
    val mono = LocalPolyphemusFonts.current.mono
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (picked) Modifier.background(style.primary.copy(alpha = 0.14f)) else Modifier)
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stamp(points[i].t), Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono))
        if (i > 0) {
            delta(points[i].value - points[i - 1].value)?.let {
                Text(it, maxLines = 1, style = MaterialTheme.typography.labelSmall.copy(fontFamily = mono, color = style.muted))
            }
        }
        Text(
            fmt(points[i].value),
            Modifier.widthIn(min = 56.dp),
            textAlign = TextAlign.End,
            maxLines = 1,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = mono),
        )
        DiscardButton(onDiscard, Modifier.size(40.dp), compact = true)
    }
}

private const val MAX_LABELS = 5
