package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.ProjectFormat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The analysis tools on layers with a filter on: only what it lets through is worked on, of every layer a tool takes (ADR 0007, 0017).
@RunWith(AndroidJUnit4::class)
class AnalysisFiltersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-analysis-filters")
    private val journals = File(context.noBackupFilesDir, "journals-analysis-filters")
    private val outside = File(context.filesDir, "analysis-filters-outside")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (folder in listOf(root, journals, outside)) folder.deleteRecursively()
        outside.mkdirs()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
    }

    private fun run(action: String, params: String = "{}"): Outcome = run(action, Json.parseToJsonElement(params).jsonObject)

    private fun run(action: String, params: JsonObject): Outcome = runBlocking { registry.invoke(Caller.USER, action, params) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    private fun failure(o: Outcome): String = assertIs<Outcome.Failed>(o, o.toString()).code

    private fun features(layer: String): List<JsonObject> =
        done(run(Workspace.FEATURES, """{"layer": ${JsonPrimitive(layer)}}""")).getValue("features").jsonArray.map { it.jsonObject }

    private fun filter(layer: String, expression: String) =
        done(run(Workspace.LAYER_FILTER, """{"layer": "$layer", "filter": ${JsonPrimitive(expression)}}"""))

    private fun value(f: JsonObject, field: String): String? = (f.getValue("properties").jsonObject[field] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

    // Makes layer [name] from [template] with text fields 类 and 留 and a number 深度, and saves [rows] in it, each its
    // properties and its shape (null for none).
    private fun layer(name: String, template: String, rows: List<Pair<String, String?>>, numbers: List<String> = listOf("深度")) {
        done(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "$template"}"""))
        for (field in listOf("类", KEEP)) done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": ${JsonPrimitive(field)}, "type": "string"}"""))
        for (field in numbers) done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "$field", "type": "real"}"""))
        done(run(Editing.START, """{"layer": "$name"}"""))
        for ((properties, shape) in rows) {
            done(run(Editing.ADD, """{"layer": "$name", ${shape?.let { "\"geometry\": $it, " }.orEmpty()}"properties": {$properties}}"""))
        }
        done(run(Editing.SAVE_ALL))
    }

    private fun point(x: Double, y: Double) = """{"type": "Point", "coordinates": [${114.3 + x}, ${30.6 + y}]}"""

    private fun ring(vararg xy: Double) = xy.toList().chunked(2).joinToString(", ", "[", "]") { (x, y) -> "[${114.3 + x}, ${30.6 + y}]" }

    private fun line(vararg xy: Double) = """{"type": "LineString", "coordinates": ${ring(*xy)}}"""

    private fun area(vararg rings: String) = """{"type": "Polygon", "coordinates": [${rings.joinToString()}]}"""

    private fun square(x: Double, y: Double, side: Double) = ring(x, y, x + side, y, x + side, y + side, x, y + side, x, y)

    private fun tag(keep: Boolean, kind: String) = """"类": "$kind", ${JsonPrimitive(KEEP)}: "${if (keep) "是" else "否"}""""

    // Untidy layers a few hundred metres across: bent and closed lines, areas with a hole, a bow tie, features with no shape and
    // no value; in each, some marked 否 that would change what comes out.
    private fun layers(name: String) {
        done(run(Workspace.CREATE, """{"name": "$name", "language": "zh"}"""))
        fun sample(n: Int, keep: Boolean, kind: String, x: Double, y: Double, direction: Int, dip: Int, depth: Double) =
            """"点名": "D00$n", ${tag(keep, kind)}, "倾向": $direction, "倾角": $dip, "深度": $depth""" to point(x, y)
        // The planes lie round a hinge running north, so a fold's hinge comes of them; 否 has one that dips north.
        layer(
            POINTS, "field-point",
            listOf(
                sample(1, true, "甲", 0.0011, 0.0013, 90, 40, 5.0), sample(2, true, "甲", 0.0027, 0.0008, 272, 35, 0.0001), sample(3, false, "丙", 0.0004, 0.0031, 1, 80, 900.0),
                sample(4, true, "乙", 0.0042, 0.0037, 88, 62, 12.5), sample(5, true, "乙", 0.0019, 0.0044, 268, 55, 7.0), sample(6, false, "甲", 0.0049, 0.0002, 5, 70, -40.0),
                """"点名": "D007", ${tag(true, "甲")}""" to null, """"点名": "D008", ${tag(false, "乙")}, "深度": 3""" to null,
            ),
            numbers = listOf("深度", "倾向", "倾角"),
        )
        layer(
            POINTS_2, "field-point",
            listOf(
                """"点名": "D001", ${tag(false, "丙")}, "深度": 500""" to point(0.0012, 0.0012), """"点名": "D001", ${tag(true, "甲")}, "深度": 21""" to point(0.0031, 0.0029),
                """"点名": "D004", ${tag(true, "乙")}, "深度": 33.25""" to point(0.0008, 0.0041), """"点名": "D005", ${tag(true, "乙")}""" to point(0.0045, 0.0012),
            ),
        )
        layer(
            LINES, "field-line",
            listOf(
                """"名称": "弯的", ${tag(true, "甲")}, "深度": 1""" to line(0.0002, 0.0005, 0.0021, 0.0009, 0.0018, 0.0027, 0.0046, 0.0031),
                """"名称": "闭合", ${tag(true, "乙")}, "深度": 2""" to line(0.001, 0.001, 0.003, 0.001, 0.003, 0.0035, 0.001, 0.0035, 0.001, 0.001),
                """"名称": "不要", ${tag(false, "丙")}, "深度": 3""" to line(0.0, 0.0046, 0.0024, 0.0002, 0.0049, 0.0046, 0.0, 0.0046),
                """"名称": "没有图形", ${tag(true, "甲")}""" to null,
            ),
        )
        layer(
            LINES_2, "field-line",
            listOf(
                """"名称": "横", ${tag(true, "甲")}""" to line(0.0, 0.0021, 0.005, 0.0023), """"名称": "竖", ${tag(false, "甲")}""" to line(0.0026, 0.0, 0.0027, 0.005),
            ),
        )
        layer(
            AREAS, "field-polygon",
            listOf(
                """"名称": "带洞", ${tag(true, "甲")}, "深度": 4""" to area(square(0.0005, 0.0005, 0.0026), square(0.0014, 0.0017, 0.0007)),
                """"名称": "小", ${tag(true, "乙")}, "深度": 5""" to area(square(0.0036, 0.0033, 0.0011)),
                """"名称": "不要", ${tag(false, "丙")}, "深度": 6""" to area(square(0.0001, 0.0036, 0.0012), square(0.0003, 0.0038, 0.0002)),
            ),
        )
        layer(
            AREAS_2, "field-polygon",
            listOf(
                """"名称": "北", ${tag(true, "甲")}""" to area(square(0.0009, 0.0022, 0.0031)), """"名称": "南", ${tag(false, "乙")}""" to area(square(0.0002, 0.0001, 0.0019)),
            ),
        )
        // Two the same and a bow tie, in each half.
        val bow = area(ring(0.001, 0.001, 0.002, 0.002, 0.002, 0.001, 0.001, 0.002, 0.001, 0.001))
        val bow2 = area(ring(0.003, 0.001, 0.0041, 0.002, 0.0041, 0.001, 0.003, 0.002, 0.003, 0.001))
        val twice = area(square(0.0031, 0.0033, 0.0004), square(0.0032, 0.0034, 0.0001))
        layer(
            UNTIDY, "field-polygon",
            listOf(
                """"名称": "同", ${tag(true, "甲")}""" to twice, """"名称": "同", ${tag(true, "甲")}""" to twice, """"名称": "领结", ${tag(true, "甲")}""" to bow,
                """"名称": "同二", ${tag(false, "甲")}""" to twice, """"名称": "同二", ${tag(false, "甲")}""" to twice, """"名称": "领结二", ${tag(false, "甲")}""" to bow2,
            ),
        )
        done(run(RasterActions.ADD, """{"path": ${JsonPrimitive(dem().path)}}"""))
    }

    // Heights 100 m and up, on no even slope, over the whole of the layers: 30 by 30 pixels of about 25 m.
    private fun dem(): File {
        val file = File(outside, "$DEM.asc")
        if (file.exists()) return file
        val rows = (0 until 30).joinToString("\n") { r -> (0 until 30).joinToString(" ") { c -> "${100 + 3 * c + 2 * (30 - r) + (c * 7 + r * 5) % 11}" } }
        file.writeText("ncols 30\nnrows 30\nxllcorner 114.299\nyllcorner 30.599\ncellsize 0.00025\nNODATA_value -9999\n$rows\n")
        File(outside, "$DEM.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        return file
    }

    // The parameters of [spec] that name a vector layer, with what each may hold.
    private fun layerKeys(spec: ActionSpec): Map<String, String> = spec.params.getValue("properties").jsonObject.mapNotNull { (key, p) ->
        (p.jsonObject["x-layer"] as? JsonPrimitive)?.content?.takeIf { it != "dem" }?.let { key to it }
    }.toMap()

    // What to run [spec] with: each layer it can take, those of [SPECIAL], and the numbers its form opens on.
    private fun params(spec: ActionSpec): JsonObject {
        val special = SPECIAL[spec.id]?.let { Json.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
        val required = spec.params["required"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
        val given = LinkedHashMap<String, JsonElement>()
        for ((key, p) in spec.params.getValue("properties").jsonObject) {
            val property = p.jsonObject
            val first = key == "layer"
            val layer = when ((property["x-layer"] as? JsonPrimitive)?.content) {
                "point" -> if (first) POINTS else POINTS_2
                "line", "line_or_area" -> if (first) LINES else LINES_2
                "area" -> if (first || layerKeys(spec)["layer"] != "area") AREAS else AREAS_2
                "vector" -> if (first) POINTS else POINTS_2
                "dem" -> DEM
                else -> null
            }
            val value = special[key] ?: layer?.let(::JsonPrimitive) ?: (property["default"] as? JsonPrimitive).takeIf { key in required }
            if (key == "name") given[key] = JsonPrimitive("结果_${spec.id.substringAfter('.')}")
            else if (value != null) given[key] = value
            else assertTrue(key !in required, "say in SPECIAL what ${spec.id} takes as $key")
        }
        return JsonObject(given)
    }

    // What tool [spec] comes to: its failure's code, or its figures, counts and every feature of the layers it made.
    private fun result(spec: ActionSpec): String {
        val out = when (val o = run(spec.id, params(spec))) {
            is Outcome.Failed -> return "failed: ${o.code}"
            else -> done(o)
        }
        val made = (listOfNotNull(out[ToolResult.LAYER]) + out[ToolResult.LAYERS]?.jsonArray.orEmpty()).map { it.jsonPrimitive.content }.distinct()
        val said = listOf(ToolResult.FIGURES, ToolResult.COMMON, ToolResult.LEFT_OUT, ToolResult.WHY).map { "$it ${out[it]}" }
        return (said + made.flatMap { name -> features(name).map { "$name $it" } }).joinToString("\n")
    }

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

    private companion object {
        const val POINTS = "点, 一"
        const val POINTS_2 = "点二"
        const val LINES = "线"
        const val LINES_2 = "线二"
        const val AREAS = "面"
        const val AREAS_2 = "面二"
        const val UNTIDY = "乱的面"
        const val DEM = "高程"
        val LAYERS = listOf(POINTS, POINTS_2, LINES, LINES_2, AREAS, AREAS_2, UNTIDY)

        // A field's name with a quote in it, and Chinese: the filter has to write it as SQL does.
        const val KEEP = "留\"用"
        const val FILTER = "\"留\"\"用\" = '是'"

        // What a tool takes besides the first layer of each kind and the numbers its form opens on.
        val SPECIAL: Map<String, String> = mapOf(
            AnalysisActions.FIELD_JOIN to """{"field": "点名", "other_field": "点名"}""",
            AnalysisActions.POINTS_TO_LINE to """{"order_by": "深度"}""",
            AnalysisActions.SPLIT_LINES to """{"how": "points", "within": 60}""",
            AnalysisActions.BOUNDS to """{"layer": "$LINES"}""",
            AnalysisActions.MOVE to """{"east": 5}""",
            AnalysisActions.CHECK_GEOMETRY to """{"layer": "$UNTIDY"}""",
            AnalysisActions.REPAIR_GEOMETRY to """{"layer": "$UNTIDY"}""",
            AnalysisActions.FILL_HOLES to """{"layer": "$UNTIDY"}""",
            AnalysisActions.DROP_SMALL to """{"below": 20000}""",
            AnalysisActions.DEDUPE to """{"layer": "$UNTIDY"}""",
            AnalysisActions.FIELD_STATS to """{"field": "深度"}""",
            AnalysisActions.SUMMARIZE to """{"how": "area", "sum": "深度"}""",
            AnalysisActions.CLUSTER to """{"metres": 250, "least": 2}""",
            AnalysisActions.POINTS_ALONG to """{"metres": 70}""",
            AnalysisActions.CHAINAGE to """{"metres": 90}""",
            AnalysisActions.PARALLEL to """{"metres": 20}""",
            AnalysisActions.PUSH to """{"bearing": 45, "distance_field": "深度"}""",
            AnalysisActions.SPLIT_BY_FIELD to """{"field": "类"}""",
            AnalysisActions.REPROJECT to """{"srs": "EPSG:4547"}""",
            AnalysisActions.IDW to """{"field": "深度"}""",
            AnalysisActions.APPARENT_DIP to """{"dip_direction": "倾向", "dip": "倾角", "azimuth": 45}""",
            AnalysisActions.ATTITUDE_MEAN to """{"dip_direction": "倾向", "dip": "倾角"}""",
            AnalysisActions.FOLD_AXIS to """{"dip_direction": "倾向", "dip": "倾角"}""",
        )
    }
}
