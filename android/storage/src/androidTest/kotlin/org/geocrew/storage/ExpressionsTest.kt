package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.BadFunction
import org.junit.Test
import org.junit.runner.RunWith

// GeoCrew's own functions in filters, rules and extracts (ADR 0007), on saved features and on edits, in layers of longitude and latitude and in a projection.
@RunWith(AndroidJUnit4::class)
class ExpressionsTest : AnalysisBench("expressions") {
    private fun edit(layer: String, geometry: String?, properties: String) =
        done(run(Editing.ADD, """{"layer": "$layer", "geometry": $geometry, "properties": {$properties}}"""))

    private val line = "[[114.30, 30.60], [114.32, 30.60], [114.31, 30.62]]"
    private val hole = "[[114.44, 30.63], [114.46, 30.63], [114.46, 30.65], [114.44, 30.65], [114.44, 30.63]]"
    private val outer = "[[114.40, 30.60], [114.50, 30.60], [114.50, 30.70], [114.40, 30.70], [114.40, 30.60]]"

    /** 杂: a mixed layer of a point, a bent line, an area with a hole, one in two parts, and one with no shape; 点: two points and one with no position. */
    private fun project() {
        done(run(Workspace.CREATE, """{"name": "函数", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "杂", "template": "field-point", "language": "zh"}"""))
        for ((name, type) in listOf("样号" to "string", "深度" to "real", "日期" to "date", "时间" to "datetime")) done(run(Workspace.FIELD_ADD, """{"layer": "杂", "name": "$name", "type": "$type"}"""))
        val made = workspace.current!!
        val rows = org.geocrew.core.edit.packedFeatures(
            """[{"fid": 1, "geometry": {"type": "Point", "coordinates": [114.31, 30.61]}, "properties": {"点名": "点", "样号": "ZK12-3", "深度": 12.75, "日期": "2026-01-31", "时间": "2026-12-31T17:30:00Z"}},
                {"fid": 2, "geometry": {"type": "LineString", "coordinates": $line}, "properties": {"点名": "线", "样号": "<0.05", "深度": -2.5, "日期": "2026-12-01"}},
                {"fid": 3, "geometry": {"type": "Polygon", "coordinates": [$outer, $hole]}, "properties": {"点名": "面", "样号": "007", "深度": 0.0001}},
                {"fid": 4, "geometry": {"type": "MultiPolygon", "coordinates": [[$outer], [$hole]]}, "properties": {"点名": "两块", "样号": "O'Neil"}},
                {"fid": 5, "geometry": null, "properties": {"点名": "没有图形"}}]""",
        )
        val fields = made.target("杂").store.fields
        for (srs in listOf("EPSG:4490", "EPSG:4547")) {
            val at = Crs.transform(rows.map { it.geometry }, "EPSG:4490", srs)
            importRows(made, "GEOMETRY", srs, fields, rows.mapIndexed { i, f -> at[i] to f.properties }, "杂 $srs")
        }
    }

    // What [expression] comes to for each feature of [layer], by 点名: as the filter that asks whether it is that finds it.
    private fun values(layer: String, expression: String): Map<String, Any?> = workspace.current!!.let { p ->
        val ready = p.expressions.ready(layer, expression)
        p.data { ds -> rows(ds, "SELECT 点名 AS n, quote($ready) AS v FROM \"$layer\"") }.associate { it.getValue("n")!! to Expressions.unquoted(it["v"]) }
    }

