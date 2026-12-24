package org.geocrew.android

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.graphics.Color
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test
import org.maplibre.android.geometry.LatLng

// Which layer a new feature goes into, and what starts then: the actions are played by the test.
class MapAddingTest {
    private val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
    private val asked = ArrayList<Pair<String, JsonObject>>()
    private var about = JsonObject(emptyMap())
    private var made: Outcome? = null
    private val data = MapProject().apply { id = "p1" }
    private val adding = PlacingState()
    private val draw = DrawingState()
    private val measuring = MeasuringState()
    private val remembered = HashMap<String, String?>()
    private var trackLayer: String? = null

    private val edits = MapEdits(
        invoke = { action, params ->
            asked += action to params
            when (action) {
                Workspace.FEATURES -> Outcome.Done(JsonObject(emptyMap()))
                Workspace.NEXT_NAME -> Outcome.Done(json("""{"name": "D008"}"""))
                else -> made ?: Outcome.Done(about)
            }
        },
        history = { false to false },
        editorsShown = { false },
        sharingPosition = { false },
        data, TeamState(), SelectedState(), scope, SnackbarHostState(),
        FailureTexts(unsaved = "先保存", failed = Failures(emptyMap(), plain = ""), start = ""),
        MapEditTexts("", "", "", "", "", "", "", ""),
    )

    private fun adds(vararg layers: MapLayer, kind: LayerKind = LayerKind.POINT) = MapAdding(
        edits, data, adding, draw, measuring, scope, layers.toList(),
        addKind = { kind },
        rememberedLayer = { remembered[it] },
        rememberLayer = { project, layer -> remembered[project] = layer },
        language = { "zh" },
        crosshair = { LatLng(30.123456789, 114.0) },
        onTrackLayer = { trackLayer = it },
    )

    private fun layer(name: String, geometry: String, visible: Boolean = true, count: Int = 3) = MapLayer(name, "id-$name", Color.Red, count, visible, geometry)

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @After
    fun stop() = scope.cancel()

    @Test
    fun aRememberedLayerIsAddedToAtOnceAndOneGoneOrHiddenAsksAgain() {
        val points = layer("野外点", "POINT")
        val lines = layer("路线", "LINESTRING")
        measuring.start(MeasureMode.AREA)
        remembered["p1"] = lines.id
        adds(points, lines).requestPlace()
        assertEquals("路线" to false, draw.drawing?.let { it.layer to it.area })
        assertNull(measuring.mode, "one tool at a time")
        assertEquals(30.123456789, draw.center?.latitude)
        remembered["p1"] = points.id
        adds(points, lines).requestPlace()
        assertEquals(true to "野外点", adding.placing to adding.target)
        assertNull(draw.drawing)
        // Hidden: asked, and still remembered. Gone: asked, and forgotten.
        adds(points.copy(visible = false), lines).requestPlace()
        assertEquals(true to points.id, adding.picking to remembered["p1"])
        adding.picking = false
        adds(lines).requestPlace()
        assertEquals(true, adding.picking)
        assertNull(remembered["p1"])
        // With no layer at all one is made first.
        adding.picking = false
        adding.rememberNew = true
        adds().requestPlace()
        assertEquals(Triple(false, true, false), Triple(adding.picking, adding.naming, adding.rememberNew))
    }

    @Test
    fun aLayerOfMixedGeometryTakesTheKindChosen() {
        adds(kind = LayerKind.POLYGON).startAdding(layer("混合", "GEOMETRY"))
        assertEquals(true, draw.drawing?.area)
        adds(kind = LayerKind.POLYGON).startAdding(layer("样品", "MULTIPOINT"))
        assertEquals("样品", adding.target)
    }

