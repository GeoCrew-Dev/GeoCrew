package org.geocrew.core.project.tracks

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Shapes.Xy

// Places are put beside the lines with Geodesic.destination (Vincenty, checked against GeographicLib elsewhere), so what is
// expected does not come from LineWalk's own flat reckoning.
class LineWalkTest {
    private val start = Xy(108.95, 34.21)

    private fun go(from: Xy, azimuth: Double, metres: Double) = Geodesic.destination(from, azimuth, metres)

    // East 1000 m, then north 500 m.
    private val corner = go(start, 90.0, 1000.0)
    private val bend = listOf(start, corner, go(corner, 0.0, 500.0))

    private var time = 0L
    private fun LineWalk.at(place: Xy, accuracy: Double? = 5.0) = move(place, accuracy, time.also { time += 2_000 })!!

    @Test
    fun saysHowFarAlongAndHowFarOff() {
        val walk = LineWalk(listOf(bend), 30.0)
        assertEquals(1500.0, walk.total, 0.01)
        val (a, none) = walk.at(go(go(start, 90.0, 400.0), 0.0, 12.0))
        assertNull(none)
        assertEquals(400.0, a.along, 0.1)
        assertEquals(1100.0, a.left, 0.1)
        assertEquals(12.0, a.off, 0.05)
        // To the place 25 m further on: 25 m east and 12 m south.
        assertEquals(90 + Math.toDegrees(kotlin.math.atan2(12.0, 25.0)), a.bearing!!, 0.3)
        val (b, _) = walk.at(go(go(corner, 0.0, 300.0), 90.0, 20.0))
        assertEquals(1300.0, b.along, 0.1)
        assertEquals(20.0, b.off, 0.05)
        assertEquals(false, b.strayed)
    }

    @Test
    fun strayingIsToldOnceAndAgainAfterAMinute() {
        val walk = LineWalk(listOf(bend), 30.0)
        fun off(metres: Double, accuracy: Double? = 5.0) = walk.at(go(go(start, 90.0, 400.0), 180.0, metres), accuracy)
        assertNull(off(34.0).second, "within what the position may be off")
        assertNull(off(60.0).second, "one position alone may be wrong")
        val (place, event) = off(60.0)
        assertEquals(WalkEvent.STRAYED, event)
        assertEquals(true, place.strayed)
        assertTrue(place.bearing!!.let { it < 1 || it > 359 }, "straight back north: ${place.bearing}")
        val later = List(35) { off(80.0).second }
        assertEquals(listOf(WalkEvent.STILL_AWAY), later.filterNotNull())
        assertNull(off(25.0).second, "nearly back")
        assertEquals(WalkEvent.BACK, off(15.0).second)
        assertNull(off(15.0).second)
        // Under trees the position is 60 m off: no telling.
        assertTrue(List(5) { off(200.0, 60.0) }.all { it.second == null && !it.first.strayed })
        // A phone that does not say how good it is.
        assertEquals(listOf(null, WalkEvent.STRAYED), List(2) { off(40.0, null).second })
    }

    @Test
    fun outAndBackTheSameWayGoesOn() {
        val far = go(start, 90.0, 600.0)
        val walk = LineWalk(listOf(listOf(start, far, start)), 30.0)
        val seen = (0..12).map { walk.at(go(start, 90.0, it * 50.0)).first.along } + (11 downTo 0).map { walk.at(go(start, 90.0, it * 50.0)) }.map { it.first.along }
        for ((i, along) in seen.withIndex()) assertEquals(i * 50.0, along, 0.2, "step $i")
        assertEquals(0.0, walk.at(start).first.left, 0.1)
    }

    @Test
    fun aRoundBeginsAtItsBeginningAndACrossingGoesStraightOn() {
        // A square of 400 m, walked round: where it begins is where it ends.
        val b = go(start, 90.0, 400.0)
        val c = go(b, 0.0, 400.0)
        val d = go(start, 0.0, 400.0)
        val round = LineWalk(listOf(listOf(start, b, c, d, start)), 30.0)
        val (first, event) = round.at(start)
        assertEquals(0.0, first.along, 0.1)
        assertNull(event, "not there yet")
        // A figure of eight: at the crossing it is the way one came that goes on.
        val eight = LineWalk(listOf(listOf(start, c, b, d)), 30.0)
        val middle = Geodesic.distance(start, c) / 2
        val steps = (0..10).map { eight.at(go(start, Geodesic.azimuth(start, c)!!, it * middle / 5)).first.along }
        for ((i, along) in steps.withIndex()) assertEquals(i * middle / 5, along, 0.5, "step $i")
    }

    @Test
    fun theEndIsToldOnce() {
        val walk = LineWalk(listOf(bend), 30.0)
        fun near(metres: Double) = walk.at(go(corner, 0.0, 500 - metres)).second
        assertNull(near(20.0))
        assertEquals(listOf(WalkEvent.ARRIVED, null, null), listOf(near(10.0), near(5.0), near(18.0)))
        assertNull(near(3.0))
        near(200.0)
        assertEquals(WalkEvent.ARRIVED, near(3.0))
    }

    @Test
    fun theWayBetweenTwoPartsIsNotPartOfIt() {
        val second = go(start, 0.0, 300.0)
        val walk = LineWalk(listOf(listOf(start, corner), listOf(start), emptyList(), listOf(second, second, go(second, 90.0, 200.0))), 30.0)
        assertEquals(1200.0, walk.total, 0.01)
        assertEquals(1050.0, walk.at(go(second, 90.0, 50.0)).first.along, 0.1)
        // Half way between the two parts one is far off both.
        val between = go(go(start, 0.0, 150.0), 90.0, 100.0)
        assertEquals(150.0, walk.at(between).first.off, 0.3)
    }

    @Test
    fun whatIsNoLineIsNotWalked() {
        assertNull(LineWalk(emptyList(), 30.0).move(start, 5.0, 0))
        assertNull(LineWalk(listOf(listOf(start, start)), 30.0).move(start, 5.0, 0))
        assertEquals(0.0, LineWalk(listOf(listOf(start)), 30.0).total)
    }

    @Test
    fun acrossTheDateLineAndFarNorth() {
        val a = Xy(179.999, 70.0)
        val walk = LineWalk(listOf(listOf(a, Xy(-179.99, 70.0))), 30.0)
        val (place, _) = walk.at(go(go(a, 90.0, 100.0), 0.0, 20.0))
        assertEquals(100.0, place.along, 0.5)
        assertEquals(20.0, place.off, 0.2)
    }

    @Test
    fun aLongTracksHundredThousandSpotsAreKeptUpWith() {
        val long = List(100_000) { Xy(108.0 + it * 2e-5, 34.0 + 0.001 * kotlin.math.sin(it * 0.01)) }
        val walk = LineWalk(listOf(long), 30.0)
        val began = System.nanoTime()
        repeat(50) { walk.at(long[1_000 + it * 10]) }
        assertTrue(System.nanoTime() - began < 2_000_000_000L)
        assertTrue(abs(walk.at(long[1_500]).first.off) < 0.01)
    }
}
