package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How unlike two places are, by how far apart they are: half the mean square
 * of what their values differ by. It jumps to [nugget] at once and rises by
 * [rise] more, most of it within [range] metres, in the way of its [model].
 */
data class Variogram(val model: Model, val nugget: Double, val rise: Double, val range: Double) {
    /** The ways it rises, from 0 to 1 (or nearly: 95 parts of a hundred) at the range. */
    enum class Model(val key: String) {
        SPHERICAL("spherical") { override fun of(share: Double) = if (share >= 1) 1.0 else share * (1.5 - 0.5 * share * share) },
        EXPONENTIAL("exponential") { override fun of(share: Double) = 1 - exp(-3 * share) },
        // As PyKrige and GSLIB's users have it: 4/7 of the range.
        GAUSSIAN("gaussian") { override fun of(share: Double) = 1 - exp(-(share * 7 / 4).let { it * it }) };

        /** At [share] of the range. */
        abstract fun of(share: Double): Double
    }

    /** At [h] metres: nothing at no distance at all, however large the nugget. */
    fun at(h: Double): Double = if (h <= 0) 0.0 else nugget + rise * model.of(h / range)

    val sill: Double get() = nugget + rise

    /** The samples' own variogram in one of its steps: [pairs] of them, [distance] metres apart on the mean, half the mean square of their difference. */
    data class Step(val distance: Double, val half: Double, val pairs: Long)

