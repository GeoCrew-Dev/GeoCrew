package org.geocrew.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/** A step of the GPS track, as the track's own buttons take it. */
enum class TrackStep { START, PAUSE, RESUME, FINISH }

/** What the map can be asked to do while it is on the screen: where it looks, and the GPS track. */
interface MapControl {
    /** Shows every shown layer's features and rasters. */
    suspend fun showAll()

    /** Moves to [longitude], [latitude] (WGS84 degrees), as far in as [zoom], or a street's width in when null. */
    suspend fun goTo(longitude: Double, latitude: Double, zoom: Double?)

    /** Turns the map back to north up. */
    suspend fun northUp()

    /**
     * Takes [step] with the GPS track of the project on the map, as its
     * buttons do: starting asks for location (and notifications) first when
     * they are not granted, finishing asks where the track goes. Null when
     * done, else why not: [MapActions.NO_TRACK], [MapActions.TRACK_ELSEWHERE].
     */
    suspend fun track(step: TrackStep): String?

    /**
     * Shows a measurement of [points] (longitude, latitude) with the measuring
     * tool, as if tapped one by one, and gives what it reads: the line's
     * length in metres, the area in square metres or the azimuth in degrees.
     * Null while a point is being placed or a shape drawn.
     */
    suspend fun measure(mode: MeasureMode, points: List<Pair<Double, Double>>): Double?

    /** Leads the user on foot to [longitude], [latitude] (WGS84 degrees), called [name]: a line on the map, how far and which way. */
    suspend fun guide(longitude: Double, latitude: Double, name: String)

    /** Leads the user along the line feature [fid] of [layer], from its other end with [backwards]; false when it is no line, or the app may not ask where the phone is. */
    suspend fun walk(layer: String, fid: Long, backwards: Boolean): Boolean
}

