package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AlongTest {
    private fun xy(vararg v: Double) = v

    @Test
    fun aPlaceIsPutOnTheSegmentAsTheLayerDrawsItAndASegmentOfNoLengthIsPassedBy() {
        // Own coordinates stretched unevenly from the metric ones: 10 own units are 1000 m on the first segment,
        // and the second, from (10, 0) to (10, 7), is 70 m; a repeated position between them has no length.
        val own = listOf(xy(0.0, 0.0, 100.0), xy(10.0, 0.0, 200.0), xy(10.0, 0.0, 200.0), xy(10.0, 7.0, 130.0))
        val metric = listOf(xy(0.0, 0.0), xy(1000.0, 0.0), xy(1000.0, 0.0), xy(1000.0, 70.0))
        // 250 m is a quarter of the first: own (2.5, 0), height a quarter of the way, 125.
        assertContentEquals(xy(2.5, 0.0, 125.0), Along.at(own, metric, 250.0))
        // 1035 m is half the second: (10, 3.5), height 165, by hand.
        assertContentEquals(xy(10.0, 3.5, 165.0), Along.at(own, metric, 1035.0))
        assertContentEquals(xy(0.0, 0.0, 100.0), Along.at(own, metric, 0.0))
        assertContentEquals(xy(10.0, 7.0, 130.0), Along.at(own, metric, 1070.0))
        assertNull(Along.at(own, metric, 1070.01))
        assertNull(Along.at(own, metric, -0.01))
        assertNull(Along.at(own, metric.dropLast(1), 10.0))
        assertNull(Along.at(own.take(1), metric.take(1), 0.0))
    }

    @Test
    fun aStepThatDoesNotDivideTheLineEndsWithTheEndAndTooManyAreRefused() {
        assertEquals(listOf(0.0, 300.0, 600.0, 900.0, 1070.0), Along.every(1070.0, 300.0, 1000))
        // 0.1 steps land on 0.3 with a rounding error of their own; no extra end point is made for it.
        assertEquals(4, Along.every(0.30000000000000004, 0.1, 1000)!!.size)
        assertEquals(listOf(0.0), Along.every(0.0, 5.0, 1000))
        // A line 300 m long but for a hair, as one comes out of another CRS: no second point on its end.
        assertEquals(listOf(0.0, 100.0, 200.0, 300.0), Along.every(300.000001, 100.0, 1000))
        assertEquals(listOf(0.0, 100.0, 200.0, 299.999999), Along.every(299.999999, 100.0, 1000))
        assertEquals(listOf(0.0, 100.0, 200.0, 299.99999995), Along.every(299.99999995, 100.0, 1000), "none past the end, where the line has no place for it")
        assertNull(Along.every(1000.0, 1.0, 1000))
        assertEquals(1001, Along.every(1000.0, 1.0, 1001)!!.size)
    }

    @Test
    fun theNearestPlaceComesInTheLayersOwnCoordinates() {
        val own = listOf(xy(0.0, 0.0), xy(10.0, 0.0))
        val metric = listOf(xy(0.0, 0.0), xy(1000.0, 0.0))
        // A point 30 m off the line, 400 m along: own (4, 0).
        val (along, off, place) = Along.nearest(own, metric, 400.0, -30.0)!!
        assertEquals(400.0, along, 1e-9)
        assertEquals(30.0, off, 1e-9)
        assertContentEquals(xy(4.0, 0.0), place)
        // Far past the end: the end, and how far from it.
        val past = Along.nearest(own, metric, 1300.0, 400.0)!!
        assertEquals(1000.0, past.first, 1e-9)
        assertEquals(500.0, past.second, 1e-9)
    }

    // Running sums of the Pythagorean lengths by hand: 0, 5 (3-4-5), 5 (no move), 15 (10 straight down), 15 + 1e-9.
    @Test
    fun howFarAlongCountsRepeatedPointsAsNoWayAndTinyStepsAsTheyAre() {
        val got = Along.cumulative(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(3.0, 4.0), doubleArrayOf(3.0, 4.0), doubleArrayOf(3.0, -6.0), doubleArrayOf(3.0 + 1e-9, -6.0)))
        assertEquals(listOf(0.0, 5.0, 5.0, 15.0), got.toList().take(4))
        assertEquals(15.0 + 1e-9, got[4], 1e-15)
        assertContentEquals(doubleArrayOf(), Along.cumulative(emptyList()))
        assertContentEquals(doubleArrayOf(0.0), Along.cumulative(listOf(doubleArrayOf(7.0, 7.0))))
    }
}
