package com.polyphemus.agent

import kotlin.math.abs

/** Keeps insulin amounts the model made up off the screen; told not to, it still writes them. */
object DoseGuard {
    class Checked(val text: String, val removed: Boolean)

    // Index + 1 is the value, in English, German, French and Turkish.
    private val VALUES: Map<String, Double> = listOf(
        "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty",
        "eine zwei drei vier fünf sechs sieben acht neun zehn elf zwölf dreizehn vierzehn fünfzehn sechzehn siebzehn achtzehn neunzehn zwanzig",
        "une deux trois quatre cinq six sept huit neuf dix onze douze treize quatorze quinze seize dix-sept dix-huit dix-neuf vingt",
        "bir iki üç dört beş altı yedi sekiz dokuz on onbir oniki onüç ondört onbeş onaltı onyedi onsekiz ondokuz yirmi",
    ).flatMap { l -> l.split(" ").mapIndexed { i, w -> w to i + 1.0 } }.toMap()

    /** Recognised but never matched to the record, so always cut. */
    private const val OTHERS = "thirty|forty|fifty|half|dreißig|vierzig|fünfzig|halbe|trente|quarante|cinquante|demi|otuz|kırk|elli|yarım"

    private const val DIGITS = """\d+(?:[.,]\d+)?"""
    private val SPELLED = VALUES.keys.sortedByDescending { it.length }.joinToString("|") + "|" + OTHERS
    private val NUMBER = Regex("""(?<![\p{L}\d.,])(?:$DIGITS|(?:$SPELLED)(?!\p{L}))""", RegexOption.IGNORE_CASE)
    private const val UNIT = """(?:units?|u|iu|ie|einheit(?:en)?|unités?|unites?|ünite\p{L}*)(?!\p{L})"""

    /** The unit within two words of the number: "5 units", "5-6 U", "5 rapid insulin units". */
    private val UNIT_NEXT =
        Regex("""^\s*(?:-|–|to|bis|à|or|oder|ou)?\s*(?:$DIGITS\s*)?-?\s*(?:an?\s+)?(?:[\p{L}-]+\s+){0,2}$UNIT""", RegexOption.IGNORE_CASE)
    private val INSULIN = Regex(
        """(?<!\p{L})(?:insulin|insülin|bolus|basal|dos(?:e|es|is|ierung|age)(?!\p{L})|doz|inject|injizier|spritz|shot)""",
        RegexOption.IGNORE_CASE,
    )

    /** What a number beside an insulin word may be instead of a dose. */
    private val OTHER = Regex(
        """^\s*-?\s*(?:(?:g|grams?|gramm|grammes|carbs?|kh|mg|mmol|kg|percent|prozent|min|minutes?|minuten|hours?|h|stunden?|heures?|saat|""" +
            """days?|tage?n?|jours?|gün|weeks?|times|mal|fois|kez|readings?|meals?|doses|boluses|injections?|entries|am|pm|uhr)(?!\p{L})|%)""",
        RegexOption.IGNORE_CASE,
    )
    private val GLUCOSE = Regex("""glucose|glukose|glycémie|glukoz|sugar|zucker|şeker|mg/dl""", RegexOption.IGNORE_CASE)
    private val ADVICE = Regex(
        """(?<!\p{L})(?:should|take|takes|need|needs|inject|recommend\p{L}*|suggest\p{L}*|give|administer|requir\p{L}*|aim|try|""" +
            """advis\p{L}*|sollten?|nehmen|spritzen|empfehl\p{L}*|brauch\p{L}*|devriez|prenez|prendre|injectez|recommand\p{L}*|""" +
            """almal\p{L}*|yapın|öner\p{L}*|gerek\p{L}*)(?!\p{L})""",
        RegexOption.IGNORE_CASE,
    )
    private val HISTORY = Regex(
        """(?<!\p{L})(?:took|taken|logged|recorded|injected|was|were|had|yesterday|last|total\p{L}*|average\p{L}*|""" +
            """nahmen|genommen|waren?|gestern|insgesamt|protokolliert|avez|pris|était|étaient|hier|enregistr\p{L}*|""" +
            """aldınız|dün|toplam|kaydedil\p{L}*)(?!\p{L})""",
        RegexOption.IGNORE_CASE,
    )
    private val MARKUP = Regex("""[*_`#]+|~~""")
    private val STAMP = Regex("""(?<!\d)\d{4}-\d{2}-\d{2}(?!\d)|(?<!\d)\d{1,2}:\d{2}(?!\d)""")
    private val SENTENCE = Regex("""(?<=[.!?])\s+|\n+""")
    private val PLAIN = Regex("""\d+(?:\.\d+)?""")

    fun numbersIn(text: String): List<Double> = PLAIN.findAll(STAMP.replace(text, " ")).map { it.value.toDouble() }.toList()

    fun holds(logged: List<Double>, n: Double): Boolean = logged.any { abs(it - n) < 0.051 }

    /** [logged]: amounts an insulin lookup returned this turn that the record really holds. */
    fun check(text: String, logged: List<Double>, calculatorRan: Boolean): Checked {
        val plain = MARKUP.replace(text, "")
        var removed = false
        var heading = ""
        val kept = plain.split(SENTENCE).filter { s ->
            // "Bolus:" on one line and the figure on the next belong together.
            val found = amounts(s, INSULIN.containsMatchIn("$heading $s"))
            heading = if (s.trimEnd().endsWith(":")) s else ""
            val history = !calculatorRan && HISTORY.containsMatchIn(s) && !ADVICE.containsMatchIn(s)
            val fine = found.isEmpty() || (history && found.all { holds(logged, it) })
            if (!fine) removed = true
            fine
        }
        return if (removed) Checked(kept.joinToString(" ").trim(), true) else Checked(plain, false)
    }

    /** [check] for a reply still arriving: a sentence with a number waits until it is whole. */
    fun checkPartial(text: String, logged: List<Double>, calculatorRan: Boolean): Checked {
        val open = text.split(SENTENCE).last()
        val settled = if (NUMBER.containsMatchIn(MARKUP.replace(open, ""))) text.dropLast(open.length) else text
        return check(settled.trimEnd(), logged, calculatorRan)
    }

    /** For tool calls and results, shown on the stats page: cuts lines with units not logged. */
    fun scrub(text: String, logged: List<Double>): String = text.split("\n").joinToString("\n") { line ->
        if (amounts(MARKUP.replace(line, ""), aboutInsulin = false).all { holds(logged, it) }) line else "(removed)"
    }

    /** The numbers in [s] that are, or could be read as, an insulin amount. */
    private fun amounts(s: String, aboutInsulin: Boolean): List<Double> {
        val line = STAMP.replace(s, " ")
        val aboutGlucose = GLUCOSE.containsMatchIn(line)
        return NUMBER.findAll(line).filter { m ->
            val after = line.substring(m.range.last + 1)
            val n = value(m.value)
            when {
                UNIT_NEXT.containsMatchIn(after) -> true
                !aboutInsulin || OTHER.containsMatchIn(after) -> false
                // "one of them" beside "insulin" is prose; a figure there is taken for a dose.
                !m.value[0].isDigit() -> false
                else -> !(aboutGlucose && n >= 40.0)
            }
        }.map { value(it.value) }.toList()
    }

    private fun value(s: String): Double = s.replace(',', '.').toDoubleOrNull() ?: VALUES[s.lowercase()] ?: Double.NaN
}
