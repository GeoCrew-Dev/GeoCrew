package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CutsTest {
    private fun line(vararg p: DoubleArray) = p.toList()
    private fun p(vararg v: Double) = v
    private fun plain(pieces: List<List<DoubleArray>>) = pieces.map { piece -> piece.map { it.toList() } }

    @Test
    fun cutsGoWhereTheMetresSayAndOnTheLineAsItIsDrawn() {
        // Own coordinates in degrees, metres twice as far apart in x as the degrees say and with heights:
        // a cut 3 m along the first segment (4 m long) is three quarters along it in degrees, height too.
        val own = line(p(100.0, 30.0, 10.0), p(102.0, 30.0, 20.0), p(102.0, 31.0, 30.0))
        val metric = line(p(0.0, 0.0), p(4.0, 0.0), p(4.0, 3.0))
        assertEquals(
            listOf(
                listOf(listOf(100.0, 30.0, 10.0), listOf(101.5, 30.0, 17.5)),
                listOf(listOf(101.5, 30.0, 17.5), listOf(102.0, 30.0, 20.0)),
                listOf(listOf(102.0, 30.0, 20.0), listOf(102.0, 31.0, 30.0)),
            ),
            // A cut right on the bend at 4 m, given twice and out of order; 0 and 7 m (the ends) and 9 m are no cut.
            plain(Cuts.at(own, metric, listOf(4.0, 3.0, 0.0, 4.0, 7.0, 9.0, Double.NaN))),
        )
        // A metric line of another shape: the line stays whole.
        assertEquals(1, Cuts.at(own, metric.take(2), listOf(1.0)).size)
    }

    /** Points laid on the ends and the bend of a line, come out of another CRS a hair off: no piece too short to see, and the bend's cut on the bend. */
    @Test
    fun aCutAHairFromAnEndIsNoneAndOneAHairFromABendIsOnIt() {
        val own = line(p(100.0, 30.0), p(102.0, 30.0), p(102.0, 31.0))
        val metric = line(p(0.0, 0.0), p(4.0, 0.0), p(4.0, 3.0))
        val hair = 2e-6
        val expected = plain(Cuts.at(own, metric, listOf(4.0)))
        assertEquals(2, expected.size)
        for (cuts in listOf(listOf(hair, 4 - hair, 7 - hair), listOf(4 + hair), listOf(4 - hair, 4 + hair), listOf(4.0, 4 + hair, hair, hair / 2))) {
            assertEquals(expected, plain(Cuts.at(own, metric, cuts)), "$cuts")
        }
        // Two millimetres are a piece still.
        assertEquals(3, Cuts.at(own, metric, listOf(0.002, 4.0)).size)
        // But not where they come from points of another datum, millimetres off.
        assertEquals(expected, plain(Cuts.at(own, metric, listOf(0.002, 3.996, 4.003, 6.995), Cuts.LEAST_AT_POINTS)))
    }

    @Test
    fun everyStepLeavesWhatIsLeftAndAStepOfAMillimetreAlongAFarLineIsRefused() {
        val metric = line(p(0.0, 0.0), p(4.0, 0.0), p(4.0, 3.0))
        assertEquals(listOf(2.5, 5.0), Cuts.every(metric, 2.5, 10))
        // 7 m by exactly 3.5 m: the cut at the far end is no cut, so two pieces.
        assertEquals(2, Cuts.at(metric, metric, Cuts.every(metric, 3.5, 10)!!).size)
        assertNull(Cuts.every(line(p(0.0, 0.0), p(1e6, 0.0)), 0.001, 2_000_000))
    }

    @Test
    fun thePointNearestTheLineAndEachSegmentApart() {
        val metric = line(p(0.0, 0.0), p(4.0, 0.0), p(4.0, 3.0))
        // A point off the bend's outside is nearest the bend itself, 4 m along.
        val (along, off) = Cuts.nearest(metric, 5.0, -1.0)!!
        assertEquals(4.0, along, 1e-12)
        assertEquals(kotlin.math.sqrt(2.0), off, 1e-12)
        val (along2, off2) = Cuts.nearest(metric, 4.5, 1.5)!!
        assertEquals(5.5, along2, 1e-12)
        assertEquals(0.5, off2, 1e-12)
        assertNull(Cuts.nearest(emptyList(), 0.0, 0.0))
        // A repeated point is no segment.
        assertEquals(2, Cuts.segments(line(p(0.0, 0.0), p(0.0, 0.0), p(1.0, 0.0), p(1.0, 1.0))).size)
    }

    // Against looking at every point: what the box passes over must be only what is out of reach.
    @Test
    fun ofManyPointsThoseWithinReachOfALineAreFoundAndNoOthers() {
        val random = java.util.Random(12)
        val points = List(3000) { random.nextDouble() * 5000 - 2500 to random.nextDouble() * 5000 - 2500 }
        // Bent, back over itself, straight along an axis (a box of no height), of one spot, and closed.
        val lines = listOf(
            line(p(-1200.3, 40.7), p(311.9, -900.1), p(12.5, 1800.0), p(-1200.3, 40.7)), line(p(-2000.0, 7.25), p(1999.0, 7.25)),
            line(p(3.0, 4.0)), line(p(0.0, 0.0), p(500.0, 1.0), p(0.0, 2.0)),
        )
        for (l in lines) for (within in listOf(0.0, 0.5, 60.0, 4000.0)) {
            val each = points.mapNotNull { (x, y) -> Cuts.nearest(l, x, y)?.takeIf { it.second <= within }?.first }
            assertEquals(each, Cuts.nearestOf(l, points, within), "$within m")
        }
        // Just at the distance, off the end, off the side and on the line itself.
        val along = line(p(0.1, 0.3), p(100.1, 0.3))
        assertEquals(listOf(0.0, 50.0, 100.0), Cuts.nearestOf(along, listOf(-4.9 to 0.3, 50.1 to 5.3, 100.1 to 0.3, 50.0 to 5.4, 105.2 to 0.3), 5.0).map { Math.round(it * 1e6) / 1e6 })
        assertEquals(emptyList(), Cuts.nearestOf(emptyList(), points, 5.0))
    }
}
