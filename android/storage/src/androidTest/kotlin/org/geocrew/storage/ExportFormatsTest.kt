package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A layer, or a whole project, in each format the export offers (ADR 0004), with what other programs need from each.
@RunWith(AndroidJUnit4::class)
class ExportFormatsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-formats")
    private lateinit var registry: ActionRegistry
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-formats").apply { deleteRecursively() }))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
        run(Workspace.CREATE, """{"name": "格式", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "断层", "language": "zh", "template": "field-line"}""")
        run(Workspace.LAYER_CREATE, """{"name": "地块", "language": "zh", "template": "field-polygon"}""")
        for (layer in listOf("野外点", "断层", "地块")) run(Editing.START, """{"layer": "$layer"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "D001", "描述": "花岗岩, \"露头\""}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {"名称": "F1"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "A1"}}""")
        run(Editing.SAVE_ALL)
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun export(params: String): File {
        val done = run(Workspace.EXPORT, params)
        assertTrue(done is Outcome.Done, "$params: $done")
        return File((done.output as JsonObject).getValue("path").jsonPrimitive.content)
    }

    private fun entries(zip: File): List<String> = ZipFile(zip).use { z -> z.entries().toList().map { it.name } }

    @Test
    fun aLayerOfMixedGeometryGoesOutAsAShapefileForEachKind() {
        val source = File(context.cacheDir, "mixed.gpkg").apply { delete() }
        VectorDataset.create(source.path, "GPKG").use { ds ->
            ds.createLayer("混合", "GEOMETRY", "EPSG:4326", """[{"name": "名称", "type": "string"}]""")
            ds.add("混合", """{"geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"名称": "P1"}}""")
            ds.add("混合", """{"geometry": {"type": "MultiPoint", "coordinates": [[114.3, 30.6], [114.4, 30.7]]}, "properties": {"名称": "P2"}}""")
            ds.add("混合", """{"geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.31, 30.61]]}, "properties": {"名称": "L1"}}""")
            ds.add("混合", """{"geometry": {"type": "Polygon", "coordinates": [[[114.3, 30.6], [114.31, 30.6], [114.31, 30.61], [114.3, 30.6]]]}, "properties": {"名称": "A1"}}""")
        }
        VectorDataset.open(source.path, update = false, wal = false).use { workspace.current!!.importLayer(it, "混合", "混合") }

        val zip = export("""{"format": "shp", "layer": "混合", "language": "zh"}""")
        val names = entries(zip)
        assertTrue(listOf("混合_点", "混合_线", "混合_面").all { "$it.shp" in names && "$it.dbf" in names }, names.toString())
        // The two points, one of them multi-part, go in one file of multipoints.
        val folder = File(context.cacheDir, "mixed-out").apply { deleteRecursively(); mkdirs() }
        ZipFile(zip).use { z -> z.entries().toList().forEach { e -> z.getInputStream(e).use { File(folder, e.name).outputStream().use(it::copyTo) } } }
        val info = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("vector", "info", "--format", "json", File(folder, "混合_点.shp").path))).jsonObject
        val layer = info.getValue("layers").jsonArray.single().jsonObject
        assertEquals(2, layer.getValue("featureCount").jsonPrimitive.int, layer.toString())

        // The whole project's export has them beside the other layers.
        assertEquals(6, entries(export("""{"format": "shp", "language": "zh"}""")).count { it.endsWith(".shp") })
    }

    @Test
    fun textGbkCannotHoldIsCountedWhenExportedInGbk() {
        // Every character here is in GBK.
        val plain = run(Workspace.EXPORT, """{"format": "shp-gbk", "layer": "野外点"}""")
        assertTrue(plain is Outcome.Done, plain.toString())
        assertEquals(0, (plain.output as JsonObject).getValue("unencodable").jsonPrimitive.int)

        // 𠮷 is not.
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.7]}, "properties": {"点名": "D002", "描述": "𠮷野家"}}""")
        run(Editing.SAVE_ALL)
        val lost = run(Workspace.EXPORT, """{"format": "shp-gbk", "layer": "野外点"}""")
        assertTrue(lost is Outcome.Done, lost.toString())
        val out = lost.output as JsonObject
        assertEquals(1, out.getValue("unencodable").jsonPrimitive.int)
        assertEquals(listOf("𠮷野家"), out.getValue("unencodable_examples").jsonArray.map { it.jsonPrimitive.content })
        // Still written in GBK, and said only of that format.
        assertTrue(File(out.getValue("path").jsonPrimitive.content).isFile)
        val utf8 = run(Workspace.EXPORT, """{"format": "shp", "layer": "野外点"}""")
        assertTrue(utf8 is Outcome.Done && "unencodable" !in (utf8.output as JsonObject), utf8.toString())
    }

    @Test
    fun aLayerGoesOutInEveryFormat() {
        val shp = export("""{"format": "shp", "layer": "野外点"}""")
        assertTrue(shp.name.endsWith(".zip"))
        assertTrue(listOf("shp", "shx", "dbf", "prj", "cpg").all { ext -> entries(shp).any { it == "野外点.$ext" } }, entries(shp).toString())
        ZipFile(shp).use { z -> assertEquals("UTF-8", z.getInputStream(z.getEntry("野外点.cpg")).reader().readText().trim()) }

        // In GBK the text is in GBK, which older Chinese programs read without the code page file.
        val gbk = export("""{"format": "shp-gbk", "layer": "野外点"}""")
        ZipFile(gbk).use { z ->
            val dbf = z.getInputStream(z.getEntry("野外点.dbf")).readBytes()
            val wanted = "花岗岩".toByteArray(charset("GBK"))
            assertTrue(dbf.toList().windowed(wanted.size).any { it == wanted.toList() }, "the value in GBK")
        }

        val geojson = Json.parseToJsonElement(export("""{"format": "geojson", "layer": "野外点"}""").readText()).jsonObject
        val point = geojson.getValue("features").jsonArray.single().jsonObject
        assertEquals("D001", point.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content)
        assertEquals(114.3, point.getValue("geometry").jsonObject.getValue("coordinates").jsonArray[0].jsonPrimitive.double, 1e-6, "in WGS84 longitude")

        // CSV: Excel reads Chinese with a byte order mark; a point's coordinates are named, a line's are WKT.
        val csv = export("""{"format": "csv", "layer": "野外点", "language": "zh"}""").readText()
        assertTrue(csv.startsWith("\uFEFF经度,纬度,"), csv)
        assertTrue(csv.contains("114.3") && csv.contains("花岗岩, \"\"露头\"\""), csv)
        assertTrue(export("""{"format": "csv", "layer": "断层"}""").readText().contains("LINESTRING"))
        assertTrue(export("""{"format": "csv", "layer": "野外点"}""").readText().startsWith("\uFEFFLongitude,Latitude,"))

        val xlsx = export("""{"format": "xlsx", "layer": "野外点", "language": "zh"}""")
        assertTrue(entries(xlsx).contains("xl/workbook.xml"), entries(xlsx).toString())
        ZipFile(xlsx).use { z ->
            assertTrue(z.getInputStream(z.getEntry("xl/workbook.xml")).reader().readText().contains("野外点"), "the sheet is named for the layer")
            val strings = z.getEntry("xl/sharedStrings.xml")?.let { z.getInputStream(it).reader().readText() }.orEmpty()
            assertTrue(strings.contains("经度") && strings.contains("D001"), strings)
        }

        val gpx = export("""{"format": "gpx", "layer": "野外点"}""").readText()
        assertTrue(gpx.contains("""<wpt lat="30.6" lon="114.3"><name>D001</name><desc>花岗岩, "露头"</desc></wpt>""") || gpx.contains("<name>D001</name>"), gpx)
        assertTrue(export("""{"format": "gpx", "layer": "断层"}""").readText().contains("<trk><name>F1</name><trkseg>"))
        assertEquals(Workspace.GPX_SHAPES, (run(Workspace.EXPORT, """{"format": "gpx", "layer": "地块"}""") as Outcome.Failed).code, "GPX has no areas")

        val dxf = export("""{"format": "dxf", "layer": "断层"}""").readText()
        assertTrue(dxf.contains("ENTITIES") && dxf.contains("LWPOLYLINE") || dxf.contains("POLYLINE"), dxf.take(200))
        assertTrue(File(root, "导出").list()!!.none { it.startsWith(".") }, "nothing half-written stays")
    }

    @Test
    fun aProjectGoesOutInEveryFormat() {
        // A format of one layer: a zip, a file each.
        val geojson = export("""{"format": "geojson"}""")
        assertTrue(geojson.name.endsWith(".geojson.zip"), geojson.name)
        assertEquals(listOf("地块.geojson", "断层.geojson", "野外点.geojson").sorted(), entries(geojson).sorted())
        assertEquals(3, entries(export("""{"format": "csv"}""")).size)
        assertEquals(3, entries(export("""{"format": "dxf"}""")).size)
        assertEquals(3, entries(export("""{"format": "shp"}""")).count { it.endsWith(".shp") })
        ZipFile(export("""{"format": "xlsx"}""")).use { z ->
            val book = z.getInputStream(z.getEntry("xl/workbook.xml")).reader().readText()
            assertTrue(listOf("野外点", "断层", "地块").all { book.contains(it) }, "a sheet a layer: $book")
        }
        // GPX takes the points and lines and leaves the areas.
        val gpx = export("""{"format": "gpx"}""").readText()
        assertTrue(gpx.indexOf("<wpt") in 0 until gpx.indexOf("<trk"), "waypoints before tracks")
        assertTrue(!gpx.contains("A1"))
    }

    @Test
    fun twoOfFiveGoOutAsPickedInTheViewOrThroughTheFilterInEachFormat() {
        // Five points, untidy: one gone astray to 0, 0, one on top of D001, an empty description beside a missing one.
        run(Editing.START, """{"layer": "野外点"}""")
        for ((name, xy, about) in listOf(
            Triple("D002", "[114.3204, 30.6107]", null),
            Triple("D003", "[0.0, 0.0]", "\"跑偏\""),
            Triple("D004", "[114.3, 30.6]", "\"\""),
            Triple("D005", "[114.35, 30.65]", "\"石英脉\""),
        )) {
            val properties = if (about == null) """{"点名": "$name"}""" else """{"点名": "$name", "描述": $about}"""
            run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": $xy}, "properties": $properties}""")
        }
        run(Editing.SAVE_ALL)
        fun fids(): Map<String, Long> = ((run(Workspace.FEATURES, """{"layer": "野外点"}""") as Outcome.Done).output as JsonObject)
            .getValue("features").jsonArray.associate { f ->
                f.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content to f.jsonObject.getValue("id").jsonPrimitive.long
            }
        val fid = fids()
        assertEquals(5, fid.size)

        // Picked in the table: D002 and D004, with both fields.
        val picked = Json.parseToJsonElement(export("""{"format": "geojson", "layer": "野外点", "fids": [${fid["D002"]}, ${fid["D004"]}]}""").readText()).jsonObject
        val out = picked.getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf("D002", "D004"), out.map { it.getValue("点名").jsonPrimitive.content }.sorted())
        assertTrue(out.all { "描述" in it }, out.toString())

        // In the view 114.319 to 114.36 east, 30.605 to 30.66 north: by hand, D002 (114.3204, 30.6107) and D005 (114.35, 30.65)
        // are inside; D001 and D004 (114.3) are west of it, D003 far off.
        val shp = export("""{"format": "shp", "layer": "野外点", "view": [114.319, 30.605, 114.36, 30.66]}""")
        ZipFile(shp).use { z ->
            val dbf = z.getInputStream(z.getEntry("野外点.dbf")).readBytes()
            // A dBASE file's record count is the four bytes from the fifth, low byte first.
            assertEquals(2, (0..3).sumOf { (dbf[4 + it].toInt() and 0xff) shl (8 * it) })
            val text = String(dbf, Charsets.UTF_8)
            assertTrue(text.contains("D002") && text.contains("D005") && listOf("D001", "D003", "D004").none(text::contains), text)
            assertTrue(text.contains("点名") && text.contains("描述"), "the fields are all there")
        }

        // Through the layer's filter: D003, and D004 whose description is empty; not D002, whose description is missing.
        assertTrue(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": "\"点名\" = 'D003' OR \"描述\" = ''"}""") is Outcome.Done)
        ZipFile(export("""{"format": "xlsx", "layer": "野外点", "language": "zh"}""")).use { z ->
            val strings = z.getInputStream(z.getEntry("xl/sharedStrings.xml")).reader().readText()
            assertTrue(strings.contains("D003") && strings.contains("D004") && listOf("D001", "D002", "D005").none(strings::contains), strings)
            assertTrue(strings.contains("描述"), strings)
        }
        // The filter and the view together leave nothing: said, and no file.
        val none = run(Workspace.EXPORT, """{"format": "xlsx", "layer": "野外点", "view": [114.319, 30.605, 114.36, 30.66]}""")
        assertEquals(Workspace.NOTHING_TO_EXPORT, (none as Outcome.Failed).code)
        assertTrue(run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": ""}""") is Outcome.Done)
        assertTrue(run(Workspace.EXPORT, """{"format": "geojson", "layer": "野外点", "view": [114.319, 30.605, 114.36]}""") is Outcome.Failed, "a view needs four numbers")

        // Nothing of the points left out stays in a GeoPackage given away, nor in its free pages.
        val gpkg = String(export("""{"format": "gpkg", "view": [114.319, 30.605, 114.36, 30.66]}""").readBytes(), Charsets.UTF_8)
        assertTrue(gpkg.contains("D002") && !gpkg.contains("花岗岩") && !gpkg.contains("跑偏"))

        // In a team's project the edits not sent yet hold those values too: they do not go out with a part of it.
        workspace.current!!.data { Outbox.ensureRows(it) }
        workspace.current!!.link("team-ws-77")
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.VALUES, """{"layer": "野外点", "fid": ${fid["D003"]}, "values": {"描述": "跑偏又改"}}""")
        run(Editing.SAVE_ALL)
        assertTrue(workspace.current!!.outbox.any { "跑偏又改" in it["value"].orEmpty() })
        val team = export("""{"format": "gpkg", "view": [114.319, 30.605, 114.36, 30.66]}""")
        assertTrue(String(team.readBytes(), Charsets.UTF_8).let { "D002" in it && "跑偏" !in it && "team-ws-77" !in it })
        assertTrue(workspace.current!!.outbox.isNotEmpty(), "the project itself still has them to send")

        // The project keeps all five, and no copy is left behind.
        assertEquals(fid, fids())
        assertTrue(root.walkTopDown().none { it.name.startsWith("export-copy-") }, root.walkTopDown().toList().toString())
        assertEquals(5, Json.parseToJsonElement(export("""{"format": "geojson", "layer": "野外点"}""").readText()).jsonObject.getValue("features").jsonArray.size)
    }
}
