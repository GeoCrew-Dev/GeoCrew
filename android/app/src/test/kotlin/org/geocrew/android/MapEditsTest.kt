package org.geocrew.android

import androidx.compose.material3.SnackbarHostState
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test
import org.maplibre.android.geometry.LatLng

// What the map asks of the actions when a feature is added, changed, moved or saved, and what it says after: the actions
// are played by the test, which answers as the workspace does and keeps what was asked, in order. (A failure is said by
// one of the two codes that are not logged: android.util.Log is not there on the JVM.)
class MapEditsTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val asked = ArrayList<Pair<String, JsonObject>>()
    private val answers = HashMap<String, (JsonObject) -> Outcome>()
    private val data = MapProject()
    private val team = TeamState()
    private val form = SelectedState()
    private val snackbar = SnackbarHostState()

    // The layers as layer.features answers, by name.
    private val layers = linkedMapOf(
        "野外点" to layer("""[{"name": "点名", "type": "string"}, {"name": "岩性", "type": "string"}]""", """[{"id": 1, "properties": {"点名": "D001", "岩性": "灰岩"}}, {"id": 2, "properties": {"点名": "D002", "岩性": null}}]"""),
        "采样点" to layer("""[{"name": "点名", "type": "string"}]""", "[]"),
    )

    private val edits = MapEdits(
        invoke = { action, params ->
            asked += action to params
            answers[action]?.invoke(params) ?: if (action == Workspace.FEATURES) Outcome.Done(layers.getValue(params.text("layer"))) else Outcome.Done(JsonObject(emptyMap()))
        },
        history = { true to false },
        editorsShown = { false },
        sharingPosition = { false },
        data, team, form, scope, snackbar,
        FailureTexts(unsaved = "先保存", failed = Failures(emptyMap(), plain = ""), start = "没有启动", crs = "坐标系不对"),
        MapEditTexts(me = "我", outside = "换算不了", added = "加到%s", addedHidden = "加到%s，看不到", changedHidden = "%s看不到了", moved = "移到%s", changeLayer = "换图层", saved = "已保存"),
    )

    private fun layer(fields: String, features: String, hidden: Int = 0, editing: Boolean = true) =
        Json.parseToJsonElement("""{"fields": $fields, "features": $features, "hidden": $hidden, "editing": $editing}""").jsonObject

    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.content

    private fun show() {
        runBlocking { edits.show(Json.parseToJsonElement("""{"id": "p1", "layers": [{"name": "野外点", "id": "a"}, {"name": "采样点", "id": "b"}], "groups": []}""").jsonObject) }
        asked.clear()
    }

    // The actions asked for that change something, in order.
    private fun changes() = asked.map { it.first }.filter { it != Workspace.FEATURES }

    private fun said() = snackbar.currentSnackbarData?.visuals?.message

    private fun values(vararg v: Pair<String, String>) = JsonObject(v.associate { (k, t) -> k to JsonPrimitive(t) })

    private val here = Position(114.3, 30.6, "EPSG:4490")

    @After
    fun stop() = scope.cancel()

    @Test
    fun anAddedPointIsReadBackAndSaidWithItsLayer() {
        show()
        assertEquals(listOf("野外点", "采样点"), data.collections.keys.toList())
        assertEquals(true to false, data.history)
        answers[Editing.ADD] = { Outcome.Done(buildJsonObject { put("fid", JsonPrimitive(-1)) }) }
        edits.add("野外点", values("点名" to "D003"), here)
        assertEquals(listOf(Editing.ADD), changes(), "its layer is being edited already")
        val added = asked.first { it.first == Editing.ADD }.second
        assertEquals("""{"type":"Point","coordinates":[114.3,30.6]}""", added["geometry"].toString())
        assertNull(added["attachments"])
        assertEquals(2, asked.count { it.first == Workspace.FEATURES }, "both layers are read again")
        assertEquals("加到野外点", said())
        assertNull(data.failure)
    }

    @Test
    fun aLayerNotBeingEditedIsStartedFirstAndNothingFollowsWhenItCannotBe() {
        layers["野外点"] = layer("[]", "[]", editing = false)
        show()
        edits.add("野外点", values(), here)
        assertEquals(listOf(Editing.START, Editing.ADD), changes())
        asked.clear()
        answers[Editing.START] = { Outcome.Failed("unsaved", "no") }
        edits.add("野外点", values(), here)
        assertEquals(listOf(Editing.START), changes())
        assertEquals("先保存", data.failure)
    }

    @Test
    fun aFeatureTheFilterHidesIsSaid() {
        show()
        answers[Editing.ADD] = {
            layers["野外点"] = layer("[]", "[]", hidden = 1)
            Outcome.Done(buildJsonObject { put("fid", JsonPrimitive(-1)) })
        }
        edits.add("野外点", values(), here)
        assertEquals("加到野外点，看不到", said())
        // One changed so that it no longer shows is said too; one hidden before is not.
        layers["野外点"] = layer("[]", """[{"id": 1, "properties": {}}]""")
        show()
        answers[Editing.VALUES] = { layers["野外点"] = layer("[]", "[]", hidden = 1); Outcome.Done(JsonObject(emptyMap())) }
        edits.change("野外点", 1, values("岩性" to "砂岩"), at = null, attachments = null)
        assertEquals("野外点看不到了", said())
        snackbar.currentSnackbarData?.dismiss()
        edits.change("野外点", 1, values("岩性" to "页岩"), at = here, attachments = emptyList())
        assertNull(said())
        assertEquals(listOf(Editing.VALUES, Editing.GEOMETRY, Editing.VALUES, Editing.ATTACHMENTS), changes())
    }

    /** One the filter leaves out is not held by the map: asked for by its fid, for its form, or to move it. */
    @Test
    fun aFeatureTheFilterHidesIsReadWhenItIsAskedFor() {
        layers["野外点"] = layer("[]", """[{"id": 1, "properties": {}}]""", hidden = 3)
        show()
        val apart = """{"id": 7, "properties": {"岩性": "灰岩"}}"""
        answers[Workspace.FEATURES] = { p -> Outcome.Done(if ("fids" in p) layer("[]", if (p["fids"].toString() == "[7]") "[$apart]" else "[]") else layers.getValue(p.text("layer"))) }
        runBlocking {
            assertEquals(Json.parseToJsonElement(apart).jsonObject, edits.find("野外点", 7))
            assertEquals("野外点" to 7L, data.apart?.first)
            assertNull(edits.find("野外点", 8), "it has gone")
            asked.clear()
            assertEquals(1L, fidOf(edits.find("野外点", 1)!!))
            assertNull(edits.find("采样点", 5))
        }
        assertEquals(emptyList(), asked.map { it.first }, "held already, or nothing left out: nothing to ask")
        edits.requestMove("野外点", 7, "采样点")
        assertEquals(Move("野外点", 7, "采样点", listOf("岩性")), form.dropping)
        // Its form stays open over what is read again, and goes when it has gone.
        form.selected = "野外点" to 7L
        runBlocking { edits.reload() }
        assertEquals("野外点" to 7L, data.apart?.first)
        form.selected = "野外点" to 8L
        runBlocking { edits.reload() }
        assertNull(data.apart)
    }

    @Test
    fun aMoveThatDropsValuesAsksFirst() {
        show()
        edits.requestMove("野外点", 1, "采样点") // 岩性 has no field there
        assertEquals(Move("野外点", 1, "采样点", listOf("岩性")), form.dropping)
        assertEquals(emptyList(), changes())
        form.dropping = null
        edits.requestMove("野外点", 2, "采样点") // its 岩性 is empty: nothing is lost
        assertNull(form.dropping)
        assertEquals(listOf(Editing.MOVE), changes())
        assertEquals("移到采样点", said())
        edits.requestMove("野外点", 99, "采样点")
        assertEquals(listOf(Editing.MOVE), changes(), "one that has gone goes nowhere")
    }

    @Test
    fun oneOperationRunsAtATime() {
        show()
        val waits = CompletableDeferred<Unit>()
        var ran = 0
        edits.once { ran++; waits.await() }
        edits.once { ran++ }
        edits.save()
        assertEquals(1, ran)
        assertEquals(emptyList(), changes())
        waits.complete(Unit)
        edits.once { ran++ }
        assertEquals(2, ran)
    }

    @Test
    fun savingIsSaidOrSentToTheTeamAtOnce() {
        show()
        edits.save()
        assertEquals(listOf(Editing.SAVE_ALL), changes())
        assertEquals("已保存", said())
        assertEquals(false, team.comingIn)
        team.online = true
        snackbar.currentSnackbarData?.dismiss()
        edits.save()
        assertNull(said(), "the sync that follows says how it went")
        assertEquals(true to true, team.comingIn to team.afterSave)
        team.comingIn = false
        answers[Editing.SAVE_ALL] = { Outcome.Failed("crs", "no") }
        edits.save()
        assertEquals(false, team.comingIn)
        assertEquals("坐标系不对", data.failure)
    }

    @Test
    fun whatDidNotChangeIsKeptAndWhatIsTooBigIsNotSaidAsAFailure() {
        layers["野外点"] = JsonObject(layers.getValue("野外点") + ("revision" to JsonPrimitive("7")))
        show()
        val before = data.collections.getValue("野外点")
        answers[Workspace.FEATURES] = { p ->
            when {
                p.text("layer") == "采样点" -> Outcome.Failed(Workspace.TOO_BIG, "big")
                p["revision"] == JsonPrimitive("7") -> Outcome.Done(JsonObject(mapOf("unchanged" to JsonPrimitive(true), "revision" to JsonPrimitive("7"))))
                else -> error("the revision was not given back")
            }
        }
        runBlocking { edits.reload() }
        assertEquals(true, data.collections.getValue("野外点") === before)
        assertEquals(setOf("采样点"), data.tooBig)
        assertNull(data.failure)
    }

    @Test
    fun aDrawnShapeGoesInAsItsLayerHasItAndAReshapedOneThatHasGoneDoesNot() {
        show()
        val at = listOf(LatLng(30.0, 114.0), LatLng(30.5, 114.123456789))
        var after = 0
        edits.addShape(Drawing("野外点", area = false, vertices = at), values()) { after++ }
        assertEquals(1, after)
        assertEquals("""{"type":"LineString","coordinates":[[114.0,30.0],[114.1234568,30.5]]}""", asked.first { it.first == Editing.ADD }.second["geometry"].toString())
        asked.clear()
        edits.reshape(Drawing("野外点", area = false, vertices = at, fid = 99))
        assertEquals(emptyList(), changes())
        edits.reshape(Drawing("野外点", area = false, vertices = at, fid = 1))
        assertEquals(listOf(Editing.GEOMETRY), changes())
        // In another CRS each vertex is brought there; one that cannot be leaves nothing done.
        data.layers = data.layers.map { JsonObject(it + ("srs" to JsonPrimitive("EPSG:4547"))) }
        asked.clear()
        answers[Workspace.CRS_TRANSFORM] = { Outcome.Done(Json.parseToJsonElement("""{"xy": [500000.25, 3300000.5, 500001, null]}""").jsonObject) }
        edits.reshape(Drawing("野外点", area = false, vertices = at, fid = 1))
        assertEquals(listOf(Workspace.CRS_TRANSFORM), changes())
        assertEquals("换算不了", data.failure)
    }
}
