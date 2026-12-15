package org.geocrew.core.project

import kotlin.math.hypot
import kotlin.math.pow

/** Values between samples weighed by inverse distance. */
object Idw {
    /** Within this many metres of samples a place takes their value, the mean of all so near. */
    const val SAME = 0.001

    /**
     * The value at [x], [y] from [samples] (x, y and value, all in one plane
     * in metres), each weighing one over its distance to the [power]; a place
     * within [SAME] of samples takes their mean. Samples whose place or value
     * is not a number are passed over. Null with none left.
     */
    fun at(samples: List<Triple<Double, Double, Double>>, x: Double, y: Double, power: Double): Double? {
        var near = 0.0
        var nearCount = 0
        var sum = 0.0
        var weights = 0.0
        for ((sx, sy, v) in samples) {
            if (!sx.isFinite() || !sy.isFinite() || !v.isFinite()) continue
            val d = hypot(sx - x, sy - y)
            if (d <= SAME) {
                near += v
                nearCount++
            } else if (nearCount == 0) {
                val w = 1 / d.pow(power)
                sum += w * v
                weights += w
            }
        }
        return when {
            nearCount > 0 -> near / nearCount
            weights > 0 -> sum / weights
            else -> null
        }
    }
}
