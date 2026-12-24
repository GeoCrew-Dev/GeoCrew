package org.geocrew.core.project.maps

import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WarpTest {
    private class At(val crs: String, val z: Int, val x: Int, val y: Int, val column: Int, val row: Int, val east: Double, val north: Double)

    /** Against PROJ (pyproj, EPSG:3857 to 4326 for the pixel's middle, then to the system): within a fiftieth of a pixel. */
    @Test
    fun eachPixelIsWhereProjHasIt() {
        for (at in listOf(
            At("EPSG:4490", 3, 6, 3, 0, 0, 90.0878906, 40.9135126),
            At("EPSG:4490", 3, 6, 3, 8, 8, 91.4941406, 39.8422860),
            At("EPSG:4490", 3, 6, 3, 100, 37, 107.6660156, 35.8178132),
            At("EPSG:4490", 3, 6, 3, 255, 255, 134.9121094, 0.0878906),
            At("EPSG:4490", 3, 6, 3, 24, 200, 94.3066406, 9.7090571),
            At("EPSG:4490", 14, 13311, 6793, 0, 0, 112.4780703, 29.3629896),
            At("EPSG:4490", 14, 13311, 6793, 8, 8, 112.4787569, 29.3623912),
            At("EPSG:4490", 14, 13311, 6793, 100, 37, 112.4866533, 29.3602218),
            At("EPSG:4490", 14, 13311, 6793, 255, 255, 112.4999571, 29.3439128),
            At("EPSG:4490", 14, 13311, 6793, 24, 200, 112.4801302, 29.3480277),
            At("EPSG:4547", 12, 3344, 1701, 0, 0, 490895.1995113, 3226121.4325505),
            At("EPSG:4547", 12, 3344, 1701, 8, 8, 491162.2258396, 3225855.3549854),
            At("EPSG:4547", 12, 3344, 1701, 100, 37, 494234.9749911, 3224889.5718252),
            At("EPSG:4547", 12, 3344, 1701, 255, 255, 499412.7700911, 3217640.2800966),
            At("EPSG:4547", 12, 3344, 1701, 24, 200, 491692.0750844, 3219472.2883570),
            At("EPSG:4547", 16, 53487, 27230, 0, 0, 481781.8471489, 3218701.2493953),
            At("EPSG:4547", 16, 53487, 27230, 8, 8, 481798.5336231, 3218684.5955952),
            At("EPSG:4547", 16, 53487, 27230, 100, 37, 481990.6370458, 3218624.0182719),
            At("EPSG:4547", 16, 53487, 27230, 255, 255, 482313.7523449, 3218170.4098465),
            At("EPSG:4547", 16, 53487, 27230, 24, 200, 481831.3276027, 3218285.4807778),
            At("EPSG:4522", 10, 801, 433, 0, 0, 34460432.4330017, 2959437.4032876),
            At("EPSG:4522", 10, 801, 433, 8, 8, 34461522.0421060, 2958346.9219117),
            At("EPSG:4522", 10, 801, 433, 100, 37, 34474083.4879511, 2954373.4528984),
            At("EPSG:4522", 10, 801, 433, 255, 255, 34495255.7811315, 2924679.8947969),
            At("EPSG:4522", 10, 801, 433, 24, 200, 34463633.5451141, 2932222.1423956),
        )) {
            val warp = Warp(assertNotNull(MapCrs.of(at.crs)), at.z, at.x, at.y)
            val (east, north) = warp.at(at.column, at.row)
            assertTrue(abs(east - at.east) < warp.pixel / 50 && abs(north - at.north) < warp.pixel / 50, "${at.crs} ${at.z}/${at.x}/${at.y} ${at.column},${at.row}: $east $north, not ${at.east} ${at.north}, a pixel is ${warp.pixel}")
        }
    }

    // Longitude and latitude as Tianditu cuts them ("c"): level n has 360 / 256 / 2^n degrees a pixel, from (-180, 90).
    private fun degrees(levels: IntRange, crs: String = "EPSG:4490") = TileGrid.of(
        MapCrs.of(crs)!!,
        levels.map { TileGrid.Level("$it", 360.0 / 256 / (1 shl it), -180.0, 90.0, 256, 256, 1 shl it, 1 shl (it - 1)) },
    )!!

    @Test
    fun theTilesThatCoverOneOfTheMapsAreFound() {
        val grid = degrees(1..18)
        assertEquals(1..18, grid.zooms)
        // 7/104/52 of the map is 112.5..115.3125 E, 30.7512..33.1376 N: at level 7 a tile is 2.8125 degrees, so column 104,
        // and rows (90 - 33.1376) / 2.8125 = 20.2 to (90 - 30.7512) / 2.8125 = 21.07.
        val block = assertNotNull(grid.covering(Warp(grid.crs, 7, 104, 52)))
        assertEquals(listOf(104, 20, 104, 21), listOf(block.left, block.top, block.right, block.bottom))
        assertEquals("7", block.level.id)
        // Further in than it goes: the finest level, a small part of one tile.
        val deep = assertNotNull(degrees(1..7).covering(Warp(grid.crs, 12, 3344, 1701)))
        assertEquals("7" to 1, deep.level.id to (deep.right - deep.left + 1) * (deep.bottom - deep.top + 1))
        // Further out than its coarsest: no hundreds of tiles for one.
        assertNull(degrees(9..18).covering(Warp(grid.crs, 2, 3, 1)))
        // Beside it: nothing is asked for.
        val local = TileGrid.of(MapCrs.of("EPSG:4490")!!, listOf(TileGrid.Level("0", 0.001, 110.0, 30.0, 256, 256, 4, 4)))!!
        assertNull(local.covering(Warp(local.crs, 10, 0, 0)))
        // The pole and the other side of the world are places too.
        for (y in listOf(0, 1)) assertNotNull(grid.covering(Warp(grid.crs, 1, 1, y)))
    }

    @Test
    fun aPictureInDegreesIsDrawnTheRightWayUpAndStretchedToTheNorth() {
        // The world in 360 by 180 pixels, a degree each: red as the longitude goes, green as the latitude, blue its north half.
        val world = IntArray(360 * 180) { i ->
            val (column, row) = i % 360 to i / 360
            (255 shl 24) or ((column * 255 / 359) shl 16) or ((row * 255 / 179) shl 8) or (if (row < 90) 255 else 0)
        }
        val warp = Warp(MapCrs.of("EPSG:4326")!!, 0, 0, 0)
        val drawn = assertNotNull(warp.draw(world, 360, 180, -180.0, 90.0, 1.0, 1.0))
        fun at(column: Int, row: Int) = drawn[row * 256 + column].let { listOf(it ushr 24, it shr 16 and 255, it shr 8 and 255, it and 255) }
        // Web Mercator's pixel (192, 64) of 256 is 90.7 E, 66.3 N by its formula: 270.7 of 360 across, 23.7 of 180 down.
        val seen = at(192, 64)
        assertEquals(255, seen[0])
        assertTrue(abs(seen[1] - 270.7 * 255 / 359) < 2 && abs(seen[2] - 23.7 * 255 / 179) < 2, "$seen")
        assertEquals(listOf(255, 0), listOf(at(10, 100)[3], at(10, 156)[3]), "north is up")
    }

    @Test
    fun clearPixelsStayClearAndDarkenNoEdge() {
        // The left half white, the right clear (and black under it, as pictures often are).
        val half = IntArray(64 * 64) { if (it % 64 < 32) -1 else 0 }
        val warp = Warp(MapCrs.MERCATOR, 0, 0, 0)
        val world = 2 * PI * MapCrs.RADIUS
        val drawn = assertNotNull(warp.draw(half, 64, 64, -world / 2, world / 2, world / 64, world / 64))
        for (c in drawn) assertTrue(c == 0 || c and 0xFFFFFF == 0xFFFFFF, Integer.toHexString(c))
        assertEquals(listOf(-1, 0), listOf(drawn[100], drawn[200]))
        assertNull(warp.draw(IntArray(64 * 64), 64, 64, -world / 2, world / 2, world / 64, world / 64), "nothing in it")
        assertNull(Warp(MapCrs.MERCATOR, 1, 0, 0).draw(IntArray(16) { -1 }, 4, 4, world / 4, 0.0, 1.0, 1.0), "nothing there")
    }

    @Test
    fun aServerIsAskedForTheBoxOfTheTileAndNoMore() {
        val (box, width, height) = assertNotNull(Warp(MapCrs.of("EPSG:4490")!!, 7, 104, 52).picture())
        assertTrue(abs(box.west - 112.5) < 1e-9 && abs(box.east - 115.3125) < 1e-9, "$box")
        assertTrue(width in 256..320 && height in 200..320, "$width x $height")
        val map = MapSource("1", "图", "https://a/wms?CRS=EPSG:4490&WIDTH={width}&HEIGHT={height}&BBOX={bbox}&tk={key}", 22, emptyList(), crs = MapCrs.of("EPSG:4490"), northFirst = true)
        assertEquals("https://a/wms?CRS=EPSG:4490&WIDTH=10&HEIGHT=20&BBOX=30,112.5,33,115.3125&tk=k", map.picture(Warp.Box(112.5, 30.0, 115.3125, 33.0), 10, 20, listOf("k")))
        assertEquals("https://a/wms?CRS=EPSG:4490&WIDTH=10&HEIGHT=20&BBOX=112.5,0.000000001,115.3125,33&tk=", map.copy(northFirst = false).picture(Warp.Box(112.5, 1e-9, 115.3125, 33.0), 10, 20))
        // The other side of the world from a zone's meridian: nothing worth asking for.
        assertNull(Warp(MapCrs.of("EPSG:4547")!!, 0, 0, 0).picture())
    }
}
