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

    /** A3 at a scale of one's own: 390 by 225 mm of frame on its side, at 1:7500 2925 by 1687.5 m; 18 mm less high with a title block. */
    @Test
    fun biggerPaperAndATitleBlock() {
        val sheet = MapSheet(true, 7500, Xy(0.0, 0.0), SheetSize.A3)
        assertEquals(420.0 to 297.0, sheet.width to sheet.height)
        assertEquals(2925.0 to 1687.5, sheet.ground.maxX * 2 to sheet.ground.maxY * 2)
        assertEquals((225.0 - 18) * 7.5, MapSheet(true, 7500, Xy(0.0, 0.0), SheetSize.A3, block = true).ground.maxY * 2, 1e-9)
        // What fits A4 at 1:10 000 fits A3 at a bigger scale, and on its side when that is asked for.
        val view = Box(0.0, 0.0, 1700.0, 2200.0)
        assertEquals(10_000 to false, MapSheet.of(view)!!.let { it.scale to it.landscape })
        assertEquals(10_000 to true, MapSheet.of(view, SheetSize.A3, landscape = true)!!.let { it.scale to it.landscape })
        assertEquals(5000, MapSheet.of(Box(0.0, 0.0, 1300.0, 1700.0), SheetSize.A3)!!.scale)
        assertEquals(10_000, MapSheet.of(Box(0.0, 0.0, 1300.0, 1700.0))!!.scale)
    }

    /** Sheets side by side: they meet without a gap or lying over each other, cover all, and go as a page is read. */
    @Test
    fun sheetsSideBySideCoverTheGround() {
        val one = MapSheet(false, 1000, Xy(9.0, 9.0)) // 180 by 225 m
        val view = Box(1000.0, 2000.0, 1500.0, 2430.0)
        val all = one.over(view)
        assertEquals(3 to 2, one.gridOver(view))
        assertEquals(6, all.size)
        assertEquals(all[0].ground.maxX, all[1].ground.minX, 1e-9)
        assertEquals(all[0].ground.minY, all[3].ground.maxY, 1e-9)
        assertTrue(all[0].ground.minX <= 1000 && all[0].ground.maxY >= 2430 && all[5].ground.maxX >= 1500 && all[5].ground.minY <= 2000)
        assertEquals(1250.0 to 2215.0, all.map { it.centre.x }.average() to all.map { it.centre.y }.average())
        // Exactly as big as one, one is enough; a single point too.
        assertEquals(1, one.over(Box(0.0, 0.0, 180.0, 225.0)).size)
        assertEquals(1, one.over(Box(5.0, 5.0, 5.0, 5.0)).size)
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