    @Test
    fun aVectorLayersPartsAreOneEntryAndAHiddenPartIsLeftOut() {
        data.layers = json("""{"l": [{"name": "填图_点", "group": "g"}, {"name": "填图_面", "group": "g"}, {"name": "单独", "group": "folder"}, {"name": "藏起来"}, {"name": "散点"}]}""").getValue("l").jsonArray.map { it.jsonObject }
        data.groups = listOf(json("""{"id": "g", "name": "填图", "vector": true}"""), json("""{"id": "folder", "name": "文件夹", "vector": false}"""))
        val layers = arrayOf(layer("填图_点", "POINT", count = 5), layer("填图_面", "POLYGON"), layer("单独", "LINESTRING"), layer("藏起来", "POINT", visible = false), layer("散点", "POINT", count = 0))
        fun said(kind: LayerKind, vararg of: MapLayer) = adds(*of).entries(kind).map { Triple(it.name, it.count, it.layer) }
        // A plain folder is no vector layer; one that takes no such kind has no count: its part is made when picked.
        assertEquals(listOf(Triple("填图", 5, "填图_点"), Triple("单独", null, "单独"), Triple("散点", 0, "散点")), said(LayerKind.POINT, *layers))
        assertEquals(listOf(Triple("填图", null, "填图_点"), Triple("单独", 3, "单独"), Triple("散点", null, "散点")), said(LayerKind.LINE, *layers))
        assertEquals(listOf("单独", "散点"), said(LayerKind.POINT, layers[0].copy(visible = false), *layers.drop(1).toTypedArray()).map { it.first })
    }

    @Test
    fun aPartIsMadeForAKindTheVectorLayerHasNot() {
        val points = layer("填图", "POINT")
        about = json("""{"id": "p1", "part": "填图_线", "layers": [{"name": "填图", "id": "a"}, {"name": "填图_线", "id": "b"}], "groups": []}""")
        adds(points).pickEntry(AddEntry("填图", Color.Red, null, "填图"), LayerKind.LINE, remember = true)
        val params = asked.first { it.first == Workspace.LAYER_PART }.second
        assertEquals(listOf("填图", LayerKind.LINE.geometry, "zh", "#ff0000"), listOf("layer", "geometry", "language", "color").map { params.getValue(it).jsonPrimitive.content })
        assertEquals("填图_线", draw.drawing?.layer)
        assertEquals("b", remembered["p1"])
        // One it has: gone into at once.
        asked.clear()
        adds(points).pickEntry(AddEntry("填图", Color.Red, 3, "填图"), LayerKind.POINT, remember = false)
        assertEquals("填图", adding.target)
        assertEquals(emptyList(), asked)
        assertEquals("b", remembered["p1"])
    }

    @Test
    fun aNewLayerIsAddedToByItsTemplate() {
        fun make(name: String, template: String?) {
            about = json("""{"id": "p1", "layers": [{"name": "$name", "id": "id-$name"}], "groups": []}""")
            adds().createLayer(name, "EPSG:4490", template)
        }
        make("路线", "field-line")
        assertEquals("路线" to false, draw.drawing?.let { it.layer to it.area })
        make("地块", "field-polygon")
        assertEquals("地块" to true, draw.drawing?.let { it.layer to it.area })
        assertEquals(emptyMap(), remembered.toMap())
        adding.rememberNew = true
        make("泉点", null)
        assertEquals(true to "泉点", adding.placing to adding.target)
        assertEquals("id-泉点", remembered["p1"])
        adding.placing = false
        make("轨迹", "track")
        assertEquals("轨迹" to false, trackLayer to adding.placing)
        // Not made: said, and nothing starts.
        made = Outcome.Failed("unsaved", "no")
        trackLayer = null
        make("又一条", "track")
        assertNull(trackLayer)
        assertEquals("先保存", data.failure)
    }

    @Test
    fun aPlacedPointIsNamedAfterTheLastOneAlsoOfThoseTheFilterHides() {
        data.collections = mapOf(
            "野外点" to json("""{"fields": [{"name": "点名", "type": "string"}], "features": [{"id": 1, "properties": {"点名": "D002"}}, {"id": 3, "properties": {"点名": null}}], "hidden": 3}"""),
            "没有名字" to json("""{"fields": [], "features": []}"""),
        )
        val adds = adds()
        adds.place()
        assertNull(adding.draft, "no layer to place into")
        adds.startPlacing("野外点")
        adds.place()
        assertEquals(Draft("野外点", 114.0, 30.1234568, JsonObject(mapOf("点名" to JsonPrimitive("D008")))), adding.draft)
        assertEquals(false, adding.placing)
        // With none left out, those that show tell.
        data.collections = data.collections + ("野外点" to JsonObject(data.collections.getValue("野外点") - "hidden"))
        adds.startPlacing("野外点")
        adds.place()
        assertEquals(JsonPrimitive("D003"), adding.draft?.values?.get("点名"))
        adds.startPlacing("没有名字")
        adds.place()
        assertEquals(emptyMap(), adding.draft?.values?.toMap())
    }
}
