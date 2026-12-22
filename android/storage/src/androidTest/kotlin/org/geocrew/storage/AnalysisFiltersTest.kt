package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.junit.Test
import org.junit.runner.RunWith

// The analysis tools on layers with a filter on: only what it lets through is worked on, of every layer a tool takes (ADR 0007, 0017).
@RunWith(AndroidJUnit4::class)
class AnalysisFiltersTest : AnalysisBench("analysis-filters") {
    /**
     * Every analysis tool there is, on layers with a filter on, comes to what it comes to on the same layers with the
     * features the filter hides deleted, and to something else with no filter: none is missed, a tool added later neither.
     */
    @Test
    fun everyToolWorksOnlyOnWhatTheFiltersLetThrough() {
        val specs = AnalysisActions.SPECS.filter { layerKeys(it).isNotEmpty() }
        layers("筛选")
        for (l in LAYERS) filter(l, FILTER)
        val filtered = specs.associate { it.id to result(it) }
        layers("删了")
        for (l in LAYERS) {
            run(Editing.START, """{"layer": "$l"}""") // a layer saved just now is still being edited
            for (f in features(l)) if (value(f, KEEP) != "是") done(run(Editing.DELETE, """{"layer": "$l", "fid": ${f.getValue("id")}}"""))
            done(run(Editing.SAVE_ALL))
        }
        val deleted = specs.associate { it.id to result(it) }
        layers("全部")
        val all = specs.associate { it.id to result(it) }
        for (spec in specs) {
            assertTrue(!deleted.getValue(spec.id).startsWith("failed"), "${spec.id} ${params(spec)} ${deleted[spec.id]}")
            assertEquals(deleted[spec.id], filtered[spec.id], "${spec.id}: only what the filters let through")
            assertNotEquals(all[spec.id], filtered[spec.id], "${spec.id}: the hidden features matter to it, or this proves nothing")
        }
    }

    /** Of each layer each tool takes: a filter that cannot be used stops it, and so does one that leaves nothing, each saying so. */
    @Test
    fun everyToolRefusesALayerWhoseFilterIsBrokenOrLeavesNothing() {
        layers("用不了")
        val project = workspace.current!!
        fun kept() = project.layers.map { it.name }
        val before = kept()
        for (spec in AnalysisActions.SPECS) for (key in layerKeys(spec).keys) {
            val layer = params(spec).getValue(key).jsonPrimitive.content
            filter(layer, "\"类\" = '哪一类都不是'")
            assertEquals(AnalysisActions.FILTERED_OUT, failure(run(spec.id, params(spec))), "${spec.id}, $key")
            // As one left behind by a field that was renamed: SQLite would read the name as text and find none, or all.
            val id = project.layers.single { it.name == layer }.id
            project.data { it.sql("UPDATE ${ProjectFormat.FILTER_TABLE} SET expression = ${ProjectFormat.quote("\"原来的字段\" <> '是'")} WHERE layer_id = '$id'") }
            assertEquals(AnalysisActions.BAD_FILTER, failure(run(spec.id, params(spec))), "${spec.id}, $key")
            filter(layer, "")
        }
        assertEquals(before, kept(), "nothing was made")
    }

