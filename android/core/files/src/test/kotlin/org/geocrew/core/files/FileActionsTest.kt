package org.geocrew.core.files

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller

class FileActionsTest {
    private val storage: File = Files.createTempDirectory("storage").toFile().canonicalFile
    private val geocrew = File(storage, "GeoCrew").apply { mkdirs() }
    private var open: File? = null
    private val told = ArrayList<Pair<File, File>>()
    private val files = FileActions(geocrew, top = { storage }, busy = { open }, renamed = { from, to -> told += from to to })

    @AfterTest
    fun cleanUp() {
        storage.deleteRecursively()
    }

    private fun run(action: String, params: String, caller: Caller = Caller.USER): ActionResult = runBlocking {
        files.actions.single { it.spec.id == action }.run(caller, Json.parseToJsonElement(params).jsonObject)
    }

    private fun done(action: String, params: String, caller: Caller = Caller.USER): JsonObject =
        assertIs<ActionResult.Done>(run(action, params, caller), action).output.jsonObject

    private fun failed(action: String, params: String, caller: Caller = Caller.USER): String =
        assertIs<ActionResult.Failed>(run(action, params, caller), action).code

    private fun names(listing: JsonObject) = listing.getValue("entries").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    private fun json(path: File) = Json.encodeToString(kotlinx.serialization.json.JsonPrimitive.serializer(), kotlinx.serialization.json.JsonPrimitive(path.path))

