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
    fun aPartOfAProjectGoesOutWithoutCopyingItsRasters() {
        // Rasters kept in the project's folder may be gigabytes; no format has them in it.
        val folder = File(root, "工程/格式")
        File(folder, "影像.tif").writeText("a raster")
        File(folder, "影像").apply { mkdirs() }.resolve("图幅.tif").writeText("another")
        workspace.current!!.let { project ->
            val copied = Projects(root, File(context.noBackupFilesDir, "journals-formats")).copied(project, {}) { copy ->
                assertEquals(listOf("野外点", "断层", "地块"), copy.layers.map { it.name }.sortedBy { listOf("野外点", "断层", "地块").indexOf(it) })
                copy.folder.walk().filter { it.isFile }.map { it.name }.toList()
            }
            assertTrue(copied.isNotEmpty() && copied.all { it.startsWith("格式.gpkg") }, copied.toString())
        }
        assertEquals("a raster", File(folder, "影像.tif").readText())
        assertEquals("another", File(folder, "影像/图幅.tif").readText())
        assertTrue(root.listFiles()!!.none { it.name.startsWith(".") && it.isDirectory && File(it, "工程").exists() }, "the copy is gone")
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
    fun aShapefilesFieldNamesAreCutBetweenCharacters() {
        // One layer goes as it is, the mixed one through a GeoPackage made for it; both have fields longer than the 10 bytes a .dbf takes.
        for ((layer, geometry) in listOf("采样" to "Point", "一/二:三*" to "Point", "混合" to null)) {
            val point = """{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"样品编号": "S1", "样品编码": "C1", "开始时间": "早", "重量": 2.5}}"""
            val line = """{"type": "Feature", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.4, 30.7]]}, "properties": {"样品编号": "S2"}}"""
            val source = File(root, "来源.geojson").apply { writeText("""{"type": "FeatureCollection", "features": [${listOfNotNull(point, line.takeIf { geometry == null }).joinToString()}]}""") }
            VectorDataset.open(source.path, update = false, wal = false).use { workspace.current!!.importLayer(it, it.layers.single(), layer) }
            for ((format, names) in listOf("shp" to listOf("样品编", "样品_1", "开始时", "重量"), "shp-gbk" to listOf("样品编号", "样品编码", "开始时间", "重量"))) {
                val zip = said("""{"format": "$format", "layer": "$layer"}""").getValue("path").jsonPrimitive.content
                VectorDataset.open("/vsizip/$zip", update = false, wal = false).use { ds ->
                    val file = ds.layers.first { "线" !in it && "lines" !in it }
                    val row = kotlinx.serialization.json.Json.parseToJsonElement(ds.features(file)).jsonArray.single().jsonObject.getValue("properties").jsonObject
                    assertEquals(names, row.keys.toList(), "$layer as $format")
                    assertEquals(listOf("S1", "C1", "早", "2.5"), row.values.map { it.jsonPrimitive.content }, "$layer as $format")
                }
            }
        }
    }

    @Test
    fun textTooLongForAShapefileIsCounted() {
        // 84 characters of three bytes are 252, 85 are 255: over the 254 a .dbf takes. In GBK, of two bytes, 127 fit and 128 do not.
        val lengths = listOf(84, 85, 127, 128)
        run(Editing.START, """{"layer": "野外点"}""")
        for (n in lengths) run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.4, 30.7]}, "properties": {"点名": "L$n", "描述": "${"长".repeat(n)}"}}""")
        run(Editing.SAVE_ALL)
        for ((format, kept) in listOf("shp" to 84, "shp-gbk" to 127)) {
            val out = said("""{"format": "$format", "layer": "野外点"}""")
            assertEquals(lengths.count { it > kept }, out.getValue("cut_short").jsonPrimitive.int, format)
            // As many as really come out shorter than they went in.
            val read = VectorDataset.open("/vsizip/" + out.getValue("path").jsonPrimitive.content, update = false, wal = false).use { ds ->
                kotlinx.serialization.json.Json.parseToJsonElement(ds.features(ds.layers.single())).jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
                    .associate { it.getValue("点名").jsonPrimitive.content to it.getValue("描述").jsonPrimitive.content.length }
            }
            for (n in lengths) assertEquals(minOf(n, kept), read["L$n"], "$format of $n")
        }
        // Said of the features that go, and only of this format.
        assertEquals(0, said("""{"format": "shp", "layer": "断层"}""").getValue("cut_short").jsonPrimitive.int)
        assertTrue("cut_short" !in said("""{"format": "gpkg", "layer": "野外点"}"""))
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

    // What a DXF holds, read back: each entity's layer, kind (AcDbPoint, ...), text and geometry.
    private data class Drawn(val layer: String, val kind: String, val text: String?, val geometry: JsonObject)

    private fun drawn(dxf: File): List<Drawn> = VectorDataset.open(dxf.path, update = false, wal = false).use { ds ->
        Json.parseToJsonElement(ds.features("entities")).jsonArray.map { it.jsonObject }.map { f ->
            val p = f.getValue("properties").jsonObject
            fun text(key: String) = (p[key] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
            Drawn(text("Layer").orEmpty(), text("SubClasses").orEmpty().substringAfterLast(':'), text("Text"), f.getValue("geometry").jsonObject)
        }
    }

    private fun failure(params: String) = (run(Workspace.EXPORT, params) as Outcome.Failed).code

    private fun said(params: String): JsonObject = (run(Workspace.EXPORT, params) as Outcome.Done).output as JsonObject

    @Test
    fun aProjectGoesOutAsOneDrawingWithALayerForEachOfItsOwn() {
        val merged = """"format": "dxf", "one_file": true"""
        // All in one CRS: it is the drawing's too, with no asking.
        // D001 is a point and, in a layer CAD can turn off by itself, its name; the area its fill and its edge.
        assertEquals(mapOf("野外点" to 1, "野外点_names" to 1, "断层" to 1, "地块" to 2), drawn(export("{$merged}")).groupingBy { it.layer }.eachCount())
        assertEquals(setOf("野外点", "野外点_名称", "断层", "地块"), drawn(export("""{$merged, "language": "zh"}""")).map { it.layer }.toSet())

        // One in metres, whose name DXF refuses in part and which then is another's in other letters; its points have heights.
        run(Workspace.LAYER_CREATE, """{"name": "ZK", "language": "zh", "srs": "EPSG:4547"}""")
        run(Workspace.LAYER_CREATE, """{"name": "z*k", "language": "zh"}""")
        for (layer in listOf("ZK", "z*k", "野外点", "断层", "地块")) run(Editing.START, """{"layer": "$layer"}""")
        run(Editing.ADD, """{"layer": "ZK", "geometry": {"type": "Point", "coordinates": [500000, 3386000]}, "properties": {"点名": "孔{1}\\2\n号 é"}}""")
        run(Editing.ADD, """{"layer": "ZK", "geometry": {"type": "Point", "coordinates": [500100.25, 3386000.5]}, "properties": {}}""")
        run(Editing.ADD, """{"layer": "z*k", "geometry": {"type": "Point", "coordinates": [114.0, 30.6]}, "properties": {"点名": "西 J3^2"}}""")
        // One no projection takes, one with no place, a line that turns back on itself, an area with a hole and one in two parts.
        run(Editing.ADD, """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.3, 95]}, "properties": {"点名": "填错的"}}""")
        run(Editing.ADD, """{"layer": "野外点", "properties": {"点名": "没定位的"}}""")
        run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.32, 30.6], [114.31, 30.62], [114.3, 30.6]]}, "properties": {"名称": "F2"}}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.5, 30.6], [114.5, 30.7], [114.4, 30.6]], [[114.46, 30.61], [114.48, 30.61], [114.48, 30.63], [114.46, 30.61]]]}, "properties": {"名称": "有洞的"}}""")
        run(Editing.SAVE_ALL)
        run(Workspace.LAYER_STYLE, """{"layer": "ZK", "style": {"color": "#123456"}}""")

        assertEquals(Workspace.SEVERAL_CRS, failure("{$merged}"), "two CRSs, and none given")
        val done = said("""{$merged, "srs": "EPSG:4547"}""")
        assertEquals("1", done.getValue("not_in_crs").jsonPrimitive.content)
        assertEquals("1", done.getValue("no_position").jsonPrimitive.content)
        val file = File(done.getValue("path").jsonPrimitive.content)
        assertTrue(file.name.endsWith(".dxf"), file.name)
        val all = drawn(file)
        assertEquals(
            mapOf(
                "野外点 AcDbPoint" to 1, "野外点_names AcDbMText" to 1, "断层 AcDbPolyline" to 2, "地块 AcDbHatch" to 2, "地块 AcDbPolyline" to 3,
                "ZK AcDbPoint" to 2, "ZK_names AcDbMText" to 1, "zk 2 AcDbPoint" to 1, "zk_names 2 AcDbMText" to 1,
            ),
            all.groupingBy { "${it.layer} ${it.kind}" }.eachCount(),
        )
        assertEquals(setOf("D001", "孔{1}\\2 号 é", "西 J3^2"), all.filter { it.kind == "AcDbMText" }.map { it.text }.toSet())
        fun at(layer: String) = all.first { it.layer == layer && it.kind == "AcDbPoint" }.geometry.getValue("coordinates").jsonArray.take(2).map { it.jsonPrimitive.double }
        // PROJ's own answer for D001, a coordinate at a time.
        val d001 = Crs.transform("EPSG:4490", "EPSG:4547", doubleArrayOf(114.3, 30.6))
        assertEquals(d001[0], at("野外点")[0], 1e-3)
        assertEquals(d001[1], at("野外点")[1], 1e-3)
        assertEquals(listOf(500000.0, 3386000.0), at("ZK"), "the layer already in it stays where it was")
        val hole = all.filter { it.layer == "地块" && it.kind == "AcDbHatch" }.map { it.geometry.getValue("coordinates").jsonArray }.single { it.size == 2 }
        assertEquals(4, hole[1].jsonArray.size, "the hole is a hole")
        // Each ring of it, the hole's too, is a line where the fill ends; and no line comes before a fill, which would cover it.
        fun corners(line: kotlinx.serialization.json.JsonArray) = line.map { p -> p.jsonArray.take(2).map { Math.round(it.jsonPrimitive.double * 1000) } }.toSet()
        val edges = all.filter { it.layer == "地块" && it.kind == "AcDbPolyline" }.map { corners(it.geometry.getValue("coordinates").jsonArray) }
        assertTrue(hole.map { corners(it.jsonArray) }.all { it in edges }, "$hole $edges")
        val kinds = all.filter { it.layer == "地块" }.map { it.kind }
        assertEquals(kinds.sorted(), kinds, "AcDbHatch, then AcDbPolyline")
        // GBK, as old CAD programs read it, and the layer's colour on the layer.
        val text = file.readText(charset("GBK"))
        assertTrue("ANSI_936" in text && "野外点" in text && "\n420\n${0x123456}\n" in text, text.take(200))

        // What each layer's filter lets through, and what shows on the map.
        run(Workspace.LAYER_FILTER, """{"layer": "断层", "filter": "\"名称\" = 'F2'"}""")
        assertEquals(1, drawn(export("""{$merged, "srs": "EPSG:4547"}""")).count { it.layer == "断层" })
        assertEquals(setOf("zk 2", "zk_names 2"), drawn(export("""{$merged, "srs": "EPSG:4490", "view": [113.99, 30.59, 114.005, 30.601]}""")).map { it.layer }.toSet() - "ZK" - "ZK_names")
        run(Workspace.LAYER_FILTER, """{"layer": "断层", "filter": ""}""")

        // Only the one no projection takes is left: said as what it is.
        assertEquals(Workspace.NONE_IN_CRS, failure("""{$merged, "srs": "EPSG:4547", "view": [114.2, 94, 114.4, 96]}"""))
        assertEquals(Workspace.NOTHING_TO_EXPORT, failure("""{$merged, "srs": "EPSG:4547", "view": [10, 10, 11, 11]}"""))
        assertTrue(File(root, "导出").list()!!.none { it.startsWith(".") }, "nothing half-written stays")
        assertTrue(run(Workspace.EXPORT, """{"format": "dxf", "layer": "ZK", "one_file": true}""") !is Outcome.Done, "one layer is one file already")
    }

    /** A layer alone too has the edges of its areas: a square with a hole is a fill and two lines, a layer of lines what it was. */
    @Test
    fun aLayersDrawingHasTheEdgesOfItsAreas() {
        val before = drawn(export("""{"format": "dxf", "layer": "地块"}"""))
        assertEquals(listOf("AcDbHatch", "AcDbPolyline"), before.map { it.kind })
        run(Editing.START, """{"layer": "地块"}""")
        run(Editing.ADD, """{"layer": "地块", "geometry": {"type": "Polygon", "coordinates": [[[114.4, 30.6], [114.5, 30.6], [114.5, 30.7], [114.4, 30.6]], [[114.46, 30.61], [114.48, 30.61], [114.48, 30.63], [114.46, 30.61]]]}, "properties": {}}""")
        run(Editing.ADD, """{"layer": "地块", "properties": {"名称": "没画的"}}""")
        run(Editing.SAVE_ALL)
        val now = drawn(export("""{"format": "dxf", "layer": "地块"}"""))
        assertEquals(listOf("AcDbHatch", "AcDbHatch", "AcDbPolyline", "AcDbPolyline", "AcDbPolyline"), now.map { it.kind })
        val line = now.last().geometry.getValue("coordinates").jsonArray
        assertEquals(line.first().toString(), line.last().toString(), "closed")
        assertEquals(listOf("AcDbPolyline"), drawn(export("""{"format": "dxf", "layer": "断层"}""")).map { it.kind })
        assertEquals(listOf("地块.dxf", "断层.dxf", "野外点.dxf"), entries(export("""{"format": "dxf"}""")).sorted(), "nothing else in the zip")
    }

    @Test
    fun aDrawingLeavesOutFeaturesWithNoPosition() {
        run(Editing.START, """{"layer": "断层"}""")
        run(Editing.ADD, """{"layer": "断层", "properties": {"名称": "没画的"}}""")
        run(Editing.SAVE_ALL)
        assertEquals("1", said("""{"format": "dxf", "layer": "断层"}""").getValue("no_position").jsonPrimitive.content)
        assertEquals(1, drawn(export("""{"format": "dxf", "layer": "断层"}""")).size, "the fault that has one")
        assertEquals(listOf("地块.dxf", "断层.dxf", "野外点.dxf"), entries(export("""{"format": "dxf"}""")).sorted())
        assertTrue("no_position" !in said("""{"format": "dxf", "layer": "地块"}"""), "nothing is said of a layer drawn whole")
        // With a filter that leaves only that one, there is nothing to draw, and it is not the filter's doing.
        run(Workspace.LAYER_FILTER, """{"layer": "断层", "filter": "\"名称\" = '没画的'"}""")
        assertEquals(Workspace.NO_POSITION, failure("""{"format": "dxf", "layer": "断层"}"""))
        assertEquals("1", said("""{"format": "dxf"}""").getValue("no_position").jsonPrimitive.content, "the other layers go out")
        // The other formats have a row for it, with no shape. The project itself is as it was.
        assertEquals(1, Json.parseToJsonElement(export("""{"format": "geojson", "layer": "断层"}""").readText()).jsonObject.getValue("features").jsonArray.size)
        run(Workspace.LAYER_FILTER, """{"layer": "断层", "filter": ""}""")
        assertEquals(2, workspace.current!!.count("断层"))
    }

    @Test
    fun anEmptyMixedLayerIsAnEmptyShapefile() {
        val source = File(context.cacheDir, "nothing.gpkg").apply { delete() }
        VectorDataset.create(source.path, "GPKG").use { ds -> ds.createLayer("空的", "GEOMETRY", "EPSG:4326", """[{"name": "名称", "type": "string"}]""") }
        VectorDataset.open(source.path, update = false, wal = false).use { workspace.current!!.importLayer(it, "空的", "空的") }
        val names = entries(export("""{"format": "shp", "layer": "空的", "language": "zh"}"""))
        assertTrue("空的.shp" in names && "空的.dbf" in names, names.toString())
        assertEquals(4, entries(export("""{"format": "shp", "language": "zh"}""")).count { it.endsWith(".shp") })
    }

    @Test
    fun longNamesStillFitInAFilesName() {
        // The longest names there are: 64 Chinese characters each, 192 bytes, where a file's name takes 255; the second in characters of four bytes.
        run(Workspace.CLOSE)
        assertTrue(run(Workspace.CREATE, """{"name": "${"工".repeat(64)}", "language": "zh"}""") is Outcome.Done)
        for (name in listOf("长".repeat(64), "𠮷".repeat(32))) {
            val made = run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh"}""")
            assertTrue(made is Outcome.Done, made.toString())
            for (format in ExportFormat.entries) {
                val file = export("""{"format": "${format.id}", "layer": "$name", "language": "zh"}""")
                assertTrue(file.isFile && file.name.toByteArray().size <= 255 && file.name.startsWith("工工工") && name.take(2) in file.name && '\uFFFD' !in file.name, file.name)
                export("""{"format": "${format.id}", "language": "zh"}""")
            }
        }
    }
}