    /**
     * A buffer, a count of points in areas, a join by location and the figures of a field, with the filter on the one layer,
     * the other, and both. By hand: of the four points, 甲1 (3) and 乙1 (0.0001) lie in 东, 甲2 (10) in 西, 甲3 (no depth) in none.
     */
    @Test
    fun bufferCountJoinAndFiguresTakeTheFiltersOfEitherLayerAndBoth() {
        done(run(Workspace.CREATE, """{"name": "两边", "language": "zh"}"""))
        layer(
            "采样", "field-point",
            listOf(
                """"点名": "甲1", ${tag(true, "甲")}, "深度": 3""" to point(0.0012, 0.0011), """"点名": "乙1", ${tag(false, "乙")}, "深度": 0.0001""" to point(0.0013, 0.0017),
                """"点名": "甲2", ${tag(true, "甲")}, "深度": 10""" to point(-0.0021, 0.0011), """"点名": "甲3", ${tag(true, "甲")}""" to point(0.03, 0.03),
            ),
        )
        layer(
            "地块", "field-polygon",
            listOf(
                """"名称": "东", ${tag(true, "甲")}""" to area(square(0.001, 0.001, 0.001)), """"名称": "西", ${tag(false, "乙")}""" to area(square(-0.003, 0.0007, 0.0015)),
            ),
        )
        // The count of each area with its sum of depths, and each point with the area it lies in.
        fun counts(): Map<String?, List<String?>> {
            val out = done(run(AnalysisActions.SUMMARIZE, """{"layer": "采样", "how": "area", "area": "地块", "sum": "深度", "name": "数"}"""))
            val rows = features(out.getValue(ToolResult.LAYER).jsonPrimitive.content)
            // The new fields' names follow the phone's language.
            return rows.associate { f -> value(f, "名称") to listOf(value(f, "count") ?: value(f, "个数"), value(f, "sum_深度") ?: value(f, "合计_深度")).map { it?.toDouble()?.toString() } }
        }
        fun joined(): Map<String?, String?> {
            val out = done(run(AnalysisActions.LOCATION_JOIN, """{"layer": "采样", "area": "地块", "name": "连"}"""))
            return features(out.getValue(ToolResult.LAYER).jsonPrimitive.content).associate { value(it, "点名") to value(it, "地块_名称") }
        }
        fun buffered(layer: String) = features(done(run(AnalysisActions.BUFFER, """{"layer": "$layer", "metres": 5, "name": "圈"}""")).getValue(ToolResult.LAYER).jsonPrimitive.content).size
        fun figure(name: String): String? =
            done(run(AnalysisActions.FIELD_STATS, """{"layer": "采样", "field": "深度"}""")).getValue(ToolResult.FIGURES).jsonObject[name]?.jsonPrimitive?.content

        // How many points an area holds, then the sum of their depths.
        assertEquals(mapOf<String?, String?>("东" to "2.0", "西" to "1.0"), counts().mapValues { it.value.first() })
        assertEquals(mapOf<String?, String?>("甲1" to "东", "乙1" to "东", "甲2" to "西", "甲3" to null), joined())
        assertEquals(listOf(4, 2), listOf(buffered("采样"), buffered("地块")))
        assertEquals(listOf<String?>("4", "3", "0.0001"), listOf(figure("features"), figure("numbers"), figure("min")))

        filter("采样", FILTER)
        assertEquals(mapOf<String?, List<String?>>("东" to listOf("1.0", "3.0"), "西" to listOf("1.0", "10.0")), counts(), "the points' filter")
        assertEquals(mapOf<String?, String?>("甲1" to "东", "甲2" to "西", "甲3" to null), joined())
        assertEquals(3, buffered("采样"))
        assertEquals(listOf<String?>("3", "2", "3", "6.5"), listOf(figure("features"), figure("numbers"), figure("min"), figure("mean")))

        filter("地块", FILTER)
        assertEquals(mapOf<String?, List<String?>>("东" to listOf("1.0", "3.0")), counts(), "both")
        assertEquals(mapOf<String?, String?>("甲1" to "东", "甲2" to null, "甲3" to null), joined())
        assertEquals(1, buffered("地块"))

        filter("采样", "")
        assertEquals(mapOf<String?, String?>("东" to "2.0"), counts().mapValues { it.value.first() }, "the areas' filter")
        assertEquals(mapOf<String?, String?>("甲1" to "东", "乙1" to "东", "甲2" to null, "甲3" to null), joined())

        // Its layers' filters are the user's to change; the tools change none.
        val listed = done(run(Workspace.CURRENT)).getValue("layers").jsonArray.map { it.jsonObject }
        assertEquals(listOf("地块"), listed.filter { it["filter"].let { f -> f is JsonPrimitive && f !is JsonNull } }.map { it.getValue("name").jsonPrimitive.content })
        assertEquals(4, features("采样").size)
        assertEquals(2, done(run(Workspace.LAYER_INFO, """{"layer": "地块"}""")).getValue("count").jsonPrimitive.int)
    }
}
