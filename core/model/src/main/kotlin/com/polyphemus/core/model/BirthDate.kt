package com.polyphemus.core.model

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** Fractional years from [birth] to [on]: whole years by the calendar, then the day count. */
fun ageOn(birth: LocalDate, on: LocalDate): Double {
    val whole = ChronoUnit.YEARS.between(birth, on)
    val last = birth.plusYears(whole)
    val next = birth.plusYears(whole + 1)
    return whole + ChronoUnit.DAYS.between(last, on).toDouble() / ChronoUnit.DAYS.between(last, next)
}

/** ISO `yyyy-MM-dd`; null for anything else. */
fun parseBirthDate(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
