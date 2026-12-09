package org.geocrew.storage

import kotlin.math.hypot
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The most points an average nearest neighbour run compares, each with every other. */
const val MAX_NEIGHBOUR_POINTS = 5_000

/**
 * The average nearest neighbour statistics of [count] points: the mean
 * distance from each to its nearest other point ([observed], in metres), the
 * mean distance points spread at random over [area] (square metres) would
 * have ([expected]), their ratio (the nearest neighbour index, below 1 for
 * points that cluster, above 1 for points that keep apart) and its z score:
 * below −1.96 the points cluster and above 1.96 they keep apart more than
 * chance would at 95% confidence, and in between they could lie at random.
 */
class NearestNeighbourIndex(val count: Int, val observed: Double, val expected: Double, val ratio: Double, val z: Double, val area: Double) {
    /** clustered, dispersed or random, by the z score at 95% confidence. */
    val pattern: String = when {
        z < -1.96 -> "clustered"
        z > 1.96 -> "dispersed"
        else -> "random"
    }

    fun toJson(): JsonObject = buildJsonObject {
        put("count", count)
        put("mean_distance_m", observed)
        put("expected_m", expected)
        put("ratio", ratio)
        put("z", z)
        put("area_m2", area)
        put("pattern", pattern)
    }
}

/**
 * The [NearestNeighbourIndex] of [points] ((x, y) in metres), over the area of
 * the smallest rectangle round them (the [smallestBox], as ArcGIS takes it
 * when given no area), with the standard error 0.26136 / √(n² / area) of
 * Clark and Evans. Points at one place are each other's nearest, 0 apart.
 * Null for fewer than three points or points on one line, which span no area.
 */
fun nearestNeighbourIndex(points: List<DoubleArray>): NearestNeighbourIndex? {
    val n = points.size
    if (n < 3) return null
    val box = smallestBox(points) ?: return null
    val area = (box.length * box.width).takeIf { it > 0 } ?: return null
    var sum = 0.0
    for (i in points.indices) {
        var nearest = Double.POSITIVE_INFINITY
        for (j in points.indices) {
            if (i != j) nearest = minOf(nearest, hypot(points[i][0] - points[j][0], points[i][1] - points[j][1]))
        }
        sum += nearest
    }
    val observed = sum / n
    val expected = 0.5 / sqrt(n / area)
    val error = 0.26136 / sqrt(n.toDouble() * n / area)
    return NearestNeighbourIndex(n, observed, expected, observed / expected, (observed - expected) / error, area)
}

/**
 * The [nearestNeighbourIndex] of the saved point features of [layer] (each by
 * its first point), worked out in metres in a projection centred on them.
 * Throws [NotPoints] for a layer of lines or areas, [TooManyPoints] past
 * [MAX_NEIGHBOUR_POINTS] points with a place and [NothingToBuffer] for fewer
 * than three, or points on one line.
 */
fun nearestNeighbours(project: Project, layer: String): NearestNeighbourIndex {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val placed = project.target(layer).store.features().map { it.geometry }.filter { firstPosition(it) != null }
    if (placed.size > MAX_NEIGHBOUR_POINTS) throw TooManyPoints(placed.size.toLong(), MAX_NEIGHBOUR_POINTS)
    val (longitude, latitude) = middleOf(Crs.transform(placed, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point")
    val points = Crs.transform(placed, srs, localMetres(longitude, latitude)).mapNotNull { firstPosition(it) }
        .map { (x, y) -> doubleArrayOf(x, y) }
    return nearestNeighbourIndex(points) ?: throw NothingToBuffer("the points of $layer are fewer than three or lie on one line")
}