    /** By pyproj 3.8.0 on WGS84: Geod.line_length and polygon_area_perimeter, and distances as the least of 200,001 places on each segment. */
    @Test
    fun shapesAreMeasuredOnTheEllipsoidWhateverTheCrs() {
        project()
        val expected = mapOf(
            "line_length()" to mapOf("线" to 4333.7363),
            "area()" to mapOf("面" to 102013068.32),
            "perimeter()" to mapOf("面" to 49611.9228, "两块" to 49611.9228),
            "longitude()" to mapOf("点" to 114.31), "latitude()" to mapOf("点" to 30.61),
        )
        for (layer in listOf("杂 EPSG:4490", "杂 EPSG:4547")) {
            for ((call, by) in expected) {
                val got = values(layer, call)
                assertNull(got["没有图形"], "$layer $call")
                for ((name, want) in by) {
                    val tolerance = if (call == "area()") want * 1e-5 else if ("itude" in call) 1e-9 else 0.01
                    assertEquals(want, got[name] as Double, tolerance, "$layer $call $name")
                }
                if (call == "area()" || call == "perimeter()") assertEquals(setOf("面", "两块"), got.filterValues { it != null }.keys, "$layer $call")
                if (call == "line_length()") assertEquals(setOf("线"), got.filterValues { it != null }.keys)
            }
            // To (114.33, 30.62), (114.45, 30.64) in the hole and (114.52, 30.65), given in the layer's own CRS.
            fun at(x: Double, y: Double) = if ("4490" in layer) "$x, $y" else Crs.transform("EPSG:4490", "EPSG:4547", doubleArrayOf(x, y)).joinToString()
            assertEquals(1760.148, values(layer, "distance_to(${at(114.33, 30.62)})")["线"] as Double, 0.02, layer)
            assertEquals(958.612, values(layer, "distance_to(${at(114.45, 30.64)})")["面"] as Double, 0.02, layer)
            assertEquals(1917.026, values(layer, "distance_to(${at(114.52, 30.65)})")["面"] as Double, 0.02, layer)
            assertEquals(0.0, values(layer, "distance_to(${at(114.42, 30.65)})")["面"], "within it")
            assertEquals(1465.8279, values(layer, "distance_to(${at(114.3, 30.6)})")["点"] as Double, 1e-3, layer)
            assertEquals(220.862179, values(layer, "azimuth_to(${at(114.3, 30.6)})")["点"] as Double, 1e-4, layer)
        }
        // The layer's own coordinates: metres in a projection.
        assertEquals(529726.1958 to 3387777.4842, (values("杂 EPSG:4547", "x()")["点"] as Double).let { Math.round(it * 1e4) / 1e4 } to (values("杂 EPSG:4547", "y()")["点"] as Double).let { Math.round(it * 1e4) / 1e4 })
        assertEquals(114.31, values("杂 EPSG:4490", "x()")["点"])
    }

