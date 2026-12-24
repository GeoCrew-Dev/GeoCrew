package org.geocrew.core.project.tracks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class TrackTimelineTest {
    private val step = 11.0920 // metres to 0.0001° of latitude at 34° (TrackStatsTest)

    private fun spot(steps: Double, seconds: Int, height: Double? = null) = TrackSpot(108.0, 34.0 + steps * 1e-4, height, 4.0, 5_000_000L + seconds * 1000L)

    @Test
    fun `it goes on where the track did, over a pause at once`() {
        val line = TrackTimeline(RecordedTrack(null, listOf(List(7) { spot(it.toDouble(), it * 10, 100.0 + it) }, listOf(spot(50.0, 5000), spot(56.0, 5060)))))
        assertEquals(120_000L, line.length)
        assertEquals(12 * step, line.metres, 0.01)
        val a = line.moment(25_000)
        assertEquals(34.00025, a.spot.latitude, 1e-12)
        assertEquals(102.5, a.spot.height)
        assertEquals(5_025_000L, a.spot.time)
        assertEquals(2.5 * step, a.metres, 0.01)
        assertEquals(step / 10, a.speed!!, 1e-4)
        // The last moment before the pause, and thirty seconds after it: the clock jumps on.
        val b = line.moment(90_000)
        assertEquals(5_000_000L + 5_030_000L, b.spot.time)
        assertEquals(9 * step, b.metres, 0.01)
        assertEquals(34.0056, line.moment(999_999).spot.latitude, 1e-12)
        assertEquals(34.0, line.moment(-5).spot.latitude, 1e-12)
    }

    @Test
    fun `a clock set back on the way, and a track of one spot`() {
        val line = TrackTimeline(RecordedTrack(null, listOf(listOf(spot(0.0, 100), spot(1.0, 110), spot(2.0, 50), spot(3.0, 120)))))
        assertEquals(20_000L, line.length)
        assertEquals(3 * step, line.moment(20_000).metres, 0.01)
        val one = TrackTimeline(RecordedTrack(null, listOf(listOf(spot(0.0, 0)))))
        assertEquals(0L, one.length)
        assertNull(one.moment(0).speed)
        assertFailsWith<IllegalArgumentException> { TrackTimeline(RecordedTrack(null, listOf(listOf(TrackSpot(1.0, 2.0))))) }
    }
}
