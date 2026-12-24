package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.ZoneId
import java.util.zip.ZipFile
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.edit.Editing
import org.geocrew.core.geology.Figure
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.report.Glyph
import org.geocrew.core.report.Glyphs
import org.geocrew.core.report.Picture
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The check before a project is handed over, on one with each thing wrong in it once, and the package made of it. */
@RunWith(AndroidJUnit4::class)
class DeliveryActionsTest : AnalysisBench("delivery") {
    private val exports get() = File(File(outside.parentFile, "GeoCrew-delivery"), Projects.EXPORTS)

    private fun photo(name: String): String {
        val file = File(outside, name).also { it.writeText("photo $name") }
        val a = done(run(AttachmentActions.IMPORT, """{"path": ${JsonPrimitive(file.path)}}"""))
        return """{"file": ${a["file"]}, "type": ${a["type"]}, "size": ${a["size"]}, "name": ${a["name"]}, "meta": {"taken": "2026-12-20T02:05:00Z", "azimuth": 85}}"""
    }

    private fun add(layer: String, vararg rows: Triple<String?, String, List<String>>, begin: Boolean = true) {
        if (begin) done(run(Editing.START, """{"layer": "$layer"}"""))
        for ((g, p, files) in rows) done(run(Editing.ADD, """{"layer": "$layer", ${g?.let { "\"geometry\": $it, " }.orEmpty()}"properties": {$p}, "attachments": [${files.joinToString()}]}"""))
        done(run(Editing.SAVE_ALL))
    }

