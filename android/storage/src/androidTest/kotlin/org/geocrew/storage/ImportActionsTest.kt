package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Vector files brought into a project: probed in their own process, then copied in as project layers.
@RunWith(AndroidJUnit4::class)
class ImportActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-import")
    private val journals = File(context.noBackupFilesDir, "journals-import")
    private val outside = File(context.filesDir, "import-outside")
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (dir in listOf(root, journals, outside)) dir.deleteRecursively()
        root.mkdirs()
        outside.mkdirs()
        val workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AttachmentActions(workspace, root).actions.forEach(::register)
        }
        run(Workspace.CREATE, """{"name": "导入", "language": "zh"}""")
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun json(file: File) = Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(file.path))

    private fun layers(o: Outcome): Map<String, JsonObject> =
        (o as Outcome.Done).output.jsonObject.getValue("layers").jsonArray.associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject }

    private fun count(layer: String) =
        (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.size

    private fun failure(o: Outcome) = (o as Outcome.Failed).code

    @Test
    fun aGeoJsonBecomesALayerNamedAfterIt() {
        val file = File(outside, "点位.geojson").apply {
            writeText(
                """{"type": "FeatureCollection", "features": [
                    {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"名称": "A1", "高程": 23.5}},
                    {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.31, 30.61]}, "properties": {"名称": "A2", "高程": 31}}]}""",
            )
        }
        val made = layers(run(ImportActions.IMPORT, """{"path": ${json(file)}}""")).getValue("点位")
        assertEquals("POINT", made.getValue("geometry").jsonPrimitive.content)
        assertEquals(2, count("点位"))
        val first = (run(Workspace.FEATURES, """{"layer": "点位"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray[0].jsonObject
        assertEquals("A1", first.getValue("properties").jsonObject.getValue("名称").jsonPrimitive.content, "fields and values come along")
    }

    @Test
    fun aGbkShapefileThatDoesNotSaySoIsReadAsGbk() {
        // Made in GBK, then stripped of what says so, as Shapefiles from older Chinese programs often are.
        val source = File(outside, "src.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"lith": "花岗岩"}}]}""")
        }
        val folder = File(outside, "gbk").apply { mkdirs() }
        val shp = File(folder, "岩性.shp")
        GeoCrewNative.run(arrayOf("vector", "convert", "--lco", "ENCODING=CP936", "--output-format", "ESRI Shapefile", source.path, shp.path))
        File(folder, "岩性.cpg").delete()
        val dbf = File(folder, "岩性.dbf")
        dbf.writeBytes(dbf.readBytes().also { it[29] = 0 })
        assertEquals("CP936", ShapefileText.undeclared(shp))

        layers(run(ImportActions.IMPORT, """{"path": ${json(shp)}}"""))
        val first = (run(Workspace.FEATURES, """{"layer": "岩性"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray[0].jsonObject
        assertEquals("花岗岩", first.getValue("properties").jsonObject.getValue("lith").jsonPrimitive.content)
    }

    @Test
    fun inAZipOnlyTheShapefilesInGbkAreReadAsGbk() {
        val source = File(outside, "src.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"lith": "花岗岩"}}]}""")
        }
        // 岩性 in GBK, stripped of what says so; 产状 in UTF-8, saying so in its .cpg.
        val folder = File(outside, "mixed").apply { mkdirs() }
        GeoCrewNative.run(arrayOf("vector", "convert", "--lco", "ENCODING=CP936", "--output-format", "ESRI Shapefile", source.path, File(folder, "岩性.shp").path))
        File(folder, "岩性.cpg").delete()
        File(folder, "岩性.dbf").let { dbf -> dbf.writeBytes(dbf.readBytes().also { it[29] = 0 }) }
        GeoCrewNative.run(arrayOf("vector", "convert", "--lco", "ENCODING=UTF-8", "--output-format", "ESRI Shapefile", source.path, File(folder, "产状.shp").path))
        val zip = File(outside, "混合.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for (part in folder.listFiles().orEmpty()) {
                out.putNextEntry(ZipEntry(part.name))
                part.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        assertEquals(setOf("岩性", "产状"), layers(run(ImportActions.IMPORT, """{"path": ${json(zip)}}""")).keys)
        for (layer in listOf("岩性", "产状")) {
            val first = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray[0].jsonObject
            assertEquals("花岗岩", first.getValue("properties").jsonObject.getValue("lith").jsonPrimitive.content, layer)
        }
    }

    @Test
    fun theLayersAskedForAreImportedAndNamesTakenGetANumber() {
        val gpkg = File(outside, "资料.gpkg")
        VectorDataset.create(gpkg.path, "GPKG").use { ds ->
            ds.createLayer("钻孔", "POINT", "EPSG:4490", """[{"name": "孔号", "type": "string"}]""")
            ds.add("钻孔", """{"geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"孔号": "ZK1"}}""")
            ds.createLayer("剖面", "LINESTRING", "EPSG:4547", """[{"name": "名称", "type": "string"}]""")
            ds.add("剖面", """{"geometry": {"type": "LineString", "coordinates": [[528000, 3386000], [529000, 3387000]]}, "properties": {"名称": "P1"}}""")
        }
        val onlyLines = layers(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}, "layers": ["剖面"]}"""))
        assertEquals(setOf("剖面"), onlyLines.keys)
        assertEquals("EPSG:4547", onlyLines.getValue("剖面").getValue("srs").jsonPrimitive.content, "the CRS comes along")
        val all = layers(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}}"""))
        assertEquals(setOf("剖面", "钻孔", "剖面 2"), all.keys)
        assertEquals(1, count("钻孔"))
        assertEquals(ImportActions.NOT_FOUND, failure(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}, "layers": ["无"]}""")))
        assertEquals("资料.gpkg: 剖面", source("剖面"), "the file and, of several, the layer")
        assertEquals("资料.gpkg: 钻孔", source("钻孔"))
        run(Workspace.LAYER_CREATE, """{"name": "新建", "language": "zh"}""")
        assertEquals(null, source("新建"), "made here, from no file")
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "导入"}""")
        assertEquals("资料.gpkg: 剖面", source("剖面"), "kept in the project")
        run(Workspace.LAYER_RENAME, """{"layer": "剖面", "to": "勘探线"}""")
        assertEquals("资料.gpkg: 剖面", source("勘探线"), "whatever it is called now")
    }

    private fun source(layer: String): String? =
        ((run(Workspace.LAYER_INFO, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject["source"] as? JsonPrimitive)?.content

    @Test
    fun aZippedShapefileIsReadFromInside() {
        val folder = File(outside, "shp").apply { mkdirs() }
        VectorDataset.create(File(folder, "界线.shp").path, "ESRI Shapefile").use { ds ->
            ds.createLayer("界线", "LINESTRING", "EPSG:4326", """[{"name": "name", "type": "string"}]""")
            ds.add("界线", """{"geometry": {"type": "LineString", "coordinates": [[114.3, 30.6], [114.4, 30.7]]}, "properties": {"name": "F1"}}""")
            // A Shapefile line layer holds multi-part lines too.
            ds.add("界线", """{"geometry": {"type": "MultiLineString", "coordinates": [[[114.3, 30.5], [114.4, 30.5]], [[114.5, 30.5], [114.6, 30.6]]]}, "properties": {"name": "F2"}}""")
        }
        val zip = File(outside, "地质界线.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for (part in folder.listFiles().orEmpty()) {
                out.putNextEntry(ZipEntry(part.name))
                part.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        val made = layers(run(ImportActions.IMPORT, """{"path": ${json(zip)}}"""))
        assertEquals("MULTILINESTRING", made.getValue("地质界线").getValue("geometry").jsonPrimitive.content, "multi-part, as some lines are")
        assertEquals(2, count("地质界线"))
        assertEquals("地质界线.zip", source("地质界线"), "one layer: the file alone")
    }

    @Test
    fun whatIsNotVectorDataOrHasNoCrsIsRefused() {
        val tif = File(outside, "影像.tif")
        GeoCrewNative.makeTestRaster(tif.path)
        assertEquals(ImportActions.NOT_VECTOR, failure(run(ImportActions.IMPORT, """{"path": ${json(tif)}}""")))
        assertEquals(ImportActions.UNREADABLE, failure(run(ImportActions.IMPORT, """{"path": ${json(File(outside, "x.txt").apply { writeText("x") })}}""")))
        val folder = File(outside, "noprj").apply { mkdirs() }
        VectorDataset.create(File(folder, "无坐标.shp").path, "ESRI Shapefile").use { ds ->
            ds.createLayer("无坐标", "POINT", null, "[]")
            ds.add("无坐标", """{"geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {}}""")
        }
        assertEquals(ImportActions.NO_CRS, failure(run(ImportActions.IMPORT, """{"path": ${json(File(folder, "无坐标.shp"))}}""")))
        assertEquals(emptySet(), layers(run(Workspace.CURRENT)).keys, "nothing left behind")
    }

    @Test
    fun aKmzBringsThePicturesItsPlacemarksShowAndNothingFromOutsideIt() {
        fun picture(format: android.graphics.Bitmap.CompressFormat, color: Int): ByteArray {
            val bitmap = android.graphics.Bitmap.createBitmap(5, 3, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            return java.io.ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray()
        }
        fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val a = picture(android.graphics.Bitmap.CompressFormat.JPEG, android.graphics.Color.RED)
        val b = picture(android.graphics.Bitmap.CompressFormat.PNG, android.graphics.Color.BLUE)
        val c = picture(android.graphics.Bitmap.CompressFormat.JPEG, android.graphics.Color.GREEN)
        // The KML is in a folder of the KMZ, not at its top, so its pictures are found next to it; c.jpg sits one up, reached only by ../.
        // Two placemarks share a name: only the one whose description shows a.jpg gets it. a.jpg is shown twice there, and kept once.
        // B names its picture in ExtendedData, with %20 for the space; D's pictures are on the web or not in the KMZ.
        val kml = """<?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>路线</name>
            <Placemark><name>A 露头</name><description><![CDATA[<p>砂岩</p><img src="files/a.jpg" width="480"/><a href="files/a.jpg">原图</a>]]></description>
              <Point><coordinates>114.30,30.60</coordinates></Point></Placemark>
            <Placemark><name>B 照片点</name><ExtendedData><Data name="照片"><value>files/b%20图.png</value></Data></ExtendedData>
              <Point><coordinates>114.31,30.61</coordinates></Point></Placemark>
            <Placemark><name>C 往上</name><description><![CDATA[<img src="../c.jpg">]]></description>
              <Point><coordinates>114.32,30.62</coordinates></Point></Placemark>
            <Placemark><name>D 网上</name><description><![CDATA[<img src="https://example.com/d.jpg"><img src="files/没有.jpg">]]></description>
              <Point><coordinates>114.33,30.63</coordinates></Point></Placemark>
            <Placemark><name>A 露头</name><description>同名的另一个点</description>
              <Point><coordinates>0.000001,-0.000002</coordinates></Point></Placemark>
            </Document></kml>
        """
        val file = File(outside, "路线.kmz")
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in listOf("路线/doc.kml" to kml.toByteArray(), "路线/files/a.jpg" to a, "路线/files/b 图.png" to b, "c.jpg" to c)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""") as Outcome.Done
        assertEquals(2, done.output.jsonObject.getValue("photos").jsonPrimitive.content.toInt(), "a.jpg and b 图.png")
        assertEquals(2, done.output.jsonObject.getValue("photos_left_out").jsonPrimitive.content.toInt(), "../c.jpg and 没有.jpg; the web picture is not counted")
        assertEquals(5, count("路线"), "every placemark comes, with pictures or without")
        val features = (run(Workspace.FEATURES, """{"layer": "路线"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject }
        fun named(feature: JsonObject) = feature.getValue("properties").jsonObject.entries.first { it.key.equals("name", ignoreCase = true) }.value.jsonPrimitive.content
        fun attached(feature: JsonObject) =
            (run(AttachmentActions.LIST, """{"layer": "路线", "fid": ${feature.getValue("id").jsonPrimitive.content}}""") as Outcome.Done)
                .output.jsonObject.getValue("attachments").jsonArray.map { it.jsonObject }
        val got = features.map { named(it) to attached(it).map { x -> x.getValue("name").jsonPrimitive.content to x.getValue("file").jsonPrimitive.content } }
        assertEquals(
            listOf(
                "A 露头" to listOf("a.jpg" to sha256(a)),
                "B 照片点" to listOf("b 图.png" to sha256(b)),
                "C 往上" to emptyList(),
                "D 网上" to emptyList(),
                "A 露头" to emptyList(),
            ),
            got,
        )
        val folder = File(root, "${org.geocrew.core.project.ProjectFormat.PROJECTS}/导入/${org.geocrew.core.project.ProjectFormat.ATTACHMENTS}")
        kotlin.test.assertTrue(folder.walk().any { it.isFile && it.readBytes().contentEquals(a) }, "the photo is kept as it was in the KMZ")
        kotlin.test.assertFalse(folder.walk().any { it.isFile && it.readBytes().contentEquals(c) }, "nothing from outside the KML's folder")
        kotlin.test.assertTrue(File(System.getProperty("java.io.tmpdir")!!).listFiles().orEmpty().none { it.name.startsWith("geocrew-kmz") }, "the unpacked KML is cleared away")
    }

    // Many points share the name 照片 and have no description; the layers are taken in another order than the file has
    // them, and the zip's names are in GBK, as Chinese Windows writes them.
    @Test
    fun pointsOfOneNameEachGetTheirOwnPictureByWhereTheyAre() {
        fun picture(color: Int): ByteArray {
            val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        }
        fun mark(file: String?, at: String) =
            "<Placemark><name>照片</name>" + (file?.let { """<ExtendedData><Data name="图"><value>$it</value></Data></ExtendedData>""" } ?: "") +
                "<Point><coordinates>$at</coordinates></Point></Placemark>"
        val kml = """<?xml version="1.0" encoding="UTF-8"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>
            <Folder><name>甲</name>${mark("图/一.jpg", "114.1,30.1")}${mark(null, "114.2,30.2")}</Folder>
            <Folder><name>乙</name>${mark("图/二.jpg", "114.3,30.3,25")}</Folder></Document></kml>"""
        val file = File(outside, "照片点.kmz")
        ZipOutputStream(file.outputStream(), java.nio.charset.Charset.forName("GBK")).use { zip ->
            for ((name, bytes) in listOf("doc.kml" to kml.toByteArray(), "图/一.jpg" to picture(android.graphics.Color.RED), "图/二.jpg" to picture(android.graphics.Color.BLUE))) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        // What the file page asks first: the layers of the KML inside.
        assertEquals(
            listOf("甲", "乙"),
            Probe.summarize(file.path).getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content },
        )
        val done = run(ImportActions.IMPORT, """{"path": ${json(file)}, "layers": ["乙", "甲"]}""") as Outcome.Done
        assertEquals("2", done.output.jsonObject.getValue("photos").jsonPrimitive.content)
        assertEquals("0", done.output.jsonObject.getValue("photos_left_out").jsonPrimitive.content)
        fun pictures(layer: String) = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { f ->
            (run(AttachmentActions.LIST, """{"layer": "$layer", "fid": ${f.jsonObject.getValue("id").jsonPrimitive.content}}""") as Outcome.Done)
                .output.jsonObject.getValue("attachments").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        }
        assertEquals(listOf(listOf("一.jpg"), emptyList()), pictures("甲"))
        assertEquals(listOf(listOf("二.jpg")), pictures("乙"))
    }

    @Test
    fun aKmzWithNoKmlIsRefused() {
        val file = File(outside, "空.kmz")
        ZipOutputStream(file.outputStream()).use { it.putNextEntry(ZipEntry("a.txt")); it.closeEntry() }
        assertEquals(ImportActions.NOT_VECTOR, failure(run(ImportActions.IMPORT, """{"path": ${json(file)}}""")))
    }
}
