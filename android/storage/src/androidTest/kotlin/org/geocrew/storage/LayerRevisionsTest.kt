package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.packed
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Reading only the layers whose revision moved gives the same as reading them all, whatever was done to the project.
@RunWith(AndroidJUnit4::class)
class LayerRevisionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val root = File(context.filesDir, "GeoCrew-revisions")
    private val journals = File(context.noBackupFilesDir, "journals-revisions")
    private val outside = File(context.filesDir, "revisions-outside")
    private lateinit var workspace: Workspace
    private lateinit var registry: ActionRegistry

    // The layers as the map holds them, and how many of the last reads said nothing had changed.
    private var held: Map<String, JsonObject> = emptyMap()
    private var unchanged = emptySet<String>()

    @Before
    fun setUp() {
        NativeData.setup(context)
        for (folder in listOf(root, journals, outside)) folder.deleteRecursively()
        outside.mkdirs()
        workspace = Workspace(Projects(root, journals))
        registry = ActionRegistry().apply {
            workspace.actions.forEach(::register)
            ImportActions(workspace, root) { Probe.inspect(context, it.path) }.actions.forEach(::register)
            AnalysisActions(workspace).actions.forEach(::register)
        }
        done(run(Workspace.CREATE, """{"name": "改动号", "language": "zh"}"""))
    }

    private fun run(action: String, params: String = "{}"): Outcome =
        runBlocking { registry.invoke(Caller.USER, action, Json.parseToJsonElement(params).jsonObject) }

    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output as? JsonObject ?: JsonObject(emptyMap())

    private fun read(layer: String, revision: String? = null): JsonObject {
        val asked = revision?.let { ""","revision": ${JsonPrimitive(it)}""" }.orEmpty()
        return done(run(Workspace.FEATURES, """{"layer": ${JsonPrimitive(layer)}, "srs": "EPSG:4490", "filtered": true$asked}"""))
    }

    // As the map does after each step; then every layer read whole, to compare.
    private fun reload(step: String) {
        val names = workspace.current!!.layers.map { it.name }
        val same = HashSet<String>()
        held = names.associateWith { name ->
            val given = read(name, held[name]?.get("revision")?.jsonPrimitive?.content)
            if (given["unchanged"] != null) {
                assertTrue("features" !in given && "hidden" !in given, "$step: $name")
                same += name
            }
            Workspace.current(held[name], given)
        }
        unchanged = same
        // What is kept of the saved features since they were last read is what the file has now.
        for (name in names) workspace.current!!.target(name).store.let { store ->
            for ((now, kept) in store.features().map { it.packed() }.zip(store.packed())) assertEquals(now.toString(), kept.toString(), "after $step: $name, as saved")
            assertEquals(store.features().size, store.packed().size, "after $step: $name")
        }
        // But for the revision, which is another each time under a filter that asks what day it is.
        for (name in names) assertEquals(JsonObject(read(name) - "revision"), JsonObject(held.getValue(name) - "revision"), "after $step: $name")
    }

    private fun layer(name: String, template: String) {
        done(run(Workspace.LAYER_CREATE, """{"name": "$name", "template": "$template", "language": "zh"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "深度", "type": "real"}"""))
        done(run(Workspace.FIELD_ADD, """{"layer": "$name", "name": "样号", "type": "string"}"""))
    }

    private fun ring(random: Random, sides: Int, radius: Double): String {
        val x = 114.3 + random.nextDouble(0.05)
        val y = 30.6 + random.nextDouble(0.05)
        return (0..sides).joinToString(", ", "[", "]") { i -> (Math.PI * 2 * (i % sides) / sides).let { "[${x + radius * cos(it)}, ${y + radius * sin(it)}]" } }
    }

    private fun shape(random: Random, geometry: String?): String = when {
        random.nextInt(8) == 0 -> "null"
        geometry == "POINT" -> """{"type": "Point", "coordinates": [${114.3 + random.nextDouble(0.05)}, ${30.6 + random.nextDouble(0.05)}]}"""
        "LINE" in geometry.orEmpty() -> """{"type": "LineString", "coordinates": ${ring(random, 3 + random.nextInt(40), 0.004)}}"""
        else -> """{"type": "Polygon", "coordinates": [${ring(random, 5 + random.nextInt(40), 0.004)}]}"""
    }

    @Test
    fun readingOnlyWhatChangedIsTheSameAsReadingItAll() {
        val random = Random(20261222)
        layer("点", "field-point")
        layer("线", "field-line")
        layer("面", "field-polygon")
        val file = File(outside, "带洞的.geojson").apply {
            writeText(
                """{"type": "FeatureCollection", "features": [
                    {"type": "Feature", "geometry": {"type": "Polygon", "coordinates": [${ring(Random(1), 1500, 0.01)}]}, "properties": {"名称": "一", "深度": "<0.05"}},
                    {"type": "Feature", "geometry": null, "properties": {"名称": null, "深度": "7"}}]}""",
            )
        }
        reload("the start")
        val ran = HashMap<String, Int>()
        var kept = 0

        fun pick() = workspace.current!!.layers.random(random)
        fun fids(layer: String) = (held.getValue(layer).getValue("features").jsonArray + held.getValue(layer)["hidden"]?.jsonArray.orEmpty()).map { it.jsonObject.getValue("id").jsonPrimitive.content }
        fun texts(layer: String) = held.getValue(layer).getValue("fields").jsonArray.map { it.jsonObject }.filter { it["type"] == JsonPrimitive("string") }.map { it.getValue("name").jsonPrimitive.content }
        fun edit(layer: String) = run(Editing.START, """{"layer": "$layer"}""")
        val scope = """{"scope": "${Workspace.PROJECT_SCOPE}"}"""

        val steps: List<Pair<String, () -> Outcome>> = listOf(
            "add" to { pick().let { l -> edit(l.name); run(Editing.ADD, """{"layer": "${l.name}", "geometry": ${shape(random, l.geometry)}, "properties": {}}""") } },
            "add again" to { pick().let { l -> edit(l.name); run(Editing.ADD, """{"layer": "${l.name}", "geometry": ${shape(random, l.geometry)}, "properties": {}}""") } },
            "value" to {
                val l = pick()
                edit(l.name)
                val field = texts(l.name).randomOrNull(random)
                val fid = fids(l.name).randomOrNull(random)
                val value = listOf("\"D00${random.nextInt(9)}\"", "\"<0.05\"", "null", "\"岩 \\\"\\\" 性\"").random(random)
                run(Editing.VALUES, """{"layer": "${l.name}", "fid": ${fid ?: 0}, "values": {${JsonPrimitive(field ?: "没有")}: $value}}""")
            },
            "delete" to { pick().let { l -> edit(l.name); run(Editing.DELETE, """{"layer": "${l.name}", "fid": ${fids(l.name).randomOrNull(random) ?: 0}}""") } },
            "geometry" to { pick().let { l -> edit(l.name); run(Editing.GEOMETRY, """{"layer": "${l.name}", "fid": ${fids(l.name).randomOrNull(random) ?: 0}, "geometry": ${shape(random, l.geometry)}}""") } },
            "move" to {
                val l = pick()
                val to = workspace.current!!.layers.filter { it.geometry == l.geometry && it.name != l.name }.randomOrNull(random)
                edit(l.name)
                to?.let { edit(it.name) }
                run(Editing.MOVE, """{"layer": "${l.name}", "fid": ${fids(l.name).randomOrNull(random) ?: 0}, "to": "${to?.name ?: l.name}"}""")
            },
            "undo" to { run(ActionRegistry.UNDO, scope) },
            "undo again" to { run(ActionRegistry.UNDO, scope) },
            "redo" to { run(ActionRegistry.REDO, scope) },
            "save" to { run(Editing.SAVE_ALL) },
            "save one" to { pick().let { l -> run(Editing.SAVE, """{"layer": "${l.name}"}""") } },
            "discard" to { run(Editing.DISCARD_ALL) },
            "stop" to { pick().let { l -> run(Editing.STOP, """{"layer": "${l.name}"}""") } },
            "filter" to {
                val l = pick()
                val field = texts(l.name).randomOrNull(random) ?: "fid"
                val f = "\"${field.replace("\"", "\"\"")}\""
                val filter = listOf("", "$f IS NULL", "$f LIKE 'D%'", "fid % 2 = 0", "$f = '<0.05' OR date('now') > '2000'").random(random)
                run(Workspace.LAYER_FILTER, """{"layer": "${l.name}", "filter": ${JsonPrimitive(filter)}}""")
            },
            "field" to {
                run(Editing.SAVE_ALL)
                val l = pick()
                val field = texts(l.name).randomOrNull(random)
                when (random.nextInt(4)) {
                    0 -> run(Workspace.FIELD_ADD, """{"layer": "${l.name}", "name": "新${random.nextInt(1000)}", "type": "string"}""")
                    1 -> run(Workspace.FIELD_DELETE, """{"layer": "${l.name}", "field": ${JsonPrimitive(field ?: "没有")}}""")
                    2 -> run(Workspace.FIELD_OPTIONS, """{"layer": "${l.name}", "field": ${JsonPrimitive(field ?: "没有")}, "options": ["灰岩", "砂岩"]}""")
                    else -> run(Workspace.FIELD_RENAME, """{"layer": "${l.name}", "field": ${JsonPrimitive(field ?: "没有")}, "to": "改\"${random.nextInt(1000)}"}""")
                }
            },
            "rename" to { run(Editing.SAVE_ALL); pick().let { l -> run(Workspace.LAYER_RENAME, """{"layer": "${l.name}", "to": "层${random.nextInt(10000)}"}""") } },
            // Two layers change names with each other: held by name, one is not the other.
            "swap" to {
                run(Editing.SAVE_ALL)
                val (a, b) = workspace.current!!.layers.shuffled(random).take(2).map { it.name }
                run(Workspace.LAYER_RENAME, """{"layer": "$a", "to": "换着"}""")
                run(Workspace.LAYER_RENAME, """{"layer": "$b", "to": "$a"}""")
                run(Workspace.LAYER_RENAME, """{"layer": "换着", "to": "$b"}""")
            },
            "copy" to { run(Editing.SAVE_ALL); run(Workspace.LAYER_COPY, """{"layer": "${pick().name}"}""") },
            "import" to { run(ImportActions.IMPORT, """{"path": ${JsonPrimitive(file.path)}}""") },
            "analysis" to { run(Editing.SAVE_ALL); run(AnalysisActions.BUFFER, """{"layer": "${pick().name}", "metres": 50}""") },
            "style" to { run(Workspace.LAYER_STYLE, """{"layer": "${pick().name}", "style": {"color": "#1e88e5", "size": ${1 + random.nextInt(20)}}}""") },
        )
        var at = 0
        while (at < 200) {
            // Each once first, then as it falls; what cannot be done as things stand (nothing to undo) leaves all as it was too.
            val missing = steps.filter { it.first !in ran }
            val (name, step) = if (at < steps.size) steps[at] else (missing.takeIf { it.isNotEmpty() && random.nextInt(3) == 0 } ?: steps).random(random)
            // Too many layers to read twice after each step: the last goes, as the user deletes one.
            if (workspace.current!!.layers.size > 7) {
                run(Editing.SAVE_ALL)
                done(run(Workspace.LAYER_DELETE, """{"layer": "${workspace.current!!.layers.last().name}"}"""))
                reload("deleting a layer before step $at")
            }
            if (step() is Outcome.Done) ran[name] = (ran[name] ?: 0) + 1
            reload("step $at ($name)")
            kept += unchanged.size
            at++
        }
        // Every kind of step was really done, and most layers were not read again at most of them.
        assertEquals(steps.map { it.first }.toSet(), ran.keys, ran.toString())
        assertTrue(kept > 400, "$kept layers were left unread")
    }

    @Test
    fun onlyTheLayerWrittenIsReadAgainAndAWriteNobodyAnswersForMovesThemAll() {
        layer("点", "field-point")
        layer("线", "field-line")
        reload("the start")
        fun changed(what: String, vararg layers: String, step: () -> Unit) {
            step()
            reload(what)
            assertEquals(layers.toSet(), held.keys - unchanged, what)
        }
        changed("nothing") {}
        changed("starting to edit") { for (l in listOf("点", "线")) done(run(Editing.START, """{"layer": "$l"}""")) }
        changed("a point", "点") { done(run(Editing.ADD, """{"layer": "点", "geometry": ${shape(Random(3), "POINT")}, "properties": {"样号": "7"}}""")) }
        changed("a save", "点") { done(run(Editing.SAVE_ALL)) }
        changed("a value", "点") { done(run(Editing.VALUES, """{"layer": "点", "fid": 1, "values": {"样号": "8"}}""")) }
        changed("undoing it", "点") { done(run(ActionRegistry.UNDO, """{"scope": "${Workspace.PROJECT_SCOPE}"}""")) }
        changed("a filter", "点") { done(run(Workspace.LAYER_FILTER, """{"layer": "点", "filter": "\"样号\" = '8'"}""")) }
        changed("a layer more", "面") { done(run(Workspace.LAYER_CREATE, """{"name": "面", "template": "field-polygon", "language": "zh"}""")) }
        changed("a copy of one", "点_copy") { done(run(Workspace.LAYER_COPY, """{"layer": "点"}""")) }
        // Written behind everybody's back: what changed is not known, so all of it is read.
        changed("a write in the file", "点", "线", "面", "点_copy") { workspace.current!!.data { it.sql("UPDATE \"点\" SET \"样号\" = '9'") } }
        val point = held.getValue("点")
        assertEquals("9", point.getValue("hidden").jsonArray.single().jsonObject.getValue("properties").jsonObject.getValue("样号").jsonPrimitive.contentOrNull)

        // The same revision asked another way is not the same answer.
        val revision = point.getValue("revision").jsonPrimitive.content
        val whole = done(run(Workspace.FEATURES, """{"layer": "点", "revision": ${JsonPrimitive(revision)}}"""))
        assertEquals(1, whole.getValue("features").jsonArray.size)
        assertNotEquals(revision, whole.getValue("revision").jsonPrimitive.content)
        assertEquals(null, read("点", "没有这个号")["unchanged"])
        assertEquals(JsonNull, whole.getValue("features").jsonArray.single().jsonObject.getValue("properties").jsonObject.getValue("深度"))
    }
}
