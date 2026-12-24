package org.geocrew.android

import kotlin.math.PI
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.PointShape
import org.geocrew.core.style.StyleColor as Color
import org.geocrew.core.style.styleOf
import org.junit.Test

// The shapes of a layer's points (ADR 0006): kept in its style, and drawn from it.
class PointShapeTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun layer(name: String, style: String, more: String = "") = json("""{"id": "id-$name", "name": "$name", "geometry": "POINT", "style": $style$more}""")

    private fun point(fid: Int, properties: String = "", geometry: String = """{"type": "Point", "coordinates": [114.$fid, 30.5]}""") =
        """{"id": $fid, "geometry": $geometry, "properties": {$properties}}"""

    private fun JsonObject.property(key: String) = this["properties"]!!.jsonObject[key]?.jsonPrimitive?.contentOrNull

    @Test
    fun aStyleKeepsItsShapeAndOneWithoutIsACircle() {
        for (shape in PointShape.entries) {
            val kept = LayerStyle(Color.Red, shape = shape).json()
            assertEquals(shape.key.takeIf { shape != PointShape.CIRCLE }, kept["shape"]?.jsonPrimitive?.content, "a circle is not written: the style stays as it was before there were others")
            assertEquals(shape, styleOf(JsonObject(mapOf("style" to kept)), Color.Black).shape)
        }
        assertEquals(PointShape.CIRCLE, styleOf(json("""{"style": {"color": "#e53935", "size": 9}}"""), Color.Black).shape)
        assertEquals(PointShape.CIRCLE, styleOf(json("""{"style": {"shape": "star"}}"""), Color.Black).shape, "one a later app knows")
        assertEquals(PointShape.CIRCLE, styleOf(json("""{"name": "没有样式"}"""), Color.Black).shape)
    }

    /** By the shoelace formula: each shape covers from 0.8 to 1.25 times a circle of its size, and its middle is the point. */
    @Test
    fun eachShapeIsAboutAsBigAsTheCircleAndRoundItsPoint() {
        for (shape in PointShape.entries - PointShape.CIRCLE) {
            val sides = shape.outline.zip(shape.outline.drop(1) + shape.outline.first())
            val crosses = sides.map { (a, b) -> a.first.toDouble() * b.second - b.first.toDouble() * a.second }
            val area = crosses.sum() / 2
            assertTrue(abs(area) / PI in 0.8..1.25, "$shape covers $area")
            val x = sides.zip(crosses).sumOf { (s, c) -> (s.first.first + s.second.first) * c } / (6 * area)
            val y = sides.zip(crosses).sumOf { (s, c) -> (s.first.second + s.second.second) * c } / (6 * area)
            assertTrue(abs(x) < 1e-6 && abs(y) < 1e-6, "$shape is round $x, $y")
        }
        assertEquals(1f to 1f, PointShape.CIRCLE.right to PointShape.CIRCLE.up)
        assertEquals(1.4f, PointShape.TRIANGLE.up)
        assertTrue(PointShape.TRIANGLE.right < PointShape.TRIANGLE.up)
    }

    // Two layers that show and a hidden one; in the first a point with no shape, several in one, and a line that has strayed in.
    private val rocks = """{"features": [
        ${point(1, """"岩性": "砂岩"""")}, ${point(2, """"岩性": "灰岩"""")}, ${point(3)}, ${point(4, """"岩性": "砂岩"""", "null")},
        ${point(5, """"岩性": "页岩"""", """{"type": "MultiPoint", "coordinates": [[114.5, 30.5], [114.6, 30.6]]}""")},
        ${point(6, "", """{"type": "LineString", "coordinates": [[114.5, 30.5], [114.6, 30.6]]}""")}]}"""
    private val collections = mapOf("岩石" to json(rocks), "井" to json("""{"features": [${point(1)}, ${point(2)}]}"""), "藏着" to json("""{"features": [${point(1)}]}"""))
    private val byRock = """{"color": "#757575", "size": 6, "field": "岩性", "classes": [
        {"value": "砂岩", "color": "#e53935", "scale": 1.5}, {"value": "页岩", "color": "#1e88e580"}]"""

    @Test
    fun withOnlyCirclesNothingChangesOnTheMap() {
        val layers = listOf(layer("岩石", "$byRock}"), layer("井", """{"shape": "circle"}"""), layer("藏着", """{"shape": "cross"}""", """, "visible": "false""""))
        val drawn = mapFeatures(layers, collections, emptyMap()).toList()
        assertEquals(8, drawn.size)
        assertTrue(drawn.all { it.property(PointPictures.PROPERTY) == null && it.property(DOT_OPACITY) == it.property(OPACITY) })
        assertEquals("11.0", drawn.first { it.property("岩性") == "砂岩" }["properties"]!!.jsonObject[LABEL_OFFSET]!!.jsonArray.first().jsonPrimitive.content, "6 × 1.5, and 2 more")
    }

    @Test
    fun withAnotherShapeEveryPointIsAPictureThatTheMapWasGiven() {
        val layers = listOf(layer("岩石", """$byRock, "shape": "triangle"}"""), layer("井", """{"color": "#ffffff", "size": 4.5}"""), layer("藏着", """{"shape": "cross"}""", """, "visible": "false""""))
        val drawn = mapFeatures(layers, collections, emptyMap()).toList()
        // The lower layer first, its circles too: so its points stay under the upper one's, as before.
        assertEquals(listOf("id-井/1", "id-井/2") + (1..6).map { "id-岩石/$it" }, drawn.map { it["id"]!!.jsonPrimitive.content })
        val named = drawn.map { it.property(PointPictures.PROPERTY) }
        assertEquals(
            listOf(
                "point:circle:4.5:ffffffff", "point:circle:4.5:ffffffff", "point:triangle:9.0:ffe53935", "point:triangle:6.0:ff757575", "point:triangle:6.0:ff757575",
                null, "point:triangle:6.0:801e88e5", null,
            ),
            named, "by class and its size; none where there is no point",
        )
        for (f in drawn) if (f.property(PointPictures.PROPERTY) != null) assertEquals("0.0", f.property(DOT_OPACITY), "the circle under it is clear")
        val given = ArrayList<String>()
        mapPictures(layers, collections, emptyMap(), { name, _ -> given += name }, density = 2.75f)
        assertTrue(given.containsAll(named.filterNotNull()), "$given")
        assertEquals(4, given.toSet().size, "one for each look, not for each point: $given")
        // A name starts beyond the triangle's corner, a mark above its tip.
        assertEquals(9 * PointShape.TRIANGLE.right + 2.0, drawn[2]["properties"]!!.jsonObject[LABEL_OFFSET]!!.jsonArray.first().jsonPrimitive.content.toDouble(), 1e-3)
        val mark = conflictMarks(layers, collections, mapOf("岩石" to mapOf(2L to listOf(json("""{"type": "Point", "coordinates": [1, 1]}"""))))).single()
        assertEquals(-(6 * 1.4 + 2), mark["properties"]!!.jsonObject[MARK_OFFSET]!!.jsonArray[1].jsonPrimitive.content.toDouble(), 1e-3)
    }

    /** A class with a shape, a size and a rim of its own: every point is a picture then, each as its class says. */
    @Test
    fun aClassWithAShapeOfItsOwnMakesPicturesOfAll() {
        val layer = json(
            """{"name": "点", "geometry": "POINT", "visible": true, "style": {"color": "#757575", "size": 6, "field": "岩性", "stroke": "#000000", "classes": [
                {"value": "砂岩", "color": "#e53935", "shape": "square", "size": 10, "stroke": "#ffffff00"}, {"value": "灰岩", "color": "#1e88e5"}]}}""",
        )
        assertTrue(PointPictures.wanted(listOf(layer)))
        fun point(rock: String) = """{"type": "Feature", "id": 1, "geometry": {"type": "Point", "coordinates": [1, 1]}, "properties": {"岩性": "$rock"}}"""
        val collections = mapOf("点" to json("""{"fields": [], "features": [${point("砂岩")}, ${point("灰岩")}, ${point("?")}]}"""))
        val names = mapFeatures(listOf(layer), collections, emptyMap()).map { it.property(PointPictures.PROPERTY) }.toList()
        assertEquals(listOf<String?>("point:square:10.0:ffe53935:ffffff", "point:circle:6.0:ff1e88e5:ff000000", "point:circle:6.0:ff757575:ff000000"), names)
        val given = HashSet<String>()
        mapPictures(listOf(layer), collections, emptyMap(), { name, _ -> given += name }, density = 2f)
        assertTrue(given.containsAll(names.filterNotNull()), "$given")
    }

    @Test
    fun aBrokenLineNamesItsPictureAndAnUnbrokenOneNone() {
        val layer = json(
            """{"name": "线", "geometry": "GEOMETRY", "visible": true, "style": {"color": "#757575", "width": 2, "line": "dash", "stroke": "#000000", "field": "类型", "classes": [
                {"value": "实测", "color": "#e53935", "line": "solid"}, {"value": "推测", "color": "#e53935", "width": 5, "line": "dash_dot"}]}}""",
        )
        fun feature(kind: String, type: String = "LineString", at: String = "[[1, 1], [2, 2]]") = """{"type": "Feature", "id": 1, "geometry": {"type": "$type", "coordinates": $at}, "properties": {"类型": "$kind"}}"""
        val collections = mapOf("线" to json("""{"fields": [], "features": [${feature("实测")}, ${feature("推测")}, ${feature("?")}, ${feature("?", "Polygon", "[[[1, 1], [2, 2], [1, 2], [1, 1]]]")}, ${feature("?", "Point", "[1, 1]")}]}"""))
        val named = mapFeatures(listOf(layer), collections, emptyMap()).map { it.property(LinePictures.PROPERTY) }.toList()
        assertEquals(listOf(null, "line:dash_dot:5.0:ffe53935", "line:dash:2.0:ff757575", "line:dash:2.0:ff000000", null), named, "an area's edge in its outline's colour")
        val given = HashSet<String>()
        mapPictures(listOf(layer), collections, emptyMap(), { name, _ -> given += name }, density = 2f)
        assertTrue(given.containsAll(named.filterNotNull()), "$given")
    }

    @Test
    fun rangesGiveTheirColoursAndTheLayersSize() {
        val style = styleOf(json("""{"style": {"color": "#000000", "size": 3, "shape": "cross", "field": "深度", "ranges": [{"from": 0, "to": 5, "color": "#fff59d"}, {"from": 5, "to": 9, "color": "#c62828"}]}}"""), Color.Black)
        val looks = style.looks()
        for (depth in listOf("0", "4.99", "5", "9", "9.01", "-3", "12D")) {
            val p = json("""{"深度": "$depth"}""")
            assertTrue(style.drawnFor(p) in looks, depth)
        }
        assertEquals(3, looks.size)
    }
}
