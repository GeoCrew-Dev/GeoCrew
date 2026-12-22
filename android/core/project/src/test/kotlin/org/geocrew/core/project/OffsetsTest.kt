package org.geocrew.core.project

import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.core.project.Shapes.Xy

class OffsetsTest {
    private fun assertNear(expected: Xy, actual: Xy, tolerance: Double = 1e-9) {
        assertEquals(expected.x, actual.x, tolerance, "x")
        assertEquals(expected.y, actual.y, tolerance, "y")
    }

    @Test
    fun aStraightLineMovesSidewaysAndACornerMeetsAtItsMitre() {
        // East along y = 0: 10 to the left is y = 10, to the right y = −10.
        assertEquals(listOf(Xy(0.0, 10.0), Xy(100.0, 10.0)), Offsets.beside(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0)), 10.0))
        assertEquals(listOf(Xy(0.0, -10.0), Xy(100.0, -10.0)), Offsets.beside(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0)), -10.0))
        // East then north, a left turn of 90°: 10 to the left, the inner corner is where y = 10 meets x = 90.
        val left = Offsets.beside(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0), Xy(100.0, 100.0)), 10.0)!!
        assertEquals(3, left.size)
        assertNear(Xy(90.0, 10.0), left[1])
        // To the right the outer corner: y = −10 meets x = 110, 10√2 from the corner, within the limit.
        val right = Offsets.beside(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0), Xy(100.0, 100.0)), -10.0)!!
        assertNear(Xy(110.0, -10.0), right[1])
        assertEquals(10 * sqrt(2.0), hypot(right[1].x - 100.0, right[1].y), 1e-9)
    }

    @Test
    fun aSharpTurnIsCutAcrossAndRepeatsAndTinyLinesStillWork() {
        // East, then back west-north-west almost on itself: the mitre would reach far, so two points.
        val sharp = Offsets.beside(listOf(Xy(0.0, 0.0), Xy(100.0, 0.0), Xy(0.0, 5.0)), -10.0)!!
        assertEquals(4, sharp.size)
        assertNear(Xy(100.0, -10.0), sharp[1])
        // The second side's right normal: (−100, 5) turned clockwise is (5, 100)/|.| → 10 of it from (100, 0).
        val l = hypot(100.0, 5.0)
        assertNear(Xy(100.0 + 5 / l * 10, 100 / l * 10), sharp[2])
        // A repeated point is no side of its own; a point repeated is no line.
        assertEquals(listOf(Xy(0.0, 1.0), Xy(10.0, 1.0)), Offsets.beside(listOf(Xy(0.0, 0.0), Xy(0.0, 0.0), Xy(10.0, 0.0)), 1.0))
        assertNull(Offsets.beside(listOf(Xy(3.0, 3.0), Xy(3.0, 3.0)), 1.0))
        assertNull(Offsets.beside(listOf(Xy(0.0, 0.0), Xy(1.0, 0.0)), Double.NaN))
        // Very small numbers: a 1 µm line moved 1 µm, off the grid.
        val tiny = Offsets.beside(listOf(Xy(0.3e-6, 0.7e-6), Xy(1.3e-6, 0.7e-6)), 1e-6)!!
        assertNear(Xy(0.3e-6, 1.7e-6), tiny[0], 1e-18)
        // A straight run with a middle point changes nothing.
        assertNear(Xy(5.0, 2.0), Offsets.beside(listOf(Xy(0.0, 0.0), Xy(5.0, 0.0), Xy(10.0, 0.0)), 2.0)!![1])
    }

    // Round a square of 100 each way, anticlockwise from its lower left, inside is on the left: 10 in from each side by hand.
    @Test
    fun aClosedLineGivesAClosedOneWithACornerWhereItBegins() {
        val square = listOf(Xy(0.0, 0.0), Xy(100.0, 0.0), Xy(100.0, 100.0), Xy(0.0, 100.0), Xy(0.0, 0.0))
        for ((d, near, far) in listOf(Triple(10.0, 10.0, 90.0), Triple(-10.0, -10.0, 110.0))) {
            val beside = Offsets.beside(square, d)!!
            assertEquals(5, beside.size)
            listOf(Xy(near, near), Xy(far, near), Xy(far, far), Xy(near, far), Xy(near, near)).zip(beside).forEach { (e, a) -> assertNear(e, a) }
            assertEquals(beside.first(), beside.last(), "closed, to the last digit")
        }
        // Begun at the point of a needle, 100 long and 5 wide at the back: outside, that corner is cut across, and still closed.
        val needle = Offsets.beside(listOf(Xy(0.0, 0.0), Xy(100.0, -2.5), Xy(100.0, 2.5), Xy(0.0, 0.0)), -1.0)!!
        assertEquals(5, needle.size)
        assertEquals(needle.first(), needle.last())
        // Off the point by the distance to either side: down and up by 100 and across by 2.5 of the side's length.
        val l = hypot(100.0, 2.5)
        assertNear(Xy(-2.5 / l, -100 / l), needle[0])
        assertNear(Xy(-2.5 / l, 100 / l), needle[3])
        // There and back again is no ring, only a line that turns round: 1 beside it going, 1 beside it coming back.
        val back = Offsets.beside(listOf(Xy(0.0, 0.0), Xy(10.0, 0.0), Xy(0.0, 0.0)), 1.0)!!
        listOf(Xy(0.0, 1.0), Xy(10.0, 1.0), Xy(10.0, -1.0), Xy(0.0, -1.0)).zip(back).forEach { (e, a) -> assertNear(e, a) }
        assertEquals(4, back.size)
    }
}
