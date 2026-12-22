package org.geocrew.core.project

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import org.geocrew.core.project.Shapes.Xy

class LineClipTest {
    private fun length(pieces: List<Pair<Xy, Xy>>) = pieces.sumOf { (a, b) -> hypot(b.x - a.x, b.y - a.y) }
    private fun square(x0: Double, y0: Double, x1: Double, y1: Double) = listOf(Xy(x0, y0), Xy(x1, y0), Xy(x1, y1), Xy(x0, y1), Xy(x0, y0))

    @Test
    fun aLineAlongTheEdgeTwoAreasShareLiesInBoth() {
        val west = listOf(square(0.0, 0.0, 10.0, 10.0))
        val east = listOf(square(10.0, 0.0, 20.0, 10.0))
        // Up the shared edge x = 10 from y = −5 to 15: 10 of its 20 lie on the edge.
        val line = listOf(Xy(10.0, -5.0), Xy(10.0, 15.0))
        assertEquals(10.0, length(LineClip.inside(line, west)), 1e-12)
        assertEquals(10.0, length(LineClip.inside(line, east)), 1e-12)
    }

    @Test
    fun aLineOffTheGridIsCutAtEveryEdgeAndAHoleTakesItsShare() {
        // A square 0..10 with a hole 4..6 × 4..6; a line from (−1.3, 5.1) to (12.7, 5.1), off the grid's lines.
        val rings = listOf(square(0.0, 0.0, 10.0, 10.0), square(4.0, 4.0, 6.0, 6.0))
        val line = listOf(Xy(-1.3, 5.1), Xy(5.0, 5.1), Xy(12.7, 5.1))
        val pieces = LineClip.inside(line, rings)
        // By hand: inside from x = 0 to 4 and from 6 to 10, the hole's 2 left out: 8.
        assertEquals(8.0, length(pieces), 1e-12)
        assertEquals(2, pieces.size)
        assertEquals(0.0, pieces[0].first.x, 1e-12)
        assertEquals(4.0, pieces[0].second.x, 1e-12)
        assertEquals(6.0, pieces[1].first.x, 1e-12)
        assertEquals(10.0, pieces[1].second.x, 1e-12)
        // A diagonal from corner to far corner: √2 · 10 less the hole's diagonal √2 · 2.
        assertEquals(hypot(8.0, 8.0), length(LineClip.inside(listOf(Xy(0.0, 0.0), Xy(10.0, 10.0)), rings)), 1e-9)
        // Wholly outside, and touching a corner only: nothing.
        assertEquals(0.0, length(LineClip.inside(listOf(Xy(11.0, 0.0), Xy(20.0, 9.0)), rings)))
        assertEquals(0.0, length(LineClip.inside(listOf(Xy(10.0, 10.0), Xy(20.0, 20.0)), rings)), 1e-12)
    }

    @Test
    fun aLineThatBendsIsMeasuredRoundItsBends() {
        val rings = listOf(square(0.0, 0.0, 10.0, 10.0))
        // Three sides of a square within the area, 2 + 3 + 2: end to end it is only 3.
        val bent = listOf(Xy(2.0, 2.0), Xy(2.0, 4.0), Xy(5.0, 4.0), Xy(5.0, 2.0))
        assertEquals(7.0, length(LineClip.inside(bent, rings)), 1e-12)
        // A closed line, a pond's shore, comes back to where it starts and is still 10 long.
        assertEquals(10.0, length(LineClip.inside(bent + bent.first(), rings)), 1e-12)
        // In and out over the edge at x = 10, bending outside: 3 in and 3 back.
        assertEquals(6.0, length(LineClip.inside(listOf(Xy(7.0, 1.0), Xy(12.0, 1.0), Xy(12.0, 6.0), Xy(7.0, 6.0)), rings)), 1e-12)
    }
}
