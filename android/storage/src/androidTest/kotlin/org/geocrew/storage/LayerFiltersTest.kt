package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The saved features a layer's filter lets through (ADR 0007), as the analysis tools and an export take them.
@RunWith(AndroidJUnit4::class)
class LayerFiltersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-filters")
    private val journals = File(context.noBackupFilesDir, "journals-filters")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply { workspace.actions.forEach(::register) }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output?.jsonObject ?: JsonObject(emptyMap())

    private fun filter(expression: String) = done(run(Workspace.LAYER_FILTER, """{"layer": "$LAYER", "filter": ${JsonPrimitive(expression)}}"""))

    private fun saved(): List<String> = LayerFilters.saved(workspace.current!!, LAYER).map { it.properties.getValue("点名").jsonPrimitive.content }.sorted()

    private fun edit(vararg rows: String) {
        run(Editing.START, """{"layer": "$LAYER"}""")
        for (row in rows) done(run(Editing.ADD, """{"layer": "$LAYER", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": {$row}}"""))
    }

    @Test
    fun theSavedFeaturesAFilterLetsThroughAreGivenAndABrokenFilterIsRefused() {
        run(Workspace.CREATE, """{"name": "取筛选后的", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}""")
        // Names a query has to quote: a quote in one, Chinese in the other.
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "Au \"ppm\"", "type": "string"}""")
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "深度", "type": "real"}""")
        assertEquals(emptyList(), saved(), "an empty layer")
        // Untidy on purpose: text that is no number, an empty value, a missing one.
        edit(
            """"点名": "D001", "Au \"ppm\"": "3.5", "深度": 12.5""", """"点名": "D002", "Au \"ppm\"": "<0.05", "深度": 0.0001""",
            """"点名": "D003", "Au \"ppm\"": """"", """"点名": "D004", "深度": 7""",
        )
        run(Editing.SAVE_ALL)
        assertEquals(listOf("D001", "D002", "D003", "D004"), saved(), "no filter: all of them")
        filter("\"Au \"\"ppm\"\"\" = '<0.05'")
        assertEquals(listOf("D002"), saved())
        filter("\"深度\" > 1")
        assertEquals(listOf("D001", "D004"), saved())
        // Edits not saved are not among them, though the map shows them.
        edit(""""点名": "D005", "深度": 99""")
        assertEquals(listOf("D001", "D004"), saved())
        run(Editing.SAVE_ALL)
        assertEquals(listOf("D001", "D004", "D005"), saved())
        filter("\"深度\" > 1000")
        assertEquals(emptyList(), saved(), "it lets nothing through")

        // The field is renamed under the filter, by hand as an older version left it. SQLite takes "深度" for a piece of text now
        // and would let everything through (a text is over any number): refused, naming the layer.
        val project = workspace.current!!
        project.renameField(LAYER, "深度", "埋深")
        run(Workspace.CLOSE)
        run(Workspace.OPEN, """{"name": "取筛选后的"}""")
        project(workspace.current!!, "\"深度\" > 1000")
        assertEquals(LAYER, assertFailsWith<BadFilter> { saved() }.layer)
        // The map shows everything, and says that the filter cannot be used.
        val map = done(run(Workspace.FEATURES, """{"layer": "$LAYER", "filtered": true}"""))
        assertEquals(5, map.getValue("features").jsonArray.size)
        assertEquals("true", map.getValue("filter_broken").jsonPrimitive.content)
        filter("")
        assertEquals(5, saved().size, "cleared, it works again")
    }

    // How many features the filter lets through, for the tools' forms; and an export refused while there is no telling.
    @Test
    fun aLayerSaysHowManyItsFilterLetsThroughAndABrokenFilterExportsNothing() {
        run(Workspace.CREATE, """{"name": "筛选后几个", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "没有筛选", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "深度", "type": "real"}""")
        edit(""""点名": "D001", "深度": 12.5""", """"点名": "D002", "深度": 0.0001""", """"点名": "D003"""")
        run(Editing.SAVE_ALL)
        fun said(): Triple<String?, String?, String?> = done(run(Workspace.LAYER_INFO, """{"layer": "$LAYER"}""")).let { o ->
            fun text(key: String) = (o[key] as? JsonPrimitive)?.content
            Triple(text("count"), text("filtered"), text("filter_broken"))
        }
        assertEquals(Triple("3", null, null), said(), "no filter")
        filter("\"深度\" > 1")
        assertEquals(Triple("3", "1", null), said())
        // As edited: one more over 1, not saved yet.
        edit(""""点名": "D004", "深度": 2""")
        assertEquals(Triple("4", "2", null), said())
        run(Editing.SAVE_ALL)
        assertEquals(Triple("4", "2", null), said())
        filter("\"深度\" > 1000")
        assertEquals(Triple("4", "0", null), said())

        project(workspace.current!!, "\"原来的字段\" > 1")
        assertEquals(Triple("4", null, "true"), said())
        val before = File(root, "导出").list().orEmpty().toList()
        for (params in listOf("""{"format": "geojson", "layer": "$LAYER"}""", """{"format": "gpkg"}""", """{"format": "kml", "view": [114, 30, 115, 31]}""", """{"format": "csv", "layer": "$LAYER", "fids": [1]}""")) {
            assertEquals(Workspace.BAD_FILTER, assertIs<Outcome.Failed>(run(Workspace.EXPORT, params), params).code)
        }
        assertEquals(before, File(root, "导出").list().orEmpty().toList(), "no file")
        done(run(Workspace.EXPORT, """{"format": "geojson", "layer": "没有筛选"}"""))
    }

    // Puts [expression] in [project] as the filter of the layer, with nothing checked.
    private fun project(project: Project, expression: String) {
        val id = project.layers.single { it.name == LAYER }.id
        project.data { ds -> ds.sql("UPDATE ${org.geocrew.core.project.ProjectFormat.FILTER_TABLE} SET expression = ${org.geocrew.core.project.ProjectFormat.quote(expression)} WHERE layer_id = '$id'") }
    }

    private companion object {
        const val LAYER = "样品, 第二批"
    }
}
