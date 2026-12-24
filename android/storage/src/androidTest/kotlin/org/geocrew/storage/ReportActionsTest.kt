package org.geocrew.storage

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.ZoneId
import java.util.zip.ZipInputStream
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.geocrew.core.edit.Editing
import org.geocrew.core.geology.Figure
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.report.Glyph
import org.geocrew.core.report.Glyphs
import org.geocrew.core.report.Picture
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The field notebook as an action writes it (ADR 0027), read back as a Word file. */
@RunWith(AndroidJUnit4::class)
class ReportActionsTest : AnalysisBench("reports") {
    private val exports = File(outside, "导出")
    private var photosRead = 0

    // Stands in for the phone's fonts and pictures: what is tested is what goes in.
    private val hands = object : ReportHands {
        override fun glyphs() = Glyphs { _, _ -> Glyph(1.0, listOf(listOf(Xy(0.0, 0.0), Xy(1.0, 0.0), Xy(1.0, -1.0)))) }

        override fun code(text: String) = listOf(booleanArrayOf(true))

        override fun picture(figure: Figure) = Picture(10, 10, png = true) { byteArrayOf(1) }

        override fun photo(file: File, pixels: Int): Picture? {
            photosRead++
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
            return if (bounds.outWidth > 0) Picture(bounds.outWidth, bounds.outHeight) { file.readBytes() } else null
        }
    }