    companion object {
        // Pairs of so many samples show how a layer varies; ten times as many samples have a hundred times the pairs.
        private const val MOST_SAMPLES = 3_000
        private const val STEPS = 15

        /**
         * What [samples] themselves say, in up to [STEPS] steps out to half of how far they reach: farther off there are
         * only pairs of opposite edges. Of very many samples, some spread evenly among them.
         */
        fun measured(samples: Kriging.Samples): List<Step> {
            val n = samples.size
            // The same ones every time, and none of the order they came in: a step that shares no divisor with their count.
            val take = min(n, MOST_SAMPLES)
            val stride = if (take == n) 1 else generateSequence((n * 0.618).toInt()) { it + 1 }.first { gcd(it, n) == 1 }
            val picked = IntArray(take) { ((it.toLong() * stride) % n).toInt() }
            val reach = hypot(samples.x.max() - samples.x.min(), samples.y.max() - samples.y.min()) / 2
            if (reach <= 0) return emptyList()
            val wide = reach / STEPS
            val (sum, far) = DoubleArray(STEPS) to DoubleArray(STEPS)
            val count = LongArray(STEPS)
            for (i in picked.indices) {
                LongWork.check()
                val a = picked[i]
                for (j in i + 1 until picked.size) {
                    val b = picked[j]
                    val h = hypot(samples.x[a] - samples.x[b], samples.y[a] - samples.y[b])
                    val at = (h / wide).toInt()
                    if (at >= STEPS) continue
                    val d = samples.value[a] - samples.value[b]
                    sum[at] += d * d
                    far[at] += h
                    count[at]++
                }
            }
            val steps = (0 until STEPS).filter { count[it] > 0 }.map { Step(far[it] / count[it], sum[it] / count[it] / 2, count[it]) }
            // Many samples lie far closer than the first step is wide: how they vary there, which says most of the nugget, is told by each and its nearest.
            return listOfNotNull(nearest(samples)?.takeIf { near -> steps.firstOrNull()?.let { near.distance < it.distance / 2 } == true }) + steps
        }

        private fun nearest(samples: Kriging.Samples): Step? {
            if (samples.size < 2) return null
            val index = NearIndex(samples.x, samples.y)
            var (far, sum) = 0.0 to 0.0
            for (i in 0 until samples.size) {
                LongWork.check()
                val j = index.nearest(samples.x[i], samples.y[i], 2).first { it != i }
                far += hypot(samples.x[i] - samples.x[j], samples.y[i] - samples.y[j])
                sum += (samples.value[i] - samples.value[j]).let { it * it }
            }
            return Step(far / samples.size, sum / samples.size / 2, samples.size.toLong())
        }

        private tailrec fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

        /**
         * The variogram of [model], or of whichever fits best, nearest to [steps]: by least squares, a step weighing as many
         * pairs as it has over the square of its distance, for how it is near by matters most (as gstat has it). For each
         * range the best nugget and rise follow directly; the range is looked for among many, then closer in. Null when the
         * steps are too few, or say nothing.
         */
        fun fitted(steps: List<Step>, model: Model? = null): Variogram? {
            val used = steps.filter { it.distance > 0 && it.half.isFinite() }
            if (used.size < 3) return null
            val far = used.maxOf { it.distance }
            return Model.entries.filter { model == null || it == model }.map { m ->
                fun off(range: Double) = nuggetAndRise(used, m, range).let { (nugget, rise) -> error(used, m, nugget, rise, range) }
                val tried = (1..RANGES).map { far * 2 * it / RANGES }
                val best = tried.indices.minBy { off(tried[it]) }
                var (low, high) = tried[max(best - 1, 0)] * (if (best == 0) 0.05 else 1.0) to tried[min(best + 1, RANGES - 1)]
                repeat(60) {
                    val (a, b) = low + (high - low) * 0.382 to low + (high - low) * 0.618
                    if (off(a) <= off(b)) high = b else low = a
                }
                val range = (low + high) / 2
                val (nugget, rise) = nuggetAndRise(used, m, range)
                Variogram(m, nugget, rise, range) to off(range)
            }.minBy { it.second }.first
        }

        /**
         * [fitted] to what samples said ([measured]), and fit to krige by. The far steps have most of the pairs and may draw
         * the curve below what each sample and its nearest differ by: the nugget is no less than makes up for that. And a
         * Gaussian one has a little nugget always: without, samples close together count as saying the same twice, their
         * weights grow without bound, and between them the grid shoots far past every sample.
         */
        fun told(steps: List<Step>, model: Model? = null): Variogram? {
            val v = fitted(steps, model) ?: return null
            val near = steps.first().takeIf { it.distance < steps[1].distance / 2 }
            val short = near?.let { it.half - v.rise * v.model.of(it.distance / v.range) } ?: 0.0
            return v.copy(nugget = maxOf(v.nugget, short, if (v.model == Model.GAUSSIAN) LEAST_NUGGET * v.rise else 0.0))
        }

        private const val LEAST_NUGGET = 1e-3
        private const val RANGES = 80

        private fun weight(s: Step) = s.pairs / (s.distance * s.distance)

        private fun error(steps: List<Step>, m: Model, nugget: Double, rise: Double, range: Double) = steps.sumOf { s -> (s.half - nugget - rise * m.of(s.distance / range)).let { weight(s) * it * it } }

        // The best line through the steps over how far the model has risen there; neither end below nothing.
        private fun nuggetAndRise(steps: List<Step>, m: Model, range: Double): Pair<Double, Double> {
            var (w, wx, wy) = Triple(0.0, 0.0, 0.0)
            var (xx, xy) = 0.0 to 0.0
            for (s in steps) {
                val (g, x) = weight(s) to m.of(s.distance / range)
                w += g
                wx += g * x
                wy += g * s.half
                xx += g * x * x
                xy += g * x * s.half
            }
            val bent = w * xx - wx * wx
            // Risen all the way at every step: it is all nugget.
            if (bent <= 1e-9 * w * xx) return wy / w to 0.0
            run {
                val rise = (w * xy - wx * wy) / bent
                val nugget = (wy - rise * wx) / w
                if (rise >= 0 && nugget >= 0) return nugget to rise
                if (rise < 0) return wy / w to 0.0
            }
            return 0.0 to max(xy / xx, 0.0)
        }
    }
}

