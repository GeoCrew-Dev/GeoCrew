package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.junit.Test
import org.junit.runner.RunWith

/** The analysis tools that make shapes of shapes, on layers of one feature, with no shape at all, and of ten thousand features. */
@RunWith(AndroidJUnit4::class)
class ReshapingUglyTest : AnalysisBench("reshaping-ugly") {
    private val fields = listOf(Field("名称", FieldType.STRING), Field("深度", FieldType.REAL))

    // A layer saved at once: [rows] are each a name, a depth and a shape (null for none).
    private fun put(name: String, type: String, rows: List<Triple<String?, Double?, String?>>) {
        val project = workspace.current!!
        importRows(
            project, type, "EPSG:4490", fields,
            rows.map { (n, d, g) -> g?.let { Json.parseToJsonElement(it).jsonObject } to mapOf("名称" to JsonPrimitive(n), "深度" to JsonPrimitive(d)) }, name,
        )
        assertEquals(rows.size.toLong(), project.count(name), name)
    }

    private fun project(name: String) = done(run(Workspace.CREATE, """{"name": "$name", "language": "zh"}"""))

    private fun many(vararg areas: String) = """{"type": "MultiPolygon", "coordinates": [${areas.joinToString()}]}"""

    // The features of the layer [tool] made of [layer] with [more], and what else it said.
    private fun made(tool: String, layer: String, more: String = ""): List<JsonObject> =
        madeBy(run(tool, params(layer, more))).flatMap { features(it) }

    private fun code(tool: String, layer: String, more: String = ""): String = failure(run(tool, params(layer, more)))

    private fun params(layer: String, more: String) = """{"layer": "$layer"${if (more.isEmpty()) "" else ", $more"}}"""

    private fun shape(f: JsonObject) = f["geometry"] as? JsonObject

    private fun kind(f: JsonObject) = (shape(f)?.get("type") as? JsonPrimitive)?.content

    private fun positions(f: JsonObject) = Places.positions(shape(f))

    // In metres from (114.3, 30.6): a degree of longitude there is 95 901 m, one of latitude 110 863 m (WGS 84, by the radii of curvature at 30.6°).
    private fun metres(p: Pair<Double, Double>) = (p.first - 114.3) * 95_901 to (p.second - 30.6) * 110_863

