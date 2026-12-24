package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A user's own GeoPackage or Shapefile changed in its place (ADR 0005).
@RunWith(AndroidJUnit4::class)
class OriginalsTest : AnalysisBench("originals") {
    @Before
    fun register() {
        OriginalActions(workspace, outside, File(outside, "scratch")).actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "就地", "language": "zh"}"""))
    }

    @After
    fun calm() {
        Originals.beforeStep = {}
    }

    private fun ok(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())
    private fun why(o: Outcome) = assertIs<Outcome.Failed>(o, o.toString()).code
    private fun quoted(file: File) = JsonPrimitive(file.path).toString()

    // Five lines in GBK, as a Chinese Shapefile that says nothing of it, or in what [encoding] says; the first has a hole in the name.
    private fun shapefile(name: String = "断层", encoding: String = "GBK"): File {
        val from = File(outside, "$name.geojson")
        from.writeText(
            """{"type": "FeatureCollection", "features": [""" + (0..4).joinToString {
                """{"type": "Feature", "properties": {"名称": ${if (it == 0) "null" else "\"断层$it\""}, "长度": ${it * 100}.5, "备注": "第${it}条"}, "geometry": {"type": "LineString", "coordinates": [[114.$it, 30], [114.$it, 30.1]]}}"""
            } + "]}",
        )
        val shp = File(outside, "$name.shp")
        GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "ESRI Shapefile", "--lco", "ENCODING=$encoding", from.path, shp.path))
        from.delete()
        if (encoding == "GBK") {
            File(outside, "$name.cpg").delete()
            // Nor by the code page in the .dbf's header.
            RandomAccessFile(File(outside, "$name.dbf"), "rw").use { it.seek(29); it.write(0) }
        }
        return shp
    }

    // A GeoPackage with areas (single ones), a layer of points beside them and a table some other program keeps in it.
    private fun geopackage(): File {
        val file = File(outside, "图.gpkg")
        VectorDataset.create(file.path, "GPKG").use { ds ->
            ds.createLayer("地层", "POLYGON", "EPSG:4490", """[{"name": "代号", "type": "string"}, {"name": "厚度", "type": "real"}]""")
            ds.createLayer("井", "POINT", "EPSG:4490", """[{"name": "井号", "type": "string"}]""")
            for (n in 1..4) ds.add("地层", """{"geometry": {"type": "Polygon", "coordinates": [[[114.$n, 30], [114.${n}5, 30], [114.${n}5, 30.1], [114.$n, 30]]]}, "properties": {"代号": "K$n", "厚度": $n.25}}""")
            ds.add("井", """{"geometry": {"type": "Point", "coordinates": [114, 30]}, "properties": {"井号": "ZK1"}}""")
            ds.sql("CREATE TABLE layer_styles (id INTEGER PRIMARY KEY, qml TEXT)")
            ds.sql("INSERT INTO layer_styles (qml) VALUES ('<qgis>别人的样式</qgis>')")
        }
        return file
    }

    private fun all(file: File) = file.parentFile!!.listFiles()!!.filter { it.isFile && it.name.startsWith(file.nameWithoutExtension + ".") && "原件" !in it.name && "original" !in it.name }.associate { it.name to it.readBytes().toList() }

    // The features [file] has by now, as another program reads them, by [field]: its [value] and where it starts.
    private fun has(file: File, field: String, value: String, encoding: String? = null): Map<String?, Pair<String?, String?>> {
        val json = File(outside, "read-${System.nanoTime()}.geojson")
        GeoCrewNative.run(listOfNotNull("vector", "convert", *(if (encoding == null) emptyArray() else arrayOf("--oo", "ENCODING=$encoding")), "--output-format", "GeoJSON", *(if (file.extension == "gpkg") arrayOf("--layer", "地层") else emptyArray()), file.path, json.path).toTypedArray())
        val read = kotlinx.serialization.json.Json.parseToJsonElement(json.readText()).jsonObject.getValue("features").jsonArray.map { it.jsonObject }
        json.delete()
        fun first(e: kotlinx.serialization.json.JsonElement): String = (e as JsonArray).let { if (it.first() is JsonPrimitive) it.first().toString() else first(it.first()) }
        return read.associate { value(it, field) to (value(it, value) to (it["geometry"] as? JsonObject)?.let { g -> first(g.getValue("coordinates")) }) }
    }

    private fun write(): List<JsonObject> = ok(run(OriginalActions.WRITE, """{"language": "zh"}""")).getValue("layers").jsonArray.map { it.jsonObject }
    private fun save() = ok(run(Editing.SAVE_ALL))
    private fun edit(layer: String) {
        if (layer !in workspace.editing.layersBeingEdited) ok(run(Editing.START, """{"layer": "$layer"}"""))
    }
    private fun set(layer: String, fid: Int, values: String) = ok(run(Editing.VALUES, """{"layer": "$layer", "fid": $fid, "values": $values}"""))
    private fun waiting(layer: String): String? = workspace.current!!.let { p -> p.data { ds -> Originals.pending(ds, p.layers.single { it.name == layer }.id) } }.toString()

    @Test
    fun aShapefileInGbkIsChangedWhereItIs() {
        val shp = shapefile()
        val before = all(shp)
        ok(run(OriginalActions.OPEN, """{"path": ${quoted(shp)}}"""))
        assertEquals(before, all(shp), "read only")
        assertEquals(listOf(null, "断层1", "断层2", "断层3", "断层4"), features("断层").map { value(it, "名称") })
        assertEquals(emptyList(), write())

        // Of the five: one named otherwise, one gone, one elsewhere, and one more.
        edit("断层")
        set("断层", 2, """{"名称": "石门断裂"}""")
        ok(run(Editing.DELETE, """{"layer": "断层", "fid": 1}"""))
        ok(run(Editing.GEOMETRY, """{"layer": "断层", "fid": 4, "geometry": {"type": "LineString", "coordinates": [[115.5, 30], [115.5, 30.1]]}}"""))
        ok(run(Editing.ADD, """{"layer": "断层", "geometry": {"type": "LineString", "coordinates": [[116, 30], [116, 30.1]]}, "properties": {"名称": "新断层", "长度": 7.5}}"""))
        assertEquals(emptyList(), write(), "nothing that is not saved")
        save()
        assertEquals("4", waiting("断层"))
        val said = write().single()
        assertEquals(listOf("2", "1", "1", "0", "断层.原件.shp"), listOf("changed", "added", "deleted", "short", "kept").map { (said[it] as JsonPrimitive).content }, said.toString())
        assertEquals("0", waiting("断层"))
        val now = has(shp, "名称", "备注", "CP936")
        assertEquals(mapOf<String?, Pair<String?, String?>>("石门断裂" to ("第1条" to "114.1"), "断层2" to ("第2条" to "114.2"), "断层3" to ("第3条" to "115.5"), "断层4" to ("第4条" to "114.4"), "新断层" to (null to "116.0")), now)
        // It is still what it was: no file more, and still in GBK; what it was before is beside it, to the byte.
        assertEquals(before.keys, all(shp).keys)
        assertTrue(File(outside, "断层.dbf").readBytes().toString(Charset.forName("GBK")).contains("石门断裂"))
        for ((name, bytes) in before) assertContentEquals(bytes, File(outside, name.replace("断层.", "断层.原件.")).readBytes().toList())
        assertEquals(emptyList(), outside.list()!!.filter { it.startsWith(".") })

        // The numbers in the file moved with what was deleted: the next change reaches the right ones, and no other copy is kept.
        edit("断层")
        val new = features("断层").single { value(it, "名称") == "新断层" }.getValue("id").toString().toInt()
        set("断层", new, """{"备注": "补的"}""")
        set("断层", 5, """{"长度": 1}""")
        save()
        write()
        val then = has(shp, "名称", "备注", "CP936")
        assertEquals("补的" to "116.0", then["新断层"])
        assertEquals(now - "新断层", then - "新断层")
        assertEquals("1", has(shp, "名称", "长度", "CP936")["断层4"]?.first?.removeSuffix(".0"))
        assertEquals(listOf("断层.原件.shp"), outside.list()!!.filter { "原件" in it && it.endsWith(".shp") })
    }

    @Test
    fun aGeoPackageKeepsWhatIsNotOurs() {
        val file = geopackage()
        ok(run(OriginalActions.OPEN, """{"path": ${quoted(file)}, "layers": ["地层"]}"""))
        edit("地层")
        set("地层", 1, """{"代号": "J1"}""")
        // Changed before it is written in two saves, and one put in and taken out again.
        save()
        set("地层", 1, """{"厚度": 9.5}""")
        ok(run(Editing.DELETE, """{"layer": "地层", "fid": 3}"""))
        val new = ok(run(Editing.ADD, """{"layer": "地层", "geometry": null, "properties": {"代号": "临时"}}""")).getValue("fid")
        ok(run(Editing.DELETE, """{"layer": "地层", "fid": $new}"""))
        save()
        ok(run(Workspace.FIELD_ADD, """{"layer": "地层", "name": "备注", "type": "string"}"""))
        edit("地层")
        set("地层", 2, """{"备注": "这里才有", "代号": "K2a"}""")
        save()
        val said = write().single()
        assertEquals(listOf("2", "0", "1"), listOf("changed", "added", "deleted").map { said[it].toString() })
        assertEquals(listOf("备注"), said.getValue("without").jsonArray.map { (it as JsonPrimitive).content })
        assertEquals(mapOf<String?, Pair<String?, String?>>("J1" to ("9.5" to "114.1"), "K2a" to ("2.25" to "114.2"), "K4" to ("4.25" to "114.4")), has(file, "代号", "厚度"))
        VectorDataset.open(file.path, update = false).use { ds ->
            assertEquals("ZK1", rows(ds, "SELECT \"井号\" AS n FROM \"井\"").single()["n"])
            assertEquals("<qgis>别人的样式</qgis>", rows(ds, "SELECT qml FROM layer_styles").single()["qml"])
            assertEquals("POLYGON", rows(ds, "SELECT geometry_type_name AS t FROM gpkg_geometry_columns WHERE table_name = '地层'").single()["t"])
        }
        assertEquals(setOf("图.gpkg"), all(file).keys)
        assertTrue(File(outside, "图.原件.gpkg").isFile)
    }

    /** The power goes at each step of the write: the file is the old one or the new one, and the next write makes it the new one, once. */
    @Test
    fun whereverThePowerGoesNothingIsLostOrMadeTwice() {
        class PowerCut : RuntimeException()
        var steps = 0
        fun round(at: Int): Boolean {
            outside.listFiles()!!.forEach { it.deleteRecursively() }
            val shp = shapefile("断$at")
            val layer = "断$at"
            val old = all(shp)
            ok(run(OriginalActions.OPEN, """{"path": ${quoted(shp)}}"""))
            edit(layer)
            ok(run(Editing.DELETE, """{"layer": "$layer", "fid": 1}"""))
            set(layer, 3, """{"名称": "改过"}""")
            ok(run(Editing.ADD, """{"layer": "$layer", "geometry": null, "properties": {"名称": "加的"}}"""))
            save()
            var n = 0
            Originals.beforeStep = { if (n++ == at) throw PowerCut() }
            val cut = runCatching { run(OriginalActions.WRITE) }.getOrNull() !is Outcome.Done
            steps = maxOf(steps, n)
            Originals.beforeStep = {}
            if (File(outside, ".$layer.shp.geocrew/commit").isFile.not() && cut && all(shp) == old) assertEquals("3", waiting(layer))
            write()
            assertEquals(setOf(null, "断层1", "改过", "断层3", "断层4", "加的") - null, has(shp, "名称", "备注", "CP936").keys, "step $at")
            assertEquals("0", waiting(layer))
            assertEquals(old.keys, all(shp).keys)
            for ((name, bytes) in old) assertEquals(bytes, File(outside, name.replace("$layer.", "$layer.original.")).readBytes().toList(), "the copy kept, step $at")
            done(run(Workspace.LAYER_DELETE, """{"layer": "$layer"}"""))
            return cut
        }
        var at = 0
        while (round(at)) at++
        assertTrue(at > 6, "$at")
    }

    @Test
    fun aFileThatIsNotAsItWasIsLeftAlone() {
        val file = geopackage()
        ok(run(OriginalActions.OPEN, """{"path": ${quoted(file)}, "layers": ["地层"]}"""))
        edit("地层")
        set("地层", 1, """{"代号": "J1"}""")
        save()
        fun refused(code: String) {
            val bytes = file.takeIf(File::isFile)?.readBytes()?.toList()
            val there = outside.list()!!.toSet()
            assertEquals(code, (write().single()["failed"] as? JsonPrimitive)?.contentOrNull)
            assertEquals(bytes, file.takeIf(File::isFile)?.readBytes()?.toList())
            assertEquals("1", waiting("地层"))
            assertEquals(there, outside.list()!!.filterNot { "original" in it || "原件" in it }.toSet() + there.filter { "原件" in it })
        }
        // Another program has it open: what it has not put into the file is beside it, or it holds a lock.
        val wal = File(outside, "图.gpkg-wal").apply { writeText("x") }
        refused(Originals.IN_USE)
        wal.delete()
        RandomAccessFile(file, "rw").use { f -> f.channel.lock().use { refused(Originals.IN_USE) } }
        // No room, as the write begins to put its copies there.
        Originals.beforeStep = { throw IOException("no space left on device") }
        refused(Originals.NO_PLACE)
        Originals.beforeStep = {}
        // It was moved away; and put back.
        val away = File(outside, "away")
        file.renameTo(away)
        refused(Originals.GONE)
        away.renameTo(file)
        // Somebody else changed it.
        VectorDataset.open(file.path, update = true).use { it.sql("UPDATE \"井\" SET \"井号\" = 'ZK9'") }
        refused(Originals.CHANGED)
        // Left alone from now on, the layer is one like any other.
        ok(run(OriginalActions.LEAVE, """{"layer": "地层"}"""))
        assertEquals(emptyList(), write())
        assertEquals(OriginalActions.NOT_TIED, why(run(OriginalActions.WRITE, """{"layer": "地层"}""")))
        assertEquals("J1", value(features("地层").first(), "代号"))
    }

    @Test
    fun whatCannotBeChangedInPlaceIsRefusedAtOnce() {
        val shp = shapefile()
        fun open(file: File) = run(OriginalActions.OPEN, """{"path": ${quoted(file)}}""")
        for (ext in listOf("shx", "dbf")) {
            val part = File(outside, "断层.$ext")
            val away = File(outside, "away")
            part.renameTo(away)
            assertEquals(Originals.INCOMPLETE, why(open(shp)))
            away.renameTo(part)
        }
        val lock = File(outside, "断层.shp.PC.1.2.sr.lock").apply { writeText("") }
        assertEquals(Originals.IN_USE, why(open(shp)))
        lock.delete()
        val prj = File(outside, "断层.prj")
        val said = prj.readBytes()
        prj.delete()
        assertEquals(ImportActions.NO_CRS, why(open(shp)))
        prj.writeBytes(said)
        assertEquals(OriginalActions.FORMAT, why(open(File(outside, "a.kml").apply { writeText("<kml/>") })))
        assertEquals(OriginalActions.PROJECT, why(open(workspace.current!!.file.let { from -> File(outside, "工程.gpkg").also { workspace.current!!.checkpoint(); from.copyTo(it) } })))
        assertEquals(emptyList(), workspace.current!!.layers)
        ok(open(shp))
        assertEquals(OriginalActions.TWICE, why(open(shp)))
        assertEquals(listOf("断层"), workspace.current!!.layers.map { it.name })
        assertEquals(emptyList(), File(outside, "scratch").list().orEmpty().toList())
    }

    /** A Shapefile with nothing but Latin letters in it that does not say its encoding: with Chinese put in it is in UTF-8, and says so. A text too long is cut, and counted. */
    @Test
    fun chinesePutInAPlainShapefileCanBeReadAgain() {
        val from = File(outside, "a.geojson").apply { writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "properties": {"name": "F1"}, "geometry": {"type": "Point", "coordinates": [114, 30]}}]}""") }
        val shp = File(outside, "plain.shp")
        GeoCrewNative.run(arrayOf("vector", "convert", "--output-format", "ESRI Shapefile", from.path, shp.path))
        File(outside, "plain.cpg").delete()
        RandomAccessFile(File(outside, "plain.dbf"), "rw").use { it.seek(29); it.write(0) }
        ok(run(OriginalActions.OPEN, """{"path": ${quoted(shp)}}"""))
        edit("plain")
        set("plain", 1, """{"name": "石门断裂"}""")
        ok(run(Editing.ADD, """{"layer": "plain", "geometry": null, "properties": {"name": "${"长".repeat(200)}"}}"""))
        save()
        assertEquals("1", write().single()["short"].toString())
        assertEquals("UTF-8", File(outside, "plain.cpg").readText().trim())
        assertTrue("石门断裂" in has(shp, "name", "name").keys)
    }

    /** Where a user's files are does not leave with an export of the project. */
    @Test
    fun anExportDoesNotSayWhereTheFileIs() {
        val shp = shapefile("某某公司保密断层")
        ok(run(OriginalActions.OPEN, """{"path": ${quoted(shp)}}"""))
        edit("某某公司保密断层")
        set("某某公司保密断层", 2, """{"名称": "石门断裂"}""")
        save()
        assertTrue(workspace.current!!.file.let { workspace.current!!.checkpoint(); it.readBytes() }.toString(Charsets.UTF_8).contains(outside.path))
        val out = File((ok(run(Workspace.EXPORT, """{"format": "gpkg"}""")).getValue("path") as JsonPrimitive).content)
        assertFalse(out.readBytes().toString(Charsets.UTF_8).contains(outside.path))
        assertNull(workspace.current!!.data(Originals::of).single().kept)
    }

    /** The power goes when the file is in its place and the project does not know yet, and the card with the file is out when it is asked next: it is known once the card is back. */
    @Test
    fun aCardTakenOutMeanwhileIsWaitedFor() {
        val file = geopackage()
        ok(run(OriginalActions.OPEN, """{"path": ${quoted(file)}, "layers": ["地层"]}"""))
        edit("地层")
        set("地层", 1, """{"代号": "J1"}""")
        ok(run(Editing.ADD, """{"layer": "地层", "geometry": null, "properties": {"代号": "加的"}}"""))
        save()
        Originals.beforeStep = { if (it == "unlisted") throw IllegalStateException("the power went") }
        assertFalse(runCatching { run(OriginalActions.WRITE) }.getOrNull() is Outcome.Done)
        Originals.beforeStep = {}
        val away = File(outside, "away")
        file.renameTo(away)
        assertEquals(Originals.GONE, (write().single()["failed"] as? JsonPrimitive)?.contentOrNull)
        assertEquals("2", waiting("地层"))
        away.renameTo(file)
        assertEquals(emptyList(), write(), "it is all there already")
        assertEquals("0", waiting("地层"))
        assertEquals(setOf<String?>("J1", "K2", "K3", "K4", "加的"), has(file, "代号", "厚度").keys)
    }
}
