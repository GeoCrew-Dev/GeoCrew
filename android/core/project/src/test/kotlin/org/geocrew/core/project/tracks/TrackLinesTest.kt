package org.geocrew.core.project.tracks

import kotlin.test.Test
import kotlin.test.assertEquals

class TrackLinesTest {
    private fun spot(i: Int) = TrackSpot(108.0 + i * 1e-4 + 3e-8, 34.0, 500.0 + i, null, i * 1000L)
    private val track = RecordedTrack("x", listOf(List(5) { spot(it) }, List(5) { spot(5 + it) }))
    private fun place(i: Int) = 108.0 + i * 1e-4 to 34.0

    @Test
    fun `a line as recorded has every time, and shows the pause`() {
        val found = TrackLines.spots(track, List(10, ::place))
        assertEquals(List<Long?>(10) { it * 1000L }, found.map { it.spot?.time })
        assertEquals(listOf(5), found.indices.filter { found[it].afterPause })
    }

    @Test
    fun `vertices moved, put in and taken out since`() {
        // Without 3 and 5, one put in between 6 and 7, and 8 moved ten metres.
        val line = listOf(place(0), place(1), place(2), place(4), place(6), 108.00065 to 34.0, place(7), 108.0008 to 34.0001, place(9))
        val found = TrackLines.spots(track, line)
        assertEquals(listOf(0L, 1000L, 2000L, 4000L, 6000L, null, 7000L, null, 9000L), found.map { it.spot?.time })
        assertEquals(listOf(4), found.indices.filter { found[it].afterPause }, "the pause was before 5, which is gone")
    }

    @Test
    fun `a place passed twice has its two times, and a line turned round or of something else none`() {
        val loop = RecordedTrack(null, listOf(listOf(spot(0), spot(1), spot(0).copy(time = 9000L))))
        assertEquals(listOf<Long?>(0L, 1000L, 9000L), TrackLines.spots(loop, listOf(place(0), place(1), place(0))).map { it.spot?.time })
        assertEquals(List<Long?>(10) { null }, TrackLines.spots(track, List(10) { place(9 - it) }).map { it.spot?.time })
        assertEquals(listOf<Long?>(null, null), TrackLines.spots(track, listOf(place(0).copy(second = 35.0), place(1).copy(second = 35.0))).map { it.spot?.time })
        assertEquals(emptyList(), TrackLines.spots(track, emptyList()))
    }
}
