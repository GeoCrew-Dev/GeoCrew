package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ScreenContoursTest {
    @Test
    fun `the interval goes by the zoom, and by the ground when that is steep or flat`() {
        assertEquals(20.0, ScreenContours.interval(13.0, 1000.0, 1500.0))
        assertEquals(10.0, ScreenContours.interval(15.0, 1000.0, 1200.0))
        // Two thousand metres on one screen: a hundred lines would run together.
        assertEquals(50.0, ScreenContours.interval(13.0, 500.0, 2500.0))
        // A plain: closer, but not without end.
        assertEquals(5.0, ScreenContours.interval(13.0, 400.0, 412.0))
        assertEquals(500.0, ScreenContours.interval(5.0, 0.0, 6000.0))
        for (zoom in 0..22) assertTrue(ScreenContours.interval(zoom.toDouble(), -400.0, 8800.0) in ScreenContours.INTERVALS)
    }

    @Test
    fun `every fifth line is a thick one, below the sea too`() {
        assertTrue(ScreenContours.major(1500.0, 20.0))
        assertFalse(ScreenContours.major(1520.0, 20.0))
        assertTrue(ScreenContours.major(0.0, 10.0))
        assertTrue(ScreenContours.major(-50.0, 10.0))
        assertFalse(ScreenContours.major(-40.0, 10.0))
        assertTrue(ScreenContours.major(2.5, 0.5))
    }

    @Test
    fun `Web Mercator there and back`() {
        // By pyproj, EPSG:4326 to EPSG:3857.
        val at = ScreenContours.toMercator(110.0, 34.0)
        assertEquals(12_245_143.9873, at.x, 1e-3)
        assertEquals(4_028_802.0261, at.y, 1e-3)
        val back = ScreenContours.fromMercator(at.x, at.y)
        assertEquals(110.0, back.x, 1e-9)
        assertEquals(34.0, back.y, 1e-9)
        assertEquals(300 to 150, ScreenContours.size(2000.0, -1000.0, 300))
    }
}
