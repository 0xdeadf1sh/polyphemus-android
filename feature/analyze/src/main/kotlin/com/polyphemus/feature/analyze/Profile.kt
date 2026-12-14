package com.polyphemus.feature.analyze

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.polyphemus.analyze.Outcome
import com.polyphemus.analyze.ReportMetrics
import com.polyphemus.analyze.face.Sex
import com.polyphemus.analyze.store.Report
import com.polyphemus.core.design.BirthDateField
import com.polyphemus.core.model.ageOn
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/** What the user has told the app about themselves; the analysis forms start from it. */
data class Profile(val birth: LocalDate? = null, val sex: Sex? = null, val conditions: Map<String, Boolean> = emptyMap())

/** The newest face result's age and sex, for blanks the user asks to fill. */
class LastFace(val age: Double, val sex: Sex)

/** Newest first, as the report store lists them. */
fun lastFace(reports: List<Report>): LastFace? =
    reports.asSequence().filter { it.model == "face" }.mapNotNull { (ReportMetrics.decode(it).outcome as? Outcome.Face)?.result }
        .firstOrNull()?.let { LastFace(it.ageYears, if (it.pFemale >= 0.5) Sex.FEMALE else Sex.MALE) }

/** What a form needs about the person: stored [profile], the [last] result, the photo's date. */
internal class PersonInput(
    val profile: Profile,
    val last: LastFace?,
    val fill: Boolean,
    val onFill: (Boolean) -> Unit,
    val photo: LocalDate,
    val onSave: (Profile) -> Unit,
)

/** One form's birthday and sex; [blank] (Clear all) keeps the last result out of this run. */
@Stable
internal class PersonState(profile: Profile) {
    var birth by mutableStateOf(profile.birth)
    var sex by mutableStateOf(profile.sex)
    var blank by mutableStateOf(false)

    fun filled(last: LastFace?, fill: Boolean): LastFace? = last?.takeIf { fill && !blank }

    fun age(on: LocalDate, last: LastFace?, fill: Boolean): Double? =
        birth?.let { ageOn(it, on) } ?: filled(last, fill)?.age

    fun sexOut(last: LastFace?, fill: Boolean): Sex? = sex ?: filled(last, fill)?.sex

    fun clear() {
        birth = null
        sex = null
        blank = true
    }
}

/** Birthday, the age it gives at the photo, sex, and the switch that fills blanks. */
@Composable
internal fun PersonFields(p: PersonState, photo: LocalDate, last: LastFace?, fill: Boolean, onFill: (Boolean) -> Unit) {
    BirthDateField(p.birth, { p.birth = it }, onClear = { p.birth = null })
    val age = p.age(photo, last, fill)
    val from = p.filled(last, fill)
    val ageText = age?.let { String.format(Locale.ROOT, "%.1f", it) } ?: stringResource(R.string.analyze_sex_unknown)
    Text(stringResource(R.string.analyze_age_at, ageText), style = MaterialTheme.typography.bodyMedium)
    SexChips(p.sex) { p.sex = it }
    if (from != null && (p.birth == null || p.sex == null)) {
        val parts = listOfNotNull(
            from.age.roundToInt().toString().takeIf { p.birth == null },
            stringResource(if (from.sex == Sex.FEMALE) R.string.analyze_sex_f else R.string.analyze_sex_m).takeIf { p.sex == null },
        )
        Text(stringResource(R.string.analyze_from_last, parts.joinToString(SEP)), style = MaterialTheme.typography.labelMedium)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Switch(fill, onFill)
        Text(stringResource(R.string.analyze_fill), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
    }
}
