package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy

/** Stopping something slow part way (ADR 0010). */
class LongWorkTest {
    private fun <T> under(work: LongWork, block: () -> T): T {
        LongWork.current.set(work)
        try {
            return block()
        } finally {
            LongWork.current.remove()
        }
    }

    // Stops at its [at]th look.
    private class StopsAt(private val at: Int) : LongWork() {
        var looks = 0

        override fun stopping() = ++looks >= at
    }

    @Test
    fun withNobodyWatchingNothingIsStopped() {
        assertNull(LongWork.current.get())
        LongWork.check()
        LongWork.at(0, 5)
        LongWork.last()
        assertEquals(listOf(2, 4), listOf(1, 2).mapChecked { it * 2 })
        assertEquals(listOf("0a", "1b"), listOf("a", "b").mapCounted { i, s -> "$i$s" })
    }

    @Test
    fun itStopsAtTheNextLookAfterBeingAsked() {
        val work = LongWork()
        val done = ArrayList<Int>()
        under(work) {
            assertFailsWith<LongWork.Stopped> {
                (0 until 10).toList().mapCounted { i, _ ->
                    done += i
                    if (i == 3) assertTrue(work.stop())
                }
            }
        }
        assertEquals(listOf(0, 1, 2, 3), done)
    }

    @Test
    fun askedBeforeTheLastLookItStopsAndAfterItItDoesNot() {
        val asked = LongWork().also { assertTrue(it.stop()) }
        under(asked) { assertFailsWith<LongWork.Stopped> { LongWork.last() } }
        val late = LongWork()
        under(late) {
            LongWork.last()
            assertFalse(late.stop(), "it says it is too late")
            LongWork.check()
            LongWork.at(1, 2)
            LongWork.last()
        }
    }

    @Test
    fun itSaysHowFarItIsNowAndThenAndNotForEveryItem() {
        val said = ArrayList<Pair<Int, Int>>()
        under(LongWork { at, of -> said += at to of }) { for (i in 0 until 100_000) LongWork.at(i, 100_000) }
        assertEquals(1 to 100_000, said.first(), "the first at once, counted from 1")
        assertTrue(said.size < 1000, "said ${said.size} times")
        assertEquals(said, said.sortedBy { it.first })
        val slow = ArrayList<Int>()
        under(LongWork { at, _ -> slow += at }) { for (i in 0 until 3) { LongWork.at(i, 3); Thread.sleep(200) } }
        assertEquals(listOf(1, 2, 3), slow)
    }

    // The three that take longest look as they go: at each point, or every so many steps of the way.
    @Test
    fun cellsClustersAndRoutesLookAsTheyGo() {
        val points = (0 until 400).map { Xy((it * 37 % 101).toDouble(), (it * 53 % 97) + it / 1000.0) }
        val cells = StopsAt(200)
        under(cells) { assertFailsWith<LongWork.Stopped> { Voronoi.cells(points, Voronoi.frame(points)!!) } }
        val clusters = StopsAt(200)
        under(clusters) { assertFailsWith<LongWork.Stopped> { Clusters.of(points, 3.0, 2) } }
        // 200 by 200 pixels on a slope: 40,000 to go on from at most, a look every 1024.
        val heights = DoubleArray(40_000) { it % 200 * 0.5 }
        val route = StopsAt(20)
        under(route) { assertFailsWith<LongWork.Stopped> { Routes(heights, 200, 30.0, 30.0).quickest(0, 39_999) } }
        val free = StopsAt(Int.MAX_VALUE)
        assertEquals(Routes(heights, 200, 30.0, 30.0).quickest(0, 39_999), under(free) { Routes(heights, 200, 30.0, 30.0).quickest(0, 39_999) })
        assertTrue(free.looks in 20..40, "${free.looks} looks")
    }
}
