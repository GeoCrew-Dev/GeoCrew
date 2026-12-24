package org.geocrew.core.project.maps

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * GCJ-02, the shifted coordinates Chinese providers draw their maps in (ADR
 * 0015): 40 to 700 metres off, by a formula that is known but was never
 * published by who made it. Only what is drawn over such a map is moved
 * ([shown]), and what is tapped on it is moved back ([real]): nothing that is
 * kept, sent or exported ever has these coordinates. The formula and how good
 * the way back is: docs/spikes/m1-gcj.md.
 */
object Gcj02 {
    /** Where a map in GCJ-02 has what truly is at [longitude], [latitude]; the same outside the box round China the formula is for. */
    fun shown(longitude: Double, latitude: Double): Pair<Double, Double> {
        if (longitude !in WEST..EAST || latitude !in SOUTH..NORTH) return longitude to latitude
        val x = longitude - 105
        val y = latitude - 35
        val root = 0.1 * sqrt(abs(x))
        val waves = (20 * sin(6 * x * PI) + 20 * sin(2 * x * PI)) * 2 / 3
        val north = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 2 * root + waves +
            (20 * sin(y * PI) + 40 * sin(y / 3 * PI)) * 2 / 3 + (160 * sin(y / 12 * PI) + 320 * sin(y * PI / 30)) * 2 / 3
        val east = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + root + waves +
            (20 * sin(x * PI) + 40 * sin(x / 3 * PI)) * 2 / 3 + (150 * sin(x / 12 * PI) + 300 * sin(x / 30 * PI)) * 2 / 3
        // From metres to degrees, on Krassowsky's ellipsoid.
        val phi = latitude * PI / 180
        val magic = 1 - SQUARE * sin(phi) * sin(phi)
        return longitude + east * 180 / (AXIS / sqrt(magic) * cos(phi) * PI) to latitude + north * 180 / (AXIS * (1 - SQUARE) / (magic * sqrt(magic)) * PI)
    }

    /** What truly is where a map in GCJ-02 has [longitude], [latitude]: the way back from [shown], good to micrometres. */
    fun real(longitude: Double, latitude: Double): Pair<Double, Double> {
        var x = longitude
        var y = latitude
        repeat(STEPS) {
            val (east, north) = shown(x, y)
            x -= east - longitude
            y -= north - latitude
        }
        return x to y
    }

    /** [geoJson], a geometry, a feature or a collection of them, with every position [moved]; all else in it as it is. */
    fun moved(geoJson: JsonObject, moved: (Double, Double) -> Pair<Double, Double>): JsonObject = JsonObject(
        geoJson.mapValues { (key, value) ->
            when {
                key == "coordinates" -> positions(value, moved)
                value is JsonObject && key == "geometry" -> moved(value, moved)
                value is JsonArray && (key == "features" || key == "geometries") -> JsonArray(value.map { if (it is JsonObject) moved(it, moved) else it })
                else -> value
            }
        },
    )

    private fun positions(value: JsonElement, moved: (Double, Double) -> Pair<Double, Double>): JsonElement {
        if (value !is JsonArray) return value
        if (value.firstOrNull() !is JsonPrimitive) return JsonArray(value.map { positions(it, moved) })
        val x = (value[0] as JsonPrimitive).doubleOrNull ?: return value
        val y = (value.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return value
        val (east, north) = moved(x, y)
        // The height, if any, stays.
        return JsonArray(listOf(JsonPrimitive(east), JsonPrimitive(north)) + value.drop(2))
    }

    private const val AXIS = 6_378_245.0
    private const val SQUARE = 0.00669342162296594323
    private const val WEST = 72.004
    private const val EAST = 137.8347
    private const val SOUTH = 0.8293
    private const val NORTH = 55.8271
    private const val STEPS = 5
}