    @Before
    fun more() {
        registry.let { r ->
            ReportActions(workspace, exports, hands, r) { ZoneId.of("Asia/Shanghai") }.actions.forEach(r::register)
            AttachmentActions(workspace, outside).actions.forEach(r::register)
        }
        done(run(Workspace.CREATE, """{"name": "记录", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "露头", "language": "zh", "template": "field-point"}"""))
        for ((name, type) in listOf("时间" to "datetime", "路线" to "string", "倾向" to "integer", "倾角" to "integer", "新鲜" to "boolean", "厚度" to "real")) {
            done(run(Workspace.FIELD_ADD, """{"layer": "露头", "name": "$name", "type": "$type"}"""))
        }
        done(run(Editing.START, """{"layer": "露头"}"""))
        // Half past one in the night of the 24th in China is still the 23rd in UTC.
        add(""""点名": "D002", "描述": "页岩\n<风化>", "时间": "2026-12-23T17:30:00Z", "路线": "L1", "倾向": 120, "倾角": 35, "新鲜": true, "厚度": 1.5""", point(0.001, 0.001), listOf(photo(Color.RED, """{"azimuth": 125.2, "taken": "2026-12-23T17:35:00Z"}""")))
        add(""""点名": "D001", "描述": "灰岩", "时间": "2026-12-23T01:00:00Z", "路线": "L1"""", point(0.002, 0.001))
        // No day of its own: its photo's is the 25th.
        add(""""点名": "D003", "倾向": 10, "倾角": 95""", point(0.002, 0.002), listOf(photo(Color.BLUE, """{"magneticAzimuth": 10, "taken": "2026-12-25T02:00:00Z"}""")))
        add(""""点名": "D004", "描述": "没有图形也没有日期"""", null)
        done(run(Editing.SAVE_ALL))
    }

    private fun photo(color: Int, meta: String): String {
        val file = File(outside, "$color.jpg")
        file.outputStream().use { Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return JsonObject(done(run(AttachmentActions.IMPORT, """{"path": ${JsonPrimitive(file.path)}}""")) + ("meta" to Json.parseToJsonElement(meta))).toString()
    }

    private fun add(properties: String, shape: String?, files: List<String> = emptyList()) =
        done(run(Editing.ADD, """{"layer": "露头", ${shape?.let { "\"geometry\": $it, " }.orEmpty()}"properties": {$properties}, "attachments": [${files.joinToString()}]}"""))

    private fun made(params: String): Pair<JsonObject, File> = done(run(ReportActions.NOTEBOOK, params)).let { it to File(it.getValue("path").jsonPrimitive.content) }

    // What a Word file says, a paragraph a line; and how many pictures it holds.
    private fun says(file: File): Pair<List<String>, Int> {
        val files = ZipInputStream(file.inputStream()).use { zip -> generateSequence { zip.nextEntry }.associate { it.name to zip.readBytes() } }
        val text = String(files.getValue("word/document.xml"))
        val lines = Regex("<w:p>.*?</w:p>").findAll(text).map { p -> Regex("""<w:t[^>]*>([^<]*)</w:t>""").findAll(p.value).joinToString("") { it.groupValues[1] } }.filter { it.isNotEmpty() }.toList()
        return lines to files.keys.count { it.startsWith("word/media/") && it.endsWith(".jpg") }
    }

    @Test
    fun aNotebookHoldsEveryRecordOnItsDayWhereThePhoneIs() {
        val (result, file) = made("""{"layers": ["露头"], "format": "docx", "language": "zh", "route_field": "路线"}""")
        assertEquals(listOf(4, 2, 0), listOf("records", "photos", "photos_missing").map { result.getValue(it).jsonPrimitive.int })
        val (lines, photos) = says(file)
        assertEquals(2, photos)
        assertEquals("野外记录簿", lines[0])
        val body = lines.drop(2)
        assertEquals(
            listOf("2026-12-23 星期三", "路线 L1", "D001", "09:00  114.302000, 30.601000", "描述：灰岩", "2026-12-24 星期四", "路线 L1", "D002", "01:30  114.301000, 30.601000", "描述：页岩&lt;风化&gt;", "产状：120°∠35°", "新鲜：是", "厚度：1.5", "照片 1，朝向 125°，01:35"),
            body.take(14),
        )
        // What makes no plane is written as it is; the place a photo says its time of is the day's.
        val third = body.drop(14)
        assertEquals("2026-12-25 星期五", third[0])
        assertTrue(listOf("D003", "倾向：10", "倾角：95", "照片 1，朝向 10°（磁北），10:00").all { it in third }, "$third")
        assertEquals(listOf("没有日期的", "D004", "描述：没有图形也没有日期"), third.takeLast(3))
    }

    @Test
    fun onlyTheDaysAndFieldsAskedForGo() {
        val (result, file) = made("""{"layers": ["露头"], "format": "docx", "language": "en", "from": "2026-12-24", "to": "2026-12-24", "fields": ["描述"], "across": 0, "maps": false, "coordinates": "metres"}""")
        assertEquals(1, result.getValue("records").jsonPrimitive.int)
        assertEquals(1, result.getValue("undated").jsonPrimitive.int)
        val bytes = file.readBytes()
        val (lines, photos) = says(file)
        assertEquals(0, photos)
        assertEquals(0, photosRead)
        assertTrue(lines.any { it.startsWith("01:30  N 33") && "central meridian 114°" in it }, "$lines")
        // What was not picked is nowhere in the file, not only out of sight.
        val whole = ZipInputStream(bytes.inputStream()).use { zip -> generateSequence { zip.nextEntry }.joinToString("") { String(zip.readBytes()) } }
        for (left in listOf("D001", "D003", "产状", "120°", "灰岩", "L1")) assertTrue(left !in whole, left)
        assertEquals("no_dates", failure(run(ReportActions.NOTEBOOK, """{"layers": ["露头"], "from": "2030-01-01"}""")))
    }

    @Test
    fun aPdfIsWrittenWholeAndAMissingPhotoIsSaid() {
        workspace.current!!.attachments.listFiles()!!.filter { it.length() > 0 }.forEach { it.delete() }
        val (result, file) = made("""{"layers": ["露头"], "language": "zh"}""")
        assertEquals(2, result.getValue("photos_missing").jsonPrimitive.int)
        val text = String(file.readBytes(), Charsets.ISO_8859_1)
        assertTrue(text.startsWith("%PDF-1.4") && text.endsWith("%%EOF\n"))
        assertEquals(listOf(file.name), exports.list()!!.toList())
    }

    @Test
    fun aFilterHoldsAndUnsavedEditsAreAskedAboutFirst() {
        filter("露头", "\"路线\" = 'L1'")
        val made = made("""{"layers": ["露头"], "format": "docx"}""").first
        // What the filter left out is said: a report half as long looks like any other.
        assertEquals(listOf(2, 2), listOf("records", "filtered_out").map { made.getValue(it).jsonPrimitive.int })
        assertEquals(ReportActions.NO_LAYER, failure(run(ReportActions.NOTEBOOK, """{"layers": ["没有"]}""")))
        done(run(Editing.VALUES, """{"layer": "露头", "fid": 1, "values": {"描述": "改了"}}"""))
        assertEquals("unsaved", failure(run(ReportActions.NOTEBOOK, """{"layers": ["露头"]}""")))
    }

    @Test
    fun aLayerWithTwoDatesAsksWhichOne() {
        done(run(Workspace.FIELD_ADD, """{"layer": "露头", "name": "录入日期", "type": "date"}"""))
        assertEquals(ReportActions.DATE_FIELDS, failure(run(ReportActions.NOTEBOOK, """{"layers": ["露头"]}""")))
        assertEquals(1, made("""{"layers": ["露头"], "date_field": "时间", "from": "2026-12-24", "to": "2026-12-24"}""").first.getValue("records").jsonPrimitive.int)
    }

    @Test
    fun aTeamsOnlineProjectGivesNothingOut() {
        val ws = Workspace(Projects(File(outside, "另一处"), File(outside, "journals"), online = File(outside, "online")))
        val own = ActionRegistry().apply {
            ws.actions.forEach(::register)
            ReportActions(ws, exports, hands).actions.forEach(::register)
        }
        assertTrue(ws.createAndOpen("在线", "zh", online = true) is ActionResult.Done)
        fun run(action: String, params: String) = runBlocking { own.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }
        done(run(Workspace.LAYER_CREATE, """{"name": "露头", "language": "zh"}"""))
        assertEquals(Workspace.ONLINE_PROJECT, failure(run(ReportActions.NOTEBOOK, """{"layers": ["露头"]}""")))
    }

    @Test
    fun stoppedItLeavesNothingBehind() {
        val work = object : LongWork() {
            var looks = 0
            override fun stopping() = ++looks > 12
        }
        val stopped = runCatching {
            runBlocking(LongWork.current.asContextElement(work)) { registry.invoke(Caller.USER, ReportActions.NOTEBOOK, Json.parseToJsonElement("""{"layers": ["露头"]}""").jsonObject) }
        }
        assertTrue(stopped.exceptionOrNull() is LongWork.Stopped, "$stopped")
        assertEquals(emptyList(), exports.list().orEmpty().toList())
    }
}
