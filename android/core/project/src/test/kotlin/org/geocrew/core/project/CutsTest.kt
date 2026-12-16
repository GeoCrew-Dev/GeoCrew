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
}
