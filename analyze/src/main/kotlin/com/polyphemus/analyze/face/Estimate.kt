package com.polyphemus.analyze.face

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/** A normal estimate, log-normal when [log]; [mu] and [sd] are then those of the logarithm. */
data class Estimate(val mu: Double, val sd: Double, val log: Boolean = false) {
    val center: Double get() = at(0.0)

    /** The value [z] standard deviations from the centre. */
    fun at(z: Double): Double = (mu + z * sd).let { if (log) exp(it) else it }

    fun interval(z: Double): ClosedFloatingPointRange<Double> = at(-z)..at(z)

    /** Half the width of the one-SD interval; the SD itself for a normal estimate. */
    val plusMinus: Double get() = (at(1.0) - at(-1.0)) / 2

    fun density(x: Double): Double {
        if (log && x <= 0.0) return 0.0
        val z = z(x)
        return exp(-z * z / 2) / (sd * sqrt(2 * PI) * if (log) x else 1.0)
    }

    /** P(value <= [x]). */
    fun below(x: Double): Double = if (log && x <= 0.0) 0.0 else normalCdf(z(x))

    fun between(a: Double, b: Double): Double = (below(b) - below(a)).coerceIn(0.0, 1.0)

    /** The same spread around a centre moved by [d]; a normal estimate only. */
    fun minus(d: Double): Estimate {
        require(!log)
        return copy(mu = mu - d)
    }

    private fun z(x: Double) = ((if (log) ln(x) else x) - mu) / sd

    companion object {
        /** Null where the variance gives no finite, positive spread. */
        fun of(mu: Double, variance: Double, log: Boolean = false): Estimate? =
            Estimate(mu, sqrt(variance), log).takeIf { it.sd > 0.0 && it.at(-TAIL).isFinite() && it.at(TAIL).isFinite() }

        private const val TAIL = 4.0

        /** Abramowitz and Stegun 26.2.17; absolute error under 7.5e-8. */
        internal fun normalCdf(z: Double): Double {
            val t = 1 / (1 + 0.2316419 * abs(z))
            val poly = t * (0.319381530 + t * (-0.356563782 + t * (1.781477937 + t * (-1.821255978 + t * 1.330274429))))
            val upper = exp(-z * z / 2) / sqrt(2 * PI) * poly
            return if (z >= 0) 1 - upper else upper
        }
    }
}
