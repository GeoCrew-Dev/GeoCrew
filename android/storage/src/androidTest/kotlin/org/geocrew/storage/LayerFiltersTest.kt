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

    /** The next point's name comes after every one of the layer's, by the rule for those on the map ([org.geocrew.core.project.PointNumbers]), however untidy. */
    @Test
    fun theNextNameComesAfterThoseTheFilterLeavesOutToo() {
        run(Workspace.CREATE, """{"name": "接着编号", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}""")
        fun next() = done(run(Workspace.NEXT_NAME, """{"layer": "$LAYER", "field": "点名"}""")).getValue("name").jsonPrimitive.content
        assertEquals("D001", next(), "an empty layer")
        val names = listOf("D9", "D0010", "d500", "D12a", "D 77", "", "露头3", "D", "D99999999999999999999", "D-5", "D7.5")
        edit(*names.map { """"点名": "$it"""" }.toTypedArray(), """"描述": "没有名字"""")
        val by = org.geocrew.core.project.PointNumbers.next(names)
        assertEquals("D0011", by)
        assertEquals(by, next(), "not saved yet")
        run(Editing.SAVE_ALL)
        assertEquals(by, next(), "saved")
        filter("\"点名\" = 'D9'")
        assertEquals(by, next(), "whatever the filter")
        // The highest renamed and not saved: its number is free again.
        run(Editing.VALUES, """{"layer": "$LAYER", "fid": 2, "values": {"点名": "D3"}}""")
        assertEquals("D010", next())
        assertIs<Outcome.Failed>(run(Workspace.NEXT_NAME, """{"layer": "$LAYER", "field": "没有这个"}"""))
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
        // What the attribute table counts, shown and hidden, is the same; a project's card has all of them.
        val table = done(run(Workspace.FEATURES, """{"layer": "$LAYER", "filtered": true}"""))
        assertEquals(0 to 4, table.getValue("features").jsonArray.size to table.getValue("hidden").jsonPrimitive.content.toInt())
        val card = done(run(Workspace.LIST)).getValue("projects").jsonArray.map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "筛选后几个" }
        assertEquals("4", card.getValue("features").jsonPrimitive.content)

        project(workspace.current!!, "\"原来的字段\" > 1")
        assertEquals(Triple("4", null, "true"), said())
        val before = File(root, "导出").list().orEmpty().toList()
        for (params in listOf("""{"format": "geojson", "layer": "$LAYER"}""", """{"format": "gpkg"}""", """{"format": "kml", "view": [114, 30, 115, 31]}""", """{"format": "csv", "layer": "$LAYER", "fids": [1]}""")) {
            assertEquals(Workspace.BAD_FILTER, assertIs<Outcome.Failed>(run(Workspace.EXPORT, params), params).code)
        }
        assertEquals(before, File(root, "导出").list().orEmpty().toList(), "no file")
        done(run(Workspace.EXPORT, """{"format": "geojson", "layer": "没有筛选"}"""))
    }

    // A project of one layer with points of 深度 12.5 (灰岩), 0.0001 (a word that is the field's name) and none, saved.
    private fun rocks(name: String) {
        run(Workspace.CREATE, """{"name": "$name", "language": "zh"}""")
        run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "深度", "type": "real"}""")
        run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "岩性", "type": "string"}""")
        edit(""""点名": "D001", "深度": 12.5, "岩性": "灰岩"""", """"点名": "D002", "深度": 0.0001, "岩性": "\"深度\""""", """"点名": "D003", "岩性": "灰岩"""")
        done(run(Editing.SAVE_ALL))
    }

    private fun now() = LayerFilters.of(workspace.current!!, LAYER)

    private fun rename(from: String, to: String) = run(Workspace.FIELD_RENAME, """{"layer": "$LAYER", "field": ${JsonPrimitive(from)}, "to": ${JsonPrimitive(to)}}""")

    @Test
    fun aRenamedFieldIsRenamedInTheFilterAndBack() {
        rocks("改名带筛选")
        filter("\"深度\" > 1 OR \"岩性\" = '\"深度\"'")
        assertEquals(listOf("D001", "D002"), saved())
        // A name to quote; the text that looks like the name stays, and nothing is left to look at.
        assertEquals(null, done(rename("深度", "埋\"深"))["filters_unsure"])
        assertEquals("\"埋\"\"深\" > 1 OR \"岩性\" = '\"深度\"'", now())
        assertEquals(listOf("D001", "D002"), saved())
        done(rename("埋\"深", "深度"))
        assertEquals("\"深度\" > 1 OR \"岩性\" = '\"深度\"'", now(), "called what it was, the filter is what it was")
        // One without quotes is said, and left as it is.
        filter("深度 > 1 AND \"深度\" < 100")
        assertEquals(listOf("D001"), saved())
        assertEquals(LAYER, done(rename("深度", "埋深")).getValue("filters_unsure").jsonArray.single().jsonPrimitive.content)
        assertEquals("深度 > 1 AND \"埋深\" < 100", now())
        assertFailsWith<BadFilter> { saved() }
        // A field the filter does not use.
        filter("\"埋深\" > 1")
        assertEquals(null, done(rename("岩性", "岩石"))["filters_unsure"])
        assertEquals("\"埋深\" > 1", now())
        // Refused: the layer has a field of that name.
        assertIs<Outcome.Failed>(rename("埋深", "岩石"))
        assertEquals("\"埋深\" > 1", now())
        assertEquals(listOf("D001"), saved())
    }

    @Test
    fun aRenameThatFailsLeavesTheFilterAsItWas() {
        rocks("改名失败")
        filter("\"深度\" > 1")
        // The last thing a rename writes is the filter: made to fail once it is written.
        val table = org.geocrew.core.project.ProjectFormat.FILTER_TABLE
        workspace.current!!.data { ds -> ds.sql("CREATE TRIGGER no_more AFTER UPDATE ON $table BEGIN SELECT RAISE(ABORT, 'stop'); END") }
        assertIs<Outcome.Failed>(rename("深度", "埋深"))
        workspace.current!!.data { ds -> ds.sql("DROP TRIGGER no_more") }
        assertEquals("\"深度\" > 1", now())
        assertEquals(true, "深度" in workspace.current!!.fieldNames(LAYER))
        assertEquals(listOf("D001"), saved())
        done(rename("深度", "埋深"))
        assertEquals("\"埋深\" > 1", now())
        assertEquals(listOf("D001"), saved())
    }

    @Test
    fun aDeletedFieldTakesTheFilterThatUsedItWithItAndNoOther() {
        rocks("删字段带筛选")
        run(Workspace.LAYER_CREATE, """{"name": "另一层", "language": "zh"}""")
        run(Workspace.FIELD_ADD, """{"layer": "另一层", "name": "深度", "type": "real"}""")
        done(run(Workspace.LAYER_FILTER, """{"layer": "另一层", "filter": "\"深度\" > 5"}"""))
        fun delete(field: String) = done(run(Workspace.FIELD_DELETE, """{"layer": "$LAYER", "field": "$field"}"""))
        filter("\"岩性\" = '\"深度\"'") // the name in a text only
        assertEquals(null, delete("深度")["filters_cleared"])
        assertEquals(listOf("D002"), saved())
        assertEquals(LAYER, delete("岩性").getValue("filters_cleared").jsonArray.single().jsonPrimitive.content)
        assertEquals(null, now())
        assertEquals(listOf("D001", "D002", "D003"), saved(), "no feature goes with it")
        assertEquals("\"深度\" > 5", LayerFilters.of(workspace.current!!, "另一层"), "another layer's filter stays")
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
