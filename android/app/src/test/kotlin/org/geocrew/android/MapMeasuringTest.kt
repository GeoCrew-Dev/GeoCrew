package org.geocrew.android

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test
import org.maplibre.android.geometry.LatLng

class MapMeasuringTest {
    private val adding = PlacingState()
    private val draw = DrawingState()
    private val measuring = MeasuringState()
    private val measures = MapMeasuring(adding, draw, measuring)

    @Test
    fun aToolEndsWhatWasUnderWayAndTappedAgainStops() {
        adding.placing = true
        draw.start("路线", area = false)
        measures.startOrStop(MeasureMode.DISTANCE)
        assertEquals(false to null, adding.placing to draw.drawing)
        measuring.tap(LatLng(30.0, 110.0))
        // Another one starts anew, the same one stops.
        measures.startOrStop(MeasureMode.AREA)
        assertEquals(MeasureMode.AREA to emptyList<LatLng>(), measuring.mode to measuring.points)
        measures.startOrStop(MeasureMode.AREA)
        assertNull(measuring.mode)
    }

    @Test
    fun aMeasurementAskedForThrowsNothingAway() {
        val points = listOf(LatLng(0.0, 110.0), LatLng(1.0, 110.0))
        adding.placing = true
        assertNull(measures.show(MeasureMode.DISTANCE, points))
        assertEquals(true, adding.placing)
        adding.placing = false
        draw.start("路线", area = false)
        assertNull(measures.show(MeasureMode.DISTANCE, points))
        assertEquals("路线", draw.drawing?.layer)
        assertNull(measuring.mode)
        draw.drawing = null
        // A degree of the meridian from the equator on is 110 574 m on the ellipsoid, and lies due north.
        assertEquals(110_574.0, measures.show(MeasureMode.DISTANCE, points)!!, 2.0)
        assertEquals(points, measuring.points)
        assertEquals(0.0, measures.show(MeasureMode.AZIMUTH, points)!!, 1e-6)
        assertEquals(180.0, measures.show(MeasureMode.AZIMUTH, points.reversed())!!, 1e-6)
    }
}