/**
 * Ordinary kriging: the value at a place from the samples round it, each
 * weighing by how alike places so far apart are by the [variogram], those
 * close together sharing their weight; and how far off that may be, as a
 * standard error. At a sample it gives the sample's own value.
 *
 * Of many samples only the [near] nearest count: the rest are screened by
 * them, and all together would take hours. Squares of places side by side
 * mostly have the same ones nearest, whose equations are solved once.
 */
class Kriging(private val samples: Samples, val variogram: Variogram, private val near: Int = NEAR) {
    /** Samples at different places: [x], [y] in metres, and their [value]. [joined] more lay at the place of another, and were taken together with it by their mean. */
    class Samples private constructor(val x: DoubleArray, val y: DoubleArray, val value: DoubleArray, val joined: Int) {
        val size: Int get() = x.size

        companion object {
            // Nearer than this two are at one place: with both, the equations have no answer.
            private const val SAME = 0.001

            /** Of [all] (x, y, value) those that are numbers. */
            fun of(all: List<Triple<Double, Double, Double>>): Samples {
                val good = all.filter { (x, y, v) -> x.isFinite() && y.isFinite() && v.isFinite() }
                val at = LinkedHashMap<Pair<Long, Long>, DoubleArray>()
                for ((x, y, v) in good) {
                    val (cx, cy) = floor(x / SAME).toLong() to floor(y / SAME).toLong()
                    // Or in the next thousandth, across its edge.
                    val key = (-1L..1L).flatMap { i -> (-1L..1L).map { j -> cx + i to cy + j } }.firstOrNull { k -> at[k]?.let { hypot(it[0] - x, it[1] - y) <= SAME } == true }
                    if (key == null) at[cx to cy] = doubleArrayOf(x, y, v, 1.0) else at.getValue(key).let { it[2] += v; it[3] += 1.0 }
                }
                val kept = at.values.toList()
                return Samples(DoubleArray(kept.size) { kept[it][0] }, DoubleArray(kept.size) { kept[it][1] }, DoubleArray(kept.size) { kept[it][2] / kept[it][3] }, good.size - kept.size)
            }
        }
    }

    /** A [value] and its standard [error]. */
    class Estimate(val value: Double, val error: Double)

    /** Each sample worked out from the others: how far off that is on the [mean] and by the [root] mean square; the same over its own standard error ([scaled], near 1 when the errors are told rightly); and how far the two go together ([together], up to 1). */
    class Check(val mean: Double, val root: Double, val scaled: Double, val together: Double, val count: Int, val off: DoubleArray)

    private val index = NearIndex(samples.x, samples.y)
    private val many = min(near, samples.size)

    // The last samples used, in order, their equations solved but for the place asked.
    private var last = IntArray(0)
    private var lower = DoubleArray(0)
    private var ones = DoubleArray(0)
    private var oneOnes = 0.0

    init {
        require(samples.size > 0) { "there are no samples" }
        require(near >= 1) { "$near nearest" }
    }

    private fun covariance(h: Double): Double = variogram.rise * (1 - variogram.model.of(h / variogram.range))

    /** The value at [x], [y]; with [without], as if that sample were not there: null when it is the only one. */
    fun at(x: Double, y: Double, without: Int = -1): Estimate? {
        val found = index.nearest(x, y, many + if (without >= 0) 1 else 0).let { f -> if (without >= 0) f.filter { it != without }.take(many).toIntArray() else f }
        if (found.isEmpty()) return null
        // At a sample itself, its own value: worked out, rounding would leave it a little off.
        if (without < 0) found[0].let { i -> if (hypot(samples.x[i] - x, samples.y[i] - y) <= 1e-9) return Estimate(samples.value[i], 0.0) }
        val sill = variogram.sill
        if (sill <= 0) return Estimate(found.sumOf { samples.value[it] } / found.size, 0.0)
        found.sort()
        if (!found.contentEquals(last)) solve(found)
        val n = found.size
        val c = DoubleArray(n) { covariance(hypot(samples.x[found[it]] - x, samples.y[found[it]] - y)) }
        // With L of the covariances: what the sample's covariances and the ones come to, and the multiplier that has the weights add up to one.
        val a = forward(lower, n, c)
        var oneC = 0.0
        var cc = 0.0
        for (i in 0 until n) {
            oneC += ones[i] * a[i]
            cc += a[i] * a[i]
        }
        val mu = (1 - oneC) / oneOnes
        for (i in 0 until n) a[i] += mu * ones[i]
        val weights = backward(lower, n, a)
        var value = 0.0
        for (i in 0 until n) value += weights[i] * samples.value[found[i]]
        return Estimate(value, sqrt(max(sill - cc + mu * (1 - oneC), 0.0)))
    }