    /** Each on a layer of one feature: a point, a bent line, a line that closes, an area of two parts, one with a hole. */
    @Test
    fun oneFeatureIsEnoughOrTheToolSaysWhatItLacks() {
        project("一个")
        put("点", "POINT", listOf(Triple("孤点", 0.0001, point(0.0011, 0.0013))))
        put("线", "LINESTRING", listOf(Triple("弯", null, line(0.0002, 0.0005, 0.0021, 0.0009, 0.0018, 0.0027))))
        put("圈", "LINESTRING", listOf(Triple("圈", 1.0, line(0.001, 0.001, 0.003, 0.001, 0.0034, 0.0035, 0.001, 0.001))))
        val holed = "[${square(0.0005, 0.0005, 0.0026)}, ${square(0.0014, 0.0017, 0.0007)}]"
        put("面", "MULTIPOLYGON", listOf(Triple("两块", 2.0, many(holed, "[${square(0.004, 0.0041, 0.0003)}]"))))

        // About 100 m of bend: under a kilometre, so nothing of it is left but the ends; an area stays an area.
        assertEquals(2, made(AnalysisActions.SIMPLIFY, "线", """"metres": 1000""").single().let(::positions).size)
        assertTrue(made(AnalysisActions.SIMPLIFY, "面", """"metres": 1000""").single().let { "Polygon" in kind(it)!! && Shapes.areas(shape(it)).isNotEmpty() })
        assertEquals(AnalysisActions.NOT_LINES, code(AnalysisActions.SIMPLIFY, "点", """"metres": 5"""))
        // Two ends and, of its two segments, two points each.
        assertEquals(6, made(AnalysisActions.SMOOTH, "线", """"times": 1""").single().let(::positions).size)
        // The first segment is √(182² + 44²) = 187.5 m, the second √(28.8² + 199.5²) = 201.6 m: 1 and 2 points put in for 100 m.
        assertEquals(3 + 1 + 2, made(AnalysisActions.DENSIFY, "线", """"metres": 100""").single().let(::positions).size)

        for (on in listOf(true, false)) {
            val middle = positions(made(AnalysisActions.CENTRES, "点", """"on_feature": $on""").single()).single()
            assertEquals(114.3011, middle.first, 1e-9)
            assertEquals(30.6013, middle.second, 1e-9)
        }
        assertEquals(1, made(AnalysisActions.CENTRES, "面").size)
        assertEquals(3, Shapes.lines(shape(made(AnalysisActions.AREA_TO_LINE, "面").single())).size, "two outer rings and a hole")
        assertEquals(AnalysisActions.NOT_AREAS, code(AnalysisActions.AREA_TO_LINE, "线"))
        assertEquals(listOf(1), made(AnalysisActions.LINE_TO_AREA, "圈").map { Shapes.areas(shape(it)).single().size })
        assertEquals(AnalysisActions.NOT_CLOSED, code(AnalysisActions.LINE_TO_AREA, "线"))
        assertEquals(AnalysisActions.TOO_FEW, code(AnalysisActions.POINTS_TO_LINE, "点"))
        assertEquals(1, made(AnalysisActions.VERTICES, "点").size)
        assertEquals(4 + 4 + 4, made(AnalysisActions.VERTICES, "面").size, "each corner once, not again where the ring closes")
        assertEquals(2, made(AnalysisActions.VERTICES, "线", """"ends_only": true""").size)

        assertEquals(2, made(AnalysisActions.SPLIT_LINES, "线", """"how": "segments"""").size)
        // 389 m: three of 100 m and what is left.
        assertEquals(4, made(AnalysisActions.SPLIT_LINES, "线", """"how": "length", "metres": 100""").size)
        // The one point lies some 60 m off the line: too far to cut at, and near enough.
        assertEquals(1, made(AnalysisActions.SPLIT_LINES, "线", """"how": "points", "points": "点", "within": 5""").size)
        assertEquals(2, made(AnalysisActions.SPLIT_LINES, "线", """"how": "points", "points": "点", "within": 100""").size)

        for (how in listOf(BOUNDS_BOX, BOUNDS_ROTATED, BOUNDS_HULL, BOUNDS_CIRCLE)) {
            assertEquals(AnalysisActions.FLAT_EACH, code(AnalysisActions.BOUNDS, "点", """"how": "$how""""))
            assertEquals(AnalysisActions.FLAT, code(AnalysisActions.BOUNDS, "点", """"how": "$how", "whole": true"""))
            for (whole in listOf(true, false)) assertEquals("Polygon", kind(made(AnalysisActions.BOUNDS, "线", """"how": "$how", "whole": $whole""").single()), how)
        }
        // Turned and made larger about its own middle, a point is where it was.
        val moved = positions(made(AnalysisActions.MOVE, "点", """"degrees": 77, "scale": 5""").single()).single()
        assertEquals(114.3011, moved.first, 1e-9)
        assertEquals(30.6013, moved.second, 1e-9)

        val cell = made(AnalysisActions.THIESSEN, "点").single()
        assertTrue(Shapes.inAreas(Shapes.Xy(114.3011, 30.6013), Shapes.areas(shape(cell))), "$cell")
        val square = made(AnalysisActions.GRID, "点", """"metres": 100""").single()
        val corners = positions(square).map(::metres)
        assertEquals(100.0, corners.maxOf { it.first } - corners.minOf { it.first }, 0.1)
        assertEquals(100.0, corners.maxOf { it.second } - corners.minOf { it.second }, 0.1)

        assertEquals(listOf("Polygon", "Polygon"), made(AnalysisActions.SINGLE_PARTS, "面").map(::kind))
        assertEquals(1, made(AnalysisActions.SPLIT_BY_FIELD, "点", """"field": "名称"""").size)
        assertEquals(AnalysisActions.NO_VALUES, code(AnalysisActions.SPLIT_BY_FIELD, "线", """"field": "深度""""))
        assertEquals(1, made(AnalysisActions.EXTRACT, "点", """"filter": "\"深度\" < 0.001"""").size)
        assertEquals(1, made(AnalysisActions.REPROJECT, "面", """"srs": "EPSG:4547"""").size)
        assertEquals(2, made(AnalysisActions.PARALLEL, "线", """"metres": 5""").size)
        for (beside in made(AnalysisActions.PARALLEL, "圈", """"metres": 5""")) assertEquals(positions(beside).first(), positions(beside).last(), "closed, as the line is")
        assertEquals(AnalysisActions.ALL_VALID, code(AnalysisActions.CHECK_GEOMETRY, "面"))
        assertEquals(1, made(AnalysisActions.REPAIR_GEOMETRY, "面").size)
        assertEquals(listOf(1, 1), Shapes.areas(shape(made(AnalysisActions.FILL_HOLES, "面").single())).map { it.size })
        assertEquals(AnalysisActions.NO_HOLES, code(AnalysisActions.FILL_HOLES, "面", """"below": 1"""))
        // The small part is 0.0003° each way, 28.8 by 33.3 m: 957 m².
        assertEquals(1, Shapes.areas(shape(made(AnalysisActions.DROP_SMALL, "面", """"below": 1000""").single())).size)
        assertEquals(AnalysisActions.NO_SMALL, code(AnalysisActions.DROP_SMALL, "面", """"below": 900"""))
        assertEquals(AnalysisActions.NO_DUPLICATES, code(AnalysisActions.DEDUPE, "面"))
    }

    /** Layers whose features say what was found and not where, or have a shape with nothing in it. */
    @Test
    fun featuresWithNoShapeStopOnlyTheToolsThatNeedOne() {
        project("没有位置")
        put("点", "POINT", listOf(Triple("甲", 1.0, null), Triple("乙", null, null)))
        put("线", "LINESTRING", listOf(Triple("甲", 1.0, null), Triple("乙", 2.0, """{"type": "LineString", "coordinates": []}""")))
        put("面", "POLYGON", listOf(Triple("甲", 1.0, null), Triple("乙", 2.0, """{"type": "Polygon", "coordinates": []}""")))
        val before = workspace.current!!.layers.map { it.name }
        val metres = """"metres": 10"""
        for (layer in listOf("线", "面")) for ((tool, more) in listOf(AnalysisActions.SIMPLIFY to metres, AnalysisActions.SMOOTH to "", AnalysisActions.DENSIFY to metres)) {
            assertEquals(AnalysisActions.NOTHING, code(tool, layer, more), "$tool, $layer")
        }
        for (layer in listOf("点", "线", "面")) for ((tool, more) in listOf(
            AnalysisActions.CENTRES to "", AnalysisActions.VERTICES to "", AnalysisActions.BOUNDS to """"how": "box"""", AnalysisActions.BOUNDS to """"how": "circle", "whole": true""",
            AnalysisActions.MOVE to """"east": 5""", AnalysisActions.GRID to metres, AnalysisActions.SINGLE_PARTS to "",
        )) {
            assertEquals(AnalysisActions.NOTHING, code(tool, layer, more), "$tool $more, $layer")
        }
        assertEquals(AnalysisActions.NOTHING, code(AnalysisActions.AREA_TO_LINE, "面"))
        assertEquals(AnalysisActions.NOTHING, code(AnalysisActions.LINE_TO_AREA, "线"))
        assertEquals(AnalysisActions.NOTHING, code(AnalysisActions.POINTS_TO_LINE, "点"))
        assertEquals(AnalysisActions.NOTHING, code(AnalysisActions.SPLIT_LINES, "线", """"how": "segments""""))
        assertEquals(AnalysisActions.NOTHING, code(AnalysisActions.PARALLEL, "线", metres))
        assertEquals(AnalysisActions.NOTHING, code(AnalysisActions.THIESSEN, "点"))
        assertEquals(AnalysisActions.NO_HOLES, code(AnalysisActions.FILL_HOLES, "面"))
        assertEquals(AnalysisActions.NO_SMALL, code(AnalysisActions.DROP_SMALL, "面", """"below": 1000"""))
        // Without a shape they are still two features, not one twice.
        assertEquals(AnalysisActions.NO_DUPLICATES, code(AnalysisActions.DEDUPE, "点", """"same_values": false"""))
        assertEquals(before, workspace.current!!.layers.map { it.name }, "nothing was made")

        // What goes by the values needs no shape, and what changes only the shapes takes the features along.
        assertEquals(1, made(AnalysisActions.EXTRACT, "点", """"filter": "\"名称\" = '甲'"""").size)
        assertEquals(2, made(AnalysisActions.SPLIT_BY_FIELD, "点", """"field": "名称"""").size)
        assertEquals(listOf("甲", "乙"), made(AnalysisActions.REPROJECT, "线", """"srs": "EPSG:4547"""").map { value(it, "名称") })
    }

    /** One bad feature among good ones: an area with no width, one crossing itself, one drawn twice the other way round, a line of one spot. */
    @Test
    fun shapesOfNoSizeAreLeftOutAndDoNotSpoilTheRest() {
        project("难看的")
        put(
            "面", "POLYGON",
            listOf(
                Triple("好的", 1.0, area(square(0.001, 0.001, 0.001))),
                Triple("压扁的", 2.0, area(ring(0.003, 0.003, 0.004, 0.003, 0.005, 0.003, 0.003, 0.003))),
                Triple("反着画", 1.0, area(ring(0.002, 0.002, 0.002, 0.001, 0.001, 0.001, 0.001, 0.002, 0.002, 0.002))),
                Triple("没有", 3.0, null),
            ),
        )
        put(
            "线", "LINESTRING",
            listOf(
                Triple("好的", 1.0, line(0.0, 0.0, 0.001, 0.0005, 0.002, 0.0)), Triple("一个点", 2.0, line(0.003, 0.003, 0.003, 0.003)), Triple("折返", 3.0, line(0.004, 0.0, 0.005, 0.0, 0.004, 0.0)),
            ),
        )
        // What GDAL makes of an area with no width is a line, and of a line of one spot a point: they fit neither layer.
        val repaired = done(run(AnalysisActions.REPAIR_GEOMETRY, """{"layer": "面", "name": "修好的面"}"""))
        assertEquals(2, repaired.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int, "the flat one and the one with no shape")
        assertEquals(listOf("好的", "反着画"), features("修好的面").map { value(it, "名称") })
        assertTrue(features("修好的面").all { "Polygon" in kind(it)!! })
        val lines = done(run(AnalysisActions.REPAIR_GEOMETRY, """{"layer": "线", "name": "修好的线"}"""))
        assertEquals(1 to ToolResult.NO_SIZE, lines.getValue(ToolResult.LEFT_OUT).jsonPrimitive.int to lines.getValue(ToolResult.WHY).jsonPrimitive.content)
        assertEquals(listOf("好的", "折返"), features("修好的线").map { value(it, "名称") })
        put("都是点", "LINESTRING", listOf(Triple("一个点", 2.0, line(0.003, 0.003, 0.003, 0.003))))
        assertEquals(AnalysisActions.NO_SIZE, code(AnalysisActions.REPAIR_GEOMETRY, "都是点"))
        for (how in listOf(BOUNDS_BOX, BOUNDS_ROTATED, BOUNDS_HULL)) {
            val names = made(AnalysisActions.BOUNDS, "面", """"how": "$how"""").map { value(it, "名称") }
            assertTrue(names.containsAll(listOf("好的", "反着画")), "$how: $names")
        }
        val middles = made(AnalysisActions.CENTRES, "面").associate { value(it, "名称") to positions(it).single() }
        assertEquals(setOf("好的", "压扁的", "反着画"), middles.keys, "each has a middle but the one with no shape")
        // The flat one goes east along one parallel from 0.003 by 0.004 to 0.005 and back: its middle is that of the line, 0.004.
        assertEquals(114.304, middles.getValue("压扁的").first, 1e-6)
        assertEquals(30.603, middles.getValue("压扁的").second, 1e-6)
        assertEquals(3, made(AnalysisActions.AREA_TO_LINE, "面").size)
        val once = made(AnalysisActions.DEDUPE, "面", """"same_values": false""").map { value(it, "名称") }
        assertEquals(listOf("好的", "压扁的", "没有"), once, "the same area from another corner, the other way round")
        assertEquals(listOf("好的", "折返"), made(AnalysisActions.PARALLEL, "线", """"metres": 5, "side": "left"""").map { value(it, "名称") })
        assertEquals(listOf("好的", "好的", "折返", "折返"), made(AnalysisActions.SPLIT_LINES, "线", """"how": "segments"""").map { value(it, "名称") })
        for (f in made(AnalysisActions.SMOOTH, "线") + made(AnalysisActions.DENSIFY, "线", """"metres": 20""") + made(AnalysisActions.MOVE, "线", """"degrees": 30""")) {
            assertTrue(positions(f).all { it.first.isFinite() && it.second.isFinite() } && positions(f).size >= 2, "$f")
        }
    }

    /** Ten thousand features, more than one screen of a survey: nothing is lost on the way, and what is too much is refused in words, not by closing the app. */
    @Test
    fun tenThousandFeaturesAllComeOut() {
        project("一万个")
        val n = 10_000
        // On no grid: 100 by 100 places about 50 m apart, each moved off by up to 20 m.
        val random = java.util.Random(20261222)
        val at = List(n) { i -> 0.0005 * (i % 100) + random.nextDouble() * 0.0002 to 0.0005 * (i / 100) + random.nextDouble() * 0.0002 }
        fun rows(shape: (Double, Double) -> String) = at.mapIndexed { i, (x, y) -> Triple("第${i % 40}种", i / 7.0, shape(x, y)) }
        put("点", "POINT", rows { x, y -> point(x, y) })
        put("线", "LINESTRING", rows { x, y -> line(x, y, x + 0.0001, y + 0.00005, x + 0.0002, y) })
        put("圈", "LINESTRING", rows { x, y -> line(x, y, x + 0.0001, y, x + 0.0001, y + 0.0001, x, y) })
        put("面", "POLYGON", rows { x, y -> area(square(x, y, 0.0002), square(x + 0.00005, y + 0.00005, 0.0001)) })
        val names = (0 until n).map { "第${it % 40}种" }
        fun all(tool: String, layer: String, more: String = "") {
            val started = System.nanoTime()
            val features = made(tool, layer, more)
            assertEquals(names, features.map { value(it, "名称") }, "$tool $layer")
            assertTrue(features.all { shape(it) != null }, "$tool $layer")
            // Nowhere near the limit on any phone, unless every feature is looked at for every other.
            assertTrue(System.nanoTime() - started < 90e9, "$tool $layer took ${(System.nanoTime() - started) / 1e9} s")
        }
        all(AnalysisActions.SIMPLIFY, "线", """"metres": 1""")
        all(AnalysisActions.SMOOTH, "线", """"times": 1""")
        all(AnalysisActions.DENSIFY, "线", """"metres": 5""")
        all(AnalysisActions.CENTRES, "面", """"on_feature": true""")
        all(AnalysisActions.AREA_TO_LINE, "面")
        all(AnalysisActions.LINE_TO_AREA, "圈")
        all(AnalysisActions.BOUNDS, "线", """"how": "rotated"""")
        all(AnalysisActions.MOVE, "面", """"degrees": 10, "about_layer": true""")
        all(AnalysisActions.SINGLE_PARTS, "面")
        all(AnalysisActions.REPROJECT, "线", """"srs": "EPSG:4547"""")
        all(AnalysisActions.PARALLEL, "线", """"metres": 2, "side": "left"""")
        all(AnalysisActions.REPAIR_GEOMETRY, "面")
        all(AnalysisActions.FILL_HOLES, "面", """"below": 500""")
        all(AnalysisActions.EXTRACT, "点", """"filter": "\"深度\" >= 0"""")
        assertEquals(AnalysisActions.ALL_VALID, code(AnalysisActions.CHECK_GEOMETRY, "面"))
        assertEquals(AnalysisActions.NO_DUPLICATES, code(AnalysisActions.DEDUPE, "点"))
        assertEquals(2 * n, made(AnalysisActions.SPLIT_LINES, "线", """"how": "segments"""").size)
        // Each line is cut at its middle by the points moved onto it, and at nothing else.
        done(run(AnalysisActions.CENTRES, """{"layer": "线", "on_feature": true, "name": "线上的点"}"""))
        assertEquals(2 * n, made(AnalysisActions.SPLIT_LINES, "线", """"how": "points", "points": "线上的点", "within": 0.01""").size)
        // One line through all the points: fifteen thousand would not be a line too many, and this is one.
        assertEquals(n, positions(made(AnalysisActions.POINTS_TO_LINE, "点", """"order_by": "深度"""").single()).size)
        assertEquals(40, made(AnalysisActions.POINTS_TO_LINE, "点", """"order_by": "深度", "group_by": "名称"""").size)
        assertEquals(AnalysisActions.TOO_FEW, code(AnalysisActions.POINTS_TO_LINE, "点", """"group_by": "深度""""))
        val split = run(AnalysisActions.SPLIT_BY_FIELD, """{"layer": "点", "field": "名称"}""")
        assertEquals(40, madeBy(split).size)
        assertEquals(n, madeBy(split).sumOf { workspace.current!!.count(it).toInt() })
        assertEquals(AnalysisActions.TOO_MANY_LAYERS, code(AnalysisActions.SPLIT_BY_FIELD, "点", """"field": "深度""""))
        // Squares of 200 m over some 4.8 by 5.5 km: 24 to 25 each way by 28, all told a few hundred.
        assertTrue(made(AnalysisActions.GRID, "点", """"metres": 200""").size in 600..750)
        assertEquals(AnalysisActions.TOO_MANY, code(AnalysisActions.GRID, "点", """"metres": 5"""))
        assertEquals(AnalysisActions.TOO_MANY, code(AnalysisActions.VERTICES, "面"), "eighty thousand vertices")
        assertEquals(AnalysisActions.TOO_MANY, code(AnalysisActions.THIESSEN, "点"))
        assertEquals(1, done(run(AnalysisActions.BOUNDS, """{"layer": "面", "how": "circle", "whole": true, "name": "总的"}""")).let { features("总的").size })
        // Small ones and large ones: the squares are 19.2 by 22.2 m, 425 m², less a hole of a quarter of it, 319 m².
        assertEquals(AnalysisActions.NO_SMALL, code(AnalysisActions.DROP_SMALL, "面", """"below": 300"""))
        val none = run(AnalysisActions.DROP_SMALL, """{"layer": "面", "below": 330}""")
        assertEquals(n, done(none).getValue(ToolResult.LEFT_OUT).jsonPrimitive.int)
    }
}
