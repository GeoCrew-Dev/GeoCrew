package org.geocrew.android

import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.maps.Credit
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.MapTiler
import org.geocrew.core.project.maps.TileJson

/**
 * The maps the user has on this phone to show under their layers (ADR 0015), as
 * actions: listed, added and taken off. A key never goes through one: the
 * screen where it is typed offers it to [maps], and an address with a key in it
 * is refused, so that none ends in a log or with the AI's model. A provider is
 * asked through [fetch] with the registry's lock let go ([aside]).
 */
class MapSourceActions(private val maps: OwnMaps, private val aside: Aside, private val fetch: (String) -> Fetched) {
    /** What asking a provider came to. */
    class Fetched(val code: Int, val text: String)

    val actions: List<Action> = listOf(
        MapSourceAction(
            LIST, "Basemap sources", "Lists the maps the user added on this phone to show under the layers: each one's id, name, credit, " +
                "highest zoom and whether its key is filled in. Tianditu's maps are always there and are not listed",
            Risk.VIEW, """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) {
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("sources") {
                        for (m in maps.list) add(
                            buildJsonObject {
                                put("id", m.id)
                                put("name", m.name)
                                put("credit", m.creditText)
                                put("max_zoom", m.maxZoom)
                                m.provider?.let { put("provider", it) }
                                if (m.keyed) put("has_key", maps.hasKey(m.keyName))
                            },
                        )
                    }
                    putJsonObject("providers") { put(MapTiler.ID, buildJsonObject { put("has_key", maps.hasKey(MapTiler.ID)) }) }
                },
            )
        },
        MapSourceAction(
            ADD, "Add basemap source",
            "Adds a map to show under the layers, on this phone only. Either one of a provider's, with the key the user filled in for it: " +
                "provider maptiler, map satellite, hybrid (satellite with names), outdoor, topo or streets; or one by its address, https only: url with {z}, {x} and {y} " +
                "(or {-y}, rows from the south) for a tile's numbers, or {bbox-epsg-3857} in a WMS GetMap address, max_zoom (1 to 22) and " +
                "credit, who the map is by, as its provider wants it written. Put {key} where the address needs a key, never the key: the user types that in the app",
            Risk.SETTINGS,
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"id": {"type": "string"}, "name": {"type": "string"},
                "provider": {"enum": ["maptiler"]}, "map": {"enum": ["satellite", "hybrid", "outdoor", "topo", "streets"]},
                "url": {"type": "string"}, "max_zoom": {"type": "integer", "minimum": 1, "maximum": 22}, "credit": {"type": "string"}}}""",
            """{"name": "MapTiler", "provider": "maptiler", "map": "satellite"}""",
            ::add,
        ),
        MapSourceAction(
            REMOVE, "Remove basemap source", "Takes a map the user added off this phone's list, with its key; projects and their data stay as they are",
            Risk.DELETE, """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "string"}}}""", """{"id": "3f0c"}""",
        ) { p ->
            val id = p.text("id")
            if (maps.list.none { it.id == id }) return@MapSourceAction ActionResult.Failed("not_found", "there is no such map")
            maps.remove(id!!)
            ActionResult.Done()
        },
    )

    private fun add(p: JsonObject): ActionResult {
        val name = p.text("name")?.trim().orEmpty()
        if (name.isEmpty()) return ActionResult.Failed(INCOMPLETE, "name is empty")
        val id = p.text("id") ?: UUID.randomUUID().toString()
        if (id == MapTiler.ID || maps.list.any { it.id == id }) return ActionResult.Failed(TAKEN, "there is a map $id already: leave id out")
        val map = if (p.text("provider") == MapTiler.ID) {
            val style = MapTiler.Style.of(p.text("map")) ?: return ActionResult.Failed(INCOMPLETE, "map says which of MapTiler's maps")
            val key = maps.toTry(MapTiler.ID).firstOrNull() ?: return ActionResult.Failed(NO_KEY, "the user has not filled in a MapTiler key")
            if (!MapTiler.isKey(key)) return ActionResult.Failed(KEY_REFUSED, "that is not a MapTiler key")
            val told = try {
                aside.aside { fetch(MapTiler.about(style, key)) }
            } catch (e: IOException) {
                return ActionResult.Failed(NO_CONNECTION, "MapTiler did not answer")
            }
            if (told.code == 401 || told.code == 403) return ActionResult.Failed(KEY_REFUSED, "MapTiler turned the key down")
            val about = TileJson.read(told.text).takeIf { told.code == 200 } ?: return ActionResult.Failed(NO_ANSWER, "MapTiler answered ${told.code}")
            MapTiler.source(id, name, style, about)
        } else {
            val url = MapSource.tidy(p.text("url") ?: return ActionResult.Failed(INCOMPLETE, "url or provider is missing"))
            MapSource.problem(url)?.let { return ActionResult.Failed(BAD_ADDRESS, "the address will not do: ${it.name.lowercase()}") }
            if (MapSource.liftKeys(url).second.isNotEmpty()) return ActionResult.Failed(BAD_ADDRESS, "the address has a key in it: put {key} there")
            val credit = p.text("credit")?.trim().orEmpty().ifEmpty { return ActionResult.Failed(INCOMPLETE, "credit is empty") }
            MapSource(id, name, url, (p["max_zoom"] as? JsonPrimitive)?.intOrNull ?: MapSource.USUAL_ZOOM, listOf(Credit(credit)))
        }
        try {
            maps.add(map)
        } catch (e: IOException) {
            return ActionResult.Failed(NOT_KEPT, "the list of maps could not be written")
        }
        return ActionResult.Done(buildJsonObject { put("id", id); if (map.keyed) put("has_key", maps.hasKey(map.keyName)) })
    }

    private class MapSourceAction(
        id: String, name: String, description: String, risk: Risk, params: String, example: String, private val body: suspend (JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(
            id, name, description, Json.parseToJsonElement(params).jsonObject, risk, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val LIST = "basemap.source.list"
        const val ADD = "basemap.source.add"
        const val REMOVE = "basemap.source.remove"

        const val INCOMPLETE = "incomplete"
        const val TAKEN = "taken"
        const val BAD_ADDRESS = "bad_address"
        const val NO_KEY = "no_key"
        const val KEY_REFUSED = "key_refused"
        const val NO_CONNECTION = "no_connection"
        const val NO_ANSWER = "no_answer"
        const val NOT_KEPT = "not_kept"

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/** Adds [map], typed by the user with [keys]: the map through its action, the keys beside it. */
internal suspend fun AppGraph.addMap(map: MapSource, keys: List<String>): Outcome {
    if (keys.isNotEmpty()) ownMaps.offer(map.keyName, keys)
    val added = invoke(
        MapSourceActions.ADD,
        buildJsonObject { put("id", map.id); put("name", map.name); put("url", map.url); put("max_zoom", map.maxZoom); put("credit", map.creditText) },
    )
    if (added !is Outcome.Done) ownMaps.withdraw(map.keyName)
    return added
}
