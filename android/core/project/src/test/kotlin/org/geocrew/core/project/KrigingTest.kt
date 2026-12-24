package org.geocrew.core.project

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Variogram.Model

/** Kriging against PyKrige 1.7 (OrdinaryKriging, exact_values, the same samples and variogram) and, for the fit, SciPy's nnls with the range looked for in 20 000 steps. */
class KrigingTest {
    // 40 places with numpy's RandomState(7), 20 + 8 sin(x / 500) + 5 cos(y / 300) and noise of 1.
    private val samples = "500152.6,3300679.3,18.91;501559.8,3300529.5,18.03;500876.8,3300986.1,24.42;501446.9,3300555.5,20.29;501956.0,3300688.6,11.22;501077.0,3301079.0,23.62;501002.2,3300619.5,26.39;500144.1,3301359.6,21.16;500536.9,3300270.7,30.46;500999.8,3301111.7,23.79;501358.5,3300633.6,20.53;501607.5,3300639.7,14.97;500761.9,3300951.6,23.65;500131.9,3300784.4,18.66;500576.3,3300622.3,25.31;501819.2,3300002.1,20.26;500426.8,3300138.4,30.31;500904.2,3301064.1,22.59;501862.4,3300786.5,10.96;500049.8,3301044.2,17.38;501201.1,3301433.2,27.24;501900.3,3301024.4,10.96;500460.6,3300079.7,31.74;501097.0,3300463.3,27.31;501818.3,3300888.9,11.27;500266.3,3300352.7,25.91;501046.8,3301447.5,26.82;501500.8,3301417.6,21.13;501338.0,3301272.6,23.59;500935.5,3300708.5,24.96;500409.7,3301262.2,23.08;500981.5,3300196.7,30.88;500744.8,3300463.1,27.24;500954.8,3300694.5,24.53;500731.8,3301112.8,24.13;501675.8,3300728.7,13.11;501537.3,3300205.3,24.9;500628.0,3300515.3,26.31;501145.3,3300486.6,27.19;500552.1,3300450.6,27.65"
        .split(';').map { s -> s.split(',').map(String::toDouble).let { (x, y, v) -> Triple(x, y, v) } }
    private val asked = listOf(500500.0 to 3300400.0, 501234.5 to 3300987.6, 499800.0 to 3301600.0, 502100.0 to 3299000.0)
    private fun near(expected: Double, got: Double, by: Double = 1e-6) = assertTrue(abs(expected - got) <= by, "$got is not $expected")

    @Test
    fun valuesAndErrorsAreAsPyKrigeHasThem() {
        val told = mapOf(
            Model.SPHERICAL to listOf(28.000401921 to 2.757353785, 21.820927445 to 3.71730831, 21.665480728 to 5.470840438, 22.120321943 to 5.972767318),
            Model.EXPONENTIAL to listOf(27.850234675 to 3.460731838, 22.223101875 to 4.595549588, 21.640988113 to 5.67020433, 22.077677979 to 5.949624894),
            Model.GAUSSIAN to listOf(27.826651139 to 1.651511575, 21.556791326 to 2.118875514, 21.347656089 to 4.868874442, 21.840472945 to 6.059529173),
        )
        for ((model, all) in told) {
            val k = Kriging(Kriging.Samples.of(samples), Variogram(model, 2.0, 30.0, 900.0), near = 40)
            asked.zip(all).forEach { (at, e) -> k.at(at.first, at.second)!!.let { near(e.first, it.value); near(e.second, it.error) } }
        }
        // With the twelve nearest alone, as n_closest_points has it; two places are outside, one of them far.
        val k = Kriging(Kriging.Samples.of(samples), Variogram(Model.SPHERICAL, 2.0, 30.0, 900.0), near = 12)
        val twelve = listOf(27.895925103 to 2.761637366, 22.883772291 to 3.806381324, 22.259973256 to 5.675739853, 20.774940429 to 6.388360118)
        asked.zip(twelve).forEach { (at, e) -> k.at(at.first, at.second)!!.let { near(e.first, it.value); near(e.second, it.error) } }
    }

    @Test
    fun aSampleKeepsItsValueAndEachIsCheckedByTheOthers() {
        val k = Kriging(Kriging.Samples.of(samples), Variogram(Model.SPHERICAL, 2.0, 30.0, 900.0), near = 40)
        for ((x, y, v) in samples) k.at(x, y)!!.let { assertEquals(v, it.value); assertEquals(0.0, it.error) }
        // PyKrige run 40 times, each time without one.
        val c = assertNotNull(k.check())
        near(0.014348520635, c.mean)
        near(1.403327068386, c.root)
        near(0.366995031169, c.scaled)
        near(0.973576673620, c.together)
        assertEquals(40, c.count)
    }

    @Test
    fun theVariogramFittedIsTheBestOfItsModel() {
        val h = List(10) { 50.0 + 100 * it }
        val g = listOf(6.021, 11.657, 16.689, 21.105, 24.792, 27.381, 28.512, 29.252, 29.647, 29.588)
        val n = listOf(80L, 300L, 500L, 650L, 800L, 900L, 950L, 1000L, 1000L, 900L)
        val steps = h.indices.map { Variogram.Step(h[it], g[it], n[it]) }
        val told = mapOf(Model.SPHERICAL to listOf(697.5583717, 3.29420434, 25.88118901), Model.EXPONENTIAL to listOf(1213.7980843, 2.09893845, 32.49202432), Model.GAUSSIAN to listOf(546.7326757, 5.79258036, 22.80663935))
        for ((model, e) in told) Variogram.fitted(steps, model)!!.let { near(e[0], it.range, 0.01); near(e[1], it.nugget, 1e-3); near(e[2], it.rise, 1e-3) }
        assertEquals(Model.SPHERICAL, Variogram.fitted(steps)!!.model, "the one it was made with fits best")
        assertNull(Variogram.fitted(steps.take(2)))
        // One that falls with distance is all nugget, not a rise below nothing.
        Variogram.fitted(h.indices.map { Variogram.Step(h[it], 10.0 - it * 0.5, 100) })!!.let { assertTrue(it.rise <= 1e-6 * it.nugget && it.nugget > 0, "$it") }
    }

