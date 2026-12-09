package org.geocrew.storage

import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most points putting points along lines may make. */
const val MAX_ALONG_POINTS = 10_000

/** A failure: putting points along the lines would make more than [MAX_ALONG_POINTS]. */
class TooManyPoints(val points: Long, most: Int = MAX_ALONG_POINTS) : Exception("that would make $points points, more than $most")

/**
 * The lines of [geometry] (GeoJSON): each line of a line or multi-line, and
 * each ring of an area, as (x, y) in its own coordinates. Empty for points.
 */
fun linesOf(geometry: JsonObject?): List<List<DoubleArray>> {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return emptyList()
    fun xy(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return doubleArrayOf(x, y)
    }
    fun line(e: JsonElement?) = (e as? JsonArray).orEmpty().mapNotNull { xy(it) }
    val coordinates = geometry["coordinates"] as? JsonArray
    return when (type) {
        "LineString" -> listOf(line(coordinates))
        "MultiLineString", "Polygon" -> coordinates.orEmpty().map { line(it) }
        "MultiPolygon" -> coordinates.orEmpty().flatMap { p -> (p as? JsonArray).orEmpty().map { line(it) } }
        "GeometryCollection" -> (geometry["geometries"] as? JsonArray).orEmpty().flatMap { linesOf(it as? JsonObject) }
        else -> emptyList()
    }.filter { it.isNotEmpty() }
}

/** The length of [line], (x, y) in one plane. */
fun planeLength(line: List<DoubleArray>): Double = line.zipWithNext { a, b -> hypot(b[0] - a[0], b[1] - a[1]) }.sum()

/**
 * The places every [every] along [line] ((x, y) in one plane, [every] in its
 * units), from its start: the start itself, then one each [every] on, the end
 * only when it falls on one. Each as (x, y, distance from the start).
 */
fun pointsAlong(line: List<DoubleArray>, every: Double): List<DoubleArray> {
    require(every > 0) { "the distance between points is more than 0" }
    if (line.isEmpty()) return emptyList()
    val made = mutableListOf(doubleArrayOf(line[0][0], line[0][1], 0.0))
    var walked = 0.0
    var next = every
    for ((a, b) in line.zipWithNext()) {
        val length = hypot(b[0] - a[0], b[1] - a[1])
        // A tiny slack so that an end that falls on a whole step is not lost to rounding.
        while (length > 0 && next <= walked + length + 1e-9 * every) {
            val t = ((next - walked) / length).coerceAtMost(1.0)
            made += doubleArrayOf(a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]), next)
            next += every
        }
        walked += length
    }
    return made
}

/**
 * Adds to [project] a new layer [name] of points: along each line of each
 * saved line or area of [layer] (each part and each ring on its own), a point
 * at its start and one every [metres] on (and, with [withEnd], one at its
 * end when no step falls on it, [profilePlaces]), with the feature's values and the
 * distance in metres from the start of its line (to the centimetre) in a field
 * named in [language] (距离_米 for zh, distance_m for en; numbered when taken).
 * Measured in a projection in metres centred on the layer and taken back into
 * the layer's CRS. Like an imported layer it is saved at once and not undone.
 * Throws [OnlyPoints] for a layer of points, [NothingToBuffer] for one with no
 * line and [TooManyPoints] past [MAX_ALONG_POINTS].
 */
fun alongLayer(project: Project, layer: String, metres: Double, name: String, language: String, withEnd: Boolean = false): Project.Layer {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "the distance is at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val features = store.features().filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line")
    val metric = localMetres(longitude, latitude)
    val lines = Crs.transform(features.map { it.geometry }, srs, metric).map { linesOf(it) }
    val count = lines.sumOf { l -> l.sumOf { floor(planeLength(it) / metres).toLong() + if (withEnd) 2 else 1 } }
    if (count == 0L) throw NothingToBuffer("$layer has no line")
    if (count > MAX_ALONG_POINTS) throw TooManyPoints(count)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val distance = freeField(if (language == "zh") "距离_米" else "distance_m", kept)
    val made = features.indices.flatMap { i -> lines[i].flatMap { line -> (if (withEnd) profilePlaces(line, metres) else pointsAlong(line, metres)).map { i to it } } }
    val shapes: List<JsonObject?> = made.map { (_, p) ->
        buildJsonObject {
            put("type", "Point")
            put("coordinates", buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) })
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val rows = made.mapIndexed { j, (i, p) ->
        back[j] to (features[i].properties.filterKeys { it in kept } + (distance to JsonPrimitive(round(p[2] * 100) / 100)))
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", distance); put("type", "real") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name)
}