    @Test
    fun anotherLayerIsLookedInto() {
        project()
        val layer = "杂 EPSG:4547"
        done(run(Workspace.LAYER_CREATE, """{"name": "散点", "template": "field-point", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "工作区", "template": "field-polygon", "language": "zh"}"""))
        for (l in listOf("散点", "工作区")) run(Editing.START, """{"layer": "$l"}""")
        edit("工作区", """{"type": "Polygon", "coordinates": [$outer, $hole]}""", """"名称": "带洞的"""")
        edit("散点", """{"type": "Point", "coordinates": [114.42, 30.65]}""", """"点名": "里面"""")
        edit("散点", """{"type": "Point", "coordinates": [114.45, 30.64]}""", """"点名": "洞里"""")
        edit("散点", """{"type": "Point", "coordinates": [114.31, 30.61]}""", """"点名": "外面"""")
        edit("散点", "null", """"点名": "没有位置"""")
        done(run(Editing.SAVE_ALL))
        assertEquals(mapOf<String, Any?>("里面" to 1L, "洞里" to 0L, "外面" to 0L, "没有位置" to null), values("散点", "in_area('工作区')"))
        done(run(Workspace.LAYER_FILTER, """{"layer": "散点", "filter": "in_area('工作区') = 1"}"""))
        assertEquals(listOf("里面"), shown("散点"))
        // The other layer changes, and with it what the filter shows, though the layer itself did not.
        val before = done(run(Workspace.FEATURES, """{"layer": "散点", "filtered": true}""")).getValue("revision").jsonPrimitive.content
        edit("工作区", """{"type": "Polygon", "coordinates": [$hole]}""", """"名称": "补上的洞"""")
        done(run(Editing.SAVE_ALL))
        val after = done(run(Workspace.FEATURES, """{"layer": "散点", "filtered": true, "revision": ${JsonPrimitive(before)}}"""))
        assertEquals(2, after.getValue("features").jsonArray.size, "read again")
        // Renamed, the filter goes with it; deleted, the filter cannot be used, and says so.
        done(run(Workspace.LAYER_RENAME, """{"layer": "工作区", "to": "新'区"}"""))
        assertEquals("in_area('新''区') = 1", LayerFilters.of(workspace.current!!, "散点"))
        assertEquals(listOf("洞里", "里面"), shown("散点"))
        done(run(Workspace.LAYER_DELETE, """{"layer": "新'区"}"""))
        assertEquals("true", done(run(Workspace.FEATURES, """{"layer": "散点", "filtered": true}""")).getValue("filter_broken").jsonPrimitive.content)
        assertTrue(values(layer, "distance_to_layer('杂 EPSG:4490')").let { it["没有图形"] == null && it["点"] == 0.0 })
        // Its own layer: how far the nearest other one is, not itself. The point lies within the line's loop of 杂, 440.060 from its edge (pyproj).
        assertEquals(440.06, values(layer, "distance_to_layer('$layer')")["点"] as Double, 0.1)
    }

    @Test
    fun howFarTheNearestOfAnotherLayerIs() {
        project()
        done(run(Workspace.LAYER_CREATE, """{"name": "断层", "template": "field-line", "language": "zh"}"""))
        run(Editing.START, """{"layer": "断层"}""")
        edit("断层", """{"type": "LineString", "coordinates": $line}""", """"名称": "F1"""")
        done(run(Editing.SAVE_ALL))
        // By pyproj 440.060, along an edge straight in longitude and latitude; straight on the ground it runs 5 cm beside that.
        for (layer in listOf("杂 EPSG:4490", "杂 EPSG:4547")) assertEquals(440.06, values(layer, "distance_to_layer('断层')")["点"] as Double, 0.1, layer)
        // One far off, in Xinjiang: another region of its own.
        done(run(Workspace.LAYER_CREATE, """{"name": "散点", "template": "field-point", "language": "zh"}"""))
        run(Editing.START, """{"layer": "散点"}""")
        edit("散点", """{"type": "Point", "coordinates": [87.6, 43.8]}""", """"点名": "远"""")
        edit("散点", """{"type": "Point", "coordinates": [114.31, 30.61]}""", """"点名": "近"""")
        done(run(Editing.SAVE_ALL))
        val far = values("散点", "distance_to_layer('断层')")
        assertEquals(440.06, far["近"] as Double, 0.1)
        assertEquals(2766830.0586, far["远"] as Double, 1.0)
    }

    private fun shown(layer: String): List<String?> =
        done(run(Workspace.FEATURES, """{"layer": "$layer", "filtered": true}""")).getValue("features").jsonArray.map { value(it.jsonObject, "点名") }.sortedBy { it }

    /** The same filter, on what is saved and on edits not saved yet: text, numbers, dates and shapes, one within another. */
    @Test
    fun aFilterWithFunctionsPicksAlikeFromEditsAndFromTheSavedLayer() {
        project()
        val layer = "杂 EPSG:4547"
        // Worked out by hand from the values.
        val expected = linkedMapOf(
            "regex_match(\"样号\", '^[0-9]+$') = 1" to listOf("面"),
            "to_number(regex_extract(\"样号\", '[0-9]+')) = 12" to listOf("点"),
            "to_number(\"样号\") IS NULL AND \"样号\" IS NOT NULL" to listOf("两块", "点", "线"),
            "floor(\"深度\") = -3 OR ceil(\"深度\") = 1" to listOf("线", "面"),
            "round(sqrt(power(\"深度\", 2)), 2) = 12.75" to listOf("点"),
            "days_between(\"日期\", '2026-12-31') < 31" to listOf("线"),
            "date_add(\"日期\", 1, 'month') = '2026-02-28'" to listOf("点"),
            "line_length() > 4000 OR area() > 1e8 AND area() < 1.03e8" to listOf("线", "面"),
            "regex_replace(\"样号\", '''', '') = 'ONeil'" to listOf("两块"),
            "x() IS NULL" to listOf("没有图形"),
            "coalesce(area(), 0) = 0" to listOf("没有图形", "点", "线"),
        )
        fun check(what: String) {
            for ((filter, names) in expected) {
                done(run(Workspace.LAYER_FILTER, """{"layer": "$layer", "filter": ${JsonPrimitive(filter)}}"""))
                assertEquals(names, shown(layer), "$what: $filter")
                assertEquals("${names.size}", done(run(Workspace.LAYER_INFO, """{"layer": "$layer"}""")).getValue("filtered").jsonPrimitive.content, "$what: $filter")
            }
        }
        check("saved")
        val all = features(layer)
        run(Editing.START, """{"layer": "$layer"}""")
        for (f in all) run(Editing.VALUES, """{"layer": "$layer", "fid": ${f.getValue("id")}, "values": {"描述": "改过"}}""")
        check("edited")
        run(Editing.DISCARD_ALL)
        // Edited so that the shape counts: the line made short.
        done(run(Workspace.LAYER_FILTER, """{"layer": "$layer", "filter": "line_length() < 100"}"""))
        assertEquals(emptyList(), shown(layer))
        val fid = all.single { value(it, "点名") == "线" }.getValue("id")
        run(Editing.GEOMETRY, """{"layer": "$layer", "fid": $fid, "geometry": {"type": "LineString", "coordinates": [[529726, 3387777], [529776, 3387777]]}}""")
        assertEquals(listOf("线"), shown(layer))
        done(run(Editing.SAVE_ALL))
        assertEquals(listOf("线"), shown(layer), "and once saved")
        // Nothing of it is left in the project's file.
        val left = workspace.current!!.data { ds -> rows(ds, "SELECT name FROM sqlite_master WHERE name LIKE 'geocrew_fn%'") }
        assertEquals(emptyList(), left)
    }

    @Test
    fun rulesAndExtractsTakeThemToo() {
        project()
        val layer = "杂 EPSG:4490"
        done(run(Workspace.LAYER_STYLE, """{"layer": "$layer", "style": {"color": "#9e9e9e", "rules": [{"where": "area() > 0", "color": "#e53935"}, {"where": "line_length() > 0", "color": "#1e88e5"}, {"where": "today() < '2000-01-01'", "color": "#000000"}]}}"""))
        fun ruled() = features(layer).associate { value(it, "点名") to (it["rule"] as? JsonPrimitive)?.contentOrNull }
        val expected = mapOf<String?, String?>("点" to null, "线" to "1", "面" to "0", "两块" to "0", "没有图形" to null)
        assertEquals(expected, ruled())
        run(Editing.START, """{"layer": "$layer"}""")
        run(Editing.VALUES, """{"layer": "$layer", "fid": 2, "values": {"描述": "改过"}}""")
        assertEquals(expected, ruled())
        run(Editing.DISCARD_ALL)
        val made = done(run(AnalysisActions.EXTRACT, """{"layer": "$layer", "filter": "perimeter() > 49000 AND regex_match(\"样号\", '7')", "name": "挑出来"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content
        assertEquals(listOf<String?>("面"), features(made).map { value(it, "点名") })
    }

    /** Each way of writing one wrong is refused when it is set, saying what is wrong with it, and nothing is kept of it. */
    @Test
    fun oneWrittenWrongIsRefusedAndSaysWhy() {
        project()
        val layer = "杂 EPSG:4490"
        done(run(Workspace.LAYER_CREATE, """{"name": "散点", "template": "field-point", "language": "zh"}"""))
        for ((filter, code) in listOf(
            "area(5) > 1" to BadFunction.ARGUMENTS, "sqrt(area() > 1" to BadFunction.OPEN, "regex_match(\"样号\", '(') = 1" to BadFunction.PATTERN, "in_area('没有这层') = 1" to BadFunction.LAYER,
            "in_area(\"样号\") = 1" to BadFunction.ARGUMENTS, "date_add(\"日期\", 1, '旬') = ''" to BadFunction.UNIT, "sqrt(\"没有这个字段\") > 1" to AnalysisActions.EXPRESSION_FIELD,
            "in_area('散点') = 1" to BadFunction.AREAS, "(SELECT 1) = area()" to BadFunction.SELECT, "\"深度\" >" to AnalysisActions.BAD_CONDITION, "(\"深度\" > 1" to BadFunction.OPEN, "\"样号\" = '(' >" to AnalysisActions.BAD_CONDITION, "arae() > 1" to AnalysisActions.BAD_CONDITION,
            // As a Chinese keyboard gives them; within a text they are only text.
            "sqrt（\"深度\"） > 2" to BadFunction.WIDE, "power(\"深度\"，2) > 1" to BadFunction.WIDE, "\"深度\" ＞ 2" to BadFunction.WIDE, "“深度” > 2" to BadFunction.WIDE, "\"样号\" = '（1，2）' >" to AnalysisActions.BAD_CONDITION,
            // The latitude first; metres.
            "distance_to(30.6, 114.3) < 500" to BadFunction.ORDER, "azimuth_to(529726, 3387777) > 0" to BadFunction.DEGREES,
        )) {
            val o = run(Workspace.LAYER_FILTER, """{"layer": "$layer", "filter": ${JsonPrimitive(filter)}}""")
            assertTrue(o is org.geocrew.core.action.Outcome.Failed && o.code == code && o.code in AnalysisActions.FAILURES, "$filter: $o")
            assertNull(LayerFilters.of(workspace.current!!, layer))
        }
        // The example's degrees, in a layer of metres; a position worked out, or from fields, is taken as it comes.
        val refused = run(Workspace.LAYER_FILTER, """{"layer": "杂 EPSG:4547", "filter": "distance_to(114.3, 30.6) < 500"}""")
        assertEquals(BadFunction.METRES, failure(refused))
        done(run(Workspace.LAYER_FILTER, """{"layer": "杂 EPSG:4547", "filter": "distance_to(x(), y()) < 500"}"""))
    }
}
