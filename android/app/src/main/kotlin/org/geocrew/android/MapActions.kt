package org.geocrew.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/** What the map can be asked to do while it is on the screen: only where it looks, nothing in the project. */
interface MapControl {
    /** Shows every shown layer's features and rasters. */
    suspend fun showAll()

    /** Moves to [longitude], [latitude] (WGS84 degrees), as far in as [zoom], or a street's width in when null. */
    suspend fun goTo(longitude: Double, latitude: Double, zoom: Double?)

    /** Turns the map back to north up. */
    suspend fun northUp()
}

/**
 * The map's view tools as actions (ADR 0010), so the AI assistant and plugins
 * can use them too: show all, go to a place, north up. They change only where
 * the map looks, so they run whatever the project is and undo nothing; with
 * no map on the screen they fail. The map's own buttons move it directly, so
 * they never wait behind a long action.
 */
class MapActions {
    /** The map on the screen, set while it shows. */
    @Volatile
    var map: MapControl? = null

    val actions: List<Action> = listOf(
        MapAction(
            SHOW_ALL, "Show all", "Moves the map so that every shown layer's features and rasters are in view",
            """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) { map, _ ->
            map.showAll()
            ActionResult.Done()
        },
        MapAction(
            GO_TO, "Go to",
            "Moves the map to a place given in WGS84 degrees (longitude -180 to 180, latitude -90 to 90), as far in as zoom (0 to 22) " +
                "or a street's width in when zoom is left out",
            """{"type": "object", "additionalProperties": false, "required": ["longitude", "latitude"],
                "properties": {"longitude": {"type": "number"}, "latitude": {"type": "number"}, "zoom": {"type": "number"}}}""",
            """{"longitude": 116.39, "latitude": 39.91}""",
        ) { map, p ->
            val longitude = (p["longitude"] as? JsonPrimitive)?.doubleOrNull
            val latitude = (p["latitude"] as? JsonPrimitive)?.doubleOrNull
            val zoom = (p["zoom"] as? JsonPrimitive)?.doubleOrNull
            val wrong = goToProblem(longitude, latitude, zoom)
            if (wrong != null) return@MapAction ActionResult.Failed(INVALID, wrong)
            map.goTo(longitude!!, latitude!!, zoom)
            ActionResult.Done()
        },
        MapAction(
            NORTH_UP, "North up", "Turns the map back so that north is up",
            """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) { map, _ ->
            map.northUp()
            ActionResult.Done()
        },
    )

    private inner class MapAction(
        id: String,
        name: String,
        description: String,
        params: String,
        example: String,
        private val body: suspend (MapControl, JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(
            id, name, description, Json.parseToJsonElement(params).jsonObject, Risk.VIEW, Stability.PREVIEW,
            examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val shown = map ?: return ActionResult.Failed(NO_MAP, "the map is not on the screen")
            return body(shown, params)
        }
    }

    companion object {
        const val SHOW_ALL = "map.show_all"
        const val GO_TO = "map.go_to"
        const val NORTH_UP = "map.north_up"

        const val NO_MAP = "no_map"
        const val INVALID = "invalid"

        /** What is wrong with a place to go to, for people; null when it is a place on Earth and a zoom the map has. */
        fun goToProblem(longitude: Double?, latitude: Double?, zoom: Double?): String? = when {
            longitude == null || latitude == null -> "longitude and latitude are numbers"
            longitude !in -180.0..180.0 -> "longitude is from -180 to 180"
            latitude !in -90.0..90.0 -> "latitude is from -90 to 90"
            zoom != null && zoom !in 0.0..22.0 -> "zoom is from 0 to 22"
            else -> null
        }
    }
}
