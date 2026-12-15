package org.geocrew.core.project

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * Where features are, for tools that measure in metres around them: their
 * positions, the place a local projection is centred on, and how far apart
 * two places are. Geometries are GeoJSON in longitude and latitude.
 */
object Places {
    /** The mean radius of the Earth, in metres (IUGG). */
    const val EARTH_RADIUS = 6_371_008.8

    /** How far from its centre a layer may reach, in metres, before a local projection measures it too badly. */
    const val MAX_FROM_CENTRE = 500_000.0

    /** Every position (x, y) in [geometry], collections included; positions that are not two finite numbers are skipped. */
    fun positions(geometry: JsonObject?): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        fun walk(e: JsonElement?) {
            val array = e as? JsonArray ?: return
            val first = array.getOrNull(0)
            if (first is JsonPrimitive) {
                val x = first.takeIf { !it.isString }?.doubleOrNull
                val y = (array.getOrNull(1) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
                if (x != null && y != null && x.isFinite() && y.isFinite()) out.add(x to y)
            } else {
                array.forEach(::walk)
            }
        }
        fun geometry(g: JsonObject?) {
            walk(g?.get("coordinates"))
            (g?.get("geometries") as? JsonArray)?.forEach { geometry(it as? JsonObject) }
        }
        geometry(geometry)
        return out
    }

    /** The middle of the box around [geometry]'s positions; null when it has none. */
    fun middle(geometry: JsonObject?): Pair<Double, Double>? {
        val all = positions(geometry).takeIf { it.isNotEmpty() } ?: return null
        return (all.minOf { it.first } + all.maxOf { it.first }) / 2 to (all.minOf { it.second } + all.maxOf { it.second }) / 2
    }

    /**
     * The centre of [geometries] for a local projection: the median of their
     * middles' longitudes and, apart, of their latitudes, so that one feature
     * far off (a point typed as 0, 0) does not move it. Geometries with no
     * position count for nothing; null when none has one.
     */
    fun centre(geometries: List<JsonObject?>): Pair<Double, Double>? {
        val middles = geometries.mapNotNull(::middle)
        if (middles.isEmpty()) return null
        return median(middles.map { it.first }) to median(middles.map { it.second })
    }

    /** The median of [values], not empty: the middle one, or halfway between the two middle ones. */
    fun median(values: List<Double>): Double {
        require(values.isNotEmpty()) { "no values" }
        val sorted = values.sorted()
        val half = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[half] else (sorted[half - 1] + sorted[half]) / 2
    }

    /** The great-circle distance in metres between two places given as longitude and latitude in degrees. */
    fun metresBetween(lon1: Double, lat1: Double, lon2: Double, lat2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val h = sin(dp / 2).let { it * it } + cos(p1) * cos(p2) * sin(dl / 2).let { it * it }
        return 2 * EARTH_RADIUS * asin(min(1.0, sqrt(h)))
    }

    /** How far, in metres, the position of [geometries] farthest from [centre] lies from it; 0 with no position. */
    fun farthest(geometries: List<JsonObject?>, centre: Pair<Double, Double>): Double =
        geometries.flatMap(::positions).maxOfOrNull { (x, y) -> metresBetween(centre.first, centre.second, x, y) } ?: 0.0
}
