package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.edit.Positions
import org.geocrew.core.project.Shapes.Xy

class ShapesTest {
    private fun g(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    // A square 0.0013 on a side, not on any grid, with a square hole in its middle.
    private val holed = g(
        """{"type": "Polygon", "coordinates": [
            [[114.3001, 30.6002], [114.3014, 30.6002], [114.3014, 30.6015], [114.3001, 30.6015], [114.3001, 30.6002]],
            [[114.3005, 30.6006], [114.3010, 30.6006], [114.3010, 30.6011], [114.3005, 30.6011], [114.3005, 30.6006]]]}""",
    )

    @Test
    fun pointsLinesAndAreasAreReadAndBadPositionsSkipped() {
        assertEquals(listOf(Xy(1.0, 2.0)), Shapes.points(g("""{"type": "Point", "coordinates": [1, 2, 300]}""")))
        // A position given as text, one with a single number, and an empty point: skipped.
        assertEquals(listOf(Xy(3.0, 4.0)), Shapes.points(g("""{"type": "MultiPoint", "coordinates": [["1", 2], [5], [], [3, 4]]}""")))
        assertEquals(emptyList(), Shapes.points(null))
        assertEquals(emptyList(), Shapes.points(g("""{"type": "LineString", "coordinates": [[0, 0], [1, 1]]}""")), "a line has no points")
        val collection = g(
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [9, 9]},
                {"type": "LineString", "coordinates": [[0, 0], [1, 1]]}, {"type": "MultiLineString", "coordinates": [[], [[2, 2], [3, 3]]]}]}""",
        )
        assertEquals(listOf(Xy(9.0, 9.0)), Shapes.points(collection))
        assertEquals(2, Shapes.lines(collection).size, "the empty line left out")
        assertEquals(2, Shapes.areas(holed).single().size, "the outer ring and its hole")
        assertEquals(emptyList(), Shapes.areas(g("""{"type": "Polygon", "coordinates": []}""")))
    }

    @Test
    fun aPointInAHoleIsNotInTheAreaAndOneFarOffFailsOnTheBox() {
        assertTrue(Shapes.inArea(Xy(114.3003, 30.6004), holed))
        assertFalse(Shapes.inArea(Xy(114.30075, 30.60085), holed), "in the hole")
        assertFalse(Shapes.inArea(Xy(114.3020, 30.6004), holed), "east of it")
        // Typed as 0, 0: outside the box, so not counted round the rings.
        val box = Shapes.box(holed)!!
        assertEquals(Shapes.Box(114.3001, 30.6002, 114.3014, 30.6015), box)
        assertFalse(Shapes.inArea(Xy(0.0, 0.0), holed, box))
        assertTrue(Shapes.inArea(Xy(114.3003, 30.6004), holed, box))
        // A ring of two positions is no area.
        assertFalse(Shapes.inArea(Xy(0.5, 0.0), g("""{"type": "Polygon", "coordinates": [[[0, 0], [1, 0]]]}""")))
        assertNull(Shapes.box(g("""{"type": "Point", "coordinates": ["a", "b"]}""")))
        assertTrue(box.meets(Shapes.Box(114.3014, 30.6015, 115.0, 31.0)), "touching at a corner")
        assertFalse(box.meets(Shapes.Box(114.30141, 30.0, 115.0, 31.0)))
    }

    @Test
    fun aFreeNameIsNumberedWhateverTheCase() {
        assertEquals("名称", Shapes.freeName("名称", listOf("描述")))
        assertEquals("Name2", Shapes.freeName("Name", listOf("name")))
        assertEquals("a3", Shapes.freeName("a", listOf("A", "a2")))
    }

    @Test
    fun aPrefixNeverWritesOverAFieldOfTheLayer() {
        assertEquals("地块_", Shapes.prefixFor("地块", listOf("名称", "描述"), listOf("名称", "描述")))
        assertEquals("地块2_", Shapes.prefixFor("地块", listOf("名称", "描述"), listOf("名称", "地块_名称")))
        // Taken whatever the case, and the second try taken too.
        assertEquals("b3_", Shapes.prefixFor("b", listOf("Name"), listOf("B_name", "b2_NAME")))
        assertEquals("x_", Shapes.prefixFor("x", emptyList(), listOf("x_")))
    }

    @Test
    fun aShapesKindIsTheSameSingleOrMultiAndNoneForACollectionOrNothing() {
        assertEquals(Shapes.POINT, Shapes.kind(g("""{"type": "MultiPoint", "coordinates": [[1e-7, -89.99999]]}""")))
        assertEquals(Shapes.LINE, Shapes.kind(g("""{"type": "LineString", "coordinates": []}""")))
        assertEquals(Shapes.AREA, Shapes.kind(holed))
        assertNull(Shapes.kind(g("""{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [1, 2]}]}""")))
        assertNull(Shapes.kind(g("""{"type": "Multipolygon", "coordinates": []}""")))
        assertNull(Shapes.kind(null))
    }

    // As GDAL 3.12 writes shapes of straight sides from a layer of a kind that may have curves.
    @Test
    fun shapesOfKindsGeoJsonDoesNotHaveBecomeThoseItHas() {
        val line = """{"type": "LineString", "coordinates": [[1, 2], [3, 4]]}"""
        val bent = """{"type": "CompoundCurve", "geometries": [$line, {"type": "LineString", "coordinates": [[3, 4], [5, 1], [1, 2]]}]}"""
        val ring = "[[1, 2], [3, 4], [5, 1], [1, 2]]"
        val area = """{"type": "Polygon", "coordinates": [$ring]}"""
        val curved = """{"type": "CurvePolygon", "geometries": [$bent]}"""
        assertEquals(g("""{"type": "LineString", "coordinates": $ring}"""), Shapes.straight(g(bent)), "the place where two pieces meet is there once")
        assertEquals(g(area), Shapes.straight(g(curved)))
        assertEquals(g("""{"type": "MultiLineString", "coordinates": [[[1, 2], [3, 4]], $ring]}"""), Shapes.straight(g("""{"type": "MultiCurve", "geometries": [$line, $bent]}""")))
        assertEquals(g("""{"type": "MultiPolygon", "coordinates": [[$ring], [$ring]]}"""), Shapes.straight(g("""{"type": "MultiSurface", "geometries": [$area, $curved]}""")))
        assertEquals(g("""{"type": "GeometryCollection", "geometries": [$area, $line]}"""), Shapes.straight(g("""{"type": "GeometryCollection", "geometries": [$curved, null, $line]}""")))
        // Nothing in them, and nothing GeoJSON has.
        assertEquals(g("""{"type": "MultiPolygon", "coordinates": []}"""), Shapes.straight(g("""{"type": "MultiSurface", "geometries": []}""")))
        assertEquals(g("""{"type": "LineString", "coordinates": []}"""), Shapes.straight(g("""{"type": "CompoundCurve", "geometries": []}""")))
        assertNull(Shapes.straight(g("""{"type": "GeometryCollection", "geometries": null}""")), "GDAL's, for a collection with an empty point in it")
        assertNull(Shapes.straight(g("""{"type": "MultiSurface", "geometries": [$line]}""")))
        assertNull(Shapes.straight(g("""{"type": "TIN", "coordinates": []}""")))
        assertNull(Shapes.straight(null))
        // The usual ones stay the very same.
        for (same in listOf(holed, g(line), g("""{"type": "GeometryCollection", "geometries": [$line, $area]}"""), g("""{"type": "GeometryCollection", "geometries": []}"""))) assertTrue(Shapes.straight(same) === same)
    }

    @Test
    fun aSinglePartShapeBecomesAMultiPartOneOfItselfAndOthersStayAsTheyAre() {
        val multi = Shapes.multi(holed)!!
        assertEquals("MultiPolygon", multi["type"].toString().trim('"'))
        // The same rings, one level deeper: the area's box and a point in its hole read the same.
        assertEquals(Shapes.box(holed), Shapes.box(multi))
        assertFalse(Shapes.inArea(Xy(114.30075, 30.60085), multi))
        assertTrue(Shapes.inArea(Xy(114.3003, 30.6004), multi))
        val already = g("""{"type": "MultiLineString", "coordinates": [[[0.1, 0.2], [0.3, 0.4]]]}""")
        assertEquals(already, Shapes.multi(already))
        assertEquals(listOf(listOf(Xy(0.1, 0.2), Xy(0.3, 0.4))), Shapes.lines(Shapes.multi(g("""{"type": "LineString", "coordinates": [[0.1, 0.2], [0.3, 0.4]]}"""))))
        assertNull(Shapes.multi(null))
    }

    @Test
    fun theOtherWayRoundIsXAndYAloneAndPackedStaysPacked() {
        val there = g("""{"type": "MultiPolygon", "coordinates": [[[[1.5, 2.0, 300.0], [3.0, 4.0, 301.0], [5.0, 6.0, 302.0], [1.5, 2.0, 300.0]]]]}""")
        val turned = g("""{"type": "MultiPolygon", "coordinates": [[[[2.0, 1.5, 300.0], [4.0, 3.0, 301.0], [6.0, 5.0, 302.0], [2.0, 1.5, 300.0]]]]}""")
        assertEquals(turned, Shapes.swapped(there))
        val packed = Shapes.swapped(Positions.pack(there))
        assertEquals(turned.toString(), packed.toString())
        assertTrue(Positions.of(packed.getValue("coordinates").jsonArray[0].jsonArray[0].jsonArray) != null)
        assertEquals(g("""{"type": "Point", "coordinates": [34.26, 108.94, 400]}"""), Shapes.swapped(g("""{"type": "Point", "coordinates": [108.94, 34.26, 400]}""")))
        assertEquals(g("""{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [2, 1]}, {"type": "Point", "coordinates": []}]}"""), Shapes.swapped(g("""{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [1, 2]}, {"type": "Point", "coordinates": []}]}""")))
    }
}
