package org.geocrew.storage

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Editing
import org.junit.Before

/**
 * A project with untidy layers of every kind and a DEM, and what each of the analysis tools takes to run on them: for tests that
 * go through all the tools, those added later among them. [name] keeps each test's files apart.
 */
abstract class AnalysisBench(private val name: String) {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-$name")
    private val journals = File(context.noBackupFilesDir, "journals-$name")
    private val online = File(context.noBackupFilesDir, "online-$name")
    protected val outside = File(context.filesDir, "$name-outside")
    protected lateinit var workspace: Workspace
    protected lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        // The tools name what they add in the phone's language: here English, whatever the phone.
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
        NativeData.setup(context)
        for (folder in listOf(root, journals, online, outside)) folder.deleteRecursively()
        outside.mkdirs()
        workspace = Workspace(Projects(root, journals, online))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            RasterActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
    }

    protected fun run(action: String, params: String = "{}"): Outcome = run(action, Json.parseToJsonElement(params).jsonObject)

    protected fun run(action: String, params: JsonObject): Outcome = runBlocking { registry.invoke(Caller.USER, action, params) }

    protected fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    protected fun failure(o: Outcome): String = assertIs<Outcome.Failed>(o, o.toString()).code

    protected fun features(layer: String): List<JsonObject> =
        done(run(Workspace.FEATURES, """{"layer": ${JsonPrimitive(layer)}}""")).getValue("features").jsonArray.map { it.jsonObject }

    protected fun filter(layer: String, expression: String) =
        done(run(Workspace.LAYER_FILTER, """{"layer": "$layer", "filter": ${JsonPrimitive(expression)}}"""))

    protected fun value(f: JsonObject, field: String): String? = (f.getValue("properties").jsonObject[field] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull

    /** What [layers] puts in the layer named, of the rows it would. */
    protected var rowsOf: (name: String, rows: List<Pair<String, String?>>) -> List<Pair<String, String?>> = { _, rows -> rows }

    // Makes layer [name] from [template] with text fields 类 and 留 and a number 深度, and saves [rows] in it, each its
    // properties and its shape (null for none).
    protected fun layer(name: String, template: String, rows: List<Pair<String, String?>>, numbers: List<String> = listOf("深度")) {
        done(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "$template"}"""))
        for (field in listOf("类", KEEP)) done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": ${JsonPrimitive(field)}, "type": "string"}"""))
        for (field in numbers) done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "$field", "type": "real"}"""))
        done(run(Editing.START, """{"layer": "$name"}"""))
        for ((properties, shape) in rowsOf(name, rows)) {
            done(run(Editing.ADD, """{"layer": "$name", ${shape?.let { "\"geometry\": $it, " }.orEmpty()}"properties": {$properties}}"""))
        }
        done(run(Editing.SAVE_ALL))
    }

    /** The longitude the layers' west side lies at; near 180 they reach across the 180th meridian, as people write it there: 179.999, then -179.999. */
    protected var west = 114.3

    private fun position(x: Double, y: Double): String {
        // To the ten billionth of a degree, so that the same place comes out the same wherever [west] is.
        val longitude = Math.round((west + x) * 1e10) / 1e10
        return "[${if (longitude > 180) Math.round((longitude - 360) * 1e10) / 1e10 else longitude}, ${30.6 + y}]"
    }

    protected fun point(x: Double, y: Double) = """{"type": "Point", "coordinates": ${position(x, y)}}"""

    protected fun ring(vararg xy: Double) = xy.toList().chunked(2).joinToString(", ", "[", "]") { (x, y) -> position(x, y) }

    protected fun line(vararg xy: Double) = """{"type": "LineString", "coordinates": ${ring(*xy)}}"""

    protected fun area(vararg rings: String) = """{"type": "Polygon", "coordinates": [${rings.joinToString()}]}"""

    protected fun square(x: Double, y: Double, side: Double) = ring(x, y, x + side, y, x + side, y + side, x, y + side, x, y)

    protected fun tag(keep: Boolean, kind: String) = """"类": "$kind", ${JsonPrimitive(KEEP)}: "${if (keep) "是" else "否"}""""

    // Untidy layers a few hundred metres across: bent and closed lines, areas with a hole, a bow tie, features with no shape and
    // no value; in each, some marked 否 that would change what comes out.
    protected fun layers(name: String, inTeam: Boolean = false) {
        if (inTeam) assertIs<ActionResult.Done>(workspace.createAndOpen(name, "zh", online = true)) else done(run(Workspace.CREATE, """{"name": "$name", "language": "zh"}"""))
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

    /** How many times round the Earth from the layers the DEM's longitudes are counted: with -1 it lies at -180.001 what the layers have at 179.999. */
    protected var demTurns = 0

    // Heights 100 m and up, on no even slope, over the whole of the layers: 30 by 30 pixels of about 25 m.
    protected fun dem(): File {
        val folder = File(outside, "$west $demTurns").apply { mkdirs() }
        val file = File(folder, "$DEM.asc")
        if (file.exists()) return file
        val rows = (0 until 30).joinToString("\n") { r -> (0 until 30).joinToString(" ") { c -> "${100 + 3 * c + 2 * (30 - r) + (c * 7 + r * 5) % 11}" } }
        file.writeText("ncols 30\nnrows 30\nxllcorner ${Math.round((west - 0.001 + 360 * demTurns) * 1e6) / 1e6}\nyllcorner 30.599\ncellsize 0.00025\nNODATA_value -9999\n$rows\n")
        File(folder, "$DEM.prj").writeText(
            """GEOGCS["GCS_WGS_1984",DATUM["D_WGS_1984",SPHEROID["WGS_1984",6378137.0,298.257223563]],PRIMEM["Greenwich",0.0],UNIT["Degree",0.0174532925199433]]""",
        )
        return file
    }

    // The parameters of [spec] that name a vector layer, with what each may hold.
    protected fun layerKeys(spec: ActionSpec): Map<String, String> = spec.params.getValue("properties").jsonObject.mapNotNull { (key, p) ->
        (p.jsonObject["x-layer"] as? JsonPrimitive)?.content?.takeIf { it != "dem" }?.let { key to it }
    }.toMap()

    // What to run [spec] with: each layer it can take, those of [SPECIAL], and the numbers its form opens on.
    protected fun params(spec: ActionSpec): JsonObject {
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

    /** The layers a tool made, by what it came to. */
    protected fun madeBy(o: Outcome): List<String> {
        val out = done(o)
        return (listOfNotNull(out[ToolResult.LAYER]) + out[ToolResult.LAYERS]?.jsonArray.orEmpty()).map { it.jsonPrimitive.content }.distinct()
    }

    /** What tool [spec] comes to, or came to as [o] says: its failure's code, or its figures, counts and every feature of the layers it made. */
    protected fun result(spec: ActionSpec, o: Outcome = run(spec.id, params(spec))): String {
        if (o is Outcome.Failed) return "failed: ${o.code}"
        val out = done(o)
        val said = listOf(ToolResult.FIGURES, ToolResult.COMMON, ToolResult.LEFT_OUT, ToolResult.WHY).map { "$it ${out[it]}" }
        return (said + madeBy(o).flatMapIndexed { k, name -> features(name).map { "layer ${k + 1}: $it" } }).joinToString("\n")
    }

    protected companion object {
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
            AnalysisActions.EXTRACT to """{"filter": "\"类\" <> '丙'"}""",
            AnalysisActions.REPROJECT to """{"srs": "EPSG:4547"}""",
            AnalysisActions.IDW to """{"field": "深度"}""",
            AnalysisActions.APPARENT_DIP to """{"dip_direction": "倾向", "dip": "倾角", "azimuth": 45}""",
            AnalysisActions.ATTITUDE_MEAN to """{"dip_direction": "倾向", "dip": "倾角"}""",
            AnalysisActions.FOLD_AXIS to """{"dip_direction": "倾向", "dip": "倾角"}""",
            AnalysisActions.OUTCROP to """{"dip_direction": "倾向", "dip": "倾角", "metres": 100}""",
        )
    }
}
