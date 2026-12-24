package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.Caller
import org.geocrew.core.edit.EditBuffer
import org.geocrew.core.edit.FieldType
import org.geocrew.core.files.FileActions
import org.geocrew.core.project.LayerTemplate
import org.geocrew.core.project.TemplateField
import org.geocrew.core.project.Templates
import org.geocrew.nativelib.VectorDataset
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Projects in a GeoCrew folder, the way ADR 0004 lays them out.
@RunWith(AndroidJUnit4::class)
class ProjectsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew")
    private val journals = File(context.noBackupFilesDir, "journals-test")
    private val projects = Projects(root, journals)

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
    }

    private fun sql(project: String, statement: String): List<JsonObject> {
        val path = File(root, "工程/$project/$project.gpkg").path
        return VectorDataset.open(path, update = true).use { ds ->
            Json.parseToJsonElement(ds.sql(statement)).jsonArray.map { it.jsonObject.getValue("properties").jsonObject }
        }
    }

    @Test
    fun aNewProjectHasTheLayoutAndTheTemplates() {
        projects.create("测区一号", listOf(Templates.FIELD_POINT), "zh").use { p ->
            assertEquals(listOf("野外点"), p.layers.map { it.name })
            assertEquals("field-point", p.layers.single().template)
            UUID.fromString(p.id)
            assertTrue(p.attachments.isDirectory)
            val info = Json.parseToJsonElement(VectorDataset.open(File(p.folder, "测区一号.gpkg").path).use { it.layerInfo("野外点") }).jsonObject
            assertEquals("EPSG:4490", info.getValue("srs").jsonPrimitive.content)
            assertEquals(Templates.FIELD_POINT.fields.map { it.name("zh") }, info.getValue("fields").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content })
        }
        assertTrue(File(root, ".nomedia").exists())
        assertEquals(listOf("测区一号"), projects.list())
        val ids = sql("测区一号", "SELECT column_name, id FROM geocrew_fields WHERE table_name = '野外点'")
        assertEquals(Templates.FIELD_POINT.fields.size, ids.map { (it["id"] as JsonPrimitive).content }.toSet().size, "every field has its own id")
        val version = sql("测区一号", "SELECT value FROM geocrew_project WHERE key = 'format_version'").single()["value"]
        assertEquals(JsonPrimitive("1"), version)
    }

    // A team's layers may give a field the same id (protocol v1 7.2): an id is its layer's own, in a project made before too.
    @Test
    fun sharedLayersMayGiveTheirFieldsTheSameIdsInAnOlderProjectToo() {
        projects.create("旧", listOf(Templates.FIELD_POINT), "zh").close()
        // As projects made before 2026-11-28 have it: an id unique among all layers.
        sql("旧", "CREATE TABLE f_old (table_name TEXT NOT NULL, column_name TEXT NOT NULL, id TEXT NOT NULL UNIQUE, PRIMARY KEY (table_name, column_name))")
        sql("旧", "INSERT INTO f_old SELECT table_name, column_name, id FROM geocrew_fields")
        sql("旧", "DROP TABLE geocrew_fields")
        sql("旧", "ALTER TABLE f_old RENAME TO geocrew_fields")
        val before = sql("旧", "SELECT column_name, id FROM geocrew_fields").size
        projects.open("旧").use { p ->
            p.createSharedLayer("L1", "队1", "POINT", "EPSG:4490", listOf(Triple("f1", "点名", FieldType.STRING)))
            p.createSharedLayer("L2", "队2", "POINT", "EPSG:4490", listOf(Triple("f1", "点名", FieldType.STRING)))
            assertEquals(mapOf("点名" to "f1"), p.fieldIds("队1"))
            assertEquals(mapOf("点名" to "f1"), p.fieldIds("队2"))
        }
        assertEquals(before + 2, sql("旧", "SELECT column_name, id FROM geocrew_fields").size, "the fields it had are kept")
    }

    // The user makes the layers, the first when placing the first point.
    @Test
    fun aNewProjectStartsEmptyAndGetsLayersWhileOpen() {
        projects.create("空", language = "zh").use { p ->
            assertEquals(emptyList(), p.layers)
            val made = p.createLayer("野外点", Templates.FIELD_POINT, "zh")
            assertEquals("POINT" to "EPSG:4490", made.geometry to made.srs)
            assertEquals(listOf("点名", "描述"), p.target("野外点").store.fields.map { it.name })
            // Unsaved edits in one layer carry on while another is made.
            val target = p.target("野外点")
            val buffer = EditBuffer(target.store, target.journal)
            buffer.add(null)
            p.createLayer("泉点", Templates.FIELD_POINT, "zh")
            buffer.save()
            assertFailsWith<IllegalArgumentException>("taken") { p.createLayer("野外点", Templates.FIELD_POINT, "zh") }
            p.createLayer("A", Templates.FIELD_POINT, "en")
            assertFailsWith<IllegalArgumentException>("taken, in another case") { p.createLayer("a", Templates.FIELD_POINT, "en") }
            assertFailsWith<IllegalArgumentException>("GeoPackage's own") { p.createLayer("gpkg_contents2", Templates.FIELD_POINT, "zh") }
            assertFailsWith<IllegalArgumentException>("spaces at an end") { p.createLayer(" 路线", Templates.FIELD_POINT, "zh") }
        }
        projects.open("空").use { p ->
            assertEquals(listOf("野外点", "泉点", "A"), p.layers.map { it.name })
            assertEquals(1, p.target("野外点").store.features().size)
        }
    }

    @Test
    fun layerAndFieldNamesFollowTheLanguage() {
        projects.create("English", listOf(Templates.FIELD_POINT)).use { p ->
            assertEquals(listOf("Field points"), p.layers.map { it.name })
            assertEquals(listOf("Name", "Description"), p.target("Field points").store.fields.map { it.name })
        }
    }

    @Test
    fun aProjectLayerIsEditedTheQgisWay() {
        projects.create("编辑", listOf(Templates.FIELD_POINT), "zh").use { p ->
            val target = p.target("野外点")
            val buffer = EditBuffer(target.store, target.journal)
            buffer.add(
                Json.parseToJsonElement("""{"type": "Point", "coordinates": [114.305, 30.5928]}""").jsonObject,
                Json.parseToJsonElement("""{"点名": "D001", "描述": "泉水出露"}""").jsonObject,
            )
            assertTrue(journals.walkTopDown().any { it.name == "${p.layers.single().id}.jsonl" }, "the journal is in the app's own files")
            buffer.save()
        }
        projects.open("编辑").use { p ->
            val saved = p.target("野外点").store.features().single()
            assertEquals(JsonPrimitive("D001"), saved.properties["点名"])
            assertEquals(JsonPrimitive("泉水出露"), saved.properties["描述"])
        }
        assertFailsWith<IllegalArgumentException> { projects.open("编辑").use { it.target("路线") } }
    }

    @Test
    fun countsAreOfTheRowsThemselves() {
        projects.create("计数", listOf(Templates.FIELD_POINT), "zh").use { p ->
            val target = p.target("野外点")
            EditBuffer(target.store, target.journal).apply {
                add(null)
                add(null)
                save()
            }
        }
        // As an app stopped without warning can leave it.
        sql("计数", "UPDATE gpkg_ogr_contents SET feature_count = 7")
        assertEquals(JsonPrimitive(7), sql("计数", "SELECT feature_count FROM gpkg_ogr_contents").single()["feature_count"])
        assertEquals(2L, projects.summary("计数")!!.features)
        projects.open("计数").use { assertEquals(2L, it.count("野外点")) }
    }

    @Test
    fun aCopiedProjectHasItsOwnJournal() {
        projects.create("原件", listOf(Templates.FIELD_POINT), "zh").use { p ->
            val target = p.target("野外点")
            EditBuffer(target.store, target.journal).add(null) // unsaved when the app is killed
        }
        File(root, "工程/原件").copyRecursively(File(root, "工程/副本"))
        File(root, "工程/副本/原件.gpkg").renameTo(File(root, "工程/副本/副本.gpkg"))
        projects.open("副本").use { copy ->
            val target = copy.target("野外点")
            assertEquals(org.geocrew.core.edit.Recovery.NOTHING, EditBuffer(target.store, target.journal).recover())
        }
        projects.open("原件").use { p ->
            val target = p.target("野外点")
            assertEquals(org.geocrew.core.edit.Recovery.RESTORED, EditBuffer(target.store, target.journal).recover())
        }
    }

    @Test
    fun aProjectRenamedAmongTheFilesIsStillThereWithItsUnsavedEdits() {
        projects.create("旧名", listOf(Templates.FIELD_POINT), "zh").use { p ->
            val target = p.target("野外点")
            EditBuffer(target.store, target.journal).add(null) // unsaved when the app is killed
        }
        val files = FileActions(root, top = { root }, busy = { null }, renamed = projects::renamed)
        val done = runBlocking {
            files.actions.single { it.spec.id == FileActions.RENAME }.run(Caller.USER, buildJsonObject { put("path", File(root, "工程/旧名").path); put("name", "新名") })
        }
        assertTrue(done is ActionResult.Done, "$done")
        assertEquals(listOf("新名"), projects.list())
        projects.open("新名").use { p ->
            val target = p.target("野外点")
            assertEquals(org.geocrew.core.edit.Recovery.RESTORED, EditBuffer(target.store, target.journal).recover())
        }
    }

    @Test
    fun badNamesAndDuplicatesAreRefused() {
        assertFailsWith<IllegalArgumentException> { projects.create("a/b", language = "zh") }
        projects.create("测区", language = "zh").close()
        assertFailsWith<IllegalArgumentException> { projects.create("测区", language = "zh") }
        assertFailsWith<IllegalArgumentException> { projects.open("没有") }
    }

    @Test
    fun aFailedCreationLeavesNothing() {
        val broken = LayerTemplate("x", mapOf("en" to "坏"), "POINT", "EPSG:4490", listOf(TemplateField("x", FieldType.OTHER, mapOf("en" to "附件"), "cannot be made")))
        assertFailsWith<IllegalArgumentException> { projects.create("半成品", listOf(broken)) }
        assertFalse(File(root, "工程/半成品").exists())
        assertEquals(emptyList(), projects.list())
    }

    @Test
    fun aNewerOrForeignFileIsNotOpened() {
        projects.create("新版", language = "zh").close()
        sql("新版", "UPDATE geocrew_project SET value = '99' WHERE key = 'format_version'")
        val newer = assertFailsWith<IllegalStateException> { projects.open("新版") }
        assertTrue(newer.message!!.contains("newer"), newer.message)

        val foreign = File(root, "工程/别人的/别人的.gpkg").apply { parentFile!!.mkdirs() }
        VectorDataset.create(foreign.path).close()
        assertFailsWith<RuntimeException> { projects.open("别人的") }

        val damaged = File(root, "工程/坏的/坏的.gpkg").apply { parentFile!!.mkdirs(); writeText("not a database") }
        assertFailsWith<RuntimeException> { projects.open("坏的") }
        assertTrue(damaged.exists(), "a file that does not open is left as it is")
    }
}
