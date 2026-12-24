package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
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

@RunWith(AndroidJUnit4::class)
class QuestionActionTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-questions")
    private val journals = File(context.noBackupFilesDir, "journals-questions")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry
    private var here: Pair<Double, Double>? = 108.75 to 34.0
    private var ahead = 0L

    @Before
    fun setUp() {
        NativeData.setup(context)
        root.deleteRecursively()
        journals.deleteRecursively()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { throw IllegalStateException() }.actions.forEach(::register)
            register(QuestionAction(workspace, { here }) { ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).plusDays(ahead) })
        }
        done(run(Workspace.CREATE, """{"name": "测区", "language": "zh"}"""))
        done(run(Workspace.LAYER_CREATE, """{"name": "泉点", "language": "zh"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "泉点", "name": "流量", "type": "real"}"""))
        add("泉点", 108.76, 34.0, """{"点名": "东泉", "流量": 2.5}""")
        add("泉点", 108.75, 34.01, """{"点名": "北泉", "流量": 0.4}""")
        add("泉点", null, null, """{"点名": "传说中的泉"}""")
        done(run(Editing.SAVE, """{"layer": "泉点"}"""))
    }

    private fun run(action: String, params: String = "{}"): Outcome = runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun add(layer: String, x: Double?, y: Double?, values: String) {
        run(Editing.START, """{"layer": "$layer"}""")
        done(run(Editing.ADD, """{"layer": "$layer", "geometry": ${if (x == null) "null" else """{"type": "Point", "coordinates": [$x, $y]}"""}, "properties": $values}"""))
    }

    private fun ask(q: String) = done(run(QuestionAction.ID, q))
    private fun JsonObject.n(key: String) = this[key]?.jsonPrimitive?.int
    private fun JsonObject.names() = getValue("rows").jsonArray.map { (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull }

    @Test
    fun theNearestSpring() {
        val a = ask("""{"layer": "泉点", "near_me": true, "take": 1}""")
        assertEquals(listOf<String?>("东泉"), a.names())
        val row = a.getValue("rows").jsonArray.single().jsonObject
        // pyproj's Geod: 923.848 m due east (89.997°).
        assertTrue(abs(row.getValue("metres").jsonPrimitive.double - 923.848) < 0.01 && abs(row.getValue("azimuth").jsonPrimitive.double - 89.997) < 0.01, row.toString())
        // Every one is counted, the one with no place too.
        assertEquals(3, a.n("count"))
        here = null
        assertEquals(QuestionAction.NO_POSITION, assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"near_me": true}""")).code)
    }

    @Test
    fun howManyToday() {
        assertEquals(3, ask("""{"made": "today"}""").n("count"))
        // Not saved yet counts as well; a feature brought in from a file is not known to be of any day.
        add("泉点", 108.7, 34.0, """{"点名": "新泉"}""")
        File(root, "旧.geojson").writeText("""{"type": "FeatureCollection", "features": [{"type": "Feature", "geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {"a": 1}}]}""")
        val file = root.resolve("旧.geojson").path
        val brought = run(ImportActions.IMPORT, """{"path": "$file"}""") is Outcome.Done
        ask("""{"kind": "point", "made": "today"}""").run { assertEquals(4 to (if (brought) 1 else null), n("count") to n("undated")) }
        ahead = 1
        assertEquals(0 to 4, ask("""{"layer": "泉点", "made": "today"}""").n("count") to ask("""{"layer": "泉点", "made": "yesterday"}""").n("count"))
        // One deleted takes its day with it.
        ahead = 0
        done(run(Editing.SAVE, """{"layer": "泉点"}"""))
        done(run(Editing.DELETE, """{"layer": "泉点", "fid": 1}"""))
        done(run(Editing.SAVE, """{"layer": "泉点"}"""))
        assertEquals(3, ask("""{"layer": "泉点", "made": "today"}""").n("count"))
        assertEquals(3, workspace.current!!.data { MadeTimes.of(it, workspace.current!!.layers.single { l -> l.name == "泉点" }.id) }.size)
    }

    @Test
    fun countsWhatTheMapShows() {
        done(run(Workspace.LAYER_FILTER, """{"layer": "泉点", "filter": "\"流量\" > 1"}"""))
        ask("""{"layer": "泉点"}""").run { assertEquals(Triple(1, 1, 2), Triple(n("count"), n("total"), n("hidden"))) }
        // The same while there are edits not saved.
        add("泉点", 108.7, 34.0, """{"点名": "新泉", "流量": 9}""")
        ask("""{"layer": "泉点"}""").run { assertEquals(Triple(2, 2, 2), Triple(n("count"), n("total"), n("hidden"))) }
    }

    @Test
    fun saysWhatThereIs() {
        val layer = assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"layer": "温泉"}"""))
        assertTrue(layer.code == QuestionAction.NO_LAYER && "泉点" in layer.message, layer.message)
        val field = assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"layer": "泉点", "where": [{"field": "涌水量", "is": ">", "value": "1"}]}"""))
        assertTrue(field.code == QuestionAction.NO_FIELD && "流量" in field.message, field.message)
        assertEquals(QuestionAction.BAD, assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"layer": "泉点", "where": [{"field": "流量", "is": ">"}]}""")).code)
        assertEquals(QuestionAction.BAD, assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"made": "2026-12-24..2026-12-01"}""")).code)
        // "steep" is no number: not a count of none.
        assertEquals(QuestionAction.BAD, assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"layer": "泉点", "where": [{"field": "流量", "is": ">", "value": "很大"}]}""")).code)
        ask("""{"layer": "泉点", "where": [{"field": "流量", "is": "!=", "value": "2.5"}]}""").run { assertEquals(2 to 1, n("count") to n("blank")) }
        // Of all layers, those that have the field.
        ask("""{"where": [{"field": "流量", "is": "<=", "value": "2.5"}], "what": "sum", "of": "流量"}""").run {
            assertEquals(listOf("泉点"), getValue("layers").jsonArray.map { it.jsonPrimitive.content })
            assertEquals(2 to 2.9, n("count") to getValue("figure").jsonPrimitive.double)
        }
        ask("""{"layer": "泉点", "by": "点名", "what": "max", "of": "流量", "take": 0}""").run {
            assertEquals(3, getValue("groups").jsonArray.size)
            assertEquals(JsonNull, getValue("groups").jsonArray.single { it.jsonObject.getValue("value").jsonPrimitive.content == "传说中的泉" }.jsonObject["figure"])
        }
    }

    @Test
    fun directionsHaveAMeanOnly() {
        done(run(Workspace.FIELD_ADD, """{"layer": "泉点", "name": "倾向", "type": "integer"}"""))
        for (d in listOf(350, 20)) add("泉点", 108.7, 34.0, """{"倾向": $d}""")
        ask("""{"layer": "泉点", "what": "mean", "of": "倾向"}""").run { assertEquals(5.0 to 2, getValue("figure").jsonPrimitive.double to n("numbers")) }
        assertEquals(QuestionAction.BAD, assertIs<Outcome.Failed>(run(QuestionAction.ID, """{"layer": "泉点", "what": "max", "of": "倾向"}""")).code)
    }

    // A page at a time: a layer of ten thousand, in metres, none of it kept.
    @Test
    fun tenThousandInMetres() {
        done(run(Workspace.LAYER_CREATE, """{"name": "网格", "language": "zh", "srs": "EPSG:4545"}"""))
        val project = workspace.current!!
        val store = project.target("网格").store
        store.begin()
        for (i in 0 until 10_000) store.add(Json.parseToJsonElement("""{"type": "Point", "coordinates": [${500_000 + i}, 3765432.1]}""").jsonObject, Json.parseToJsonElement("""{"点名": "P$i"}""").jsonObject)
        store.commit()
        // EPSG:4545's easting 501234.5 at that northing is 108.01336509, 34.01596229 (pyproj), halfway from P1234 to P1235.
        val a = ask("""{"layer": "网格", "near": [108.0133650902, 34.0159622881], "take": 2}""")
        assertEquals(10_000, a.n("count"))
        assertEquals(listOf<String?>("P1234", "P1235"), a.names().sortedBy { it })
        assertTrue(abs(a.getValue("rows").jsonArray[0].jsonObject.getValue("metres").jsonPrimitive.double - 0.5) < 0.01)
    }
}
