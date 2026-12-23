package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.asContextElement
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
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.LongWork
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The whole GeoCrew folder moved from the app's own files to the shared storage (ADR 0002). */
@RunWith(AndroidJUnit4::class)
class RelocationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = File(context.filesDir, "GeoCrew-own")
    private val shared = File(context.filesDir, "GeoCrew-shared")
    private val journals = File(context.noBackupFilesDir, "journals-relocation")
    private var free = Long.MAX_VALUE

    // One run of the app, with its projects in one of the two folders.
    private inner class App(root: File) {
        val projects = Projects(root, journals)
        val workspace = Workspace(projects)
        val relocation = Relocation(own, shared, journals, freeSpace = { free })
        var allowed = true
        val registry = ActionRegistry().also { r ->
            workspace.actions.forEach(r::register)
            RasterActions(workspace, root, aside = r) { Probe.inspect(context, it.path) }.actions.forEach(r::register)
            r.register(relocation.action(workspace) { allowed })
        }

        fun run(action: String, params: String = "{}", work: LongWork = LongWork(), caller: Caller = Caller.USER): Outcome =
            runBlocking(LongWork.current.asContextElement(work)) { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }

        fun done(action: String, params: String = "{}"): JsonObject = run(action, params).let { assertIs<Outcome.Done>(it, "$action $params: $it") }.output as? JsonObject ?: JsonObject(emptyMap())

        fun names(): List<String> = (done(Workspace.FEATURES, """{"layer": "点"}""").getValue("features").jsonArray)
            .map { it.jsonObject.getValue("properties").jsonObject.getValue("点名").jsonPrimitive.content }.sorted()
    }

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (dir in listOf(own, shared, journals)) dir.deleteRecursively()
        own.mkdirs()
    }

    private fun point(app: App, name: String) =
        app.done(Editing.ADD, """{"layer": "点", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {"点名": "$name"}}""")

    private fun project(app: App, name: String, saved: String, unsaved: String? = null) {
        app.done(Workspace.CREATE, """{"name": "$name", "language": "zh"}""")
        app.done(Workspace.LAYER_CREATE, """{"name": "点", "template": "field-point", "language": "zh"}""")
        app.done(Editing.START, """{"layer": "点"}""")
        point(app, saved)
        app.done(Editing.SAVE, """{"layer": "点"}""")
        if (unsaved == null) {
            app.done(Workspace.CLOSE)
        } else {
            // The app ends with an edit not saved: only its journal has it.
            point(app, unsaved)
            app.workspace.current!!.close()
        }
    }

    private fun write(file: File, text: String) = file.apply { parentFile!!.mkdirs(); writeText(text) }

    // Every file under [folder] with what it holds, but the databases' side files.
    private fun files(folder: File): Map<String, String> = folder.walkTopDown().filter { it.isFile }
        .associate { it.relativeTo(folder).path to it.readBytes().contentHashCode().toString() }

    // Two projects of the app's own with all that belongs to them, and a shared folder where some of the names are taken.
    private fun fill(): App {
        val before = App(shared)
        project(before, "测区", "早先的")
        write(File(shared, "导出/成果.shp"), "早先的形状")
        write(File(shared, "导入/别的.txt"), "早先的文件")
        val app = App(own)
        project(app, "二号", "二号点")
        project(App(own), "测区", "已保存", unsaved = "没保存")
        write(File(own, "工程/测区/附件/ab/照片.jpg"), "照片".repeat(500_000))
        write(File(own, "导出/成果.shp"), "形状")
        write(File(own, "导出/成果.dbf"), "属性")
        write(File(own, "导入/GPX/一.gpx"), "轨迹")
        write(File(own, "笔记.txt"), "用户自己放的")
        val dem = testRaster(File(own, "导入/高程.tif"))
        app.done(Workspace.OPEN, """{"name": "二号"}""")
        app.done(RasterActions.ADD, """{"path": ${JsonPrimitive(dem.path)}}""")
        app.done(Workspace.CLOSE)
        return app
    }

    private fun testRaster(file: File): File {
        file.parentFile!!.mkdirs()
        org.geocrew.nativelib.GeoCrewNative.run(
            arrayOf(
                "raster", "create", "--overwrite", "--size", "20,20", "--band-count", "1", "--ot", "Int16", "--crs", "EPSG:4326",
                "--bbox", "114.3,30.6,114.32,30.62", "--burn", "120", file.path,
            ),
        )
        return file
    }

    @Test
    fun everythingMovesAndWhatWasThereStays() {
        val app = fill()
        val there = files(shared)
        val here = files(own)
        val times = own.walkTopDown().filter { it.isFile }.associate { it.relativeTo(own).path to it.lastModified() }
        assertEquals(2, (app.done(Relocation.ID).getValue("moved") as JsonPrimitive).content.toInt())

        // Until the app starts again nothing is taken away: neither folder has lost or changed a file.
        assertTrue(app.relocation.copied)
        assertEquals(here, files(own) - ".moved")
        assertEquals(there, files(shared).filterKeys { it in there })
        assertEquals(emptyList(), shared.list()!!.filter { it.startsWith(".mov") })

        val renamed = ArrayList<Pair<String, String>>()
        // A file that came after the copy, and one that changed since, stay where they are.
        write(File(own, "导入/刚收到.gpx"), "新的")
        write(File(own, "笔记.txt"), "用户自己放的，又改了")
        val after = App(shared)
        after.relocation.finish { old, new -> renamed += old to new }
        assertFalse(after.relocation.copied)
        assertEquals(setOf("导入/刚收到.gpx", "笔记.txt", ".nomedia"), files(own).keys)
        assertEquals(listOf("测区" to "测区 2"), renamed)

        // What was in the shared folder is as it was; the rest came along, a Shapefile's parts under one number.
        assertEquals(there, files(shared).filterKeys { it in there })
        assertEquals("形状", File(shared, "导出/成果 2.shp").readText())
        assertEquals("属性", File(shared, "导出/成果 2.dbf").readText())
        assertEquals("轨迹", File(shared, "导入/GPX/一.gpx").readText())
        assertEquals("用户自己放的", File(shared, "笔记.txt").readText())
        assertEquals("照片".repeat(500_000), File(shared, "工程/测区 2/附件/ab/照片.jpg").readText())
        assertEquals(times["导出/成果.shp"], File(shared, "导出/成果 2.shp").lastModified())
        assertEquals(times["工程/二号/二号.gpkg"], File(shared, "工程/二号/二号.gpkg").lastModified())

        assertEquals(listOf("二号", "测区", "测区 2"), after.projects.list())
        after.done(Workspace.OPEN, """{"name": "测区"}""")
        assertEquals(listOf("早先的"), after.names())
        after.done(Workspace.CLOSE)
        // Unsaved edits came along, still unsaved.
        after.done(Workspace.OPEN, """{"name": "测区 2"}""")
        after.done(Editing.START, """{"layer": "点"}""")
        assertEquals(listOf("已保存", "没保存").sorted(), after.names())
        assertEquals(1, after.workspace.current!!.count("点"), "only one is saved")
        after.done(Editing.SAVE, """{"layer": "点"}""")
        after.done(Workspace.CLOSE)
        // The raster is the one that moved.
        after.done(Workspace.OPEN, """{"name": "二号"}""")
        assertEquals(File(shared, "导入/高程.tif").canonicalPath, after.workspace.current!!.rasters.single().file.path)
        assertTrue(after.workspace.current!!.rasters.single().file.isFile)
        after.done(Workspace.CLOSE)
        after.relocation.finish { _, _ -> error("nothing more to do") }
    }

    @Test
    fun withThePermissionGoneAgainWhatIsDoneInTheOldFolderStaysTheProjects() {
        val app = fill()
        app.done(Relocation.ID)
        val copied = files(shared)
        // The app starts without the files permission: on with the old folder.
        val again = App(own)
        again.relocation.stay()
        again.done(Workspace.OPEN, """{"name": "二号"}""")
        again.done(Editing.START, """{"layer": "点"}""")
        point(again, "后来的")
        again.done(Editing.SAVE, """{"layer": "点"}""")
        again.done(Workspace.CLOSE)
        val here = files(own)

        // Nothing there is taken for a copy's original any more, and the copies are still there.
        assertFalse(again.relocation.copied)
        App(shared).relocation.finish { old, new -> error("$old became $new") }
        assertEquals(here, files(own))
        assertEquals(copied, files(shared))
        // One of the copies has been worked on since, by another app.
        val photo = write(File(shared, "工程/测区 2/附件/ab/新的.jpg"), "新")
        // Moved again, the later point comes too, in place of the copy of before.
        assertEquals(2, (App(own).done(Relocation.ID).getValue("moved") as JsonPrimitive).content.toInt())
        val after = App(shared)
        assertEquals(setOf("二号", "测区", "测区 2", "测区 3"), File(shared, "工程").list()!!.toSet())
        assertTrue(photo.isFile, "what was changed there stays")
        assertEquals(setOf("成果.shp", "成果 2.shp", "成果 2.dbf"), File(shared, "导出").list()!!.toSet())
        after.done(Workspace.OPEN, """{"name": "二号"}""")
        assertEquals(listOf("二号点", "后来的"), after.names())
        after.done(Workspace.CLOSE)
    }

    /** Stopped at any look, out of room, not allowed or with a project open: both folders and the unsaved edits are as they were, and it works the next time. */
    @Test
    fun notDoneItLeavesBothFoldersAsTheyWere() {
        val app = fill()
        val before = listOf(files(own), files(shared), files(journals))
        fun same(what: String) {
            assertEquals(before, listOf(files(own), files(shared), files(journals)), what)
            assertEquals(emptyList(), shared.list()!!.filter { it.startsWith(".mov") }, what)
            assertFalse(app.relocation.copied, what)
        }
        fun code(o: Outcome) = assertIs<Outcome.Failed>(o).code

        free = 100_000_000L
        assertEquals(Relocation.NO_SPACE, code(app.run(Relocation.ID)))
        free = Long.MAX_VALUE
        same("no room")
        app.allowed = false
        assertEquals(Relocation.NO_ACCESS, code(app.run(Relocation.ID)))
        app.allowed = true
        same("not allowed")
        assertIs<Outcome.Denied>(app.run(Relocation.ID, caller = Caller.AI))
        same("the AI may not")
        app.done(Workspace.OPEN, """{"name": "二号"}""")
        assertEquals(Relocation.PROJECT_OPEN, code(app.run(Relocation.ID)))
        app.done(Workspace.CLOSE)

        class StopsAt(private val at: Int) : LongWork() {
            var looks = 0

            override fun stopping() = ++looks >= at
        }
        val again = listOf(files(own), files(shared), files(journals))
        var at = 1
        while (true) {
            val work = StopsAt(at)
            val stopped = runCatching { app.run(Relocation.ID, work = work) }
            if (stopped.isSuccess) break
            assertIs<LongWork.Stopped>(stopped.exceptionOrNull())
            assertEquals(again, listOf(files(own), files(shared), files(journals)), "stopped at look $at")
            assertFalse(app.relocation.copied)
            at += 3
        }
        assertTrue(at > 10, "it looks often")
        assertTrue(app.relocation.copied)
    }

    /** The app ended in the middle of copying: what is left over goes, and the next copy is whole. */
    @Test
    fun aCopyCutShortIsClearedAway() {
        val app = fill()
        write(File(shared, ".moving/工程/二号/二号.gpkg"), "半个")
        app.done(Relocation.ID)
        val after = App(shared)
        after.relocation.finish()
        assertNotEquals("半个", File(shared, "工程/二号/二号.gpkg").readText(Charsets.ISO_8859_1).take(2))
        after.done(Workspace.OPEN, """{"name": "二号"}""")
        assertEquals(listOf("二号点"), after.names())
    }

    /** With nothing in the app's own folder there is nothing to copy, and the shared one is used from then on. */
    @Test
    fun anEmptyFolderMovesToo() {
        val app = App(own)
        assertEquals("0", (app.done(Relocation.ID).getValue("moved") as JsonPrimitive).content)
        assertTrue(app.relocation.copied)
        app.relocation.finish()
        assertEquals(emptyList(), App(shared).projects.list())
        assertFailsWith<IllegalArgumentException> { Projects(shared, journals).open("二号") }
    }
}
