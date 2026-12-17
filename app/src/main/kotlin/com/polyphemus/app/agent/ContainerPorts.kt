package com.polyphemus.app.agent

import android.content.Context
import com.polyphemus.agent.Card
import com.polyphemus.agent.DataGroup
import com.polyphemus.agent.DrawLook
import com.polyphemus.agent.Drawn
import com.polyphemus.agent.ModelScores
import com.polyphemus.agent.chat.MediaRef
import com.polyphemus.analyze.store.CaptureStore
import com.polyphemus.app.di.AppContainer
import com.polyphemus.calc.AdviceResult
import com.polyphemus.core.i18n.localized
import com.polyphemus.core.i18n.resolve
import com.polyphemus.core.model.AlarmFanEdges
import com.polyphemus.core.model.GiChip
import com.polyphemus.core.model.MeasurementType
import com.polyphemus.core.model.ModelPrediction
import com.polyphemus.core.model.ReadingFlag
import com.polyphemus.core.model.ReadingProvenance
import com.polyphemus.core.model.SensitivityEstimate
import com.polyphemus.core.model.TargetRange
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The toolbox's view of the running app. */
class ContainerPorts(
    private val container: AppContainer,
    private val context: Context,
    private val keep: suspend (ByteArray) -> MediaRef,
    private val note: suspend (String) -> Unit,
) : AgentPorts {
    override fun forecast(): ModelPrediction? = container.inferenceState.value.selectedPrediction

    /** The calculator's rails and settings. Never published to its screen, where Accept logs it. */
    override suspend fun doseAdvice(carbsG: Double): Card.Dose {
        val ready = container.computeBolusAdvice(carbsG, GiChip.MIXED.gi)
        val at = ready.computedAtMs
        return when (val r = ready.result) {
            is AdviceResult.Recommended -> Card.Dose(
                units = r.best.doseU,
                rescueCarbsG = r.rescueCarbsG,
                carbsG = carbsG,
                lines = (r.railNotes + r.card.confirmationReasons).distinct().map { it.resolve(context) },
                atMs = at,
            )
            is AdviceResult.Refused -> Card.Dose(null, null, carbsG, r.reasons.map { it.resolve(context) }, at)
        }
    }

    override suspend fun picture(id: String, groups: Set<DataGroup>): ByteArray? {
        if (DataGroup.PHOTOS in groups) {
            val store = container.captureStore.also { it.load() }
            store.items.value?.firstOrNull { it.id == id }?.let { c ->
                val bitmap = store.image(c, MAX_SIDE) ?: return null
                return try { CaptureStore.encode(bitmap, QUALITY) } finally { bitmap.recycle() }
            }
        }
        if (DataGroup.REPORTS in groups) {
            val store = container.reportStore.also { it.load() }
            if (store.items.value.orEmpty().any { it.id == id }) return store.thumb(id)
        }
        return null
    }

    override suspend fun keepPicture(jpeg: ByteArray): MediaRef = keep(jpeg)

    override suspend fun addNote(text: String) = note(text)

    override suspend fun draw(d: Card.Drawing): Drawn = container.drawEngine.render(d, DrawLook.paper(h24 = true), TRIAL_WIDTH)

    override fun nowMs(): Long = System.currentTimeMillis()

    override suspend fun span(fromMs: Long, toMs: Long, exercise: Boolean): RecordSpan {
        val repository = container.repository
        // What was logged shortly before still acts inside the span.
        val early = fromMs - Reviews.ACTS_MS
        return RecordSpan(
            fromMs = fromMs,
            toMs = toMs,
            glucose = repository.samplesInRange(fromMs, toMs).mapNotNull { s ->
                val mgdl = s.bgMgdl?.takeIf { s.bgProvenance == ReadingProvenance.MEASURED && s.bgFlag != ReadingFlag.WARMUP } ?: return@mapNotNull null
                RecordSpan.Reading(s.ts, mgdl.toDouble(), s.bgSource, s.tzOffsetMin)
            },
            meals = repository.loggedMealsInRange(early, toMs).map { RecordSpan.Meal(it.tsMs, it.grams, it.note.orEmpty(), it.tzOffsetMin) },
            shots = repository.loggedDosesInRange(early, toMs).map { RecordSpan.Shot(it.tsMs, it.units, it.kind, it.tzOffsetMin) },
            bouts = if (!exercise) null else repository.loggedExerciseInRange(early, toMs).map {
                RecordSpan.Bout(it.tsMs, it.tsMs + (it.durationMin * Reviews.MIN_MS).toLong(), it.kind.lowercase(), it.tzOffsetMin)
            },
        )
    }

    override suspend fun forecastAt(ms: Long): ModelPrediction? = container.forecastAt(ms)

    override suspend fun scores(): ModelScores? = container.modelScores()

    override fun modelIds(): List<String> = container.forecasterIds()

    override fun modelInUse(): String? = container.inferenceState.value.selectedModelId

    override suspend fun forecastBy(model: String): ModelPrediction? = container.previewForecast(model)

    override fun alarmEdges(): AlarmFanEdges? = container.alarmFanEdges

    override suspend fun alarmLimits(): IntRange = container.settingsStore.run { alarmLow.first()..alarmHigh.first() }

    override suspend fun analysisServer(tool: String, args: Map<String, String>): JsonObject =
        container.mcpClient.call(tool, JsonObject(args.mapValues { JsonPrimitive(it.value) }))

    override suspend fun photoKind(id: String): String? = container.photoRuns.photo(id)?.kind?.id

    override suspend fun reportOf(photo: String): List<List<Any?>>? =
        container.photoRuns.report(photo)?.let(RecordCopy::reportRows)?.takeIf { it.isNotEmpty() }

    override suspend fun analyze(photo: String): Analyzed = container.photoRuns.run(photo)

    override suspend fun autoAnalyze(): Boolean = container.settingsStore.agentPrefs.first().autoAnalyze

    override suspend fun probe(): SensitivityEstimate? = container.sensitivityNow()

    override suspend fun target(): TargetRange = container.statsRepository.currentTargetRange()

    override fun term(t: Term, vararg with: Any): String = context.localized().getString(t.id, *with)

    companion object {
        /** What Gemma's vision encoder can use; more only costs upload time. */
        const val MAX_SIDE = 1_024
        const val QUALITY = 88

        /** About what a card has on a phone, in dp. */
        private const val TRIAL_WIDTH = 340

        /** Saves a draft the user has checked; false when a value is out of range. */
        suspend fun saveDraft(container: AppContainer, d: Card.Draft): Boolean {
            // The time the user told it, which the card shows; not the time of the tap.
            val told = minOf(d.atMs, System.currentTimeMillis())
            if (d.kind == com.polyphemus.agent.AgentTools.MEAL) {
                if (d.value <= 0.0 || d.value > Toolbox.MAX_CARBS) return false
                container.logCarb(d.value, GiChip.MIXED.gi, d.label.ifBlank { null }, atMs = told)
                return true
            }
            val type = MeasurementType.forKey(d.kind) ?: return false
            val canonical = Toolbox.canonical(type, d.value)
            val second = d.value2.takeIf { type.usesValue2 }
            if (type.refusal(canonical, second) != null) return false
            // Sleep is stored at bedtime; a draft has only the hours, so it ends when it was told.
            val at = if (type == MeasurementType.SLEEP) told - (canonical * 60_000).toLong() else told
            container.logMeasurement(type, at, canonical, second, d.label.ifBlank { null }, null)
            return true
        }
    }
}
