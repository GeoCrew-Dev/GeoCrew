package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.project.GaussCrs
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Projects and their layers through the action registry, as the interface and the AI use them.
@RunWith(AndroidJUnit4::class)
class WorkspaceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-workspace")
    private val journals = File(context.noBackupFilesDir, "journals-workspace")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun output(o: Outcome): JsonObject = ((o as? Outcome.Done) ?: throw AssertionError("not done: $o")).output.jsonObject

    @Test
    fun aFieldDayThroughActions() {
        val created = output(run(Workspace.CREATE, """{"name": "测区", "language": "zh"}"""))
        assertTrue(created.getValue("layers").jsonArray.isEmpty(), "a new project starts empty")
        val made = output(run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")).getValue("layers").jsonArray.single().jsonObject
        assertEquals(listOf("野外点", "field-point", "POINT", "EPSG:4490"), listOf("name", "template", "geometry", "srs").map { made.getValue(it).jsonPrimitive.content })
        assertIs<Outcome.Failed>(run(Workspace.LAYER_CREATE, """{"name": "野外点"}"""), "the name is taken")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        assertEquals(Outcome.Failed("unsaved", "save or discard the edits of 野外点 first"), run(Workspace.CLOSE))
        assertIs<Outcome.Failed>(run(Workspace.OPEN, """{"name": "测区"}"""), "nor can another project open")
        run(Editing.SAVE_ALL)
        // An undone point leaves nothing unsaved, and something to redo, until the project closes.
        run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D002"}}""")
        run(ActionRegistry.UNDO, """{"scope": "project"}""")
        assertTrue(registry.canRedo(Workspace.PROJECT_SCOPE))
        assertIs<Outcome.Done>(run(Workspace.CLOSE), "the layer stops being edited, with nothing unsaved")
        assertNull(workspace.current)
        assertFalse(registry.canRedo(Workspace.PROJECT_SCOPE), "closing ends the project's history")

        val listed = output(run(Workspace.LIST)).getValue("projects").jsonArray.single().jsonObject
        assertEquals("测区", listed.getValue("name").jsonPrimitive.content)
        assertTrue(listed.getValue("modified").jsonPrimitive.content.toLong() > 0)
        assertEquals(1, listed.getValue("layers").jsonPrimitive.content.toInt())
        assertEquals(1L, listed.getValue("features").jsonPrimitive.content.toLong(), "the saved point")
        assertTrue(listed.getValue("bytes").jsonPrimitive.content.toLong() > 0)
        assertTrue(listed.containsKey("created"))
        assertIs<Outcome.Done>(run(Workspace.OPEN, """{"name": "测区"}"""))
        val target = workspace.current!!.target("野外点")
        assertEquals(1, target.store.features().size)
    }

    @Test
    fun layersReadAsGeoJson() {
        run(Workspace.CREATE, """{"name": "图", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val empty = output(run(Workspace.FEATURES, """{"layer": "野外点"}"""))
        assertEquals("FeatureCollection", empty.getValue("type").jsonPrimitive.content)
        assertEquals(false, empty.getValue("editing").jsonPrimitive.content.toBoolean())
        val description = empty.getValue("fields").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "描述" }
        assertEquals("string", description.getValue("type").jsonPrimitive.content)
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        val edited = output(run(Workspace.FEATURES, """{"layer": "野外点"}"""))
        assertEquals(true, edited.getValue("modified").jsonPrimitive.content.toBoolean())
        val feature = edited.getValue("features").jsonArray.single().jsonObject
        assertEquals(-1, feature.getValue("id").jsonPrimitive.content.toInt(), "an unsaved feature shows with its negative fid")
        assertEquals("D001", feature.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content)
    }

    @Test
    fun aFieldIsSummedUpAsEdited() {
        run(Workspace.CREATE, """{"name": "统计", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "倾角", "type": "real"}"""))
        run(Editing.START, """{"layer": "野外点"}""")
        for ((name, dip) in listOf("D001" to "30", "D002" to "40", "D003" to "null", "D004" to "50")) {
            run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "$name", "描述": "砂岩", "倾角": $dip}}""")
        }
        // The unsaved points count: the summary is of the layer as edited.
        val dips = output(run(Workspace.STATS, """{"layer": "野外点", "field": "倾角"}"""))
        assertEquals(4, dips.getValue("features").jsonPrimitive.content.toInt())
        assertEquals(1, dips.getValue("empty").jsonPrimitive.content.toInt())
        val numbers = dips.getValue("numbers").jsonObject
        assertEquals(40.0, numbers.getValue("mean").jsonPrimitive.content.toDouble())
        assertEquals(30.0, numbers.getValue("min").jsonPrimitive.content.toDouble())
        assertEquals(10.0, numbers.getValue("sd").jsonPrimitive.content.toDouble(), 1e-9)
        val rocks = output(run(Workspace.STATS, """{"layer": "野外点", "field": "描述"}"""))
        assertFalse(rocks.containsKey("numbers"), "a text field has no numbers")
        assertEquals("砂岩", rocks.getValue("common").jsonArray.single().jsonObject.getValue("value").jsonPrimitive.content)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.STATS, """{"layer": "野外点", "field": "走向"}""") as Outcome.Failed).code)
    }

    @Test
    fun aLayerClippedByAreasKeepsWhatLiesWithinCutAtTheEdges() {
        run(Workspace.CREATE, """{"name": "裁剪", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "工作区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "远点", "language": "zh"}""")
        val params = """{"layer": "野外点", "area": "工作区", "name": "野外点_工作区内"}"""
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.CLIP, """{"layer": "断层", "area": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_AREA, (run(Workspace.CLIP, """{"layer": "野外点", "area": "空区"}""") as Outcome.Failed).code)
        for (l in listOf("野外点", "断层", "工作区", "远点")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "工作区", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "一号区"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.32, 30.62]}, "properties": {"点名": "D002"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.295, 30.605], [114.315, 30.605]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "远点", "geometry": {"type": "Point", "coordinates": [115.0, 31.0]}, "properties": {"点名": "D009"}}""")
        assertEquals("unsaved", (run(Workspace.CLIP, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_INSIDE, (run(Workspace.CLIP, """{"layer": "远点", "area": "工作区"}""") as Outcome.Failed).code)
        assertTrue(output(run(Workspace.CURRENT)).getValue("layers").jsonArray.none { it.jsonObject.getValue("name").jsonPrimitive.content.startsWith("远点_") }, "nothing added")

        val layers = output(run(Workspace.CLIP, params)).getValue("layers").jsonArray.map { it.jsonObject }
        val points = layers.single { it.getValue("name").jsonPrimitive.content == "野外点_工作区内" }
        assertEquals("POINT", points.getValue("geometry").jsonPrimitive.content, "points stay points")
        assertEquals("EPSG:4490", points.getValue("srs").jsonPrimitive.content)
        val inside = output(run(Workspace.FEATURES, """{"layer": "野外点_工作区内"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("D001", inside.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content)

        val cut = output(run(Workspace.CLIP, """{"layer": "断层", "area": "工作区"}""")).getValue("layers").jsonArray
        assertTrue(cut.any { it.jsonObject.getValue("name").jsonPrimitive.content == "断层_clipped" })
        val line = output(run(Workspace.FEATURES, """{"layer": "断层_clipped"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("F1", line.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        val coordinates = line.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.let { c ->
            if (c[0].jsonArray[0] is JsonArray) c[0].jsonArray else c
        }.map { it.jsonArray[0].jsonPrimitive.double }
        assertEquals(114.3, coordinates.min(), 1e-9, "cut at the west edge: $coordinates")
        assertEquals(114.31, coordinates.max(), 1e-9, "and at the east edge")
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun aLayerErasedByAreasKeepsWhatLiesOutsideCutAtTheEdges() {
        run(Workspace.CREATE, """{"name": "擦除", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "保护区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "里点", "language": "zh"}""")
        val params = """{"layer": "野外点", "area": "保护区", "name": "野外点_保护区外"}"""
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.ERASE, """{"layer": "断层", "area": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_AREA, (run(Workspace.ERASE, """{"layer": "野外点", "area": "空区"}""") as Outcome.Failed).code)
        for (l in listOf("野外点", "断层", "保护区", "里点")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "保护区", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "一号区"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.32, 30.62]}, "properties": {"点名": "D002"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.295, 30.605], [114.315, 30.605]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "里点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D009"}}""")
        assertEquals("unsaved", (run(Workspace.ERASE, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_OUTSIDE, (run(Workspace.ERASE, """{"layer": "里点", "area": "保护区"}""") as Outcome.Failed).code)
        assertTrue(output(run(Workspace.CURRENT)).getValue("layers").jsonArray.none { it.jsonObject.getValue("name").jsonPrimitive.content.startsWith("里点_") }, "nothing added")

        val layers = output(run(Workspace.ERASE, params)).getValue("layers").jsonArray.map { it.jsonObject }
        val points = layers.single { it.getValue("name").jsonPrimitive.content == "野外点_保护区外" }
        assertEquals("EPSG:4490", points.getValue("srs").jsonPrimitive.content)
        val outside = output(run(Workspace.FEATURES, """{"layer": "野外点_保护区外"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("D002", outside.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content, "with its value, under its own name")

        assertIs<Outcome.Done>(run(Workspace.ERASE, """{"layer": "断层", "area": "保护区"}"""))
        val line = output(run(Workspace.FEATURES, """{"layer": "断层_erased"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("F1", line.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        val geometry = line.getValue("geometry").jsonObject
        assertEquals("MultiLineString", geometry.getValue("type").jsonPrimitive.content, "both ends, the middle taken away: $geometry")
        val xs = geometry.getValue("coordinates").jsonArray.map { part -> part.jsonArray.map { it.jsonArray[0].jsonPrimitive.double } }
            .sortedBy { it.min() }
        assertEquals(listOf(114.295, 114.3), xs[0].sorted().map { Math.round(it * 1e6) / 1e6 }, "the west end: $xs")
        assertEquals(listOf(114.31, 114.315), xs[1].sorted().map { Math.round(it * 1e6) / 1e6 }, "the east end: $xs")
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun aLayerIntersectedWithAreasIsCutByEachAreaAndTakesItsValues() {
        run(Workspace.CREATE, """{"name": "相交", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "分区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "外点", "language": "zh"}""")
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.INTERSECT, """{"layer": "断层", "area": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_AREA, (run(Workspace.INTERSECT, """{"layer": "野外点", "area": "空区"}""") as Outcome.Failed).code)
        for (l in listOf("野外点", "断层", "分区", "外点")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "分区", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "分区", "geometry": {"type": "Polygon", "coordinates": [[[114.31, 30.6], [114.32, 30.6], [114.32, 30.61], [114.31, 30.61], [114.31, 30.6]]]}, "properties": {"名称": "乙"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.33, 30.62]}, "properties": {"点名": "D002"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.295, 30.605], [114.325, 30.605]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "外点", "geometry": {"type": "Point", "coordinates": [114.33, 30.62]}, "properties": {"点名": "D009"}}""")
        val params = """{"layer": "野外点", "area": "分区", "name": "野外点_分区"}"""
        assertEquals("unsaved", (run(Workspace.INTERSECT, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_INSIDE, (run(Workspace.INTERSECT, """{"layer": "外点", "area": "分区"}""") as Outcome.Failed).code)
        assertTrue(output(run(Workspace.CURRENT)).getValue("layers").jsonArray.none { it.jsonObject.getValue("name").jsonPrimitive.content.startsWith("外点_") }, "nothing added")

        val layers = output(run(Workspace.INTERSECT, params)).getValue("layers").jsonArray.map { it.jsonObject }
        assertEquals("EPSG:4490", layers.single { it.getValue("name").jsonPrimitive.content == "野外点_分区" }.getValue("srs").jsonPrimitive.content)
        val point = output(run(Workspace.FEATURES, """{"layer": "野外点_分区"}""")).getValue("features").jsonArray.single().jsonObject
        val values = point.getValue("properties").jsonObject
        assertEquals("D001", values.getValue("点名").jsonPrimitive.content, "its own value, under its own name: $values")
        assertEquals("甲", values.getValue("分区_名称").jsonPrimitive.content, "the area's value, under the area layer's name: $values")

        assertIs<Outcome.Done>(run(Workspace.INTERSECT, """{"layer": "断层", "area": "分区"}"""))
        val pieces = output(run(Workspace.FEATURES, """{"layer": "断层_intersected"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(2, pieces.size, "one piece in each area: $pieces")
        val ends = pieces.associate { piece ->
            val v = piece.getValue("properties").jsonObject
            assertEquals("F1", v.getValue("名称").jsonPrimitive.content)
            val g = piece.getValue("geometry").jsonObject
            val coordinates = g.getValue("coordinates").jsonArray
            val xs = (if (g.getValue("type").jsonPrimitive.content.startsWith("Multi")) coordinates.flatMap { it.jsonArray } else coordinates)
                .map { Math.round(it.jsonArray[0].jsonPrimitive.double * 1e6) / 1e6 }
            v.getValue("分区_名称").jsonPrimitive.content to listOf(xs.min(), xs.max())
        }
        assertEquals(mapOf("甲" to listOf(114.3, 114.31), "乙" to listOf(114.31, 114.32)), ends, "cut at the edges, the ends outside left out")
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun aLayerIdentifiedByAreasKeepsEveryPieceAndMarksThoseWithin() {
        run(Workspace.CREATE, """{"name": "标识", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "分区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        for (l in listOf("野外点", "断层", "分区")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "分区", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.33, 30.62]}, "properties": {"点名": "D002"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.295, 30.605], [114.305, 30.605]]}, "properties": {"名称": "F1"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.IDENTITY, """{"layer": "断层", "area": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_BUFFER, (run(Workspace.IDENTITY, """{"layer": "空点", "area": "分区"}""") as Outcome.Failed).code, "an empty layer")

        assertIs<Outcome.Done>(run(Workspace.IDENTITY, """{"layer": "野外点", "area": "分区"}"""))
        val points = output(run(Workspace.FEATURES, """{"layer": "野外点_identity"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associate { it.getValue("点名").jsonPrimitive.content to (it["分区_名称"] as? JsonPrimitive)?.contentOrNull }
        assertEquals(mapOf("D001" to "甲", "D002" to null), points, "the point outside stays, without the area's value")

        assertIs<Outcome.Done>(run(Workspace.IDENTITY, """{"layer": "断层", "area": "分区"}"""))
        val pieces = output(run(Workspace.FEATURES, """{"layer": "断层_identity"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val ends = pieces.associate { piece ->
            val v = piece.getValue("properties").jsonObject
            assertEquals("F1", v.getValue("名称").jsonPrimitive.content)
            val g = piece.getValue("geometry").jsonObject
            val coordinates = g.getValue("coordinates").jsonArray
            val xs = (if (g.getValue("type").jsonPrimitive.content.startsWith("Multi")) coordinates.flatMap { it.jsonArray } else coordinates)
                .map { Math.round(it.jsonArray[0].jsonPrimitive.double * 1e6) / 1e6 }
            (v["分区_名称"] as? JsonPrimitive)?.contentOrNull to listOf(xs.min(), xs.max())
        }
        assertEquals(mapOf("甲" to listOf(114.3, 114.305), null to listOf(114.295, 114.3)), ends, "cut at the edge, both pieces kept: $pieces")
    }

    @Test
    fun twoLayersOfAreasLaidOverEachOtherAreCutWhereTheyMeetKeepingTheValuesOfBoth() {
        run(Workspace.CREATE, """{"name": "联合", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地层", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "蚀变带", "language": "zh", "template": "field-polygon"}""")
        for (l in listOf("野外点", "地层", "蚀变带")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "蚀变带", "geometry": {"type": "Polygon", "coordinates": [[[114.305, 30.6], [114.315, 30.6], [114.315, 30.61], [114.305, 30.61], [114.305, 30.6]]]}, "properties": {"名称": "A"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.UNION, """{"layer": "野外点", "area": "蚀变带"}""") as Outcome.Failed).code, "points")
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.UNION, """{"layer": "地层", "area": "野外点"}""") as Outcome.Failed).code)

        assertIs<Outcome.Done>(run(Workspace.UNION, """{"layer": "地层", "area": "蚀变带"}"""))
        val pieces = output(run(Workspace.FEATURES, """{"layer": "地层_union"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val spans = pieces.associate { piece ->
            val v = piece.getValue("properties").jsonObject
            val g = piece.getValue("geometry").jsonObject
            val coordinates = g.getValue("coordinates").jsonArray
            val xs = (if (g.getValue("type").jsonPrimitive.content.startsWith("Multi")) coordinates.flatMap { it.jsonArray } else coordinates)
                .flatMap { it.jsonArray }.map { Math.round(it.jsonArray[0].jsonPrimitive.double * 1e6) / 1e6 }
            listOf((v["名称"] as? JsonPrimitive)?.contentOrNull, (v["蚀变带_名称"] as? JsonPrimitive)?.contentOrNull) to listOf(xs.min(), xs.max())
        }
        assertEquals(
            mapOf(
                listOf("甲", null) to listOf(114.3, 114.305),
                listOf("甲", "A") to listOf(114.305, 114.31),
                listOf(null, "A") to listOf(114.31, 114.315),
            ),
            spans, "one piece in the first only, one in both and one in the second only: $pieces",
        )
        assertEquals(1, output(run(Workspace.FEATURES, """{"layer": "地层"}""")).getValue("features").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun whatLiesInOnlyOneOfTwoLayersOfAreasIsKeptWithTheValuesOfThatLayer() {
        run(Workspace.CREATE, """{"name": "对称差", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地层", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "蚀变带", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "去年", "language": "zh", "template": "field-polygon"}""")
        for (l in listOf("野外点", "地层", "蚀变带", "去年")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "去年", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "乙"}}""")
        run(Editing.ADD, """{"layer": "蚀变带", "geometry": {"type": "Polygon", "coordinates": [[[114.305, 30.6], [114.315, 30.6], [114.315, 30.61], [114.305, 30.61], [114.305, 30.6]]]}, "properties": {"名称": "A"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(
            Workspace.NOTHING_OUTSIDE, (run(Workspace.SYM_DIFFERENCE, """{"layer": "地层", "area": "去年"}""") as Outcome.Failed).code,
            "the same ground leaves nothing",
        )
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.SYM_DIFFERENCE, """{"layer": "野外点", "area": "蚀变带"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.SYM_DIFFERENCE, """{"layer": "地层", "area": "野外点"}""") as Outcome.Failed).code)

        assertIs<Outcome.Done>(run(Workspace.SYM_DIFFERENCE, """{"layer": "地层", "area": "蚀变带"}"""))
        val pieces = output(run(Workspace.FEATURES, """{"layer": "地层_sym_difference"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val spans = pieces.associate { piece ->
            val v = piece.getValue("properties").jsonObject
            val g = piece.getValue("geometry").jsonObject
            val coordinates = g.getValue("coordinates").jsonArray
            val xs = (if (g.getValue("type").jsonPrimitive.content.startsWith("Multi")) coordinates.flatMap { it.jsonArray } else coordinates)
                .flatMap { it.jsonArray }.map { Math.round(it.jsonArray[0].jsonPrimitive.double * 1e6) / 1e6 }
            listOf((v["名称"] as? JsonPrimitive)?.contentOrNull, (v["蚀变带_名称"] as? JsonPrimitive)?.contentOrNull) to listOf(xs.min(), xs.max())
        }
        assertEquals(
            mapOf(listOf("甲", null) to listOf(114.3, 114.305), listOf(null, "A") to listOf(114.31, 114.315)),
            spans, "the overlap left out, each side with its own values: $pieces",
        )
    }

    @Test
    fun aLayerWrittenWithItsCoordinatesTheWrongWayRoundIsSwappedIntoANewLayer() {
        run(Workspace.CREATE, """{"name": "互换", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        for (l in listOf("野外点", "断层")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [3380000, 500100]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[3380000, 500100], [3380200, 500300]]}, "properties": {"名称": "F1"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SWAP_XY, """{"layer": "空点"}""") as Outcome.Failed).code, "an empty layer")

        val made = output(run(Workspace.SWAP_XY, """{"layer": "野外点"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "野外点_swapped" }
        assertEquals("EPSG:4547", made.getValue("srs").jsonPrimitive.content, "the layer's CRS kept")
        val point = output(run(Workspace.FEATURES, """{"layer": "野外点_swapped"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(listOf(500100.0, 3380000.0), point.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double })
        assertEquals("D001", point.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content, "its value kept")

        assertIs<Outcome.Done>(run(Workspace.SWAP_XY, """{"layer": "断层", "name": "断层_对调"}"""))
        val line = output(run(Workspace.FEATURES, """{"layer": "断层_对调"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(
            listOf(listOf(500100.0, 3380000.0), listOf(500300.0, 3380200.0)),
            line.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { v -> v.jsonArray.map { it.jsonPrimitive.double } },
            "every vertex swapped",
        )
        assertEquals(listOf(3380000.0, 500100.0), output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.single()
            .jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }, "the layer stays as it is")
    }

    @Test
    fun whatCanBeMeasuredOfEachFeatureIsAddedInFieldsOfANewLayer() {
        run(Workspace.CREATE, """{"name": "几何属性", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "投影点", "language": "zh", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "经度", "type": "string"}""")
        for (l in listOf("野外点", "投影点", "断层", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "经度": "东经114度"}}""")
        run(Editing.ADD, """{"layer": "投影点", "geometry": {"type": "Point", "coordinates": [500000, 3388000]}, "properties": {"点名": "P001"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6]]}, "properties": {"名称": "F1"}}""")
        val outer = "[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]"
        val hole = "[[114.302, 30.602], [114.302, 30.604], [114.304, 30.604], [114.304, 30.602], [114.302, 30.602]]"
        for ((n, rings) in listOf("整块" to "[$outer]", "带孔" to "[$outer, $hole]", "孔" to "[$hole]")) {
            run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": $rings}, "properties": {"名称": "$n"}}""")
        }
        assertEquals("unsaved", (run(Workspace.MEASURE, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.MEASURE, """{"layer": "空点"}""") as Outcome.Failed).code, "an empty layer")
        fun properties(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
        fun JsonObject.number(field: String) = getValue(field).jsonPrimitive.double

        assertIs<Outcome.Done>(run(Workspace.MEASURE, """{"layer": "野外点", "language": "zh"}"""))
        val point = properties("野外点_measured").single()
        assertEquals("东经114度", point.getValue("经度").jsonPrimitive.content, "a field of the layer keeps its name and value")
        assertEquals(114.3, point.number("经度2"), 1e-9, "a new field is numbered when its name is taken")
        assertEquals(30.6, point.number("纬度"), 1e-9)

        val projected = output(run(Workspace.MEASURE, """{"layer": "投影点", "language": "zh"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "投影点_measured" }
        assertEquals("EPSG:4547", projected.getValue("srs").jsonPrimitive.content, "the layer's CRS kept")
        assertEquals(114.0, properties("投影点_measured").single().number("经度"), 1e-7, "in longitude and latitude, from the projection's central meridian")

        assertIs<Outcome.Done>(run(Workspace.MEASURE, """{"layer": "断层", "name": "断层_长度", "language": "en"}"""))
        val length = properties("断层_长度").single().number("length_m")
        assertTrue(length in 950.0..970.0, "0.01° of longitude at 30.6° north is about 959 m, not $length")

        assertIs<Outcome.Done>(run(Workspace.MEASURE, """{"layer": "地块", "language": "zh"}"""))
        val areas = properties("地块_measured").associateBy { it.getValue("名称").jsonPrimitive.content }
        val whole = areas.getValue("整块").number("面积_平方米")
        assertTrue(whole in 1.0e6..1.12e6, "about 959 m by 1109 m, not $whole")
        assertEquals(whole - areas.getValue("孔").number("面积_平方米"), areas.getValue("带孔").number("面积_平方米"), 1.0, "a hole taken away")
        val edges = areas.getValue("整块").number("周长_米")
        assertTrue(edges in 4100.0..4180.0, "about 2 × (959 + 1109) m, not $edges")
        assertEquals(edges + areas.getValue("孔").number("周长_米"), areas.getValue("带孔").number("周长_米"), 0.1, "the hole's edge counts")
        assertEquals(3, properties("地块").size, "the layer stays as it is")
        assertNull(properties("地块").first()["面积_平方米"], "with no new field")
    }

    @Test
    fun aPointIsMadeAtTheCentreOfEachLineAndArea() {
        run(Workspace.CREATE, """{"name": "中心点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        for (l in listOf("断层", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6], [114.31, 30.62]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "方块"}}""")
        val outer = "[[114.3, 30.6], [114.32, 30.6], [114.32, 30.61], [114.3, 30.61], [114.3, 30.6]]"
        val hole = "[[114.302, 30.602], [114.302, 30.608], [114.308, 30.608], [114.308, 30.602], [114.302, 30.602]]"
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [$outer, $hole]}, "properties": {"名称": "带孔"}}""")
        assertEquals("unsaved", (run(Workspace.CENTROIDS, """{"layer": "地块"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.CENTROIDS, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.CENTROIDS, """{"layer": "空线"}""") as Outcome.Failed).code)
        fun centres(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map { it.jsonObject }
            .associate { f ->
                f.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content to
                    f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
            }

        val made = output(run(Workspace.CENTROIDS, """{"layer": "地块"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "地块_centroids" }
        assertTrue("POINT" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of points")
        val areas = centres("地块_centroids")
        assertEquals(114.305, areas.getValue("方块")[0], 1e-9)
        assertEquals(30.605, areas.getValue("方块")[1], 1e-9)
        // 2 × 1 less a hole of 0.6 × 0.6 centred at 0.5 (in hundredths of a degree): (2 × 1 − 0.36 × 0.5) / 1.64.
        assertEquals(114.3 + 0.01 * (2.0 - 0.36 * 0.5) / 1.64, areas.getValue("带孔")[0], 1e-9, "pulled away from the hole")
        assertEquals(30.605, areas.getValue("带孔")[1], 1e-9)

        assertIs<Outcome.Done>(run(Workspace.CENTROIDS, """{"layer": "断层", "name": "断层_中点"}"""))
        val line = centres("断层_中点").getValue("F1")
        assertEquals((0.01 * 114.305 + 0.02 * 114.31) / 0.03, line[0], 1e-9, "the middle of its length")
        assertEquals((0.01 * 30.6 + 0.02 * 30.61) / 0.03, line[1], 1e-9)
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "地块"}""")).getValue("features").jsonArray.size, "the layer stays as it is")

        assertIs<Outcome.Done>(run(Workspace.CENTROIDS, """{"layer": "断层", "name": "断层_线上", "inside": true}"""))
        val onLine = centres("断层_线上").getValue("F1")
        assertEquals(114.31, onLine[0], 1e-9, "moved onto the line")
        assertEquals((0.01 * 30.6 + 0.02 * 30.61) / 0.03, onLine[1], 1e-9)
        assertIs<Outcome.Done>(run(Workspace.CENTROIDS, """{"layer": "地块", "name": "地块_面内", "inside": true}"""))
        assertEquals(114.305, centres("地块_面内").getValue("方块")[0], 1e-9, "a centre within stays")
        assertEquals(30.605, centres("地块_面内").getValue("方块")[1], 1e-9)
        val holed = centres("地块_面内").getValue("带孔")
        assertTrue(inArea(holed.toDoubleArray(), Json.parseToJsonElement("""{"type": "Polygon", "coordinates": [$outer, $hole]}""").jsonObject), "out of the hole")
    }

    @Test
    fun aPlaceOnAShapeIsNearItsCentreAndOnIt() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        // A C open to the right: its centre (1 5/14, 1.5) lies in the opening, so the middle of the stretch across at 1.5 instead.
        val c = g("""{"type": "Polygon", "coordinates": [[[0, 0], [3, 0], [3, 1], [1, 1], [1, 2], [3, 2], [3, 3], [0, 3], [0, 0]]]}""")
        assertFalse(inArea(centreOf(c)!!, c), "the centre is outside")
        assertEquals(listOf(0.5, 1.5), placeOn(c)?.toList())
        val square = g("""{"type": "Polygon", "coordinates": [[[0, 0], [2, 0], [2, 2], [0, 2], [0, 0]]]}""")
        assertEquals(listOf(1.0, 1.0), placeOn(square)?.toList(), "a centre within stays")
        // Two squares side by side at different heights: the centre (2, 1) is between them, and only the right one is crossed there.
        val two = g("""{"type": "MultiPolygon", "coordinates": [[[[0, 0], [1, 0], [1, 1], [0, 1], [0, 0]]], [[[3, 1], [4, 1], [4, 2], [3, 2], [3, 1]]]]}""")
        assertEquals(listOf(3.5, 1.0), placeOn(two)?.toList())
        // Its centre (8 / 3, 1 / 3) is nearest the long first segment.
        val onLine = placeOn(g("""{"type": "LineString", "coordinates": [[0, 0], [4, 0], [4, 2]]}"""))!!
        assertEquals(8.0 / 3, onLine[0], 1e-9, "onto the line")
        assertEquals(0.0, onLine[1], 1e-9)
        assertNull(placeOn(g("""{"type": "LineString", "coordinates": []}""")))
    }

    @Test
    fun theEdgesOfEachAreaAreTurnedIntoALine() {
        run(Workspace.CREATE, """{"name": "面转线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地层", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空面", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "地层"}""")
        val outer = "[[114.3, 30.6], [114.32, 30.6], [114.32, 30.61], [114.3, 30.61], [114.3, 30.6]]"
        val hole = "[[114.302, 30.602], [114.302, 30.608], [114.308, 30.608], [114.308, 30.602], [114.302, 30.602]]"
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [$outer, $hole]}, "properties": {"名称": "T1j"}}""")
        assertEquals("unsaved", (run(Workspace.BOUNDARIES, """{"layer": "地层"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.BOUNDARIES, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.BOUNDARIES, """{"layer": "空面"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.BOUNDARIES, """{"layer": "地层"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "地层_boundaries" }
        assertTrue("LINESTRING" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of lines")
        val line = output(run(Workspace.FEATURES, """{"layer": "地层_boundaries"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("T1j", line.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "its values kept")
        val geometry = line.getValue("geometry").jsonObject
        assertEquals("MultiLineString", geometry.getValue("type").jsonPrimitive.content)
        val parts = geometry.getValue("coordinates").jsonArray.map { part -> part.jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }.toSet() }
        fun ring(text: String) = Json.parseToJsonElement(text).jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }.toSet()
        assertEquals(listOf(ring(outer), ring(hole)), parts, "the outer edge and the hole's, each a part")
        assertEquals(1, output(run(Workspace.FEATURES, """{"layer": "地层"}""")).getValue("features").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun pointsAreJoinedInOrderIntoALineForEachValueOfAField() {
        run(Workspace.CREATE, """{"name": "连线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "路线", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "序号", "type": "integer"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val points = listOf(
            Triple("P3", "A", 3) to "[114.32, 30.6]",
            Triple("P1", "A", 1) to "[114.3, 30.6]",
            Triple("Q1", "B", 10) to "[114.4, 30.7]",
            Triple("P2", " A ", 2) to "[114.31, 30.6]",
            Triple("Q2", "B", 9) to "[114.41, 30.7]",
            Triple("R1", "C", 1) to "[114.5, 30.8]",
            Triple("S1", null, 5) to "[114.6, 30.9]",
        )
        for ((p, at) in points) {
            val route = p.second?.let { "\"$it\"" } ?: "null"
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": $at}, "properties": {"点名": "${p.first}", "路线": $route, "序号": ${p.third}}}""")
        }
        assertEquals("unsaved", (run(Workspace.POINT_LINES, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.POINT_LINES, """{"layer": "断层"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.POINT_LINES, """{"layer": "空点"}""") as Outcome.Failed).code)
        fun lines(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map { it.jsonObject }
        fun JsonObject.positions() = getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }

        val made = output(run(Workspace.POINT_LINES, """{"layer": "野外点", "order": "序号", "by": "路线", "name": "路线", "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "路线" }
        assertTrue("LINESTRING" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of lines")
        val routes = lines("路线").associateBy { it.getValue("properties").jsonObject.getValue("路线").jsonPrimitive.content.trim() }
        assertEquals(setOf("A", "B"), routes.keys, "C and the point with no route have one point each: no line")
        assertEquals(listOf(listOf(114.3, 30.6), listOf(114.31, 30.6), listOf(114.32, 30.6)), routes.getValue("A").positions(), "a value with spaces around it is the same")
        assertEquals(listOf(listOf(114.41, 30.7), listOf(114.4, 30.7)), routes.getValue("B").positions(), "9 before 10: in the order of numbers")
        assertEquals(3, routes.getValue("A").getValue("properties").jsonObject.getValue("点数").jsonPrimitive.int)

        assertIs<Outcome.Done>(run(Workspace.POINT_LINES, """{"layer": "野外点", "language": "en"}"""))
        val all = lines("野外点_line").single()
        assertEquals(7, all.getValue("properties").jsonObject.getValue("points").jsonPrimitive.int)
        assertEquals(listOf(114.32, 30.6), all.positions().first(), "in the order they were added")
        assertEquals(7, lines("野外点").size, "the layer stays as it is")
    }

    @Test
    fun pointsAreMadeEverySoFarAlongALineFromItsStart() {
        val line = listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(10.0, 0.0), doubleArrayOf(10.0, 5.0))
        assertEquals(
            listOf(listOf(0.0, 0.0, 0.0), listOf(4.0, 0.0, 4.0), listOf(8.0, 0.0, 8.0), listOf(10.0, 2.0, 12.0)),
            pointsAlong(line, 4.0).map { it.toList() },
            "round the corner, and not the end",
        )
        assertEquals(listOf(10.0, 5.0, 15.0), pointsAlong(line, 5.0).last().toList(), "the end when it falls on a step")
        assertEquals(1, pointsAlong(line, 100.0).size, "only the start")
        assertEquals(15.0, planeLength(line))
        assertEquals(
            2,
            linesOf(Json.parseToJsonElement("""{"type": "Polygon", "coordinates": [[[0, 0], [4, 0], [4, 4], [0, 0]], [[1, 1], [2, 1], [2, 2], [1, 1]]]}""").jsonObject).size,
            "each ring",
        )
    }

    @Test
    fun theEndOfEachLineCanGetAPointAlongItToo() {
        run(Workspace.CREATE, """{"name": "带终点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        // About 958 metres east along the parallel.
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6]]}, "properties": {"名称": "L1"}}""")
        run(Editing.SAVE_ALL)
        run(Workspace.ALONG, """{"layer": "路线", "metres": 300, "end": true, "name": "带终点", "language": "zh"}""")
        val points = output(run(Workspace.FEATURES, """{"layer": "带终点"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val distances = points.map { it.getValue("properties").jsonObject.getValue("距离_米").jsonPrimitive.double }
        assertEquals(listOf(0.0, 300.0, 600.0, 900.0), distances.take(4))
        assertEquals(5, distances.size, "and the end")
        assertTrue(distances.last() in 950.0..965.0, "the end, about 958 m on: ${distances.last()}")
        val end = points.last().getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        assertTrue(abs(end[0] - 114.31) < 1e-7 && abs(end[1] - 30.6) < 1e-7, "at the end of the line: $end")
    }

    @Test
    fun pointsAreLaidEverySoManyMetresAlongTheLinesOfALayer() {
        run(Workspace.CREATE, """{"name": "沿线等距点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "长线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        for (l in listOf("路线", "长线")) run(Editing.START, """{"layer": "$l"}""")
        // About 958 metres east along the parallel.
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6]]}, "properties": {"名称": "L1"}}""")
        run(Editing.ADD, """{"layer": "长线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.5, 30.6]]}, "properties": {"名称": "L2"}}""")
        assertEquals("unsaved", (run(Workspace.ALONG, """{"layer": "路线", "metres": 300}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.ALONG, """{"layer": "野外点", "metres": 300}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ALONG, """{"layer": "空线", "metres": 300}""") as Outcome.Failed).code)
        assertEquals(Workspace.TOO_MANY_POINTS, (run(Workspace.ALONG, """{"layer": "长线", "metres": 1}""") as Outcome.Failed).code)

        val made = output(run(Workspace.ALONG, """{"layer": "路线", "metres": 300, "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "路线_along" }
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val points = output(run(Workspace.FEATURES, """{"layer": "路线_along"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf(0.0, 300.0, 600.0, 900.0), points.map { it.getValue("properties").jsonObject.getValue("距离_米").jsonPrimitive.double })
        assertEquals(listOf("L1"), points.map { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }.distinct(), "its values kept")
        val places = points.map { f -> f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double } }
        assertTrue(abs(places[0][0] - 114.3) < 1e-7 && abs(places[0][1] - 30.6) < 1e-7, "the first at the start: ${places[0]}")
        assertTrue(places.all { abs(it[1] - 30.6) < 1e-4 }, "on the line: $places")
        assertTrue(places.zipWithNext().all { (a, b) -> b[0] > a[0] }, "eastwards in order: $places")
        assertTrue(places.last()[0] < 114.31, "not past the end")
    }

    @Test
    fun aLineRunsTheOtherWayAndAMultiLinesPartsLastFirst() {
        fun g(s: String) = Json.parseToJsonElement(s).jsonObject
        assertEquals(g("""{"type": "LineString", "coordinates": [[2, 0], [1, 0], [0, 0]]}"""), reversedLines(g("""{"type": "LineString", "coordinates": [[0, 0], [1, 0], [2, 0]]}""")))
        assertEquals(
            g("""{"type": "MultiLineString", "coordinates": [[[5, 1], [4, 1]], [[1, 0], [0, 0]]]}"""),
            reversedLines(g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 0]], [[4, 1], [5, 1]]]}""")),
        )
        val point = g("""{"type": "Point", "coordinates": [1, 2]}""")
        assertEquals(point, reversedLines(point))
        assertNull(reversedLines(null))
    }

    @Test
    fun theLinesOfALayerAreCopiedRunningTheOtherWay() {
        run(Workspace.CREATE, """{"name": "反转线方向", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "剖面线"}""")
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6], [114.31, 30.61]]}, "properties": {"名称": "P1"}}""")
        assertEquals("unsaved", (run(Workspace.REVERSE, """{"layer": "剖面线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.REVERSE, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.REVERSE, """{"layer": "空线"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.REVERSE, """{"layer": "剖面线"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "剖面线_reversed" }
        assertTrue("LINE" in made.getValue("geometry").jsonPrimitive.content.uppercase())
        val lines = output(run(Workspace.FEATURES, """{"layer": "剖面线_reversed"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals("P1", lines.single().getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "its values kept")
        val geometry = lines.single().getValue("geometry").jsonObject
        val positions = (if (geometry.getValue("type").jsonPrimitive.content == "MultiLineString") geometry.getValue("coordinates").jsonArray.single() else geometry.getValue("coordinates"))
            .jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double }.take(2) }
        assertEquals(listOf(listOf(114.31, 30.61), listOf(114.31, 30.6), listOf(114.3, 30.6)), positions)
        val before = output(run(Workspace.FEATURES, """{"layer": "剖面线"}""")).getValue("features").jsonArray.single().jsonObject.getValue("geometry").jsonObject
        assertEquals(114.3, (if (before.getValue("type").jsonPrimitive.content == "MultiLineString") before.getValue("coordinates").jsonArray.single() else before.getValue("coordinates")).jsonArray.first().jsonArray.first().jsonPrimitive.double, "the layer stays as it is")
    }

    @Test
    fun theBoxAroundAFeatureIsAnAreaUnlessItHasNoWidthOrHeight() {
        fun g(s: String) = Json.parseToJsonElement(s).jsonObject
        val box = envelopeOf(g("""{"type": "LineString", "coordinates": [[0, 0], [3, 1], [1, 4]]}"""))!!
        assertEquals(
            listOf(listOf(0.0, 0.0), listOf(3.0, 0.0), listOf(3.0, 4.0), listOf(0.0, 4.0), listOf(0.0, 0.0)),
            box.getValue("coordinates").jsonArray.single().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } },
        )
        assertEquals("Polygon", box.getValue("type").jsonPrimitive.content)
        assertNull(envelopeOf(g("""{"type": "LineString", "coordinates": [[0, 0], [3, 0]]}""")), "straight along x")
        assertNull(envelopeOf(g("""{"type": "Point", "coordinates": [1, 2]}""")))
        assertNull(envelopeOf(null))
    }

    @Test
    fun theBoxAroundEachLineAndAreaIsMadeAnArea() {
        run(Workspace.CREATE, """{"name": "外接矩形", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.61], [114.31, 30.63]]}, "properties": {"名称": "L1"}}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.7], [114.32, 30.7]]}, "properties": {"名称": "L2"}}""")
        assertEquals("unsaved", (run(Workspace.ENVELOPE, """{"layer": "路线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.ENVELOPE, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ENVELOPE, """{"layer": "空线"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.ENVELOPE, """{"layer": "路线"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the line straight east")
        val made = about.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "路线_box" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase())
        val boxes = output(run(Workspace.FEATURES, """{"layer": "路线_box"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals("L1", boxes.single().getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "its values kept")
        val geometry = boxes.single().getValue("geometry").jsonObject
        val ring = (if (geometry.getValue("type").jsonPrimitive.content == "MultiPolygon") geometry.getValue("coordinates").jsonArray.single() else geometry.getValue("coordinates"))
            .jsonArray.first().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double }.take(2) }
        assertEquals(114.3, ring.minOf { it[0] }, 1e-9)
        assertEquals(114.32, ring.maxOf { it[0] }, 1e-9)
        assertEquals(30.6, ring.minOf { it[1] }, 1e-9)
        assertEquals(30.63, ring.maxOf { it[1] }, 1e-9)
    }

    @Test
    fun oneBoxCanBeMadeAroundTheWholeLayer() {
        run(Workspace.CREATE, """{"name": "整体外接矩形", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.61], [114.31, 30.63]]}, "properties": {"名称": "L1"}}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.29, 30.7], [114.32, 30.7]]}, "properties": {"名称": "L2"}}""")
        run(Editing.SAVE_ALL)

        val about = output(run(Workspace.ENVELOPE, """{"layer": "路线", "whole": true}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int, "the line straight east counts too")
        val boxes = output(run(Workspace.FEATURES, """{"layer": "路线_box"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val geometry = boxes.single().getValue("geometry").jsonObject
        val ring = (if (geometry.getValue("type").jsonPrimitive.content == "MultiPolygon") geometry.getValue("coordinates").jsonArray.single() else geometry.getValue("coordinates"))
            .jsonArray.first().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double }.take(2) }
        assertEquals(114.29, ring.minOf { it[0] }, 1e-9)
        assertEquals(114.32, ring.maxOf { it[0] }, 1e-9)
        assertEquals(30.6, ring.minOf { it[1] }, 1e-9)
        assertEquals(30.7, ring.maxOf { it[1] }, 1e-9)
    }

    @Test
    fun eachSiteGetsThePartOfTheBoxNearerToItThanToAnyOther() {
        fun area(c: List<DoubleArray>) = c.indices.sumOf { i -> val a = c[i]; val b = c[(i + 1) % c.size]; a[0] * b[1] - b[0] * a[1] } / 2
        val two = voronoiCells(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(10.0, 0.0)), -5.0, -5.0, 15.0, 5.0)
        assertEquals(5.0, two[0].maxOf { it[0] }, 1e-9)
        assertEquals(-5.0, two[0].minOf { it[0] }, 1e-9)
        assertEquals(5.0, two[1].minOf { it[0] }, 1e-9)
        assertEquals(100.0, area(two[0]), 1e-9, "anticlockwise, half the box")
        assertEquals(100.0, area(two[1]), 1e-9)
        val three = voronoiCells(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(10.0, 0.0), doubleArrayOf(5.0, 10.0)), -10.0, -10.0, 20.0, 20.0)
        assertEquals(900.0, three.sumOf { area(it) }, 1e-6, "the cells fill the box")
        assertTrue(inArea(doubleArrayOf(5.0, 9.0), Json.parseToJsonElement(
            """{"type": "Polygon", "coordinates": [${three[2].plus(three[2].first()).joinToString(",", "[", "]") { "[${it[0]}, ${it[1]}]" }}]}""",
        ).jsonObject))
    }

    @Test
    fun aCopyOfALayerIsShiftedOnTheGround() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals("[11.0,22.0,5]", shiftedGeometry(g("""{"type": "Point", "coordinates": [1, 2, 5]}"""), 10.0, 20.0).getValue("coordinates").toString())
        assertEquals(
            "[[[0.5,1.0],[1.5,1.0]]]",
            shiftedGeometry(g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 0]]]}"""), 0.5, 1.0).getValue("coordinates").toString(),
        )
        assertEquals(
            "[-1.0,0.0]",
            shiftedGeometry(g("""{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [0, 1]}]}"""), -1.0, -1.0)
                .getValue("geometries").jsonArray.single().jsonObject.getValue("coordinates").toString(),
        )

        run(Workspace.CREATE, """{"name": "平移", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.301, 30.6]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.SHIFT, """{"layer": "路线", "east": 100, "north": 50}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_SHIFT, (run(Workspace.SHIFT, """{"layer": "路线", "east": 0, "north": 0}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SHIFT, """{"layer": "空线", "east": 1, "north": 0}""") as Outcome.Failed).code)
        assertIs<Outcome.Failed>(run(Workspace.SHIFT, """{"layer": "路线", "east": 200000, "north": 0}"""), "at most 100 km")

        val about = output(run(Workspace.SHIFT, """{"layer": "路线", "east": 100, "north": -50}"""))
        assertTrue(about.getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "路线_shifted" })
        fun line(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.single().jsonObject
        val moved = line("路线_shifted")
        assertEquals("L1", moved.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        val before = line("路线").getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        val after = moved.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(listOf(114.3, 30.6), before.first(), "the layer itself stays")
        for (k in 0..1) {
            val east = (after[k][0] - before[k][0]) * 111_320 * kotlin.math.cos(Math.toRadians(30.6))
            val north = (after[k][1] - before[k][1]) * 110_860
            assertTrue(kotlin.math.abs(east - 100) < 1.5 && kotlin.math.abs(north + 50) < 1.5, "100 m east and 50 m south: $east, $north")
        }
    }

    @Test
    fun eachLineIsMovedToItsSide() {
        fun line(vararg xy: Double) = xy.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        fun show(points: List<DoubleArray>) = points.map { p -> p.map { kotlin.math.round(it * 1000) / 1000 } }
        assertEquals(listOf(listOf(0.0, 1.0), listOf(9.0, 1.0), listOf(9.0, 10.0)), show(offsetLine(line(0.0, 0.0, 10.0, 0.0, 10.0, 10.0), 1.0)), "to the left")
        assertEquals(listOf(listOf(0.0, -1.0), listOf(11.0, -1.0), listOf(11.0, 10.0)), show(offsetLine(line(0.0, 0.0, 10.0, 0.0, 10.0, 10.0), -1.0)), "to the right")
        assertEquals(listOf(listOf(0.0, 1.0), listOf(5.0, 1.0), listOf(10.0, 1.0)), show(offsetLine(line(0.0, 0.0, 5.0, 0.0, 5.0, 0.0, 10.0, 0.0), 1.0)))
        assertEquals(
            listOf(listOf(0.0, 1.0), listOf(10.0, 1.0), listOf(10.0, -1.0), listOf(0.0, -1.0)),
            show(offsetLine(line(0.0, 0.0, 10.0, 0.0, 0.0, 0.0), 1.0)),
            "straight back is cut across",
        )
        assertEquals(4, offsetLine(line(0.0, 0.0, 10.0, 0.0, 0.0, 0.1), 1.0).size, "a sharp bend is cut across")
        assertTrue(offsetLine(line(1.0, 1.0, 1.0, 1.0), 1.0).isEmpty())

        run(Workspace.CREATE, """{"name": "平行线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.302, 30.6]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.OFFSET, """{"layer": "路线", "metres": 50}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_SHIFT, (run(Workspace.OFFSET, """{"layer": "路线", "metres": 0}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.OFFSET, """{"layer": "地块", "metres": 50}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.OFFSET, """{"layer": "空线", "metres": 50}""") as Outcome.Failed).code)

        val about = output(run(Workspace.OFFSET, """{"layer": "路线", "metres": 50}"""))
        assertTrue(about.getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "路线_offset" })
        val moved = output(run(Workspace.FEATURES, """{"layer": "路线_offset"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("L1", moved.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        val part = moved.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.single().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(2, part.size)
        for (p in part) {
            val north = (p[1] - 30.6) * 110_860
            assertTrue(kotlin.math.abs(north - 50) < 1, "a line drawn east moved to its left is 50 m north: $north")
        }
        assertEquals(114.3, part[0][0], 1e-5)
        assertEquals(114.302, part[1][0], 1e-5)
    }

    @Test
    fun theValuesOfAnotherLayerAreJoinedByAField() {
        val index = JoinIndex(listOf(JsonPrimitive("001"), JsonPrimitive(" S1 "), JsonPrimitive(1), JsonPrimitive(" "), kotlinx.serialization.json.JsonNull))
        assertEquals(0, index.first(JsonPrimitive(1)), "a number matches text that reads as it, the first of two")
        assertEquals(2, index.first(JsonPrimitive("1")), "text matches the number 1, not the text 001")
        assertEquals(2, index.first(JsonPrimitive(" 1.0 ")))
        assertEquals(1, index.first(JsonPrimitive("S1")))
        assertEquals(null, index.first(JsonPrimitive(" ")))
        assertEquals(null, index.first(kotlinx.serialization.json.JsonNull))

        run(Workspace.CREATE, """{"name": "连接", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "化验", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "编号", "type": "integer"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化验", "name": "编号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化验", "name": "品位", "type": "real"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((n, k) in listOf("S1" to "1", "S2" to "2", "S3" to "3", "S9" to "null")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "编号": $k}}""")
        }
        run(Editing.START, """{"layer": "化验"}""")
        for ((k, n, g) in listOf(Triple("1", "甲", "2.5"), Triple(" 2 ", "乙", "0.8"), Triple("1", "丙", "9.9"), Triple("x", "丁", "1"))) {
            run(Editing.ADD, """{"layer": "化验", "geometry": {"type": "Point", "coordinates": [0, 0]}, "properties": {"点名": "$n", "编号": "$k", "品位": $g}}""")
        }
        assertEquals("unsaved", (run(Workspace.JOIN_FIELDS, """{"layer": "采样点", "field": "编号", "other": "化验", "other_field": "编号"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.JOIN_FIELDS, """{"layer": "采样点", "field": "样号", "other": "化验", "other_field": "编号"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.JOIN_FIELDS, """{"layer": "采样点", "field": "编号", "other": "化验", "other_field": "样号"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.JOIN_FIELDS, """{"layer": "采样点", "field": "编号", "other": "化验", "other_field": "编号"}"""))
        assertEquals(2, about.getValue("left_out").jsonPrimitive.int, "S3 and S9 found none")
        val joined = output(run(Workspace.FEATURES, """{"layer": "采样点_joined"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("点名").jsonPrimitive.content }
        fun value(point: String, field: String) = (joined.getValue(point)[field] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
        assertEquals(listOf("甲", "2.5"), listOf(value("S1", "化验_点名"), value("S1", "化验_品位")), "the first of the two with 1")
        assertEquals(listOf("乙", "0.8"), listOf(value("S2", "化验_点名"), value("S2", "化验_品位")), "the number matched the text, trimmed")
        assertEquals(listOf(null, null), listOf(value("S3", "化验_点名"), value("S3", "化验_品位")))
        assertEquals(null, joined.getValue("S1")["化验_编号"], "the key of the other layer is not copied")
    }

    @Test
    fun onlyTheFeaturesThatMatchCanBeJoined() {
        run(Workspace.CREATE, """{"name": "只留对上的", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "化验", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "编号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化验", "name": "编号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化验", "name": "品位", "type": "real"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for (n in listOf("S1", "S2", "S3")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "编号": "$n"}}""")
        }
        run(Editing.START, """{"layer": "化验"}""")
        for ((k, g) in listOf("S2" to "0.8", "S7" to "1.5")) {
            run(Editing.ADD, """{"layer": "化验", "geometry": {"type": "Point", "coordinates": [0, 0]}, "properties": {"编号": "$k", "品位": $g}}""")
        }
        run(Editing.SAVE_ALL)

        val about = output(run(Workspace.JOIN_FIELDS, """{"layer": "采样点", "field": "编号", "other": "化验", "other_field": "编号", "name": "对上的", "matched_only": true}"""))
        assertEquals(2, about.getValue("left_out").jsonPrimitive.int, "S1 and S3 found none")
        val joined = output(run(Workspace.FEATURES, """{"layer": "对上的"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("S2"), joined.map { it.getValue("点名").jsonPrimitive.content }, "only S2 is kept")
        assertEquals(0.8, joined.single().getValue("化验_品位").jsonPrimitive.double, 1e-9)

        assertEquals(
            Workspace.NO_MATCH,
            (run(Workspace.JOIN_FIELDS, """{"layer": "采样点", "field": "点名", "other": "化验", "other_field": "品位", "matched_only": true}""") as Outcome.Failed).code,
        )
    }

    @Test
    fun theApparentDipOfPlanesInASectionIsWorkedOut() {
        fun shown(d: Double, a: Double, az: Double) = apparentDip(d, a, az)?.map { kotlin.math.round(it * 10) / 10 }
        assertEquals(listOf(30.0, 90.0), shown(90.0, 30.0, 90.0), "a section along the dip shows the true dip")
        assertEquals(listOf(30.0, 90.0), shown(90.0, 30.0, 270.0), "the other way, dipping back along it")
        assertEquals(0.0, shown(90.0, 30.0, 0.0)!![0], "a section along the strike shows it flat")
        assertEquals(listOf(22.2, 135.0), shown(90.0, 30.0, 135.0))
        assertEquals(listOf(40.9, 300.0), shown(0.0, 60.0, 120.0), "60 degrees from the dip direction, the way back")
        assertEquals(90.0, shown(200.0, 90.0, 10.0)!![0], "an upright plane stays upright")
        assertEquals(null, apparentDip(90.0, 95.0, 0.0))
        assertEquals(null, apparentDip(400.0, 30.0, 0.0))

        run(Workspace.CREATE, """{"name": "视倾角", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "产状", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾向", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾角", "type": "string"}""")
        run(Editing.START, """{"layer": "产状"}""")
        for ((n, d, a) in listOf(Triple("A", "90", "\"30\""), Triple("B", "null", "\"30\""), Triple("C", "90", "\"陡\""))) {
            run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "倾向": $d, "倾角": $a}}""")
        }
        assertEquals("unsaved", (run(Workspace.APPARENT_DIP, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "azimuth": 135}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.APPARENT_DIP, """{"layer": "产状", "dip_direction": "走向", "dip": "倾角", "azimuth": 135}""") as Outcome.Failed).code)

        val about = output(run(Workspace.APPARENT_DIP, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "azimuth": 135, "language": "zh"}"""))
        assertEquals(2, about.getValue("left_out").jsonPrimitive.int, "B has no dip direction; C's dip is not a number")
        val made = output(run(Workspace.FEATURES, """{"layer": "产状_apparent"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("点名").jsonPrimitive.content }
        fun value(point: String, field: String) = made.getValue(point)[field]?.jsonPrimitive?.contentOrNull?.toDouble()
        assertEquals(listOf(22.2, 135.0), listOf(value("A", "视倾角"), value("A", "视倾向")), "text that reads as a number counts")
        assertEquals(listOf(null, null), listOf(value("B", "视倾角"), value("C", "视倾角")))
    }

    @Test
    fun theFisherMeanOfTheAttitudesOfALayerIsWorkedOut() {
        val one = fisherMean(listOf(90.0 to 30.0, 90.0 to 50.0))!!
        assertEquals(90.0, one.dipDirection, 1e-9)
        assertEquals(40.0, one.dip, 1e-9, "the poles of 30 and 50 degrees average to 40")
        assertEquals(32.9, kotlin.math.round(one.k!! * 10) / 10)
        assertEquals(45.0, kotlin.math.round(one.alpha95!! * 10) / 10)
        val across = fisherMean(listOf(350.0 to 40.0, 10.0 to 40.0))!!
        assertEquals(0.0, across.dipDirection, 1e-6, "dip directions either side of north average to north, not 180")
        assertEquals(39.6, kotlin.math.round(across.dip * 10) / 10)
        val single = fisherMean(listOf(120.0 to 60.0))!!
        assertEquals(listOf(120.0, 60.0), listOf(single.dipDirection, single.dip).map { kotlin.math.round(it * 10) / 10 })
        assertEquals(null, single.k)
        assertEquals(null, single.alpha95)
        val same = fisherMean(listOf(45.0 to 20.0, 45.0 to 20.0))!!
        assertEquals(null, same.k, "planes all the same have no finite k")
        assertEquals(0.0, same.alpha95)
        assertEquals(null, fisherMean(emptyList()))

        run(Workspace.CREATE, """{"name": "产状统计", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "产状", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾向", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "倾角", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "地层", "type": "string"}""")
        run(Editing.START, """{"layer": "产状"}""")
        for ((x, d, a, unit) in listOf(
            listOf("114.30", "90", "\"30\"", "J1"), listOf("114.32", "90", "\"50\"", "J1"),
            listOf("114.40", "350", "\"40\"", "J2"), listOf("114.42", "10", "\"40\"", "J2"), listOf("114.44", "10", "null", "J2"),
        )) {
            run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"倾向": $d, "倾角": $a, "地层": "$unit"}}""")
        }
        assertEquals("unsaved", (run(Workspace.ATTITUDE_MEAN, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.ATTITUDE_MEAN, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "岩性"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.ATTITUDE_MEAN, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "地层", "language": "zh"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the last J2 has no dip")
        val made = output(run(Workspace.FEATURES, """{"layer": "产状_attitudes"}""")).getValue("features").jsonArray
        val rows = made.map { it.jsonObject.getValue("properties").jsonObject }.associateBy { it.getValue("地层").jsonPrimitive.content }
        fun value(unit: String, field: String) = rows.getValue(unit)[field]?.jsonPrimitive?.contentOrNull?.toDouble()
        assertEquals(listOf(2.0, 90.0, 40.0, 32.9, 45.0), listOf("产状数", "平均倾向", "平均倾角", "集中度_k", "α95").map { value("J1", it) })
        assertEquals(listOf(2.0, 0.0, 39.6, 80.0, 28.3), listOf("产状数", "平均倾向", "平均倾角", "集中度_k", "α95").map { value("J2", it) })
        val j1 = made.first { it.jsonObject.getValue("properties").jsonObject.getValue("地层").jsonPrimitive.content == "J1" }
        val x = j1.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonPrimitive.double
        assertEquals(114.31, x, 1e-4, "placed between its two points")

        run(Workspace.ATTITUDE_MEAN, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "name": "全部", "language": "zh"}""")
        val all = output(run(Workspace.FEATURES, """{"layer": "全部"}""")).getValue("features").jsonArray
        assertEquals(1, all.size)
        assertEquals(4, all[0].jsonObject.getValue("properties").jsonObject.getValue("产状数").jsonPrimitive.int)

        run(Workspace.LAYER_CREATE, """{"name": "空", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "空", "name": "倾向", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "空", "name": "倾角", "type": "real"}""")
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ATTITUDE_MEAN, """{"layer": "空", "dip_direction": "倾向", "dip": "倾角"}""") as Outcome.Failed).code)
    }

    @Test
    fun theFoldAxisOfTheAttitudesOfALayerIsWorkedOut() {
        fun shown(planes: List<Pair<Double, Double>>) = foldAxis(planes)?.map { kotlin.math.round(it * 10) / 10 }
        assertEquals(listOf(90.0, 0.0), shown(listOf(0.0 to 30.0, 180.0 to 30.0, 0.0 to 60.0, 180.0 to 60.0)), "limbs dipping north and south fold round an east-west line")
        assertEquals(listOf(90.0, 20.0), shown(listOf(90.0 to 20.0, 0.0 to 90.0, 45.0 to 27.24, 135.0 to 27.24)), "planes that all hold the line 90/20")
        assertEquals(null, foldAxis(listOf(45.0 to 20.0, 45.0 to 20.0)), "parallel planes hold no one line")
        assertEquals(null, foldAxis(listOf(45.0 to 20.0)))
        val eigen = symmetricEigen(arrayOf(doubleArrayOf(2.0, 1.0, 0.0), doubleArrayOf(1.0, 2.0, 0.0), doubleArrayOf(0.0, 0.0, 5.0)))
        assertEquals(listOf(1.0, 3.0, 5.0), eigen.map { kotlin.math.round(it.first * 1e9) / 1e9 })

        run(Workspace.CREATE, """{"name": "枢纽", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "层理", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "层理", "name": "倾向", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "层理", "name": "倾角", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "层理", "name": "褶皱", "type": "string"}""")
        run(Editing.START, """{"layer": "层理"}""")
        for ((x, d, a, fold) in listOf(
            listOf("114.30", "0", "30", "背斜"), listOf("114.31", "180", "30", "背斜"), listOf("114.32", "0", "60", "背斜"),
            listOf("114.33", "180", "60", "背斜"), listOf("114.40", "45", "20", "向斜"), listOf("114.41", "null", "20", "向斜"),
        )) {
            run(Editing.ADD, """{"layer": "层理", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"倾向": $d, "倾角": $a, "褶皱": "$fold"}}""")
        }
        assertEquals("unsaved", (run(Workspace.FOLD_AXIS, """{"layer": "层理", "dip_direction": "倾向", "dip": "倾角"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.FOLD_AXIS, """{"layer": "层理", "dip_direction": "走向", "dip": "倾角"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.FOLD_AXIS, """{"layer": "层理", "dip_direction": "倾向", "dip": "倾角", "by": "褶皱", "language": "zh"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the second 向斜 plane has no dip direction")
        val rows = output(run(Workspace.FEATURES, """{"layer": "层理_axis"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("褶皱").jsonPrimitive.content }
        fun value(fold: String, field: String) = rows.getValue(fold)[field]?.jsonPrimitive?.contentOrNull?.toDouble()
        assertEquals(listOf(4.0, 90.0, 0.0), listOf("产状数", "枢纽倾伏向", "枢纽倾伏角").map { value("背斜", it) })
        assertEquals(listOf(1.0, null, null), listOf("产状数", "枢纽倾伏向", "枢纽倾伏角").map { value("向斜", it) }, "one plane has no axis")
    }

    @Test
    fun theFeaturesOfALayerAreNumberedByAField() {
        run(Workspace.CREATE, """{"name": "编号", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "高程", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "序号", "type": "string"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((n, h) in listOf("A" to "120", "B" to "95", "C" to "null", "D" to "120", "E" to "300")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "高程": $h}}""")
        }
        assertEquals("unsaved", (run(Workspace.NUMBER, """{"layer": "采样点", "field": "高程"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.NUMBER, """{"layer": "采样点", "field": "深度"}""") as Outcome.Failed).code)

        fun numbers(layer: String, field: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associate { it.getValue("点名").jsonPrimitive.content to it.getValue(field).jsonPrimitive.int }
        run(Workspace.NUMBER, """{"layer": "采样点", "field": "高程"}""")
        assertEquals(mapOf("B" to 1, "A" to 2, "D" to 3, "E" to 4, "C" to 5), numbers("采样点_numbered", "number"), "the empty one last")
        run(Workspace.NUMBER, """{"layer": "采样点", "field": "高程", "descending": true, "start": 10, "name": "倒序", "language": "zh"}""")
        assertEquals(mapOf("E" to 10, "A" to 11, "D" to 12, "B" to 13, "C" to 14), numbers("倒序", "序号2"), "A before D, as added; the taken name numbered")
        run(Workspace.NUMBER, """{"layer": "采样点", "name": "原序"}""")
        assertEquals(mapOf("A" to 1, "B" to 2, "C" to 3, "D" to 4, "E" to 5), numbers("原序", "number"))
    }

    @Test
    fun featuresCanBeLabelledWithAPrefixAndZeros() {
        assertEquals(listOf("D098", "D099", "D100"), numberLabels("D", 98, 3))
        assertEquals(listOf("P007"), numberLabels("P", 7, 1), "three digits at least, as the app names points")
        assertEquals(listOf("D-0999", "D-1000"), numberLabels("D-", 999, 2), "as many digits as the largest number")

        run(Workspace.CREATE, """{"name": "前缀编号", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        for (n in listOf("甲", "乙", "丙")) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n"}}""")
        }
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.NUMBER, """{"layer": "野外点", "prefix": "D", "start": -1}""") as Outcome.Failed).code)
        assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.NUMBER, """{"layer": "野外点", "prefix": "${"D".repeat(21)}"}""") as Outcome.Failed).code)
        run(Workspace.NUMBER, """{"layer": "野外点", "prefix": "D", "start": 9, "language": "zh"}""")
        val labels = output(run(Workspace.FEATURES, """{"layer": "野外点_numbered"}""")).getValue("features").jsonArray.associate { f ->
            val values = f.jsonObject.getValue("properties").jsonObject
            values.getValue("点名").jsonPrimitive.content to values.getValue("编号").jsonPrimitive.content
        }
        assertEquals(mapOf("甲" to "D009", "乙" to "D010", "丙" to "D011"), labels, "text, so the zeros stay")
    }

    @Test
    fun linesAreDrawnFromPointsTowardsTheirBearing() {
        // Rounded, with -0.0 (from sin(180°) not being quite 0) as 0.0.
        fun show(points: List<DoubleArray>) = points.map { p -> p.map { kotlin.math.round(it * 1000) / 1000 + 0.0 } }
        assertEquals(listOf(listOf(0.0, 0.0), listOf(10.0, 0.0)), show(bearingLine(0.0, 0.0, 90.0, 10.0, false)))
        assertEquals(listOf(listOf(0.0, 5.0), listOf(0.0, -5.0)), show(bearingLine(0.0, 0.0, 180.0, 10.0, true)))

        run(Workspace.CREATE, """{"name": "方位线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "产状", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "产状", "name": "走向", "type": "real"}""")
        run(Editing.START, """{"layer": "产状"}""")
        run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "A", "走向": 90}}""")
        run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.31, 30.6]}, "properties": {"点名": "B", "走向": 0}}""")
        run(Editing.ADD, """{"layer": "产状", "geometry": {"type": "Point", "coordinates": [114.32, 30.6]}, "properties": {"点名": "C"}}""")
        assertEquals("unsaved", (run(Workspace.BEARING_LINES, """{"layer": "产状", "field": "走向", "metres": 100}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.BEARING_LINES, """{"layer": "产状", "field": "倾向", "metres": 100}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.BEARING_LINES, """{"layer": "路线", "field": "名称", "metres": 100}""") as Outcome.Failed).code)

        val about = output(run(Workspace.BEARING_LINES, """{"layer": "产状", "field": "走向", "metres": 100}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "C has no bearing")
        val lines = output(run(Workspace.FEATURES, """{"layer": "产状_bearings"}""")).getValue("features").jsonArray.associate { f ->
            f.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content to
                f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        }
        assertEquals(setOf("A", "B"), lines.keys)
        val perDegreeEast = 111_320 * kotlin.math.cos(Math.toRadians(30.6))
        fun east(p: List<Double>, from: Double) = (p[0] - from) * perDegreeEast
        fun north(p: List<Double>) = (p[1] - 30.6) * 110_860
        val a = lines.getValue("A")
        assertEquals(0.0, east(a[0], 114.3), 0.5, "from the point")
        assertEquals(100.0, east(a[1], 114.3), 1.0, "100 m east")
        assertEquals(0.0, north(a[1]), 0.5)
        val b = lines.getValue("B")
        assertEquals(100.0, north(b[1]), 1.0, "100 m north")
        assertEquals(0.0, east(b[1], 114.31), 0.5)

        // Centred on the point: 50 m each way.
        output(run(Workspace.BEARING_LINES, """{"layer": "产状", "field": "走向", "metres": 100, "both": true, "name": "走向线"}"""))
        val centred = output(run(Workspace.FEATURES, """{"layer": "走向线"}""")).getValue("features").jsonArray
            .first { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == "A" }
            .jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(-50.0, east(centred[0], 114.3), 1.0)
        assertEquals(50.0, east(centred[1], 114.3), 1.0)
    }

    @Test
    fun aCopyOfALayerIsScaledAboutItsMiddle() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals("[2.0,-3.0,5]", scaledGeometry(g("""{"type": "Point", "coordinates": [1, -1.5, 5]}"""), 2.0).getValue("coordinates").toString())

        run(Workspace.CREATE, """{"name": "缩放", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.302, 30.6]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.SCALE, """{"layer": "路线", "factor": 2}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_SCALE, (run(Workspace.SCALE, """{"layer": "路线", "factor": 1}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SCALE, """{"layer": "空线", "factor": 2}""") as Outcome.Failed).code)
        assertIs<Outcome.Failed>(run(Workspace.SCALE, """{"layer": "路线", "factor": 0.001}"""), "at least a hundredth")

        val about = output(run(Workspace.SCALE, """{"layer": "路线", "factor": 2}"""))
        assertTrue(about.getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "路线_scaled" })
        val scaled = output(run(Workspace.FEATURES, """{"layer": "路线_scaled"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("L1", scaled.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        val ends = scaled.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(114.299, ends[0][0], 1e-6, "twice as long about its middle")
        assertEquals(114.303, ends[1][0], 1e-6)
        assertEquals(30.6, ends[0][1], 1e-5)
    }

    @Test
    fun aCopyOfALayerIsTurnedAboutItsMiddle() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        fun xy(o: JsonObject) = o.getValue("coordinates").jsonArray.map { kotlin.math.round(it.jsonPrimitive.double * 1e6) / 1e6 }
        assertEquals(listOf(1.0, 0.0, 5.0), xy(rotatedGeometry(g("""{"type": "Point", "coordinates": [0, 1, 5]}"""), 90.0)), "north turned clockwise is east")
        assertEquals(listOf(-1.0, 0.0), xy(rotatedGeometry(g("""{"type": "Point", "coordinates": [0, 1]}"""), -90.0)))
        assertEquals(listOf(-2.0, -3.0), xy(rotatedGeometry(g("""{"type": "Point", "coordinates": [2, 3]}"""), 180.0)))

        run(Workspace.CREATE, """{"name": "旋转", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.302, 30.6]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.ROTATE, """{"layer": "路线", "degrees": 90}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_ROTATION, (run(Workspace.ROTATE, """{"layer": "路线", "degrees": 0}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_ROTATION, (run(Workspace.ROTATE, """{"layer": "路线", "degrees": -360}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ROTATE, """{"layer": "空线", "degrees": 10}""") as Outcome.Failed).code)
        assertIs<Outcome.Failed>(run(Workspace.ROTATE, """{"layer": "路线", "degrees": 400}"""), "at most a whole turn")

        val about = output(run(Workspace.ROTATE, """{"layer": "路线", "degrees": 90}"""))
        assertTrue(about.getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "路线_rotated" })
        val turned = output(run(Workspace.FEATURES, """{"layer": "路线_rotated"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("L1", turned.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content)
        val ends = turned.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(114.301, ends[0][0], 1e-6, "an east-west line turned a quarter runs north-south through its middle")
        assertEquals(114.301, ends[1][0], 1e-6)
        assertTrue(ends[0][1] > ends[1][1], "its west end goes north")
        val half = (ends[0][1] - ends[1][1]) / 2 * 110_860
        assertEquals(30.6, (ends[0][1] + ends[1][1]) / 2, 1e-6)
        assertTrue(kotlin.math.abs(half - 95.8) < 1.5, "the same length: half is $half m")
    }

    @Test
    fun eachLineIsCutIntoPiecesOfALength() {
        fun line(vararg xy: Double) = xy.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        fun show(pieces: List<List<DoubleArray>>) = pieces.map { piece -> piece.map { p -> p.map { kotlin.math.round(it * 1000) / 1000 } } }
        assertEquals(
            listOf(listOf(listOf(0.0, 0.0), listOf(4.0, 0.0)), listOf(listOf(4.0, 0.0), listOf(8.0, 0.0)), listOf(listOf(8.0, 0.0), listOf(10.0, 0.0))),
            show(piecesAlong(line(0.0, 0.0, 10.0, 0.0), 4.0)),
        )
        assertEquals(
            listOf(listOf(listOf(0.0, 0.0), listOf(3.0, 0.0), listOf(3.0, 2.0)), listOf(listOf(3.0, 2.0), listOf(3.0, 4.0))),
            show(piecesAlong(line(0.0, 0.0, 3.0, 0.0, 3.0, 4.0), 5.0)),
            "a cut on the bend",
        )
        assertEquals(2, piecesAlong(line(0.0, 0.0, 10.0, 0.0), 5.0).size, "a cut on the end leaves no piece of no length")
        assertEquals(1, piecesAlong(line(0.0, 0.0, 0.0, 0.0, 2.0, 0.0), 5.0).size)
        assertTrue(piecesAlong(line(1.0, 1.0, 1.0, 1.0), 5.0).isEmpty())

        run(Workspace.CREATE, """{"name": "切分", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "长线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "长线"}""")
        run(Editing.ADD, """{"layer": "长线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.5, 30.6]]}, "properties": {}}""")
        run(Editing.SAVE_ALL)
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.303, 30.6]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.CUT_LENGTHS, """{"layer": "路线", "metres": 100}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.CUT_LENGTHS, """{"layer": "地块", "metres": 100}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.CUT_LENGTHS, """{"layer": "空线", "metres": 100}""") as Outcome.Failed).code)
        assertEquals(Workspace.TOO_MANY_PIECES, (run(Workspace.CUT_LENGTHS, """{"layer": "长线", "metres": 1}""") as Outcome.Failed).code, "about 19 km in 1 m pieces")
        assertIs<Outcome.Failed>(run(Workspace.CUT_LENGTHS, """{"layer": "路线", "metres": 0.5}"""), "at least 1 m")

        val about = output(run(Workspace.CUT_LENGTHS, """{"layer": "路线", "metres": 100, "language": "zh"}"""))
        assertTrue(about.getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "路线_pieces" })
        val pieces = output(run(Workspace.FEATURES, """{"layer": "路线_pieces"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(3, pieces.size, "about 287 m in 100 m pieces")
        val values = pieces.map { it.getValue("properties").jsonObject }
        assertEquals(listOf(1, 2, 3), values.map { it.getValue("段号").jsonPrimitive.int })
        assertTrue(values.all { it.getValue("名称").jsonPrimitive.content == "L1" })
        val lengths = values.map { it.getValue("长度_米").jsonPrimitive.double }
        assertEquals(100.0, lengths[0], 0.01)
        assertEquals(100.0, lengths[1], 0.01)
        assertTrue(lengths[2] in 80.0..95.0, "what is left: ${lengths[2]}")
        val first = pieces[0].getValue("geometry").jsonObject.getValue("coordinates").jsonArray.first().jsonArray.map { it.jsonPrimitive.double }
        assertEquals(114.3, first[0], 1e-7, "the first piece starts at the start")
    }

    @Test
    fun eachLineCanBeCutIntoPartsOfTheSameLength() {
        run(Workspace.CREATE, """{"name": "等分", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        // About 287 m and 958 m east along the parallel, with a bend in the first.
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.302, 30.6], [114.303, 30.6]]}, "properties": {"名称": "短"}}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.7], [114.31, 30.7]]}, "properties": {"名称": "长"}}""")
        run(Editing.SAVE_ALL)
        for (bad in listOf(""""parts": 1""", """"parts": 1001""", """"metres": 0.5""", """"name": "无"""")) {
            assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.CUT_LENGTHS, """{"layer": "路线", $bad}""") as Outcome.Failed).code, bad)
        }
        run(Workspace.CUT_LENGTHS, """{"layer": "路线", "parts": 4, "name": "四等分", "language": "zh"}""")
        val values = output(run(Workspace.FEATURES, """{"layer": "四等分"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(8, values.size, "four pieces of each line")
        for (line in listOf("短", "长")) {
            val own = values.filter { it.getValue("名称").jsonPrimitive.content == line }
            assertEquals(listOf(1, 2, 3, 4), own.map { it.getValue("段号").jsonPrimitive.int })
            val lengths = own.map { it.getValue("长度_米").jsonPrimitive.double }
            assertTrue(lengths.all { kotlin.math.abs(it - lengths[0]) <= 0.02 }, "the same length: $lengths")
        }
    }

    @Test
    fun theStartAndEndOfEachLineAreMadePoints() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals(
            listOf("[1,2,5]" to true, "[3,4]" to false),
            endsOf(g("""{"type": "LineString", "coordinates": [[1, 2, 5], [2, 2], [3, 4]]}""")).map { it.first.toString() to it.second },
        )
        assertEquals(4, endsOf(g("""{"type": "MultiLineString", "coordinates": [[[0, 0], [1, 1]], [[5, 5], [6, 6]], [[9, 9]]]}""")).size, "a part of one point has no ends")
        assertTrue(endsOf(g("""{"type": "Polygon", "coordinates": [[[0, 0], [1, 0], [1, 1], [0, 0]]]}""")).isEmpty())

        run(Workspace.CREATE, """{"name": "端点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "探槽", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "探槽"}""")
        run(Editing.ADD, """{"layer": "探槽", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.301, 30.6], [114.302, 30.601]]}, "properties": {"名称": "TC1"}}""")
        assertEquals("unsaved", (run(Workspace.ENDPOINTS, """{"layer": "探槽"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.ENDPOINTS, """{"layer": "地块"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ENDPOINTS, """{"layer": "空线"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.ENDPOINTS, """{"layer": "探槽", "language": "zh"}"""))
        assertEquals("POINT", about.getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "探槽_ends" }.getValue("geometry").jsonPrimitive.content.uppercase())
        val ends = output(run(Workspace.FEATURES, """{"layer": "探槽_ends"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf("起点", "终点"), ends.map { it.getValue("properties").jsonObject.getValue("端点").jsonPrimitive.content })
        assertEquals(listOf("TC1", "TC1"), ends.map { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content })
        assertEquals(
            listOf(listOf(114.3, 30.6), listOf(114.302, 30.601)),
            ends.map { e -> e.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.take(2).map { it.jsonPrimitive.double } },
        )
    }

    @Test
    fun theEllipseOfOneStandardDeviationRunsTheWayFeaturesSpread() {
        fun pts(vararg p: Double) = p.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        val e = spreadEllipse(pts(0.0, 0.0, 10.0, 10.0, -10.0, -10.0, 1.0, -1.0, -1.0, 1.0))!!
        assertEquals(0.0, e[0], 1e-12)
        assertEquals(0.0, e[1], 1e-12)
        assertEquals(kotlin.math.sqrt(80.0), e[2], 1e-9)
        assertEquals(kotlin.math.sqrt(0.8), e[3], 1e-9)
        assertEquals(45.0, e[4], 1e-9, "north-east")
        assertEquals(0.0, spreadEllipse(pts(0.0, 5.0, 0.0, -5.0, 1.0, 0.0, -1.0, 0.0))!![4], 1e-9, "north and south")
        assertNull(spreadEllipse(pts(0.0, 0.0, 1.0, 1.0)), "two points")
        assertNull(spreadEllipse(pts(0.0, 0.0, 1.0, 1.0, 2.0, 2.0)), "on one line")

        run(Workspace.CREATE, """{"name": "标准差椭圆", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "两点", "language": "zh"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}"""))
        run(Editing.START, """{"layer": "野外点"}""")
        for ((rock, place) in listOf("花岗岩" to "114.3, 30.6", "花岗岩" to "114.31, 30.601", "花岗岩" to "114.32, 30.6", "砂岩" to "114.31, 30.61")) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$place]}, "properties": {"岩性": "$rock"}}""")
        }
        run(Editing.START, """{"layer": "两点"}""")
        for (x in listOf("114.3", "114.31")) run(Editing.ADD, """{"layer": "两点", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {}}""")
        assertEquals("unsaved", (run(Workspace.ELLIPSE, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ELLIPSE, """{"layer": "两点"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.ELLIPSE, """{"layer": "野外点", "by": "岩性", "language": "zh"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the sandstone on its own")
        val made = output(run(Workspace.FEATURES, """{"layer": "野外点_ellipse"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = made.getValue("properties").jsonObject
        assertEquals("花岗岩", properties.getValue("岩性").jsonPrimitive.content)
        assertEquals(3, properties.getValue("要素数").jsonPrimitive.int)
        // About 958 m either way east and west, 37 or 74 m north and south.
        assertEquals(782.0, properties.getValue("长半轴_米").jsonPrimitive.double, 5.0)
        assertEquals(52.3, properties.getValue("短半轴_米").jsonPrimitive.double, 2.0)
        assertEquals(90.0, properties.getValue("长轴方位角").jsonPrimitive.double, 1.0, "east and west")
        assertEquals(73, made.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonArray.size)
        assertTrue(inArea(doubleArrayOf(114.31, 30.6003), made.getValue("geometry").jsonObject), "around the mean")
    }

    @Test
    fun theSmallestTurnedRectangleFitsAlongTheHull() {
        // A rectangle 10 long and 4 wide, its long sides turned 30 degrees from x, with a point inside.
        val c = kotlin.math.cos(Math.toRadians(30.0))
        val s = kotlin.math.sin(Math.toRadians(30.0))
        fun turned(x: Double, y: Double) = doubleArrayOf(5 + x * c - y * s, 7 + x * s + y * c)
        val box = smallestBox(listOf(turned(0.0, 0.0), turned(10.0, 0.0), turned(10.0, 4.0), turned(0.0, 4.0), turned(3.0, 1.0)))!!
        assertEquals(10.0, box.length, 1e-9)
        assertEquals(4.0, box.width, 1e-9)
        assertEquals(60.0, box.azimuth, 1e-9, "the long sides run 60 degrees from the y axis")
        assertEquals(4, box.corners.size)
        val upright = smallestBox(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(2.0, 0.0), doubleArrayOf(2.0, 9.0), doubleArrayOf(0.0, 9.0)))!!
        assertEquals(0.0, upright.azimuth, 1e-9, "north and south")
        assertEquals(9.0, upright.length, 1e-9)
        assertNull(smallestBox(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(1.0, 1.0), doubleArrayOf(2.0, 2.0))), "on one line")

        run(Workspace.CREATE, """{"name": "最小矩形", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "矿体", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "矿体"}""")
        run(Editing.ADD, """{"layer": "矿体", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.302, 30.6], [114.302, 30.601], [114.3, 30.601], [114.3, 30.6]]]}, "properties": {"名称": "K1"}}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.ORIENTED_BOX, """{"layer": "矿体"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.ORIENTED_BOX, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.ORIENTED_BOX, """{"layer": "路线"}""") as Outcome.Failed).code, "a straight line")

        val about = output(run(Workspace.ORIENTED_BOX, """{"layer": "矿体", "language": "zh"}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int)
        val made = output(run(Workspace.FEATURES, """{"layer": "矿体_oriented"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = made.getValue("properties").jsonObject
        assertEquals("K1", properties.getValue("名称").jsonPrimitive.content)
        // 0.002 degrees of longitude and 0.001 of latitude at 30.6 degrees north.
        assertEquals(191.6, properties.getValue("长_米").jsonPrimitive.double, 1.0)
        assertEquals(110.9, properties.getValue("宽_米").jsonPrimitive.double, 1.0)
        assertEquals(90.0, properties.getValue("长轴方位角").jsonPrimitive.double, 0.5, "east and west")
        assertEquals(5, made.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonArray.size)
    }

    @Test
    fun oneSmallestTurnedRectangleCanBeMadeAroundTheWholeLayer() {
        run(Workspace.CREATE, """{"name": "整体最小矩形", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "矿体", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "矿体"}""")
        run(Editing.ADD, """{"layer": "矿体", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.302, 30.6], [114.302, 30.601], [114.3, 30.601], [114.3, 30.6]]]}, "properties": {"名称": "K1"}}""")
        run(Editing.ADD, """{"layer": "矿体", "geometry": {"type": "Polygon", "coordinates": [[[114.31, 30.6], [114.312, 30.6], [114.312, 30.601], [114.31, 30.601], [114.31, 30.6]]]}, "properties": {"名称": "K2"}}""")
        run(Editing.SAVE_ALL)

        val about = output(run(Workspace.ORIENTED_BOX, """{"layer": "矿体", "language": "zh", "whole": true}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int)
        val made = output(run(Workspace.FEATURES, """{"layer": "矿体_oriented"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = made.getValue("properties").jsonObject
        assertNull((properties["名称"] as? JsonPrimitive)?.contentOrNull, "no one feature's values")
        // 0.012 degrees of longitude and 0.001 of latitude at 30.6 degrees north.
        assertEquals(1149.6, properties.getValue("长_米").jsonPrimitive.double, 5.0)
        assertEquals(110.9, properties.getValue("宽_米").jsonPrimitive.double, 1.0)
        assertEquals(90.0, properties.getValue("长轴方位角").jsonPrimitive.double, 0.5, "east and west")
    }

    @Test
    fun theMeanCentreOfFeaturesIsMadeAPointAllOrByAField() {
        val mean = meanCentre(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(4.0, 0.0), doubleArrayOf(2.0, 6.0)))!!
        assertEquals(listOf(2.0, 2.0), mean.take(2))
        assertEquals(kotlin.math.sqrt((8.0 + 8.0 + 16.0) / 3), mean[2], 1e-12)
        assertNull(meanCentre(emptyList()))

        run(Workspace.CREATE, """{"name": "平均中心", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}"""))
        run(Editing.START, """{"layer": "野外点"}""")
        for ((rock, x) in listOf("花岗岩" to "114.3", "砂岩" to "114.31", "花岗岩" to "114.32")) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"岩性": "$rock"}}""")
        }
        assertEquals("unsaved", (run(Workspace.MEAN_CENTRE, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.MEAN_CENTRE, """{"layer": "空点"}""") as Outcome.Failed).code)
        fun features(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map { it.jsonObject }
        fun xy(f: JsonObject) = f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }

        val made = output(run(Workspace.MEAN_CENTRE, """{"layer": "野外点", "by": "岩性", "language": "zh"}"""))
        assertEquals("POINT", made.getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "野外点_mean" }.getValue("geometry").jsonPrimitive.content.uppercase())
        val rocks = features("野外点_mean")
        assertEquals(listOf("花岗岩", "砂岩"), rocks.map { it.getValue("properties").jsonObject.getValue("岩性").jsonPrimitive.content })
        assertEquals(listOf(2, 1), rocks.map { it.getValue("properties").jsonObject.getValue("要素数").jsonPrimitive.int })
        assertEquals(114.31, xy(rocks[0])[0], 1e-6, "halfway between the two granites")
        assertEquals(30.6, xy(rocks[0])[1], 1e-4)
        // Each granite is about 958 m from the middle, the sandstone is on its own.
        assertEquals(958.0, rocks[0].getValue("properties").jsonObject.getValue("标准距离_米").jsonPrimitive.double, 5.0)
        assertEquals(0.0, rocks[1].getValue("properties").jsonObject.getValue("标准距离_米").jsonPrimitive.double, 1e-6)

        output(run(Workspace.MEAN_CENTRE, """{"layer": "野外点", "name": "全部", "language": "en"}"""))
        val all = features("全部").single()
        assertEquals(3, all.getValue("properties").jsonObject.getValue("features").jsonPrimitive.int)
        assertEquals(114.31, xy(all)[0], 1e-6)
        assertEquals(782.0, all.getValue("properties").jsonObject.getValue("std_distance_m").jsonPrimitive.double, 5.0)
        assertEquals(0, output(run(Workspace.MEAN_CENTRE, """{"layer": "野外点", "name": "不加权"}""")).getValue("left_out").jsonPrimitive.int)
    }

    @Test
    fun theMeanCentreCanBeWeighedByAField() {
        val weighed = meanCentre(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(4.0, 0.0)), listOf(3.0, 1.0))!!
        assertEquals(listOf(1.0, 0.0), weighed.take(2), "three times as near the heavy one")
        assertEquals(kotlin.math.sqrt((3 * 1.0 + 1 * 9.0) / 4), weighed[2], 1e-12)
        assertNull(meanCentre(listOf(doubleArrayOf(1.0, 1.0)), listOf(0.0)), "no weight at all")

        run(Workspace.CREATE, """{"name": "加权平均中心", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "样品", "language": "zh"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "样品", "name": "品位", "type": "string"}"""))
        run(Editing.START, """{"layer": "样品"}""")
        for ((grade, x) in listOf("3" to "114.30", "1" to "114.32", "" to "114.40", "-2" to "114.50")) {
            run(Editing.ADD, """{"layer": "样品", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"品位": "$grade"}}""")
        }
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.MEAN_CENTRE, """{"layer": "样品", "weight": "金"}""") as Outcome.Failed).code)
        val made = output(run(Workspace.MEAN_CENTRE, """{"layer": "样品", "weight": "品位", "language": "zh"}"""))
        assertEquals(2, made.getValue("left_out").jsonPrimitive.int, "no grade, and a grade below 0")
        val mean = output(run(Workspace.FEATURES, """{"layer": "样品_mean"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(114.305, mean.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonPrimitive.double, 1e-5)
        assertEquals(2, mean.getValue("properties").jsonObject.getValue("要素数").jsonPrimitive.int)
    }

    @Test
    fun theSmallestCircleGoesThroughTheFurthestPoints() {
        fun pts(vararg p: Double) = p.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        assertNull(smallestCircle(emptyList()))
        assertEquals(listOf(1.0, 2.0, 0.0), smallestCircle(pts(1.0, 2.0))!!.toList())
        fun near(expected: List<Double>, actual: DoubleArray, message: String) =
            expected.zip(actual.toList()).forEach { (e, a) -> assertEquals(e, a, 1e-9, message) }
        near(listOf(2.0, 0.0, 2.0), smallestCircle(pts(0.0, 0.0, 1.0, 0.0, 4.0, 0.0))!!, "on a line")
        val square = smallestCircle(pts(0.0, 0.0, 2.0, 0.0, 2.0, 2.0, 0.0, 2.0, 1.0, 1.5))!!
        assertEquals(1.0, square[0], 1e-9)
        assertEquals(1.0, square[1], 1e-9)
        assertEquals(kotlin.math.sqrt(2.0), square[2], 1e-9)
        val obtuse = smallestCircle(pts(0.0, 0.0, 10.0, 0.0, 5.0, 1.0))!!
        near(listOf(5.0, 0.0, 5.0), obtuse, "an obtuse triangle sits on its long side")
        val random = kotlin.random.Random(3)
        val points = List(200) { doubleArrayOf(random.nextDouble(-50.0, 50.0), random.nextDouble(-20.0, 80.0)) }
        val c = smallestCircle(points)!!
        assertTrue(points.all { kotlin.math.hypot(it[0] - c[0], it[1] - c[1]) <= c[2] + 1e-9 }, "all inside")
        assertTrue(points.count { abs(kotlin.math.hypot(it[0] - c[0], it[1] - c[1]) - c[2]) < 1e-9 } >= 2, "on two points or more")
    }

    @Test
    fun theSmallestCircleAroundEachAreaIsMadeAnArea() {
        run(Workspace.CREATE, """{"name": "外接圆", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空面", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.302, 30.6], [114.302, 30.602], [114.3, 30.602], [114.3, 30.6]]]}, "properties": {"名称": "D1"}}""")
        assertEquals("unsaved", (run(Workspace.MIN_CIRCLE, """{"layer": "地块"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.MIN_CIRCLE, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.MIN_CIRCLE, """{"layer": "空面"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.MIN_CIRCLE, """{"layer": "地块", "language": "zh"}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int)
        val circle = output(run(Workspace.FEATURES, """{"layer": "地块_circle"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = circle.getValue("properties").jsonObject
        assertEquals("D1", properties.getValue("名称").jsonPrimitive.content)
        // Half the diagonal of a box of about 191 m by 222 m.
        assertEquals(146.0, properties.getValue("半径_米").jsonPrimitive.double, 3.0)
        val ring = circle.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonArray
        assertEquals(73, ring.size, "72 sides and the point that closes it")
        for (corner in listOf(listOf(114.3, 30.6), listOf(114.302, 30.602))) {
            assertTrue(inArea(doubleArrayOf(corner[0] + (114.301 - corner[0]) * 0.01, corner[1] + (30.601 - corner[1]) * 0.01), circle.getValue("geometry").jsonObject))
        }
        assertFalse(inArea(doubleArrayOf(114.299, 30.599), circle.getValue("geometry").jsonObject), "a little beyond a corner")
    }

    @Test
    fun oneSmallestCircleCanBeMadeAroundTheWholeLayer() {
        run(Workspace.CREATE, """{"name": "整体外接圆", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.302, 30.6], [114.302, 30.602], [114.3, 30.602], [114.3, 30.6]]]}, "properties": {"名称": "D1"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.31, 30.6], [114.312, 30.6], [114.312, 30.602], [114.31, 30.602], [114.31, 30.6]]]}, "properties": {"名称": "D2"}}""")
        run(Editing.SAVE_ALL)

        val about = output(run(Workspace.MIN_CIRCLE, """{"layer": "地块", "language": "zh", "whole": true}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int)
        val circle = output(run(Workspace.FEATURES, """{"layer": "地块_circle"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = circle.getValue("properties").jsonObject
        assertNull((properties["名称"] as? JsonPrimitive)?.contentOrNull, "no one feature's values")
        // Half the diagonal of a box of about 1150 m by 222 m.
        assertEquals(586.0, properties.getValue("半径_米").jsonPrimitive.double, 10.0)
        for (corner in listOf(listOf(114.3, 30.6), listOf(114.312, 30.602))) {
            assertTrue(inArea(doubleArrayOf(corner[0] + (114.306 - corner[0]) * 0.01, corner[1] + (30.601 - corner[1]) * 0.01), circle.getValue("geometry").jsonObject))
        }
    }

    @Test
    fun howRoundAnAreaIsGoesFromNearlyNothingToOne() {
        assertNull(compactness(0.0, 10.0))
        assertNull(compactness(10.0, 0.0))
        assertEquals(1.0, compactness(kotlin.math.PI * 25, 2 * kotlin.math.PI * 5)!!, 1e-12, "a circle")
        assertEquals(kotlin.math.PI / 4, compactness(100.0, 40.0)!!, 1e-12, "a square")
        assertTrue(compactness(100.0, 202.0)!! < 0.05, "a strip of 100 by 1")
    }

    @Test
    fun theShapeOfEachAreaIsAddedToACopy() {
        run(Workspace.CREATE, """{"name": "形状", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "岩体", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空面", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "探槽", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "岩体"}""")
        // About 96 m wide and 444 m long, north and south.
        run(Editing.ADD, """{"layer": "岩体", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.301, 30.6], [114.301, 30.604], [114.3, 30.604], [114.3, 30.6]]]}, "properties": {"名称": "长条"}}""")
        assertEquals("unsaved", (run(Workspace.SHAPE, """{"layer": "岩体"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.SHAPE, """{"layer": "探槽"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SHAPE, """{"layer": "空面"}""") as Outcome.Failed).code)

        output(run(Workspace.SHAPE, """{"layer": "岩体", "language": "zh"}"""))
        val area = output(run(Workspace.FEATURES, """{"layer": "岩体_shape"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = area.getValue("properties").jsonObject
        assertEquals("长条", properties.getValue("名称").jsonPrimitive.content)
        assertEquals(4.63, properties.getValue("长宽比").jsonPrimitive.double, 0.1)
        val azimuth = properties.getValue("长轴方位角").jsonPrimitive.double
        assertTrue(minOf(azimuth, 180 - azimuth) < 0.5, "north and south, $azimuth")
        // 4π × 96 × 444 over (2 × (96 + 444)) squared.
        assertEquals(0.46, properties.getValue("紧凑度").jsonPrimitive.double, 0.02)
        assertEquals(5, area.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonArray.size, "the area as it was")
    }

    @Test
    fun aLineFromStartToEndSaysHowStraightAndWhichWayALineRuns() {
        fun pts(vararg p: Double) = p.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        assertNull(chordOf(pts(1.0, 1.0)))
        assertNull(chordOf(pts(0.0, 0.0, 5.0, 5.0, 0.0, 0.0)), "ends where it starts")
        val straight = chordOf(pts(0.0, 0.0, 3.0, 4.0))!!
        assertEquals(listOf(5.0, 5.0, 1.0), straight.take(3))
        assertEquals(Math.toDegrees(kotlin.math.atan2(3.0, 4.0)), straight[3], 1e-9)
        val bent = chordOf(pts(0.0, 0.0, 0.0, 10.0, 10.0, 10.0))!!
        assertEquals(kotlin.math.sqrt(200.0), bent[0], 1e-9)
        assertEquals(20.0, bent[1], 1e-9)
        assertEquals(20.0 / kotlin.math.sqrt(200.0), bent[2], 1e-9)
        assertEquals(45.0, bent[3], 1e-9)
        assertEquals(270.0, chordOf(pts(0.0, 0.0, -2.0, 0.0))!![3], 1e-9, "west")
        assertEquals(0.0, chordOf(pts(0.0, 0.0, 0.0, 2.0))!![3], 1e-9, "north")
        assertEquals(180.0, chordOf(pts(0.0, 0.0, 0.0, -2.0))!![3], 1e-9, "south")
    }

    @Test
    fun aLineFromStartToEndIsMadeForEachLine() {
        run(Workspace.CREATE, """{"name": "首尾", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "断层"}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.3, 30.601], [114.301, 30.601]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.31, 30.61], [114.311, 30.61], [114.31, 30.61]]}, "properties": {"名称": "环"}}""")
        assertEquals("unsaved", (run(Workspace.CHORDS, """{"layer": "断层"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.CHORDS, """{"layer": "地块"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.CHORDS, """{"layer": "空线"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.CHORDS, """{"layer": "断层", "language": "zh"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the closed line")
        val line = output(run(Workspace.FEATURES, """{"layer": "断层_chords"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = line.getValue("properties").jsonObject
        assertEquals("F1", properties.getValue("名称").jsonPrimitive.content)
        assertEquals(
            listOf(listOf(114.3, 30.6), listOf(114.301, 30.601)),
            line.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { p -> p.jsonArray.take(2).map { it.jsonPrimitive.double } },
        )
        // About 111 m north, then about 96 m east.
        assertEquals(207.0, properties.getValue("线长_米").jsonPrimitive.double, 3.0)
        assertEquals(147.0, properties.getValue("首尾距离_米").jsonPrimitive.double, 3.0)
        assertTrue(properties.getValue("曲折度").jsonPrimitive.double in 1.38..1.44)
        assertEquals(41.0, properties.getValue("方位角").jsonPrimitive.double, 2.0)
    }

    @Test
    fun linesThatMeetEndToEndTwoAtATimeAreJoined() {
        fun line(vararg p: Int) = p.toList().chunked(2)
        fun join(vararg lines: List<List<Int>>) = joinLines(lines.toList()) { it }
        assertEquals(
            listOf(line(0, 0, 1, 0, 2, 0, 3, 0) to 3),
            join(line(0, 0, 1, 0), line(2, 0, 1, 0), line(2, 0, 3, 0)),
            "the middle piece turned round",
        )
        assertEquals(
            listOf(line(0, 0, 1, 0, 2, 0, 3, 0) to 3),
            join(line(2, 0, 3, 0), line(1, 0, 2, 0), line(0, 0, 1, 0)).map { (l, n) -> (if (l.first() == listOf(3, 0)) l.reversed() else l) to n },
            "given in any order",
        )
        assertEquals(3, join(line(0, 0, 1, 0), line(1, 0, 2, 0), line(1, 0, 1, 1)).size, "three meeting are not joined")
        val ring = join(line(0, 0, 1, 0, 1, 1), line(1, 1, 0, 1, 0, 0)).single()
        assertEquals(2, ring.second)
        assertEquals(5, ring.first.size)
        assertEquals(ring.first.first(), ring.first.last(), "closed")
        assertEquals(listOf(line(0, 0, 1, 0) to 1, line(5, 5, 6, 6) to 1), join(line(0, 0, 1, 0), line(5, 5, 6, 6)))
        assertEquals(listOf(line(0, 0, 1, 0, 1, 1, 0, 0) to 1), join(line(0, 0, 1, 0, 1, 1, 0, 0)), "one closed line alone")
        assertTrue(join(line(0, 0)).isEmpty(), "a line of one point")
    }

    @Test
    fun theLinesOfALayerAreJoinedAllOrByAField() {
        run(Workspace.CREATE, """{"name": "接线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "断层"}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.301, 30.6]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.302, 30.601], [114.301, 30.6]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.302, 30.601], [114.303, 30.603]]}, "properties": {"名称": "F2"}}""")
        assertEquals("unsaved", (run(Workspace.JOIN_LINES, """{"layer": "断层"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.JOIN_LINES, """{"layer": "地块"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.JOIN_LINES, """{"layer": "空线"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.JOIN_LINES, """{"layer": "断层", "language": "zh"}"""))
        assertTrue("LINE" in about.getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "断层_joined" }.getValue("geometry").jsonPrimitive.content.uppercase())
        val all = output(run(Workspace.FEATURES, """{"layer": "断层_joined"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(3, all.getValue("properties").jsonObject.getValue("段数").jsonPrimitive.int)
        assertEquals(4, all.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.size)

        output(run(Workspace.JOIN_LINES, """{"layer": "断层", "by": "名称", "name": "按名称", "language": "zh"}"""))
        val by = output(run(Workspace.FEATURES, """{"layer": "按名称"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(
            listOf("F1" to 2, "F2" to 1),
            by.map { it.getValue("名称").jsonPrimitive.content to it.getValue("段数").jsonPrimitive.int }.sortedBy { it.first },
        )
    }

    @Test
    fun theLargestCircleInsideAnAreaKeepsOutOfItsHoles() {
        fun ring(vararg p: Double) = p.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        assertNull(largestInscribedCircle(emptyList()))
        assertNull(largestInscribedCircle(listOf(ring(0.0, 0.0, 10.0, 0.0, 20.0, 0.0, 0.0, 0.0))), "no width")
        val square = largestInscribedCircle(listOf(ring(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0, 0.0, 0.0)))!!
        assertEquals(5.0, square[0], 0.02)
        assertEquals(5.0, square[1], 0.02)
        assertEquals(5.0, square[2], 0.02)
        // A 100 by 10 strip: the circle is 5 across, anywhere along it.
        val strip = largestInscribedCircle(listOf(ring(0.0, 0.0, 100.0, 0.0, 100.0, 10.0, 0.0, 10.0, 0.0, 0.0)))!!
        assertEquals(5.0, strip[2], 0.1)
        assertEquals(5.0, strip[1], 0.1)
        // An L: the corner square of 10 by 10 holds the largest circle, not the middle of its box.
        val l = largestInscribedCircle(listOf(ring(0.0, 0.0, 40.0, 0.0, 40.0, 10.0, 10.0, 10.0, 10.0, 40.0, 0.0, 40.0, 0.0, 0.0)))!!
        assertTrue(edgeDistance(l[0], l[1], listOf(ring(0.0, 0.0, 40.0, 0.0, 40.0, 10.0, 10.0, 10.0, 10.0, 40.0, 0.0, 40.0, 0.0, 0.0))) > 0, "inside")
        assertTrue(l[2] > 5.0 && l[2] < 7.1, "about the corner's circle, ${l[2]}")
        // A square of 30 with a hole of 10 in the middle: the circle sits in a corner, between the hole and the outside.
        val holed = listOf(ring(0.0, 0.0, 30.0, 0.0, 30.0, 30.0, 0.0, 30.0, 0.0, 0.0), ring(10.0, 10.0, 10.0, 20.0, 20.0, 20.0, 20.0, 10.0, 10.0, 10.0))
        val h = largestInscribedCircle(holed)!!
        assertTrue(edgeDistance(h[0], h[1], holed) > 0, "not in the hole")
        assertTrue(h[2] > 5.0 && h[2] < 6.0, "about 5.86 in a corner, ${h[2]}")
        assertEquals(h[2], edgeDistance(h[0], h[1], holed), 1e-9)
        assertTrue(edgeDistance(15.0, 15.0, holed) < 0, "the hole is outside")
    }

    @Test
    fun theLargestCircleInsideEachAreaIsMadeAnArea() {
        run(Workspace.CREATE, """{"name": "内切圆", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空面", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.302, 30.6], [114.302, 30.602], [114.3, 30.602], [114.3, 30.6]]]}, "properties": {"名称": "D1"}}""")
        assertEquals("unsaved", (run(Workspace.INSCRIBED, """{"layer": "地块"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.INSCRIBED, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.INSCRIBED, """{"layer": "空面"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.INSCRIBED, """{"layer": "地块", "language": "zh"}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int)
        val circle = output(run(Workspace.FEATURES, """{"layer": "地块_inscribed"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = circle.getValue("properties").jsonObject
        assertEquals("D1", properties.getValue("名称").jsonPrimitive.content)
        // Half the shorter side of a box of about 191 m by 222 m.
        assertEquals(96.0, properties.getValue("半径_米").jsonPrimitive.double, 3.0)
        val geometry = circle.getValue("geometry").jsonObject
        assertEquals(73, geometry.getValue("coordinates").jsonArray[0].jsonArray.size, "72 sides and the point that closes it")
        assertTrue(inArea(doubleArrayOf(114.301, 30.601), geometry), "the middle of the box")
        assertFalse(inArea(doubleArrayOf(114.3002, 30.6002), geometry), "not near a corner")
    }

    @Test
    fun noPointIsInsideTheCircleOfADelaunayTriangle() {
        fun pts(vararg p: Double) = p.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        assertEquals(emptyList<List<Int>>(), delaunay(pts(0.0, 0.0, 1.0, 1.0, 2.0, 2.0)).map { it.toList() }, "all on a line")
        assertEquals(emptyList<List<Int>>(), delaunay(pts(0.0, 0.0, 1.0, 1.0)).map { it.toList() })
        val square = pts(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0, 5.0, 5.0)
        val four = delaunay(square)
        assertEquals(4, four.size, "the middle point splits the square into four")
        assertTrue(four.all { 4 in it.toList() })
        val random = kotlin.random.Random(7)
        val points = List(60) { doubleArrayOf(random.nextDouble(0.0, 1000.0), random.nextDouble(0.0, 500.0)) }
        val triangles = delaunay(points)
        fun twice(t: IntArray): Double {
            val (a, b, c) = t.map { points[it] }
            return (b[0] - a[0]) * (c[1] - a[1]) - (b[1] - a[1]) * (c[0] - a[0])
        }
        assertTrue(triangles.all { twice(it) > 0 }, "counterclockwise")
        for (t in triangles) {
            val (a, b, c) = t.map { points[it] }
            val d = 2 * (a[0] * (b[1] - c[1]) + b[0] * (c[1] - a[1]) + c[0] * (a[1] - b[1]))
            val ux = ((a[0] * a[0] + a[1] * a[1]) * (b[1] - c[1]) + (b[0] * b[0] + b[1] * b[1]) * (c[1] - a[1]) + (c[0] * c[0] + c[1] * c[1]) * (a[1] - b[1])) / d
            val uy = ((a[0] * a[0] + a[1] * a[1]) * (c[0] - b[0]) + (b[0] * b[0] + b[1] * b[1]) * (a[0] - c[0]) + (c[0] * c[0] + c[1] * c[1]) * (b[0] - a[0])) / d
            val r = kotlin.math.hypot(a[0] - ux, a[1] - uy)
            for ((i, p) in points.withIndex()) {
                if (i !in t.toList()) assertTrue(kotlin.math.hypot(p[0] - ux, p[1] - uy) >= r - 1e-6, "point $i inside the circle of ${t.toList()}")
            }
        }
        // The triangles cover the hull: their area is that of the hull of the points.
        val hull = points.sortedWith(compareBy({ it[0] }, { it[1] })).let { sorted ->
            fun half(list: List<DoubleArray>): List<DoubleArray> {
                val out = mutableListOf<DoubleArray>()
                for (p in list) {
                    while (out.size >= 2) {
                        val o = out[out.size - 2]
                        val a = out.last()
                        if ((a[0] - o[0]) * (p[1] - o[1]) - (a[1] - o[1]) * (p[0] - o[0]) <= 0) out.removeAt(out.size - 1) else break
                    }
                    out += p
                }
                return out.dropLast(1)
            }
            half(sorted) + half(sorted.reversed())
        }
        val hullArea = hull.indices.sumOf { i -> hull[i][0] * hull[(i + 1) % hull.size][1] - hull[(i + 1) % hull.size][0] * hull[i][1] } / 2
        assertEquals(hullArea, triangles.sumOf { twice(it) } / 2, 1e-6 * hullArea)
    }

    @Test
    fun theDelaunayTrianglesBetweenPointsAreMadeAreas() {
        run(Workspace.CREATE, """{"name": "三角网", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "两点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val places = listOf(listOf(114.3, 30.6), listOf(114.31, 30.6), listOf(114.31, 30.61), listOf(114.3, 30.61), listOf(114.305, 30.605), listOf(114.31, 30.6))
        for ((i, p) in places.withIndex()) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${p[0]}, ${p[1]}]}, "properties": {"点名": "S$i"}}""")
        }
        run(Editing.START, """{"layer": "两点"}""")
        run(Editing.ADD, """{"layer": "两点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {}}""")
        run(Editing.ADD, """{"layer": "两点", "geometry": {"type": "Point", "coordinates": [114.31, 30.6]}, "properties": {}}""")
        assertEquals("unsaved", (run(Workspace.DELAUNAY, """{"layer": "采样点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.DELAUNAY, """{"layer": "路线"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.DELAUNAY, """{"layer": "两点"}""") as Outcome.Failed).code, "no area")

        val about = output(run(Workspace.DELAUNAY, """{"layer": "采样点", "language": "zh"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the second point at 114.31, 30.6")
        assertTrue("POLYGON" in about.getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "采样点_delaunay" }.getValue("geometry").jsonPrimitive.content.uppercase())
        val triangles = output(run(Workspace.FEATURES, """{"layer": "采样点_delaunay"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(4, triangles.size, "the middle point splits the square into four")
        assertEquals(listOf(1, 2, 3, 4), triangles.map { it.getValue("properties").jsonObject.getValue("序号").jsonPrimitive.int })
        for (t in triangles) {
            val ring = t.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonArray
            assertEquals(4, ring.size, "three corners and the one that closes it")
            assertTrue(ring.any { it.jsonArray[0].jsonPrimitive.double == 114.305 || kotlin.math.abs(it.jsonArray[0].jsonPrimitive.double - 114.305) < 1e-7 })
        }
    }

    @Test
    fun theThiessenPolygonOfEachPointIsMadeAnArea() {
        run(Workspace.CREATE, """{"name": "泰森多边形", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        val places = listOf(listOf(114.3, 30.6), listOf(114.31, 30.6), listOf(114.305, 30.61), listOf(114.31, 30.6))
        for ((i, p) in places.withIndex()) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [${p[0]}, ${p[1]}]}, "properties": {"点名": "S$i"}}""")
        }
        assertEquals("unsaved", (run(Workspace.VORONOI, """{"layer": "采样点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.VORONOI, """{"layer": "路线"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.VORONOI, """{"layer": "空点"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.VORONOI, """{"layer": "采样点"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "the second point at 114.31")
        assertTrue("POLYGON" in about.getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "采样点_voronoi" }.getValue("geometry").jsonPrimitive.content.uppercase())
        val cells = output(run(Workspace.FEATURES, """{"layer": "采样点_voronoi"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf("S0", "S1", "S2"), cells.map { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content })
        for ((i, cell) in cells.withIndex()) {
            val geometry = cell.getValue("geometry").jsonObject
            for ((j, p) in places.take(3).withIndex()) {
                assertEquals(i == j, inArea(doubleArrayOf(p[0], p[1]), geometry), "S$j in the cell of S$i")
            }
        }
    }

    @Test
    fun cuttingTheCornersKeepsTheEndsOfALineAndARingClosed() {
        fun pts(vararg p: Double) = p.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        assertEquals(
            listOf(listOf(0.0, 0.0), listOf(1.0, 0.0), listOf(3.0, 0.0), listOf(4.0, 1.0), listOf(4.0, 3.0), listOf(4.0, 4.0)),
            smoothed(pts(0.0, 0.0, 4.0, 0.0, 4.0, 4.0), 1, closed = false).map { it.toList() },
        )
        val ring = smoothed(pts(0.0, 0.0, 4.0, 0.0, 4.0, 4.0, 0.0, 4.0, 0.0, 0.0), 1, closed = true)
        assertEquals(9, ring.size, "two points a side and the one that closes it")
        assertEquals(listOf(1.0, 0.0), ring.first().toList())
        assertEquals(ring.first().toList(), ring.last().toList())
        assertEquals(2, smoothed(pts(0.0, 0.0, 1.0, 1.0), 3, closed = false).size, "a straight segment stays")
        val point = Json.parseToJsonElement("""{"type": "Point", "coordinates": [1, 2]}""").jsonObject
        assertEquals(point, smoothedGeometry(point, 2))
    }

    @Test
    fun theLinesOfALayerAreCopiedWithTheirCornersCut() {
        run(Workspace.CREATE, """{"name": "平滑", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "界线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "界线"}""")
        run(Editing.ADD, """{"layer": "界线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6], [114.31, 30.61]]}, "properties": {"名称": "J1"}}""")
        assertEquals("unsaved", (run(Workspace.SMOOTH, """{"layer": "界线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.SMOOTH, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SMOOTH, """{"layer": "空线"}""") as Outcome.Failed).code)

        output(run(Workspace.SMOOTH, """{"layer": "界线", "times": 2}"""))
        val lines = output(run(Workspace.FEATURES, """{"layer": "界线_smooth"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals("J1", lines.single().getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "its values kept")
        val geometry = lines.single().getValue("geometry").jsonObject
        val positions = (if (geometry.getValue("type").jsonPrimitive.content == "MultiLineString") geometry.getValue("coordinates").jsonArray.single() else geometry.getValue("coordinates"))
            .jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double }.take(2) }
        assertEquals(12, positions.size, "3 points, then 6, then 12")
        assertEquals(listOf(114.3, 30.6), positions.first(), "the ends stay")
        assertEquals(listOf(114.31, 30.61), positions.last())
    }

    @Test
    fun randomPlacesFallInsideTheAreaAndTheSameSeedGivesTheSamePlaces() {
        val square = Json.parseToJsonElement("""{"type": "Polygon", "coordinates": [[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]], [[4, 4], [6, 4], [6, 6], [4, 6], [4, 4]]]}""").jsonObject
        val places = randomIn(square, 50, kotlin.random.Random(7))
        assertEquals(50, places.size)
        assertTrue(places.all { inArea(it, square) }, "inside, and not in the hole")
        assertEquals(places.map { it.toList() }, randomIn(square, 50, kotlin.random.Random(7)).map { it.toList() })
        val line = Json.parseToJsonElement("""{"type": "Polygon", "coordinates": [[[0, 0], [10, 0], [0, 0]]]}""").jsonObject
        assertEquals(0, randomIn(line, 3, kotlin.random.Random(7)).size, "no area")
    }

    @Test
    fun eachAreaGetsItsRandomPointsWithItsValues() {
        run(Workspace.CREATE, """{"name": "随机点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "A"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "B"}}""")
        assertEquals("unsaved", (run(Workspace.RANDOM_POINTS, """{"layer": "地块"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.RANDOM_POINTS, """{"layer": "路线"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.RANDOM_POINTS, """{"layer": "地块", "count": 5, "seed": 1, "language": "zh"}"""))
        assertEquals(0, about.getValue("left_out").jsonPrimitive.int)
        val points = output(run(Workspace.FEATURES, """{"layer": "地块_random"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(10, points.size)
        for (p in points) {
            val values = p.getValue("properties").jsonObject
            val at = p.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
            val west = if (values.getValue("名称").jsonPrimitive.content == "A") 114.3 else 114.4
            assertTrue(at[0] > west - 1e-7 && at[0] < west + 0.01 + 1e-7 && at[1] > 30.6 - 1e-7 && at[1] < 30.61 + 1e-7, "in its own area: $at")
        }
        assertEquals(listOf(1, 1, 2, 2, 3, 3, 4, 4, 5, 5), points.map { it.getValue("properties").jsonObject.getValue("随机点序号").jsonPrimitive.int }.sorted())
    }

    @Test
    fun randomPointsCanBeKeptApart() {
        val spacing = Spacing(10.0)
        spacing.add(doubleArrayOf(0.0, 0.0))
        assertFalse(spacing.fits(doubleArrayOf(5.0, 5.0)), "7 apart")
        assertFalse(spacing.fits(doubleArrayOf(-9.9, 0.0)), "across a square's edge")
        assertTrue(spacing.fits(doubleArrayOf(10.0, 0.0)), "just far enough")
        assertTrue(spacing.fits(doubleArrayOf(0.0, 25.0)))
        val square = Json.parseToJsonElement("""{"type": "Polygon", "coordinates": [[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]]]}""").jsonObject
        val placed = randomIn(square, 100, kotlin.random.Random(3), Spacing(4.0))
        assertTrue(placed.size in 2..20, "only a few fit 4 apart: ${placed.size}")
        for (i in placed.indices) for (j in 0 until i) {
            assertTrue(kotlin.math.hypot(placed[i][0] - placed[j][0], placed[i][1] - placed[j][1]) >= 4.0)
        }

        run(Workspace.CREATE, """{"name": "隔开的随机点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "A"}}""")
        run(Editing.SAVE_ALL)
        for (bad in listOf("0", "-5", "200000")) {
            assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.RANDOM_POINTS, """{"layer": "地块", "min_distance": $bad}""") as Outcome.Failed).code, bad)
        }
        val about = output(run(Workspace.RANDOM_POINTS, """{"layer": "地块", "count": 60, "seed": 1, "min_distance": 300, "language": "zh"}"""))
        val points = output(run(Workspace.FEATURES, """{"layer": "地块_random"}""")).getValue("features").jsonArray
            .map { f -> f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double } }
        assertTrue(about.getValue("left_out").jsonPrimitive.int > 0, "60 do not fit 300 m apart in about a square kilometre")
        assertEquals(60, points.size + about.getValue("left_out").jsonPrimitive.int)
        val east = 111_320.0 * kotlin.math.cos(Math.toRadians(30.605))
        for (i in points.indices) for (j in 0 until i) {
            val metres = kotlin.math.hypot((points[i][0] - points[j][0]) * east, (points[i][1] - points[j][1]) * 110_574.0)
            assertTrue(metres > 295.0, "two points $metres m apart")
        }
    }

    @Test
    fun aLineIsCutAtThePlacesAlongItAndNowhereElse() {
        fun p(x: Double, y: Double) = doubleArrayOf(x, y)
        fun shape(pieces: List<List<DoubleArray>>) = pieces.map { piece -> piece.map { it.toList() } }
        val line = listOf(p(0.0, 0.0), p(10.0, 0.0), p(10.0, 10.0))
        assertEquals(
            listOf(listOf(listOf(0.0, 0.0), listOf(4.0, 0.0)), listOf(listOf(4.0, 0.0), listOf(10.0, 0.0), listOf(10.0, 5.0)), listOf(listOf(10.0, 5.0), listOf(10.0, 10.0))),
            shape(cutLine(line, listOf(15.0, 4.0, 4.0000001))),
            "in order, and places that close count once",
        )
        assertEquals(
            listOf(listOf(listOf(0.0, 0.0), listOf(10.0, 0.0)), listOf(listOf(10.0, 0.0), listOf(10.0, 10.0))),
            shape(cutLine(line, listOf(10.0))),
            "at a vertex, no point twice",
        )
        assertEquals(shape(listOf(line)), shape(cutLine(line, listOf(0.0, 20.0, -3.0, 25.0))), "the ends and past them cut nothing")
    }

    @Test
    fun aRouteIsCutAtItsStations() {
        run(Workspace.CREATE, """{"name": "按点打断线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "观察点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "观察点"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.6]]}, "properties": {"名称": "R1"}}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.7], [114.32, 30.7]]}, "properties": {"名称": "R2"}}""")
        run(Editing.ADD, """{"layer": "观察点", "geometry": {"type": "Point", "coordinates": [114.31, 30.6]}, "properties": {"点名": "D1"}}""")
        run(Editing.ADD, """{"layer": "观察点", "geometry": {"type": "Point", "coordinates": [114.315, 30.60005]}, "properties": {"点名": "D2"}}""")
        assertEquals("unsaved", (run(Workspace.CUT_AT_POINTS, """{"layer": "路线", "at": "观察点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.CUT_AT_POINTS, """{"layer": "观察点", "at": "观察点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.CUT_AT_POINTS, """{"layer": "路线", "at": "路线"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_CUT, (run(Workspace.CUT_AT_POINTS, """{"layer": "路线", "at": "观察点", "metres": 0}""") as Outcome.Failed).code, "D1 on, D2 5 m off")

        run(Workspace.CUT_AT_POINTS, """{"layer": "路线", "at": "观察点", "metres": 1, "language": "zh"}""")
        val one = output(run(Workspace.FEATURES, """{"layer": "路线_cut"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("R1" to 1, "R1" to 2, "R2" to 1), one.map { it.getValue("名称").jsonPrimitive.content to it.getValue("段序号").jsonPrimitive.int }.sortedBy { "${it.first}${it.second}" })

        run(Workspace.CUT_AT_POINTS, """{"layer": "路线", "at": "观察点", "metres": 10, "name": "路线_10米"}""")
        val pieces = output(run(Workspace.FEATURES, """{"layer": "路线_10米"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val r1 = pieces.filter { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content == "R1" }
        assertEquals(3, r1.size, "D2 too, within 10 m")
        val ends = r1.map { f -> f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { c -> c.jsonArray[0].jsonPrimitive.double } }
        assertEquals(listOf(114.3, 114.31, 114.315, 114.32), ends.flatten().distinctBy { Math.round(it * 1e6) }.sorted().map { Math.round(it * 1e6) / 1e6 })
    }

    @Test
    fun thePlaceOnALineNearestAPointKnowsHowFarAlongAndWhichSide() {
        fun p(x: Double, y: Double) = doubleArrayOf(x, y)
        val lines = listOf(listOf(p(0.0, 0.0), p(10.0, 0.0), p(10.0, 10.0)), listOf(p(20.0, 20.0)))
        val left = nearestOnLines(p(4.0, 3.0), lines)!!
        assertEquals(listOf(0.0, 4.0, 0.0, 3.0, 4.0, 1.0), listOf(left.line.toDouble(), left.x, left.y, left.distance, left.along, left.side.toDouble()))
        val right = nearestOnLines(p(12.0, 6.0), lines)!!
        assertEquals(listOf(10.0, 6.0, 2.0, 16.0, -1.0), listOf(right.x, right.y, right.distance, right.along, right.side.toDouble()), "on the second segment")
        assertEquals(1, nearestOnLines(p(21.0, 20.0), lines)!!.line, "a line of one point is that point")
        assertEquals(0, nearestOnLines(p(5.0, 0.0), lines)!!.side, "on the line")
        assertNull(nearestOnLines(p(0.0, 0.0), emptyList()))
    }

    @Test
    fun samplesArePutOntoTheSectionLineWithHowFarOffAndAlong() {
        run(Workspace.CREATE, """{"name": "投影到线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "化探样", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "化探样"}""")
        run(Editing.START, """{"layer": "剖面线"}""")
        run(Editing.ADD, """{"layer": "化探样", "geometry": {"type": "Point", "coordinates": [114.31, 30.601]}, "properties": {"点名": "A"}}""")
        run(Editing.ADD, """{"layer": "化探样", "geometry": {"type": "Point", "coordinates": [114.305, 30.599]}, "properties": {"点名": "B"}}""")
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.6]]}, "properties": {"名称": "P1"}}""")
        assertEquals("unsaved", (run(Workspace.ONTO_LINE, """{"layer": "化探样", "to": "剖面线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.ONTO_LINE, """{"layer": "剖面线", "to": "剖面线"}""") as Outcome.Failed).code)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.ONTO_LINE, """{"layer": "化探样", "to": "化探样"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_AREA, (run(Workspace.ONTO_LINE, """{"layer": "化探样", "to": "空线"}""") as Outcome.Failed).code)

        run(Workspace.ONTO_LINE, """{"layer": "化探样", "to": "剖面线", "language": "zh"}""")
        val points = output(run(Workspace.FEATURES, """{"layer": "化探样_onto"}""")).getValue("features").jsonArray.map { it.jsonObject }
        fun named(id: String) = points.single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == id }
        val a = named("A")
        val values = a.getValue("properties").jsonObject
        assertEquals(111.0, values.getValue("离线距离_米").jsonPrimitive.double, 2.0, "a thousandth of a degree north")
        assertEquals(958.0, values.getValue("沿线距离_米").jsonPrimitive.double, 5.0, "a hundredth of a degree east at 30.6")
        assertEquals("左", values.getValue("在线的哪边").jsonPrimitive.content)
        assertEquals("P1", values.getValue("剖面线_名称").jsonPrimitive.content)
        val at = a.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        assertEquals(114.31, at[0], 1e-5)
        assertEquals(30.6, at[1], 1e-5, "on the line")
        assertEquals("右", named("B").getValue("properties").jsonObject.getValue("在线的哪边").jsonPrimitive.content)
    }

    @Test
    fun aLineIsCutAtEachVertexAndEachPieceKnowsWhichWayItRuns() {
        fun p(x: Double, y: Double) = doubleArrayOf(x, y)
        val lines = listOf(listOf(p(0.0, 0.0), p(1.0, 0.0), p(1.0, 0.0), p(1.0, 1.0)), listOf(p(5.0, 5.0)), listOf(p(2.0, 2.0), p(3.0, 2.0)))
        assertEquals(listOf(0 to 0, 0 to 2, 2 to 0), segmentsOf(lines), "a segment going nowhere is left out")
        assertEquals(0.0, bearingOf(p(114.0, 30.0), p(114.0, 30.1)), 0.01)
        assertEquals(90.0, bearingOf(p(0.0, 0.0), p(0.1, 0.0)), 0.01)
        assertEquals(180.0, bearingOf(p(114.0, 30.1), p(114.0, 30.0)), 0.01)
        assertEquals(270.0, bearingOf(p(0.1, 0.0), p(0.0, 0.0)), 0.01)
        assertEquals(listOf("线段序号", "方位角_度2", "长度_米"), segmentFields("zh", listOf("方位角_度")))
    }

    @Test
    fun eachSegmentOfALayerBecomesALineWithItsBearingAndLength() {
        run(Workspace.CREATE, """{"name": "拆成线段", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "构造线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "构造线"}""")
        run(Editing.ADD, """{"layer": "构造线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.3, 30.61], [114.31, 30.61]]}, "properties": {"名称": "L1"}}""")
        assertEquals("unsaved", (run(Workspace.SEGMENTS, """{"layer": "构造线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.SEGMENTS, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SEGMENTS, """{"layer": "空线"}""") as Outcome.Failed).code)

        run(Workspace.SEGMENTS, """{"layer": "构造线", "language": "zh"}""")
        val lines = output(run(Workspace.FEATURES, """{"layer": "构造线_segments"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(2, lines.size)
        val values = lines.map { it.getValue("properties").jsonObject }.sortedBy { it.getValue("线段序号").jsonPrimitive.int }
        assertEquals(listOf("L1", "L1"), values.map { it.getValue("名称").jsonPrimitive.content })
        assertEquals(0.0, values[0].getValue("方位角_度").jsonPrimitive.double, 0.01, "north")
        assertEquals(90.0, values[1].getValue("方位角_度").jsonPrimitive.double, 0.1, "about east")
        assertEquals(1109.0, values[0].getValue("长度_米").jsonPrimitive.double, 5.0, "a hundredth of a degree of latitude")
        val first = lines.single { it.getValue("properties").jsonObject.getValue("线段序号").jsonPrimitive.int == 1 }
        assertEquals("LineString", first.getValue("geometry").jsonObject.getValue("type").jsonPrimitive.content)
    }

    @Test
    fun twoSegmentsMeetAtOnePlaceOrNone() {
        fun p(x: Double, y: Double) = doubleArrayOf(x, y)
        assertEquals(listOf(1.0, 1.0), crossing(p(0.0, 0.0), p(2.0, 2.0), p(0.0, 2.0), p(2.0, 0.0))?.toList())
        assertEquals(listOf(1.0, 0.0), crossing(p(0.0, 0.0), p(1.0, 0.0), p(1.0, 0.0), p(1.0, 1.0))?.toList(), "touching at an end")
        assertNull(crossing(p(0.0, 0.0), p(1.0, 0.0), p(0.0, 1.0), p(1.0, 1.0)), "side by side")
        assertNull(crossing(p(0.0, 0.0), p(2.0, 0.0), p(1.0, 0.0), p(3.0, 0.0)), "along each other")
        assertNull(crossing(p(0.0, 0.0), p(1.0, 1.0), p(3.0, 0.0), p(2.0, 1.0)), "would meet further on")
        val once = crossingsOf(listOf(listOf(p(0.0, 0.0), p(1.0, 1.0), p(2.0, 0.0))), listOf(listOf(p(1.0, 0.0), p(1.0, 2.0))))
        assertEquals(listOf(listOf(1.0, 1.0)), once.map { it.toList() }, "at a vertex, found on two segments, once")
    }

    @Test
    fun whereTheLinesOfTwoLayersCrossIsMadeAPointWithTheValuesOfBoth() {
        run(Workspace.CREATE, """{"name": "线交点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "界线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "远线", "language": "zh", "template": "field-line"}""")
        for (l in listOf("断层", "界线", "远线")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.62]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.615], [114.32, 30.615]]}, "properties": {"名称": "F2"}}""")
        run(Editing.ADD, """{"layer": "界线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.62], [114.32, 30.6]]}, "properties": {"名称": "C1"}}""")
        run(Editing.ADD, """{"layer": "远线", "geometry": {"type": "LineString", "coordinates": [[115.3, 31.6], [115.32, 31.6]]}, "properties": {"名称": "Y"}}""")
        assertEquals("unsaved", (run(Workspace.CROSSINGS, """{"layer": "断层", "with": "界线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.CROSSINGS, """{"layer": "断层", "with": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_CROSSING, (run(Workspace.CROSSINGS, """{"layer": "断层", "with": "远线"}""") as Outcome.Failed).code)

        run(Workspace.CROSSINGS, """{"layer": "断层", "with": "界线"}""")
        val points = output(run(Workspace.FEATURES, """{"layer": "断层_crossings"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val values = points.map { it.getValue("properties").jsonObject }
        assertEquals(setOf("F1" to "C1", "F2" to "C1"), values.map { it.getValue("名称").jsonPrimitive.content to it.getValue("界线_名称").jsonPrimitive.content }.toSet())
        val f1 = points.single { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content == "F1" }
        val at = f1.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        assertEquals(114.31, at[0], 1e-9)
        assertEquals(30.61, at[1], 1e-9)

        run(Workspace.CROSSINGS, """{"layer": "断层", "name": "断层自交"}""")
        val own = output(run(Workspace.FEATURES, """{"layer": "断层自交"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("F1" to "F2"), own.map { it.getValue("名称").jsonPrimitive.content to it.getValue("断层_名称").jsonPrimitive.content }, "each pair once")
    }

    @Test
    fun theDistanceToAFeatureIsToItsNearestPlace() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        val p = doubleArrayOf(0.0, 0.0)
        assertEquals(5.0, distanceTo(p, g("""{"type": "MultiPoint", "coordinates": [[3, 4], [6, 8]]}""")))
        assertEquals(2.0, distanceTo(p, g("""{"type": "LineString", "coordinates": [[-5, 2], [5, 2]]}""")), "to the middle of a segment")
        assertEquals(5.0, distanceTo(p, g("""{"type": "LineString", "coordinates": [[3, 4], [9, 4]]}""")), "to its end")
        val square = """{"type": "Polygon", "coordinates": [[[-1, -1], [1, -1], [1, 1], [-1, 1], [-1, -1]]]}"""
        assertEquals(0.0, distanceTo(p, g(square)), "within")
        assertEquals(2.0, distanceTo(doubleArrayOf(3.0, 0.0), g(square)), "to the edge from outside")
        assertNull(distanceTo(p, g("""{"type": "LineString", "coordinates": []}""")))

        assertEquals(listOf(3.0, 4.0), closestOn(p, g("""{"type": "MultiPoint", "coordinates": [[3, 4], [6, 8]]}"""))?.toList())
        assertEquals(listOf(0.0, 2.0), closestOn(p, g("""{"type": "LineString", "coordinates": [[-5, 2], [5, 2]]}"""))?.toList())
        assertEquals(listOf(3.0, 4.0), closestOn(p, g("""{"type": "LineString", "coordinates": [[3, 4], [9, 4]]}"""))?.toList())
        assertEquals(listOf(0.0, 0.0), closestOn(p, g(square))?.toList(), "within: the point itself")
        assertEquals(listOf(1.0, 0.0), closestOn(doubleArrayOf(3.0, 0.0), g(square))?.toList(), "on the edge from outside")
        assertNull(closestOn(p, g("""{"type": "LineString", "coordinates": []}""")))
    }

    @Test
    fun onlyThePointsWithinADistanceAreKept() {
        run(Workspace.CREATE, """{"name": "按距离留点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "样品", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        for (l in listOf("样品", "断层")) run(Editing.START, """{"layer": "$l"}""")
        // A fault running north; 0.001 degrees of longitude is about 96 metres at 30.6 degrees north.
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.5], [114.3, 30.7]]}, "properties": {"名称": "F1"}}""")
        for ((n, x) in listOf("近" to "114.3004", "中" to "114.302", "远" to "114.31")) {
            run(Editing.ADD, """{"layer": "样品", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"点名": "$n"}}""")
        }
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.NEAREST, """{"layer": "样品", "to": "断层", "within": 0}""") as Outcome.Failed).code)
        assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.NEAREST, """{"layer": "样品", "to": "断层", "within": 100001}""") as Outcome.Failed).code)
        assertEquals(Workspace.NONE_WITHIN, (run(Workspace.NEAREST, """{"layer": "样品", "to": "断层", "within": 10}""") as Outcome.Failed).code)

        val made = output(run(Workspace.NEAREST, """{"layer": "样品", "to": "断层", "within": 250, "language": "zh"}"""))
        assertEquals(1, made.getValue("left_out").jsonPrimitive.int, "the one about 960 m away")
        val kept = output(run(Workspace.FEATURES, """{"layer": "样品_nearest"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(listOf("近", "中"), kept)

        val lines = output(run(Workspace.NEAREST, """{"layer": "样品", "to": "断层", "within": 100, "lines": true, "name": "连线"}"""))
        assertEquals(2, lines.getValue("left_out").jsonPrimitive.int)
        assertEquals(1, output(run(Workspace.FEATURES, """{"layer": "连线"}""")).getValue("features").jsonArray.size)
        assertEquals(0, output(run(Workspace.NEAREST, """{"layer": "样品", "to": "断层", "name": "全部"}""")).getValue("left_out").jsonPrimitive.int)
    }

    @Test
    fun eachPointGetsTheDistanceToTheNearestFeatureOfAnotherLayer() {
        run(Workspace.CREATE, """{"name": "最近距离", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        for (l in listOf("野外点", "断层")) run(Editing.START, """{"layer": "$l"}""")
        // Two faults running north, 0.02 degrees of longitude apart; 0.001 degrees is about 96 metres at 30.6 degrees north.
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.5], [114.3, 30.7]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.32, 30.5], [114.32, 30.7]]}, "properties": {"名称": "F2"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.308, 30.6]}, "properties": {"点名": "D1"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.318, 30.6]}, "properties": {"点名": "D2"}}""")
        assertEquals("unsaved", (run(Workspace.NEAREST, """{"layer": "野外点", "to": "断层"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.NEAREST, """{"layer": "断层", "to": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_AREA, (run(Workspace.NEAREST, """{"layer": "野外点", "to": "空线"}""") as Outcome.Failed).code)

        run(Workspace.NEAREST, """{"layer": "野外点", "to": "断层", "field": "名称", "language": "zh"}""")
        val near = output(run(Workspace.FEATURES, """{"layer": "野外点_nearest"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("D1", "D2"), near.map { it.getValue("点名").jsonPrimitive.content })
        assertEquals(listOf("F1", "F2"), near.map { it.getValue("最近_名称").jsonPrimitive.content }, "each to the fault nearer it")
        val metres = near.map { it.getValue("最近距离_米").jsonPrimitive.double }
        assertTrue(abs(metres[0] - 767.0) < 10, "about 767 metres: ${metres[0]}")
        assertTrue(abs(metres[1] - 192.0) < 5, "about 192 metres: ${metres[1]}")

        run(Workspace.NEAREST, """{"layer": "野外点", "to": "野外点", "language": "en", "name": "相邻"}""")
        val between = output(run(Workspace.FEATURES, """{"layer": "相邻"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("nearest_m").jsonPrimitive.double }
        assertTrue(between.all { abs(it - 959.0) < 10 }, "to the other point, not itself: $between")

        val links = output(run(Workspace.NEAREST, """{"layer": "野外点", "to": "断层", "field": "名称", "lines": true, "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_nearest_lines" }
        assertEquals("LINESTRING", links.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of lines when asked")
        val drawn = output(run(Workspace.FEATURES, """{"layer": "野外点_nearest_lines"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf("F1", "F2"), drawn.map { it.getValue("properties").jsonObject.getValue("最近_名称").jsonPrimitive.content })
        val ends = drawn.map { f -> f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { c -> c.jsonArray.map { it.jsonPrimitive.double } } }
        assertTrue(abs(ends[0][0][0] - 114.308) < 1e-6 && abs(ends[0][1][0] - 114.3) < 1e-5, "from D1 to F1: ${ends[0]}")
        assertTrue(abs(ends[1][0][0] - 114.318) < 1e-6 && abs(ends[1][1][0] - 114.32) < 1e-5, "from D2 to F2: ${ends[1]}")
        assertTrue(ends.all { e -> abs(e[1][1] - 30.6) < 1e-4 }, "straight across to the fault: $ends")
    }

    @Test
    fun aGridLinesUpOnWholeSquaresAndCoversTheBox() {
        val cells = gridCells(-480.0, -555.0, 480.0, 555.0, 500.0)
        assertEquals(8, cells.size, "two columns from -500, four rows down from 1000")
        assertEquals(listOf(1.0, 1.0, -500.0, 500.0), cells.first().toList())
        assertEquals(listOf(4.0, 2.0, 0.0, -1000.0), cells.last().toList())
        assertEquals(1, gridCells(10.0, 10.0, 10.0, 10.0, 100.0).size, "a point still gets a square")
        assertFailsWith<TooManyCells> { gridCells(0.0, 0.0, 1_000_000.0, 1_000_000.0, 1.0) }
    }

    @Test
    fun aGridOfSquaresOrTheirCentresIsLaidOverALayer() {
        run(Workspace.CREATE, """{"name": "网格", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "工作区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空区", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "工作区"}""")
        val corners = listOf(listOf(114.3, 30.6), listOf(114.31, 30.6), listOf(114.31, 30.61), listOf(114.3, 30.61))
        run(Editing.ADD, """{"layer": "工作区", "geometry": {"type": "Polygon", "coordinates": [${(corners + listOf(corners.first())).joinToString(prefix = "[", postfix = "]")}]}, "properties": {"名称": "甲"}}""")
        assertEquals("unsaved", (run(Workspace.GRID, """{"layer": "工作区", "metres": 500}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_BUFFER, (run(Workspace.GRID, """{"layer": "空区", "metres": 500}""") as Outcome.Failed).code)
        assertEquals(Workspace.TOO_MANY_CELLS, (run(Workspace.GRID, """{"layer": "工作区", "metres": 1}""") as Outcome.Failed).code)

        val made = output(run(Workspace.GRID, """{"layer": "工作区", "metres": 500, "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "工作区_grid" }
        assertEquals("POLYGON", made.getValue("geometry").jsonPrimitive.content.uppercase())
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content, "in the layer's CRS")
        val squares = output(run(Workspace.FEATURES, """{"layer": "工作区_grid"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertTrue(squares.size in 4..12, "about a kilometre each way in squares of 500 metres: ${squares.size}")
        assertEquals(1 to 1, squares.first().getValue("properties").jsonObject.let { it.getValue("行").jsonPrimitive.int to it.getValue("列").jsonPrimitive.int })
        for (c in corners) {
            val inward = doubleArrayOf(c[0] + (114.305 - c[0]) * 0.01, c[1] + (30.605 - c[1]) * 0.01)
            assertEquals(1, squares.count { inArea(inward, it.getValue("geometry").jsonObject) }, "each corner of the area in one square")
        }

        run(Workspace.GRID, """{"layer": "工作区", "metres": 500, "points": true, "language": "en", "name": "中心点"}""")
        val centres = output(run(Workspace.FEATURES, """{"layer": "中心点"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(squares.size, centres.size)
        assertEquals("Point", centres.first().getValue("geometry").jsonObject.getValue("type").jsonPrimitive.content)
        assertEquals(1, centres.first().getValue("properties").jsonObject.getValue("column").jsonPrimitive.int)
    }

    @Test
    fun onlyTheSquaresThatTouchAFeatureCanBeKept() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        fun cell(west: Double, south: Double) = doubleArrayOf(1.0, 1.0, west, south)
        val triangle = g("""{"type": "Polygon", "coordinates": [[[0, 0], [30, 0], [0, 30], [0, 0]]]}""")
        assertEquals(listOf(true, false, false), touchingCells(listOf(cell(10.0, 10.0), cell(20.0, 20.0), cell(40.0, 0.0)), 10.0, listOf(triangle)))
        val crossing = g("""{"type": "LineString", "coordinates": [[-5, 75], [25, 75]]}""")
        assertEquals(listOf(true, true, false), touchingCells(listOf(cell(0.0, 70.0), cell(10.0, 70.0), cell(0.0, 80.0)), 10.0, listOf(crossing)), "a line through, no vertex in it")
        val point = g("""{"type": "Point", "coordinates": [55, 55]}""")
        assertEquals(listOf(true, false), touchingCells(listOf(cell(50.0, 50.0), cell(60.0, 50.0)), 10.0, listOf(point)))
        val holed = g("""{"type": "Polygon", "coordinates": [[[100, 100], [140, 100], [140, 140], [100, 140], [100, 100]], [[105, 105], [135, 105], [135, 135], [105, 135], [105, 105]]]}""")
        assertEquals(listOf(true, false), touchingCells(listOf(cell(100.0, 100.0), cell(115.0, 115.0)), 10.0, listOf(holed)), "wholly in the hole touches nothing")
        assertEquals(listOf(false), touchingCells(listOf(cell(0.0, 0.0)), 10.0, listOf(null)))

        run(Workspace.CREATE, """{"name": "碰到的格子", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        // About two kilometres each way, corner to corner.
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.62]]}, "properties": {"名称": "L1"}}""")
        run(Editing.SAVE_ALL)
        run(Workspace.GRID, """{"layer": "路线", "metres": 500, "name": "全部", "language": "zh"}""")
        run(Workspace.GRID, """{"layer": "路线", "metres": 500, "touching": true, "name": "碰到的", "language": "zh"}""")
        val all = output(run(Workspace.FEATURES, """{"layer": "全部"}""")).getValue("features").jsonArray.size
        val touching = output(run(Workspace.FEATURES, """{"layer": "碰到的"}""")).getValue("features").jsonArray.size
        assertTrue(touching in 4 until all, "only the squares along the diagonal: $touching of $all")
    }

    @Test
    fun theConvexHullOfTheFeaturesIsMadeForAllOrForEachValueOfAField() {
        run(Workspace.CREATE, """{"name": "凸包", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        val samples = listOf(
            "114.3, 30.6" to "花岗岩", "114.32, 30.6" to "花岗岩", "114.31, 30.62" to "花岗岩", "114.31, 30.605" to "花岗岩",
            "114.4, 30.6" to "灰岩", "114.41, 30.61" to "灰岩", "114.42, 30.62" to "灰岩",
            "114.5, 30.5" to "",
        )
        for ((i, s) in samples.withIndex()) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [${s.first}]}, "properties": {"点名": "D$i", "岩性": "${s.second}"}}""")
        }
        assertEquals("unsaved", (run(Workspace.HULL, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.HULL, """{"layer": "空点"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.HULL, """{"layer": "野外点", "by": "岩性", "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_hull" }
        assertEquals("POLYGON", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val hulls = output(run(Workspace.FEATURES, """{"layer": "野外点_hull"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf("花岗岩" to 4), hulls.map { h -> h.getValue("properties").jsonObject.let { it.getValue("岩性").jsonPrimitive.content to it.getValue("要素数").jsonPrimitive.int } },
            "the points on a line and the lone point span no area")
        val ring = hulls.single().getValue("geometry").jsonObject.getValue("coordinates").jsonArray.single().jsonArray
            .map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(listOf(listOf(114.3, 30.6), listOf(114.32, 30.6), listOf(114.31, 30.62), listOf(114.3, 30.6)), ring, "the point inside is no corner")

        run(Workspace.HULL, """{"layer": "野外点", "language": "en", "name": "全部"}""")
        val all = output(run(Workspace.FEATURES, """{"layer": "全部"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(8, all.getValue("properties").jsonObject.getValue("features").jsonPrimitive.int, "one for all")
    }

    @Test
    fun eachVertexOfTheLinesAndAreasIsMadeAPointNumberedAlongItsFeature() {
        run(Workspace.CREATE, """{"name": "折点转点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "地块", "name": "vertex", "type": "string"}""")
        for (l in listOf("路线", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.6], [114.31, 30.61]]}, "properties": {"名称": "L1"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.32, 30.6], [114.32, 30.62], [114.3, 30.6]]]}, "properties": {"名称": "甲", "vertex": "旧"}}""")
        assertEquals("unsaved", (run(Workspace.VERTICES, """{"layer": "路线"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.VERTICES, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.VERTICES, """{"layer": "空线"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.VERTICES, """{"layer": "路线", "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "路线_vertices" }
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val points = output(run(Workspace.FEATURES, """{"layer": "路线_vertices"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf(1, 2, 3), points.map { it.getValue("properties").jsonObject.getValue("折点序号").jsonPrimitive.int })
        assertEquals(listOf("L1"), points.map { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }.distinct(), "its values kept")
        assertEquals(
            listOf(listOf(114.3, 30.6), listOf(114.31, 30.6), listOf(114.31, 30.61)),
            points.map { f -> f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double } },
        )

        run(Workspace.VERTICES, """{"layer": "地块", "language": "en"}""")
        val corners = output(run(Workspace.FEATURES, """{"layer": "地块_vertices"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf(1, 2, 3), corners.map { it.getValue("vertex2").jsonPrimitive.int }, "the closing point left out; the field taken, so numbered")
        assertEquals("旧", corners.first().getValue("vertex").jsonPrimitive.content)
    }

    @Test
    fun thePointsWithinEachAreaAreCountedForEachValueOfAField() {
        assertEquals(listOf("岩性_砂岩", "岩性_空值", "岩性_a b"), countByFields("岩性", listOf("砂岩", null, "a\n b"), "zh", emptyList()))
        assertEquals(listOf("岩性_no value"), countByFields("岩性", listOf(null), "en", emptyList()))
        assertEquals(listOf("岩性_砂岩2"), countByFields("岩性", listOf("砂岩"), "zh", listOf("岩性_砂岩")), "numbered when taken")

        run(Workspace.CREATE, """{"name": "分类计数", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "岩性", "type": "string"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        for (l in listOf("采样点", "地块")) run(Editing.START, """{"layer": "$l"}""")
        val holed = "[[[114.3, 30.6], [114.32, 30.6], [114.32, 30.62], [114.3, 30.62], [114.3, 30.6]], " +
            "[[114.305, 30.605], [114.31, 30.605], [114.31, 30.61], [114.305, 30.61], [114.305, 30.605]]]"
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": $holed}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "乙"}}""")
        for ((xy, rock) in listOf(
            "114.301, 30.601" to "\"花岗岩\"", "114.315, 30.615" to "\"砂岩\"", "114.316, 30.616" to "null",
            "114.307, 30.607" to "\"花岗岩\"", "114.405, 30.605" to "\"花岗岩\"", "114.5, 30.5" to "\"砂岩\"",
        )) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"岩性": $rock}}""")
        }
        assertEquals("unsaved", (run(Workspace.COUNT_BY, """{"layer": "地块", "points": "采样点", "field": "岩性"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.COUNT_BY, """{"layer": "地块", "points": "采样点", "field": "品位"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.COUNT_BY, """{"layer": "采样点", "points": "采样点", "field": "岩性"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.COUNT_BY, """{"layer": "地块", "points": "地块", "field": "名称"}""") as Outcome.Failed).code)

        run(Workspace.COUNT_BY, """{"layer": "地块", "points": "采样点", "field": "岩性", "language": "zh"}""")
        val areas = output(run(Workspace.FEATURES, """{"layer": "地块_by_岩性"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("甲", "乙"), areas.map { it.getValue("名称").jsonPrimitive.content })
        fun counts(area: JsonObject) = listOf("岩性_砂岩", "岩性_花岗岩", "岩性_空值").map { area.getValue(it).jsonPrimitive.int }
        assertEquals(listOf(1, 1, 1), counts(areas[0]), "the 花岗岩 in the hole not counted; the one with no value counted as 空值")
        assertEquals(listOf(0, 1, 0), counts(areas[1]))
    }

    @Test
    fun theDensityOfPointsInEachAreaIsWorkedOut() {
        assertEquals(1.5, pointDensity(3, 2e6))
        assertEquals(0.33, pointDensity(1, 3e6))
        assertEquals(null, pointDensity(1, 0.0))
        assertEquals(listOf("点数2", "面积_平方公里", "点密度_每平方公里"), densityFields("zh", listOf("点数")))

        run(Workspace.CREATE, """{"name": "点密度", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        for (l in listOf("采样点", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "乙"}}""")
        for (xy in listOf("114.401, 30.601", "114.405, 30.605", "114.5, 30.5")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {}}""")
        }
        assertEquals("unsaved", (run(Workspace.DENSITY, """{"layer": "地块", "points": "采样点"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.DENSITY, """{"layer": "采样点", "points": "采样点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.DENSITY, """{"layer": "地块", "points": "地块"}""") as Outcome.Failed).code)

        run(Workspace.DENSITY, """{"layer": "地块", "points": "采样点", "language": "zh"}""")
        val area = output(run(Workspace.FEATURES, """{"layer": "地块_density"}""")).getValue("features").jsonArray
            .single().jsonObject.getValue("properties").jsonObject
        assertEquals("乙", area.getValue("名称").jsonPrimitive.content)
        assertEquals(2, area.getValue("点数").jsonPrimitive.int, "the point outside not counted")
        val size = area.getValue("面积_平方公里").jsonPrimitive.double
        assertEquals(1.0641, size, 0.005, "a hundredth of a degree square at 30.6 degrees north")
        assertEquals(pointDensity(2, size * 1e6), area.getValue("点密度_每平方公里").jsonPrimitive.double)
    }

    @Test
    fun aFieldOfSamplePointsIsWeighedByInverseDistanceOntoOtherPoints() {
        val two = listOf(Triple(0.0, 0.0, 10.0), Triple(10.0, 0.0, 20.0))
        assertEquals(15.0, idw(two, 5.0, 0.0, 2.0)!!, 1e-9)
        assertEquals(11.0, idw(two, 2.5, 0.0, 2.0)!!, 1e-9, "three times as near weighs nine times as much")
        assertEquals(10.0, idw(two, 0.0, 0.0, 2.0)!!, 1e-9, "on a sample, its value")
        assertEquals(20.0, idw(listOf(Triple(0.0, 0.0, 10.0), Triple(0.0, 0.0, 30.0), Triple(5.0, 0.0, 99.0)), 0.0, 0.0, 2.0)!!, 1e-9)
        assertEquals(null, idw(emptyList(), 0.0, 0.0, 2.0))
        assertEquals("插值_品位", idwField("品位", "zh"))

        run(Workspace.CREATE, """{"name": "插值", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "格点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "品位", "type": "real"}""")
        for (l in listOf("采样点", "格点")) run(Editing.START, """{"layer": "$l"}""")
        for ((xy, grade) in listOf("114.40, 30.60" to "10", "114.41, 30.60" to "20", "114.30, 30.60" to "null")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"品位": $grade}}""")
        }
        for ((n, xy) in listOf("中" to "114.405, 30.60", "上" to "114.40, 30.60")) {
            run(Editing.ADD, """{"layer": "格点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n"}}""")
        }
        assertEquals("unsaved", (run(Workspace.IDW, """{"layer": "格点", "samples": "采样点", "field": "品位"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.IDW, """{"layer": "格点", "samples": "采样点", "field": "岩性2"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.IDW, """{"layer": "断层", "samples": "采样点", "field": "品位"}""") as Outcome.Failed).code)

        run(Workspace.IDW, """{"layer": "格点", "samples": "采样点", "field": "品位", "language": "zh"}""")
        val points = output(run(Workspace.FEATURES, """{"layer": "格点_idw"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }.associateBy { it.getValue("点名").jsonPrimitive.content }
        // Halfway between the two, the one with no grade left out; on a sample, its grade.
        assertEquals(15.0, points.getValue("中").getValue("插值_品位").jsonPrimitive.double, 0.01)
        assertEquals(10.0, points.getValue("上").getValue("插值_品位").jsonPrimitive.double, 1e-6)
    }

    @Test
    fun howThicklyPointsLieRoundOtherPointsIsWorkedOutByAKernel() {
        val one = listOf(0.0 to 0.0)
        assertEquals(3 / kotlin.math.PI, kernelDensity(one, 0.0, 0.0, 1000.0), 1e-9, "one point over a square kilometre and a bit")
        assertEquals(3 / kotlin.math.PI * 0.5625, kernelDensity(one, 500.0, 0.0, 1000.0), 1e-9)
        assertEquals(0.0, kernelDensity(one, 1000.0, 0.0, 1000.0), "none at the radius")
        assertEquals(12 / kotlin.math.PI, kernelDensity(one, 0.0, 0.0, 500.0), 1e-9, "half the radius, four times as thick")
        assertEquals("核密度_每平方公里", kernelField("zh"))

        run(Workspace.CREATE, """{"name": "核密度", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "露头点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "格点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        for (l in listOf("露头点", "格点")) run(Editing.START, """{"layer": "$l"}""")
        for (xy in listOf("114.40, 30.60", "114.40, 30.60", "114.60, 30.60")) {
            run(Editing.ADD, """{"layer": "露头点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {}}""")
        }
        for ((n, xy) in listOf("上" to "114.40, 30.60", "远" to "114.50, 30.60")) {
            run(Editing.ADD, """{"layer": "格点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n"}}""")
        }
        assertEquals("unsaved", (run(Workspace.KERNEL_DENSITY, """{"layer": "格点", "points": "露头点", "metres": 1000}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.KERNEL_DENSITY, """{"layer": "断层", "points": "露头点", "metres": 1000}""") as Outcome.Failed).code)

        run(Workspace.KERNEL_DENSITY, """{"layer": "格点", "points": "露头点", "metres": 1000, "language": "zh"}""")
        val points = output(run(Workspace.FEATURES, """{"layer": "格点_kde"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }.associateBy { it.getValue("点名").jsonPrimitive.content }
        // Two outcrops right there; the one ten kilometres east is beyond the radius of both.
        assertEquals(1.91, points.getValue("上").getValue("核密度_每平方公里").jsonPrimitive.double, 0.001)
        assertEquals(0.0, points.getValue("远").getValue("核密度_每平方公里").jsonPrimitive.double)
    }

    @Test
    fun howThicklyLinesCutTheGroundRoundPointsIsWorkedOut() {
        assertEquals(2000.0, lengthWithin(-2000.0, 0.0, 2000.0, 0.0, 0.0, 0.0, 1000.0), 1e-9, "straight through")
        assertEquals(500.0, lengthWithin(0.0, 0.0, 500.0, 0.0, 0.0, 0.0, 1000.0), 1e-9, "all inside")
        assertEquals(0.0, lengthWithin(-2000.0, 1500.0, 2000.0, 1500.0, 0.0, 0.0, 1000.0), "a miss")
        assertEquals(2 * sqrt(1000.0 * 1000 - 600.0 * 600), lengthWithin(-2000.0, 600.0, 2000.0, 600.0, 0.0, 0.0, 1000.0), 1e-9, "a chord")
        val across = listOf(listOf(doubleArrayOf(-2000.0, 0.0), doubleArrayOf(0.0, 0.0), doubleArrayOf(2000.0, 0.0)))
        assertEquals(2 / kotlin.math.PI, lineDensity(across, 0.0, 0.0, 1000.0), 1e-9, "two kilometres over π square kilometres")
        assertEquals("线密度_公里每平方公里", lineDensityField("zh"))

        run(Workspace.CREATE, """{"name": "线密度", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "格点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        for (l in listOf("格点", "断层")) run(Editing.START, """{"layer": "$l"}""")
        for ((n, xy) in listOf("上" to "114.40, 30.60", "远" to "114.50, 30.60")) {
            run(Editing.ADD, """{"layer": "格点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n"}}""")
        }
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.40, 30.59], [114.40, 30.61]]}, "properties": {}}""")
        assertEquals("unsaved", (run(Workspace.LINE_DENSITY, """{"layer": "格点", "lines": "断层", "metres": 500}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.LINE_DENSITY, """{"layer": "断层", "lines": "断层", "metres": 500}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.LINE_DENSITY, """{"layer": "格点", "lines": "格点", "metres": 500}""") as Outcome.Failed).code)
        assertEquals(Workspace.BUFFER_DISTANCE, (run(Workspace.LINE_DENSITY, """{"layer": "格点", "lines": "断层", "metres": 0.5}""") as Outcome.Failed).code)

        run(Workspace.LINE_DENSITY, """{"layer": "格点", "lines": "断层", "metres": 500, "language": "zh"}""")
        val points = output(run(Workspace.FEATURES, """{"layer": "格点_line_density"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }.associateBy { it.getValue("点名").jsonPrimitive.content }
        // A fault running north through the point, two kilometres long: a kilometre of it within 500 m, over π / 4 square kilometres.
        assertEquals(4 / kotlin.math.PI, points.getValue("上").getValue("线密度_公里每平方公里").jsonPrimitive.double, 0.002)
        assertEquals(0.0, points.getValue("远").getValue("线密度_公里每平方公里").jsonPrimitive.double)
    }

    @Test
    fun theDistanceAndAzimuthFromPointToPointAreAddedInOrder() {
        assertEquals(0.0, azimuthOf(0.0, 0.0, 0.0, 1.0))
        assertEquals(90.0, azimuthOf(0.0, 0.0, 1.0, 0.0), 1e-9)
        assertEquals(180.0, azimuthOf(0.0, 0.0, 0.0, -1.0), 1e-9)
        assertEquals(270.0, azimuthOf(0.0, 0.0, -1.0, 0.0), 1e-9)
        assertEquals(listOf("序号2", "距上一点_米", "方位角", "累计_米"), pointStepFields("zh", listOf("点名", "序号")))

        run(Workspace.CREATE, """{"name": "导线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        for ((n, xy) in listOf("D3" to "114.40, 30.61", "D1" to "114.40, 30.60", "D2" to "114.41, 30.60")) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n"}}""")
        }
        assertEquals("unsaved", (run(Workspace.POINT_STEPS, """{"layer": "野外点"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.POINT_STEPS, """{"layer": "断层"}""") as Outcome.Failed).code)

        run(Workspace.POINT_STEPS, """{"layer": "野外点", "order": "点名", "language": "zh"}""")
        val steps = output(run(Workspace.FEATURES, """{"layer": "野外点_steps"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }.associateBy { it.getValue("点名").jsonPrimitive.content }
        assertEquals(listOf(1, 2, 3), listOf("D1", "D2", "D3").map { steps.getValue(it).getValue("序号").jsonPrimitive.int })
        assertTrue(steps.getValue("D1")["方位角"].let { it == null || it is JsonNull }, "the first has no azimuth")
        assertEquals(0.0, steps.getValue("D1").getValue("累计_米").jsonPrimitive.double)
        // East to D2, about 960 m; then north-west to D3.
        val east = steps.getValue("D2").getValue("距上一点_米").jsonPrimitive.double
        assertEquals(960.0, east, 10.0)
        assertEquals(90.0, steps.getValue("D2").getValue("方位角").jsonPrimitive.double, 0.5)
        assertTrue(steps.getValue("D3").getValue("方位角").jsonPrimitive.double in 315.0..325.0)
        assertEquals(east + steps.getValue("D3").getValue("距上一点_米").jsonPrimitive.double, steps.getValue("D3").getValue("累计_米").jsonPrimitive.double, 0.02)

        // A run for each value: by 点名, every point starts its own.
        run(Workspace.POINT_STEPS, """{"layer": "野外点", "by": "点名", "name": "各自", "language": "zh"}""")
        val each = output(run(Workspace.FEATURES, """{"layer": "各自"}""")).getValue("features").jsonArray
        assertEquals(setOf(1), each.map { it.jsonObject.getValue("properties").jsonObject.getValue("序号").jsonPrimitive.int }.toSet())
    }

    @Test
    fun eachPointIsJoinedByALineToThePointWhoseFieldMatches() {
        assertEquals("长度_米2", hubLengthField("zh", listOf("长度_米")))
        assertEquals("length_m", hubLengthField("en", listOf("长度_米")))

        run(Workspace.CREATE, """{"name": "连线", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "样品", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "观察点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "样品", "name": "点号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "观察点", "name": "点号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "观察点", "name": "岩性", "type": "string"}""")
        run(Editing.START, """{"layer": "观察点"}""")
        for ((n, xy, rock) in listOf(Triple("D1", "114.41, 30.60", "花岗岩"), Triple("D2", "114.40, 30.61", "灰岩"))) {
            run(Editing.ADD, """{"layer": "观察点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "$n", "点号": "$n", "岩性": "$rock"}}""")
        }
        run(Editing.START, """{"layer": "样品"}""")
        for ((n, k) in listOf("S1" to "D1", "S2" to " D2 ", "S3" to "D9")) {
            run(Editing.ADD, """{"layer": "样品", "geometry": {"type": "Point", "coordinates": [114.40, 30.60]}, "properties": {"点名": "$n", "点号": "$k"}}""")
        }
        val call = """{"layer": "样品", "field": "点号", "other": "观察点", "other_field": "点号", "language": "zh"}"""
        assertEquals("unsaved", (run(Workspace.HUB_LINES, call) as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.HUB_LINES, call.replace("\"观察点\"", "\"断层\"")) as Outcome.Failed).code)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.HUB_LINES, call.replace("\"other_field\": \"点号\"", "\"other_field\": \"样号\"")) as Outcome.Failed).code)
        assertEquals(
            Workspace.NOTHING_TO_SIMPLIFY,
            (run(Workspace.HUB_LINES, call.replace("\"field\": \"点号\"", "\"field\": \"点名\"")) as Outcome.Failed).code,
            "no sample's name is a station's number",
        )

        val about = output(run(Workspace.HUB_LINES, call))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "S3 matches no station")
        val lines = output(run(Workspace.FEATURES, """{"layer": "样品_hub_lines"}""")).getValue("features").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(setOf("S1", "S2"), lines.keys)
        fun props(n: String) = lines.getValue(n).getValue("properties").jsonObject
        fun end(n: String) = lines.getValue(n).getValue("geometry").jsonObject.getValue("coordinates").jsonArray[1].jsonArray.map { it.jsonPrimitive.double }
        assertEquals(listOf(114.41, 30.60), end("S1").map { kotlin.math.round(it * 1e6) / 1e6 })
        assertEquals(listOf(114.40, 30.61), end("S2").map { kotlin.math.round(it * 1e6) / 1e6 }, "matched once trimmed")
        assertEquals("花岗岩", props("S1").getValue("观察点_岩性").jsonPrimitive.content)
        assertEquals("灰岩", props("S2").getValue("观察点_岩性").jsonPrimitive.content)
        assertEquals(null, props("S1")["观察点_点号"], "the key of the other layer is not copied")
        assertEquals(960.0, props("S1").getValue("长度_米").jsonPrimitive.double, 10.0)
        assertEquals(1109.0, props("S2").getValue("长度_米").jsonPrimitive.double, 10.0)
    }

    @Test
    fun someFeaturesAreTakenAtRandom() {
        val picked = pickAtRandom(10, 3, 7L)
        assertEquals(3, picked.size)
        assertEquals(picked.sorted(), picked, "in the order they come")
        assertEquals(3, picked.toSet().size)
        assertEquals(picked, pickAtRandom(10, 3, 7L), "the same seed takes the same ones")
        assertEquals(listOf(0, 1), pickAtRandom(2, 5, null), "all of them when there are no more")

        run(Workspace.CREATE, """{"name": "抽检", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空的", "language": "zh"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for (i in 1..5) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "S$i"}}""")
        }
        assertEquals("unsaved", (run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 2}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.RANDOM_SUBSET, """{"layer": "空的", "count": 2}""") as Outcome.Failed).code)
        assertEquals(Workspace.OUT_OF_RANGE, (run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 0}""") as Outcome.Failed).code)

        fun names(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(2, output(run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 2, "seed": 3}""")).getValue("taken").jsonPrimitive.int)
        run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 2, "seed": 3, "name": "再抽"}""")
        val first = names("采样点_subset")
        assertEquals(2, first.size)
        assertTrue(first.all { it in listOf("S1", "S2", "S3", "S4", "S5") })
        assertEquals(first, names("再抽"), "the same seed takes the same ones")
        assertEquals(5, output(run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 99, "name": "全部"}""")).getValue("taken").jsonPrimitive.int)
        assertEquals(listOf("S1", "S2", "S3", "S4", "S5"), names("全部"))
    }

    @Test
    fun someFeaturesOfEachValueOfAFieldAreTakenAtRandom() {
        run(Workspace.CREATE, """{"name": "分层抽检", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "岩性", "type": "string"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((n, rock) in listOf("S1" to "砂岩", "S2" to "砂岩", "S3" to "砂岩", "S4" to "砂岩", "S5" to "页岩", "S6" to "页岩", "S7" to "灰岩", "S8" to null)) {
            val value = rock?.let { "\"$it\"" } ?: "null"
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "岩性": $value}}""")
        }
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 2, "by": "年代"}""") as Outcome.Failed).code)

        assertEquals(6, output(run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 2, "seed": 5, "by": "岩性"}""")).getValue("taken").jsonPrimitive.int)
        val taken = output(run(Workspace.FEATURES, """{"layer": "采样点_subset"}""")).getValue("features").jsonArray.map {
            val p = it.jsonObject.getValue("properties").jsonObject
            p.getValue("点名").jsonPrimitive.content to (p["岩性"] as? JsonPrimitive)?.contentOrNull
        }
        assertEquals(taken.sortedBy { it.first.drop(1).toInt() }, taken, "in the order they were added")
        assertEquals(2, taken.count { it.second == "砂岩" }, "two of the four sandstones")
        assertEquals(listOf("S5", "S6", "S7", "S8"), taken.filter { it.second != "砂岩" }.map { it.first }, "all of the others, one with no value too")
        run(Workspace.RANDOM_SUBSET, """{"layer": "采样点", "count": 2, "seed": 5, "by": "岩性", "name": "再抽"}""")
        val again = output(run(Workspace.FEATURES, """{"layer": "再抽"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(taken.map { it.first }, again, "the same seed takes the same ones")
    }

    @Test
    fun aPointIsPlacedAtTheBearingAndDistanceInItsFields() {
        run(Workspace.CREATE, """{"name": "推点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "观察点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Workspace.FIELD_ADD, """{"layer": "观察点", "name": "方位", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "观察点", "name": "距离", "type": "string"}""")
        run(Editing.START, """{"layer": "观察点"}""")
        for ((n, b, d) in listOf(Triple("A", "90", "\"200\""), Triple("B", "225", "\" 100 \""), Triple("C", "45", "\"远\""), Triple("D", "null", "\"10\""), Triple("E", "0", "\"-5\""))) {
            run(Editing.ADD, """{"layer": "观察点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "方位": $b, "距离": $d}}""")
        }
        val call = """{"layer": "观察点", "bearing": "方位", "distance": "距离"}"""
        assertEquals("unsaved", (run(Workspace.BEARING_POINTS, call) as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.BEARING_POINTS, """{"layer": "观察点", "bearing": "倾向", "distance": "距离"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.BEARING_POINTS, """{"layer": "路线", "bearing": "名称", "distance": "名称"}""") as Outcome.Failed).code)
        assertEquals(
            Workspace.NOTHING_TO_SIMPLIFY,
            (run(Workspace.BEARING_POINTS, """{"layer": "观察点", "bearing": "点名", "distance": "距离"}""") as Outcome.Failed).code,
            "no name reads as a bearing",
        )

        val about = output(run(Workspace.BEARING_POINTS, call))
        assertEquals(3, about.getValue("left_out").jsonPrimitive.int, "C has no distance, D no bearing, E a distance below 0")
        val points = output(run(Workspace.FEATURES, """{"layer": "观察点_moved"}""")).getValue("features").jsonArray.associate { f ->
            f.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content to
                f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        }
        assertEquals(setOf("A", "B"), points.keys)
        val perDegreeEast = 111_320 * kotlin.math.cos(Math.toRadians(30.6))
        fun east(p: List<Double>) = (p[0] - 114.3) * perDegreeEast
        fun north(p: List<Double>) = (p[1] - 30.6) * 110_860
        assertEquals(200.0, east(points.getValue("A")), 1.0, "200 m east")
        assertEquals(0.0, north(points.getValue("A")), 0.5)
        assertEquals(-100 / sqrt(2.0), east(points.getValue("B")), 1.0, "100 m south-west, the distance read from text")
        assertEquals(-100 / sqrt(2.0), north(points.getValue("B")), 1.0)
    }

    @Test
    fun aPointIsPlacedTheDistanceInItsFieldAlongTheMatchingLine() {
        fun at(d: Double) = placeAlong(listOf(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(10.0, 0.0)), listOf(doubleArrayOf(10.0, 0.0), doubleArrayOf(10.0, 10.0))), d)?.toList()
        assertEquals(listOf(0.0, 0.0), at(0.0))
        assertEquals(listOf(5.0, 0.0), at(5.0))
        assertEquals(listOf(10.0, 5.0), at(15.0), "on into the second part")
        assertEquals(listOf(10.0, 10.0), at(20.0), "the very end")
        assertEquals(null, at(20.5), "past the end")
        assertEquals(null, at(-1.0))

        run(Workspace.CREATE, """{"name": "按里程放点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "剖面线", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "分层", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "剖面线", "name": "剖面号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "分层", "name": "剖面号", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "分层", "name": "斜距", "type": "string"}""")
        run(Editing.START, """{"layer": "剖面线"}""")
        run(Editing.ADD, """{"layer": "剖面线", "geometry": {"type": "LineString", "coordinates": [[114.30, 30.60], [114.31, 30.60]]}, "properties": {"剖面号": "P1"}}""")
        run(Editing.START, """{"layer": "分层"}""")
        for ((n, k, d) in listOf(Triple("L1", "P1", "100"), Triple("L2", " P1 ", "500"), Triple("L3", "P1", "2000"), Triple("L4", "P9", "100"))) {
            run(Editing.ADD, """{"layer": "分层", "geometry": {"type": "Point", "coordinates": [0, 0]}, "properties": {"点名": "$n", "剖面号": "$k", "斜距": "$d"}}""")
        }
        val call = """{"layer": "分层", "field": "剖面号", "distance": "斜距", "lines": "剖面线", "lines_field": "剖面号"}"""
        assertEquals("unsaved", (run(Workspace.LOCATE_ALONG, call) as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.LOCATE_ALONG, call.replace("\"lines\": \"剖面线\"", "\"lines\": \"分层\"")) as Outcome.Failed).code)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.LOCATE_ALONG, call.replace("\"distance\": \"斜距\"", "\"distance\": \"平距\"")) as Outcome.Failed).code)
        assertEquals(
            Workspace.NOTHING_TO_SIMPLIFY,
            (run(Workspace.LOCATE_ALONG, call.replace("\"field\": \"剖面号\"", "\"field\": \"点名\"")) as Outcome.Failed).code,
            "no bed's name is a section's number",
        )

        val about = output(run(Workspace.LOCATE_ALONG, call))
        assertEquals(2, about.getValue("left_out").jsonPrimitive.int, "L3 is past the end, L4 has no line")
        val points = output(run(Workspace.FEATURES, """{"layer": "分层_placed"}""")).getValue("features").jsonArray.associate { f ->
            f.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content to
                f.jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        }
        assertEquals(setOf("L1", "L2"), points.keys)
        val perDegreeEast = 111_320 * kotlin.math.cos(Math.toRadians(30.6))
        assertEquals(100.0, (points.getValue("L1")[0] - 114.30) * perDegreeEast, 1.0)
        assertEquals(500.0, (points.getValue("L2")[0] - 114.30) * perDegreeEast, 2.0)
        assertEquals(30.60, points.getValue("L2")[1], 1e-6)
    }

    @Test
    fun pointsGetTheirCoordinatesInAnotherCrsAsFields() {
        assertEquals("东坐标" to "北坐标2", coordinateFieldNames("zh", true, listOf("北坐标")))
        assertEquals("longitude" to "latitude", coordinateFieldNames("en", false, emptyList()))

        run(Workspace.CREATE, """{"name": "添加坐标字段", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        for (l in listOf("野外点", "断层")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D1"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 95.0]}, "properties": {"点名": "D2"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {"名称": "F1"}}""")
        val call = """{"layer": "野外点", "srs": "EPSG:4547"}"""
        assertEquals("unsaved", (run(Workspace.COORDINATE_FIELDS, call) as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.COORDINATE_FIELDS, call.replace("野外点", "断层")) as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.COORDINATE_FIELDS, call.replace("野外点", "空点")) as Outcome.Failed).code)
        assertEquals(Workspace.UNKNOWN_CRS, (run(Workspace.COORDINATE_FIELDS, call.replace("EPSG:4547", "EPSG:99999999")) as Outcome.Failed).code)

        val out = output(run(Workspace.COORDINATE_FIELDS, call))
        assertEquals(1, out.getValue("left_out").jsonPrimitive.int, "the point past the pole has no coordinates")
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_xy" }
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content, "the geometry stays in the layer's CRS")
        val features = output(run(Workspace.FEATURES, """{"layer": "野外点_xy"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val d1 = features.single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == "D1" }
        val expected = Crs.transform("EPSG:4490", "EPSG:4547", doubleArrayOf(114.3, 30.6))
        val values = d1.getValue("properties").jsonObject
        assertEquals(expected[0], values.getValue("东坐标").jsonPrimitive.double, 0.001)
        assertEquals(expected[1], values.getValue("北坐标").jsonPrimitive.double, 0.001)
        assertTrue(values.getValue("东坐标").jsonPrimitive.double in 520_000.0..540_000.0, "in metres of the 114° zone: $values")
        assertEquals(114.3, d1.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonPrimitive.double, 1e-9)
        val d2 = features.single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == "D2" }
        assertEquals(JsonNull, d2.getValue("properties").jsonObject["东坐标"] ?: JsonNull, "kept, with no coordinates")

        run(Workspace.COORDINATE_FIELDS, """{"layer": "野外点", "srs": "EPSG:4490", "name": "经纬", "language": "en"}""")
        val degrees = output(run(Workspace.FEATURES, """{"layer": "经纬"}""")).getValue("features").jsonArray.first().jsonObject.getValue("properties").jsonObject
        assertEquals(114.3, degrees.getValue("longitude").jsonPrimitive.double, 1e-8)
        assertEquals(30.6, degrees.getValue("latitude").jsonPrimitive.double, 1e-8)
    }

    @Test
    fun theMeanOfSamplesInEachAreaIsWeighedByTheirThiessenPolygons() {
        fun ring(vararg xy: Double) = xy.toList().chunked(2).map { doubleArrayOf(it[0], it[1]) }
        val square = ring(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0)
        assertEquals(100.0, ringArea(square), 1e-9)
        assertEquals(50.0, ringArea(ringWithin(square, ring(5.0, -5.0, 15.0, -5.0, 15.0, 15.0, 5.0, 15.0))), 1e-9)
        val ell = ring(0.0, 0.0, 10.0, 0.0, 10.0, 2.0, 2.0, 2.0, 2.0, 10.0, 0.0, 10.0)
        assertEquals(26.0, ringArea(ringWithin(ell, ring(1.0, -1.0, 11.0, -1.0, 11.0, 11.0, 1.0, 11.0))), 1e-9, "a bent ring cut straight")
        val holed = listOf(listOf(square, ring(2.0, 2.0, 4.0, 2.0, 4.0, 4.0, 2.0, 4.0)))
        assertEquals(28.0, areaWithin(holed, ring(0.0, 0.0, 3.0, 0.0, 3.0, 10.0, 0.0, 10.0)), 1e-9, "less the hole")
        assertEquals(listOf("样品数", "品位_加权平均"), thiessenMeanFields("品位", "zh", listOf("名称")))

        run(Workspace.CREATE, """{"name": "加权平均", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "矿块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "品位", "type": "real"}""")
        for (l in listOf("采样点", "矿块")) run(Editing.START, """{"layer": "$l"}""")
        for ((xy, grade) in listOf("114.40, 30.605" to "10", "114.41, 30.605" to "30", "114.405, 30.605" to "null")) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"品位": $grade}}""")
        }
        for ((n, west) in listOf("中" to 114.40, "东" to 114.50)) {
            val east = west + 0.01
            run(Editing.ADD, """{"layer": "矿块", "geometry": {"type": "Polygon", "coordinates": [[[$west, 30.6], [$east, 30.6], [$east, 30.61], [$west, 30.61], [$west, 30.6]]]}, "properties": {"名称": "$n"}}""")
        }
        assertEquals("unsaved", (run(Workspace.THIESSEN_MEAN, """{"layer": "矿块", "samples": "采样点", "field": "品位"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.THIESSEN_MEAN, """{"layer": "采样点", "samples": "采样点", "field": "品位"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.THIESSEN_MEAN, """{"layer": "矿块", "samples": "采样点", "field": "岩性2"}""") as Outcome.Failed).code)

        run(Workspace.THIESSEN_MEAN, """{"layer": "矿块", "samples": "采样点", "field": "品位", "language": "zh"}""")
        val areas = output(run(Workspace.FEATURES, """{"layer": "矿块_thiessen"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }.associateBy { it.getValue("名称").jsonPrimitive.content }
        // Split down the middle between the two samples (the one with no grade left out); the block far east all the eastern one's.
        assertEquals(2, areas.getValue("中").getValue("样品数").jsonPrimitive.int)
        assertEquals(20.0, areas.getValue("中").getValue("品位_加权平均").jsonPrimitive.double, 0.05)
        assertEquals(1, areas.getValue("东").getValue("样品数").jsonPrimitive.int)
        assertEquals(30.0, areas.getValue("东").getValue("品位_加权平均").jsonPrimitive.double, 1e-6)
    }

    @Test
    fun whetherPointsClusterIsToldByTheirAverageNearestNeighbour() {
        // A 3 × 3 grid 10 m apart fills a 20 × 20 m square: three times as far apart as points at random.
        val grid = (0..2).flatMap { i -> (0..2).map { j -> doubleArrayOf(i * 10.0, j * 10.0) } }
        val spread = nearestNeighbourIndex(grid)!!
        assertEquals(10.0, spread.observed, 1e-9)
        assertEquals(400.0, spread.area, 1e-6)
        assertEquals(3.0, spread.ratio, 1e-6)
        assertEquals((10.0 - 10.0 / 3) / (0.26136 / sqrt(81.0 / 400)), spread.z, 1e-6)
        assertEquals("dispersed", spread.pattern)
        val corners = listOf(0.0 to 0.0, 1.0 to 0.0, 0.0 to 1.0, 1.0 to 1.0, 100.0 to 100.0, 99.0 to 100.0, 100.0 to 99.0, 99.0 to 99.0)
        val bunched = nearestNeighbourIndex(corners.map { (x, y) -> doubleArrayOf(x, y) })!!
        assertTrue(bunched.ratio < 1, "two tight bunches: ${bunched.ratio}")
        assertEquals("clustered", bunched.pattern)
        assertEquals(null, nearestNeighbourIndex(grid.take(2)), "fewer than three")
        assertEquals(null, nearestNeighbourIndex((0..4).map { doubleArrayOf(it * 1.0, it * 2.0) }), "on one line")

        run(Workspace.CREATE, """{"name": "最近邻", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "矿块", "language": "zh", "template": "field-polygon"}""")
        run(Editing.START, """{"layer": "采样点"}""")
        for ((x, y) in listOf(0 to 0, 1 to 0)) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.4$x, 30.6$y]}, "properties": {}}""")
        }
        assertEquals("unsaved", (run(Workspace.NEAREST_NEIGHBOURS, """{"layer": "采样点"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.NEAREST_NEIGHBOURS, """{"layer": "矿块"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.NEAREST_NEIGHBOURS, """{"layer": "采样点"}""") as Outcome.Failed).code, "two points")
        run(Editing.START, """{"layer": "采样点"}""")
        run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [114.40, 30.61]}, "properties": {}}""")
        run(Editing.SAVE_ALL)
        val told = output(run(Workspace.NEAREST_NEIGHBOURS, """{"layer": "采样点"}"""))
        assertEquals(3, told.getValue("count").jsonPrimitive.int)
        // 0.01° of longitude at 30.6° N is about 961 m, of latitude about 1109 m: the nearest of each is the eastern one.
        assertEquals((961.0 + 961.0 + 1109.0) / 3, told.getValue("mean_distance_m").jsonPrimitive.double, 10.0)
        assertTrue(told.getValue("pattern").jsonPrimitive.content in setOf("clustered", "dispersed", "random"))
        assertEquals(told.getValue("mean_distance_m").jsonPrimitive.double / told.getValue("expected_m").jsonPrimitive.double, told.getValue("ratio").jsonPrimitive.double, 1e-9)
    }

    @Test
    fun thePointsWithinEachAreaAreCountedInANewLayer() {
        run(Workspace.CREATE, """{"name": "点数统计", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空区", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.FIELD_ADD, """{"layer": "地块", "name": "点数", "type": "string"}""")
        for (l in listOf("野外点", "地块")) run(Editing.START, """{"layer": "$l"}""")
        val holed = "[[[114.3, 30.6], [114.32, 30.6], [114.32, 30.62], [114.3, 30.62], [114.3, 30.6]], " +
            "[[114.305, 30.605], [114.31, 30.605], [114.31, 30.61], [114.305, 30.61], [114.305, 30.605]]]"
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": $holed}, "properties": {"名称": "甲", "点数": "旧"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "乙"}}""")
        for ((i, xy) in listOf("114.301, 30.601", "114.315, 30.615", "114.307, 30.607", "114.5, 30.5", "114.405, 30.605").withIndex()) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$xy]}, "properties": {"点名": "D$i"}}""")
        }
        assertEquals("unsaved", (run(Workspace.COUNT_POINTS, """{"layer": "地块", "points": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.COUNT_POINTS, """{"layer": "断层", "points": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.COUNT_POINTS, """{"layer": "地块", "points": "断层"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.COUNT_POINTS, """{"layer": "空区", "points": "野外点"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.COUNT_POINTS, """{"layer": "地块", "points": "野外点", "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "地块_counted" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of areas")
        val areas = output(run(Workspace.FEATURES, """{"layer": "地块_counted"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("甲", "乙"), areas.map { it.getValue("名称").jsonPrimitive.content }, "each area, with its values")
        assertEquals(listOf(2, 1), areas.map { it.getValue("点数2").jsonPrimitive.int }, "the one in the hole and the one outside not counted; the field taken, so numbered")
        assertEquals("旧", areas.first().getValue("点数").jsonPrimitive.content)
        run(Workspace.COUNT_POINTS, """{"layer": "地块", "points": "野外点", "language": "en", "name": "英文"}""")
        val english = output(run(Workspace.FEATURES, """{"layer": "英文"}""")).getValue("features").jsonArray
        assertEquals(listOf(2, 1), english.map { it.jsonObject.getValue("properties").jsonObject.getValue("points").jsonPrimitive.int }, "named in English when asked")
    }

    @Test
    fun pointsTakeTheValuesOfTheAreaTheyLieIn() {
        run(Workspace.CREATE, """{"name": "按位置连接", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "采样点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.FIELD_ADD, """{"layer": "采样点", "name": "地块_名称", "type": "string"}""")
        for (l in listOf("采样点", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.32, 30.6], [114.32, 30.62], [114.3, 30.62], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.31, 30.61], [114.33, 30.61], [114.33, 30.63], [114.31, 30.63], [114.31, 30.61]]]}, "properties": {"名称": "丙"}}""")
        val placed = listOf("114.301, 30.601", "114.315, 30.615", "114.325, 30.625", "114.5, 30.5")
        for ((i, at) in placed.withIndex()) {
            run(Editing.ADD, """{"layer": "采样点", "geometry": {"type": "Point", "coordinates": [$at]}, "properties": {"点名": "D$i", "地块_名称": "旧"}}""")
        }
        assertEquals("unsaved", (run(Workspace.JOIN_LOCATION, """{"layer": "采样点", "areas": "地块"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.JOIN_LOCATION, """{"layer": "地块", "areas": "地块"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.JOIN_LOCATION, """{"layer": "采样点", "areas": "采样点"}""") as Outcome.Failed).code)

        val about = output(run(Workspace.JOIN_LOCATION, """{"layer": "采样点", "areas": "地块"}"""))
        assertEquals(1, about.getValue("left_out").jsonPrimitive.int, "D3 lies in no area")
        val points = output(run(Workspace.FEATURES, """{"layer": "采样点_located"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
            .associateBy { it.getValue("点名").jsonPrimitive.content }
        fun unit(point: String) = points.getValue(point)["地块_名称2"]?.jsonPrimitive?.contentOrNull
        assertEquals(listOf("甲", "甲", "丙", null), listOf("D0", "D1", "D2", "D3").map(::unit), "the first of two areas; the taken name numbered")
        assertEquals("旧", points.getValue("D0").getValue("地块_名称").jsonPrimitive.content, "the point's own values kept")

        val inside = output(run(Workspace.JOIN_LOCATION, """{"layer": "采样点", "areas": "地块", "matched_only": true, "name": "面里的"}"""))
        assertEquals(1, inside.getValue("left_out").jsonPrimitive.int)
        val kept = output(run(Workspace.FEATURES, """{"layer": "面里的"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(listOf("D0", "D1", "D2"), kept, "D3, in no area, left out")
        run(Workspace.LAYER_CREATE, """{"name": "远处", "language": "zh"}""")
        run(Editing.START, """{"layer": "远处"}""")
        run(Editing.ADD, """{"layer": "远处", "geometry": {"type": "Point", "coordinates": [100, 20]}, "properties": {"点名": "Y1"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(
            Workspace.NO_MATCH,
            (run(Workspace.JOIN_LOCATION, """{"layer": "远处", "areas": "地块", "matched_only": true}""") as Outcome.Failed).code,
        )
    }

    @Test
    fun aFieldOfThePointsWithinEachAreaIsSummedUpInANewLayer() {
        run(Workspace.CREATE, """{"name": "按面汇总", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "品位", "type": "string"}""")
        for (l in listOf("野外点", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.32, 30.6], [114.32, 30.62], [114.3, 30.62], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "乙"}}""")
        val placed = listOf("114.301, 30.601" to "1.5", "114.315, 30.615" to " 2.5 ", "114.31, 30.61" to "未测", "114.5, 30.5" to "100", "114.405, 30.605" to "")
        for ((i, p) in placed.withIndex()) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [${p.first}]}, "properties": {"点名": "D$i", "品位": "${p.second}"}}""")
        }
        assertEquals("unsaved", (run(Workspace.SUMMARIZE, """{"layer": "地块", "points": "野外点", "field": "品位"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.SUMMARIZE, """{"layer": "地块", "points": "地块", "field": "名称"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.SUMMARIZE, """{"layer": "野外点", "points": "野外点", "field": "品位"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.SUMMARIZE, """{"layer": "地块", "points": "野外点", "field": "品位", "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "地块_summary" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of areas")
        val areas = output(run(Workspace.FEATURES, """{"layer": "地块_summary"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("甲", "乙"), areas.map { it.getValue("名称").jsonPrimitive.content }, "each area, with its values")
        assertEquals(listOf(3, 1), areas.map { it.getValue("点数").jsonPrimitive.int }, "every point within, a number or not")
        val first = areas.first()
        assertEquals(2.0, first.getValue("品位_平均").jsonPrimitive.double, "text that reads as a number counts; other text does not")
        assertEquals(1.5, first.getValue("品位_最小").jsonPrimitive.double)
        assertEquals(2.5, first.getValue("品位_最大").jsonPrimitive.double)
        assertEquals(4.0, first.getValue("品位_合计").jsonPrimitive.double)
        assertNull(areas[1]["品位_平均"]?.jsonPrimitive?.contentOrNull, "empty where no point within has a number")
        run(Workspace.SUMMARIZE, """{"layer": "地块", "points": "野外点", "field": "品位", "language": "en", "name": "英文"}""")
        val english = output(run(Workspace.FEATURES, """{"layer": "英文"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf(3, 1), english.map { it.getValue("points").jsonPrimitive.int }, "named in English when asked")
        assertEquals(4.0, english.first().getValue("品位_sum").jsonPrimitive.double)
    }

    @Test
    fun pointsCloserThanTheSpacingToOneKeptBeforeAreLeftOut() {
        assertEquals(
            listOf(true, false, true, false, true),
            thinned(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(3.0, 4.0), doubleArrayOf(6.0, 8.0), null, doubleArrayOf(-20.0, 0.0)), 10.0),
            "5 m from the first is too close; 10 m is not; a place-less one is never kept",
        )
        assertFailsWith<IllegalArgumentException> { thinned(emptyList(), 0.0) }

        run(Workspace.CREATE, """{"name": "点抽稀", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        // About 1.1 m, 22 m and 0.5 m apart, one after another (0.00001° of latitude is about 1.1 m).
        for ((i, y) in listOf("30.6", "30.60001", "30.6002", "30.600205").withIndex()) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, $y]}, "properties": {"点名": "D$i"}}""")
        }
        assertEquals("unsaved", (run(Workspace.THIN, """{"layer": "野外点", "metres": 5}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.THIN, """{"layer": "地块", "metres": 5}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.THIN, """{"layer": "空点", "metres": 5}""") as Outcome.Failed).code)

        val out = output(run(Workspace.THIN, """{"layer": "野外点", "metres": 5}"""))
        assertEquals(2, out.getValue("left_out").jsonPrimitive.int)
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_thinned" }
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val kept = output(run(Workspace.FEATURES, """{"layer": "野外点_thinned"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(listOf("D0", "D2"), kept, "the first of each cluster kept, with its values")
        val all = output(run(Workspace.THIN, """{"layer": "野外点", "metres": 0.1, "name": "全留"}"""))
        assertEquals(0, all.getValue("left_out").jsonPrimitive.int, "none that close")
    }

    @Test
    fun pointsCanBeThinnedForEachValueOfAFieldOnItsOwn() {
        run(Workspace.CREATE, """{"name": "分开抽稀", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "样品", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "样品", "name": "岩性", "type": "string"}""")
        run(Editing.START, """{"layer": "样品"}""")
        // All about 1 m apart (0.00001° of latitude is about 1.1 m): two granites, a sandstone, one with no rock and another granite.
        for ((i, rock) in listOf("\"花岗岩\"", "\"花岗岩\"", "\"砂岩\"", "null", "\" 花岗岩 \"").withIndex()) {
            run(Editing.ADD, """{"layer": "样品", "geometry": {"type": "Point", "coordinates": [114.3, 30.6000$i]}, "properties": {"点名": "S$i", "岩性": $rock}}""")
        }
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NO_FIELD, (run(Workspace.THIN, """{"layer": "样品", "metres": 5, "by": "颜色"}""") as Outcome.Failed).code)

        val out = output(run(Workspace.THIN, """{"layer": "样品", "metres": 5, "by": "岩性", "name": "分开"}"""))
        assertEquals(2, out.getValue("left_out").jsonPrimitive.int, "two more granites")
        val kept = output(run(Workspace.FEATURES, """{"layer": "分开"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(listOf("S0", "S2", "S3"), kept, "the first of each rock, and the one with none, in their order")
        val together = output(run(Workspace.THIN, """{"layer": "样品", "metres": 5, "name": "不分"}"""))
        assertEquals(4, together.getValue("left_out").jsonPrimitive.int, "all of them thin each other")
    }

    @Test
    fun featuresRepeatingOneBeforeAreLeftOut() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals(shapeOf(g("""{"type": "Point", "coordinates": [1, 2]}""")), shapeOf(g("""{"type": "Point", "coordinates": [1.0, 2.0]}""")))
        assertNotEquals(shapeOf(g("""{"type": "Point", "coordinates": [1, 2]}""")), shapeOf(g("""{"type": "Point", "coordinates": [1, 3]}""")))
        assertNull(shapeOf(null))

        run(Workspace.CREATE, """{"name": "去重", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        for (l in listOf("野外点", "断层")) run(Editing.START, """{"layer": "$l"}""")
        // The same place and name twice, the same place with another name, and another place.
        for ((name, x) in listOf("D0" to "114.3", "D0" to "114.3", "D2" to "114.3", "D3" to "114.31")) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"点名": "$name"}}""")
        }
        for (name in listOf("F1", "F1")) {
            run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {"名称": "$name"}}""")
        }
        assertEquals("unsaved", (run(Workspace.DEDUPE, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.DEDUPE, """{"layer": "空点"}""") as Outcome.Failed).code)
        fun names(layer: String, field: String = "点名") = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue(field).jsonPrimitive.content }

        val out = output(run(Workspace.DEDUPE, """{"layer": "野外点"}"""))
        assertEquals(1, out.getValue("left_out").jsonPrimitive.int)
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_deduped" }
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        assertEquals(listOf("D0", "D2", "D3"), names("野外点_deduped"), "a repeat of place and values left out")
        val shapes = output(run(Workspace.DEDUPE, """{"layer": "野外点", "shape_only": true, "name": "只看位置"}"""))
        assertEquals(2, shapes.getValue("left_out").jsonPrimitive.int)
        assertEquals(listOf("D0", "D3"), names("只看位置"), "the same place whatever the values")
        assertEquals(4, names("野外点").size, "the layer stays as it is")

        assertEquals(1, output(run(Workspace.DEDUPE, """{"layer": "断层"}""")).getValue("left_out").jsonPrimitive.int)
        assertEquals(listOf("F1"), names("断层_deduped", "名称"), "lines too")
        assertEquals(Workspace.NO_DUPLICATES, (run(Workspace.DEDUPE, """{"layer": "断层_deduped"}""") as Outcome.Failed).code)
    }

    @Test
    fun aLayerIsCopiedIntoAnotherCrs() {
        run(Workspace.CREATE, """{"name": "转换坐标系", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        for (l in listOf("野外点", "断层")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6, 25.5]}, "properties": {"点名": "D1"}}""")
        // No latitude is past 90 degrees, so no projection can take this one.
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 95.0]}, "properties": {"点名": "D2"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {"名称": "F1"}}""")
        assertEquals("unsaved", (run(Workspace.REPROJECT, """{"layer": "野外点", "srs": "EPSG:4547"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.REPROJECT, """{"layer": "空点", "srs": "EPSG:4547"}""") as Outcome.Failed).code)
        assertEquals(Workspace.SAME_CRS, (run(Workspace.REPROJECT, """{"layer": "野外点", "srs": "epsg:4490"}""") as Outcome.Failed).code)
        assertEquals(Workspace.UNKNOWN_CRS, (run(Workspace.REPROJECT, """{"layer": "野外点", "srs": "EPSG:99999999"}""") as Outcome.Failed).code)

        val out = output(run(Workspace.REPROJECT, """{"layer": "野外点", "srs": "EPSG:4547"}"""))
        assertEquals(1, out.getValue("left_out").jsonPrimitive.int, "the point past the pole left out")
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_reprojected" }
        assertEquals("EPSG:4547", made.getValue("srs").jsonPrimitive.content)
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val feature = output(run(Workspace.FEATURES, """{"layer": "野外点_reprojected"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("D1", feature.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content, "with its values")
        val xyz = feature.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        val expected = Crs.transform("EPSG:4490", "EPSG:4547", doubleArrayOf(114.3, 30.6))
        assertEquals(expected[0], xyz[0], 0.01)
        assertEquals(expected[1], xyz[1], 0.01)
        assertTrue(xyz[0] in 520_000.0..540_000.0 && xyz[1] in 3_380_000.0..3_400_000.0, "in metres of the 114° zone: $xyz")
        if (xyz.size > 2) assertEquals(25.5, xyz[2], 1e-9, "an elevation kept is as it was")
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.size, "the layer stays as it is")

        val lines = output(run(Workspace.REPROJECT, """{"layer": "断层", "srs": "EPSG:4547", "name": "断层投影"}"""))
        assertEquals(0, lines.getValue("left_out").jsonPrimitive.int)
        val line = output(run(Workspace.FEATURES, """{"layer": "断层投影"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(2, line.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.size, "a line keeps its vertices")
    }

    @Test
    fun holesOfAreasAreFilledAllOrUnderAnArea() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        val square = "[[114.0, 30.0], [114.1, 30.0], [114.1, 30.1], [114.0, 30.1], [114.0, 30.0]]"
        // About 96 m by 111 m, and about 1.9 km by 2.2 km.
        val small = "[[114.01, 30.01], [114.011, 30.01], [114.011, 30.011], [114.01, 30.011], [114.01, 30.01]]"
        val big = "[[114.05, 30.05], [114.07, 30.05], [114.07, 30.07], [114.05, 30.07], [114.05, 30.05]]"
        val holed = g("""{"type": "Polygon", "coordinates": [$square, $small, $big]}""")
        assertEquals(2, holesOf(holed).size)
        assertEquals(0, holesOf(g("""{"type": "LineString", "coordinates": [[0, 0], [1, 1]]}""")).size)
        val parts = g("""{"type": "MultiPolygon", "coordinates": [[$square, $small], [$big]]}""")
        assertEquals(1, holesOf(parts).size, "the holes of each part")
        assertEquals(listOf(1, 1), withoutHoles(parts, listOf(true)).getValue("coordinates").jsonArray.map { it.jsonArray.size })
        val less = withoutHoles(holed, listOf(true, false))
        assertEquals(2, less.getValue("coordinates").jsonArray.size, "the small hole filled, the big one kept")
        assertEquals(holed.getValue("coordinates").jsonArray[2], less.getValue("coordinates").jsonArray[1])

        run(Workspace.CREATE, """{"name": "填孔", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地层", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "实心", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空面", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        for (l in listOf("地层", "实心")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地层", "geometry": $holed, "properties": {"名称": "T1"}}""")
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [[[115.0, 30.0], [115.1, 30.0], [115.1, 30.1], [115.0, 30.1], [115.0, 30.0]], [[115.05, 30.05], [115.07, 30.05], [115.07, 30.07], [115.05, 30.07], [115.05, 30.05]]]}, "properties": {"名称": "T2"}}""")
        run(Editing.ADD, """{"layer": "实心", "geometry": {"type": "Polygon", "coordinates": [$square]}, "properties": {"名称": "T3"}}""")
        assertEquals("unsaved", (run(Workspace.FILL_HOLES, """{"layer": "地层"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.FILL_HOLES, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.FILL_HOLES, """{"layer": "空面"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_HOLES, (run(Workspace.FILL_HOLES, """{"layer": "实心"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_HOLES, (run(Workspace.FILL_HOLES, """{"layer": "地层", "below": 100}""") as Outcome.Failed).code, "no hole under 100 m²")
        fun rings(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map {
            val geometry = it.jsonObject.getValue("geometry").jsonObject
            val c = geometry.getValue("coordinates").jsonArray
            // A layer saved by GDAL may give a lone area as a MultiPolygon of one.
            if (geometry.getValue("type").jsonPrimitive.content == "MultiPolygon") c.sumOf { p -> p.jsonArray.size } else c.size
        }

        val all = output(run(Workspace.FILL_HOLES, """{"layer": "地层"}"""))
        assertEquals(3, all.getValue("filled").jsonPrimitive.int)
        val made = all.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "地层_filled" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase())
        assertEquals(listOf(1, 1), rings("地层_filled"), "only the outer rings left")
        val names = output(run(Workspace.FEATURES, """{"layer": "地层_filled"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }
        assertEquals(listOf("T1", "T2"), names, "with their values")

        val under = output(run(Workspace.FILL_HOLES, """{"layer": "地层", "below": 50000, "name": "小孔填上"}"""))
        assertEquals(1, under.getValue("filled").jsonPrimitive.int, "only the hole of about 10000 m²")
        assertEquals(listOf(2, 2), rings("小孔填上"))
        assertEquals(listOf(3, 2), rings("地层"), "the layer stays as it is")
    }

    @Test
    fun thePartsOfFeaturesArePutTogetherAllOrByAField() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        assertEquals(listOf(PartKind.POINT, PartKind.POINT), partsWithKind(g("""{"type": "MultiPoint", "coordinates": [[0, 0], [1, 1]]}""")).map { it.first })
        assertEquals(
            listOf(PartKind.LINE, PartKind.AREA),
            partsWithKind(
                g("""{"type": "GeometryCollection", "geometries": [{"type": "LineString", "coordinates": [[0, 0], [1, 1]]}, {"type": "Polygon", "coordinates": [[[0, 0], [1, 0], [1, 1], [0, 0]]]}]}"""),
            ).map { it.first },
        )
        assertTrue(partsWithKind(null).isEmpty())

        run(Workspace.CREATE, """{"name": "合成多部分", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地层", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}"""))
        for (l in listOf("野外点", "地层")) run(Editing.START, """{"layer": "$l"}""")
        for ((rock, x) in listOf("花岗岩" to "114.3", "砂岩" to "114.31", "花岗岩" to "114.32")) {
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [$x, 30.6]}, "properties": {"岩性": "$rock"}}""")
        }
        for (x in listOf(114.0, 114.2)) {
            run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [[[$x, 30.0], [${x + 0.1}, 30.0], [${x + 0.1}, 30.1], [$x, 30.0]]]}, "properties": {"名称": "T"}}""")
        }
        assertEquals("unsaved", (run(Workspace.COLLECT, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.COLLECT, """{"layer": "空点"}""") as Outcome.Failed).code)
        fun features(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map { it.jsonObject }
        fun parts(f: JsonObject) = f.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.size

        val byRock = output(run(Workspace.COLLECT, """{"layer": "野外点", "by": "岩性", "language": "zh"}"""))
        val made = byRock.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_collected" }
        assertEquals("MULTIPOINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val rocks = features("野外点_collected")
        assertEquals(listOf("花岗岩", "砂岩"), rocks.map { it.getValue("properties").jsonObject.getValue("岩性").jsonPrimitive.content })
        assertEquals(listOf(2, 1), rocks.map { it.getValue("properties").jsonObject.getValue("要素数").jsonPrimitive.int })
        assertEquals(listOf(2, 1), rocks.map { parts(it) })
        assertEquals("MultiPoint", rocks.first().getValue("geometry").jsonObject.getValue("type").jsonPrimitive.content)

        output(run(Workspace.COLLECT, """{"layer": "地层", "name": "一个地层", "language": "zh"}"""))
        val one = features("一个地层").single()
        assertEquals(2, parts(one), "every area in one")
        assertEquals(2, one.getValue("properties").jsonObject.getValue("要素数").jsonPrimitive.int)
        assertEquals(3, features("野外点").size, "the layer stays as it is")
    }

    @Test
    fun areasUnderAnAreaAreLeftOut() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        fun square(x: Double, y: Double, side: Double) =
            "[[$x, $y], [${x + side}, $y], [${x + side}, ${y + side}], [$x, ${y + side}], [$x, $y]]"
        assertEquals(2, areaParts(g("""{"type": "MultiPolygon", "coordinates": [[${square(0.0, 0.0, 1.0)}], [${square(2.0, 0.0, 1.0)}]]}""")).size)
        assertTrue(areaParts(g("""{"type": "Point", "coordinates": [0, 0]}""")).isEmpty())

        run(Workspace.CREATE, """{"name": "去掉小面", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地层", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空面", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "地层"}""")
        // About 11 km across; about 96 m by 111 m; and about 190 m by 220 m less a hole that leaves some 8000 m².
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [${square(114.0, 30.0, 0.1)}]}, "properties": {"名称": "大"}}""")
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [${square(114.2, 30.0, 0.001)}]}, "properties": {"名称": "小"}}""")
        run(Editing.ADD, """{"layer": "地层", "geometry": {"type": "Polygon", "coordinates": [${square(114.3, 30.0, 0.002)}, ${square(114.3001, 30.0001, 0.0018)}]}, "properties": {"名称": "环"}}""")
        assertEquals("unsaved", (run(Workspace.DROP_SMALL, """{"layer": "地层", "below": 20000}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.DROP_SMALL, """{"layer": "野外点", "below": 20000}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.DROP_SMALL, """{"layer": "空面", "below": 20000}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_SMALL_AREAS, (run(Workspace.DROP_SMALL, """{"layer": "地层", "below": 1000}""") as Outcome.Failed).code)
        fun names(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }

        val out = output(run(Workspace.DROP_SMALL, """{"layer": "地层", "below": 20000}"""))
        assertEquals(2, out.getValue("left_out").jsonPrimitive.int, "the small one and the ring, by what is left of it")
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "地层_large" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase())
        assertEquals(listOf("大"), names("地层_large"))
        val some = output(run(Workspace.DROP_SMALL, """{"layer": "地层", "below": 9500, "name": "去掉环"}"""))
        assertEquals(1, some.getValue("left_out").jsonPrimitive.int)
        assertEquals(listOf("大", "小"), names("去掉环"))
        assertEquals(3, names("地层").size, "the layer stays as it is")
    }

    @Test
    fun pointsNearEnoughOthersAreClusteredAndTheRestAreInNone() {
        val chain = listOf(0.0, 8.0, 16.0, 24.0).map { doubleArrayOf(it, 0.0) }
        val apart = listOf(doubleArrayOf(100.0, 0.0), doubleArrayOf(105.0, 0.0), doubleArrayOf(300.0, 0.0), null)
        assertEquals(
            listOf(1, 1, 1, 1, 2, 2, null, null),
            clustersOf(chain + apart, 10.0, 2),
            "a chain each 8 m from the next is one cluster however long; a pair is another; a lone point and one with no place are in none",
        )
        assertEquals(listOf(1, 1, 1, 1, null, null, null, null), clustersOf(chain + apart, 10.0, 3), "a pair is not enough for three")
        assertEquals(listOf(1, 2, 3), clustersOf(listOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(50.0, 0.0), doubleArrayOf(100.0, 0.0)), 10.0, 1), "alone is enough for one")
        assertFailsWith<IllegalArgumentException> { clustersOf(chain, 0.0, 2) }

        run(Workspace.CREATE, """{"name": "点聚类", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "化探样", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.FIELD_ADD, """{"layer": "化探样", "name": "聚类号", "type": "string"}""")
        run(Editing.START, """{"layer": "化探样"}""")
        // 0.0001 degrees of latitude is about 11 m.
        for ((i, y) in listOf("30.6", "30.6001", "30.6002", "30.61", "30.6101", "30.62").withIndex()) {
            run(Editing.ADD, """{"layer": "化探样", "geometry": {"type": "Point", "coordinates": [114.3, $y]}, "properties": {"点名": "S$i", "聚类号": "旧"}}""")
        }
        assertEquals("unsaved", (run(Workspace.CLUSTER, """{"layer": "化探样", "metres": 20}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_POINTS, (run(Workspace.CLUSTER, """{"layer": "地块", "metres": 20}""") as Outcome.Failed).code)

        val out = output(run(Workspace.CLUSTER, """{"layer": "化探样", "metres": 20, "least": 2, "language": "zh"}"""))
        assertEquals(2, out.getValue("clusters").jsonPrimitive.int)
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "化探样_clusters" }
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content.uppercase())
        val numbered = output(run(Workspace.FEATURES, """{"layer": "化探样_clusters"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("S0", "S1", "S2", "S3", "S4", "S5"), numbered.map { it.getValue("点名").jsonPrimitive.content }, "every point, with its values")
        assertEquals(
            listOf(1, 1, 1, 2, 2, null),
            numbered.map { it["聚类号2"]?.jsonPrimitive?.contentOrNull?.toInt() },
            "the field taken, so numbered; the lone point in none",
        )
        assertEquals("旧", numbered.first().getValue("聚类号").jsonPrimitive.content)
    }

    @Test
    fun theLengthOfLinesWithinEachAreaIsMeasuredInANewLayer() {
        fun g(json: String) = Json.parseToJsonElement(json).jsonObject
        val holed = g(
            """{"type": "Polygon", "coordinates": [[[0, 0], [10, 0], [10, 10], [0, 10], [0, 0]], [[4, 4], [6, 4], [6, 6], [4, 6], [4, 4]]]}""",
        )
        assertEquals(10.0, lengthWithin(listOf(doubleArrayOf(-5.0, 2.0), doubleArrayOf(15.0, 2.0)), holed), 1e-9, "cut at both edges")
        assertEquals(8.0, lengthWithin(listOf(doubleArrayOf(-5.0, 5.0), doubleArrayOf(15.0, 5.0)), holed), 1e-9, "not across the hole")
        assertEquals(14.0, lengthWithin(listOf(doubleArrayOf(3.0, 1.0), doubleArrayOf(3.0, 3.0), doubleArrayOf(8.0, 3.0), doubleArrayOf(8.0, 20.0)), holed), 1e-9, "by every segment")
        assertEquals(0.0, lengthWithin(listOf(doubleArrayOf(20.0, 0.0), doubleArrayOf(30.0, 0.0)), holed))

        run(Workspace.CREATE, """{"name": "按面算线长", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        for (l in listOf("断层", "地块")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "乙"}}""")
        // Running north through 甲 and well past it: 0.01 degrees of latitude is about 1109 metres.
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.305, 30.59], [114.305, 30.62]]}, "properties": {"名称": "F1"}}""")
        assertEquals("unsaved", (run(Workspace.LINE_LENGTH, """{"layer": "地块", "lines": "断层"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.LINE_LENGTH, """{"layer": "断层", "lines": "断层"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.LINE_LENGTH, """{"layer": "地块", "lines": "野外点"}""") as Outcome.Failed).code)

        val made = output(run(Workspace.LINE_LENGTH, """{"layer": "地块", "lines": "断层", "language": "zh"}"""))
            .getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "地块_line_length" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of areas")
        val areas = output(run(Workspace.FEATURES, """{"layer": "地块_line_length"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("甲", "乙"), areas.map { it.getValue("名称").jsonPrimitive.content }, "each area, with its values")
        val metres = areas.map { it.getValue("线长_米").jsonPrimitive.double }
        assertTrue(abs(metres[0] - 1109.0) < 5, "only the part within: ${metres[0]}")
        assertEquals(0.0, metres[1])
    }

    @Test
    fun theAreaInsideEachClosedLineIsMadeAndTheOpenOnesAreCounted() {
        run(Workspace.CREATE, """{"name": "线转面", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "轮廓", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空线", "language": "zh", "template": "field-line"}""")
        for (l in listOf("轮廓", "断层")) run(Editing.START, """{"layer": "$l"}""")
        val ring = "[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.61], [114.3, 30.6]]"
        run(Editing.ADD, """{"layer": "轮廓", "geometry": {"type": "LineString", "coordinates": $ring}, "properties": {"名称": "闭合"}}""")
        run(Editing.ADD, """{"layer": "轮廓", "geometry": {"type": "LineString", "coordinates": [[114.4, 30.6], [114.41, 30.6], [114.41, 30.61]]}, "properties": {"名称": "开口"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.4, 30.6], [114.41, 30.61]]}, "properties": {"名称": "F1"}}""")
        assertEquals("unsaved", (run(Workspace.LINES_TO_AREAS, """{"layer": "轮廓"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_LINES, (run(Workspace.LINES_TO_AREAS, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.LINES_TO_AREAS, """{"layer": "空线"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NO_CLOSED_LINE, (run(Workspace.LINES_TO_AREAS, """{"layer": "断层"}""") as Outcome.Failed).code)

        val out = output(run(Workspace.LINES_TO_AREAS, """{"layer": "轮廓"}"""))
        assertEquals(1, out.getValue("left_out").jsonPrimitive.int, "the open line left out, and counted")
        val made = out.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "轮廓_areas" }
        assertTrue("POLYGON" in made.getValue("geometry").jsonPrimitive.content.uppercase(), "a layer of areas")
        val area = output(run(Workspace.FEATURES, """{"layer": "轮廓_areas"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("闭合", area.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "its values kept")
        val geometry = area.getValue("geometry").jsonObject
        assertEquals("MultiPolygon", geometry.getValue("type").jsonPrimitive.content)
        val outer = geometry.getValue("coordinates").jsonArray.single().jsonArray.single().jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }
        assertEquals(Json.parseToJsonElement(ring).jsonArray.map { p -> p.jsonArray.map { it.jsonPrimitive.double } }, outer, "the line is the area's edge")
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "轮廓"}""")).getValue("features").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun aLayerIsSplitIntoALayerForEachValueOfAField() {
        run(Workspace.CREATE, """{"name": "拆分", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}"""))
        run(Editing.START, """{"layer": "野外点"}""")
        for ((n, rock) in listOf("D001" to "花岗岩", "D002" to "砂岩", "D003" to " 花岗岩 ", "D004" to null)) {
            val value = rock?.let { "\"$it\"" } ?: "null"
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$n", "岩性": $value}}""")
        }
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SPLIT, """{"layer": "空点", "field": "点名"}""") as Outcome.Failed).code, "no feature")

        val out = output(run(Workspace.SPLIT, """{"layer": "野外点", "field": "岩性", "language": "zh"}"""))
        val made = out.getValue("made").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("野外点_砂岩", "野外点_花岗岩", "野外点_空值"), made, "in the order of their values, the empty ones last")
        val names = out.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(made, names.filter { it in made }, "the first on top")
        fun points(layer: String) = output(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.sorted()
        assertEquals(listOf("D001", "D003"), points("野外点_花岗岩"), "a value with spaces around it is the same value")
        assertEquals(listOf("D002"), points("野外点_砂岩"))
        assertEquals(listOf("D004"), points("野外点_空值"))
        assertEquals(4, points("野外点").size, "the layer stays as it is")

        val again = output(run(Workspace.SPLIT, """{"layer": "野外点", "field": "点名", "language": "en"}""")).getValue("made").jsonArray
        assertEquals(listOf("野外点_D001", "野外点_D002", "野外点_D003", "野外点_D004"), again.map { it.jsonPrimitive.content })

        run(Editing.START, """{"layer": "野外点"}""")
        for (i in 1..50) run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "P$i"}}""")
        run(Editing.SAVE_ALL)
        val layers = output(run(Workspace.CURRENT)).getValue("layers").jsonArray.size
        assertEquals(Workspace.TOO_MANY_VALUES, (run(Workspace.SPLIT, """{"layer": "野外点", "field": "点名"}""") as Outcome.Failed).code)
        assertEquals(layers, output(run(Workspace.CURRENT)).getValue("layers").jsonArray.size, "nothing added")
    }

    @Test
    fun twoLayersOfOneKindAreMergedIntoOneWithTheFieldsOfBoth() {
        run(Workspace.CREATE, """{"name": "合并", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "补充点", "language": "zh", "srs": "EPSG:4326"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "空点二", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "补充点", "name": "岩性", "type": "string"}""")
        for (l in listOf("野外点", "补充点")) run(Editing.START, """{"layer": "$l"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.605]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "补充点", "geometry": {"type": "Point", "coordinates": [114.31, 30.61]}, "properties": {"点名": "B001", "岩性": "花岗岩"}}""")
        val params = """{"layer": "野外点", "with": "补充点"}"""
        assertEquals("unsaved", (run(Workspace.MERGE, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_SAME_KIND, (run(Workspace.MERGE, """{"layer": "野外点", "with": "断层"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_BUFFER, (run(Workspace.MERGE, """{"layer": "空点", "with": "空点二"}""") as Outcome.Failed).code)

        val layers = output(run(Workspace.MERGE, params)).getValue("layers").jsonArray.map { it.jsonObject }
        val merged = layers.single { it.getValue("name").jsonPrimitive.content == "野外点_补充点" }
        assertEquals("EPSG:4490", merged.getValue("srs").jsonPrimitive.content, "in the first layer's CRS")
        val features = output(run(Workspace.FEATURES, """{"layer": "野外点_补充点"}""")).getValue("features").jsonArray.map { it.jsonObject }
        val byName = features.associateBy { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }
        assertEquals(setOf("D001", "B001"), byName.keys)
        assertEquals("花岗岩", byName.getValue("B001").getValue("properties").jsonObject.getValue("岩性").jsonPrimitive.content)
        assertNull((byName.getValue("D001").getValue("properties").jsonObject["岩性"] as? JsonPrimitive)?.contentOrNull, "a field the layer lacks stays empty")
        val x = byName.getValue("B001").getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonPrimitive.double
        assertEquals(114.31, Math.round(x * 1e6) / 1e6, "moved into the first layer's CRS, in place")
        assertEquals(1, output(run(Workspace.FEATURES, """{"layer": "补充点"}""")).getValue("features").jsonArray.size, "the layers stay as they are")
    }

    @Test
    fun anAreaCrossingItselfIsMadeValidIntoTheAreasItBounds() {
        run(Workspace.CREATE, """{"name": "修复", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.MAKE_VALID, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.MAKE_VALID, """{"layer": "地块"}""") as Outcome.Failed).code, "an empty layer")
        run(Editing.START, """{"layer": "地块"}""")
        // Drawn as a bow tie: its edges cross at (114.305, 30.605).
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.61], [114.31, 30.6], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "蝶形"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "好的"}}""")
        assertEquals("unsaved", (run(Workspace.MAKE_VALID, """{"layer": "地块"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)

        val made = output(run(Workspace.MAKE_VALID, """{"layer": "地块", "name": "地块_修复"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "地块_修复" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("POLYGON"), "areas: ${made["geometry"]}")
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content)
        val features = output(run(Workspace.FEATURES, """{"layer": "地块_修复"}""")).getValue("features").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }
        assertEquals(setOf("蝶形", "好的"), features.keys, "with their values")
        val tie = features.getValue("蝶形").getValue("geometry").jsonObject
        assertEquals("MultiPolygon", tie.getValue("type").jsonPrimitive.content, "the two halves of the tie: $tie")
        assertEquals(2, tie.getValue("coordinates").jsonArray.size)
        val good = features.getValue("好的").getValue("geometry").jsonObject
        val ring = (if (good.getValue("type").jsonPrimitive.content == "MultiPolygon") good.getValue("coordinates").jsonArray[0] else good.getValue("coordinates")).jsonArray[0].jsonArray
        assertEquals(4, ring.size, "a valid area keeps its shape: $good")
        assertTrue(output(run(Workspace.CURRENT)).getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "地块" }, "the layer itself stays")
    }

    @Test
    fun areasThatShouldFitTogetherAreCheckedForGapsAndOverlaps() {
        run(Workspace.CREATE, """{"name": "拼接", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "图斑", "language": "zh", "template": "field-polygon", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.COVERAGE, """{"layer": "野外点"}""") as Outcome.Failed).code, "points")
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.COVERAGE, """{"layer": "图斑"}""") as Outcome.Failed).code, "an empty layer")
        assertEquals(Workspace.GAP_WIDTH, (run(Workspace.COVERAGE, """{"layer": "图斑", "gap": 1001}""") as Outcome.Failed).code)
        run(Editing.START, """{"layer": "图斑"}""")
        // 甲 and 乙 share an edge; 丙 is half a metre off 乙.
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500000, 3390000], [500100, 3390000], [500100, 3390100], [500000, 3390100], [500000, 3390000]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500100, 3390000], [500200, 3390000], [500200, 3390100], [500100, 3390100], [500100, 3390000]]]}, "properties": {"名称": "乙"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500200.5, 3390000], [500300, 3390000], [500300, 3390100], [500200.5, 3390100], [500200.5, 3390000]]]}, "properties": {"名称": "丙"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ALL_VALID, (run(Workspace.COVERAGE, """{"layer": "图斑"}""") as Outcome.Failed).code, "gaps are not looked for")
        assertEquals(Workspace.ALL_VALID, (run(Workspace.COVERAGE, """{"layer": "图斑", "gap": 0.2}""") as Outcome.Failed).code, "a gap wider than looked for")

        val made = output(run(Workspace.COVERAGE, """{"layer": "图斑", "gap": 1, "name": "缝"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "缝" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("LINESTRING"), "lines: ${made["geometry"]}")
        assertEquals("EPSG:4547", made.getValue("srs").jsonPrimitive.content)
        val lines = output(run(Workspace.FEATURES, """{"layer": "缝"}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("geometry").jsonObject }
        assertTrue(lines.isNotEmpty())
        val xs = lines.flatMap { g -> g.getValue("coordinates").jsonArray.flatMap { l -> l.jsonArray.map { it.jsonArray[0].jsonPrimitive.double } } }
        assertTrue(xs.any { it > 500199.9 && it < 500200.6 }, "the edges either side of the gap: $xs")
        assertTrue(xs.none { it < 500099 }, "甲 fits 乙: $xs")

        run(Editing.START, """{"layer": "图斑"}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500050, 3390050], [500080, 3390050], [500080, 3390080], [500050, 3390080], [500050, 3390050]]]}, "properties": {"名称": "丁"}}""")
        run(Editing.SAVE_ALL)
        assertTrue(run(Workspace.COVERAGE, """{"layer": "图斑", "name": "叠"}""") is Outcome.Done, "丁 lies on 甲")
        assertEquals(3 + 1, output(run(Workspace.FEATURES, """{"layer": "图斑"}""")).getValue("features").jsonArray.size, "the layer itself stays")
    }

    @Test
    fun areasWithAGapAndAnOverlapAreMadeToFitTogether() {
        run(Workspace.CREATE, """{"name": "拼好", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "图斑", "language": "zh", "template": "field-polygon", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.CLEAN_COVERAGE, """{"layer": "野外点"}""") as Outcome.Failed).code, "points")
        run(Editing.START, """{"layer": "图斑"}""")
        // Half a metre between 甲 and 乙, closed off by 丙 below and 丁 above; 丙 overlaps both by a metre.
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500000, 3390000], [500100, 3390000], [500100, 3390100], [500000, 3390100], [500000, 3390000]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500100.5, 3390000], [500200, 3390000], [500200, 3390100], [500100.5, 3390100], [500100.5, 3390000]]]}, "properties": {"名称": "乙"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500000, 3389900], [500200, 3389900], [500200, 3390001], [500000, 3390001], [500000, 3389900]]]}, "properties": {"名称": "丙"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500000, 3390100], [500200, 3390100], [500200, 3390200], [500000, 3390200], [500000, 3390100]]]}, "properties": {"名称": "丁"}}""")
        run(Editing.SAVE_ALL)
        assertTrue(run(Workspace.COVERAGE, """{"layer": "图斑", "gap": 1, "name": "原来"}""") is Outcome.Done, "a gap and overlaps")

        val made = output(run(Workspace.CLEAN_COVERAGE, """{"layer": "图斑", "gap": 1, "name": "拼好的"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "拼好的" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("POLYGON"), "areas: ${made["geometry"]}")
        assertEquals("EPSG:4547", made.getValue("srs").jsonPrimitive.content)
        val names = output(run(Workspace.FEATURES, """{"layer": "拼好的"}""")).getValue("features").jsonArray
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }
        assertEquals(listOf("丁", "丙", "乙", "甲"), names.sorted(), "each area with its values")
        assertEquals(Workspace.ALL_VALID, (run(Workspace.COVERAGE, """{"layer": "拼好的", "gap": 1}""") as Outcome.Failed).code, "fitting together now")
    }

    @Test
    fun areasThatShareAZigzagEdgeAreSimplifiedTogetherWithoutAGapOpening() {
        run(Workspace.CREATE, """{"name": "共边", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "图斑", "language": "zh", "template": "field-polygon", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "路线", "language": "zh", "template": "field-line"}""")
        run(Editing.START, """{"layer": "路线"}""")
        run(Editing.ADD, """{"layer": "路线", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {}}""")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.NOT_AREAS, (run(Workspace.SIMPLIFY, """{"layer": "路线", "metres": 20, "together": true}""") as Outcome.Failed).code, "lines")
        run(Editing.START, """{"layer": "图斑"}""")
        // 甲 and 乙 share the edge from (500100, 3390000) to (500100, 3390100), which zigzags 3 metres either way.
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500000, 3390000], [500100, 3390000], [500103, 3390025], [500097, 3390050], [500103, 3390075], [500100, 3390100], [500000, 3390100], [500000, 3390000]]]}, "properties": {"名称": "甲"}}""")
        run(Editing.ADD, """{"layer": "图斑", "geometry": {"type": "Polygon", "coordinates": [[[500100, 3390000], [500200, 3390000], [500200, 3390100], [500100, 3390100], [500103, 3390075], [500097, 3390050], [500103, 3390025], [500100, 3390000]]]}, "properties": {"名称": "乙"}}""")
        run(Editing.SAVE_ALL)

        val made = output(run(Workspace.SIMPLIFY, """{"layer": "图斑", "metres": 20, "name": "简图", "together": true}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "简图" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("POLYGON"), "areas: ${made["geometry"]}")
        val features = output(run(Workspace.FEATURES, """{"layer": "简图"}""")).getValue("features").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }
        assertEquals(setOf("甲", "乙"), features.keys, "with their values")
        for ((n, f) in features) {
            val g = f.getValue("geometry").jsonObject
            val ring = (if (g.getValue("type").jsonPrimitive.content == "MultiPolygon") g.getValue("coordinates").jsonArray[0] else g.getValue("coordinates")).jsonArray[0].jsonArray
            assertTrue(ring.size < 8, "$n lost the zigzag: $g")
        }
        assertEquals(Workspace.ALL_VALID, (run(Workspace.COVERAGE, """{"layer": "简图"}""") as Outcome.Failed).code, "still fitting together")
    }

    @Test
    fun aCheckedLayerMarksWhereAnAreaCrossesItselfWithTheReasonInTheLanguageGiven() {
        assertEquals("自相交", checkReason("Self-intersection", "zh"))
        assertEquals("Self-intersection", checkReason("Self-intersection", "en"))
        assertEquals("Something new", checkReason("Something new", "zh"), "a reason GeoCrew does not know stays as it is")
        assertEquals("问题2", reasonField("zh", listOf("名称", "问题")))
        run(Workspace.CREATE, """{"name": "检查", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.CHECK, """{"layer": "野外点"}""") as Outcome.Failed).code)
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.CHECK, """{"layer": "地块"}""") as Outcome.Failed).code, "an empty layer")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "好的"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.ALL_VALID, (run(Workspace.CHECK, """{"layer": "地块"}""") as Outcome.Failed).code, "nothing wrong")
        run(Editing.START, """{"layer": "地块"}""")
        // Drawn as a bow tie: its edges cross at (114.305, 30.605).
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.61], [114.31, 30.6], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "蝶形"}}""")
        assertEquals("unsaved", (run(Workspace.CHECK, """{"layer": "地块"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)

        val made = output(run(Workspace.CHECK, """{"layer": "地块", "name": "地块_问题", "language": "zh"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "地块_问题" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("POINT"), "points: ${made["geometry"]}")
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content)
        val features = output(run(Workspace.FEATURES, """{"layer": "地块_问题"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(1, features.size, "only the bow tie: $features")
        val properties = features.single().getValue("properties").jsonObject
        assertEquals("蝶形", properties.getValue("名称").jsonPrimitive.content, "with the feature's values")
        assertTrue(properties.getValue("问题").jsonPrimitive.content in setOf("自相交", "环自相交"), "the reason in Chinese: $properties")
        val point = features.single().getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(114.305, Math.round(point[0].jsonPrimitive.double * 1e6) / 1e6, "where the edges cross: $point")
        assertEquals(30.605, Math.round(point[1].jsonPrimitive.double * 1e6) / 1e6)
        assertTrue(output(run(Workspace.CURRENT)).getValue("layers").jsonArray.any { it.jsonObject.getValue("name").jsonPrimitive.content == "地块" }, "the layer itself stays")
    }

    @Test
    fun aLayerOfMultipartAreasIsSplitIntoOneFeatureAPart() {
        run(Workspace.CREATE, """{"name": "拆分", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        assertEquals(Workspace.NOT_MULTIPART, (run(Workspace.EXPLODE, """{"layer": "野外点"}""") as Outcome.Failed).code, "points of one part")
        assertEquals(Workspace.NOT_MULTIPART, (run(Workspace.EXPLODE, """{"layer": "地块"}""") as Outcome.Failed).code, "areas of one part")
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.61], [114.31, 30.6], [114.3, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "蝶形"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.41, 30.6], [114.41, 30.61], [114.4, 30.6]]]}, "properties": {"名称": "好的"}}""")
        run(Editing.SAVE_ALL)
        // Made valid, the bow tie is an area of two parts, and the layer holds multi-part areas.
        run(Workspace.MAKE_VALID, """{"layer": "地块", "name": "两块"}""")

        val made = output(run(Workspace.EXPLODE, """{"layer": "两块", "name": "一块一块"}""")).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "一块一块" }
        assertEquals("POLYGON", made.getValue("geometry").jsonPrimitive.content, "areas of one part each")
        val features = output(run(Workspace.FEATURES, """{"layer": "一块一块"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(
            listOf("好的", "蝶形", "蝶形"),
            features.map { it.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content }.sorted(),
            "each half of the tie a feature, with the tie's values",
        )
        assertTrue(features.all { it.getValue("geometry").jsonObject.getValue("type").jsonPrimitive.content == "Polygon" }, features.toString())
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "两块"}""")).getValue("features").jsonArray.size, "the layer itself stays")
    }

    @Test
    fun aSimplifiedLayerHasFewerVerticesWithinTheTolerance() {
        run(Workspace.CREATE, """{"name": "简化", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "轨迹", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val params = """{"layer": "轨迹", "metres": 5, "name": "轨迹_简化5米"}"""
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.SIMPLIFY, params) as Outcome.Failed).code, "an empty layer")
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.SIMPLIFY, """{"layer": "野外点", "metres": 5}""") as Outcome.Failed).code)
        // Along 30.6° N, wandering about a metre either side on the way.
        val wandering = "[[114.3, 30.6], [114.3005, 30.60001], [114.301, 30.59999], [114.3015, 30.60001], [114.302, 30.6]]"
        run(Editing.START, """{"layer": "轨迹"}""")
        run(Editing.ADD, """{"layer": "轨迹", "geometry": {"type": "LineString", "coordinates": $wandering}, "properties": {"名称": "上午"}}""")
        assertEquals("unsaved", (run(Workspace.SIMPLIFY, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.SIMPLIFY_DISTANCE, (run(Workspace.SIMPLIFY, """{"layer": "轨迹", "metres": 0}""") as Outcome.Failed).code)

        val made = output(run(Workspace.SIMPLIFY, params)).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "轨迹_简化5米" }
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content, "in the layer's own CRS")
        val line = output(run(Workspace.FEATURES, """{"layer": "轨迹_简化5米"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("上午", line.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "with its values")
        val coordinates = line.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.let { c ->
            if (c[0].jsonArray[0] is JsonArray) c[0].jsonArray else c
        }.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double }
        assertEquals(2, coordinates.size, "the wandering goes: $coordinates")
        assertEquals(114.3, coordinates.first().first, 1e-7)
        assertEquals(114.302, coordinates.last().first, 1e-7)
        // Within a metre's wandering, a smaller tolerance keeps it.
        val kept = output(run(Workspace.SIMPLIFY, """{"layer": "轨迹", "metres": 0.5, "name": "轨迹_简化"}""")).getValue("layers").jsonArray
        assertTrue(kept.any { it.jsonObject.getValue("name").jsonPrimitive.content == "轨迹_简化" })
        val close = output(run(Workspace.FEATURES, """{"layer": "轨迹_简化"}""")).getValue("features").jsonArray.single().jsonObject
            .getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(5, (if (close[0].jsonArray[0] is JsonArray) close[0].jsonArray else close).size)
    }

    @Test
    fun aDensifiedLayerHasNoSegmentLongerThanAsked() {
        run(Workspace.CREATE, """{"name": "加密", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val params = """{"layer": "断层", "metres": 50, "name": "断层_加密50米"}"""
        assertEquals(Workspace.NOTHING_TO_SIMPLIFY, (run(Workspace.DENSIFY, params) as Outcome.Failed).code, "an empty layer")
        assertEquals(Workspace.ONLY_POINTS, (run(Workspace.DENSIFY, """{"layer": "野外点", "metres": 50}""") as Outcome.Failed).code)
        // About 192 m along 30.6° N, in one segment.
        run(Editing.START, """{"layer": "断层"}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.302, 30.6]]}, "properties": {"名称": "F1"}}""")
        assertEquals("unsaved", (run(Workspace.DENSIFY, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.SIMPLIFY_DISTANCE, (run(Workspace.DENSIFY, """{"layer": "断层", "metres": 0}""") as Outcome.Failed).code)

        val made = output(run(Workspace.DENSIFY, params)).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "断层_加密50米" }
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content, "in the layer's own CRS")
        val line = output(run(Workspace.FEATURES, """{"layer": "断层_加密50米"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("F1", line.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "with its values")
        val coordinates = line.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.let { c ->
            if (c[0].jsonArray[0] is JsonArray) c[0].jsonArray else c
        }.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double }
        assertEquals(5, coordinates.size, "four segments of under 50 m: $coordinates")
        assertEquals(114.3, coordinates.first().first, 1e-7)
        assertEquals(114.302, coordinates.last().first, 1e-7)
        assertTrue(coordinates.all { Math.abs(it.second - 30.6) < 1e-6 }, "on the line as it was: $coordinates")
        // 50 m along 30.6° N is about 0.00052°.
        assertTrue(coordinates.zipWithNext().all { (a, b) -> b.first - a.first in 0.0..0.00052 }, "in order, none longer: $coordinates")
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "断层"}""")).getValue("features").jsonArray.single().jsonObject
            .getValue("geometry").jsonObject.getValue("coordinates").jsonArray.size, "the layer stays as it is")
    }

    @Test
    fun aLayersInfoGivesTheBoxAroundItsFeaturesWhenAsked() {
        run(Workspace.CREATE, """{"name": "范围", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        fun info(extent: Boolean) = output(run(Workspace.LAYER_INFO, """{"layer": "野外点", "extent": $extent}"""))
        assertEquals(JsonNull, info(true)["extent"], "no position, no box")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.75]}, "properties": {"点名": "D002"}}""")
        run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D003"}}""")
        assertEquals(listOf(114.3, 30.6, 114.4, 30.75), info(true).getValue("extent").jsonArray.map { it.jsonPrimitive.double }, "as edited, before saving")
        assertNull(info(false)["extent"], "read only when asked")
        assertNull(output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}"""))["extent"])
    }

    @Test
    fun aLayerIsCopiedWithItsFeaturesFieldsAndLook() {
        run(Workspace.CREATE, """{"name": "复制", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        run(Workspace.FIELD_OPTIONS, """{"layer": "野外点", "field": "岩性", "options": ["花岗岩", "灰岩"]}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "岩性": "灰岩"}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.7]}, "properties": {"点名": "D002"}}""")
        assertEquals("unsaved", (run(Workspace.LAYER_COPY, """{"layer": "野外点"}""") as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#e53935", "size": 9}}""")

        val about = output(run(Workspace.LAYER_COPY, """{"layer": "野外点", "name": "野外点 副本"}"""))
        val listed = about.getValue("layers").jsonArray.map { it.jsonObject }
        val copy = listed.single { it.getValue("name").jsonPrimitive.content == "野外点 副本" }
        assertEquals("EPSG:4490", copy.getValue("srs").jsonPrimitive.content)
        assertEquals("#e53935", copy.getValue("style").jsonObject.getValue("color").jsonPrimitive.content, "its look too")
        val features = output(run(Workspace.FEATURES, """{"layer": "野外点 副本"}""")).getValue("features").jsonArray.map { it.jsonObject }
        assertEquals(listOf("D001", "D002"), features.map { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.sorted())
        assertEquals("灰岩", features.single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == "D001" }
            .getValue("properties").jsonObject.getValue("岩性").jsonPrimitive.content)
        assertEquals(listOf(114.3, 30.6), features.single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == "D001" }
            .getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double })
        val options = output(run(Workspace.LAYER_INFO, """{"layer": "野外点 副本"}""")).getValue("fields").jsonArray.map { it.jsonObject }
            .single { it.getValue("name").jsonPrimitive.content == "岩性" }.getValue("options").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("花岗岩", "灰岩"), options, "with its drop-down list")

        // The two are apart: an edit of the copy leaves the original as it was.
        run(Editing.START, """{"layer": "野外点 副本"}""")
        run(Editing.ADD, """{"layer": "野外点 副本", "properties": {"点名": "D003"}}""")
        run(Editing.SAVE_ALL)
        assertEquals(2, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.size)
        // Numbered when the name is taken; named after the layer unless told.
        val names = output(run(Workspace.LAYER_COPY, """{"layer": "野外点", "name": "野外点 副本"}""")).getValue("layers").jsonArray
            .map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertTrue("野外点 副本 2" in names, "$names")
        assertTrue("野外点_copy" in output(run(Workspace.LAYER_COPY, """{"layer": "野外点"}""")).getValue("layers").jsonArray
            .map { it.jsonObject.getValue("name").jsonPrimitive.content })
    }

    @Test
    fun aBufferIsANewLayerOfAreasMeasuredInMetres() {
        run(Workspace.CREATE, """{"name": "缓冲", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val params = """{"layer": "野外点", "metres": 100, "name": "野外点_缓冲100米"}"""
        assertEquals(Workspace.NOTHING_TO_BUFFER, (run(Workspace.BUFFER, params) as Outcome.Failed).code, "an empty layer")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        assertEquals("unsaved", (run(Workspace.BUFFER, params) as Outcome.Failed).code, "only what is saved")
        run(Editing.SAVE_ALL)
        assertEquals(Workspace.BUFFER_DISTANCE, (run(Workspace.BUFFER, """{"layer": "野外点", "metres": 0}""") as Outcome.Failed).code)

        val about = output(run(Workspace.BUFFER, params))
        val made = about.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点_缓冲100米" }
        assertTrue(made.getValue("geometry").jsonPrimitive.content.contains("POLYGON"), "areas: ${made["geometry"]}")
        assertEquals("EPSG:4490", made.getValue("srs").jsonPrimitive.content, "in the layer's own CRS")
        val area = output(run(Workspace.FEATURES, """{"layer": "野外点_缓冲100米"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("D001", area.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content, "with its values")
        // A circle 200 m across: about 0.0018° of latitude, 0.0021° of longitude at 30.6° N.
        val ring = area.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.let { c ->
            (if (c[0].jsonArray[0] is JsonArray && c[0].jsonArray[0].jsonArray[0] is JsonArray) c[0].jsonArray[0] else c[0]).jsonArray
        }.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double }
        val across = ring.maxOf { it.second } - ring.minOf { it.second }
        val wide = ring.maxOf { it.first } - ring.minOf { it.first }
        assertEquals(200 / 110_850.0, across, 0.00003)
        assertEquals(200 / (111_320.0 * kotlin.math.cos(Math.toRadians(30.6))), wide, 0.00003)
        assertEquals(114.3, (ring.maxOf { it.first } + ring.minOf { it.first }) / 2, 0.00001, "round the point")

        // Again: a name taken is numbered.
        val again = output(run(Workspace.BUFFER, params)).getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertTrue("野外点_缓冲100米 2" in again, again.toString())
    }

    @Test
    fun exportsHoldWhatIsSaved() {
        run(Workspace.CREATE, """{"name": "出图", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "描述": "花岗岩露头"}}""")
        assertEquals("unsaved", (run(Workspace.EXPORT, """{"format": "gpkg"}""") as Outcome.Failed).code)
        run(Editing.SAVE, """{"layer": "野外点"}""")

        val gpkg = File(output(run(Workspace.EXPORT, """{"format": "gpkg"}""")).getValue("path").jsonPrimitive.content)
        assertEquals(File(root, "导出"), gpkg.parentFile)
        VectorDataset.open(gpkg.path).use { ds ->
            assertEquals(1, Json.parseToJsonElement(ds.features("野外点")).jsonArray.size, "the saved point is in the copy")
            assertEquals("delete", Json.parseToJsonElement(ds.sql("PRAGMA journal_mode")).jsonArray.single().jsonObject
                .getValue("properties").jsonObject.getValue("journal_mode").jsonPrimitive.content)
        }

        val kml = File(output(run(Workspace.EXPORT, """{"format": "kml"}""")).getValue("path").jsonPrimitive.content)
        val text = kml.readText()
        assertTrue(text.contains("花岗岩露头") && text.contains("114.3"), text)
        assertTrue(!text.contains("geocrew_"), "GeoCrew's own tables are not exported")
        assertIs<Outcome.Invalid>(run(Workspace.EXPORT, """{"format": "pdf"}"""))

        // One layer on its own, from its ⋮ menu (ADR 0017).
        run(Workspace.LAYER_CREATE, """{"name": "野外线", "language": "zh", "template": "field-line"}""")
        val one = File(output(run(Workspace.EXPORT, """{"format": "gpkg", "layer": "野外点"}""")).getValue("path").jsonPrimitive.content)
        assertTrue(one.name.startsWith("出图-野外点-") && one.name.endsWith(".gpkg"), one.name)
        VectorDataset.open(one.path).use { ds ->
            assertEquals(listOf("野外点"), ds.layers.toList(), "only that layer")
            assertEquals(1, Json.parseToJsonElement(ds.features("野外点")).jsonArray.size)
        }
        val oneKml = File(output(run(Workspace.EXPORT, """{"format": "kml", "layer": "野外点"}""")).getValue("path").jsonPrimitive.content)
        assertTrue(oneKml.readText().contains("花岗岩露头"))
        assertEquals(listOf(gpkg.name, kml.name, one.name, oneKml.name).sorted(), File(root, "导出").list()!!.sorted(), "nothing half-written stays")
        assertIs<Outcome.Failed>(run(Workspace.EXPORT, """{"format": "gpkg", "layer": "没有"}"""))
    }

    // GeoPackage's own count of features, which GDAL leaves behind when Android ends the app, is put right (backlog).
    @Test
    fun theFeatureCountQgisReadsIsPutRight() {
        run(Workspace.CREATE, """{"name": "计数", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        for (n in 1..2) run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D00$n"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        val file = File(root, "工程/计数/计数.gpkg")
        fun count(): String? = VectorDataset.open(file.path).use { ds ->
            Json.parseToJsonElement(ds.sql("SELECT feature_count FROM gpkg_ogr_contents WHERE table_name = '野外点'")).jsonArray.single()
                .jsonObject.getValue("properties").jsonObject.getValue("feature_count").jsonPrimitive.content
        }
        assertEquals("2", count(), "after a save")

        // As left behind by an app ended without closing the file.
        run(Workspace.CLOSE)
        VectorDataset.open(file.path, update = true).use { it.sql("UPDATE gpkg_ogr_contents SET feature_count = 99 WHERE table_name = '野外点'") }
        assertEquals("99", count())
        run(Workspace.OPEN, """{"name": "计数"}""")
        assertEquals("2", count(), "put right when the project opens")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"点名": "D003"}}""")
        run(Editing.SAVE, """{"layer": "野外点"}""")
        assertEquals("3", count(), "and at every save")
    }

    // Users add the fields they need: a hydrogeologist the depth to water, say.
    @Test
    fun usersAddTheirOwnFields() {
        run(Workspace.CREATE, """{"name": "水文", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "S001"}}""")
        val field = """{"layer": "野外点", "name": "水位埋深", "type": "real"}"""
        assertEquals("unsaved", (run(Workspace.FIELD_ADD, field) as Outcome.Failed).code, "not with unsaved edits")
        run(Editing.SAVE, """{"layer": "野外点"}""")

        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, field), "a layer being edited with nothing unsaved stops editing first")
        val layer = output(run(Workspace.FEATURES, """{"layer": "野外点"}"""))
        val types = layer.getValue("fields").jsonArray.associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("type").jsonPrimitive.content }
        assertEquals("real", types["水位埋深"])
        assertEquals(false, layer.getValue("editing").jsonPrimitive.content.toBoolean())

        run(Editing.START, """{"layer": "野外点"}""")
        val fid = layer.getValue("features").jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content
        assertIs<Outcome.Done>(run(Editing.VALUES, """{"layer": "野外点", "fid": $fid, "values": {"水位埋深": 3.25}}"""))
        run(Editing.SAVE, """{"layer": "野外点"}""")
        val saved = output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals(3.25, saved.getValue("properties").jsonObject.getValue("水位埋深").jsonPrimitive.content.toDouble())

        assertIs<Outcome.Failed>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "点名", "type": "string"}"""), "names are unique")
        assertIs<Outcome.Failed>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "GEOM", "type": "string"}"""), "the geometry column")
        assertIs<Outcome.Invalid>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "x", "type": "blob"}"""))
    }

    // A field is renamed or deleted as in QGIS: renamed, it keeps its values, its id and its place in the style.
    @Test
    fun fieldsAreRenamedAndDeleted() {
        run(Workspace.CREATE, """{"name": "改字段", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        fun ids(): Map<String, String> = VectorDataset.open(File(root, "工程/改字段/改字段.gpkg").path).use { ds ->
            Json.parseToJsonElement(ds.sql("SELECT column_name, id FROM geocrew_fields WHERE table_name = '野外点'")).jsonArray.associate { row ->
                val p = row.jsonObject.getValue("properties").jsonObject
                p.getValue("column_name").jsonPrimitive.content to p.getValue("id").jsonPrimitive.content
            }
        }
        fun fields() = output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("fields").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        fun style() = output(run(Workspace.CURRENT)).getValue("layers").jsonArray.single().jsonObject.getValue("style").jsonObject
        val id = ids().getValue("岩性")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D001", "岩性": "花岗岩"}}""")
        val rename = """{"layer": "野外点", "field": "岩性", "to": "岩石"}"""
        assertEquals("unsaved", (run(Workspace.FIELD_RENAME, rename) as Outcome.Failed).code, "not with unsaved edits")
        assertEquals("unsaved", (run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "岩性"}""") as Outcome.Failed).code)
        run(Editing.SAVE, """{"layer": "野外点"}""")
        val classes = """[{"value": "花岗岩", "color": "#e53935"}]"""
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1e88e5", "field": "岩性", "classes": $classes, "label": "岩性"}}""")

        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, rename))
        assertEquals(listOf("点名", "描述", "岩石"), fields(), "in its place")
        val saved = output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("features").jsonArray.single().jsonObject
        assertEquals("花岗岩", saved.getValue("properties").jsonObject.getValue("岩石").jsonPrimitive.content, "its values stay")
        assertEquals(id, ids()["岩石"], "and its id")
        assertEquals(listOf("岩石", "岩石"), listOf("field", "label").map { style().getValue(it).jsonPrimitive.content }, "the style follows it")
        assertIs<Outcome.Done>(
            run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1e88e5", "field": "岩石", "classes": $classes, "label": "岩石"}}"""),
            "and can be set again",
        )

        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "描述", "to": "Note"}"""))
        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "Note", "to": "NOTE"}"""), "a change of case")
        assertEquals(listOf("点名", "NOTE", "岩石"), fields())
        for (to in listOf("点名", "岩石", "FID", "geom", "", "NOTE")) {
            assertIs<Outcome.Failed>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "NOTE", "to": "$to"}"""), "not to $to")
        }
        assertIs<Outcome.Failed>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "描述", "to": "说明"}"""), "no such field")
        assertIs<Outcome.Invalid>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "NOTE"}"""))

        assertIs<Outcome.Done>(run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "岩石"}"""))
        assertEquals(listOf("点名", "NOTE"), fields())
        assertNull(ids()["岩石"], "its id goes with it")
        val plain = style()
        assertEquals("single", plain.getValue("kind").jsonPrimitive.content, "drawn in one colour again")
        assertEquals("#1e88e5", plain.getValue("color").jsonPrimitive.content)
        assertTrue(listOf("field", "classes", "label").none { it in plain }, "labelled as by default")
        assertIs<Outcome.Failed>(run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "岩石"}"""), "gone")
        assertIs<Outcome.Failed>(run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "fid"}"""), "not the fid")

        run(Workspace.CLOSE)
        assertIs<Outcome.Done>(run(Workspace.OPEN, """{"name": "改字段"}"""), "the project opens as before")
        assertEquals(listOf("点名", "NOTE"), fields())
    }

    // A number field's range is a GeoPackage range constraint (ADR 0004): GDAL reads it as a field domain, edits keep to it
    // from when it is set, fields with the same range share one, and it follows its field and its layer.
    @Test
    fun fieldRangesAreGeoPackageConstraints() {
        run(Workspace.CREATE, """{"name": "范围", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "倾角", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "倾向", "type": "integer"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "走向", "type": "integer"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        fun ranges(layer: String) = output(run(Workspace.LAYER_INFO, """{"layer": "$layer"}""")).getValue("fields").jsonArray
            .associate { f -> f.jsonObject.getValue("name").jsonPrimitive.content to ValueRange.of(f.jsonObject["range"]) }
        fun range(layer: String, field: String, ends: String = "") = run(Workspace.FIELD_RANGE, """{"layer": "$layer", "field": "$field"$ends}""")
        assertIs<Outcome.Done>(range("野外点", "倾角", """, "min": 0, "max": 90"""), "while the layer is being edited")
        assertIs<Outcome.Done>(range("野外点", "倾向", """, "min": 0, "max": 360"""))
        assertIs<Outcome.Done>(range("野外点", "走向", """, "min": 0, "max": 360"""))
        assertIs<Outcome.Failed>(range("野外点", "点名", """, "min": 0"""), "only number fields")
        assertIs<Outcome.Failed>(range("野外点", "倾角", """, "min": 90, "max": 0"""), "the right way round")
        assertEquals(ValueRange(0.0, 90.0), ranges("野外点")["倾角"])
        assertNull(ranges("野外点")["点名"])

        assertIs<Outcome.Failed>(run(Editing.ADD, """{"layer": "野外点", "properties": {"倾角": 95}}"""), "kept to at once")
        assertIs<Outcome.Done>(run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D001", "倾角": 90, "倾向": 0}}"""))
        run(Editing.SAVE, """{"layer": "野外点"}""")

        val path = File(root, "工程/范围/范围.gpkg").path
        fun constraints() = VectorDataset.open(path).use { ds ->
            Json.parseToJsonElement(ds.sql("SELECT constraint_name FROM gpkg_data_column_constraints ORDER BY constraint_name")).jsonArray
                .map { it.jsonObject.getValue("properties").jsonObject.getValue("constraint_name").jsonPrimitive.content }
        }
        assertEquals(listOf("[0, 360]", "[0, 90]"), constraints(), "fields with the same range share it")
        // GDAL reads it as a range field domain, which is how QGIS gets it.
        val info = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("vector", "info", "--format", "json", path))).jsonObject
        val dip = info.getValue("layers").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "野外点" }
            .getValue("fields").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "倾角" }
        assertEquals("[0, 90]", dip["domainName"]?.jsonPrimitive?.content, info.toString())
        val domain = info.getValue("domains").jsonObject.getValue("[0, 90]").jsonObject
        assertEquals(listOf(0.0, 90.0), listOf("minValue", "maxValue").map { domain.getValue(it).jsonPrimitive.double }, domain.toString())

        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "倾角", "to": "倾角2"}"""))
        assertEquals(ValueRange(0.0, 90.0), ranges("野外点")["倾角2"], "it follows its field")
        assertIs<Outcome.Done>(run(Workspace.LAYER_RENAME, """{"layer": "野外点", "to": "产状点"}"""))
        assertEquals(ValueRange(0.0, 90.0), ranges("产状点")["倾角2"], "and its layer")
        assertIs<Outcome.Done>(run(Workspace.LAYER_CREATE, """{"name": "产状点2", "like": "产状点"}"""))
        assertEquals(ValueRange(0.0, 360.0), ranges("产状点2")["倾向"], "a layer made like it has it too")

        // A constraint goes once no field uses it.
        assertIs<Outcome.Done>(run(Workspace.FIELD_DELETE, """{"layer": "产状点", "field": "倾角2"}"""))
        assertEquals(listOf("[0, 360]", "[0, 90]"), constraints(), "产状点2 still has [0, 90]")
        assertIs<Outcome.Done>(range("产状点2", "倾角2"), "no ends: any number")
        assertNull(ranges("产状点2")["倾角2"])
        assertEquals(listOf("[0, 360]"), constraints())
        assertIs<Outcome.Done>(run(Workspace.LAYER_DELETE, """{"layer": "产状点2"}"""))
        assertEquals(listOf("[0, 360]"), constraints(), "产状点 still has [0, 360]")

        run(Workspace.CLOSE)
        assertIs<Outcome.Done>(run(Workspace.OPEN, """{"name": "范围"}"""), "the project opens as before")
        assertEquals(ValueRange(0.0, 360.0), ranges("产状点")["走向"])
    }

    // A text field's options are a GeoPackage enum constraint (ADR 0004): GDAL reads them as a coded field domain, edits
    // keep to them from when they are set, fields with the same options share them, and they follow their field and layer.
    @Test
    fun fieldOptionsAreGeoPackageEnums() {
        run(Workspace.CREATE, """{"name": "选项", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "围岩", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "倾角", "type": "real"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        fun options(layer: String) = output(run(Workspace.LAYER_INFO, """{"layer": "$layer"}""")).getValue("fields").jsonArray
            .associate { f -> f.jsonObject.getValue("name").jsonPrimitive.content to f.jsonObject["options"]?.jsonArray?.map { it.jsonPrimitive.content } }
        fun set(layer: String, field: String, options: String) = run(Workspace.FIELD_OPTIONS, """{"layer": "$layer", "field": "$field", "options": $options}""")
        val kept = output(set("野外点", "岩性", """["花岗岩", " 灰岩 ", "", "花岗岩"]""")).getValue("options").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("花岗岩", "灰岩"), kept, "blank and repeated ones go, while the layer is being edited")
        assertIs<Outcome.Done>(set("野外点", "围岩", """["花岗岩", "灰岩"]"""))
        assertIs<Outcome.Failed>(set("野外点", "倾角", """["30"]"""), "only text fields")
        assertEquals(listOf("花岗岩", "灰岩"), options("野外点")["岩性"])
        assertNull(options("野外点")["点名"])
        assertIs<Outcome.Done>(run(Workspace.FIELD_RANGE, """{"layer": "野外点", "field": "岩性"}"""), "no range for a text field")
        assertEquals(listOf("花岗岩", "灰岩"), options("野外点")["岩性"], "leaves its options as they are")

        assertIs<Outcome.Failed>(run(Editing.ADD, """{"layer": "野外点", "properties": {"岩性": "砂岩"}}"""), "kept to at once")
        assertIs<Outcome.Done>(run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D001", "岩性": "灰岩"}}"""))
        run(Editing.SAVE, """{"layer": "野外点"}""")

        val path = File(root, "工程/选项/选项.gpkg").path
        fun constraints() = VectorDataset.open(path).use { ds ->
            Json.parseToJsonElement(ds.sql("SELECT DISTINCT constraint_name FROM gpkg_data_column_constraints ORDER BY constraint_name")).jsonArray
                .map { it.jsonObject.getValue("properties").jsonObject.getValue("constraint_name").jsonPrimitive.content }
        }
        assertEquals(listOf("{花岗岩, 灰岩}"), constraints(), "fields with the same options share them")
        // GDAL reads them as a coded field domain, which is how QGIS gets them.
        val info = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("vector", "info", "--format", "json", path))).jsonObject
        val rock = info.getValue("layers").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "野外点" }
            .getValue("fields").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "岩性" }
        assertEquals("{花岗岩, 灰岩}", rock["domainName"]?.jsonPrimitive?.content, info.toString())
        val domain = info["domains"]?.jsonObject?.get("{花岗岩, 灰岩}")?.jsonObject ?: error("no domain in ${info["domains"]}")
        assertEquals("coded", domain["type"]?.jsonPrimitive?.content, domain.toString())
        assertEquals(setOf("花岗岩", "灰岩"), domain["codedValues"]?.jsonObject?.keys, domain.toString())

        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "岩性", "to": "岩石"}"""))
        assertEquals(listOf("花岗岩", "灰岩"), options("野外点")["岩石"], "they follow their field")
        assertIs<Outcome.Done>(run(Workspace.LAYER_CREATE, """{"name": "泉点", "like": "野外点"}"""))
        assertEquals(listOf("花岗岩", "灰岩"), options("泉点")["岩石"], "a layer made like it has them too")

        assertIs<Outcome.Done>(set("野外点", "围岩", """["灰岩", "花岗岩"]"""))
        assertEquals(listOf("灰岩", "花岗岩"), options("野外点")["围岩"], "in their order")
        assertEquals(listOf("{灰岩, 花岗岩}", "{花岗岩, 灰岩}"), constraints())
        assertIs<Outcome.Done>(set("野外点", "围岩", "[]"), "none: any text")
        assertNull(options("野外点")["围岩"])
        assertEquals(listOf("{花岗岩, 灰岩}"), constraints(), "options no field uses go")
        run(Editing.START, """{"layer": "野外点"}""")
        assertIs<Outcome.Done>(run(Editing.ADD, """{"layer": "野外点", "properties": {"围岩": "砂岩"}}"""))
        run(Editing.SAVE, """{"layer": "野外点"}""")

        run(Workspace.CLOSE)
        assertIs<Outcome.Done>(run(Workspace.OPEN, """{"name": "选项"}"""), "the project opens as before")
        assertEquals(listOf("花岗岩", "灰岩"), options("泉点")["岩石"])
    }

    // An option with a slash in it, as rock names often have: the constraint's name has none (a full-width one in its
    // place), and GDAL still reads the options as they are.
    @Test
    fun optionsWithASlashNameTheirConstraintWithoutOne() {
        run(Workspace.CREATE, """{"name": "斜杠", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        assertIs<Outcome.Done>(run(Workspace.FIELD_OPTIONS, """{"layer": "野外点", "field": "岩性", "options": ["砂岩/泥岩", "灰岩"]}"""))
        val path = File(root, "工程/斜杠/斜杠.gpkg").path
        val info = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("vector", "info", "--format", "json", path))).jsonObject
        val rock = info.getValue("layers").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "野外点" }
            .getValue("fields").jsonArray.map { it.jsonObject }.single { it["name"]?.jsonPrimitive?.content == "岩性" }
        assertEquals("{砂岩／泥岩, 灰岩}", rock["domainName"]?.jsonPrimitive?.content, info.toString())
        // GDAL's JSON output splits keys at "/", so the values are read from the table itself.
        val values = VectorDataset.open(path).use { ds ->
            Json.parseToJsonElement(ds.sql("SELECT value FROM gpkg_data_column_constraints WHERE constraint_name = '{砂岩／泥岩, 灰岩}' ORDER BY value")).jsonArray
                .map { it.jsonObject.getValue("properties").jsonObject.getValue("value").jsonPrimitive.content }
        }
        assertEquals(listOf("灰岩", "砂岩/泥岩").sorted(), values.sorted())
    }

    @Test
    fun aLayerSaysItsFieldsAndCount() {
        run(Workspace.CREATE, """{"name": "信息", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        val empty = output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}"""))
        assertEquals(listOf("点名", "描述"), empty.getValue("fields").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        assertEquals(0L, empty.getValue("count").jsonPrimitive.content.toLong())
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "D001"}}""")
        assertEquals(1L, output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("count").jsonPrimitive.content.toLong(), "as edited")
        assertEquals(true, output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("modified").jsonPrimitive.content.toBoolean(), "not saved yet")
        assertEquals(true, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("projectModified").jsonPrimitive.content.toBoolean())
        assertIs<Outcome.Done>(run(Editing.SAVE_ALL, "{}"))
        assertEquals(false, output(run(Workspace.FEATURES, """{"layer": "野外点"}""")).getValue("projectModified").jsonPrimitive.content.toBoolean())
        assertEquals(false, output(run(Workspace.LAYER_INFO, """{"layer": "野外点"}""")).getValue("modified").jsonPrimitive.content.toBoolean(), "saved")
    }

    // A point put in the wrong layer goes to the right one, every value with it.
    @Test
    fun aPointMovesToALayerMadeLikeItsOwn() {
        run(Workspace.CREATE, """{"name": "转移", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "流量", "type": "real"}""")
        run(Workspace.LAYER_CREATE, """{"name": "泉点", "like": "野外点"}""")
        val springs = output(run(Workspace.LAYER_INFO, """{"layer": "泉点"}"""))
        assertEquals(listOf("点名", "描述", "流量"), springs.getValue("fields").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.START, """{"layer": "泉点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "S1", "流量": 2.5}}""")
        val moved = output(run(Editing.MOVE, """{"layer": "野外点", "fid": -1, "to": "泉点"}"""))
        assertTrue(moved.getValue("dropped").jsonArray.isEmpty(), "nothing lost")
        assertIs<Outcome.Done>(run(Editing.SAVE_ALL))
        val target = workspace.current!!.target("泉点").store.features().single()
        assertEquals(JsonPrimitive(2.5), target.properties["流量"])
        assertEquals(0L, workspace.current!!.count("野外点"))

        // Into a layer in Gauss-Kruger the position is put into its CRS by PROJ.
        run(Workspace.LAYER_CREATE, """{"name": "测点", "language": "zh", "srs": "EPSG:4547"}""")
        run(Editing.START, """{"layer": "测点"}""")
        val added = output(run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "S2"}}"""))
        val fid = added.getValue("fid").jsonPrimitive.content
        assertIs<Outcome.Done>(run(Editing.MOVE, """{"layer": "野外点", "fid": $fid, "to": "测点"}"""))
        assertIs<Outcome.Done>(run(Editing.SAVE_ALL))
        val xy = workspace.current!!.target("测点").store.features().single().geometry!!.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        val expected = Crs.transform("EPSG:4490", "EPSG:4547", doubleArrayOf(114.3, 30.6))
        assertEquals(expected[0], xy[0], 0.01)
        assertEquals(expected[1], xy[1], 0.01)
        assertTrue(xy[0] > 100_000 && xy[1] > 3_000_000, "metres, not degrees: $xy")
    }

    // A geometry collection's parts move too, not only geometries with coordinates of their own.
    @Test
    fun aGeometryCollectionIsTransformedPartByPart() {
        val collection = Json.parseToJsonElement(
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [114.3, 30.6]}, {"type": "LineString", "coordinates": [[114.3, 30.6], [114.4, 30.7]]}]}""",
        ).jsonObject
        val moved = Crs.transform(listOf(collection), "EPSG:4490", "EPSG:4547").single()!!
        val expected = Crs.transform("EPSG:4490", "EPSG:4547", doubleArrayOf(114.3, 30.6))
        val parts = moved.getValue("geometries").jsonArray.map { it.jsonObject }
        val point = parts[0].getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        assertEquals(expected[0], point[0], 0.01)
        assertEquals(expected[1], point[1], 0.01)
        val start = parts[1].getValue("coordinates").jsonArray[0].jsonArray.map { it.jsonPrimitive.double }
        assertEquals(expected[0], start[0], 0.01, "the line's too")
    }

    // Gauss-Kruger is stored as such; the map gets longitude and latitude.
    @Test
    fun aLayerInAnotherCrsShowsInLongitudeAndLatitude() {
        run(Workspace.CREATE, """{"name": "高斯", "language": "zh"}""")
        val made = output(run(Workspace.LAYER_CREATE, """{"name": "测点", "language": "zh", "srs": "EPSG:4547"}"""))
        assertEquals("EPSG:4547", made.getValue("layers").jsonArray.single().jsonObject.getValue("srs").jsonPrimitive.content)
        run(Editing.START, """{"layer": "测点"}""")
        run(Editing.ADD, """{"layer": "测点", "geometry": {"type": "Point", "coordinates": [500000, 3320000]}, "properties": {"点名": "G1"}}""")
        val shown = output(run(Workspace.FEATURES, """{"layer": "测点", "srs": "EPSG:4490"}"""))
        assertEquals("EPSG:4490", shown.getValue("srs").jsonPrimitive.content)
        val xy = shown.getValue("features").jsonArray.single().jsonObject.getValue("geometry").jsonObject.getValue("coordinates").jsonArray
        assertEquals(114.0, xy[0].jsonPrimitive.content.toDouble(), 1e-9, "the central meridian")
        assertTrue(xy[1].jsonPrimitive.content.toDouble() in 29.9..30.1)
        val stored = output(run(Workspace.FEATURES, """{"layer": "测点"}"""))
        assertEquals("EPSG:4547", stored.getValue("srs").jsonPrimitive.content)

        val back = output(run(Workspace.CRS_TRANSFORM, """{"from": "EPSG:4490", "to": "EPSG:4547", "xy": [114.0, 30.0]}"""))
        assertEquals(500000.0, back.getValue("xy").jsonArray[0].jsonPrimitive.content.toDouble(), 1e-6)
        assertEquals(true, output(run(Workspace.CRS_DESCRIBE, """{"srs": "EPSG:4547"}""")).getValue("projected").jsonPrimitive.content.toBoolean())
        assertIs<Outcome.Failed>(run(Workspace.LAYER_CREATE, """{"name": "坏", "srs": "EPSG:999999"}"""), "an unknown CRS")
        assertIs<Outcome.Failed>(run(Workspace.CRS_DESCRIBE, """{"srs": "nonsense"}"""))
        // The CGCS2000 Gauss-Kruger codes the new-layer dialog picks from the map's longitude.
        fun name(code: Int) = output(run(Workspace.CRS_DESCRIBE, """{"srs": "EPSG:$code"}""")).getValue("name").jsonPrimitive.content
        assertEquals("CGCS2000 / 3-degree Gauss-Kruger zone 38", name(4526))
        assertEquals("CGCS2000 / 3-degree Gauss-Kruger CM 114E", name(4547))
        assertEquals("CGCS2000 / Gauss-Kruger zone 19", name(4497))
        assertEquals("CGCS2000 / Gauss-Kruger CM 111E", name(4508))

        // A Gauss projection with a central meridian of its own: named, on CGCS2000, and at 114°E as EPSG:4547 is.
        val local = GaussCrs.wkt(114.0)
        val described = output(run(Workspace.CRS_DESCRIBE, buildJsonObject { put("srs", local) }.toString()))
        assertEquals("CGCS2000 / Gauss-Kruger CM 114E", described.getValue("name").jsonPrimitive.content)
        assertEquals(true, described.getValue("projected").jsonPrimitive.content.toBoolean())
        fun projected(to: String) = output(run(Workspace.CRS_TRANSFORM, buildJsonObject { put("from", "EPSG:4490"); put("to", to); put("xy", JsonArray(listOf(JsonPrimitive(114.5), JsonPrimitive(30.0)))) }.toString()))
            .getValue("xy").jsonArray.map { it.jsonPrimitive.double }
        val (x, y) = projected(local)
        val (x4547, y4547) = projected("EPSG:4547")
        assertEquals(x4547, x, 1e-6)
        assertEquals(y4547, y, 1e-6)
    }

    // As in QGIS's layer panel: shown or not, how opaque, and which is on top; kept in the project.
    @Test
    fun layersShowAsSetAndKeepIt() {
        run(Workspace.CREATE, """{"name": "显示", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}""")
        run(Workspace.LAYER_DISPLAY, """{"layer": "野外点", "visible": false, "opacity": 0.5}""")
        run(Workspace.BASEMAP_DISPLAY, """{"basemap": "cia", "visible": false}""")
        val ordered = output(run(Workspace.LAYER_ORDER, """{"layers": ["泉点", "野外点"]}"""))
        assertEquals(listOf("泉点", "野外点"), ordered.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        assertIs<Outcome.Failed>(run(Workspace.LAYER_ORDER, """{"layers": ["泉点"]}"""), "every layer once")
        val withNew = output(run(Workspace.LAYER_CREATE, """{"name": "路线点", "language": "zh"}"""))
        assertEquals("路线点", withNew.getValue("layers").jsonArray.first().jsonObject.getValue("name").jsonPrimitive.content, "a new layer goes on top")
        run(Workspace.LAYER_ORDER, """{"layers": ["泉点", "野外点", "路线点"]}""")
        assertFalse(run(Workspace.LAYER_DISPLAY, """{"layer": "泉点", "opacity": 2}""") is Outcome.Done, "opacity goes from 0 to 1")
        run(Workspace.CLOSE)

        val again = output(run(Workspace.OPEN, """{"name": "显示"}"""))
        val layers = again.getValue("layers").jsonArray.map { it.jsonObject }
        assertEquals(listOf("泉点", "野外点", "路线点"), layers.map { it.getValue("name").jsonPrimitive.content })
        assertEquals("false", layers[1].getValue("visible").jsonPrimitive.content)
        assertEquals(0.5, layers[1].getValue("opacity").jsonPrimitive.content.toDouble())
        val basemaps = again.getValue("basemaps").jsonArray.map { it.jsonObject }.associateBy { it.getValue("id").jsonPrimitive.content }
        assertEquals("true", basemaps.getValue("img").getValue("visible").jsonPrimitive.content)
        assertEquals("false", basemaps.getValue("cia").getValue("visible").jsonPrimitive.content)
    }

    // GeoPackage's own tables must follow, or QGIS sees a broken file.
    @Test
    fun layersAreRenamedAndDeletedCleanly() {
        run(Workspace.CREATE, """{"name": "改名", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "临时", "language": "zh"}""")
        run(Workspace.LAYER_DISPLAY, """{"layer": "野外点", "opacity": 0.4}""")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001"}}""")
        assertEquals("unsaved", (run(Workspace.LAYER_RENAME, """{"layer": "野外点", "to": "泉点"}""") as Outcome.Failed).code)
        run(Editing.SAVE_ALL)

        val renamed = output(run(Workspace.LAYER_RENAME, """{"layer": "野外点", "to": "泉点"}"""))
        val springs = renamed.getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "泉点" }
        assertEquals(0.4, springs.getValue("opacity").jsonPrimitive.content.toDouble(), "the display stays with the layer")
        assertEquals("D001", workspace.current!!.target("泉点").store.features().single().properties.getValue("点名").jsonPrimitive.content)
        assertIs<Outcome.Failed>(run(Workspace.LAYER_RENAME, """{"layer": "泉点", "to": "临时"}"""), "the name is taken")
        assertIs<Outcome.Done>(run(Workspace.LAYER_RENAME, """{"layer": "临时", "to": "临时a"}"""))
        assertIs<Outcome.Done>(run(Workspace.LAYER_RENAME, """{"layer": "临时a", "to": "临时A"}"""), "only the case changes")

        val deleted = output(run(Workspace.LAYER_DELETE, """{"layer": "临时A"}"""))
        assertEquals(listOf("泉点"), deleted.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        run(Workspace.CLOSE)
        val path = File(root, "工程/改名/改名.gpkg").path
        val contents = VectorDataset.open(path).use { ds ->
            Json.parseToJsonElement(ds.sql("SELECT table_name FROM gpkg_contents ORDER BY table_name")).jsonArray
                .map { it.jsonObject.getValue("properties").jsonObject.getValue("table_name").jsonPrimitive.content }
        }
        assertEquals(listOf("泉点"), contents.filter { !it.startsWith("geocrew_") }, "GeoPackage's register follows: $contents")
        assertIs<Outcome.Done>(run(Workspace.OPEN, """{"name": "改名"}"""))
        assertIs<Outcome.Done>(run(Workspace.EXPORT, """{"format": "kml"}"""))
    }

    @Test
    fun bookmarksAreSavedInTheProject() {
        run(Workspace.CREATE, """{"name": "书签", "language": "zh"}""")
        assertEquals(0, output(run(Workspace.BOOKMARKS)).getValue("bookmarks").jsonArray.size, "none yet")
        run(Workspace.BOOKMARK_ADD, """{"name": "一号剖面", "longitude": 114.3, "latitude": 30.6, "zoom": 15}""")
        val added = output(run(Workspace.BOOKMARK_ADD, """{"name": " 二号 ", "longitude": 114.4, "latitude": 30.7, "zoom": 12.5, "bearing": 30}"""))
        val second = added.getValue("bookmarks").jsonArray[1].jsonObject
        assertEquals("二号", second.getValue("name").jsonPrimitive.content, "the name is trimmed")
        assertEquals(30.0, second.getValue("bearing").jsonPrimitive.content.toDouble())
        assertIs<Outcome.Failed>(run(Workspace.BOOKMARK_ADD, """{"name": " ", "longitude": 114.4, "latitude": 30.7, "zoom": 12}"""), "a name is needed")

        run(Workspace.CLOSE)
        assertIs<Outcome.Done>(run(Workspace.OPEN, """{"name": "书签"}"""))
        val listed = run(Workspace.BOOKMARKS)
        assertIs<Outcome.Done>(listed, listed.toString())
        val kept = output(listed).getValue("bookmarks").jsonArray.map { it.jsonObject }
        assertEquals(listOf("一号剖面", "二号"), kept.map { it.getValue("name").jsonPrimitive.content }, "kept in the file")
        val first = kept[0].getValue("id").jsonPrimitive.content
        val left = output(run(Workspace.BOOKMARK_DELETE, "{\"id\": $first}")).getValue("bookmarks").jsonArray
        assertEquals(listOf("二号"), left.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        assertIs<Outcome.Failed>(run(Workspace.BOOKMARK_DELETE, "{\"id\": $first}"), "already gone")
    }

    // The CRS picker searches all of PROJ's CRSs, in Chinese words too.
    @Test
    fun crsSearchFindsByCodeNameChineseAndPlace() {
        fun found(params: String): List<JsonObject> {
            val outcome = run(Workspace.CRS_SEARCH, params)
            assertIs<Outcome.Done>(outcome, "$params: $outcome")
            return outcome.output.jsonObject.getValue("crs").jsonArray.map { it.jsonObject }
        }
        fun srs(params: String) = found(params).map { it.getValue("srs").jsonPrimitive.content }

        assertEquals("EPSG:4547", srs("""{"text": "4547"}""").first(), "a code comes first")
        assertEquals("EPSG:4547", srs("""{"text": "epsg:4547"}""").first())
        val year = srs("""{"text": "2000"}""")
        assertTrue("EPSG:2000" !in year && "EPSG:4490" in year, "2000 is CGCS2000's year, not EPSG:2000")
        val wgs = found("""{"text": "WGS84"}""").first { it.getValue("srs").jsonPrimitive.content == "EPSG:4326" }
        assertEquals("WGS 84", wgs.getValue("name").jsonPrimitive.content, "spaces don't matter")
        assertEquals("geographic 2D", wgs.getValue("type").jsonPrimitive.content)
        assertTrue("EPSG:4610" in srs("""{"text": "西安80"}"""), "Xian 1980 from Chinese")
        assertTrue("EPSG:4214" in srs("""{"text": "北京54"}"""), "Beijing 1954 from Chinese")
        assertEquals(listOf("EPSG:4526"), srs("""{"text": "国家2000 高斯 38带"}"""), "zone 38 of the 3-degree zones")
        assertEquals(listOf("EPSG:4547"), srs("""{"text": "2000 三度带 中央经线114"}"""))

        // Where the map is: only the zones that apply there, and an area to show.
        val here = found("""{"text": "cgcs2000 3度带", "near": [114.3, 30.6]}""")
        assertEquals(setOf("EPSG:4526", "EPSG:4547"), here.map { it.getValue("srs").jsonPrimitive.content }.toSet())
        assertTrue(here.all { it.getValue("area").jsonPrimitive.content.startsWith("China") })
        assertTrue(srs("""{"near": [114.3, 30.6]}""").size > 20, "every CRS for the place, with no words")
        assertTrue(srs("""{"text": "2000", "kinds": ["geographic"]}""").all { it != "EPSG:4547" }, "no projected CRS")

        assertEquals(listOf("EPSG:4490", "EPSG:4547"), srs("""{"srs": ["EPSG:4490", "EPSG:999999", "EPSG:4547"]}"""), "by code, unknown ones left out")
        assertEquals(emptyList(), srs("""{"text": ""}"""))
        assertIs<Outcome.Failed>(run(Workspace.CRS_SEARCH, """{"near": [114.3]}"""))
    }

    // Lines and areas, not only points: drawn, saved, read back and exported.
    @Test
    fun lineAndPolygonLayersKeepTheirShapes() {
        run(Workspace.CREATE, """{"name": "线面", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "template": "field-line", "language": "zh"}""")
        val made = output(run(Workspace.LAYER_CREATE, """{"name": "露头", "template": "field-polygon", "language": "zh"}"""))
        val kinds = made.getValue("layers").jsonArray.associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("geometry").jsonPrimitive.content }
        assertEquals(mapOf("断层" to "LINESTRING", "露头" to "POLYGON"), kinds)
        assertEquals(listOf("名称", "描述"), workspace.current!!.target("断层").store.fields.map { it.name })

        run(Editing.START, """{"layer": "断层"}""")
        run(Editing.START, """{"layer": "露头"}""")
        val line = """{"type": "LineString", "coordinates": [[114.30, 30.60], [114.31, 30.61], [114.32, 30.60]]}"""
        val area = """{"type": "Polygon", "coordinates": [[[114.30, 30.60], [114.31, 30.60], [114.31, 30.61], [114.30, 30.60]]]}"""
        assertIs<Outcome.Done>(run(Editing.ADD, "{\"layer\": \"断层\", \"geometry\": $line, \"properties\": {\"名称\": \"F1\"}}"))
        assertIs<Outcome.Done>(run(Editing.ADD, "{\"layer\": \"露头\", \"geometry\": $area, \"properties\": {\"名称\": \"O1\"}}"))
        run(Editing.SAVE_ALL)
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "线面"}""")

        fun geometry(layer: String) = output(run(Workspace.FEATURES, "{\"layer\": \"$layer\"}")).getValue("features").jsonArray.single()
            .jsonObject.getValue("geometry").jsonObject
        val savedLine = geometry("断层")
        assertEquals("LineString", savedLine.getValue("type").jsonPrimitive.content)
        assertEquals(3, savedLine.getValue("coordinates").jsonArray.size)
        val savedArea = geometry("露头")
        assertEquals("Polygon", savedArea.getValue("type").jsonPrimitive.content)
        assertEquals(4, savedArea.getValue("coordinates").jsonArray.single().jsonArray.size, "the ring is closed")
        assertIs<Outcome.Done>(run(Workspace.EXPORT, """{"format": "kml"}"""))
        val card = output(run(Workspace.LIST)).getValue("projects").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "线面" }
        assertEquals(listOf(0L, 1L, 1L), listOf("points", "lines", "areas").map { card.getValue(it).jsonPrimitive.content.toLong() }, "counted by kind")
    }

    // A recorded track goes into a track layer with when it started and ended, and its length.
    @Test
    fun trackLayersKeepTimesAndLength() {
        run(Workspace.CREATE, """{"name": "轨迹", "language": "zh"}""")
        val made = output(run(Workspace.LAYER_CREATE, """{"name": "轨迹", "template": "track", "language": "zh"}"""))
        val layer = made.getValue("layers").jsonArray.single().jsonObject
        assertEquals("track", layer.getValue("template").jsonPrimitive.content)
        assertEquals("LINESTRING", layer.getValue("geometry").jsonPrimitive.content)
        assertEquals(listOf("名称", "描述", "开始时间", "结束时间", "长度（米）"), workspace.current!!.target("轨迹").store.fields.map { it.name })

        run(Editing.START, """{"layer": "轨迹"}""")
        val track = """{"type": "LineString", "coordinates": [[114.30, 30.60], [114.301, 30.601], [114.302, 30.6015]]}"""
        val values = """{"名称": "2026-11-27 08:30", "开始时间": "2026-11-27T00:30:00Z", "结束时间": "2026-11-27T01:05:12Z", "长度（米）": 268.4}"""
        assertIs<Outcome.Done>(run(Editing.ADD, "{\"layer\": \"轨迹\", \"geometry\": $track, \"properties\": $values}"))
        run(Editing.SAVE_ALL)
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "轨迹"}""")

        val saved = output(run(Workspace.FEATURES, """{"layer": "轨迹"}""")).getValue("features").jsonArray.single().jsonObject
        val properties = saved.getValue("properties").jsonObject
        assertEquals(3, saved.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.size)
        assertTrue(properties.getValue("开始时间").jsonPrimitive.content.startsWith("2026-11-27T00:30:00"), "kept: ${properties["开始时间"]}")
        assertTrue(properties.getValue("结束时间").jsonPrimitive.content.startsWith("2026-11-27T01:05:12"), "kept: ${properties["结束时间"]}")
        assertEquals(268.4, properties.getValue("长度（米）").jsonPrimitive.content.toDouble())
    }

    // A layer's own colour and sizes, kept in the project (ADR 0006).
    @Test
    fun layerStylesAreKeptAndCleared() {
        run(Workspace.CREATE, """{"name": "样式", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        fun style(o: JsonObject) = o.getValue("layers").jsonArray.single().jsonObject["style"]?.jsonObject
        assertNull(style(output(run(Workspace.CURRENT))), "no style until one is set")

        val set = output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1E88E5", "size": 8, "fill": 0.4}}"""))
        assertEquals("#1e88e5", style(set)!!.getValue("color").jsonPrimitive.content)
        assertEquals("single", style(set)!!.getValue("kind").jsonPrimitive.content)
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "blue"}}"""), "not #rrggbb")
        assertEquals(
            "#1e88e580",
            style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1E88E580"}}""")))!!.getValue("color").jsonPrimitive.content,
            "with its opacity",
        )
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1E88E5800"}}"""), "nine digits")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"size": 99}}"""), "too big")

        val byValue = style(
            output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#757575", "field": "点名", "classes": [{"value": "D001", "color": "#E53935"}]}}""")),
        )!!
        assertEquals("categorized", byValue.getValue("kind").jsonPrimitive.content)
        assertEquals("#e53935", byValue.getValue("classes").jsonArray.single().jsonObject.getValue("color").jsonPrimitive.content)
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "岩性", "classes": []}}"""), "no such field")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "点名"}}"""), "a field without classes")
        // A class can scale the layer's point size or line width, from a quarter to four times.
        val scaled = style(
            output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "点名", "classes": [{"value": "D001", "color": "#E53935", "scale": 1.5}]}}""")),
        )!!
        assertEquals("1.5", scaled.getValue("classes").jsonArray.single().jsonObject.getValue("scale").jsonPrimitive.content)
        assertIs<Outcome.Failed>(
            run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "点名", "classes": [{"value": "D001", "color": "#E53935", "scale": 9}]}}"""),
            "too big a scale",
        )
        assertIs<Outcome.Failed>(
            run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "点名", "classes": [{"value": "a", "color": "#000000"}, {"value": "a", "color": "#ffffff"}]}}"""),
            "one class a value",
        )
        assertEquals("描述", style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label": "描述"}}""")))!!.getValue("label").jsonPrimitive.content)
        assertEquals("", style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label": ""}}""")))!!.getValue("label").jsonPrimitive.content, "no labels")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label": "岩性"}}"""), "no such field to label")
        // How big and in what colour the labels are drawn.
        val looked = style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label": "描述", "label_size": 17, "label_color": "#FFEB3B"}}""")))!!
        assertEquals(17.0, looked.getValue("label_size").jsonPrimitive.double)
        assertEquals("#ffeb3b", looked.getValue("label_color").jsonPrimitive.content)
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label_size": 99}}"""), "labels too big")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label_color": "yellow"}}"""), "a label colour is #rrggbb")
        assertEquals(14.0, style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label_zoom": 14}}""")))!!.getValue("label_zoom").jsonPrimitive.double)
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"label_zoom": 30}}"""), "past the map's zooms")

        assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "深度", "type": "real"}"""))
        val graded = style(
            output(
                run(
                    Workspace.LAYER_STYLE,
                    """{"layer": "野外点", "style": {"field": "深度", "ranges": [{"from": 0, "to": 5, "color": "#FFF59D"}, {"from": 5, "to": 10, "color": "#C62828"}]}}""",
                ),
            ),
        )!!
        assertEquals("graduated", graded.getValue("kind").jsonPrimitive.content)
        assertEquals("#c62828", graded.getValue("ranges").jsonArray.last().jsonObject.getValue("color").jsonPrimitive.content)
        // How the ranges were made goes with them, as the style dialog saves it.
        val made = style(
            output(
                run(
                    Workspace.LAYER_STYLE,
                    """{"layer": "野外点", "style": {"field": "深度", "ranges": [{"from": 0, "to": 5, "color": "#FFF59D"}], "method": "quantile"}}""",
                ),
            ),
        )!!
        assertEquals("quantile", made.getValue("method").jsonPrimitive.content)
        // Bounds typed by hand are kept as typed, and say so; a method the dialog does not know is refused.
        val typed = style(
            output(
                run(
                    Workspace.LAYER_STYLE,
                    """{"layer": "野外点", "style": {"field": "深度", "ranges": [{"from": 0, "to": 2.5, "color": "#2C7BB6"}, {"from": 2.5, "to": 40, "color": "#D7191C"}], "method": "manual"}}""",
                ),
            ),
        )!!
        assertEquals("manual", typed.getValue("method").jsonPrimitive.content)
        assertEquals(listOf(0.0, 2.5, 40.0), typed.getValue("ranges").jsonArray.map { it.jsonObject.getValue("from").jsonPrimitive.double } + 40.0)
        assertIs<Outcome.Failed>(
            run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "深度", "ranges": [{"from": 0, "to": 5, "color": "#000000"}], "method": "by eye"}}"""),
            "an unknown method",
        )
        assertIs<Outcome.Failed>(
            run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "点名", "ranges": [{"from": 0, "to": 5, "color": "#000000"}]}}"""),
            "ranges need a number field",
        )
        assertIs<Outcome.Failed>(
            run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "深度", "ranges": [{"from": 5, "to": 1, "color": "#000000"}]}}"""),
            "from no more than to",
        )
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"field": "深度", "classes": [], "ranges": []}}"""), "not both")

        // The attitude symbol: for a point layer with dip direction and dip fields only.
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"attitude": true}}"""), "no attitude fields yet")
        assertIs<Outcome.Invalid>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"attitude": "yes"}}"""), "true or false, by the schema")
        for (name in listOf("倾向", "倾角")) assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "$name", "type": "integer"}"""))
        val withAttitude = style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1E88E5", "attitude": true}}""")))!!
        assertEquals(true, withAttitude.getValue("attitude").jsonPrimitive.boolean)
        assertNull(style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1E88E5", "attitude": false}}""")))!!["attitude"], "off is left out")
        run(Workspace.LAYER_CREATE, """{"name": "野外线", "language": "zh", "template": "field-line"}""")
        for (name in listOf("倾向", "倾角")) assertIs<Outcome.Done>(run(Workspace.FIELD_ADD, """{"layer": "野外线", "name": "$name", "type": "integer"}"""))
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外线", "style": {"attitude": true}}"""), "not a point layer")
        assertIs<Outcome.Done>(run(Workspace.LAYER_DELETE, """{"layer": "野外线"}"""))
        run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"color": "#1E88E5", "size": 8, "fill": 0.4}}""")

        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "样式"}""")
        assertEquals(8.0, style(output(run(Workspace.CURRENT)))!!.getValue("size").jsonPrimitive.content.toDouble(), "kept in the file")
        val like = output(run(Workspace.LAYER_CREATE, """{"name": "泉点", "like": "野外点"}""")).getValue("layers").jsonArray
            .map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "泉点" }
        assertEquals("#1e88e5", like["style"]?.jsonObject?.getValue("color")?.jsonPrimitive?.content, "a layer made like another takes its style")
        assertNull(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {}}""")).getValue("layers").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "野外点" }["style"], "an empty style is the default again")
    }

    @Test
    fun theOpenProjectCanBeAskedFor() {
        assertEquals(JsonObject(emptyMap()), output(run(Workspace.CURRENT)))
        run(Workspace.CREATE, """{"name": "乙", "language": "zh"}""")
        assertEquals("乙", output(run(Workspace.CURRENT)).getValue("name").jsonPrimitive.content)
        assertEquals("empty", (run(Workspace.EXPORT, """{"format": "kml"}""") as Outcome.Failed).code, "no KML of a project without layers")
    }

    @Test
    fun aFailedOpenKeepsTheOpenProject() {
        run(Workspace.CREATE, """{"name": "甲", "language": "zh"}""")
        assertIs<Outcome.Failed>(run(Workspace.OPEN, """{"name": "没有这个"}"""))
        assertEquals("甲", workspace.current?.name)
        assertIs<Outcome.Failed>(run(Workspace.CREATE, """{"name": "坏/名", "language": "zh"}"""))
        assertEquals("甲", workspace.current?.name)
        assertEquals(Outcome.Failed("error", "no project is open"), run(Workspace.CLOSE).let { run(Editing.START, """{"layer": "野外点"}""") })
    }

    @Test
    fun examplesFitTheirParameters() {
        for (action in workspace.actions) {
            for (example in action.spec.examples) assertNull(org.geocrew.core.action.Schema.check(action.spec.params, example), action.spec.id)
        }
    }
}
