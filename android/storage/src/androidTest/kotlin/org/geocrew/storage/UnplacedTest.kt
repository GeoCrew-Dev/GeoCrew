package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Files that do not say their CRS: what they may be in, and brought in with what the user says. 西安 is at 108.94, 34.26, which
// pyproj 3.7 puts at 36586577.7, 3792901.7 in EPSG:4524 (国家 2000, 3 度带, 36 带) and at 586577.7, 3792901.7 in EPSG:4545.
@RunWith(AndroidJUnit4::class)
class UnplacedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-unplaced")
    private val outside = File(context.filesDir, "unplaced-outside")
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        val journals = File(context.noBackupFilesDir, "journals-unplaced")
        for (dir in listOf(root, journals, outside)) dir.deleteRecursively()
        root.mkdirs()
        outside.mkdirs()
        val workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
        }
        run(Workspace.CREATE, """{"name": "没说的", "language": "zh"}""")
    }

    private fun run(action: String, params: String = "{}", caller: Caller = Caller.USER): Outcome =
        runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = (o as? Outcome.Done ?: error(o.toString())).output.jsonObject

    private fun layers(o: Outcome) = done(o).getValue("layers").jsonArray.associate { it.jsonObject.getValue("name").jsonPrimitive.content to it.jsonObject }

    private fun features(layer: String) = done(run(Workspace.FEATURES, """{"layer": "$layer"}""")).getValue("features").jsonArray.map { it.jsonObject }

    private fun text(o: JsonObject, key: String) = o.getValue(key).jsonPrimitive.content

    /** A Shapefile of points in [folder], without a .prj. */
    private fun points(name: String, folder: File = outside, at: List<Pair<Double, Double>?>): File {
        folder.mkdirs()
        val file = File(folder, "$name.shp")
        VectorDataset.create(file.path, "ESRI Shapefile").use { ds ->
            ds.createLayer(name, "POINT", null, """[{"name": "n", "type": "integer"}]""")
            ds.begin()
            at.forEachIndexed { i, p -> ds.add(name, """{"geometry": ${p?.let { "{\"type\": \"Point\", \"coordinates\": [${it.first}, ${it.second}]}" }}, "properties": {"n": $i}}""") }
            ds.commit()
        }
        check(!File(folder, "$name.prj").exists())
        return file
    }

    private fun near(expected: Pair<Double, Double>, feature: JsonObject, within: Double) {
        val at = feature.getValue("geometry").jsonObject.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
        assertTrue(abs(at[0] - expected.first) < within && abs(at[1] - expected.second) < within, "$at, not $expected")
    }

    @Test
    fun aZoneInFrontIsToldAndTheLayerComesInWhereItLies() {
        // One strayed to nowhere, one with no position: the others say what the file is in.
        val file = points("界线点", at = listOf(null, 0.0 to 0.0, 36586577.7 to 3792901.7, 36586677.7 to 3792901.7, 36586577.7 to 3793001.7))
        val group = done(run(ImportActions.LOOK, """{"path": "${file.path}"}""")).getValue("groups").jsonArray.single().jsonObject
        assertEquals(listOf("zoned", "36", "3", "false"), listOf("kind", "zone", "width", "swapped").map { text(group, it) })
        assertEquals(listOf("EPSG:4524", "EPSG:2360", "EPSG:2412"), group.getValue("guesses").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(4, group.getValue("shapes").jsonArray.size)
        // Not said, it does not come in, and nothing is left there.
        assertEquals(ImportActions.NO_CRS, (run(ImportActions.IMPORT, """{"path": "${file.path}"}""") as Outcome.Failed).code)
        assertEquals(ImportActions.UNKNOWN_CRS, (run(ImportActions.IMPORT, """{"path": "${file.path}", "srs": "EPSG:99999999"}""") as Outcome.Failed).code)
        assertEquals(emptySet(), layers(run(Workspace.CURRENT)).keys)

        val made = layers(run(ImportActions.IMPORT, """{"path": "${file.path}", "srs": "EPSG:4524"}""")).getValue("界线点")
        assertEquals("EPSG:4524", text(made, "srs"))
        val all = features("界线点")
        assertEquals(5, all.size, "the strayed one and the one without a position too")
        near(108.94 to 34.26, all[2], 1e-6)
        assertEquals(listOf("shp", "shx", "dbf").sorted(), outside.listFiles().orEmpty().map { it.extension }.filter { it != "cpg" }.sorted(), "nothing is put beside the file")
    }

    @Test
    fun severalAlikeAreAskedAboutOnceAndEachThatIsNotByItself() {
        val folder = File(outside, "zip")
        points("甲", folder, listOf(36586577.7 to 3792901.7))
        points("乙", folder, listOf(36586677.7 to 3792901.7))
        points("丙", folder, listOf(34.26 to 108.94))
        points("戊", folder, emptyList())
        VectorDataset.create(File(folder, "丁.shp").path, "ESRI Shapefile").use { ds ->
            ds.createLayer("丁", "POINT", "EPSG:4326", """[{"name": "n", "type": "integer"}]""")
            ds.add("丁", """{"geometry": {"type": "Point", "coordinates": [108.9, 34.2]}, "properties": {"n": 1}}""")
        }
        val zip = File(outside, "成果.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            for (part in folder.listFiles().orEmpty()) {
                out.putNextEntry(ZipEntry(part.name))
                part.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        val groups = done(run(ImportActions.LOOK, """{"path": "${zip.path}"}""")).getValue("groups").jsonArray.map { it.jsonObject }
        assertEquals(setOf("甲,乙" to "zoned", "丙" to "degrees"), groups.map { g -> g.getValue("layers").jsonArray.map { it.jsonPrimitive.content }.filter { it != "戊" }.sortedDescending().joinToString(",") to text(g, "kind") }.toSet())
        assertEquals("true", text(groups.single { text(it, "kind") == "degrees" }, "swapped"))

        assertEquals(1, groups.count { g -> g.getValue("layers").jsonArray.any { it.jsonPrimitive.content == "戊" } }, "the empty one goes with another")

        // One not said is all of them not brought in.
        assertEquals(ImportActions.NO_CRS, (run(ImportActions.IMPORT, """{"path": "${zip.path}", "places": {"甲": {"srs": "EPSG:4524"}, "乙": {"srs": "EPSG:4524"}}}""") as Outcome.Failed).code)
        assertEquals(emptySet(), layers(run(Workspace.CURRENT)).keys)
        val made = layers(run(ImportActions.IMPORT, """{"path": "${zip.path}", "places": {"甲": {"srs": "EPSG:4524"}, "乙": {"srs": "EPSG:4524"}, "丙": {"srs": "EPSG:4490", "swapped": true}}, "srs": "EPSG:4545"}"""))
        assertEquals(mapOf("甲" to "EPSG:4524", "乙" to "EPSG:4524", "丙" to "EPSG:4490", "丁" to "EPSG:4326", "戊" to "EPSG:4545"), made.mapValues { text(it.value, "srs") }, "what says its CRS keeps it")
        near(108.94 to 34.26, features("甲").single(), 1e-6)
        near(108.94 to 34.26, features("丙").single(), 1e-9)
    }

    @Test
    fun aBigLayersCoordinatesAreToldByAFewOfItsFeatures() {
        // 20 000 areas round 西安 with no zone in front, every hundredth strayed; each with a hole.
        val file = File(outside, "大的.shp")
        VectorDataset.create(file.path, "ESRI Shapefile").use { ds ->
            ds.createLayer("大的", "POLYGON", null, """[{"name": "n", "type": "integer"}]""")
            ds.begin()
            for (n in 0 until 20_000) {
                val x = (if (n % 100 == 0) 9_000_000.0 else 586577.0) + n % 200 * 10
                val y = 3792901.0 + n / 200 * 10
                fun ring(a: Double) = "[[${x - a}, ${y - a}], [${x + a}, ${y - a}], [${x + a}, ${y + a}], [${x - a}, ${y + a}], [${x - a}, ${y - a}]]"
                ds.add("大的", """{"geometry": {"type": "Polygon", "coordinates": [${ring(4.0)}, ${ring(1.0)}]}, "properties": {"n": $n}}""")
            }
            ds.commit()
        }
        val group = done(run(ImportActions.LOOK, """{"path": "${file.path}"}""")).getValue("groups").jsonArray.single().jsonObject
        assertEquals(listOf("unzoned", "false"), listOf("kind", "wide").map { text(group, it) })
        assertTrue("EPSG:4545" in group.getValue("guesses").jsonArray.map { it.jsonPrimitive.content } && "EPSG:2381" in group.getValue("guesses").jsonArray.map { it.jsonPrimitive.content })
        assertTrue(group.getValue("shapes").jsonArray.size in 200..400)
    }

    @Test
    fun aSitesOwnGridAnEmptyLayerAndTheAssistant() {
        // MapInfo's NonEarth names a coordinate system and still says nothing of where it is.
        val mif = File(root, "矿区.mif")
        File(root, "矿区.mid").writeText("1\n")
        mif.writeText("Version 300\nCharset \"Neutral\"\nDelimiter \",\"\nCoordSys NonEarth Units \"m\" Bounds (0, 0) (9000000, 9000000)\nColumns 1\n  n Integer\nData\n\nPoint 586577.7 3792901.7\n")
        val group = done(run(ImportActions.LOOK, """{"path": "${mif.path}"}""", Caller.AI)).getValue("groups").jsonArray.single().jsonObject
        assertEquals("unzoned", text(group, "kind"))
        run(ImportActions.IMPORT, """{"path": "${mif.path}", "srs": "EPSG:4545"}""")
        near(108.94 to 34.26, features("矿区").single(), 1e-5)

        val empty = points("空的", at = emptyList())
        val none = done(run(ImportActions.LOOK, """{"path": "${empty.path}"}""")).getValue("groups").jsonArray.single().jsonObject
        assertEquals("unknown", text(none, "kind"))
        assertEquals(JsonNull, none.getValue("x"))
        assertEquals(ImportActions.OUTSIDE, (run(ImportActions.LOOK, """{"path": "${empty.path}"}""", Caller.AI) as Outcome.Failed).code)
    }

    @Test
    fun chineseThatDoesNotSayItsEncodingComesInWithItsCrsGiven() {
        // As old Chinese software writes it: values in GBK, no .cpg, no .prj.
        val file = points("老图", at = listOf(586577.7 to 3792901.7))
        File(outside, "老图.cpg").delete()
        val dbf = File(outside, "老图.dbf")
        val bytes = dbf.readBytes()
        bytes[29] = 0
        // The number's field becomes one of text, six wide and more, with 花岗 in it.
        val name = "岩性".toByteArray(charset("GBK"))
        java.util.Arrays.fill(bytes, 32, 43, 0)
        name.copyInto(bytes, 32)
        bytes[43] = 'C'.code.toByte()
        val head = (bytes[8].toInt() and 0xff) or ((bytes[9].toInt() and 0xff) shl 8)
        java.util.Arrays.fill(bytes, head + 1, head + 1 + (bytes[48].toInt() and 0xff), ' '.code.toByte())
        "花岗".toByteArray(charset("GBK")).copyInto(bytes, head + 1)
        dbf.writeBytes(bytes)
        val made = layers(run(ImportActions.IMPORT, """{"path": "${file.path}", "srs": "EPSG:4545"}""")).getValue("老图")
        assertEquals("EPSG:4545", text(made, "srs"))
        val f = features("老图").single()
        assertEquals(JsonPrimitive("花岗"), f.getValue("properties").jsonObject["岩性"])
        near(108.94 to 34.26, f, 1e-6)
    }
}
