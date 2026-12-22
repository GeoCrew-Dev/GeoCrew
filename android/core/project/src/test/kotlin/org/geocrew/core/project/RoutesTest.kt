package org.geocrew.core.project

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoutesTest {
    private fun quickest(heights: List<Double?>, width: Int, dx: Double, dy: Double, from: Int, to: Int) =
        Routes(DoubleArray(heights.size) { heights[it] ?: Double.NaN }, width, dx, dy).quickest(from, to)

    /** The quickest minutes from [from] to every pixel, found the slow way: relaxing every step again and again until nothing changes. */
    private fun relaxed(heights: List<Double?>, width: Int, dx: Double, dy: Double, from: Int): DoubleArray {
        val best = DoubleArray(heights.size) { Double.POSITIVE_INFINITY }
        best[from] = 0.0
        var changed = true
        while (changed) {
            changed = false
            for (a in heights.indices) {
                val za = heights[a] ?: continue
                if (best[a].isInfinite()) continue
                for (b in heights.indices) {
                    val zb = heights[b] ?: continue
                    val dc = b % width - a % width
                    val dl = b / width - a / width
                    if (a == b || dc !in -1..1 || dl !in -1..1) continue
                    val run = hypot(dc * dx, dl * dy)
                    val speed = 6 * Math.exp(-3.5 * Math.abs((zb - za) / run + 0.05))
                    val t = best[a] + run / 1000 / speed * 60
                    if (t < best[b] - 1e-12) { best[b] = t; changed = true }
                }
            }
        }
        return best
    }

    @Test
    fun onTheFlatTheWayIsStraightAndTakesItsLengthAtFlatSpeed() {
        val flat = List(5 * 3) { 100.0 }
        val (path, minutes) = quickest(flat, 5, 30.0, 30.0, 5, 9)!!
        assertEquals(listOf(5, 6, 7, 8, 9), path)
        // 120 m at 6 e^-0.175 km/h.
        assertEquals(0.12 / (6 * Math.exp(-0.175)) * 60, minutes, 1e-12)
    }

    @Test
    fun aRidgeWithAGapIsWalkedRoundAndNoDataIsNotCrossed() {
        // 7 wide, 5 high, pixels 30 by 20 m (not square). A ridge 80 m high down column 3 but for a gap at the bottom; one
        // spike far out (400 m) off the way; heights in fractions of a metre elsewhere. The minutes are checked against
        // relaxing every step until nothing changes, and the way must go through the gap.
        val w = 7
        val heights = MutableList<Double?>(w * 5) { i -> 100.0 + 0.37 * (i % w) - 0.21 * (i / w) }
        for (l in 0..3) heights[l * w + 3] = 180.0
        heights[0 * w + 6] = 500.0
        val from = 1 * w + 0
        val to = 1 * w + 6
        val (path, minutes) = quickest(heights, w, 30.0, 20.0, from, to)!!
        assertEquals(from, path.first())
        assertEquals(to, path.last())
        assertTrue(4 * w + 3 in path, "through the gap: $path")
        assertEquals(relaxed(heights, w, 30.0, 20.0, from)[to], minutes, 1e-9)
        // Each step is to one of the eight round.
        path.zipWithNext().forEach { (a, b) -> assertTrue(Math.abs(a % w - b % w) <= 1 && Math.abs(a / w - b / w) <= 1) }

        // Shut the gap with no data: no way; an end on no data: none either.
        heights[4 * w + 3] = null
        assertNull(quickest(heights.map { if (it == 180.0) null else it }, w, 30.0, 20.0, from, to))
        assertNull(quickest(heights, w, 30.0, 20.0, 4 * w + 3, to))
    }

    @Test
    fun goingDownIsQuickerThanComingUp() {
        // A slope of 10% along a row of four: Tobler's speeds differ each way.
        val slope = List(4) { 100.0 + 3.0 * it }
        val up = quickest(slope, 4, 30.0, 30.0, 0, 3)!!.second
        val down = quickest(slope, 4, 30.0, 30.0, 3, 0)!!.second
        assertEquals(0.09 / (6 * Math.exp(-3.5 * 0.15)) * 60, up, 1e-12)
        assertEquals(0.09 / (6 * Math.exp(-3.5 * 0.05)) * 60, down, 1e-12)
    }

    @Test
    fun severalWaysOverOneGridAreEachTheQuickestAsRelaxingFindsThem() {
        // Rough ground by a fixed run of numbers, with holes, level stretches (ties) and a cliff; 13 by 9, not square pixels.
        val w = 13
        var n = 12345L
        val heights = List<Double?>(w * 9) {
            n = (n * 1103515245 + 12345) and 0x7fffffff
            when { n % 13 == 0L -> null; n % 7 == 0L -> 100.0; it % w > 9 -> 400.0 + n % 5; else -> 100.0 + (n % 600) / 10.0 }
        }
        val routes = Routes(DoubleArray(heights.size) { heights[it] ?: Double.NaN }, w, 30.0, 12.5)
        val ends = listOf(0, 5, 40, 62, 90, 116).filter { heights[it] != null }
        assertTrue(ends.size >= 4)
        for (a in ends) {
            val slow = relaxed(heights, w, 30.0, 12.5, a)
            for (b in ends) {
                val found = routes.quickest(a, b)
                if (slow[b].isInfinite()) { assertNull(found); continue }
                val (path, minutes) = found!!
                assertEquals(slow[b], minutes, 1e-9, "$a to $b")
                assertEquals(a to b, path.first() to path.last())
                assertTrue(path.none { heights[it] == null })
            }
        }
    }

    @Test
    fun aGridOfAMillionPixelsIsCrossedCornerToCorner() {
        val side = 1000
        val flat = Routes(DoubleArray(side * side) { 50.0 }, side, 30.0, 30.0)
        val (path, minutes) = flat.quickest(0, side * side - 1)!!
        assertEquals(side, path.size, "straight down the diagonal")
        assertEquals((side - 1) * 30 * Math.sqrt(2.0) / 1000 / (6 * Math.exp(-0.175)) * 60, minutes, 1e-6)
    }
}