    private fun solve(found: IntArray) {
        val n = found.size
        // Smooth models with no nugget leave the equations of close samples all but the same: a trifle on the diagonal parts them.
        var more = 0.0
        while (true) {
            val m = DoubleArray(n * n)
            for (i in 0 until n) {
                m[i * n + i] = variogram.sill * (1 + more)
                for (j in 0 until i) m[i * n + j] = covariance(hypot(samples.x[found[i]] - samples.x[found[j]], samples.y[found[i]] - samples.y[found[j]]))
            }
            if (factor(m, n)) {
                lower = m
                break
            }
            more = if (more == 0.0) 1e-10 else more * 10
            check(more < 1) { "the samples' equations have no answer" }
        }
        ones = forward(lower, n, DoubleArray(n) { 1.0 })
        oneOnes = ones.sumOf { it * it }
        last = found
    }

    /** Every sample, or some thousands spread among them, worked out without itself. */
    fun check(): Check? {
        val step = max(1, ceil(samples.size / MOST_CHECKED.toDouble()).toInt())
        val which = (0 until samples.size step step).toList()
        val got = which.mapIndexedNotNull { k, i ->
            LongWork.at(k, which.size)
            at(samples.x[i], samples.y[i], without = i)?.let { i to it }
        }
        if (got.size < 2) return null
        val off = DoubleArray(got.size) { got[it].second.value - samples.value[got[it].first] }
        val scaled = got.indices.filter { got[it].second.error > 0 }.map { off[it] / got[it].second.error }
        val (p, t) = got.map { it.second.value } to got.map { samples.value[it.first] }
        val (mp, mt) = p.average() to t.average()
        val across = p.indices.sumOf { (p[it] - mp) * (t[it] - mt) }
        val along = sqrt(p.sumOf { (it - mp) * (it - mp) } * t.sumOf { (it - mt) * (it - mt) })
        return Check(off.average(), sqrt(off.sumOf { it * it } / off.size), if (scaled.isEmpty()) 0.0 else sqrt(scaled.sumOf { it * it } / scaled.size), if (along > 0) across / along else 0.0, got.size, off)
    }

    /** The values and standard errors of [columns] by [rows] squares [cell] metres wide, from the upper left corner [west], [north], along the rows; each at its middle. */
    fun grid(west: Double, north: Double, cell: Double, columns: Int, rows: Int, row: (Int, DoubleArray, DoubleArray) -> Unit) {
        for (r in 0 until rows) {
            LongWork.at(r, rows)
            val (values, errors) = DoubleArray(columns) to DoubleArray(columns)
            for (c in 0 until columns) at(west + (c + 0.5) * cell, north - (r + 0.5) * cell)!!.let {
                values[c] = it.value
                errors[c] = it.error
            }
            row(r, values, errors)
        }
    }

