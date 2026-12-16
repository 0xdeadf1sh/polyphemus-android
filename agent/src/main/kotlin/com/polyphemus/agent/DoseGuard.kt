package com.polyphemus.agent

import kotlin.math.abs

/** Keeps insulin amounts the model made up off the screen; told not to, it still writes them. */
object DoseGuard {
    /** [quote]: the calculator's dose that [text] repeats. */
    class Checked(val text: String, val removed: Boolean, val quote: Quote? = null)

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
        """^\s*(?:(?:-|–|to|bis|à)\s*-?$DIGITS)?\s*-?\s*""" +
            """(?:(?:g|grams?|gramm|grammes|carbs?|kh|mg|mmol|kg|percent|prozent|min|minutes?|minuten|hours?|h|stunden?|heures?|saat|""" +
            """days?|tage?n?|jours?|gün|weeks?|times|mal|fois|kez|readings?|meals?|doses|boluses|injections?|entries|am|pm|uhr|""" +
            """lows?|highs?|nights?|nächten?|nuits?|gece|(?:insulin\s+)?corrections?|korrekturen|düzeltme|windows?)(?!\p{L})|%)""",
        RegexOption.IGNORE_CASE,
    )

    /** A sensitivity or a drift, whose spread may be told as two bare numbers. */
    private val RATE = Regex("""mg/dl\s*(?:per|/|pro|par|an|başına)""", RegexOption.IGNORE_CASE)
    private val SPAN = Regex(
        """(?<!\p{L})(?:between|from|zwischen|von|entre|de)\s+-?$DIGITS\s+(?:and|to|und|bis|et|à)\s+-?$DIGITS(?![.,]?\d)""",
        RegexOption.IGNORE_CASE,
    )

    /** "One unit lowers you by 40 mg/dL" states a sensitivity, not a dose. */
    private val LOWERS = Regex(
        """^\s*(?:units?|u|einheit|unité|ünite)\s+(?:(?:of\s+|d['’])?(?:rapid\s+)?ins[uü]lin\p{L}*\s+)?""" +
            """(?:lower|drop|reduc|bring|senk|baisse|abaisse|fait baisser|düşür)""",
        RegexOption.IGNORE_CASE,
    )

    private val CALCULATOR = Regex(
        """(?<!\p{L})(?:calculat|rechner|berechn|calcul|hesap|result|ergebnis|résultat|sonuç|card|karte|carte|kart)""",
        RegexOption.IGNORE_CASE,
    )
    private val END = Regex("""^\s*(?:[.,;:!?)]|$)""")

    /** Words that make one dose into several. */
    private val STACKED = Regex(
        """(?<!\p{L})(?:another|again|additional\p{L}*|extra|more(?!\s+than)|twice|doubl\p{L}*|second|every|each|""" +
            """nochmals?|erneut|weitere\p{L}*|zusätzlich\p{L}*|doppelt\p{L}*|jede\p{L}*|encore|supplémentaire\p{L}*|deux fois|chaque|""" +
            """tekrar|ek|daha|iki kat\p{L}*|her)(?!\p{L})|\d\s*[x×]""",
        RegexOption.IGNORE_CASE,
    )
    private val GRAMS = Regex("""(?<![\d.,])($DIGITS)\s*-?\s*(?:g|grams?|gramm|grammes|gram|kh)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val GLUCOSE = Regex("""glucose|glukose|glycémie|glukoz|sugar|zucker|şeker|mg/dl""", RegexOption.IGNORE_CASE)
    private val ADVICE = Regex(
        """(?<!\p{L})(?:should|take|takes|need|needs|inject|recommend\p{L}*|suggest\p{L}*|give|administer|requir\p{L}*|aim|try|""" +
            """advis\p{L}*|sollten?|nehmen|spritzen|empfehl\p{L}*|brauch\p{L}*|devriez|prenez|prendre|injectez|recommand\p{L}*|""" +
            """almal\p{L}*|yapın|öner\p{L}*|gerek\p{L}*)(?!\p{L})""",
        RegexOption.IGNORE_CASE,
    )
    private val HISTORY = Regex(
        """(?<!\p{L})(?:took|taken|logged|recorded|injected|bolused|was|were|had|yesterday|last|total\p{L}*|average\p{L}*|""" +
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
    fun check(text: String, logged: List<Double>, calculatorRan: Boolean, quotes: Quotes = Quotes.NONE): Checked {
        val plain = MARKUP.replace(text, "")
        var removed = false
        var quoted = false
        val kept = sentences(plain, quotes.all).filter { s ->
            val found = s.amounts.map { it.value }
            val past = HISTORY.containsMatchIn(s.text) && !ADVICE.containsMatchIn(s.text)
            val repeats = quotes.current != null && repeats(s.text, found, quotes.current, past, logged, again = quoted)
            // A logged amount must not be passed off as what the calculator said.
            val history = !calculatorRan && past && !(quotes.all.isNotEmpty() && CALCULATOR.containsMatchIn(s.text))
            val fine = found.isEmpty() || repeats || (history && found.all { holds(logged, it) })
            if (repeats) quoted = true
            if (!fine) removed = true
            fine
        }
        return Checked(if (removed) joined(kept) else plain, removed, quotes.current.takeIf { quoted })
    }

    /** Paragraphs stay apart, also where the sentence between them was cut. */
    private fun joined(kept: List<Sentence>): String = buildString {
        kept.forEachIndexed { i, s ->
            if (i > 0) append(if (s.paragraph != kept[i - 1].paragraph) "\n\n" else if (s.line != kept[i - 1].line) "\n" else " ")
            append(s.text)
        }
    }.trim()

    /** The dose of [q] as it was given, at most beside logged ones; never a second one to take. */
    private fun repeats(s: String, found: List<Double>, q: Quote, past: Boolean, logged: List<Double>, again: Boolean): Boolean {
        val others = found.filterNot { same(it, q.units) }
        return others.size < found.size && (others.isEmpty() || (past && others.all { holds(logged, it) })) &&
            !STACKED.containsMatchIn(s) && !(again && ADVICE.containsMatchIn(s)) &&
            GRAMS.findAll(s).all { same(value(it.groupValues[1]), q.carbsG) }
    }

    /** [text] with the dose of an expired [q] replaced by [by]. */
    fun blank(text: String, q: Quote, by: String): String {
        val out = StringBuilder(text)
        sentences(text, listOf(q)).flatMap { it.amounts }.filter { same(it.value, q.units) }
            .sortedByDescending { it.at.first }.forEach { out.replace(it.at.first, it.at.last + 1, by) }
        return out.toString()
    }

    /** [check] for a reply still arriving: a sentence with a number waits until it is whole. */
    fun checkPartial(text: String, logged: List<Double>, calculatorRan: Boolean, quotes: Quotes = Quotes.NONE): Checked {
        val open = text.split(SENTENCE).last()
        val settled = if (NUMBER.containsMatchIn(MARKUP.replace(open, ""))) text.dropLast(open.length) else text
        return check(settled.trimEnd(), logged, calculatorRan, quotes)
    }

    /** For tool calls and results, shown on the stats page: cuts lines with units not logged. */
    fun scrub(text: String, logged: List<Double>): String = text.split("\n").joinToString("\n") { line ->
        if (amounts(MARKUP.replace(line, ""), aboutInsulin = false).all { holds(logged, it.value) }) line else "(removed)"
    }

    private class Amount(val value: Double, val at: IntRange)
    private class Sentence(val text: String, val amounts: List<Amount>, val line: Int, val paragraph: Int)

    /** [heard]: doses the model knows, which count as amounts even without a unit beside them. */
    private fun sentences(text: String, heard: List<Quote>): List<Sentence> {
        var heading = ""
        var from = 0
        var line = 0
        var paragraph = 0
        val ends = SENTENCE.findAll(text).map { it.range } + sequenceOf(text.length..text.length)
        return ends.map { end ->
            val (l, p) = line to paragraph
            val breaks = text.substring(end.first, minOf(end.last + 1, text.length)).count { it == '\n' }
            if (breaks > 0) line++
            if (breaks > 1) paragraph++
            val start = from
            val s = text.substring(start, end.first)
            from = end.last + 1
            // "Bolus:" on one line and the figure on the next belong together.
            val about = INSULIN.containsMatchIn("$heading $s") || (heard.isNotEmpty() && CALCULATOR.containsMatchIn(s))
            heading = if (s.trimEnd().endsWith(":")) s else ""
            Sentence(s, amounts(s, about, heard).map { Amount(it.value, it.at.first + start..it.at.last + start) }, l, p)
        }.toList()
    }

    /** The numbers in [s] that are, or could be read as, an insulin amount. */
    private fun amounts(s: String, aboutInsulin: Boolean, heard: List<Quote> = emptyList()): List<Amount> {
        // Same length, so a place in the line is the same place in [s].
        val line = STAMP.replace(s) { " ".repeat(it.value.length) }
        val aboutGlucose = GLUCOSE.containsMatchIn(line)
        val spans = if (RATE.containsMatchIn(line)) SPAN.findAll(line).map { it.range }.toList() else emptyList()
        return NUMBER.findAll(line).filter { m ->
            val after = line.substring(m.range.last + 1)
            val n = value(m.value)
            when {
                n == 1.0 && LOWERS.containsMatchIn(after) -> false
                UNIT_NEXT.containsMatchIn(after) -> true
                OTHER.containsMatchIn(after) || spans.any { m.range.first in it } -> false
                heard.any { same(it.units, n) } && END.containsMatchIn(after) -> true
                !aboutInsulin -> false
                // "one of them" beside "insulin" is prose; a figure there is taken for a dose.
                !m.value[0].isDigit() -> false
                else -> !(aboutGlucose && n >= 40.0)
            }
        }.map { Amount(value(it.value), it.range) }.toList()
    }

    private fun same(a: Double, b: Double) = abs(a - b) < 1e-6

    private fun value(s: String): Double = s.replace(',', '.').toDoubleOrNull() ?: VALUES[s.lowercase()] ?: Double.NaN
}
