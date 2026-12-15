package org.geocrew.core.project

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.core.project.Shapes.Xy

class VoronoiTest {
    private fun area(ring: List<Xy>): Double {
        var s = 0.0
        for (i in 0 until ring.size - 1) s += (ring[i].x - ring[0].x) * (ring[i + 1].y - ring[0].y) - (ring[i + 1].x - ring[0].x) * (ring[i].y - ring[0].y)
        return abs(s) / 2
    }

    @Test
    fun cellsSplitTheBoxBetweenNearestPointsAndARepeatedPointHasNone() {
        // Far from zero, in a zone's metres: two points 10 m apart east and west, one 10 m north of the
        // first, and the first again. Box 0..20 by 0..20 about the origin of the numbers.
        val x = 500000.0
        val y = 3300000.0
        val points = listOf(Xy(x + 5, y + 5), Xy(x + 15, y + 5), Xy(x + 5, y + 15), Xy(x + 5, y + 5))
        val box = Shapes.Box(x, y, x + 20, y + 20)
        val cells = Voronoi.cells(points, box)
        assertNull(cells[3], "the same spot as the first")
        // Worked by hand: the lines x = 10 and y = 10 and the line between the second and third, y = x.
        // First: 0..10 by 0..10, 100 m². Second: right of x = 10 and below y = x: 10 by 20 less the
        // triangle above y = x, 200 - 50 = 150. Third: the rest, 400 - 250 = 150.
        assertEquals(100.0, area(cells[0]!!), 1e-6)
        assertEquals(150.0, area(cells[1]!!), 1e-6)
        assertEquals(150.0, area(cells[2]!!), 1e-6)
        assertEquals(cells[0]!!.first(), cells[0]!!.last())
    }

    @Test
    fun theFrameIsLargerThanThePointsAndOnePointGetsTheWholeFrame() {
        val f = Voronoi.frame(listOf(Xy(0.0, 0.0), Xy(100.0, 50.0)))!!
        assertEquals(Shapes.Box(-10.0, -10.0, 110.0, 60.0), f)
        // One point: a pad of at least a metre, and the cell is all of it.
        val one = Voronoi.frame(listOf(Xy(3.0, 4.0)))!!
        assertEquals(4.0, area(Voronoi.cells(listOf(Xy(3.0, 4.0)), one).single()!!), 1e-12)
        assertNull(Voronoi.frame(emptyList()))
    }
}
