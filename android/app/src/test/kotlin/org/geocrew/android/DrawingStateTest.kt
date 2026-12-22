package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.maplibre.android.geometry.LatLng

// Drawing a line or an area, and measuring, tap by tap as the map does it; each expected shape followed by hand.
class DrawingStateTest {
    private fun at(i: Int) = LatLng(30.0 + i, 114.0 - i)

    private fun DrawingState.places() = drawing?.vertices?.map { (it.latitude - 30).toInt() }

    // A line of the places 0, 1, 2, each tapped where there was nothing.
    private fun line() = DrawingState().apply {
        start("路线", area = false)
        for (i in 0..2) tap(null, null) { at(i) }
    }

    @Test
    fun aTapAddsPicksPutsDownOrPutsInBetween() {
        val s = line()
        assertEquals(listOf(0, 1, 2), s.places())
        assertEquals(3, s.history.size)
        s.tap(1, null) { error("a tap on a vertex puts none there") }
        assertEquals(1, s.drawing?.picked)
        s.tap(1, null) { error("again puts it down") }
        assertNull(s.drawing?.picked)
        s.tap(1, 1 to at(9)) { error("the vertex is nearer") }
        assertEquals(1, s.drawing?.picked)
        s.tap(null, null) { error("elsewhere the pick is put down first") }
        assertNull(s.drawing?.picked)
        assertEquals(3, s.history.size, "picking is no change to go back on")
        s.tap(null, 2 to at(7)) { error("in between") }
        assertEquals(listOf(0, 1, 7, 2), s.places())
        assertEquals(2, s.drawing?.picked)
        s.undo()
        assertEquals(listOf(0, 1, 2), s.places())
        assertNull(s.drawing?.picked)
    }

    @Test
    fun theCrosshairAddsMovesAndDeletesVertices() {
        val s = line()
        s.addVertex(at(3))
        assertEquals(listOf(0, 1, 2, 3), s.places())
        s.tap(0, null) { at(0) }
        s.addVertex(at(8))
        assertEquals(listOf(0, 8, 1, 2, 3), s.places())
        assertEquals(1, s.drawing?.picked, "the new one is picked")
        // Moved: where the crosshair snaps, before where it stands.
        s.drawing = s.drawing?.copy(moving = true)
        s.center = at(5)
        s.snapped = at(6)
        s.putVertex()
        assertEquals(listOf(0, 6, 1, 2, 3), s.places())
        assertEquals(false, s.drawing?.moving)
        val changes = s.history.size
        s.drawing = s.drawing?.copy(moving = true)
        s.putVertex()
        assertEquals(changes, s.history.size, "put down where it was is no change")
        s.deleteVertex()
        assertEquals(listOf(0, 1, 2, 3), s.places())
        s.deleteVertex()
        assertEquals(listOf(0, 1, 2, 3), s.places(), "none is picked")
        repeat(changes + 1) { s.undo() }
        assertEquals(emptyList<Int>(), s.places())
        s.undo()
        assertEquals(emptyList<Int>(), s.places(), "nothing left to go back on")
    }

    @Test
    fun backGoesAStepAtATimeAndCancellingAsksOnceThereAreChanges() {
        val s = line()
        s.tap(2, null) { at(2) }
        s.drawing = s.drawing?.copy(moving = true)
        s.back()
        assertEquals(false to 2, s.drawing?.let { it.moving to it.picked })
        s.back()
        assertNull(s.drawing?.picked)
        s.cancel()
        assertEquals(true, s.cancelling)
        assertEquals(listOf(0, 1, 2), s.places(), "it waits for the answer")
        repeat(3) { s.back() }
        assertEquals(emptyList<Int>(), s.places())
        s.back()
        assertNull(s.drawing)
        s.start("地块", area = true)
        s.cancelling = false
        s.cancel()
        assertNull(s.drawing, "nothing was drawn: nothing to ask")
        assertEquals(false, s.cancelling)
        // Without a drawing nothing happens.
        s.addVertex(at(1)); s.putVertex(); s.unpick(); s.stopMoving(); s.back(); s.tap(null, null) { at(1) }
        assertNull(s.drawing)
    }

    @Test
    fun measuringTakesPointsAsItsModeDoes() {
        val m = MeasuringState()
        m.tap(at(1))
        assertEquals(emptyList<LatLng>(), m.points, "not measuring")
        m.start(MeasureMode.AZIMUTH)
        for (i in 1..3) m.tap(at(i))
        assertEquals(listOf(at(3)), m.points, "a third point starts again")
        m.start(MeasureMode.DISTANCE, listOf(at(1), at(2)))
        m.tap(at(3))
        m.undo()
        assertEquals(listOf(at(1), at(2)), m.points)
        m.clear()
        assertEquals(MeasureMode.DISTANCE to emptyList(), m.mode to m.points)
        m.stop()
        assertNull(m.mode)
    }
}
