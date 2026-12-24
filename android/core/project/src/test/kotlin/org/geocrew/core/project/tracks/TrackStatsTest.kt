package org.geocrew.core.project.tracks

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackStatsTest {
    // At 34° north 0.0001° of latitude is 11.0920 m: the meridian's radius there, 6355284 m (a(1−e²)/(1−e² sin² φ)^1.5), times 1.745329e-6.
    private val step = 11.0920

    private fun spot(steps: Double, seconds: Int, height: Double? = null) = TrackSpot(108.0, 34.0 + steps * 1e-4, height, 4.0, 1_000_000L + seconds * 1000L)

    @Test
    fun `a walk with a stop and a pause`() {
        // Eleven steps of 11 m in 10 s each, ten minutes at an outcrop with the position wandering, and ten steps on; then a pause, 220 m and half an hour, and five steps.
        val out = List(11) { spot(it.toDouble(), it * 10) }
        val stay = List(10) { spot(10 + if (it % 2 == 0) 0.6 else -0.5, 160 + it * 60) }
        val on = List(10) { spot(11.5 + it, 710 + it * 10) }
        val after = List(6) { spot(40.0 + it, 2600 + it * 10) }
        val s = TrackStats.of(RecordedTrack("x", listOf(out + stay + on, after)))
        assertEquals(850_000L, s.recorded, "to 800 s, and 50 s after the pause")
        val stop = s.stops.single()
        // From the spot 15 m before it, or nearer, until the last near that: about the ten minutes.
        assertEquals(620_000.0, stop.millis.toDouble(), 40_000.0)
        assertEquals(34.0010, stop.latitude, 0.0001)
        assertEquals(s.recorded!! - stop.millis, s.moving)
        // 10 steps, 0.6, nine of 1.1 and one of 2.0 (from −0.5 to 1.5), nine, and five after the pause; not the 19.5 of the pause.
        assertEquals((10 + 0.6 + 9 * 1.1 + 2.0 + 9 + 5) * step, s.metres, 0.05)
        // On foot, 25 steps and what little of the stay lies outside the stop: eleven metres in ten seconds, however long one stood.
        assertEquals(27.0 * step, s.walked, 3 * step)
        assertEquals(1.1, s.speed!!, 0.15)
        assertEquals(1_000_000L, s.from)
        assertEquals(1_000_000L + 2_650_000L, s.to)
    }

    @Test
    fun `under trees a stop is as wide as the position is unsure, and crowded spots are soon looked through`() {
        // Twenty minutes with the position up to 22 m off either way of a tree, said to be good to 12 m.
        val stay = List(120) { spot(if (it % 2 == 0) 0.0 else 2.0, it * 10).copy(accuracy = 12.0) }
        val s = TrackStats.of(RecordedTrack(null, listOf(stay)))
        assertEquals(1_190_000L, s.stops.single().millis)
        assertEquals(0.0, s.walked, 0.01)
        assertEquals(119 * 2 * step, s.metres, 1.0)
        val crowd = List(200_000) { spot(0.0, it / 10_000) }
        val began = System.nanoTime()
        assertEquals(emptyList(), TrackStats.of(RecordedTrack(null, listOf(crowd))).stops)
        assertTrue(System.nanoTime() - began < 20_000_000_000L)
    }

    @Test
    fun `heights that jump about climb nothing, and a hill is climbed once`() {
        // Up 100 m and down 60 in steps of two, with 2 m of jumping about on it.
        val hill = List(51) { 500.0 + it * 2 } + List(30) { 600.0 - (it + 1) * 2 }
        val track = RecordedTrack(null, listOf(hill.mapIndexed { i, h -> spot(i.toDouble(), i * 10, h + if (i % 2 == 0) 1 else -1) }))
        val s = TrackStats.of(track)
        assertEquals(100.0, s.up!!, 6.0)
        assertEquals(60.0, s.down!!, 6.0)
        assertEquals(601.0, s.highest)
        val flat = TrackStats.of(RecordedTrack(null, listOf(List(500) { spot(it.toDouble(), it * 10, 500.0 + it % 5) })))
        assertEquals(0.0, flat.up)
        assertEquals(0.0, flat.down)
    }

    @Test
    fun `a track with no times or heights still has a length`() {
        val s = TrackStats.of(RecordedTrack(null, listOf(listOf(TrackSpot(108.0, 34.0), TrackSpot(108.0, 34.0001)), emptyList())))
        assertEquals(step, s.metres, 0.001)
        assertNull(s.recorded)
        assertNull(s.moving)
        assertNull(s.speed)
        assertNull(s.up)
        assertEquals(TrackSummary(0.0, null, null, null, null, emptyList(), null, null, null, null), TrackStats.of(RecordedTrack(null, emptyList())))
    }

    @Test
    fun `where it was at a time, and where there is no telling`() {
        val track = RecordedTrack(null, listOf(listOf(spot(0.0, 0, 100.0), spot(1.0, 10, 110.0), spot(1.5, 1000), spot(60.0, 2000)), listOf(spot(61.0, 3000), spot(62.0, 3010))))
        fun at(seconds: Double) = TrackStats.at(track, 1_000_000L + (seconds * 1000).toLong())
        val a = assertNotNull(at(2.5))
        assertEquals(34.000025, a.latitude, 1e-12)
        assertEquals(102.5, a.height)
        assertEquals(34.0001, at(10.0)!!.latitude, 1e-12)
        // Sixteen minutes on one spot, five metres apart: it stood there.
        assertNotNull(at(500.0))
        // Sixteen minutes and 640 m: it may have been anywhere; and nowhere before, in the pause, or after.
        assertNull(at(1500.0))
        assertNull(at(-1.0))
        assertNull(at(2500.0))
        assertNull(at(3011.0))
        assertEquals(34.0062, at(3010.0)!!.latitude, 1e-12)
    }
}
