package org.geocrew.storage

import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.CoordinateText
import org.geocrew.core.project.Degrees
import org.geocrew.core.project.GaussCrs

/**
 * One place's coordinates, as someone wrote or said them, in every way they are used here: what the assistant asks for
 * instead of working them out (ADR 0011). It looks at nothing but its own parameters, and needs no project.
 */
object CoordinateTool : Action {
    const val ID = "tool.coordinates"

    /** A failure: the coordinates cannot be read, or not in one way only; the message says what is missing. */
    const val UNREAD = "unread_coordinates"

    override val spec = ActionSpec(
        ID, "Convert coordinates",
        "Reads one place's coordinates as they are written (degrees, minutes and seconds in any order; metres of a Gauss-Kruger or UTM zone) and gives " +
            "them as CGCS2000 longitude and latitude, and north and east in its three-degree, six-degree and UTM zones. Give the text as the user wrote it. " +
            "Metres need system with zone, or the central meridian, unless the easting begins with the zone's number: ask the user, never guess. " +
            "Not for Beijing 1954 or Xian 1980, which need the area's own parameters",
        Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "required": ["text"], "properties": {"text": {"type": "string"},
                "system": {"enum": ["gauss3", "gauss6", "utm"]}, "zone": {"type": "integer"}, "meridian": {"type": "number"}}}""",
        ).jsonObject,
        Risk.VIEW, Stability.PREVIEW,
        examples = listOf(Json.parseToJsonElement("""{"text": "北纬34°12′30″ 东经108°45′30″"}""").jsonObject, Json.parseToJsonElement("""{"text": "3765432.1, 501234.5", "system": "gauss3", "zone": 36}""").jsonObject),
    )

    override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
        fun value(key: String) = params[key] as? JsonPrimitive
        val place = try {
            CoordinateText.read(value("text")?.contentOrNull.orEmpty(), value("system")?.contentOrNull, value("zone")?.intOrNull, value("meridian")?.doubleOrNull)
        } catch (e: CoordinateText.Unread) {
            return ActionResult.Failed(UNREAD, e.message.orEmpty())
        }
        val (longitude, latitude) = when (place) {
            is CoordinateText.Geographic -> place.longitude to place.latitude
            is CoordinateText.Projected -> {
                val at = Crs.transform(systemOf(place.zone), Crs.LONGITUDE_LATITUDE, doubleArrayOf(place.east, place.north))
                if (!at.all { it.isFinite() }) return ActionResult.Failed(UNREAD, "these metres are no place in that zone")
                at[0] to at[1]
            }
        }
        return ActionResult.Done(
            buildJsonObject {
                (place as? CoordinateText.Projected)?.let { put("read_as", nameOf(it.zone)) }
                put("longitude", places(longitude, 8))
                put("latitude", places(latitude, 8))
                put("dms", Degrees.dms(kotlin.math.abs(longitude)) + (if (longitude < 0) "W" else "E") + ", " + Degrees.dms(kotlin.math.abs(latitude)) + if (latitude < 0) "S" else "N")
                fun gauss(name: String, zone: CoordinateText.Gauss, number: Int) = putJsonObject(name) {
                    val (east, north) = inZone(zone, longitude, latitude)
                    put("zone", number)
                    put("meridian", zone.meridian.toInt())
                    put("north", places(north, 3))
                    put("east", places(east, 3))
                    put("east_with_zone", places(number * 1e6 + east, 3))
                }
                val three = (longitude / 3).roundToInt()
                if (three in 25..45) gauss("gauss3", CoordinateText.Gauss(three * 3.0, 3), three)
                val six = floor(longitude / 6).toInt() + 1
                if (six in 13..23) gauss("gauss6", CoordinateText.Gauss(six * 6.0 - 3, 6), six)
                // UTM ends short of the poles.
                if (latitude in -80.0..84.0) putJsonObject("utm") {
                    val zone = CoordinateText.Utm(floor((longitude + 180) / 6).toInt().mod(60) + 1, south = latitude < 0)
                    val (east, north) = inZone(zone, longitude, latitude)
                    put("zone", zone.toString())
                    put("north", places(north, 3))
                    put("east", places(east, 3))
                }
            },
        )
    }

    private fun systemOf(zone: CoordinateText.Zone): String = when (zone) {
        is CoordinateText.Gauss -> zone.epsg?.let { "EPSG:$it" } ?: GaussCrs.wkt(zone.meridian)
        is CoordinateText.Utm -> "EPSG:${zone.epsg}"
    }

    private fun nameOf(zone: CoordinateText.Zone): String = when (zone) {
        is CoordinateText.Gauss -> "CGCS2000 Gauss-Kruger, central meridian ${BigDecimal.valueOf(zone.meridian).stripTrailingZeros().toPlainString()}"
        is CoordinateText.Utm -> "UTM $zone"
    }

    private fun inZone(zone: CoordinateText.Zone, longitude: Double, latitude: Double): Pair<Double, Double> =
        Crs.transform(Crs.LONGITUDE_LATITUDE, systemOf(zone), doubleArrayOf(longitude, latitude)).let { it[0] to it[1] }

    private fun places(v: Double, n: Int): BigDecimal = BigDecimal(v).setScale(n, RoundingMode.HALF_UP)
}
