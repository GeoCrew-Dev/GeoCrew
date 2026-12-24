package org.geocrew.core.geology

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject

/** One feature's number, with a second for a plot of two, and its [group] (null for none). With logarithms, both are the powers of ten. */
class Sample(val id: Long, val x: Double, val y: Double, val group: String?)

/**
 * The numbers of one field or two of a layer's features: the [items] with
 * all that is asked for, and how many have not: [blank] with nothing filled
 * in, [wrong] with something that is no plain number ("<0.05"), and
 * [notPositive], which have no logarithm.
 */
class Samples(val items: List<Sample>, val blank: Int, val wrong: Int, val notPositive: Int) {
    companion object {
        /** Of field [x], and [y] when given, of [features], in the groups of [by]; with [log] as powers of ten. */
        fun of(features: List<JsonObject>, x: String, y: String? = null, by: String? = null, log: Boolean = false): Samples {
            val items = ArrayList<Sample>(features.size)
            var blank = 0
            var wrong = 0
            var notPositive = 0
            for (f in features) {
                val id = Values.id(f) ?: continue
                val values = f["properties"] as? JsonObject
                val fields = listOfNotNull(x, y)
                val numbers = fields.map { Values.number(values?.get(it)) }
                when {
                    fields.indices.any { numbers[it] == null && Values.text(values?.get(fields[it])) != null } -> wrong++
                    numbers.any { it == null } -> blank++
                    log && numbers.any { it!! <= 0 } -> notPositive++
                    else -> {
                        val at = numbers.map { if (log) log10(it!!) else it!! }
                        items += Sample(id, at[0], at.getOrElse(1) { 0.0 }, by?.let { Values.text(values?.get(it)) })
                    }
                }
            }
            return Samples(items, blank, wrong, notPositive)
        }
    }
}

/**
 * What numbers come to: how many, their mean, sample standard deviation
 * (null for one), least and greatest, and quartiles, each as far between two
 * numbers as its place falls (R's type 7, numpy's and Excel's way).
 */
class Summary(values: List<Double>) {
    private val sorted = values.sorted().toDoubleArray()
    val count = sorted.size
    val mean: Double = if (count == 0) Double.NaN else sorted.sum() / count
    val sd: Double? = if (count < 2) null else sqrt(sorted.sumOf { (it - mean) * (it - mean) } / (count - 1))
    val min: Double get() = sorted.first()
    val max: Double get() = sorted.last()

    /** The mean and two standard deviations: numbers above it stand out. Null where there is no spread. */
    val high: Double? = sd?.takeIf { it > 0 }?.let { mean + 2 * it }

    /** The value [p] (0 to 1) of the numbers lie below. */
    fun quantile(p: Double): Double {
        val at = (count - 1) * p
        val k = floor(at).toInt().coerceIn(0, count - 1)
        val next = sorted.getOrElse(k + 1) { sorted[k] }
        return sorted[k] + (at - k) * (next - sorted[k])
    }

    /** The farthest numbers within one and a half times the box's length of it: where Tukey's whiskers end. */
    val whiskers: Pair<Double, Double> by lazy {
        val low = quantile(0.25)
        val up = quantile(0.75)
        val reach = 1.5 * (up - low)
        sorted.first { it >= low - reach } to sorted.last { it <= up + reach }
    }

    /**
     * How wide classes of a histogram of them are, a round number: by
     * Freedman and Diaconis, 2 IQR / ∛n, times [coarser]; from their count
     * where half of them are one value; never more than [MOST_CLASSES].
     */
    fun classWidth(coarser: Double = 1.0): Double {
        val span = max - min
        if (!(span > 0)) return if (min == 0.0) 1.0 else Rounds.steps(abs(min) / 10).first()
        val spread = 2 * (quantile(0.75) - quantile(0.25)) / count.toDouble().pow(1.0 / 3)
        val wanted = (if (spread > 0) spread else span / (1 + ln(count.toDouble()) / ln(2.0))) * coarser
        return Rounds.steps(maxOf(wanted, span / MOST_CLASSES)).first()
    }

    companion object {
        const val MOST_CLASSES = 40
    }
}

/** Numbers counted in classes [width] wide from [from] on, each from its first value to just short of the next's: the features in each. */
class Histogram(samples: List<Sample>, val width: Double) {
    /** The first class, in widths from 0. */
    private val first: Long
    val classes: List<List<Sample>>

    init {
        // By whole widths from 0, so that a class ends on a round number.
        fun at(x: Double) = floor(x / width + 1e-9).toLong()
        first = samples.minOf { at(it.x) }
        val found = List((samples.maxOf { at(it.x) } - first + 1).toInt()) { ArrayList<Sample>() }
        for (s in samples) found[(at(s.x) - first).toInt()] += s
        classes = found
    }

    /** Where class [k] begins; one past the last gives its end. */
    fun edge(k: Int): Double = Rounds.multiples(width * (first + k), width * (first + k), width).firstOrNull() ?: (width * (first + k))
}

object Distribution {
    /**
     * The z below which a standard normal number falls with chance [p]:
     * Acklam's rational approximation, within 1.2e-9 of it for its size.
     */
    fun normalQuantile(p: Double): Double {
        require(p > 0 && p < 1) { "a chance between 0 and 1" }
        fun poly(q: Double, vararg c: Double) = c.fold(0.0) { sum, k -> sum * q + k }
        fun tail(q: Double) = poly(q, -7.784894002430293e-03, -3.223964580411365e-01, -2.400758277161838e+00, -2.549732539343734e+00, 4.374664141464968e+00, 2.938163982698783e+00) /
            poly(q, 7.784695709041462e-03, 3.224671290700398e-01, 2.445134137142996e+00, 3.754408661907416e+00, 1.0)
        return when {
            p < 0.02425 -> tail(sqrt(-2 * ln(p)))
            p > 1 - 0.02425 -> -tail(sqrt(-2 * ln(1 - p)))
            else -> {
                val q = p - 0.5
                val r = q * q
                poly(r, -3.969683028665376e+01, 2.209460984245205e+02, -2.759285104469687e+02, 1.383577518672690e+02, -3.066479806614716e+01, 2.506628277459239e+00) * q /
                    poly(r, -5.447609879822406e+01, 1.615858368580409e+02, -1.556989798598866e+02, 6.680131188771972e+01, -1.328068155288572e+01, 1.0)
            }
        }
    }

    /** Pearson's r of [samples]' two numbers; null where one of them does not vary, or for fewer than three. */
    fun correlation(samples: List<Sample>): Double? {
        if (samples.size < 3) return null
        val mx = samples.sumOf { it.x } / samples.size
        val my = samples.sumOf { it.y } / samples.size
        var xx = 0.0
        var yy = 0.0
        var xy = 0.0
        for (s in samples) {
            xx += (s.x - mx) * (s.x - mx)
            yy += (s.y - my) * (s.y - my)
            xy += (s.x - mx) * (s.y - my)
        }
        return if (xx > 0 && yy > 0) (xy / sqrt(xx * yy)).coerceIn(-1.0, 1.0) else null
    }

    /** Value [v] as people write it, the power of ten [v] is of with [log]. */
    fun said(v: Double, log: Boolean, digits: Int = 4): String = org.geocrew.core.project.Numbers.significant(if (log) 10.0.pow(v) else v, digits)
}
