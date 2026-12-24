package org.geocrew.core.project.gnss

import java.util.Random
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AveragesTest {
    /** A walk round a point, as a phone's positions go, with one 47 m off. */
    private val round = listOf(
        108.76000433 to 34.009998197, 108.760009743 to 34.010002705, 108.760014073 to 34.010007212, 108.760011908 to 34.010010818,
        108.760006495 to 34.010008114, 108.760001083 to 34.010006311, 108.75999567 to 34.010004508, 108.75999134 to 34.010000902,
        108.759994587 to 34.009994591, 108.76 to 34.009991886, 108.760005413 to 34.009993689, 108.76000866 to 34.009999098,
        108.760270638 to 34.009639388, 108.760007578 to 34.010001803,
    )

    @Test
    fun `the mean, the scatter and the mean's error are those worked out elsewhere, without the one that strayed`() {
        val found = assertNotNull(Averages.of(round.map { (lon, lat) -> Reading(lon, lat, height = 430.0, accuracy = 4.0) }))
        // By numpy on pyproj's azimuthal equidistant plane round the first reading, without the thirteenth.
        assertEquals(108.76000391384596, found.longitude, 1e-9)
        assertEquals(34.010001525692495, found.latitude, 1e-9)
        assertEquals(0.9164396747, found.scatter!!, 1e-4)
        assertEquals(1.2679542943, found.farthest, 1e-4)
        // One reading to the next r = 0.78354: 13 of them are worth 1.58.
        assertEquals(0.7295921730, found.error!!, 1e-4)
        assertEquals(13, found.used)
        assertEquals(1, found.strayed)
        assertEquals(430.0, found.height)
        // The phone said four metres, and may be that far off all the while.
        assertEquals(4.0, found.accuracy)
    }

    @Test
    fun `the first heights, tens of metres off, do not count`() {
        val heights = listOf(478.0, 463.0, 441.0) + List(17) { 430.0 + (it % 5 - 2) * 0.5 }
        val found = assertNotNull(Averages.of(heights.map { Reading(108.76, 34.01, height = it, accuracy = 4.0) }))
        assertEquals(20, found.used)
        assertEquals(430.0, found.height!!, 0.2)
        // Four of them do not tell which is right.
        assertEquals(445.5, Averages.of(listOf(480.0, 440.0, 431.0, 431.0).map { Reading(108.76, 34.01, height = it, accuracy = 4.0) })!!.height)
    }

    @Test
    fun `the error of the mean holds for readings that are alike from one to the next`() {
        // What the mean is really off by, over 400 standings of 120 readings that drift as GNSS ones do, against what each says.
        val random = Random(20261224)
        val degree = 110_922.0 // metres to a degree of latitude at 34°
        var real = 0.0
        var said = 0.0
        repeat(400) {
            var x = 0.0
            var y = 0.0
            val readings = List(120) {
                x = 0.6 * x + random.nextGaussian()
                y = 0.6 * y + random.nextGaussian()
                Reading(108.0 + x / (degree * 0.83), 34.0 + y / degree)
            }
            val a = Averages.of(readings)!!
            val off = hypot((a.longitude - 108.0) * degree * 0.83, (a.latitude - 34.0) * degree)
            real += off * off
            said += a.error!! * a.error!!
        }
        val ratio = sqrt(said / real)
        assertTrue(ratio in 0.8..1.2, "said $ratio times what it was; by the number of readings alone it would be half")
    }

    @Test
    fun `only the fixed ones are taken once there are enough, or all while there are few`() {
        val fixed = List(6) { Reading(110.0 + it * 1e-8, 30.0, accuracy = 0.014, solution = Solution.FIXED) }
        val float = List(20) { Reading(110.0 + 5e-6 + it * 1e-7, 30.0, accuracy = 0.4, solution = Solution.FLOAT) }
        val a = Averages.of(float + fixed)!!
        assertEquals(6, a.used)
        assertEquals(20, a.weaker)
        assertEquals(Solution.FIXED, a.solution)
        assertEquals(110.0 + 2.5e-8, a.longitude, 1e-10)
        assertEquals(0.014, a.accuracy)
        val b = Averages.of(float + fixed.take(4))!!
        assertEquals(Solution.FLOAT, b.solution)
        assertEquals(4, b.weaker)
        // Two of one and one of the other: neither is enough to go by.
        val c = Averages.of(float.take(2) + fixed.take(1))!!
        assertEquals(0, c.weaker)
        assertNull(c.solution)
    }

    @Test
    fun `a phone that says one place over and over does not throw out the rest`() {
        val still = List(30) { Reading(108.0, 34.0, accuracy = 5.0) }
        val a = Averages.of(still + List(5) { Reading(108.00001, 34.0, accuracy = 5.0) })!! // 0.92 m east
        assertEquals(35, a.used)
        assertTrue(a.scatter!! > 0.2)
        val same = Averages.of(still)!!
        assertEquals(0.0, same.scatter)
        assertEquals(0.0, same.error)
        assertEquals(5.0, same.accuracy)
    }

    @Test
    fun `one reading, none, and the line where longitude turns over`() {
        assertNull(Averages.of(emptyList()))
        val one = Averages.of(listOf(Reading(108.0, 34.0)))!!
        assertNull(one.scatter)
        assertNull(one.accuracy)
        val a = Averages.of(listOf(Reading(179.99999, 10.0), Reading(-179.99999, 10.0)))!!
        assertEquals(180.0, kotlin.math.abs(a.longitude), 1e-9)
        // Without what a receiver reports, one reading's own scatter: not the mean's, which is less.
        assertEquals(a.scatter, a.accuracy)
        val (east, north) = Averages.offset(Reading(-179.99999, 10.0), a)
        assertEquals(1.0964, east, 0.001) // 1e-5° at 10° north: 6378137 / sqrt(1 − e² sin² 10°) · cos 10° · 1.745e-7
        assertEquals(0.0, north, 1e-9)
    }
}