    @Test
    fun listsFoldersFirstInNaturalOrder() {
        File(geocrew, "D10.kml").writeText("x")
        File(geocrew, "d2.kml").writeText("x")
        File(geocrew, "影像.tif").writeText("xy")
        File(geocrew, "导出").mkdir()
        File(geocrew, ".nomedia").writeText("")
        val listing = done(FileActions.LIST, "{}")
        assertEquals(geocrew.path, listing.getValue("path").jsonPrimitive.content, "the GeoCrew folder by default")
        assertEquals(listOf("导出", "d2.kml", "D10.kml", "影像.tif"), names(listing), "hidden files left out")
        val tif = listing.getValue("entries").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "影像.tif" }
        assertEquals("raster", tif.getValue("kind").jsonPrimitive.content)
        assertEquals(2, tif.getValue("size").jsonPrimitive.content.toInt())
        assertEquals(".nomedia", names(done(FileActions.LIST, """{"hidden": true}""")).first { it.startsWith(".") })
        assertEquals(storage.path, listing.getValue("parent").jsonPrimitive.content, "the user may go up")
    }

    @Test
    fun theAiStaysInTheGeoCrewFolder() {
        File(storage, "Download").mkdir()
        assertIs<ActionResult.Done>(run(FileActions.LIST, """{"path": ${json(File(storage, "Download"))}}"""))
        assertEquals(FileActions.OUTSIDE, failed(FileActions.LIST, """{"path": ${json(File(storage, "Download"))}}""", Caller.AI))
        assertEquals(FileActions.OUTSIDE, failed(FileActions.LIST, """{"path": "../Download"}""", Caller.AI), "no way out by ..")
        assertEquals("null", done(FileActions.LIST, "{}", Caller.AI).getValue("parent").toString(), "nothing above the GeoCrew folder")
        assertEquals(FileActions.OUTSIDE, failed(FileActions.LIST, """{"path": ${json(storage.parentFile)}}"""), "nor above the storage")
    }

    @Test
    fun makesRenamesCopiesMovesAndDeletes() {
        val made = File(done(FileActions.MAKE_FOLDER, """{"path": ${json(geocrew)}, "name": "影像"}""").getValue("path").jsonPrimitive.content)
        assertTrue(made.isDirectory)
        assertEquals(FileActions.EXISTS, failed(FileActions.MAKE_FOLDER, """{"path": ${json(geocrew)}, "name": "影像"}"""))
        assertEquals(FileActions.BAD_NAME, failed(FileActions.MAKE_FOLDER, """{"path": ${json(geocrew)}, "name": "a/b"}"""))

        val tif = File(storage, "a.tif").apply { writeText("raster") }
        val copied = File(done(FileActions.COPY, """{"path": ${json(tif)}, "to": ${json(made)}}""").getValue("path").jsonPrimitive.content)
        assertEquals("raster", copied.readText())
        val again = File(done(FileActions.COPY, """{"path": ${json(tif)}, "to": ${json(made)}}""").getValue("path").jsonPrimitive.content)
        assertEquals("a (2).tif", again.name, "a name already there gets a number")

        val renamed = File(done(FileActions.RENAME, """{"path": ${json(again)}, "name": "b.tif"}""").getValue("path").jsonPrimitive.content)
        assertEquals("b.tif", renamed.name)
        assertEquals(FileActions.EXISTS, failed(FileActions.RENAME, """{"path": ${json(renamed)}, "name": "a.tif"}"""))
        val cased = File(done(FileActions.RENAME, """{"path": ${json(renamed)}, "name": "B.tif"}""").getValue("path").jsonPrimitive.content)
        assertEquals(listOf("a.tif", "B.tif"), made.list()!!.sortedBy { it.lowercase() }, "a change of case alone is a rename")

        val moved = File(done(FileActions.MOVE, """{"path": ${json(tif)}, "to": ${json(geocrew)}}""").getValue("path").jsonPrimitive.content)
        assertFalse(tif.exists())
        assertEquals(File(geocrew, "a.tif"), moved)
        assertEquals(FileActions.INSIDE, failed(FileActions.MOVE, """{"path": ${json(made)}, "to": ${json(made)}}"""), "not into itself")

        done(FileActions.DELETE, """{"path": ${json(made)}}""")
        assertFalse(made.exists(), "a folder goes with what is in it")
        assertFalse(cased.exists())
    }

    private fun project(name: String, into: File = geocrew): File = File(into, name).apply {
        mkdirs()
        File(this, "$name.gpkg").writeText("data of $name")
        File(this, "$name.gpkg-wal").writeText("last edits of $name")
        File(this, "$name.gpkg-shm").writeText("index")
        File(this, "snapshots").mkdir()
        File(this, "snapshots/2026-12-01.gpkg").writeText("kept")
    }

    // What is in a folder, by path from it, with what the files say.
    private fun inside(folder: File) = folder.walk().filter { it.isFile }.associate { it.relativeTo(folder).path to it.readText() }.toSortedMap().toMap()

    @Test
    fun aRenamedProjectKeepsItsFile() {
        val project = project("北坡")
        File(project, "北坡说明.txt").writeText("notes")
        done(FileActions.RENAME, """{"path": ${json(project)}, "name": "南坡"}""")
        val now = File(geocrew, "南坡")
        assertFalse(project.exists())
        assertEquals(
            mapOf(
                "snapshots/2026-12-01.gpkg" to "kept", "北坡说明.txt" to "notes", "南坡.gpkg" to "data of 北坡",
                "南坡.gpkg-shm" to "index", "南坡.gpkg-wal" to "last edits of 北坡",
            ).toSortedMap().toMap(),
            inside(now), "the file goes by its folder's name, with its last edits; nothing else is touched",
        )
        assertEquals(listOf(File(project, "北坡.gpkg") to File(now, "南坡.gpkg")), told.toList(), "for its unsaved edits to follow")

        // Letters of another case only.
        val latin = project("north")
        done(FileActions.RENAME, """{"path": ${json(latin)}, "name": "North"}""")
        assertEquals("data of north", File(geocrew, "North/North.gpkg").readText())
        assertEquals("last edits of north", File(geocrew, "North/North.gpkg-wal").readText())
    }

    @Test
    fun aProjectsFileIsNeverWrittenOver() {
        val project = project("甲")
        File(project, "乙.gpkg").writeText("another")
        val before = inside(project)
        assertEquals(FileActions.EXISTS, failed(FileActions.RENAME, """{"path": ${json(project)}, "name": "乙"}"""))
        assertEquals(before, inside(project), "all as it was")
        assertFalse(File(geocrew, "乙").exists())
        // A log left behind by a file that is gone would be played into the one that takes its name.
        File(project, "乙.gpkg").delete()
        File(project, "乙.gpkg-wal").writeText("of another")
        assertEquals(FileActions.EXISTS, failed(FileActions.RENAME, """{"path": ${json(project)}, "name": "乙"}"""))
        assertEquals(FileActions.EXISTS, failed(FileActions.RENAME, """{"path": ${json(File(project, "甲.gpkg"))}, "name": "乙.gpkg"}"""))
        assertEquals("data of 甲", File(project, "甲.gpkg").readText())
        assertTrue(told.isEmpty())
    }

    @Test
    fun aRenameStoppedHalfwayIsFinishedByTheSameAgain() {
        // As a phone that went off left it: the file has the new name, its folder the old one.
        val project = project("甲")
        for (end in listOf("", "-wal", "-shm")) assertTrue(File(project, "甲.gpkg$end").renameTo(File(project, "乙.gpkg$end")))
        done(FileActions.RENAME, """{"path": ${json(project)}, "name": "乙"}""")
        assertEquals("data of 甲", File(geocrew, "乙/乙.gpkg").readText())
        // And one renamed by an older version is there again under its old name.
        val old = File(geocrew, "丁").apply { mkdir() }
        File(old, "丙.gpkg").writeText("丙")
        done(FileActions.RENAME, """{"path": ${json(old)}, "name": "丙"}""")
        assertEquals("丙", File(geocrew, "丙/丙.gpkg").readText())
    }

    @Test
    fun aGeoPackageTakesItsLastEditsAlong() {
        val project = project("甲")
        done(FileActions.RENAME, """{"path": ${json(File(project, "甲.gpkg"))}, "name": "乙.gpkg"}""")
        assertEquals(setOf("snapshots/2026-12-01.gpkg", "乙.gpkg", "乙.gpkg-shm", "乙.gpkg-wal"), inside(project).keys)
        assertEquals("last edits of 甲", File(project, "乙.gpkg-wal").readText())
        done(FileActions.MOVE, """{"path": ${json(File(project, "乙.gpkg"))}, "to": ${json(storage)}}""")
        assertEquals("last edits of 甲", File(storage, "乙.gpkg-wal").readText())
        assertEquals(setOf("snapshots/2026-12-01.gpkg"), inside(project).keys)
    }

    @Test
    fun aMovedProjectIsStillOne() {
        val into = File(geocrew, "工程").apply { mkdir() }
        project("甲", into)
        val another = project("甲", storage)
        val moved = File(done(FileActions.MOVE, """{"path": ${json(another)}, "to": ${json(into)}}""").getValue("path").jsonPrimitive.content)
        assertEquals("甲 (2)", moved.name)
        assertEquals("data of 甲", File(moved, "甲 (2).gpkg").readText(), "numbered, and its file as well")
        // Every project in a folder that is moved is told of.
        told.clear()
        val out = File(geocrew, "旧").apply { mkdir() }
        done(FileActions.MOVE, """{"path": ${json(into)}, "to": ${json(out)}}""")
        assertEquals(
            setOf("甲/甲.gpkg", "甲 (2)/甲 (2).gpkg").map { File(into, it) to File(out, "工程/$it") }.toSet(), told.toSet(),
        )
    }

    @Test
    fun theOpenProjectAndTheTopFoldersStay() {
        val project = File(geocrew, "测区一号").apply { mkdir() }
        val gpkg = File(project, "测区一号.gpkg").apply { writeText("gpkg") }
        open = project
        assertEquals(FileActions.BUSY, failed(FileActions.DELETE, """{"path": ${json(gpkg)}}"""))
        assertEquals(FileActions.BUSY, failed(FileActions.RENAME, """{"path": ${json(project)}, "name": "二号"}"""))
        assertEquals(FileActions.PROTECTED, failed(FileActions.DELETE, """{"path": ${json(geocrew)}}"""))
        assertEquals(FileActions.PROTECTED, failed(FileActions.DELETE, """{"path": ${json(storage)}}"""))
        assertEquals(FileActions.BUSY, failed(FileActions.COPY, """{"path": ${json(gpkg)}, "to": ${json(geocrew)}}"""), "its saved edits may be in the -wal file")
        open = null
        assertIs<ActionResult.Done>(run(FileActions.DELETE, """{"path": ${json(project)}}"""))
    }

    @Test
    fun infoCountsWhatAFolderHolds() {
        val folder = File(geocrew, "影像").apply { mkdir() }
        File(folder, "a.tif").writeText("12345")
        File(folder, "子文件夹").mkdir()
        File(folder, "子文件夹/b.tif").writeText("123")
        val info = done(FileActions.INFO, """{"path": ${json(folder)}}""")
        assertEquals(listOf(8L, 2L, 1L), listOf("size", "files", "folders").map { info.getValue(it).jsonPrimitive.content.toLong() })
        assertEquals("folder", info.getValue("kind").jsonPrimitive.content)
        assertEquals(5L, done(FileActions.INFO, """{"path": ${json(File(folder, "a.tif"))}}""").getValue("size").jsonPrimitive.content.toLong())
        assertEquals(FileActions.NOT_FOUND, failed(FileActions.INFO, """{"path": ${json(File(folder, "c.tif"))}}"""))
    }

    @Test
    fun probingGoesThroughTheProbe() {
        val tif = File(storage, "a.tif").apply { writeText("raster") }
        assertEquals(FileActions.FAILED, failed(FileActions.PROBE, """{"path": ${json(tif)}}"""), "no probe given")
        val probing = FileActions(geocrew, top = { storage }, busy = { null }, probe = { f -> buildJsonObject { put("name", f.name) } })
        val read = runBlocking { probing.actions.single { it.spec.id == FileActions.PROBE }.run(Caller.USER, Json.parseToJsonElement("""{"path": ${json(tif)}}""").jsonObject) }
        assertEquals("a.tif", assertIs<ActionResult.Done>(read).output.jsonObject.getValue("name").jsonPrimitive.content)
        assertEquals(FileActions.NOT_FOUND, failed(FileActions.PROBE, """{"path": ${json(File(storage, "b.tif"))}}"""))
    }

    @Test
    fun kindsAndOrder() {
        assertEquals(FileKind.VECTOR, FileKind.of(File("a.GPKG")))
        assertEquals(FileKind.OTHER, FileKind.of(File("a.dbf")), "a Shapefile's parts are not layers")
        assertEquals(FileKind.RASTER, FileKind.of(File("dem.tif")))
        assertTrue(NaturalOrder.compare("D2", "D10") < 0)
        assertTrue(NaturalOrder.compare("D010", "D9") > 0)
        assertTrue(NaturalOrder.compare("a", "B") < 0)
    }
    @Test
    fun zipsAndUnzipsWithChineseNames() {
        val folder = File(geocrew, "导出").apply { mkdir() }
        File(folder, "野外点.shp").writeText("shape")
        File(folder, "野外点.dbf").writeText("table")
        File(folder, "照片").mkdir()
        File(folder, "照片/1.jpg").writeText("jpg")
        val paths = listOf("野外点.shp", "野外点.dbf", "照片").joinToString { json(File(folder, it)) }
        val zip = File(done(FileActions.ZIP, """{"paths": [$paths]}""").getValue("path").jsonPrimitive.content)
        assertEquals(File(folder, "野外点.zip"), zip, "named after the first, beside them")
        assertEquals(File(folder, "野外点 (2).zip").path, done(FileActions.ZIP, """{"paths": [${json(File(folder, "野外点.shp"))}]}""").getValue("path").jsonPrimitive.content)
        val out = File(done(FileActions.UNZIP, """{"path": ${json(zip)}}""").getValue("path").jsonPrimitive.content)
        assertEquals(File(folder, "野外点"), out)
        assertEquals(listOf("shape", "table", "jpg"), listOf("野外点.shp", "野外点.dbf", "照片/1.jpg").map { File(out, it).readText() })
        assertEquals(File(folder, "野外点 (2)").path, done(FileActions.UNZIP, """{"path": ${json(zip)}}""").getValue("path").jsonPrimitive.content, "a folder already there is left alone")
        assertEquals(FileActions.OUTSIDE, failed(FileActions.ZIP, """{"paths": [${json(File(folder, "野外点.shp"))}, ${json(File(folder, "照片/1.jpg"))}]}"""), "all from one folder")
        assertEquals(FileActions.UNREADABLE, failed(FileActions.UNZIP, """{"path": ${json(File(folder, "野外点.shp"))}}"""))
    }

    @Test
    fun unzipsGbkNamesAndNothingOutsideItsFolder() {
        val zip = File(storage, "旧.zip")
        java.util.zip.ZipOutputStream(zip.outputStream(), java.nio.charset.Charset.forName("GBK")).use { out ->
            for ((name, text) in listOf("花岗岩.txt" to "a", "../逃出.txt" to "b", "子/片麻岩.txt" to "c")) {
                out.putNextEntry(java.util.zip.ZipEntry(name))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        val before = storage.list()!!.toSet()
        val unzipped = done(FileActions.UNZIP, """{"path": ${json(zip)}}""")
        val out = File(unzipped.getValue("path").jsonPrimitive.content)
        assertEquals(File(storage, "旧"), out)
        assertEquals("a", File(out, "花岗岩.txt").readText(), "GBK names read as GBK")
        assertEquals("c", File(out, "子/片麻岩.txt").readText())
        assertFalse(File(storage, "逃出.txt").exists(), "nothing written outside")
        assertEquals(1, unzipped.getValue("skipped").jsonPrimitive.content.toInt(), "the entry leading out is counted")
        assertEquals(before + "旧", storage.list()!!.toSet(), "only its own folder is new beside it")
        assertEquals(FileActions.OUTSIDE, failed(FileActions.UNZIP, """{"path": ${json(zip)}}""", Caller.AI), "the AI stays in the GeoCrew folder")
        open = File(geocrew, "工程").apply { mkdir() }
        File(open, "工程.gpkg").writeText("db")
        assertEquals(FileActions.BUSY, failed(FileActions.ZIP, """{"paths": [${json(open!!)}]}"""))
        val inside = File(open, "a.zip").apply { zip.copyTo(this) }
        assertEquals(FileActions.BUSY, failed(FileActions.UNZIP, """{"path": ${json(inside)}}"""))
    }

    // A zip of [entries] (name to bytes), deflated, at [zip].
    private fun zipOf(zip: File, entries: List<Pair<String, ByteArray>>): File {
        java.util.zip.ZipOutputStream(zip.outputStream()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(java.util.zip.ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return zip
    }

    @Test
    fun namesWithBackslashesAreFoldersToo() {
        val zip = zipOf(
            File(storage, "成果.zip"),
            listOf("图层\\空\\" to ByteArray(0), "图层\\点.txt" to "a".toByteArray(), "说明.txt" to "b".toByteArray(), "..\\..\\逃出.txt" to "c".toByteArray()),
        )
        val before = storage.list()!!.toSet()
        val unzipped = done(FileActions.UNZIP, """{"path": ${json(zip)}}""")
        val out = File(unzipped.getValue("path").jsonPrimitive.content)
        assertEquals(setOf("图层", "图层/空", "图层/点.txt", "说明.txt"), out.walkTopDown().drop(1).map { it.relativeTo(out).invariantSeparatorsPath }.toSet())
        assertTrue(File(out, "图层/空").isDirectory)
        assertEquals("a", File(out, "图层/点.txt").readText())
        // One that leads out by backslashes is left out like any other.
        assertEquals(1, unzipped.getValue("skipped").jsonPrimitive.content.toInt())
        assertEquals(before + "成果", storage.list()!!.toSet())
        assertFalse(File(storage.parentFile, "逃出.txt").exists())
    }

    // File actions whose unzipping has [room] bytes to write into and takes [entries] entries at most.
    private fun limited(room: Long, entries: Int = FileActions.UNZIP_MAX_ENTRIES) =
        FileActions(geocrew, top = { storage }, busy = { null }, unzipReserve = 1000, unzipMaxEntries = entries, freeSpace = { 1000 + room })

    private fun unzipWith(actions: FileActions, zip: File): ActionResult = runBlocking {
        actions.actions.single { it.spec.id == FileActions.UNZIP }.run(Caller.USER, Json.parseToJsonElement("""{"path": ${json(zip)}}""").jsonObject)
    }

    @Test
    fun aZipTooLargeForTheRoomOrWithTooManyEntriesIsRefusedWithNothingLeft() {
        val zip = zipOf(File(storage, "大.zip"), listOf("a.bin" to ByteArray(64 * 1024), "b.txt" to "b".toByteArray()))
        val refused = assertIs<ActionResult.Failed>(unzipWith(limited(room = 10_000), zip))
        assertEquals(FileActions.TOO_LARGE, refused.code)
        assertFalse(File(storage, "大").exists(), "no folder left behind")

        val many = zipOf(File(storage, "多.zip"), (1..3).map { "$it.txt" to "x".toByteArray() })
        assertEquals(FileActions.TOO_LARGE, assertIs<ActionResult.Failed>(unzipWith(limited(room = 1_000_000, entries = 2), many)).code)
        assertFalse(File(storage, "多").exists())
        // Within both, it goes.
        assertIs<ActionResult.Done>(unzipWith(limited(room = 1_000_000, entries = 3), many))
        assertEquals("x", File(storage, "多/3.txt").readText())
    }

    @Test
    fun anEntryThatSaysItIsSmallerThanItIsIsStoppedWhileWritten() {
        val zip = zipOf(File(storage, "假.zip"), listOf("小.txt" to "s".toByteArray(), "炸弹.bin" to ByteArray(256 * 1024)))
        // The central directory's uncompressed sizes all made 1 byte: what the zip says is false.
        val bytes = zip.readBytes()
        var i = 0
        while (i < bytes.size - 46) {
            if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() && bytes[i + 2] == 0x01.toByte() && bytes[i + 3] == 0x02.toByte()) {
                bytes[i + 24] = 1
                bytes[i + 25] = 0
                bytes[i + 26] = 0
                bytes[i + 27] = 0
            }
            i++
        }
        zip.writeBytes(bytes)
        assertEquals(1L, java.util.zip.ZipFile(zip).use { z -> z.entries().toList().maxOf { it.size } }, "the zip says 1 byte each")
        val refused = assertIs<ActionResult.Failed>(unzipWith(limited(room = 100_000), zip))
        assertEquals(FileActions.TOO_LARGE, refused.code)
        assertFalse(File(storage, "假").exists(), "the half-written folder is gone")
    }
}
