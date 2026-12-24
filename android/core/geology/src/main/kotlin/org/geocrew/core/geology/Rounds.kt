package org.geocrew.core.geology

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** Round numbers for scales. */
object Rounds {
    /** 1, 2 and 5 times the powers of ten, from the first at least [from] on. */
    fun steps(from: Double): Sequence<Double> {
        require(from > 0 && from.isFinite()) { "a step is more than 0" }
        val power = floor(log10(from)).toInt()
        return generateSequence(power) { it + 1 }.flatMap { p -> sequenceOf(1.0, 2.0, 5.0).map { if (p >= 0) it * 10.0.pow(p) else it / 10.0.pow(-p) } }
            .dropWhile { it < from * (1 - 1e-9) }
    }

    /** The round step that puts about [parts] marks along [length], no more. */
    fun step(length: Double, parts: Int): Double = steps(length / parts).first()

    /** The multiples of [step] from [low] to [high], each as near its decimal as a double gets. */
    fun multiples(low: Double, high: Double, step: Double): List<Double> {
        val first = ceil(low / step - 1e-9).toLong()
        val last = floor(high / step + 1e-9).toLong()
        // 3 × 0.1 is 0.30000000000000004, and 3 / 10 is not.
        val whole = Math.round(1 / step).toDouble()
        val exact = step < 1 && kotlin.math.abs(whole * step - 1) < 1e-9
        return (first..last).map { if (exact) it / whole else it * step }
    }
}