/**
 * The map's view tools and the GPS track's steps as actions (ADR 0010), so the
 * AI assistant and plugins can use them too: show all, go to a place, north
 * up (they change only where the map looks), and start, pause, go on with or
 * end the track (which goes into the project only once it is saved, as the
 * user chooses). None undoes anything; with no map on the screen they fail.
 * The map's own buttons do the same directly, so they never wait behind a
 * long action.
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
        MapAction(
            MEASURE, "Measure",
            "Measures on the map, as its measuring tool does, and shows it there: kind distance gives the length in metres of the line " +
                "through the points, area the square metres inside them, azimuth the azimuth in degrees from true north from the first " +
                "point to the second. Points are [longitude, latitude] in WGS84 degrees: at least 2 for a distance, 3 for an area, " +
                "exactly 2 for an azimuth, at most $MAX_MEASURED.",
            """{"type": "object", "additionalProperties": false, "required": ["kind", "points"],
                "properties": {"kind": {"type": "string", "enum": ["distance", "area", "azimuth"]},
                "points": {"type": "array", "items": {"type": "array", "items": {"type": "number"}}}}}""",
            """{"kind": "distance", "points": [[116.39, 39.91], [116.40, 39.92]]}""",
        ) { map, p ->
            val kind = (p["kind"] as? JsonPrimitive)?.contentOrNull
            val points = (p["points"] as? JsonArray)?.map { point ->
                (point as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }
            }
            val wrong = measureProblem(kind, points)
            if (wrong != null) return@MapAction ActionResult.Failed(INVALID, wrong)
            val mode = MEASURED.getValue(kind!!)
            val read = map.measure(mode, points!!.map { it!![0]!! to it[1]!! })
                ?: return@MapAction ActionResult.Failed(BUSY, "a point is being placed or a shape drawn on the map")
            ActionResult.Done(
                buildJsonObject {
                    when (mode) {
                        MeasureMode.AREA -> put("square_metres", read)
                        MeasureMode.AZIMUTH -> put("degrees", read)
                        else -> put("metres", read)
                    }
                },
            )
        },
        MapAction(
            GUIDE, "Lead to",
            "Leads the user on foot to a place given in WGS84 degrees (longitude -180 to 180, latitude -90 to 90): a straight line on the map from " +
                "where the phone is, how far it is and which way, until the user closes it. name is what the place is called",
            """{"type": "object", "additionalProperties": false, "required": ["longitude", "latitude"],
                "properties": {"longitude": {"type": "number"}, "latitude": {"type": "number"}, "name": {"type": "string"}}}""",
            """{"longitude": 116.39, "latitude": 39.91, "name": "P1"}""",
        ) { map, p ->
            val longitude = (p["longitude"] as? JsonPrimitive)?.doubleOrNull
            val latitude = (p["latitude"] as? JsonPrimitive)?.doubleOrNull
            val wrong = goToProblem(longitude, latitude, null)
            if (wrong != null) return@MapAction ActionResult.Failed(INVALID, wrong)
            map.guide(longitude!!, latitude!!, (p["name"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            ActionResult.Done()
        },
        MapAction(
            WALK, "Lead along a line",
            "Leads the user on foot along the line feature fid of layer (a planned route, a track, a line drawn): the map shows how far they have come and how far it still is, and the phone buzzes and speaks when they " +
                "stray too far from it. From its end to its beginning with backwards",
            """{"type": "object", "additionalProperties": false, "required": ["layer", "fid"],
                "properties": {"layer": {"type": "string"}, "fid": {"type": "integer"}, "backwards": {"type": "boolean"}}}""",
            """{"layer": "路线", "fid": 3}""",
        ) { map, p ->
            val layer = (p["layer"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val fid = (p["fid"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: -1
            if (map.walk(layer, fid, (p["backwards"] as? JsonPrimitive)?.contentOrNull == "true")) ActionResult.Done() else ActionResult.Failed(NO_LINE, "that is no line on the map, or the app may not ask where the phone is")
        },
        trackAction(TRACK_START, "Start track", "Starts recording a GPS track for the open project, or goes on with a paused one; the user may first be asked for location", TrackStep.START),
        trackAction(TRACK_PAUSE, "Pause track", "Stops recording the GPS track for a while; it stays, to go on with or to save", TrackStep.PAUSE),
        trackAction(TRACK_RESUME, "Resume track", "Goes on recording a paused GPS track", TrackStep.RESUME),
        trackAction(
            TRACK_FINISH, "Finish track",
            "Ends the GPS track and asks the user which line layer it goes into; nothing is saved until they choose", TrackStep.FINISH,
        ),
    )

    private fun trackAction(id: String, name: String, description: String, step: TrackStep) = MapAction(
        id, name, description, """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}", Risk.EDIT,
    ) { map, _ ->
        when (val why = map.track(step)) {
            null -> ActionResult.Done()
            NO_TRACK -> ActionResult.Failed(NO_TRACK, "there is no track for this project")
            TRACK_ELSEWHERE -> ActionResult.Failed(TRACK_ELSEWHERE, "a track for another project is being recorded")
            else -> ActionResult.Failed(why, "the track cannot take that step now")
        }
    }

    private inner class MapAction(
        id: String,
        name: String,
        description: String,
        params: String,
        example: String,
        risk: Risk = Risk.VIEW,
        private val body: suspend (MapControl, JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(
            id, name, description, Json.parseToJsonElement(params).jsonObject, risk, Stability.PREVIEW,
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
        const val TRACK_START = "track.start"
        const val TRACK_PAUSE = "track.pause"
        const val TRACK_RESUME = "track.resume"
        const val TRACK_FINISH = "track.finish"
        const val MEASURE = "map.measure"
        const val GUIDE = "map.guide"
        const val WALK = "map.walk"

        const val NO_MAP = "no_map"
        const val NO_LINE = "no_line"
        const val INVALID = "invalid"
        const val NO_TRACK = "no_track"
        const val TRACK_ELSEWHERE = "track_elsewhere"
        const val BUSY = "busy"

        /** The most points one measurement takes. */
        const val MAX_MEASURED = 1000

        private val MEASURED = mapOf("distance" to MeasureMode.DISTANCE, "area" to MeasureMode.AREA, "azimuth" to MeasureMode.AZIMUTH)

        /** What is wrong with a measurement asked for, for people; null when [points] fit [kind] and are all on Earth. */
        fun measureProblem(kind: String?, points: List<List<Double?>?>?): String? {
            val least = when (kind) {
                "distance" -> 2
                "area" -> 3
                "azimuth" -> 2
                else -> return "kind is distance, area or azimuth"
            }
            if (points == null) return "points is a list of [longitude, latitude]"
            if (kind == "azimuth" && points.size != 2) return "an azimuth is from one point to another: 2 points"
            if (points.size < least) return "a $kind takes at least $least points"
            if (points.size > MAX_MEASURED) return "at most $MAX_MEASURED points"
            for (point in points) {
                if (point == null || point.size != 2) return "each point is [longitude, latitude]"
                goToProblem(point[0], point[1], null)?.let { return it }
            }
            return null
        }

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
