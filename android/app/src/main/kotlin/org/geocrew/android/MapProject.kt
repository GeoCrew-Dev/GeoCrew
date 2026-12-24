package org.geocrew.android

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The open project as its map has it now: its layers and what is in them, as project.current and layer.features gave them. */
class MapProject {
    var id by mutableStateOf<String?>(null)
    var layers by mutableStateOf<List<JsonObject>>(emptyList())

    /** The layer list's groups (ADR 0017): which are vector layers, whose parts are tables of their own. */
    var groups by mutableStateOf<List<JsonObject>>(emptyList())

    /** Each layer as layer.features gives it, by name. */
    var collections by mutableStateOf<Map<String, JsonObject>>(emptyMap())

    /** A feature its layer's filter leaves out, asked for by name all the same: its layer and fid, and the feature. */
    var apart by mutableStateOf<Pair<Pair<String, Long>, JsonObject>?>(null)

    /** The layers too big for this phone's memory: not drawn, and so nothing is added to them either. */
    var tooBig by mutableStateOf<Set<String>>(emptySet())

    /** Layers in a projected CRS, by name: their points can be entered as X and Y. */
    var projected by mutableStateOf<Map<String, String>>(emptyMap())
    var basemaps by mutableStateOf<List<BasemapInfo>>(emptyList())

    /** The whole layer list, layers, rasters and basemaps, in its order. */
    var tree by mutableStateOf<List<TopNode>>(emptyList())

    /** What the map draws of it, from the top down. */
    internal val stack: MapStack by derivedStateOf { MapStack.of(tree) }

    /** The project's rasters. */
    var rasters by mutableStateOf<List<RasterInfo>>(emptyList())

    /** Whether there is a step to undo, and one to redo. */
    var history by mutableStateOf(false to false)

    /** What went wrong, to say in a dialog. */
    var failure by mutableStateOf<String?>(null)

    /** One operation at a time: a tap while one runs is ignored, so a quick double tap cannot add two points or save twice. */
    val busy = Mutex()

    /** The features by their ids on the map ([mapId]), with their exact coordinates, for snapping to. */
    val featuresById: Map<String, JsonObject> by derivedStateOf {
        val found = HashMap<String, JsonObject>()
        for (l in layers) {
            val key = mapKey(l)
            for (f in (collections[l.name()]?.get("features") as? JsonArray).orEmpty()) {
                val o = f as? JsonObject ?: continue
                val fid = (o["id"] as? JsonPrimitive)?.contentOrNull ?: continue
                found[mapId(key, fid)] = o
            }
        }
        Held(found)
    }

    /** The features of the layers that show. */
    fun shownFeatures(): List<JsonElement> =
        layers.filter { it.text("visible") != "false" }.mapNotNull { it.name() }.flatMap { (collections[it]?.get("features") as? JsonArray).orEmpty() }

    /** The map id of the feature a drawing reshapes, which it does not snap to; null for a new one. */
    fun reshapedId(d: Drawing): String? = d.fid?.let { fid -> layers.firstOrNull { it.name() == d.layer }?.let { mapId(mapKey(it), "$fid") } }
}

private fun JsonObject.name(): String? = text("name")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
