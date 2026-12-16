package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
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
}
