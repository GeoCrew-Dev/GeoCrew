package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

class MapToolsTest {
    @Test
    fun lineationsAreMeasuredForTheMomentFromTheMeasuringTools() {
        assertEquals(R.string.menu_measure, MapTool.LINEATION.group)
        assertEquals(R.string.clino_line_title, MapTool.LINEATION.label)
        assertEquals(MapTool.CLINOMETER.ordinal + 1, MapTool.LINEATION.ordinal, "next to the attitude, in the menu")
    }

    @Test
    fun fieldStatisticsAreAnAnalysis() {
        assertEquals(R.string.menu_analysis, MapTool.STATISTICS.group)
        assertEquals("statistics", MapTool.STATISTICS.id)
        assertEquals(R.string.menu_analysis, MapTool.BUFFER.group)
        assertEquals(R.string.menu_analysis, MapTool.CONTOUR.group)
        assertEquals(R.string.menu_analysis, MapTool.SIMPLIFY.group)
        assertEquals(R.string.menu_analysis, MapTool.CLIP.group)
        assertEquals(R.string.menu_analysis, MapTool.MAKE_VALID.group)
        assertEquals(R.string.menu_analysis, MapTool.EXPLODE.group)
        assertEquals(R.string.menu_analysis, MapTool.ERASE.group)
        assertEquals(R.string.menu_analysis, MapTool.INTERSECT.group)
        assertEquals(R.string.menu_analysis, MapTool.IDENTITY.group)
        assertEquals(R.string.menu_analysis, MapTool.MERGE.group)
        assertEquals(R.string.menu_analysis, MapTool.DENSIFY.group)
    }

    @Test
    fun everyToolKeepsAnIdOfItsOwn() {
        assertEquals(MapTool.entries.size, MapTool.entries.map { it.id }.toSet().size)
    }
}
