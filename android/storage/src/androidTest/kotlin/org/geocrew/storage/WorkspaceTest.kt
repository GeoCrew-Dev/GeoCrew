package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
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
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.Positions
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.project.GaussCrs
import org.geocrew.core.project.SevenParameters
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

    private fun output(o: Outcome): JsonObject = (o as Outcome.Done).output.jsonObject

    // The app killed with a value unsaved, and the field it is of renamed or deleted before the layer is edited again: the
    // edits could not be saved any more, nor any made after them.
    @Test
    fun editsACrashLeftHoldUpAChangeOfTheirFields() {
        output(run(Workspace.CREATE, """{"name": "闪退", "language": "zh"}"""))
        for (name in listOf("野外点", "泉点")) output(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh"}"""))
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "描述": "灰岩"}}""")
        // Started again with nothing closed.
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
        output(run(Workspace.OPEN, """{"name": "闪退"}"""))
        val first = Outcome.Failed("unsaved", "save or discard the edits of 野外点 first")
        assertEquals(first, run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "描述", "to": "岩性"}"""))
        assertEquals(first, run(Workspace.FIELD_DELETE, """{"layer": "野外点", "field": "描述"}"""))
        assertEquals(first, run(Workspace.LAYER_DELETE, """{"layer": "野外点"}"""))
        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, """{"layer": "泉点", "field": "描述", "to": "岩性"}"""), "the other layer has none")
        run(Editing.START, """{"layer": "野外点"}""")
        assertIs<Outcome.Done>(run(Editing.SAVE_ALL))
        assertIs<Outcome.Done>(run(Workspace.FIELD_RENAME, """{"layer": "野外点", "field": "描述", "to": "岩性"}"""))
        assertEquals("灰岩", workspace.current!!.target("野外点").store.features().single().properties.getValue("岩性").jsonPrimitive.content)
    }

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

    @Test
    fun packedLinesAndAreasMoveAsTheSameUnpacked() {
        val hole = "[[114.31, 30.61], [114.32, 30.61], [114.32, 30.62], [114.31, 30.61]]"
        val geometries = listOf(
            """{"type": "LineString", "coordinates": [[114.3, 30.6, 12.5], [114.4, 30.7, -3.0], [114.5, 30.65, 0.0]]}""",
            """{"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.4, 30.6], [114.4, 30.7], [114.3, 30.6]], $hole]}""",
            """{"type": "LineString", "coordinates": [[114.3, 30.6], [1e9, 1e9]]}""", // no place on earth
            """{"type": "GeometryCollection", "geometries": [{"type": "Point", "coordinates": [114.3, 30.6]}, {"type": "LineString", "coordinates": [[114.3, 30.6], [114.4, 30.7]]}]}""",
            """{"type": "Point", "coordinates": [114.35, 30.65]}""",
        ).map { Json.parseToJsonElement(it).jsonObject } + null
        val moved = Crs.transform(geometries, "EPSG:4490", "EPSG:4547")
        assertEquals(listOf(true, true, false, true, true, false), moved.map { it != null })
        val packed = Crs.transform(geometries.map { g -> g?.let(Positions::pack) }, "EPSG:4490", "EPSG:4547")
        assertEquals(moved.map { it.toString() }, packed.map { it.toString() })
        assertNotNull(Positions.of(packed[0]!!.getValue("coordinates").jsonArray), "still packed")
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

    /**
     * Places on Hong Kong's own datum: its survey office gives WGS 84 as its latitude less 5.5 seconds and its longitude
     * and 8.8 seconds, good to a few metres (its "Explanatory notes on geodetic datums"), and its grid's origin at
     * 836694.05 E, 819069.80 N as 22°18'43.68", 114°10'42.80" on the datum. PROJ alone puts it 300 m off on CGCS2000.
     */
    @Test
    fun aDatumKnownOnlyToWgs84IsInItsPlaceOnCgcs2000() {
        fun moved(from: String, to: String, x: Double, y: Double) =
            output(run(Workspace.CRS_TRANSFORM, buildJsonObject { put("from", from); put("to", to); put("xy", JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y)))) }.toString()))
                .getValue("xy").jsonArray.map { it.jsonPrimitive.double }
        val lon = 114 + 10 / 60.0 + (42.80 + 8.8) / 3600
        val lat = 22 + 18 / 60.0 + (43.68 - 5.5) / 3600
        for (china in listOf("EPSG:4490", "EPSG:4326")) {
            val (x, y) = moved("EPSG:2326", china, 836694.05, 819069.80)
            assertEquals(lon, x, 5e-5, china)
            assertEquals(lat, y, 5e-5, china)
            val (east, north) = moved(china, "EPSG:2326", x, y)
            assertEquals(836694.05, east, if (china == "EPSG:4490") 1e-5 else 0.01)
            assertEquals(819069.80, north, if (china == "EPSG:4490") 1e-5 else 0.01)
        }
        // Into a zone on CGCS2000 as well, and one written by hand; both ways round the same place.
        val (e, n) = moved("EPSG:2326", "EPSG:4547", 836694.05, 819069.80)
        val (x, y) = moved("EPSG:4547", "EPSG:4490", e, n)
        assertEquals(lon, x, 5e-5)
        assertEquals(lat, y, 5e-5)
        // To and from a datum known by estimate only, the 300 m stay in: as by way of CGCS2000.
        val (bx, by) = moved("EPSG:2326", "EPSG:4610", 836694.05, 819069.80)
        assertEquals(lon, bx, 5e-5)
        assertEquals(lat, by, 5e-5)
        assertEquals(836694.05, moved("EPSG:4610", "EPSG:2326", bx, by)[0], 0.01)
        // What was right before is as it was: WGS 84's own, and Beijing 1954 where the database has nothing for it.
        for (from in listOf("EPSG:4326", "EPSG:4214")) {
            val (lon1, lat1) = moved(from, "EPSG:4490", 117.0, 40.0)
            assertEquals(117.0, lon1, 1e-9, from)
            assertEquals(40.0, lat1, 1e-9, from)
        }
    }

    /**
     * Seven parameters against the sum done here by hand: longitude and latitude to the earth's axes on the old
     * ellipsoid, turned, stretched and shifted (position vector), and back to longitude and latitude on the new one.
     */
    @Test
    fun aPlacesSevenParametersTakeAnOldDatumToCgcs2000() {
        val second = Math.PI / 180 / 3600
        // Big turns, each its own, so that one taken the wrong way round shows: 1 second is 30 m on the ground.
        val p = SevenParameters(-15.3, 120.7, 48.9, 1.5, -2.25, 3.75, -6.5)
        fun byHand(lon: Double, lat: Double, a: Double, rf: Double): Pair<Double, Double> {
            val (l, b) = Math.toRadians(lon) to Math.toRadians(lat)
            val e2 = (2 - 1 / rf) / rf
            val n = a / kotlin.math.sqrt(1 - e2 * kotlin.math.sin(b) * kotlin.math.sin(b))
            val x = n * kotlin.math.cos(b) * kotlin.math.cos(l)
            val y = n * kotlin.math.cos(b) * kotlin.math.sin(l)
            val z = n * (1 - e2) * kotlin.math.sin(b)
            val (rx, ry, rz) = listOf(p.rx, p.ry, p.rz).map { it * second }
            val m = 1 + p.ds * 1e-6
            val x2 = p.dx + m * (x - rz * y + ry * z)
            val y2 = p.dy + m * (rz * x + y - rx * z)
            val z2 = p.dz + m * (-ry * x + rx * y + z)
            val a0 = 6378137.0
            val f0 = 1 / 298.257222101
            val e0 = f0 * (2 - f0)
            val r = kotlin.math.hypot(x2, y2)
            var lat2 = kotlin.math.atan2(z2, r * (1 - e0))
            repeat(20) {
                val n0 = a0 / kotlin.math.sqrt(1 - e0 * kotlin.math.sin(lat2) * kotlin.math.sin(lat2))
                lat2 = kotlin.math.atan2(z2 + e0 * n0 * kotlin.math.sin(lat2), r)
            }
            return Math.toDegrees(kotlin.math.atan2(y2, x2)) to Math.toDegrees(lat2)
        }
        fun moved(from: String, to: String, x: Double, y: Double) =
            output(run(Workspace.CRS_TRANSFORM, buildJsonObject { put("from", from); put("to", to); put("xy", JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y)))) }.toString()))
                .getValue("xy").jsonArray.map { it.jsonPrimitive.double }
        for ((datum, a, rf) in listOf(Triple(SevenParameters.Datum.XIAN_1980, 6378140.0, 298.257), Triple(SevenParameters.Datum.BEIJING_1954, 6378245.0, 298.3))) {
            val degrees = p.wkt(datum)
            for ((lon, lat) in listOf(117.123456 to 39.987654, 87.6 to 43.8, 110.3 to 20.0)) {
                val (x, y) = moved(degrees, Crs.LONGITUDE_LATITUDE, lon, lat)
                val (x0, y0) = byHand(lon, lat, a, rf)
                // A hundred-millionth of a degree is a millimetre; between WGS 84's flattening and CGCS2000's lies a tenth of one.
                assertEquals(x0, x, 2e-8, "$datum at $lon")
                assertEquals(y0, y, 2e-8, "$datum at $lat")
                val (back, up) = moved(Crs.LONGITUDE_LATITUDE, degrees, x, y)
                // To a hundredth of a millimetre, so that a line does not creep as its corners are moved.
                assertEquals(lon, back, 1e-10)
                assertEquals(lat, up, 1e-10)
            }
        }

        // A layer in it, through the GeoPackage's own table of CRSs: opened again, it still converts by the parameters.
        val gauss = p.wkt(SevenParameters.Datum.XIAN_1980, 117.0)
        run(Workspace.CREATE, """{"name": "七参数", "language": "zh"}""")
        output(run(Workspace.LAYER_CREATE, buildJsonObject { put("name", "老图"); put("srs", gauss) }.toString()))
        run(Editing.START, """{"layer": "老图"}""")
        val (east, north) = moved(p.wkt(SevenParameters.Datum.XIAN_1980), gauss, 117.2, 40.0)
        assertTrue(east in 516_000.0..518_000.0 && north in 4_429_000.0..4_431_000.0, "$east, $north")
        output(run(Editing.ADD, """{"layer": "老图", "geometry": {"type": "Point", "coordinates": [$east, $north]}}"""))
        run(Editing.SAVE, """{"layer": "老图"}""")
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "七参数"}""")
        val at = output(run(Workspace.FEATURES, """{"layer": "老图", "srs": "EPSG:4490"}""")).getValue("features").jsonArray.single().jsonObject
            .getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        val (x0, y0) = byHand(117.2, 40.0, 6378140.0, 298.257)
        assertEquals(x0, at[0], 1e-7)
        assertEquals(y0, at[1], 1e-7)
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

    // A layer's filter shows only what it lets through, saved or not yet saved, and takes nothing out of the layer.
    @Test
    fun aFilterShowsWhatItLetsThroughAndKeepsTheRest() {
        run(Workspace.CREATE, """{"name": "筛选", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "岩性", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "深度", "type": "real"}""")
        run(Editing.START, """{"layer": "野外点"}""")
        // Untidy on purpose: an empty value, a missing one, a tiny number, a quote in the text.
        val rows = listOf(
            "D001" to """"岩性": "灰岩", "深度": 12.5""", "D002" to """"岩性": "砂岩", "深度": 3""", "D003" to """"深度": 0.0001""",
            "D004" to """"岩性": "", "深度": null""", "D005" to """"岩性": "it's 灰岩"""",
        )
        for ((name, rest) in rows) run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$name", $rest}}""")
        run(Editing.SAVE_ALL)
        fun listed(filtered: Boolean) = output(run(Workspace.FEATURES, """{"layer": "野外点", "filtered": $filtered}""")).getValue("features").jsonArray.map { it.jsonObject }
        fun shown() = listed(true).map { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.sorted()

        val made = output(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": "\"岩性\" LIKE '%灰岩%' ESCAPE '\\'"}"""))
        assertEquals("\"岩性\" LIKE '%灰岩%' ESCAPE '\\'", made.getValue("layers").jsonArray.single().jsonObject.getValue("filter").jsonPrimitive.content, "the layer row shows it")
        assertEquals(listOf("D001", "D005"), shown())
        run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": " \"深度\" > 1 "}""")
        assertEquals(listOf("D001", "D002"), shown(), "an empty depth and 0.0001 are not over 1")
        assertEquals(5, listed(false).size, "without filtered, as a sync reads it, every feature")

        // Unsaved edits are picked by the same expression.
        run(Editing.START, """{"layer": "野外点"}""")
        val d002 = listed(false).single { it.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content == "D002" }.getValue("id")
        run(Editing.VALUES, """{"layer": "野外点", "fid": $d002, "values": {"深度": 0.5}}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.7]}, "properties": {"点名": "D006", "深度": 7}}""")
        assertEquals(listOf("D001", "D006"), shown())
        // What it leaves out is counted, and a new point is numbered after all of them.
        assertEquals("4", output(run(Workspace.FEATURES, """{"layer": "野外点", "filtered": true}""")).getValue("hidden").jsonPrimitive.content)
        assertEquals("D007", output(run(Workspace.NEXT_NAME, """{"layer": "野外点", "field": "点名"}""")).getValue("name").jsonPrimitive.content)

        assertIs<Outcome.Failed>(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": "\"深度\" > 1; DELETE FROM 野外点"}"""), "one expression")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": "\"没有这个字段\" > 1"}"""), "a field the layer has not")
        assertIs<Outcome.Failed>(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": "深度 >"}"""), "not SQL")
        assertEquals(listOf("D001", "D006"), shown(), "a refused filter leaves the old one")
        run(Editing.SAVE_ALL)
        assertEquals(6, listed(false).size, "the filter took nothing out of the layer")
        run(Workspace.CLOSE)

        val again = output(run(Workspace.OPEN, """{"name": "筛选"}"""))
        assertEquals("\"深度\" > 1", again.getValue("layers").jsonArray.single().jsonObject.getValue("filter").jsonPrimitive.content, "trimmed, and kept in the project")
        run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": ""}""")
        assertEquals(6, shown().size, "an empty filter takes it off")
    }

    // One written by hand may compare a text with a number, a number with a text: SQLite then goes by the column's type,
    // and must do so alike for edits not saved yet, or features come and go as the layer is saved.
    @Test
    fun aFilterPicksAlikeFromEditsAndFromTheSavedLayer() {
        run(Workspace.CREATE, """{"name": "筛选类型", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        for ((name, type) in listOf("样号" to "string", "深度" to "real", "层数" to "integer", "取样" to "boolean", "日期" to "date")) {
            run(Workspace.FIELD_ADD, """{"layer": "野外点", "name": "$name", "type": "$type"}""")
        }
        run(Editing.START, """{"layer": "野外点"}""")
        val rows = listOf(
            """"点名": "D001", "样号": "12", "深度": 9, "层数": 3, "取样": true, "日期": "2026-12-01"""", """"点名": "D002", "样号": "7a", "深度": 10.5, "层数": 12, "取样": false, "日期": "2025-06-30"""",
            """"点名": "D003", "样号": "", "深度": null, "层数": null, "取样": null, "日期": null""", """"点名": "D004", "样号": "<0.05", "深度": 0, "层数": 0""",
        )
        for (row in rows) run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {$row}}""")
        fun shown() = output(run(Workspace.FEATURES, """{"layer": "野外点", "filtered": true}""")).getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.sorted()
        val filters = listOf(
            """"样号" > 5""", """"样号" < 5""", """"样号" = 12""", """"深度" > '9'""", """"深度" = '9'""", """"层数" > '2'""", """"层数" = 3.0""", """"取样" = 1""", """"取样"""", """"样号" || '' = '12'""",
            """"日期" > '2026-01-01'""", """"日期" IS NULL""", """"样号" IN (12, '7a')""", """typeof("深度") = 'real'""", """typeof("样号") = 'text'""", """length("样号") = 0""",
        )
        fun each() = filters.map { filter ->
            output(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": ${JsonPrimitive(filter)}}"""))
            filter to shown()
        }
        val edited = each()
        run(Editing.SAVE_ALL)
        run(Editing.STOP, """{"layer": "野外点"}""")
        assertEquals(edited, each())
        assertEquals(listOf("D002", "D004"), edited.first { it.first == """"样号" > 5""" }.second, "a text field compares as text")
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

        // By the Chinese names they are shown under, too.
        assertEquals(listOf("EPSG:4547"), srs("""{"text": "国家 2000 · 3 度带 · 中央经线 114°E"}"""))
        assertEquals(listOf("EPSG:4526"), srs("""{"text": "国家 2000 · 3 度带 · 38 带（中央经线 114°E）"}"""))
        assertTrue("EPSG:4490" in srs("""{"text": "国家 2000 经纬度"}"""))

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
        // From which zoom on the layer itself shows; always, for a style that does not say.
        assertEquals(11.0, style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"zoom": 11}}""")))!!.getValue("zoom").jsonPrimitive.double)
        assertIs<Outcome.Failed>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"zoom": -1}}"""), "no such zoom")
        // What the points are drawn as: none for a style from before there were other shapes than a circle.
        assertEquals(null, style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"size": 6}}""")))!!["shape"])
        for (shape in listOf("circle", "square", "triangle", "diamond", "cross")) {
            assertEquals(shape, style(output(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"shape": "$shape"}}""")))!!.getValue("shape").jsonPrimitive.content)
        }
        assertIs<Outcome.Invalid>(run(Workspace.LAYER_STYLE, """{"layer": "野外点", "style": {"shape": "star"}}"""), "no such shape")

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