    /** The steps counted the plain way, over all pairs. */
    @Test
    fun theSamplesOwnVariogramIsOverAllPairs() {
        val s = Kriging.Samples.of(samples)
        val steps = Variogram.measured(s)
        val reach = hypot(s.x.max() - s.x.min(), s.y.max() - s.y.min()) / 2
        val pairs = samples.indices.flatMap { i -> (0 until i).map { j -> hypot(samples[i].first - samples[j].first, samples[i].second - samples[j].second) to (samples[i].third - samples[j].third) } }.filter { it.first < reach }
        assertEquals(pairs.size.toLong(), steps.sumOf { it.pairs })
        val third = pairs.filter { it.first >= reach / 15 * 2 && it.first < reach / 15 * 3 }
        steps[2].let { near(third.map { it.first }.average(), it.distance); near(third.map { it.second * it.second }.average() / 2, it.half) }
    }

    @Test
    fun samplesAtOnePlaceAndWhatIsNoNumberDoNotStopIt() {
        val odd = samples + samples.take(3).map { Triple(it.first + 0.0004, it.second, it.third + 2) } + Triple(Double.NaN, 1.0, 1.0) + Triple(500000.0, 3300000.0, Double.POSITIVE_INFINITY)
        val s = Kriging.Samples.of(odd)
        assertEquals(40 to 3, s.size to s.joined)
        near(samples[0].third + 1, s.value[0], 1e-12)
        // No nugget, smooth, and two samples a centimetre apart: all but one equation.
        val close = Kriging.Samples.of(samples + Triple(samples[0].first + 0.01, samples[0].second, samples[0].third))
        val e = Kriging(close, Variogram(Model.GAUSSIAN, 0.0, 30.0, 900.0)).at(500500.0, 3300400.0)!!
        assertTrue(e.value in 10.0..35.0, "${e.value}")
        // All of one value; one sample alone.
        Kriging(Kriging.Samples.of(samples.map { Triple(it.first, it.second, 7.0) }), Variogram(Model.SPHERICAL, 0.0, 0.0, 100.0)).at(500500.0, 3300400.0)!!.let { assertEquals(7.0 to 0.0, it.value to it.error) }
        val one = Kriging(Kriging.Samples.of(samples.take(1)), Variogram(Model.SPHERICAL, 1.0, 3.0, 100.0))
        near(18.91, one.at(0.0, 0.0)!!.value)
        near(sqrt(8.0), one.at(0.0, 0.0)!!.error)
        assertNull(one.check())
    }

    @Test
    fun theNearestAreThoseALookAtEveryOneFinds() {
        val r = Random(3)
        // Crowded in one corner, and along a line: squares with many, and with none.
        val sets = listOf(List(700) { r.nextDouble() * (if (it % 3 == 0) 1000.0 else 40.0) to r.nextDouble() * (if (it % 3 == 0) 300.0 else 40.0) }, List(300) { it * 3.7 to 5.0 }, List(50) { 1.0 to 1.0 + it % 5 })
        for (set in sets) {
            val (x, y) = DoubleArray(set.size) { set[it].first } to DoubleArray(set.size) { set[it].second }
            val index = NearIndex(x, y)
            repeat(300) {
                val (px, py) = r.nextDouble() * 3000 - 1000 to r.nextDouble() * 1000 - 400
                fun far(i: Int) = hypot(x[i] - px, y[i] - py)
                assertContentEquals(x.indices.map(::far).sorted().take(24).toDoubleArray(), index.nearest(px, py, 24).map(::far).toDoubleArray())
            }
        }
    }

    /** Ten thousand samples: variogram, check and a grid of forty thousand squares in seconds, not hours. */
    @Test
    fun tenThousandSamplesAreDoneInTime() {
        val r = Random(11)
        val truth = { x: Double, y: Double -> 100 + 20 * sin(x / 900) + 15 * cos(y / 700) }
        val s = Kriging.Samples.of(List(10_000) { (r.nextDouble() * 10_000 to r.nextDouble() * 10_000).let { (x, y) -> Triple(x, y, truth(x, y) + r.nextDouble() - 0.5) } })
        val began = System.nanoTime()
        val v = Variogram.told(Variogram.measured(s))!!
        println("$v")
        assertTrue(v.nugget in 0.04..0.5, "noise of a twelfth, square on the mean: ${v.nugget}")
        val k = Kriging(s, v)
        val c = k.check()!!
        var worst = 0.0
        k.grid(0.0, 10_000.0, 50.0, 200, 200) { row, values, errors ->
            for (i in values.indices) worst = maxOf(worst, abs(values[i] - truth((i + 0.5) * 50, 10_000 - (row + 0.5) * 50)))
            assertTrue(errors.all { it.isFinite() && it >= 0 })
        }
        val seconds = (System.nanoTime() - began) / 1e9
        println("ten thousand samples: $seconds s, root mean square ${c.root}, worst of the grid $worst")
        assertTrue(c.root < 0.6 && c.together > 0.999, "${c.root} ${c.together}")
        assertTrue(worst < 3, "$worst")
        assertTrue(seconds < 60, "$seconds s")
    }
}
