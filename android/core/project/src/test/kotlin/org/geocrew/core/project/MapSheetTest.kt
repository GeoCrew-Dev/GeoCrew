package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Box
import org.geocrew.core.project.Shapes.Xy

class MapSheetTest {
    @Test
    fun aGroundLengthComesOutAsLongAsTheScaleSays() {
        val sheet = MapSheet(landscape = false, scale = 5000, centre = Xy(512_345.6, 3_389_012.3))
        // 250 m at 1:5000 is 50 mm; north is up, so y goes down as the northing grows.
        val a = sheet.place(Xy(512_300.0, 3_389_000.0))
        val b = sheet.place(Xy(512_550.0, 3_389_000.0))
        val c = sheet.place(Xy(512_300.0, 3_389_250.0))
        assertEquals(50.0, b.x - a.x, 1e-6)
        assertEquals(0.0, b.y - a.y, 1e-6)
        assertEquals(-50.0, c.y - a.y, 1e-6)
        val middle = sheet.place(sheet.centre)
        assertEquals((sheet.frame.minX + sheet.frame.maxX) / 2, middle.x, 1e-6)
        assertEquals((sheet.frame.minY + sheet.frame.maxY) / 2, middle.y, 1e-6)
        assertEquals(sheet.frame.minX to sheet.frame.maxY, sheet.place(Xy(sheet.ground.minX, sheet.ground.minY)).let { it.x to it.y })
    }

    /** What the phone showed is all on the sheet, and the scale before it on the list would not hold it. */
    @Test
    fun theSheetHoldsTheWholeViewAtTheBiggestScaleItCan() {
        for (view in listOf(
            Box(500_000.0, 3_000_000.0, 500_812.0, 3_001_777.0), Box(-300.0, -20.0, 900.0, 40.0),
            Box(400_000.0, 2_000_000.0, 700_000.0, 2_500_000.0), Box(0.0, 0.0, 3.0, 2.0),
        )) {
            val sheet = assertNotNull(MapSheet.of(view))
            assertEquals(view.maxX - view.minX > view.maxY - view.minY, sheet.landscape)
            fun holds(s: MapSheet) = s.ground.minX <= view.minX + 1e-6 && s.ground.minY <= view.minY + 1e-6 && s.ground.maxX >= view.maxX - 1e-6 && s.ground.maxY >= view.maxY - 1e-6
            assertTrue(holds(sheet), "$view at 1:${sheet.scale}")
            val at = MapSheet.SCALES.indexOf(sheet.scale)
            if (at > 0) assertTrue(!holds(MapSheet(sheet.landscape, MapSheet.SCALES[at - 1], sheet.centre)), "$view fits a bigger scale than 1:${sheet.scale}")
        }
        // A single spot, and half the world.
        assertEquals(100, MapSheet.of(Box(5.0, 5.0, 5.0, 5.0))?.scale)
        assertNull(MapSheet.of(Box(-2e7, -1e7, 2e7, 1e7)))
    }

    @Test
    fun theScalesAreTheUsualOnes() {
        assertEquals(listOf(100, 200, 250, 500, 1000, 2000, 2500, 5000, 10_000), MapSheet.SCALES.take(9))
        assertEquals(MapSheet.SCALES.sorted(), MapSheet.SCALES)
        assertEquals(2_500_000, MapSheet.SCALES.last())
    }

    @Test
    fun gridAndBarAreRoundAndNeitherCrowdedNorOffTheSheet() {
        for (scale in MapSheet.SCALES) for (landscape in listOf(true, false)) {
            val sheet = MapSheet(landscape, scale, Xy(500_123.4, 3_400_987.6))
            val apart = sheet.gridStep * 1000 / scale
            assertTrue(apart >= 25 - 1e-6 && apart < 63, "$scale: lines $apart mm apart")
            val bar = sheet.bar * 1000 / scale
            assertTrue(bar <= 50 + 1e-6 && bar > 19, "$scale: a bar $bar mm long")
            assertTrue(sheet.eastings.size >= 2 && sheet.northings.size >= 2, "$scale")
            assertTrue(sheet.eastings.all { it >= sheet.ground.minX && it <= sheet.ground.maxX })
        }
        val sheet = MapSheet(false, 10_000, Xy(500_000.0, 3_000_000.0))
        assertEquals(500.0, sheet.gridStep) // 250 m would be 25 mm, but is no round step
        assertEquals(listOf(499_500.0, 500_000.0, 500_500.0), sheet.eastings) // 180 mm across: 900 m to each side
        assertEquals(500.0, sheet.bar)
        assertEquals(listOf(-500.0, 0.0, 500.0), MapSheet(false, 10_000, Xy(0.0, 0.0)).eastings, "west of nought too")
    }
}