    @Before
    fun map() {
        val hands = object : ReportHands {
            override fun glyphs() = Glyphs { _, _ -> Glyph(0.5, listOf(listOf(Xy(0.0, 0.0), Xy(0.5, 0.0), Xy(0.5, -1.0)))) }
            override fun picture(figure: Figure) = Picture(10, 10, png = true) { byteArrayOf(1, 2, 3) }
            override fun photo(file: File, pixels: Int): Picture? = null
            override fun code(text: String): List<BooleanArray>? = null
        }
        val root = File(outside.parentFile, "GeoCrew-delivery")
        AttachmentActions(workspace, root).actions.forEach(registry::register)
        DeliveryActions(workspace, root, hands, registry) { ZoneId.of("Asia/Shanghai") }.actions.forEach(registry::register)
        done(run(Workspace.CREATE, """{"name": "交付", "language": "zh"}"""))
        for ((name, kind) in listOf("露头" to "point", "地层" to "polygon", "工作区" to "polygon")) done(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "field-$kind"}"""))
        add("工作区", Triple(area(square(0.0, 0.0, 0.01)), "\"名称\": \"图幅\"", emptyList()))
        add(
            "露头",
            Triple(point(0.001, 0.001), "\"点名\": \"D001\", \"描述\": \"灰岩\"", listOf(photo("a.jpg"), photo("b.jpg"))),
            // The same name to a computer, no description, no photo, and 0.001° north of the work area.
            Triple(point(0.002, 0.011), "\"点名\": \"d001\"", emptyList()),
            Triple(null, "\"描述\": \"忘了\"", listOf(photo("c.jpg"))),
        )
        // 0.0002° over each other; a square of 0.001° left open between three of them and a fourth.
        add(
            "地层",
            Triple(area(square(0.001, 0.001, 0.0032)), "\"名称\": \"甲\", \"描述\": \"砂岩\"", emptyList()),
            Triple(area(ring(0.004, 0.001, 0.007, 0.001, 0.007, 0.003, 0.004, 0.003, 0.004, 0.001)), "\"名称\": \"乙\", \"描述\": \"灰岩\"", emptyList()),
            Triple(area(ring(0.006, 0.003, 0.007, 0.003, 0.007, 0.006, 0.006, 0.006, 0.006, 0.003)), "\"名称\": \"丙\", \"描述\": \"页岩\"", emptyList()),
            Triple(area(ring(0.001, 0.0042, 0.006, 0.0042, 0.006, 0.006, 0.001, 0.006, 0.001, 0.0042)), "\"名称\": \"丁\", \"描述\": \"泥岩\"", emptyList()),
        )
    }

    private fun JsonObject.problems() = getValue("problems").jsonArray.map { it.jsonObject }
    private fun JsonObject.of(what: String) = problems().filter { it.getValue("what").jsonPrimitive.content == what }
    private fun JsonObject.size() = getValue("size").jsonPrimitive.double

    @Test
    fun eachThingWrongIsFoundOnceAndTheFeatureNamed() {
        val c = done(run(DeliveryActions.CHECK, """{"area": "工作区"}"""))
        assertEquals(
            mapOf("no_shape" to 1, "no_name" to 1, "same_name" to 1, "no_description" to 1, "no_photo" to 1, "outside" to 1, "overlap" to 1, "gap" to 1),
            c.getValue("counts").jsonObject.mapValues { it.value.jsonPrimitive.int },
        )
        assertEquals(listOf("2" to "1"), c.of("same_name").map { it["fid"].toString() to it["other"].toString() })
        assertEquals("2", c.of("no_photo").single()["fid"].toString())
        // 0.001° of a meridian at 30.6°: 110.8 km to a degree on the ellipsoid, 111.2 on the sphere these metres are of.
        assertEquals(111.0, c.of("outside").single().size(), 0.5)
        // 0.0002° by 0.002°: 95.9 km and 110.9 km to a degree there.
        val over = c.of("overlap").single()
        assertEquals(setOf("甲", "乙"), setOf("name", "other_name").map { over.getValue(it).jsonPrimitive.contentOrNull }.toSet())
        assertEquals(0.0002 * 95_860 * 0.002 * 110_850, over.size(), 20.0)
        // Between 甲 on the west, 乙 on the south, 丙 on the east and 丁 on the north: 0.0018° by 0.0012°.
        val gap = c.of("gap").single()
        assertNull(gap["fid"])
        assertEquals(0.0018 * 95_860 * 0.0012 * 110_850, gap.size(), 60.0)
        assertEquals(listOf(114.3042, 30.603, 114.306, 30.6042), gap.getValue("bounds").jsonArray.map { Math.round(it.jsonPrimitive.double * 1e6) / 1e6 })
        // Nothing of the work area itself, and nothing smaller than asked for.
        assertTrue(c.problems().none { it.getValue("layer").jsonPrimitive.content == "工作区" })
        assertEquals(0, done(run(DeliveryActions.CHECK, """{"layers": ["地层"], "least": 100000}""")).problems().size)
        // Neighbours that share an edge are no overlap, and one kind alone can be asked for.
        assertEquals(setOf("overlap"), done(run(DeliveryActions.CHECK, """{"kinds": ["overlap"]}""")).getValue("counts").jsonObject.keys)
    }

    @Test
    fun whatStandsInTheWayIsSaid() {
        assertEquals(ReportActions.NO_LAYER, failure(run(DeliveryActions.CHECK, """{"area": "没有"}""")))
        assertEquals(AnalysisActions.NOT_AREAS, failure(run(DeliveryActions.CHECK, """{"area": "露头"}""")))
        // A bow tie: what is over what cannot be told, and that is said, the rest still looked at.
        add("地层", Triple(area(ring(0.008, 0.008, 0.009, 0.009, 0.009, 0.008, 0.008, 0.009, 0.008, 0.008)), "\"名称\": \"戊\", \"描述\": \"?\"", emptyList()), begin = false)
        val tied = done(run(DeliveryActions.CHECK, """{"layers": ["地层"]}"""))
        assertEquals(setOf("overlap", "gap"), tied.getValue("not_looked").jsonArray.map { it.jsonObject }.onEach { assertEquals(DeliveryCheck.INVALID, it.getValue("why").jsonPrimitive.content) }.map { it.getValue("what").jsonPrimitive.content }.toSet())
        assertEquals(0, tied.problems().size)
        done(run(Editing.ADD, """{"layer": "露头", "geometry": ${point(0.003, 0.003)}, "properties": {}}"""))
        assertEquals("unsaved", failure(run(DeliveryActions.CHECK, "{}")))
        assertEquals("unsaved", failure(run(DeliveryActions.PACK, "{}")))
        run(Editing.DISCARD, """{"layer": "露头"}""")
        assertEquals(1, done(run(DeliveryActions.CHECK, "{}")).of("same_name").size)
    }

    @Test
    fun thePackageHoldsItAllUnderNamesAPersonKnows() {
        val map = File(outside, "图.pdf").also { it.writeText("%PDF") }
        val made = done(run(DeliveryActions.PACK, """{"area": "工作区", "map": ${JsonPrimitive(map.path)}, "language": "zh"}"""))
        assertEquals("3", made["photos"].toString())
        assertEquals("8", made["problems"].toString())
        val file = File(made.getValue("path").jsonPrimitive.content)
        assertEquals(exports.path, file.parent)
        ZipFile(file).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertEquals(listOf("交付.gpkg", "地图.pdf", "野外记录簿.pdf", "照片/D001-1.jpg", "照片/D001-2.jpg", "照片/露头 3-1.jpg", "照片/照片清单.csv", "清单.pdf"), names)
            assertEquals("photo a.jpg", zip.getInputStream(zip.getEntry("照片/D001-1.jpg")).reader().readText())
            val rows = zip.getInputStream(zip.getEntry("照片/照片清单.csv")).reader().readText().removePrefix("\uFEFF").trim().split("\r\n")
            assertEquals("D001-1.jpg,露头,D001,2026-12-20 10:05:00,85,114.3010000,30.6010000", rows[1])
            assertTrue(zip.getInputStream(zip.getEntry("清单.pdf")).readBytes().decodeToString(0, 5).startsWith("%PDF-"))
            val gpkg = File(outside, "取出.gpkg")
            zip.getInputStream(zip.getEntry("交付.gpkg")).use { from -> gpkg.outputStream().use { from.copyTo(it) } }
            assertTrue(gpkg.length() > 10_000)
        }
        // Nothing is left beside it.
        assertEquals(listOf(file.name), exports.list()!!.toList())
        // In Word, without photos and notebook.
        val small = done(run(DeliveryActions.PACK, """{"format": "docx", "photos": false, "notebook": false, "language": "en"}"""))
        ZipFile(File(small.getValue("path").jsonPrimitive.content)).use { zip -> assertEquals(listOf("交付.gpkg", "Contents.docx"), zip.entries().toList().map { it.name }) }
    }

    /** What was not chosen is not in the package at all: every byte of the GeoPackage is looked through for its words. */
    @Test
    fun aLayerNotChosenLeavesNoTraceInThePackage() {
        done(run(Workspace.LAYER_CREATE, """{"name": "内部备忘", "language": "zh", "template": "field-point"}"""))
        add("内部备忘", Triple(point(0.003, 0.003), "\"点名\": \"秘密一号\", \"描述\": \"不能给甲方看\"", listOf(photo("secret.jpg"))))
        done(run(Workspace.LAYER_STYLE, """{"layer": "内部备忘", "style": {"color": "#123456", "rules": [{"where": "\"描述\" = '不能给甲方看'", "color": "#654321", "name": "机密样式"}]}}"""))
        done(run(Workspace.LAYER_FILTER, """{"layer": "内部备忘", "filter": "\"点名\" LIKE '秘密%'"}"""))
        done(run(Workspace.GROUP_CREATE, """{"name": "内部分组", "layers": ["内部备忘"]}"""))
        val made = done(run(DeliveryActions.PACK, """{"layers": ["露头", "地层"], "area": "工作区", "language": "zh"}"""))
        assertEquals("3", made["photos"].toString())
        val gpkg = File(outside, "取出.gpkg")
        ZipFile(File(made.getValue("path").jsonPrimitive.content)).use { zip ->
            assertTrue(zip.entries().toList().none { "内部" in it.name || "秘密" in it.name })
            zip.getInputStream(zip.getEntry("交付.gpkg")).use { from -> gpkg.outputStream().use { from.copyTo(it) } }
        }
        // As Latin letters a byte is a letter, so a word's bytes are found wherever they lie.
        val bytes = String(gpkg.readBytes(), Charsets.ISO_8859_1)
        for (word in listOf("内部", "秘密一号", "不能给甲方看", "机密样式", "secret.jpg")) assertTrue(String(word.toByteArray(), Charsets.ISO_8859_1) !in bytes, word)
        org.geocrew.nativelib.VectorDataset.open(gpkg.path, update = false, wal = false).use { assertEquals(setOf("露头", "地层", "工作区"), it.layers.filter { l -> !l.startsWith("geocrew") && !l.startsWith("gpkg") && !l.startsWith("attachments") }.toSet()) }
        // The project itself has it all still.
        assertEquals("秘密一号", done(run(Workspace.FEATURES, """{"layer": "内部备忘"}""")).getValue("features").jsonArray.single().jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content)
        assertEquals(listOf("内部分组"), workspace.current!!.groups.map { it.name })
        assertTrue(File(outside.parentFile!!.path).walkTopDown().none { it.name.startsWith("export-copy-") || it.name.startsWith(".delivery") })
    }

    /** Two beds that should share an edge, drawn 5 m apart: the gap is open at both ends. 95.86 km and 110.85 km to a degree there. */
    @Test
    fun aGapOpenAtItsEndsIsFoundWhereItIsNarrow() {
        for (name in listOf("条", "范围")) done(run(Workspace.LAYER_CREATE, """{"name": "$name", "language": "zh", "template": "field-polygon"}"""))
        val five = 5 / 95_860.0
        fun box(x0: Double, y0: Double, x1: Double, y1: Double) = area(ring(x0, y0, x1, y0, x1, y1, x0, y1, x0, y0))
        add(
            "条",
            Triple(box(0.001, 0.001, 0.003, 0.002), "\"名称\": \"甲\"", emptyList()),
            Triple(box(0.003 + five, 0.001, 0.005, 0.002), "\"名称\": \"乙\"", emptyList()),
            // Shares an edge with the first: neither an overlap nor a gap, however small one asks for. A cut 5 m wide in its own side is none between two areas.
            Triple(area(ring(0.001, 0.002, 0.003, 0.002, 0.003, 0.003, 0.002 + five, 0.003, 0.002 + five, 0.0025, 0.002, 0.0025, 0.002, 0.003, 0.001, 0.003, 0.001, 0.002)), "\"名称\": \"丙\"", emptyList()),
        )
        val found = done(run(DeliveryActions.CHECK, """{"layers": ["条"], "least": 0, "kinds": ["gap", "overlap"]}""")).problems()
        assertEquals(listOf("gap"), found.map { it.getValue("what").jsonPrimitive.content })
        assertEquals(5 * 0.001 * 110_850, found.single().size(), 6.0)
        // Its north end goes on some 5 m beside the third.
        listOf(114.303, 30.601, 114.303 + five, 30.602).zip(found.single().getValue("bounds").jsonArray) { want, got -> assertEquals(want, got.jsonPrimitive.double, 5e-5) }
        // With the ground they were to fill: all that is left of it, the strip, the cut and the corner nobody drew, in one piece here.
        add("范围", Triple(box(0.001, 0.001, 0.005, 0.003), "\"名称\": \"图幅\"", emptyList()))
        val left = done(run(DeliveryActions.CHECK, """{"layers": ["条"], "area": "范围", "kinds": ["gap"]}""")).problems()
        val corner = (0.002 * 95_860) * (0.001 * 110_850)
        assertEquals(setOf(Math.round((corner + 5 * 110.85) / 100), Math.round(5 * 0.0005 * 110_850 / 100)), left.map { Math.round(it.size() / 100) }.toSet())
        // A layer that is not meant to fill it, one bed alone, is left alone.
        assertEquals(0, done(run(DeliveryActions.CHECK, """{"layers": ["范围"], "area": "工作区", "kinds": ["gap"]}""")).problems().size)
    }

    @Test
    fun aPhotoThatIsNotHereIsSaidAndLeftOut() {
        workspace.current!!.attachments.listFiles()!!.filter { it.isFile }.forEach { it.delete() }
        val c = done(run(DeliveryActions.CHECK, "{}"))
        assertEquals(listOf(2.0, 1.0), c.of("photo_elsewhere").map { it.size() })
        val made = done(run(DeliveryActions.PACK, """{"notebook": false}"""))
        assertEquals("0" to "3", made["photos"].toString() to made["photos_missing"].toString())
    }
}
