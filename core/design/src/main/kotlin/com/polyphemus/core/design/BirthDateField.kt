package com.polyphemus.core.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val DAY_MS = 86_400_000L

/** A birthday picked on a calendar; [onClear] null hides the clear button. */
@Composable
fun BirthDateField(
    value: LocalDate?,
    onPick: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
    onClear: (() -> Unit)? = null,
) {
    var picking by remember { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    val fmt = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { picking = true }) {
            Text(value?.format(fmt) ?: stringResource(R.string.design_birthday_set))
        }
        if (value != null && onClear != null) TextButton(onClick = onClear) { Text(stringResource(R.string.design_clear)) }
    }
    if (picking) BirthDateDialog(value, onDismiss = { picking = false }) { onPick(it) }
}

/** The calendar alone; opens on [value], else 30 years back; no day after today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BirthDateDialog(value: LocalDate?, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val today = LocalDate.now().toEpochDay()
    // The picker speaks UTC midnight, so an epoch day maps to it exactly.
    val state = rememberDatePickerState(
        initialSelectedDateMillis = value?.toEpochDay()?.times(DAY_MS),
        initialDisplayedMonthMillis = (value ?: LocalDate.now().minusYears(30)).toEpochDay() * DAY_MS,
        yearRange = LocalDate.now().year - 120..LocalDate.now().year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis / DAY_MS <= today
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            val picked = state.selectedDateMillis
            TextButton(
                enabled = picked != null,
                onClick = {
                    if (picked != null) onPick(LocalDate.ofEpochDay(picked / DAY_MS))
                    onDismiss()
                },
            ) { Text(stringResource(R.string.design_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.design_cancel)) } },
    ) {
        DatePicker(state, title = { Text(stringResource(R.string.design_birthday), Modifier.padding(start = 24.dp, end = 12.dp, top = 16.dp)) })
    }
}
