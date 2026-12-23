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
        // The square degree north of the equator, a part of the zone between two parallels: R² · Δλ · (sin 1° - sin 0°).
        val square = listOf(LatLng(0.0, 110.0), LatLng(0.0, 111.0), LatLng(1.0, 111.0), LatLng(1.0, 110.0))
        val degree = Math.toRadians(1.0)
        val area = 6_371_008.8 * 6_371_008.8 * degree * Math.sin(degree)
        // Length and azimuth are Android's own to reckon, and not there on this JVM.
        assertEquals(area, measures.show(MeasureMode.AREA, square)!!, area * 1e-9)
        assertEquals(MeasureMode.AREA to square, measuring.mode to measuring.points)
    }
}