    companion object {
        /** How many samples count at a place, the nearest. */
        const val NEAR = 24

        private const val MOST_CHECKED = 5_000

        // m, its lower half, as L of L times its transpose, in place (Cholesky's way); false when it is not positive definite.
        internal fun factor(m: DoubleArray, n: Int): Boolean {
            for (j in 0 until n) {
                for (i in j until n) {
                    var s = m[i * n + j]
                    for (k in 0 until j) s -= m[i * n + k] * m[j * n + k]
                    if (i == j) {
                        if (!(s > 1e-13 * abs(m[j * n + j]))) return false
                        m[j * n + j] = sqrt(s)
                    } else {
                        m[i * n + j] = s / m[j * n + j]
                    }
                }
            }
            return true
        }

        private fun forward(l: DoubleArray, n: Int, b: DoubleArray): DoubleArray {
            for (i in 0 until n) {
                var s = b[i]
                for (k in 0 until i) s -= l[i * n + k] * b[k]
                b[i] = s / l[i * n + i]
            }
            return b
        }

        private fun backward(l: DoubleArray, n: Int, b: DoubleArray): DoubleArray {
            for (i in n - 1 downTo 0) {
                var s = b[i]
                for (k in i + 1 until n) s -= l[k * n + i] * b[k]
                b[i] = s / l[i * n + i]
            }
            return b
        }
    }
}

/** Finds the nearest of many places: they lie in squares of a few each, looked through ring by ring from the one asked about. */
internal class NearIndex(private val x: DoubleArray, private val y: DoubleArray) {
    private val west = x.min()
    private val south = y.min()
    private val cell: Double
    private val columns: Int
    private val rows: Int
    private val first: IntArray
    private val next: IntArray

    init {
        val (wide, high) = x.max() - west to y.max() - south
        val across = max(wide, high)
        // Two or so to a square; along a line of places, squares as long as those would be.
        cell = if (across <= 0) 1.0 else max(sqrt(max(wide * high, across * across * 1e-4) * 2 / x.size), across / 2000)
        columns = (wide / cell).toInt() + 1
        rows = (high / cell).toInt() + 1
        first = IntArray(columns * rows) { -1 }
        next = IntArray(x.size) { -1 }
        for (i in x.indices.reversed()) (rowOf(y[i]) * columns + columnOf(x[i])).let { at ->
            next[i] = first[at]
            first[at] = i
        }
    }

    private fun columnOf(v: Double) = ((v - west) / cell).toInt().coerceIn(0, columns - 1)
    private fun rowOf(v: Double) = ((v - south) / cell).toInt().coerceIn(0, rows - 1)

    /** The [many] places nearest to [px], [py], the nearest first. */
    fun nearest(px: Double, py: Double, many: Int): IntArray {
        val wanted = min(many, x.size)
        val at = IntArray(wanted)
        val far = DoubleArray(wanted)
        var n = 0
        fun look(c: Int, r: Int) {
            var i = first[r * columns + c]
            while (i >= 0) {
                val d = (x[i] - px) * (x[i] - px) + (y[i] - py) * (y[i] - py)
                if (n < wanted || d < far[n - 1]) {
                    var k = if (n < wanted) n++ else n - 1
                    while (k > 0 && far[k - 1] > d) {
                        far[k] = far[k - 1]
                        at[k] = at[k - 1]
                        k--
                    }
                    far[k] = d
                    at[k] = i
                }
                i = next[i]
            }
        }
        // A place outside starts from the square of the edge next to it: what a ring still holds is at least so far from there.
        val (c0, r0) = columnOf(px) to rowOf(py)
        val (ox, oy) = px.coerceIn(west, west + columns * cell) to py.coerceIn(south, south + rows * cell)
        val outside = hypot(px - ox, py - oy)
        var ring = 0
        while (ring <= max(columns, rows)) {
            // From the place, or from where the squares are nearest to it, all that is left is no nearer than the rings within are wide.
            if (n == wanted && outside * outside + (max(ring - 1, 0) * cell).let { it * it } > far[n - 1]) break
            for (r in max(r0 - ring, 0)..min(r0 + ring, rows - 1)) {
                val edge = r == r0 - ring || r == r0 + ring
                if (edge) for (c in max(c0 - ring, 0)..min(c0 + ring, columns - 1)) look(c, r) else {
                    if (c0 - ring >= 0) look(c0 - ring, r)
                    if (ring > 0 && c0 + ring < columns) look(c0 + ring, r)
                }
            }
            ring++
        }
        return at
    }
}
