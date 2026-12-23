package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// A GeoPackage exported with the features' files in it (ADR 0004).
@RunWith(AndroidJUnit4::class)
class GpkgPhotosTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-packed")
    private val folder = File(root, "工程/照片/附件")
    private lateinit var registry: ActionRegistry

    // One that takes three pieces, with every byte there is; a short one of zeros and quotes; one of another feature.
    private val long = ByteArray(5_000_001).also { Random(7).nextBytes(it) }
    private val short = byteArrayOf(0, 0, 39, -1, 0, 34, 0)
    private val other = "another feature's own words".toByteArray()

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        val workspace = Workspace(Projects(root, File(context.noBackupFilesDir, "journals-packed").apply { deleteRecursively() }))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            AttachmentActions(workspace, root).actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
        }
        run(Workspace.CREATE, """{"name": "照片", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "野外点", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}""")
        point("野外点", "D000")
        point("野外点", "D001", "记录.pdf" to long, "说明.txt" to short)
        point("泉点", "Q001", "泉.txt" to other)
    }

    private fun run(action: String, params: String = "{}"): JsonObject {
        val done = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        assertTrue(done is Outcome.Done, "$action: $done")
        return done.output as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun point(layer: String, name: String, vararg files: Pair<String, ByteArray>) {
        val imported = files.map { (file, bytes) -> run(AttachmentActions.IMPORT, """{"path": "${File(context.cacheDir, file).apply { writeBytes(bytes) }.path}"}""") }
        run(Editing.START, """{"layer": "$layer"}""")
        run(Editing.ADD, """{"layer": "$layer", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$name"}, "attachments": $imported}""")
        run(Editing.SAVE_ALL)
        run(Editing.STOP, """{"layer": "$layer"}""")
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    // What each feature of [layer] has in the exported [file], by point name and file name: the type and the bytes' hash.
    private fun packed(file: File, layer: String): Map<String, String> = VectorDataset.open(file.path).use { ds ->
        val map = rows(ds, "SELECT mapping_table_name AS map, relation_name AS kind FROM gpkgext_relations WHERE base_table_name = '$layer'").single()
        assertEquals("media", map["kind"])
        rows(
            ds,
            "SELECT p.\"点名\" AS point, a.name AS name, a.content_type AS type, typeof(a.data) AS kind, hex(a.data) AS bytes " +
                "FROM \"${map["map"]}\" m JOIN \"$layer\" p ON p.fid = m.base_id JOIN geocrew_attachments a ON a.id = m.related_id",
        ).associate { r ->
            assertEquals("blob", r["kind"])
            val bytes = r["bytes"].orEmpty().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            "${r["point"]}/${r["name"]}" to "${r["type"]} ${if (bytes.isEmpty()) "nothing" else sha(bytes)}"
        }
    }

    private fun rows(ds: VectorDataset, sql: String): List<Map<String, String?>> = Json.parseToJsonElement(ds.sql(sql)).jsonArray.map { r ->
        r.jsonObject.getValue("properties").jsonObject.mapValues { (_, v) -> if (v is JsonNull) null else v.jsonPrimitive.content }
    }

    private fun out(o: JsonObject) = File(o.getValue("path").jsonPrimitive.content)

    private fun left(o: JsonObject) = listOf("files_missing", "files_too_big").map { o.getValue(it).jsonPrimitive.content }

    @Test
    fun aProjectGoesOutWithItsFilesInIt() {
        val done = run(Workspace.EXPORT, """{"format": "gpkg-photos"}""")
        assertEquals(listOf("0", "0"), left(done))
        assertEquals(mapOf("D001/记录.pdf" to "application/pdf ${sha(long)}", "D001/说明.txt" to "text/plain ${sha(short)}"), packed(out(done), "野外点"))
        assertEquals(mapOf("Q001/泉.txt" to "text/plain ${sha(other)}"), packed(out(done), "泉点"))
        // GDAL still reads the relationships, as QGIS does; the project itself has no bytes in it.
        val info = GeoCrewNative.run(arrayOf("vector", "info", "--format", "json", out(done).path))
        assertTrue("media" in Json.parseToJsonElement(info).jsonObject["relationships"].toString(), info)
        VectorDataset.open(File(root, "工程/照片/照片.gpkg").path).use { ds ->
            assertFalse(rows(ds, "SELECT name FROM pragma_table_info('geocrew_attachments')").any { it["name"] == "data" })
        }
        // A plain one is as it was: without them.
        val plain = run(Workspace.EXPORT, """{"format": "gpkg"}""")
        assertTrue("files_missing" !in plain && out(plain).length() < long.size)
        assertEquals(listOf<String>(), out(plain).parentFile!!.list()!!.filter { it.endsWith(".part") || it.startsWith(".") })
    }

    @Test
    fun aLayerAloneHasOnlyItsOwn() {
        val file = out(run(Workspace.EXPORT, """{"format": "gpkg-photos", "layer": "野外点"}"""))
        assertEquals(2, packed(file, "野外点").size)
        VectorDataset.open(file.path).use { ds ->
            assertEquals(2, rows(ds, "SELECT name FROM geocrew_attachments").size)
            assertEquals(2, rows(ds, "SELECT \"点名\" AS point FROM \"野外点\"").size)
        }
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains(String(other)))
        // Filtered, a feature left out leaves nothing of its files either.
        run(Workspace.LAYER_FILTER, """{"layer": "野外点", "filter": "\"点名\" = 'D000'"}""")
        val cut = out(run(Workspace.EXPORT, """{"format": "gpkg-photos"}"""))
        assertFalse("记录.pdf" in String(cut.readBytes(), Charsets.UTF_8))
        assertTrue(cut.length() < long.size)
        assertEquals(1, packed(cut, "泉点").size)
    }

    // What each feature of [layer] of the open project has, by point name and file name: the type and the hash of the file kept.
    private fun held(layer: String): Map<String, String> {
        val features = run(Workspace.FEATURES, """{"layer": "$layer"}""").getValue("features").jsonArray.map { it.jsonObject }
        return features.flatMap { f ->
            val fid = f["id"] ?: f.getValue("fid")
            run(AttachmentActions.LIST, """{"layer": "$layer", "fid": $fid}""").getValue("attachments").jsonArray.map { it.jsonObject }.map { a ->
                fun text(key: String) = a.getValue(key).jsonPrimitive.content
                assertEquals(text("file"), sha(File(text("path")).readBytes()))
                "${f.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content}/${text("name")}" to "${text("type")} ${text("file")}"
            }
        }.toMap()
    }

    @Test
    fun broughtIntoAnotherProjectTheFilesComeAlong() {
        // The features' own numbers are not those they get: the first point is deleted before.
        run(Editing.START, """{"layer": "野外点"}""")
        run(Editing.DELETE, """{"layer": "野外点", "fids": [1]}""")
        run(Editing.SAVE_ALL)
        run(Editing.STOP, """{"layer": "野外点"}""")
        val whole = out(run(Workspace.EXPORT, """{"format": "gpkg-photos"}"""))
        val alone = out(run(Workspace.EXPORT, """{"format": "gpkg-photos", "layer": "野外点"}"""))
        run(Workspace.CLOSE)
        run(Workspace.CREATE, """{"name": "另一个", "language": "zh"}""")
        val points = mapOf("D001/记录.pdf" to "application/pdf ${sha(long)}", "D001/说明.txt" to "text/plain ${sha(short)}")

        val done = run(ImportActions.IMPORT, """{"path": "${whole.path}"}""")
        assertEquals(listOf("3", "0"), listOf("attached", "attached_left_out").map { done.getValue(it).jsonPrimitive.content })
        assertEquals(setOf("野外点", "泉点"), done.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }.toSet())
        assertEquals(points, held("野外点"))
        assertEquals(mapOf("Q001/泉.txt" to "text/plain ${sha(other)}"), held("泉点"))

        // A layer alone: its attachments' table is no layer. Brought in twice, each has its own, and the files are kept once.
        val again = run(ImportActions.IMPORT, """{"path": "${alone.path}"}""")
        assertEquals("2", again.getValue("attached").jsonPrimitive.content)
        val layers = again.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(3, layers.size, layers.toString())
        assertEquals(points, held(layers.single { it !in listOf("野外点", "泉点") }))
        assertEquals(3, File(root, "工程/另一个/附件").listFiles()!!.size)
    }

    @Test
    fun anotherProgramsMediaComeInAndWhatIsBrokenIsLeftOut() {
        val file = File(root, "别处的.gpkg")
        VectorDataset.create(file.path, "GPKG").use { ds ->
            ds.createLayer("Sites", "POINT", "EPSG:4326", """[{"name": "点名", "type": "string"}]""")
            for (n in 1..3) ds.add("Sites", """{"geometry": {"type": "Point", "coordinates": [114.$n, 30.6]}, "properties": {"点名": "S$n"}}""")
            // As the extension has it, with nothing of GeoCrew's: no name, a relationship written in another case, one file of two features.
            ds.sql("CREATE TABLE pictures (id INTEGER PRIMARY KEY AUTOINCREMENT, data BLOB NOT NULL, content_type TEXT NOT NULL)")
            ds.sql("INSERT INTO pictures (data, content_type) VALUES (x'00FF27', 'Text/Plain'), (x'', 'image/png')")
            ds.sql("CREATE TABLE sites_pictures (base_id INTEGER NOT NULL, related_id INTEGER NOT NULL)")
            ds.sql("INSERT INTO sites_pictures VALUES (1, 1), (3, 1), (3, 2), (99, 1), (2, 77)")
            ds.sql("CREATE TABLE visits (id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT)")
            ds.sql("CREATE TABLE sites_visits (base_id INTEGER NOT NULL, related_id INTEGER NOT NULL)")
            ds.sql(
                "CREATE TABLE gpkgext_relations (id INTEGER PRIMARY KEY AUTOINCREMENT, base_table_name TEXT NOT NULL, base_primary_column TEXT NOT NULL DEFAULT 'id', " +
                    "related_table_name TEXT NOT NULL, related_primary_column TEXT NOT NULL DEFAULT 'id', relation_name TEXT NOT NULL, mapping_table_name TEXT NOT NULL UNIQUE)",
            )
            ds.sql(
                "INSERT INTO gpkgext_relations (base_table_name, related_table_name, relation_name, mapping_table_name) VALUES " +
                    "('sites', 'pictures', 'media', 'sites_pictures'), ('sites', 'visits', 'attributes', 'sites_visits'), ('sites', 'gone', 'media', 'gone_too')",
            )
        }
        val done = run(ImportActions.IMPORT, """{"path": "${file.path}", "layers": ["Sites"]}""")
        assertEquals(listOf("2", "1"), listOf("attached", "attached_left_out").map { done.getValue(it).jsonPrimitive.content })
        val name = done.getValue("layers").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }.single { it !in listOf("野外点", "泉点") }
        val bytes = sha(byteArrayOf(0, -1, 39))
        assertEquals(mapOf("S1/1.txt" to "text/plain $bytes", "S3/1.txt" to "text/plain $bytes"), held(name))
    }

    @Test
    fun aFileThatCannotGoInIsCounted() {
        val pdf = File(folder, sha(long) + ".pdf")
        val txt = folder.listFiles()!!.single { it.name.startsWith(sha(short)) }
        assertTrue(txt.delete())
        RandomAccessFile(pdf, "rw").use { it.setLength(AttachmentTables.MAX_PACKED + 1) }
        for (params in listOf("""{"format": "gpkg-photos"}""", """{"format": "gpkg-photos", "layer": "野外点"}""")) {
            val done = run(Workspace.EXPORT, params)
            assertEquals(listOf("1", "1"), left(done))
            assertEquals(setOf("application/octet-stream nothing"), packed(out(done), "野外点").values.toSet())
        }
    }
}
