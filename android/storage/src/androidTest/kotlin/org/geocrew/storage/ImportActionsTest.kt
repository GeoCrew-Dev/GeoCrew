package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.SevenParameters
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
    private lateinit var workspace: Workspace

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (dir in listOf(root, journals, outside)) dir.deleteRecursively()
        root.mkdirs()
        outside.mkdirs()
        workspace = Workspace(Projects(root, journals))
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
    fun aBigGeoPackageLayerComesInWhole() {
        // Read in pages: more than one of them, with gaps in the fids and a feature of no position at the seam.
        val file = File(outside, "很多.gpkg")
        VectorDataset.create(file.path, "GPKG").use { ds ->
            ds.createLayer("很多", "POINT", "EPSG:4326", """[{"name": "编号", "type": "integer"}, {"name": "记", "type": "string"}]""")
            ds.begin()
            for (n in 1..12_000) {
                val geometry = if (n == 5001) "null" else """{"type": "Point", "coordinates": [${100 + n / 1000.0}, 30]}"""
                ds.add("很多", """{"geometry": $geometry, "properties": {"编号": $n, "记": "第 $n 个"}}""")
            }
            ds.sql("DELETE FROM \"很多\" WHERE fid % 1000 = 7")
            ds.commit()
        }
        run(Workspace.CREATE, """{"name": "大的", "language": "zh"}""")
        assertTrue(run(ImportActions.IMPORT, """{"path": "${file.path}"}""") is Outcome.Done)
        val features = (run(Workspace.FEATURES, """{"layer": "很多"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject }
        val numbers = (1..12_000).filter { it % 1000 != 7 }
        assertEquals(numbers.map { "$it 第 $it 个" }, features.map { f -> f.getValue("properties").jsonObject.let { "${it.getValue("编号").jsonPrimitive.content} ${it.getValue("记").jsonPrimitive.content}" } })
        assertEquals(listOf(5001), features.indices.filter { features[it]["geometry"] is kotlinx.serialization.json.JsonNull || features[it]["geometry"] == null }.map { numbers[it] })
    }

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
    fun fieldsCalledLikeTheTablesOwnColumnsTakeANumber() {
        // fid twice the same, as features put together from two GeoPackages by QGIS have it, and once missing; geom, as from a
        // database; and a field that has the next name already. Then a fid that is text, and one that is a fraction.
        val file = File(outside, "合并.geojson").apply {
            writeText(
                """{"type": "FeatureCollection", "features": [
                    {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"fid": 1, "fid 2": "甲", "GEOM": "x", "名称": "A"}},
                    {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.4, 30.6]}, "properties": {"fid": 1, "fid 2": "乙", "GEOM": null, "名称": "B"}},
                    {"type": "Feature", "geometry": null, "properties": {"fid": -7, "名称": "C"}}]}""",
            )
        }
        layers(run(ImportActions.IMPORT, """{"path": ${json(file)}}"""))
        fun features(layer: String) = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject }
        fun values(layer: String, field: String) = features(layer).map { it.getValue("properties").jsonObject.getValue(field).jsonPrimitive.content }
        assertEquals(listOf("1", "1", "-7"), values("合并", "fid 3"))
        assertEquals(listOf("甲", "乙", "null"), values("合并", "fid 2"))
        assertEquals(listOf("x", "null", "null"), values("合并", "GEOM 2"))
        assertEquals(listOf("A", "B", "C"), values("合并", "名称"))
        assertEquals(listOf("1", "2", "3"), features("合并").map { it.getValue("id").jsonPrimitive.content }, "ids of their own, none below 0: those are features not saved yet")
        for ((name, fid) in listOf("文字" to "\"P-1\"", "小数" to "1.5")) {
            val other = File(outside, "$name.geojson").apply {
                writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"FID": $fid}}]}""")
            }
            layers(run(ImportActions.IMPORT, """{"path": ${json(other)}}"""))
            assertEquals(listOf(fid.trim('"')), values(name, "FID 2"))
        }
    }

    @Test
    fun aFailedImportLeavesNoLayerInTheListNorInTheFile() {
        val before = layers(run(Workspace.CURRENT)).keys
        val tables = workspace.current!!.tableNames
        // Refused while the layer is made: more fields than a table can have (SQLite takes 2000).
        val wide = File(outside, "太宽.geojson").apply {
            val fields = (1..2100).joinToString { "\"f$it\": $it" }
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {$fields}}]}""")
        }
        assertEquals("error", failure(run(ImportActions.IMPORT, """{"path": ${json(wide)}}""")))
        assertEquals(before, layers(run(Workspace.CURRENT)).keys)
        assertEquals(tables, workspace.current!!.tableNames)
        // Stopped while it is filled: no room left. The file may grow by 40 pages, the features take some 500.
        val pages = rows(workspace.current!!.data { it }, "PRAGMA page_count").single().values.single()!!.toInt()
        workspace.current!!.data { it.sql("PRAGMA max_page_count = ${pages + 40}") }
        val big = File(outside, "装不下.geojson").apply {
            val text = "岩".repeat(300)
            writeText("""{"type": "FeatureCollection", "features": [${(1..2000).joinToString { """{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"描述": "$text$it"}}""" }}]}""")
        }
        assertEquals("error", failure(run(ImportActions.IMPORT, """{"path": ${json(big)}}""")))
        assertEquals(before, layers(run(Workspace.CURRENT)).keys, "the list has no layer that is not there")
        assertEquals(tables, workspace.current!!.tableNames)
        // With room again it comes in, under its own name.
        workspace.current!!.data { it.sql("PRAGMA max_page_count = 1000000") }
        run(ImportActions.IMPORT, """{"path": ${json(big)}}""")
        assertEquals(2000, count("装不下"))
    }

    // Shapefile [name] of one point called [text], its parts by extension.
    private fun shapefile(name: String, text: String, gbk: Boolean = false): Map<String, ByteArray> {
        val source = File(outside, "src-$name.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"lith": "$text"}}]}""")
        }
        val folder = File(outside, "parts-$name").apply { deleteRecursively(); mkdirs() }
        GeoCrewNative.run(arrayOf("vector", "convert", "--lco", "ENCODING=" + if (gbk) "CP936" else "UTF-8", "--output-format", "ESRI Shapefile", source.path, File(folder, "$name.shp").path))
        val parts = folder.listFiles().orEmpty().associate { it.extension to it.readBytes() }
        return if (!gbk) parts else (parts - "cpg").mapValues { (extension, bytes) -> if (extension == "dbf") bytes.also { it[29] = 0 } else bytes }
    }

    private fun zipped(name: String, names: Charset, entries: List<Pair<String, ByteArray>>) = File(outside, name).apply {
        ZipOutputStream(outputStream(), names).use { out -> for ((entry, bytes) in entries) { out.putNextEntry(ZipEntry(entry)); out.write(bytes); out.closeEntry() } }
    }

    private fun lith(layer: String) =
        (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue("lith").jsonPrimitive.content }

    @Test
    fun shapefilesInTheFoldersOfAZipComeIn() {
        val made = layers(run(Workspace.CURRENT)).keys
        // A folder zipped rather than the files in it, with a note beside it: one layer, named after the zip.
        val one = shapefile("露头", "花岗岩")
        val zip = zipped("一队.zip", Charsets.UTF_8, listOf("资料/说明.txt" to ByteArray(3)) + one.map { (e, b) -> "资料/野外/露头.$e" to b })
        assertEquals(made + "一队", layers(run(ImportActions.IMPORT, """{"path": ${json(zip)}}""")).keys)
        assertEquals(listOf("花岗岩"), lith("一队"))
        // Two folders, each with a Shapefile of the same name, one beside them; names in GBK that the zip does not say, and text in GBK in one.
        val old = shapefile("露头", "砂岩", gbk = true)
        val several = zipped(
            "两队.zip", Charset.forName("GBK"),
            one.map { (e, b) -> "甲/露头.$e" to b } + old.map { (e, b) -> "乙/露头.$e" to b } + shapefile("样品", "灰岩").map { (e, b) -> "样品.$e" to b },
        )
        val read = runBlocking { Probe.inspect(context, several.path) }.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(listOf("露头", "露头 2", "样品"), read)
        assertEquals(made + "一队" + read, layers(run(ImportActions.IMPORT, """{"path": ${json(several)}}""")).keys)
        assertEquals(listOf("花岗岩"), lith("露头"))
        assertEquals(listOf("砂岩"), lith("露头 2"))
        assertEquals(listOf("灰岩"), lith("样品"))
        // Only those picked.
        run(ImportActions.IMPORT, """{"path": ${json(several)}, "layers": ["露头 2"]}""")
        assertEquals(listOf("砂岩"), lith("露头 2 2"))
    }

    @Test
    fun aZipWithBackslashesOrDotsBeforeItsNamesComesIn() {
        val made = layers(run(Workspace.CURRENT)).keys
        // As some Windows software writes folders, and as "zip -r x.zip ./*" did in others; the text in GBK, unsaid, so the .dbf has to be found too.
        val old = shapefile("露头", "砂岩", gbk = true)
        for ((name, before) in listOf("反斜杠" to "资料\\野外\\", "点斜杠" to "./资料/", "当前" to "./")) {
            val zip = zipped("$name.zip", Charset.forName("GBK"), old.map { (e, b) -> "${before}露头.$e" to b })
            run(ImportActions.IMPORT, """{"path": ${json(zip)}}""")
            assertEquals(listOf("砂岩"), lith(name), name)
        }
        assertEquals(made + setOf("反斜杠", "点斜杠", "当前"), layers(run(Workspace.CURRENT)).keys)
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
    fun aGbkMapInfoFileThatSaysNeutralIsReadAsGbk() {
        fun value(layer: String, field: String) = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject
            .getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject.getValue(field).jsonPrimitive.content }
        // As many programs write them: Neutral, or nothing at all, whatever the text is in. The third is UTF-8 cut by its field's
        // width in the middle of a character (岩 is E5 B2 A9), which does not make it GBK; 薇 has a byte 0x5E and 乗 a byte 0x5C in GBK.
        val gbk = Charset.forName("GBK")
        fun mif(name: String, charset: String, encoding: Charset, rock: ByteArray) = File(outside, "$name.mif").also { file ->
            File(outside, "$name.MID").writeBytes("\"".toByteArray() + rock + "\",1\r\n\"\",2\r\n".toByteArray())
            file.writeBytes("Version 300\r\n${charset}Delimiter \",\"\r\nCoordSys Earth Projection 1, 104\r\nColumns 2\r\n  岩性 Char(20)\r\n  n Integer\r\nData\r\n\r\nPoint 114.3 30.6\r\nPoint 114.4 30.7\r\n".toByteArray(encoding))
        }
        val neutral = mif("中性", "Charset \"Neutral\"\r\n", gbk, "花岗岩薇乗".toByteArray(gbk))
        val before = neutral.readBytes()
        layers(run(ImportActions.IMPORT, """{"path": ${json(neutral)}}"""))
        assertEquals(listOf("花岗岩薇乗", ""), value("中性", "岩性"))
        layers(run(ImportActions.IMPORT, """{"path": ${json(mif("没写", "", gbk, "砂岩".toByteArray(gbk)))}}"""))
        assertEquals("砂岩", value("没写", "岩性").first())
        layers(run(ImportActions.IMPORT, """{"path": ${json(mif("通用", "Charset \"Neutral\"\r\n", Charsets.UTF_8, "花岗岩".toByteArray().copyOf(8)))}}"""))
        assertTrue(value("通用", "岩性").first().startsWith("花岗"), "UTF-8 stays UTF-8")

        // A table of the binary kind, its numbers beside the text: 200 and -1 have bytes above 127, and are no text.
        val tab = File(outside, "矿点.tab")
        val given = File(outside, "矿点.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [
                {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"n": 200, "矿种": "铜矿"}},
                {"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.4, 30.7]}, "properties": {"n": -1, "矿种": "金"}}]}""")
        }
        GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "MapInfo File", "--co", "ENCODING=CP936", given.path, tab.path))
        val header = String(tab.readBytes(), Charsets.ISO_8859_1)
        assertTrue("WindowsSimpChinese" in header, header)
        tab.writeBytes(header.replace("WindowsSimpChinese", "Neutral").toByteArray(Charsets.ISO_8859_1))
        layers(run(ImportActions.IMPORT, """{"path": ${json(tab)}}"""))
        assertEquals(listOf("铜矿", "金"), value("矿点", "矿种"))
        assertEquals(listOf("200", "-1"), value("矿点", "n"))

        assertTrue(before.contentEquals(neutral.readBytes()), "the file itself is left as it was")
        for (part in listOf("中性.MID", "矿点.dat", "矿点.map")) assertTrue(outside.listFiles().orEmpty().any { it.name.equals(part, ignoreCase = true) }, part)
        assertEquals(emptyList(), File(System.getProperty("java.io.tmpdir")!!).listFiles().orEmpty().filter { it.name.startsWith("geocrew-import") }.map { it.name }, "nothing left behind")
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
        // A site's own grid, as MapInfo writes one: it names a coordinate system, yet does not say where on the earth it is.
        val mif = File(outside, "矿区.mif")
        File(outside, "矿区.mid").writeText("1\n")
        mif.writeText("Version 300\nCharset \"Neutral\"\nDelimiter \",\"\nCoordSys NonEarth Units \"m\" Bounds (0, 0) (1000, 1000)\nColumns 1\n  n Integer\nData\n\nPoint 120 340\n")
        assertEquals(ImportActions.NO_CRS, failure(run(ImportActions.IMPORT, """{"path": ${json(mif)}}""")))
        assertEquals(emptySet(), layers(run(Workspace.CURRENT)).keys, "nothing left behind")
    }

    @Test
    fun tablesBesideTheLayersStayOutAndOneThatCannotComeInLeavesNoneOfTheOthers() {
        fun one(name: String) = File(outside, "$name.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"名": "$name"}}]}""")
        }.path
        val gpkg = File(outside, "成果.gpkg")
        GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "GPKG", "--output-layer", "岩性", one("岩性"), gpkg.path))
        // As QGIS keeps a layer's style in a GeoPackage: a table without geometry.
        VectorDataset.open(gpkg.path, update = true, wal = false).use { ds ->
            ds.sql("CREATE TABLE layer_styles (id INTEGER PRIMARY KEY AUTOINCREMENT, f_table_name TEXT, styleQML TEXT)")
            ds.sql("INSERT INTO layer_styles (f_table_name, styleQML) VALUES ('岩性', '<qgis/>')")
            ds.sql("INSERT INTO gpkg_contents (table_name, data_type, identifier) VALUES ('layer_styles', 'attributes', 'layer_styles')")
        }
        assertEquals(listOf("岩性", "layer_styles"), runBlocking { Probe.inspect(context, gpkg.path) }.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        val before = layers(run(Workspace.CURRENT)).keys
        // The one layer in it is named after the file.
        assertEquals(before + "成果", layers(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}}""")).keys)
        // Asked for by name, it is said why it cannot come in.
        assertEquals(ImportActions.NO_CRS, failure(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}, "layers": ["layer_styles"]}""")))

        // Two layers, the second of which does not say where on the earth it is.
        GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "GPKG", "--output-layer", "矿区", "--update", one("矿区"), gpkg.path))
        VectorDataset.open(gpkg.path, update = true, wal = false).use { ds ->
            ds.sql("UPDATE gpkg_geometry_columns SET srs_id = -1 WHERE table_name = '矿区'")
            ds.sql("UPDATE gpkg_contents SET srs_id = -1 WHERE table_name = '矿区'")
        }
        assertEquals(ImportActions.NO_CRS, failure(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}}""")))
        assertEquals(before + "成果", layers(run(Workspace.CURRENT)).keys, "neither of the two")
        assertEquals(before + "成果" + "岩性", layers(run(ImportActions.IMPORT, """{"path": ${json(gpkg)}, "layers": ["岩性"]}""")).keys)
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
        val out = picture(android.graphics.Bitmap.CompressFormat.JPEG, android.graphics.Color.YELLOW)
        // The KML is in a folder of the KMZ, not at its top, so its pictures are found next to it; c.jpg sits one up, reached by ../,
        // and 外.jpg two up, which is out of the KMZ, though an entry of it has that name.
        // Two placemarks share a name: only the one whose description shows a.jpg gets it. a.jpg is shown twice there, and kept once.
        // B names its picture in ExtendedData, with %20 for the space; D's pictures are on the web or not in the KMZ.
        val kml = """<?xml version="1.0" encoding="UTF-8"?>
            <kml xmlns="http://www.opengis.net/kml/2.2"><Document><name>路线</name>
            <Placemark><name>A 露头</name><description><![CDATA[<p>砂岩</p><img src="files/a.jpg" width="480"/><a href="files/a.jpg">原图</a>]]></description>
              <Point><coordinates>114.30,30.60</coordinates></Point></Placemark>
            <Placemark><name>B 照片点</name><ExtendedData><Data name="照片"><value>files/b%20图.png</value></Data></ExtendedData>
              <Point><coordinates>114.31,30.61</coordinates></Point></Placemark>
            <Placemark><name>C 往上</name><description><![CDATA[<img src="files/.././../c.jpg"><img src="../../外.jpg">]]></description>
              <Point><coordinates>114.32,30.62</coordinates></Point></Placemark>
            <Placemark><name>D 网上</name><description><![CDATA[<img src="https://example.com/d.jpg"><img src="files/没有.jpg">]]></description>
              <Point><coordinates>114.33,30.63</coordinates></Point></Placemark>
            <Placemark><name>A 露头</name><description>同名的另一个点</description>
              <Point><coordinates>0.000001,-0.000002</coordinates></Point></Placemark>
            </Document></kml>
        """
        val file = File(outside, "路线.kmz")
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, bytes) in listOf("路线/doc.kml" to kml.toByteArray(), "路线/files/a.jpg" to a, "路线/files/b 图.png" to b, "c.jpg" to c, "../外.jpg" to out)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""") as Outcome.Done
        assertEquals(3, done.output.jsonObject.getValue("photos").jsonPrimitive.content.toInt(), "a.jpg, b 图.png and c.jpg")
        assertEquals(2, done.output.jsonObject.getValue("photos_left_out").jsonPrimitive.content.toInt(), "外.jpg and 没有.jpg; the web picture is not counted")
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
                "C 往上" to listOf("c.jpg" to sha256(c)),
                "D 网上" to emptyList(),
                "A 露头" to emptyList(),
            ),
            got,
        )
        val folder = File(root, "${org.geocrew.core.project.ProjectFormat.PROJECTS}/导入/${org.geocrew.core.project.ProjectFormat.ATTACHMENTS}")
        kotlin.test.assertTrue(folder.walk().any { it.isFile && it.readBytes().contentEquals(a) }, "the photo is kept as it was in the KMZ")
        kotlin.test.assertFalse(folder.walk().any { it.isFile && it.readBytes().contentEquals(out) }, "nothing from outside the KMZ")
        kotlin.test.assertTrue(File(System.getProperty("java.io.tmpdir")!!).listFiles().orEmpty().none { it.name.startsWith("geocrew-kmz") }, "the unpacked KML is cleared away")
    }

    /** Stopped at whichever look: none of its layers is left, nor a photo it brought; what was in the project before stays, and the same file comes in whole after. */
    @Test
    fun aStoppedImportLeavesNothingOfItself() {
        // Asked to stop at its [at]th look, and counting them.
        class StopsAt(private val at: Int) : LongWork() {
            var looks = 0
            override fun stopping(): Boolean = ++looks >= at
        }
        fun import(file: File, work: LongWork): Outcome = runBlocking(LongWork.current.asContextElement(work)) {
            registry.invoke(Caller.USER, ImportActions.IMPORT, Json.parseToJsonElement("""{"path": ${json(file)}}""").jsonObject)
        }
        val attachments = File(root, "${ProjectFormat.PROJECTS}/导入/${ProjectFormat.ATTACHMENTS}")
        fun state() = mapOf(
            "layers" to workspace.current!!.layers.map { "$it ${workspace.current!!.count(it.name)}" },
            // GeoCrew's own tables of what layers look like come to be when first needed, empty.
            "tables" to workspace.current!!.data { it.sql("SELECT name, sql FROM sqlite_master WHERE name NOT LIKE 'geocrew%' AND tbl_name NOT LIKE 'geocrew%' ORDER BY name") },
            "contents" to workspace.current!!.data { it.sql("SELECT table_name FROM gpkg_contents ORDER BY table_name") },
            "files" to attachments.walk().filter { it.isFile }.map { it.name }.sorted().toList(),
            "temporary" to File(System.getProperty("java.io.tmpdir")!!).list().orEmpty().filter { it.startsWith("geocrew") }.sorted(),
        )

        // The project has one of the two photos already: that one is not the import's to take away.
        val old = picture(android.graphics.Color.RED)
        val new = picture(android.graphics.Color.BLUE)
        fun photo(name: String, file: String, at: String) = point(name, at, "<description><![CDATA[<img src=\"$file\">]]></description>")
        run(ImportActions.IMPORT, """{"path": ${json(kmz("原有.kmz", "doc.kml" to kml(photo("旧", "a.jpg", "114,30")), "a.jpg" to old))}}""")
        var kept = state()
        assertTrue((kept.getValue("files") as List<*>).isNotEmpty(), "a photo is there")

        val two = File(outside, "两层.gpkg")
        VectorDataset.create(two.path).use { ds ->
            for (layer in listOf("甲", "乙")) {
                ds.createLayer(layer, "POINT", "EPSG:4326", """[{"name": "n", "type": "integer"}]""")
                for (n in 1..3) ds.add(layer, """{"geometry": {"type": "Point", "coordinates": [114.$n, 30]}, "properties": {"n": $n}}""")
            }
        }
        val photos = kmz("照片.kmz", "doc.kml" to kml(photo("一", "a.jpg", "114.1,30") + photo("二", "b.jpg", "114.2,30")), "a.jpg" to old, "b.jpg" to new)
        // The looks: at each feature of both layers, at each feature with photos, and at the end.
        for ((file, least) in listOf(two to 3 + 3 + 1, photos to 2 + 2 + 1)) {
            var at = 1
            while (true) {
                val work = StopsAt(at)
                val stopped = runCatching { import(file, work) }
                if (stopped.isSuccess) break
                assertTrue(stopped.exceptionOrNull() is LongWork.Stopped, "${file.name} at look $at: ${stopped.exceptionOrNull()}")
                assertEquals(kept, state(), "${file.name} stopped at look $at")
                at++
            }
            assertTrue(at > least, "${file.name} was stopped at ${at - 1} looks")
            assertTrue(at < 50, "it ends")
            // It has come in whole now, the last time nobody stopped it.
            kept = state()
        }
        assertEquals(listOf("乙", "原有", "照片", "甲").sorted(), workspace.current!!.layers.map { it.name }.sorted())
        assertEquals(listOf(3, 3, 2), listOf("甲", "乙", "照片").map(::count))
        assertTrue(attachments.walk().any { it.isFile && it.readBytes().contentEquals(new) }, "its photo came this time")
        assertTrue(attachments.walk().any { it.isFile && it.readBytes().contentEquals(old) }, "the one that was there still is")
    }

    /** Layers of kinds that may have curves, as ArcGIS and QGIS make them: shapes of straight sides alone come in as the lines and areas they are. */
    @Test
    fun shapesOfCurvedKindsComeInAsLinesAndAreas() {
        val shapes = listOf(
            "MULTISURFACE (((114 30,115 30,115 31,114 30)))" to "MultiPolygon",
            "MULTISURFACE (CURVEPOLYGON (COMPOUNDCURVE ((114 30,115 30),(115 30,115 31,114 30))))" to "MultiPolygon",
            "CURVEPOLYGON ((114 30,115 30,115 31,114 30))" to "Polygon",
            "CURVEPOLYGON (CIRCULARSTRING (114 30,114.1 30.1,114.2 30,114.1 29.9,114 30))" to "Polygon",
            "MULTICURVE ((114 30,115 30))" to "MultiLineString",
            "COMPOUNDCURVE ((114 30,115 30),(115 30,115 31))" to "LineString",
            // GDAL gives no parts for one with an empty point in it: the feature comes without a place, and the file does come in.
            "GEOMETRYCOLLECTION (POINT EMPTY,POINT (114 30))" to null,
        )
        val table = File(outside, "弧段.csv").apply { writeText("WKT,名称\n" + shapes.joinToString("") { (wkt, _) -> "\"$wkt\",甲\n" }) }
        val bare = File(outside, "没坐标系.gpkg")
        GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "GPKG", table.path, bare.path))
        val file = File(outside, "弧段.gpkg")
        GeoCrewNative.run(arrayOf("vector", "edit", "--crs", "EPSG:4326", "--output-format", "GPKG", bare.path, file.path))
        run(ImportActions.IMPORT, """{"path": ${json(file)}}""")
        val got = (run(Workspace.FEATURES, """{"layer": "弧段"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { (it.jsonObject["geometry"] as? JsonObject)?.get("type")?.jsonPrimitive?.content }
        assertEquals(shapes.map { it.second }, got)
        // One such file is a layer of a project already, made with another program: it reads the same from there.
        val opened = VectorDataset.open(file.path, update = false, wal = false).use { ds -> VectorLayerStore(ds, ds.layers.single()).let { store -> store.features().map { it.geometry } to store.features().map { store.feature(it.fid)!!.geometry } } }
        assertEquals(shapes.map { it.second }, opened.first.map { it?.get("type")?.jsonPrimitive?.content })
        assertEquals(opened.first, opened.second)
    }

    /** Metres in a file that says it is in degrees, as when its coordinate system was set wrong: it comes in, says so, and gives the map no place that would end the app. */
    @Test
    fun featuresOffTheEarthComeInAndAreCounted() {
        for (srs in listOf("EPSG:4490", "EPSG:4326")) {
            val name = "填错的${srs.takeLast(4)}"
            val file = File(outside, "$name.gpkg")
            // On the earth: the first, and the last at a pole and east of 180. With no place: the fourth. An area off it by one corner is off it.
            val shapes = listOf(
                """{"type": "Point", "coordinates": [114.3, 30.6]}""",
                """{"type": "Point", "coordinates": [500123.4, 3380456.7]}""",
                """{"type": "Polygon", "coordinates": [[[114, 30], [115, 30], [115, 90.5], [114, 30]]]}""",
                "null",
                """{"type": "LineString", "coordinates": [[190, 90], [191, 80]]}""",
            )
            VectorDataset.create(file.path).use { ds ->
                ds.createLayer(name, "GEOMETRY", srs, "[]")
                for (g in shapes) ds.add(name, """{"geometry": $g, "properties": {}}""")
            }
            val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""")
            assertEquals(2, number(done, ImportActions.OFF_MAP), srs)
            fun geometries(more: String) = (run(Workspace.FEATURES, """{"layer": "$name"$more}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject.getValue("geometry") is JsonObject }
            assertEquals(listOf(true, false, false, false, true), geometries(""", "srs": "EPSG:4490", "filtered": true"""), "$srs: what the map is given")
            assertEquals(listOf(true, true, true, false, true), geometries(""), "$srs: what the layer holds is as it was in the file")
        }
        assertEquals(0, number(run(ImportActions.IMPORT, """{"path": ${json(File(outside, "好的.geojson").apply { writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114, 30]}, "properties": {}}]}""") })}}"""), ImportActions.OFF_MAP))
    }

    /** A file on Beijing 1954 or Xian 1980 says so when it comes in: PROJ only guesses where it goes. One with its own seven parameters, or on another datum, does not. */
    @Test
    fun layersOnADatumThatComesOnlyByEstimateAreCounted() {
        val seven = SevenParameters(-15.3, 120.7, 48.9, 1.5, -2.25, 3.75, -6.5).wkt(SevenParameters.Datum.XIAN_1980, 114.0)
        val expected = listOf("EPSG:2383" to 1, "EPSG:4214" to 1, seven to 0, "EPSG:2326" to 0, "EPSG:4490" to 0)
        for ((k, case) in expected.withIndex()) {
            val (srs, rough) = case
            val file = File(outside, "旧图$k.gpkg")
            VectorDataset.create(file.path).use { ds ->
                ds.createLayer("旧图$k", "POINT", srs, "[]")
                ds.add("旧图$k", """{"geometry": {"type": "Point", "coordinates": ${if (srs in listOf("EPSG:4214", "EPSG:4490")) "[114, 30]" else "[500000, 3320000]"}}, "properties": {}}""")
            }
            assertEquals(rough, number(run(ImportActions.IMPORT, """{"path": ${json(file)}}"""), ImportActions.ROUGH), srs)
        }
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

    private fun picture(color: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    private fun kmz(name: String, vararg entries: Pair<String, Any>): File = File(outside, name).also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, content) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content as? ByteArray ?: content.toString().toByteArray())
                zip.closeEntry()
            }
        }
    }

    @Test
    fun aKmlsFieldsKeepTheirChineseNamesAndEachItsOwnValue() {
        fun data(name: String, value: String, quote: Char = '"') = "<Data name=$quote$name$quote><value>$value</value></Data>"
        val text = kml(
            // Two names of two characters; one with a space and an entity; what only looks like a field, in a comment and in a description.
            "<!-- <Data name=\"注释\"/> -> --><Folder><name>露头</name>" +
                point("A", "114.1,30.1", """<description><![CDATA[a > b ]] <Data name="正文">]]></description><ExtendedData>""" + data("岩性", "花岗岩") + data("产状", "30") + data("样品 A&amp;B", "S1", '\'') + data("lith", "granite") + "</ExtendedData>") +
                point("B", "114.2,30.2", "<ExtendedData>" + data("产状", "45") + "<Data\n  id=\"x\" name = \"&#x5C97;位\"><value>东</value></Data></ExtendedData>") + "</Folder>",
        )
        val plain = File(outside, "属性.kml").apply { writeText(text) }
        // The other in a KMZ, as 奥维 gives them.
        for (file in listOf(plain, kmz("奥维.kmz", "doc.kml" to text))) {
            layers(run(ImportActions.IMPORT, """{"path": ${json(file)}}"""))
            val features = (run(Workspace.FEATURES, """{"layer": "${file.nameWithoutExtension}"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray
                .map { f -> f.jsonObject.getValue("properties").jsonObject.mapValues { (it.value as? JsonPrimitive)?.contentOrNull } }
            fun of(i: Int, vararg names: String) = names.map { assertTrue(it in features[i], "$it in ${features[i].keys}"); features[i][it] }
            assertEquals(listOf("花岗岩", "30", "S1", "granite", null), of(0, "岩性", "产状", "样品 A&B", "lith", "岗位"))
            assertEquals(listOf(null, "45", null, null, "东"), of(1, "岩性", "产状", "样品 A&B", "lith", "岗位"))
            fun ofAny(i: Int, name: String) = features[i].entries.single { it.key.equals(name, ignoreCase = true) }.value
            assertEquals(listOf("A", "B"), listOf(ofAny(0, "name"), ofAny(1, "name")))
            assertEquals("a > b ]] <Data name=\"正文\">", ofAny(0, "description"))
            assertEquals(emptyList<String>(), features[0].keys.filter { "gc" in it || "___" in it || it == "正文" || it == "注释" })
        }
        assertEquals(text, plain.readText(), "the file itself is left as it is")
    }

    /** A balloon's table comes in as lines to read, and the photos of points of one name still find their own. */
    @Test
    fun aKmlsPageOfADescriptionComesInAsText() {
        fun shown(picture: String, rock: String) = """<description><![CDATA[<html><body><table><tr><td>岩性</td><td>$rock &amp; 页岩</td></tr></table><img src="$picture"/></body></html>]]></description>"""
        val text = kml(point("露头", "114.1,30.1", shown("a.jpg", "灰岩")) + point("露头", "114.1,30.1", shown("b.jpg", "砂岩")) + point("图", "114.2,30.1", """<description>&lt;img src="c.jpg"/&gt;</description>""") + point("字", "114.3,30.1", "<description>品位 &lt;0.5\n第二行</description>"))
        val file = kmz("网页.kmz", "doc.kml" to text, "a.jpg" to picture(android.graphics.Color.RED), "b.jpg" to picture(android.graphics.Color.BLUE), "c.jpg" to picture(android.graphics.Color.GREEN))
        val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""")
        assertEquals(3 to 0, number(done, "photos") to number(done, "photos_left_out"))
        val features = (run(Workspace.FEATURES, """{"layer": "网页"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray
        val described = features.map { f -> f.jsonObject.getValue("properties").jsonObject.entries.single { it.key.equals("description", ignoreCase = true) }.value.jsonPrimitive.contentOrNull }
        assertEquals(listOf("岩性：灰岩 & 页岩", "岩性：砂岩 & 页岩", null, "品位 <0.5\n第二行"), described)
    }

    /** A column of a KML that is numbers all through is a field of numbers; a number that is a name stays as it is written. */
    @Test
    fun aKmlsColumnsOfNumbersComeInAsNumbers() {
        fun mark(name: String, vararg values: Pair<String, String>) =
            point(name, "114.1,30.1", values.joinToString("", "<ExtendedData>", "</ExtendedData>") { (k, v) -> "<Data name=\"$k\"><value>$v</value></Data>" })
        val file = File(outside, "数字.kml").apply {
            writeText(
                kml(
                    "<Folder><name>产状</name>" +
                        mark("A", "倾角" to "30", "海拔" to "1234.5", "编号" to "007", "电话" to "13800138000", "品位" to "0.31", "采样时间戳" to "3000000000") +
                        mark("B", "倾角" to " -5 ", "海拔" to "12", "编号" to "12", "电话" to "13900139000", "品位" to "<![CDATA[<0.05]]>") + mark("C", "倾角" to "") + "</Folder>" +
                        // The same column in another layer is that layer's own.
                        "<Folder><name>样品</name>" + mark("S", "倾角" to "陡", "编号" to "5") + "</Folder>",
                ),
            )
        }
        layers(run(ImportActions.IMPORT, """{"path": ${json(file)}}"""))
        fun types(layer: String) = (run(Workspace.LAYER_INFO, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("fields").jsonArray
            .associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject.getValue("type").jsonPrimitive.content }
        val typed = types("产状")
        assertEquals(listOf("integer", "real", "string", "string", "string", "integer64"), listOf("倾角", "海拔", "编号", "电话", "品位", "采样时间戳").map { typed[it] })
        assertEquals(listOf("string", "integer"), listOf("倾角", "编号").map { types("样品")[it] })
        val rows = (run(Workspace.FEATURES, """{"layer": "产状"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        assertEquals(listOf(30.0, -5.0, null), rows.map { r -> (r["倾角"] as? JsonPrimitive)?.contentOrNull?.toDouble() }, "one with none has none")
        assertEquals(listOf("007" to "0.31", "12" to "<0.05"), rows.take(2).map { it.getValue("编号").jsonPrimitive.content to it.getValue("品位").jsonPrimitive.content })
        // What it is for: compared as numbers, where 1234.5 as text is less than 200.
        run(Workspace.LAYER_FILTER, """{"layer": "产状", "filter": "\"海拔\" > 200"}""")
        assertEquals("1", (run(Workspace.LAYER_INFO, """{"layer": "产状"}""") as Outcome.Done).output.jsonObject.getValue("filtered").jsonPrimitive.content)
    }

    @Test
    fun aFileWhoseNameStartsWithASymbolComesIn() {
        val text = """{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"名": "甲"}}]}"""
        val before = layers(run(Workspace.CURRENT)).keys
        for (name in listOf("(1)地质", "#1孔", "【旧】地质", "-3")) run(ImportActions.IMPORT, """{"path": ${json(File(outside, "$name.geojson").apply { writeText(text) })}}""")
        // GDAL makes no layer whose name starts with one of ASCII's: it takes a "_" before it. A full-width one is a character like any other.
        assertEquals(before + setOf("_(1)地质", "_#1孔", "【旧】地质", "_-3"), layers(run(Workspace.CURRENT)).keys)
    }

    @Test
    fun aKmlOrGpxThatSaysItIsInGbkComesIn() {
        val gbk = Charset.forName("GBK")
        // 镕 is in GBK and not in GB2312, though the files say that.
        val kml = """<?xml version="1.0" encoding="gb2312"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>""" +
            point("朱镕", "114.1,30.1", """<ExtendedData><Data name="岩性"><value>花岗岩</value></Data></ExtendedData>""") + "</Document></kml>"
        val gpx = """<?xml version='1.0' encoding='GB2312' standalone='yes'?><gpx version="1.1" creator="t" xmlns="http://www.topografix.com/GPX/1/1"><wpt lat="30.1" lon="114.1"><name>朱镕</name></wpt></gpx>"""
        val files = listOf(File(outside, "老.kml").apply { writeBytes(kml.toByteArray(gbk)) }, kmz("老压缩.kmz", "doc.kml" to kml.toByteArray(gbk)), File(outside, "航点.gpx").apply { writeBytes(gpx.toByteArray(gbk)) })
        for (file in files) {
            val read = runBlocking { Probe.inspect(context, file.path) }.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            val before = layers(run(Workspace.CURRENT)).keys
            layers(run(ImportActions.IMPORT, """{"path": ${json(file)}, "layers": [${JsonPrimitive(read.first())}]}"""))
            val made = (layers(run(Workspace.CURRENT)).keys - before).single()
            assertEquals(listOf("朱镕"), names(made), file.name)
            if (file.extension != "gpx") {
                val values = (run(Workspace.FEATURES, """{"layer": "$made"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.single().jsonObject.getValue("properties").jsonObject
                assertEquals("花岗岩", values["岩性"]?.jsonPrimitive?.content, file.name)
            }
        }
        assertEquals(kml, files[0].readText(gbk), "the file itself is left as it is")
    }

    @Test
    fun aKmzInGbkKeepsItsPhotos() {
        // Two points at one place: only the name says whose photo it is, and it has a character GB2312 has not.
        fun shown(name: String, file: String) = point(name, "114.1,30.1", "<description><![CDATA[<img src=\"$file\">]]></description>")
        val kml = """<?xml version="1.0" encoding="GB2312"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>""" + shown("朱镕", "a.jpg") + shown("喆", "图/乙.jpg") + "</Document></kml>"
        val file = kmz("老照片.kmz", "doc.kml" to kml.toByteArray(Charset.forName("GBK")), "a.jpg" to picture(android.graphics.Color.RED), "图/乙.jpg" to picture(android.graphics.Color.BLUE))
        val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""")
        assertEquals(2 to 0, number(done, "photos") to number(done, "photos_left_out"))
        assertEquals(listOf("朱镕", "喆"), names("老照片"))
    }

    @Test
    fun whatIsExportedAsKmlComesBackWithItsValues() {
        val source = File(outside, "往返.geojson").apply {
            writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"岩性": "花岗岩", "产状": 30, "编号": "007"}}]}""")
        }
        layers(run(ImportActions.IMPORT, """{"path": ${json(source)}}"""))
        for (format in listOf("kml", "kmz")) {
            val file = File((run(Workspace.EXPORT, """{"format": "$format", "layer": "往返"}""") as Outcome.Done).output.jsonObject.getValue("path").jsonPrimitive.content)
            val back = File(outside, "回来$format.$format").also { file.copyTo(it) }
            layers(run(ImportActions.IMPORT, """{"path": ${json(back)}}"""))
            val values = (run(Workspace.FEATURES, """{"layer": "回来$format"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray.single().jsonObject.getValue("properties").jsonObject
            assertEquals(listOf("花岗岩", "30", "007"), listOf("岩性", "产状", "编号").map { values[it]?.jsonPrimitive?.content }, format)
        }
    }

    @Test
    fun aKmzPackedWithBackslashesStillHasItsPictures() {
        // With a value of its own beside the picture: read through a copy, it still finds which feature is whose.
        val shown = """<description><![CDATA[<img src="files/甲.jpg">]]></description><ExtendedData><Data name="岩性"><value>砂岩</value></Data></ExtendedData>"""
        // Both in the top folder and in one of their own, as some Windows software packs them.
        for ((name, folder) in listOf("平" to "", "深" to "成果\\")) {
            val file = kmz("$name.kmz", "${folder}doc.kml" to kml(point("A", "114.1,30.1", shown)), "${folder}files\\甲.jpg" to picture(android.graphics.Color.RED))
            val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""")
            assertEquals(1 to 0, number(done, "photos") to number(done, "photos_left_out"), name)
        }
    }

    private fun kml(inside: String) = """<?xml version="1.0" encoding="UTF-8"?><kml xmlns="http://www.opengis.net/kml/2.2"><Document>$inside</Document></kml>"""

    private fun link(href: String) = "<NetworkLink><name>链接</name><Link><href>$href</href></Link></NetworkLink>"

    private fun point(name: String, at: String, more: String = "") = "<Placemark><name>$name</name>$more<Point><coordinates>$at</coordinates></Point></Placemark>"

    private fun names(layer: String) = (run(Workspace.FEATURES, """{"layer": "$layer"}""") as Outcome.Done).output.jsonObject.getValue("features").jsonArray
        .map { it.jsonObject.getValue("properties").jsonObject.entries.first { (k, _) -> k.equals("name", ignoreCase = true) }.value.jsonPrimitive.content }

    private fun number(o: Outcome, key: String) = (o as Outcome.Done).output.jsonObject.getValue(key).jsonPrimitive.content.toInt()

    @Test
    fun aKmzWhoseKmlOnlyLinksToOthersIsReadThroughThem() {
        val red = picture(android.graphics.Color.RED)
        val file = kmz(
            "项目.kmz",
            // Six links: two to the web (one twice), one up out of the folder, one to nothing, one to a KML that is broken off.
            "doc.kml" to kml(
                link("子/一队.kml") + link("子/二%20队.kml?v=1#x") + "<NetworkLink><Url><href> 子/三队.KML </href></Url></NetworkLink>" +
                    link("https://example.com/a.kml") + link("https://example.com/a.kml") + link("http://example.com/b.kml") +
                    link("../外面.kml") + link("没有.kml") + link("子/坏.kml") +
                    // An icon's href is no link to follow.
                    """<NetworkLink><Style><IconStyle><Icon><href>图标.kml</href></Icon></IconStyle></Style><Link><href>子/一队.kml</href></Link></NetworkLink>""",
            ),
            // Its picture is next to it, not next to doc.kml; it links back, to itself, and on to a deeper one.
            "子/一队.kml" to kml(
                "<Folder><name>露头</name>" + point("A1", "114.1,30.1", """<description><![CDATA[<img src="图/a.jpg">]]></description>""") + point("A2", "114.2,30.2") + "</Folder>" +
                    "<Folder><name>路线</name><Placemark><name>L1</name><LineString><coordinates>114.1,30.1 114.2,30.2 114.15,30.3</coordinates></LineString></Placemark></Folder>" +
                    link("../doc.kml") + link("一队.kml") + link("深/样品.kml"),
            ),
            "子/图/a.jpg" to red,
            "图/a.jpg" to picture(android.graphics.Color.BLUE),
            "子/深/样品.kml" to kml("<name>样品</name>" + point("S1", "114.5,30.5") + point("S2", "0,0")),
            // The same folder name as in the first, and a folder without a name.
            "子/二 队.kml" to kml("<Folder><name>露头</name>" + point("B1", "114.3,30.3") + "</Folder><Folder>" + point("B2", "114.4,30.4") + "</Folder>"),
            "子/三队.kml" to kml(""),
            "子/坏.kml" to "<kml><Document><Placemark><name>坏",
            "图标.kml" to kml(point("不该进来", "1,1")),
            "没人指的.kml" to kml(point("也不该进来", "2,2")),
        )
        val probed = Probe.summarize(file.path).getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(listOf("露头", "路线", "露头 2", "二 队", "样品"), probed, "the nearer KMLs first, no two alike, an unnamed folder after its file")
        val done = run(ImportActions.IMPORT, """{"path": ${json(file)}}""")
        assertEquals(probed.toSet(), layers(done).keys)
        assertEquals(listOf("A1", "A2"), names("露头"))
        assertEquals(listOf("L1"), names("路线"))
        assertEquals(listOf("B1"), names("露头 2"))
        assertEquals(listOf("B2"), names("二 队"))
        assertEquals(listOf("S1", "S2"), names("样品"))
        assertEquals(1, number(done, "photos"))
        assertEquals(0, number(done, "photos_left_out"))
        assertEquals(2, number(done, "links_on_web"))
        // ../外面.kml, 没有.kml and 坏.kml; not 一队.kml's way back to doc.kml, which is read already.
        assertEquals(3, number(done, "links_left_out"))
        val folder = File(root, "${org.geocrew.core.project.ProjectFormat.PROJECTS}/导入/${org.geocrew.core.project.ProjectFormat.ATTACHMENTS}")
        kotlin.test.assertTrue(folder.walk().any { it.isFile && it.readBytes().contentEquals(red) }, "the picture next to the linked KML")
        assertEquals("项目.kmz: 露头 2", source("露头 2"))
        // Picked from the list by the names it shows.
        val one = run(ImportActions.IMPORT, """{"path": ${json(file)}, "layers": ["露头 2"]}""")
        assertEquals(listOf("B1"), names("露头 2 2"), "the second file's, not the first's 露头")
        assertEquals(0, number(one, "photos"))
        kotlin.test.assertTrue(File(System.getProperty("java.io.tmpdir")!!).listFiles().orEmpty().none { it.name.startsWith("geocrew-kmz") }, "the unpacked KMLs are cleared away")
    }

    @Test
    fun aKmzOfOneLinkedLayerIsNamedAfterItsFileAndOneOfOnlyLinksElsewhereSaysSo() {
        // doc.kml's own points come too, and a circle of links ends.
        val one = kmz("野外.kmz", "doc.kml" to kml(link("a.kml")), "a.kml" to kml("<Folder><name>点</name>" + point("P", "114.1,30.1") + "</Folder>" + link("b.kml")), "b.kml" to kml(link("a.kml") + link("doc.kml")))
        val done = run(ImportActions.IMPORT, """{"path": ${json(one)}}""")
        assertEquals(setOf("野外"), layers(done).keys)
        assertEquals(0, number(done, "links_left_out"))
        val both = kmz("都有.kmz", "doc.kml" to kml("<name>总表</name>" + point("自己的", "114.1,30.1") + link("a.kml")), "a.kml" to kml("<name>分表</name>" + point("P", "114.2,30.2")))
        assertEquals(setOf("野外", "总表", "分表"), layers(run(ImportActions.IMPORT, """{"path": ${json(both)}}""")).keys)
        val web = kmz("只有网址.kmz", "doc.kml" to kml(link("https://example.com/a.kml")))
        assertEquals(ImportActions.ONLY_LINKS, failure(run(ImportActions.IMPORT, """{"path": ${json(web)}}""")))
        val empty = kmz("什么都没有.kmz", "doc.kml" to kml(""))
        assertEquals(ImportActions.NOT_VECTOR, failure(run(ImportActions.IMPORT, """{"path": ${json(empty)}}""")), "no links either")
        assertEquals(setOf("野外", "总表", "分表"), layers(run(Workspace.CURRENT)).keys)
    }

    @Test
    fun aKmzWithNoKmlIsRefused() {
        val file = File(outside, "空.kmz")
        ZipOutputStream(file.outputStream()).use { it.putNextEntry(ZipEntry("a.txt")); it.closeEntry() }
        assertEquals(ImportActions.NOT_VECTOR, failure(run(ImportActions.IMPORT, """{"path": ${json(file)}}""")))
    }
}
