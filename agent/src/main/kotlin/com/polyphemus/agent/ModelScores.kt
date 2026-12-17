package com.polyphemus.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.sqrt

/** One forecast model at one horizon. Shares are 0 to 1; null where the figure is undefined. */
@Serializable
data class ModelScore(
    val model: String,
    val horizonMin: Int,
    /** Forecasts scored. */
    val n: Int,
    val rmse: Double?,
    /** The error of assuming no change. */
    val rmseUnchanged: Double?,
    val mard: Double?,
    /** Share of readings inside the 90 % band. */
    val cover90: Double?,
    val width90: Double?,
    /** Share of low readings its low line foresaw. */
    val lowRecall: Double?,
    /** Share of its predicted lows that were right. */
    val lowPrecision: Double?,
    /** Low readings there were to foresee. */
    val lows: Int,
    val highRecall: Double?,
    val highPrecision: Double?,
    val highs: Int,
)

enum class Goal(val key: String) {
    LOWS("lows"), HIGHS("highs"), ERROR("error"), RANGE("range");

    companion object {
        val KEYS = entries.map { it.key }
        fun of(key: String): Goal? = entries.firstOrNull { it.key == key }
    }
}

/** Models best first; [out] names those the rule passed over, and why. */
class Ranking(val order: List<ModelScore>, val out: List<Pair<ModelScore, String>>, val close: Boolean)

/** The last Compare: every model scored on the same past forecasts. */
@Serializable
data class ModelScores(
    val atMs: Long,
    /** Null: the whole record. */
    val days: Int?,
    /** Forecasts every model made. */
    val shared: Int,
    val lowMgdl: Int,
    val highMgdl: Int,
    /** The BG filter the models ran behind; another one gives other scores. */
    val smoothing: Int,
    val rows: List<ModelScore>,
) {
    val horizons: List<Int> get() = rows.map { it.horizonMin }.distinct().sorted()

    fun at(horizonMin: Int): List<ModelScore> = rows.filter { it.horizonMin == horizonMin }

    /** The scored horizon nearest to [asked]. */
    fun nearest(asked: Int): Int? = horizons.minByOrNull { abs(it - asked) }

    fun without(model: String) = copy(rows = rows.filter { it.model != model })

    /** The default choice. A model that reads the scores itself may choose another. */
    fun rank(goal: Goal, horizonMin: Int): Ranking {
        val all = at(horizonMin)
        return when (goal) {
            Goal.LOWS -> events(all, { it.lowRecall }, { it.lowPrecision }, { it.lows }, "low")
            Goal.HIGHS -> events(all, { it.highRecall }, { it.highPrecision }, { it.highs }, "high")
            Goal.ERROR -> sorted(all) { it.rmse }
            Goal.RANGE -> sorted(all) { s -> s.cover90?.let { abs(it - BAND) } }
        }
    }

    private fun sorted(all: List<ModelScore>, by: (ModelScore) -> Double?): Ranking {
        val (known, not) = all.partition { by(it) != null }
        return Ranking(known.sortedBy { by(it) }, not.map { it to "not scored" }, close = false)
    }

    /** Recall alone would pick the model that always warns, so precision has a floor. */
    private fun events(
        all: List<ModelScore>,
        recall: (ModelScore) -> Double?,
        precision: (ModelScore) -> Double?,
        seen: (ModelScore) -> Int,
        word: String,
    ): Ranking {
        val out = ArrayList<Pair<ModelScore, String>>()
        val fit = all.filter { s ->
            val p = precision(s)
            val why = when {
                seen(s) < MIN_EVENTS -> "only ${seen(s)} $word readings to judge by"
                recall(s) == null -> "not scored"
                p == null -> "it never predicted a $word"
                p < MIN_PRECISION -> "most of its predicted ${word}s were wrong"
                else -> null
            }
            if (why != null) out += s to why
            why == null
        }.sortedWith(compareByDescending<ModelScore> { recall(it) }.thenByDescending { precision(it) })
        return Ranking(fit, out, close(fit.take(2).mapNotNull { s -> recall(s)?.let { it to seen(s) } }))
    }

    /** Two shares less than two standard errors apart. */
    private fun close(top: List<Pair<Double, Int>>): Boolean {
        if (top.size < 2) return false
        val (a, b) = top
        return a.first - b.first <= 2 * sqrt(top.sumOf { (p, n) -> p * (1 - p) / n })
    }

    fun encode(): String = json.encodeToString(this)

    companion object {
        const val MIN_PRECISION = 0.5
        const val MIN_EVENTS = 20
        private const val BAND = 0.9
        private val json = Json { ignoreUnknownKeys = true }

        fun decode(raw: String?): ModelScores? = raw?.let { runCatching { json.decodeFromString<ModelScores>(it) }.getOrNull() }
    }
}
