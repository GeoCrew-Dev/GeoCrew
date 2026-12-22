package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// The values of a field and how many features have each, for a style that colours by them: counted by the query, and
// from the edits while there are some. Each is checked against a count over the features as the map reads them.
@RunWith(AndroidJUnit4::class)
class FieldValuesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-values")
    private val journals = File(context.noBackupFilesDir, "journals-values")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        start(Workspace(Projects(root, journals)))
    }

    private fun start(w: Workspace) {
        workspace = w
        registry = ActionRegistry().apply { w.actions.forEach(::register) }
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun values(field: String): Pair<List<Pair<String, Long>>, Long> {
        val out = done(run(Workspace.FIELD_VALUES, """{"layer": "$LAYER", "field": ${JsonPrimitive(field)}}"""))
        return out.getValue("values").jsonArray.map { v -> v.jsonObject.let { it.getValue("value").jsonPrimitive.content to it.getValue("count").jsonPrimitive.long } } to
            out.getValue("distinct").jsonPrimitive.long
    }

    // The same by reading every feature as the map has it, one at a time.
    private fun counted(field: String): Map<String, Long> {
        val counts = HashMap<String, Long>()
        for (f in done(run(Workspace.FEATURES, """{"layer": "$LAYER"}""")).getValue("features").jsonArray) {
            val v = f.jsonObject.getValue("properties").jsonObject[field]
            if (v == null || v is JsonNull || v.jsonPrimitive.content.isBlank()) continue
            counts.merge(v.jsonPrimitive.content, 1L, Long::plus)
        }
        return counts
    }

    private fun check(field: String, why: String) {
        val all = counted(field)
        val (listed, distinct) = values(field)
        assertEquals(all.size.toLong(), distinct, "$why: $field")
        assertEquals(minOf(all.size, 101), listed.size, "$why: $field")
        for ((value, n) in listed) assertEquals(all[value], n, "$why: $field = $value")
        assertEquals(all.values.sortedDescending().take(101), listed.map { it.second }, "$why: $field, the commonest first")
    }

    @Test
    fun eachValueIsCountedOnceSavedOrNot() {
        done(run(Workspace.CREATE, """{"name": "取值", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "$LAYER", "language": "zh"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "岩 \"性\"", "type": "string"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "深度", "type": "real"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "倾角", "type": "integer"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$LAYER", "name": "日期", "type": "date"}"""))
        assertEquals(emptyList<Pair<String, Long>>() to 0L, values("深度"), "an empty layer")
        val fields = listOf("岩 \"性\"", "深度", "倾角", "日期")
        run(Editing.START, """{"layer": "$LAYER"}""")
        // Untidy on purpose: blanks of several kinds, words that differ in case or by a quote, numbers that differ little,
        // more than 101 values in one field, and dates.
        val random = Random(20261222)
        val rocks = listOf("灰岩", "砂岩", "Sandstone", "sandstone", "it's", "\"灰岩\"", " ", "", "\u3000", "\t", "<0.05", "012", "12", "12.0") + List(150) { "层$it" }
        val depths = listOf("0", "-0.5", "0.1", "0.30000000000000004", "1e-7", "12", "12.5", "123456789.125", "null")
        fun row() = """{"岩 \"性\"": ${JsonPrimitive(rocks[minOf(random.nextInt(rocks.size), random.nextInt(rocks.size))])}, "深度": ${depths.random(random)},
            "倾角": ${random.nextInt(-3, 90)}, "日期": "2026-12-${10 + random.nextInt(15)}"}"""
        val fids = List(400) {
            done(run(Editing.ADD, """{"layer": "$LAYER", "geometry": {"type": "Point", "coordinates": [114.3, 30.6]}, "properties": ${if (it % 50 == 7) "{}" else row()}}"""))
        }.size
        assertEquals(400, fids)
        for (f in fields) check(f, "nothing saved yet")
        done(run(Editing.SAVE_ALL))
        for (f in fields) check(f, "saved")
        val saved = fields.associateWith(::values)
        // A filter does not count: a style colours the features it hides too, as they show again without it.
        done(run(Workspace.LAYER_FILTER, """{"layer": "$LAYER", "filter": "\"深度\" > 1000"}"""))
        assertEquals(saved, fields.associateWith(::values))
        // Changed, deleted and added, not saved: as the map shows them now.
        val ids = workspace.current!!.target(LAYER).store.features().map { it.fid }.shuffled(random)
        for (fid in ids.take(40)) done(run(Editing.VALUES, """{"layer": "$LAYER", "fid": $fid, "values": ${row()}}"""))
        for (fid in ids.drop(40).take(30)) done(run(Editing.DELETE, """{"layer": "$LAYER", "fid": $fid}"""))
        done(run(Editing.ADD, """{"layer": "$LAYER", "properties": {"岩 \"性\"": "刚加的", "深度": 0.1}}"""))
        for (f in fields) check(f, "edited")
        done(run(Editing.SAVE_ALL))
        for (f in fields) check(f, "saved again")
        assertIs<Outcome.Failed>(run(Workspace.FIELD_VALUES, """{"layer": "$LAYER", "field": "没有的"}"""))
        done(run(Workspace.CLOSE))

        // A layer too big to read gives them all the same.
        val whole = fields.associateWith { f -> done(run(Workspace.OPEN, """{"name": "取值"}""")).let { values(f) } }
        done(run(Workspace.CLOSE))
        start(Workspace(Projects(root, journals), room = 1))
        done(run(Workspace.OPEN, """{"name": "取值"}"""))
        assertEquals(whole, fields.associateWith(::values))
    }

    private companion object {
        const val LAYER = "野外点"
    }
}
