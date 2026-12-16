package com.polyphemus.agent

import java.time.LocalDate

/** What can be typed after a slash. [example] shows how; only [asks] reach the server. */
enum class Command(val example: String, val diabetic: Boolean = false, val asks: Boolean = false) {
    COMPACT("/compact", asks = true),
    CLEAR("/clear"),
    NEW("/new"),
    RENAME("/rename Sleep"),
    RETRY("/retry", asks = true),
    COPY("/copy"),
    NOTE("/note I run on Mondays"),
    STATS("/stats"),
    REPORT("/report 7", asks = true),
    MEAL("/meal 45 pasta"),
    WEIGHT("/weight 72.5"),
    SLEEP("/sleep 7.5"),
    BP("/bp 120/80"),
    DOSE("/dose 45", diabetic = true),
    FORECAST("/forecast", diabetic = true),
    DAY("/day 2026-12-15", diabetic = true),
    BASAL("/basal", diabetic = true);

    val word: String get() = name.lowercase()

    companion object {
        private const val DEFAULT_DAYS = 7
        private val DAYS = 2..90
        private const val MAX_NAME = 60
        private val NUMBER = Regex("""(\d+(?:[.,]\d+)?)\s*(?:g(?![\p{L}]))?\s*(.*)""")
        private val PAIR = Regex("""(\d{2,3})\s*[/ ]\s*(\d{2,3})""")
        private val SPACE = Regex("""\s+""")

        fun offered(diabetic: Boolean): List<Command> = entries.filter { diabetic || !it.diabetic }

        /** Those [text] could still become; the one it names once a space follows. */
        fun matching(text: String, diabetic: Boolean): List<Command> {
            if (!text.startsWith("/")) return emptyList()
            val word = text.drop(1).substringBefore(' ').lowercase()
            return offered(diabetic).filter { if (' ' in text) it.word == word else it.word.startsWith(word) }
        }

        /** Null unless [text] starts with a slash. */
        fun read(text: String, diabetic: Boolean, today: LocalDate): Typed? {
            val line = text.trim()
            if (!line.startsWith("/")) return null
            val parts = line.drop(1).split(SPACE, limit = 2)
            val command = offered(diabetic).firstOrNull { it.word == parts[0].lowercase() } ?: return Typed.Unknown
            return command.filled(parts.getOrNull(1)?.trim().orEmpty(), today) ?: Typed.Unfit(command)
        }

        private fun Command.filled(rest: String, today: LocalDate): Typed.Run? = when (this) {
            NEW -> Typed.Run(this, rest.take(MAX_NAME))
            RENAME -> rest.take(MAX_NAME).takeIf { it.isNotEmpty() }?.let { Typed.Run(this, it) }
            NOTE -> rest.take(AgentNote.MAX_CHARS).takeIf { it.isNotEmpty() }?.let { Typed.Run(this, it) }
            MEAL -> NUMBER.matchEntire(rest)?.let { Typed.Run(this, it.groupValues[2], number(it.groupValues[1])) }
            WEIGHT, SLEEP, DOSE ->
                NUMBER.matchEntire(rest)?.takeIf { it.groupValues[2].isEmpty() }?.let { Typed.Run(this, value = number(it.groupValues[1])) }
            BP -> PAIR.matchEntire(rest)?.let { Typed.Run(this, value = number(it.groupValues[1]), second = number(it.groupValues[2])) }
            REPORT -> (if (rest.isEmpty()) DEFAULT_DAYS else rest.toIntOrNull())?.takeIf { it in DAYS }
                ?.let { Typed.Run(this, value = it.toDouble()) }
            DAY -> day(rest, today)?.let { Typed.Run(this, it.toString()) }
            COMPACT, CLEAR, RETRY, COPY, STATS, FORECAST, BASAL -> if (rest.isEmpty()) Typed.Run(this) else null
        }

        private fun number(s: String): Double = s.replace(',', '.').toDouble()

        /** A date, or how many days ago; nothing is today. */
        private fun day(rest: String, today: LocalDate): LocalDate? =
            if (rest.isEmpty()) today
            else rest.toLongOrNull()?.takeIf { it in 0..3_650 }?.let(today::minusDays)
                ?: runCatching { LocalDate.parse(rest) }.getOrNull()?.takeIf { !it.isAfter(today) }
    }
}

/** A line that starts with a slash, as far as it can be carried out. */
sealed interface Typed {
    data object Unknown : Typed

    /** What follows the command is missing or makes no sense. */
    data class Unfit(val command: Command) : Typed
    data class Run(val command: Command, val text: String = "", val value: Double? = null, val second: Double? = null) : Typed
}
