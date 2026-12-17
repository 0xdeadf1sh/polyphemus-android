package com.polyphemus.app.agent

import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.ModelScore
import com.polyphemus.agent.ModelScores
import com.polyphemus.app.agent.RecordCopy.Companion.stamp
import com.polyphemus.app.settings.SettingsStore
import com.polyphemus.core.model.AdvancedStats
import com.polyphemus.core.model.CgmSourceDescriptor
import com.polyphemus.core.model.InferenceState
import com.polyphemus.core.model.IobCobReadout
import com.polyphemus.core.model.ModelBacktest
import com.polyphemus.core.model.ModelMetrics
import com.polyphemus.core.model.StatsWindow
import com.polyphemus.core.model.TwinSource
import com.polyphemus.core.model.TwinTrait
import com.polyphemus.core.model.TwinVital
import com.polyphemus.data.PolyphemusRepository
import com.polyphemus.link.LinkSecurityState
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

typealias AddTable = (name: String, columns: String, about: String, rows: List<List<Any?>>) -> Unit

/** What the other panels hold, as tables. No key, address, serial or device name is ever read. */
class PanelCopy(
    private val repository: PolyphemusRepository,
    private val stats: suspend (StatsWindow) -> AdvancedStats,
    private val onBoard: suspend () -> IobCobReadout,
    private val models: () -> InferenceState,
    private val backtests: () -> Map<String, ModelBacktest>,
    private val scores: suspend () -> ModelScores?,
    private val zoo: () -> List<String>,
    private val links: () -> List<LinkSecurityState>,
) {
    suspend fun build(groups: Set<DataGroup>, nowMs: Long, add: AddTable) {
        if (DataGroup.ACTIVITY in groups || DataGroup.ROUTES in groups) exercise(groups, add)
        if (DataGroup.STATS in groups) statistics(add)
        if (DataGroup.TWIN in groups) twin(add)
        if (DataGroup.BASAL in groups) basal(add)
        if (DataGroup.MODELS in groups) models(add)
        if (DataGroup.SENSORS in groups) sensors(groups, nowMs, add)
        if (DataGroup.LINK in groups) link(add)
        if (DataGroup.SETTINGS in groups) {
            add("setting", "name value", "only settings changed from their default", settings(repository.allKv(), DataGroup.GLUCOSE in groups))
        }
    }

    private suspend fun exercise(groups: Set<DataGroup>, add: AddTable) {
        val all = repository.observeExerciseSessions().first()
        if (DataGroup.ACTIVITY in groups) {
            add(
                "workout", "id ts kind active_min distance_m kcal note", "recorded workouts",
                all.map {
                    listOf(it.id, stamp(it.startMs, it.tzOffsetMin), it.kind.lowercase(), round(it.activeSec / 60.0), it.distanceM, it.kcal, it.note)
                },
            )
        }
        if (DataGroup.ROUTES in groups) {
            val rows = all.sortedByDescending { it.startMs }.take(ROUTES).flatMap { s ->
                var last = Long.MIN_VALUE
                repository.exerciseTrack(s.id).filter { f ->
                    (last == Long.MIN_VALUE || f.tsMs - last >= FIX_GAP_MS).also { if (it) last = f.tsMs }
                }.map { listOf(s.id, stamp(it.tsMs, s.tzOffsetMin), it.lat, it.lon, it.speedMps) }
            }
            add("route", "workout_id ts lat lon speed_mps", "GPS track, newest $ROUTES workouts", rows)
        }
    }

    private suspend fun statistics(add: AddTable) {
        val all = StatsWindow.entries.map { it to stats(it) }.filter { !it.second.isEmpty }
        add(
            "stat", "days name value", "the app's own figures; shares are percent, glucose mg/dL",
            all.flatMap { (w, s) -> figures(s).map { (k, v) -> listOf(w.days, k, round(v)) } },
        )
        add(
            "typical_day", "days time p5 p25 p50 p75 p95", "glucose by time of day",
            all.flatMap { (w, s) ->
                s.agp.map { listOf(w.days, clock(it.minuteOfDay), round(it.p5), round(it.p25), round(it.p50), round(it.p75), round(it.p95)) }
            },
        )
    }

    private suspend fun twin(add: AddTable) {
        val scans = repository.observeTwinScans().first().filter { it.source != TwinSource.MOCK }
        add(
            "scan", "ts name value unit", "Twin scan estimates from a camera, not diagnoses",
            scans.flatMap { s -> s.outputs.map { (k, v) -> listOf(stamp(s.atMs), k, v, unitOf(k)) } },
        )
        add(
            "scan_edit", "name value unit", "values the user set by hand over the scan",
            repository.observeTwinOverrides().first().map { (k, v) -> listOf(k, v, unitOf(k)) },
        )
    }

    private suspend fun basal(add: AddTable) {
        add(
            "basal_schedule", "time units action_min", "the daily basal plan in use",
            repository.activeBasalDoses().map { listOf(clock(it.timeOfDayMin), it.doseU, it.durationMin) },
        )
        val b = onBoard()
        add("on_board", "ts insulin_u carbs_g", "still acting when this was copied", listOf(listOf(stamp(b.atMs), round(b.iobU), round(b.cobG))))
    }

    private suspend fun models(add: AddTable) {
        val s = models()
        val running = s.running.associateBy { it.modelId }
        val known = (s.metas.map { it.modelId } + running.keys + zoo()).distinct()
        add(
            "model", "id in_use loaded backend params horizon_h average_ms", "forecast models on the phone",
            known.map { id ->
                val meta = s.metas.firstOrNull { it.modelId == id }
                val r = running[id]
                listOf(
                    id, flag(r?.selected == true), flag(r?.loaded == true), r?.backend?.name?.lowercase(), meta?.paramCount,
                    meta?.predictionHorizonHours, s.telemetry.firstOrNull { it.modelId == id }?.let { round(it.avgInferenceMs) },
                )
            },
        )
        add(
            "backtest", SCORE_COLUMNS, "one model on past days; recall and precision of lows and highs in percent, errors in mg/dL",
            backtests().flatMap { (id, b) -> (b as? ModelBacktest.Done)?.let { scoresOf(id, it.metrics) }.orEmpty() }.map(::row),
        )
        add(
            "comparison", SCORE_COLUMNS, "as backtest, all models on the same forecasts; only here may models be set against each other",
            scores()?.rows.orEmpty().map(::row),
        )
        add(
            "adapter", "ts model name attached trained_on error_before error_after improved guard", "fine-tunes fitted on the phone",
            repository.observeLoras().first().map {
                listOf(
                    stamp(it.createdAtMs), it.modelId, it.name, flag(it.attached), it.nTrain, it.holdoutBefore, it.holdoutAfter,
                    flag(it.improved), it.guardVerdict.lowercase(),
                )
            },
        )
    }

    private suspend fun sensors(groups: Set<DataGroup>, nowMs: Long, add: AddTable) {
        val active = repository.observeActiveSources().first().associateBy { it.id }
        val all = repository.observeSources().first()
        val main = repository.authoritativeSourceId()
        add(
            "sensor", "sensor vendor model main active warmup_min first last readings measured", "every CGM sensor; main is the one in charge",
            all.map { d ->
                val span = repository.readingExtent(d.id)
                val n = repository.readingCounts(d.id)
                listOf(
                    label(d), d.vendorId, d.sensorModelId, flag(d.id == main), flag(d.id in active), d.warmupWindowMin,
                    span?.let { stamp(it.oldestMs) }, span?.let { stamp(it.newestMs) }, n.total, n.measured,
                )
            },
        )
        val mayReadGlucose = DataGroup.GLUCOSE in groups
        val columns = "sensor ts rssi_dbm quality age_min flag" + if (mayReadGlucose) " mgdl trend_mgdl_min" else ""
        add(
            "signal", columns, "each packet received, last $RAW_DAYS days",
            all.flatMap { d -> packets(d, nowMs, mayReadGlucose) },
        )
    }

    private suspend fun packets(d: CgmSourceDescriptor, nowMs: Long, glucose: Boolean): List<List<Any?>> =
        repository.rawSamplesInRange(d.id, nowMs - RAW_DAYS * DAY_MS, nowMs).takeLast(PACKETS).map {
            listOf(label(d), stamp(it.rxWallMs, it.tzOffsetMin), it.rssi, it.quality, it.minFromStart, it.flag.name.lowercase()) +
                if (glucose) listOf(it.bgMgdl, it.trendTenthsPerMin?.let { t -> t / 10.0 }) else emptyList()
        }

    private fun link(add: AddTable) = add(
        "linked_device", "device phase bonded rssi_dbm last_sent", "computers the phone shows its data on",
        links().mapIndexed { i, l -> listOf(i + 1, l.phase.name.lowercase(), flag(l.bonded), l.rssiDbm, l.lastPushMs?.let { stamp(it) }) },
    )

    companion object {
        private const val DAY_MS = 86_400_000L
        private const val RAW_DAYS = 7
        private const val PACKETS = 12_000
        private const val ROUTES = 50
        private const val FIX_GAP_MS = 10_000L
        private const val SCORE_COLUMNS = "model horizon_min n rmse rmse_unchanged mard cover90_percent width90 " +
            "low_recall low_precision lows high_recall high_precision highs"

        /** The horizons with enough forecasts to say something. */
        fun scoresOf(model: String, m: ModelMetrics): List<ModelScore> = m.suite.horizons.filter { it.sufficient }.map { h ->
            fun known(v: Double?) = v?.takeIf { it.isFinite() }
            ModelScore(
                model = model, horizonMin = h.horizonMin, n = h.n,
                rmse = known(h.medianLine.rmsePoint), rmseUnchanged = known(h.rmsePersistPoint), mard = known(h.medianLine.mard),
                cover90 = known(h.bandCov90), width90 = known(h.bandWidth90),
                lowRecall = known(h.hypo.recall), lowPrecision = known(h.hypo.precision), lows = h.hypo.nTrue,
                highRecall = known(h.hyper.recall), highPrecision = known(h.hyper.precision), highs = h.hyper.nTrue,
            )
        }

        private fun row(s: ModelScore): List<Any?> {
            fun percent(v: Double?) = v?.let { round(it * 100) }
            return listOf(
                s.model, s.horizonMin, s.n, s.rmse?.let(::round), s.rmseUnchanged?.let(::round), s.mard?.let(::round),
                percent(s.cover90), s.width90?.let(::round), percent(s.lowRecall), percent(s.lowPrecision), s.lows,
                percent(s.highRecall), percent(s.highPrecision), s.highs,
            )
        }

        private val PLAIN =Regex("""[\w .,:+-]{1,60}""")

        /** Thresholds, targets and the calculator, which say nothing without glucose. */
        private val GLUCOSE_KEYS = listOf("alarm.", "calc.", "graph.", "stats.", "inference.")

        /** The export's own allowlist; a value that could be a path or an address is left out. */
        fun settings(kv: Map<String, String>, glucose: Boolean = true): List<List<Any?>> = kv
            .filter { (k, v) -> SettingsStore.isConfigKey(k) && PLAIN.matches(v) && (glucose || GLUCOSE_KEYS.none(k::startsWith)) }
            .toSortedMap().map { (k, v) -> listOf(k, v) }

        /** The sensor's counter: its name can hold the serial. */
        fun label(d: CgmSourceDescriptor): String = d.ordinalLabel()

        fun figures(s: AdvancedStats): List<Pair<String, Double>> = listOf(
            "readings" to s.nSamples.toDouble(),
            "in_range" to s.tir * 100, "below_range" to s.tbr * 100, "above_range" to s.tar * 100,
            "very_low" to s.subBands.veryLow * 100, "very_high" to s.subBands.veryHigh * 100,
            "mean" to s.meanBg, "sd" to s.sd, "cv_percent" to s.cv, "gmi_percent" to s.gmi, "gri" to s.gri,
            "lbgi" to s.lbgi, "hbgi" to s.hbgi, "adrr" to s.adrr, "mage" to s.mage, "modd" to s.modd,
            "conga1" to s.conga1, "conga2" to s.conga2, "conga4" to s.conga4, "j_index" to s.jIndex, "m_value" to s.mValue,
            "grade" to s.grade.grade, "sd_of_daily_means" to s.dtdSd,
            "low_episodes" to s.hypoEpisodes.count.toDouble(), "low_episode_mean_min" to s.hypoEpisodes.meanDurationMs / 60_000,
            "high_episodes" to s.hyperEpisodes.count.toDouble(), "high_episode_mean_min" to s.hyperEpisodes.meanDurationMs / 60_000,
        )

        private fun unitOf(key: String): String =
            TwinTrait.forKey(key)?.unit ?: TwinVital.entries.firstOrNull { it.key == key }?.unit ?: if (key.endsWith("_conf")) "confidence 0-1" else ""

        private fun clock(min: Int) = "%02d:%02d".format(java.util.Locale.ROOT, min / 60, min % 60)
        private fun flag(on: Boolean) = if (on) 1 else 0
        private fun round(v: Double): Double? = if (v.isFinite()) (v * 100).roundToInt() / 100.0 else null
    }
}
