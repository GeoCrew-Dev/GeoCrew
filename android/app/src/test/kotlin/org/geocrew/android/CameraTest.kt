package org.geocrew.android

import androidx.camera.core.ImageCapture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CameraTest {
    @Test
    fun tappingTheFlashGoesRoundItsThreeWays() {
        assertEquals(listOf(Flash.AUTO, Flash.ON, Flash.OFF), generateSequence(Flash.OFF.next) { it.next }.take(3).toList())
        assertEquals(listOf(ImageCapture.FLASH_MODE_OFF, ImageCapture.FLASH_MODE_AUTO, ImageCapture.FLASH_MODE_ON), Flash.entries.map { it.mode })
    }

    @Test
    fun theZoomIsSaidToATenthAndNotAtAllAtOne() {
        assertEquals("2.5×", zoomText(2.5f))
        assertEquals("10×", zoomText(10f))
        assertEquals("0.6×", zoomText(0.6f), "a wide camera")
        assertEquals("2×", zoomText(1.96f), "rounded, with no .0 after it")
        assertEquals("0.9×", zoomText(0.94f))
        assertNull(zoomText(1f))
        // Fingers rarely stop at one: what rounds to it is not said either.
        assertNull(zoomText(1.04f))
        assertNull(zoomText(null), "no camera yet")
        assertNull(zoomText(Float.NaN))
        assertNull(zoomText(0f))
    }
}
