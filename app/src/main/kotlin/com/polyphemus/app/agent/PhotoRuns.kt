package com.polyphemus.app.agent

import android.content.Context
import com.polyphemus.analyze.AnalyzeKeys
import com.polyphemus.analyze.Fail
import com.polyphemus.analyze.face.FaceCovariates
import com.polyphemus.analyze.face.Sex
import com.polyphemus.analyze.specialist.SkinMeta
import com.polyphemus.analyze.store.Capture
import com.polyphemus.analyze.store.CaptureKind
import com.polyphemus.analyze.store.Report
import com.polyphemus.app.di.AppContainer
import com.polyphemus.core.i18n.localized
import com.polyphemus.core.model.TwinTrait
import com.polyphemus.core.model.ageOn
import com.polyphemus.feature.analyze.AnalyzeGate
import com.polyphemus.feature.analyze.Profile
import com.polyphemus.feature.analyze.blockReason
import com.polyphemus.feature.analyze.failText
import com.polyphemus.feature.analyze.lastFace
import com.polyphemus.fhe.Fhe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Sends a stored photo through the encrypted analysis, with what the profile says. */
class PhotoRuns(private val container: AppContainer, private val context: Context) {
    /** The photos that have a report. */
    val reported: Flow<Set<String>> = container.reportStore.items.map { all -> all.orEmpty().mapTo(HashSet()) { it.capture } }

    suspend fun photo(id: String): Capture? {
        val store = container.captureStore.also { it.load() }
        return store.items.value?.firstOrNull { it.id == id }
    }

    suspend fun report(photo: String): Report? {
        val store = container.reportStore.also { it.load() }
        return store.items.value?.firstOrNull { it.capture == photo }
    }

    /** Never makes or uploads keys: that is a large transfer the user starts in Settings. */
    suspend fun run(id: String): Analyzed {
        val ctl = container.analyzeController
        val photo = photo(id) ?: return failed(Fail.INTERNAL)
        if (ctl.state.value.busy) return failed(Fail.TOO_MANY)
        val known = report(id)?.id
        ctl.refresh()
        withTimeoutOrNull(WAIT_MS) { ctl.state.first { !it.busy } } ?: return failed(Fail.SLOW)
        val ready = ctl.state.value
        ready.error?.let { return failed(it.kind) }
        blockReason(ready, gate(), photo.kind)?.let { return failed(it) }
        if (ready.jobsLeft == 0) return failed(Fail.NO_JOBS)
        val image = runCatching { container.captureStore.photo(photo) }.getOrNull() ?: return failed(Fail.INTERNAL)
        val who = profileOf(container.birthDate.first(), container.twinOverrides.first(), container.knownConditions.first())
        val last = if (container.analyzeFillFromLast.first()) lastFace(container.reportStore.items.value.orEmpty()) else null
        val taken = Instant.ofEpochMilli(photo.takenAt).atZone(ZoneId.systemDefault()).toLocalDate()
        val age = (who.birth?.let { ageOn(it, taken) } ?: last?.age)?.takeIf { it in FaceCovariates.AGE_RANGE }
        val sex = who.sex ?: last?.sex
        if (photo.kind == CaptureKind.FACE) {
            val revealed = who.conditions.filterKeys { it in ready.revealable }
            ctl.runFace(image, FaceCovariates(age, sex, photo.captureDate(), revealed), id)
        } else {
            val skin = if (photo.kind == CaptureKind.SKIN) SkinMeta(age, sex) else null
            ctl.runSpecialist(photo.kind.model, image, photo.kind.modality, skin, id)
        }
        val after = withTimeoutOrNull(WAIT_MS) { ctl.state.first { !it.busy } } ?: return Analyzed.Pending
        report(id)?.takeIf { it.id != known }?.let { return Analyzed.Done(RecordCopy.reportRows(it)) }
        return after.error?.let { failed(it.kind) } ?: Analyzed.Pending
    }

    /** Whether the agent is offered the analysis at all; the server is not asked. */
    suspend fun offered(): Boolean {
        val g = gate()
        // Asked of the store: the controller reads its own state only a moment after it is made.
        return g.enabled && !g.offline && g.serverSet && Fhe.available && container.tokenStore.get(AnalyzeKeys.TOKEN_ID) != null
    }

    private suspend fun gate(): AnalyzeGate {
        val ss = container.settingsStore
        return AnalyzeGate(ss.analyze.first(), ss.currentOffline(), ss.analyzeUrl.first(), ss.analyzeCleartext.first())
    }

    private fun failed(why: Fail) = Analyzed.Failed(context.localized().getString(failText(why)))

    companion object {
        private const val WAIT_MS = 4 * 60_000L

        fun profileOf(birth: LocalDate?, twin: Map<String, Double>, conditions: Map<String, Boolean>): Profile {
            val sex = twin[TwinTrait.SEX.key]?.let { if (it > 0.5) Sex.MALE else if (it < 0.5) Sex.FEMALE else null }
            return Profile(birth, sex, conditions)
        }
    }
}
