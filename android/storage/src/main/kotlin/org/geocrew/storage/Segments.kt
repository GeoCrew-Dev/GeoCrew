package org.geocrew.storage

import android.location.Location
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most segments splitting lines into segments may make. */
const val MAX_SEGMENTS = 50_000

/**
 * The segments of [lines] ((x, y) in one plane), line after line: each pair
 * of vertices next to each other, as the indices of the line and of the
 * segment's first vertex in it. A segment whose two ends are the same place
 * is left out.
 */
fun segmentsOf(lines: List<List<DoubleArray>>): List<Pair<Int, Int>> =
    lines.flatMapIndexed { l, line ->
        (0 until line.size - 1).filter { i -> !line[i].contentEquals(line[i + 1]) }.map { l to it }
    }

/**
 * Which way it is from [from] to [to] (longitude, latitude), in degrees
 * clockwise from true north, 0 up to but not 360, as one sets off along the
 * WGS84 ellipsoid.
 */
fun bearingOf(from: DoubleArray, to: DoubleArray): Double {
    val results = FloatArray(2)
    Location.distanceBetween(from[1], from[0], to[1], to[0], results)
    val bearing = (results[1].toDouble() + 360.0) % 360.0
    return if (bearing >= 360.0) 0.0 else bearing
}

/**
 * The names, in [language], of the fields of a segment's place along its
 * feature (1 for the first), its bearing in degrees and its length in metres:
 * 线段序号, 方位角_度, 长度_米 for zh, segment, azimuth_deg, length_m for en.
 * One [taken] has, in any case, is numbered.
 */
fun segmentFields(language: String, taken: Collection<String>): List<String> {
    val wanted = if (language == "zh") listOf("线段序号", "方位角_度", "长度_米") else listOf("segment", "azimuth_deg", "length_m")
    val names = taken.toMutableList()
    return wanted.map { freeField(it, names).also { n -> names += n } }
}

/**
 * Adds to [project] a new layer [name] of lines: each segment ([segmentsOf])
 * of each saved line, or edge of an area, of [layer], with the feature's
 * values, its place along the feature, the bearing from its first end to its
 * second ([bearingOf]) and its length along the ellipsoid, in fields named in
 * [language] ([segmentFields]), worked out in longitude and latitude whatever
 * the layer's CRS, which the new layer keeps; as x and y only. Like an
 * imported layer it is saved at once and not undone. Throws [OnlyPoints] for
 * a layer of points, [NothingToBuffer] for one with no segment and
 * [TooManyPoints] past [MAX_SEGMENTS].
 */
fun segmentLayer(project: Project, layer: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val features = store.features().filter { it.geometry != null }
    val lines = features.map { linesOf(it.geometry) }
    val total = lines.sumOf { segmentsOf(it).size.toLong() }
    if (total == 0L) throw NothingToBuffer("$layer has no segment")
    if (total > MAX_SEGMENTS) throw TooManyPoints(total, MAX_SEGMENTS)
    val inDegrees = Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE).map { linesOf(it) }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (place, bearing, length) = segmentFields(language, kept)
    fun places(value: Double, n: Int): Double {
        val scale = Math.pow(10.0, n.toDouble())
        return round(value * scale) / scale
    }
    val rows = features.flatMapIndexed { f, feature ->
        val values = feature.properties.filterKeys { it in kept }
        segmentsOf(lines[f]).mapIndexed { n, (l, i) ->
            val a = lines[f][l][i]
            val b = lines[f][l][i + 1]
            // Null when PROJ could not bring the feature into degrees.
            val ends = inDegrees[f].getOrNull(l)?.let { line -> line.getOrNull(i)?.let { s -> line.getOrNull(i + 1)?.let { e -> s to e } } }
            val segment = buildJsonObject {
                put("type", "LineString")
                put("coordinates", buildJsonArray {
                    for (p in listOf(a, b)) add(buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) })
                })
            }
            val measured: Map<String, JsonElement> = mapOf(
                place to JsonPrimitive(n + 1),
                bearing to (ends?.let { (s, e) -> JsonPrimitive(places(bearingOf(s, e), 2) % 360.0) } ?: JsonNull),
                length to (ends?.let { (s, e) -> JsonPrimitive(places(geodesicLength(listOf(s, e)), 2)) } ?: JsonNull),
            )
            segment to (values + measured)
        }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", place); put("type", "integer") })
        add(buildJsonObject { put("name", bearing); put("type", "real") })
        add(buildJsonObject { put("name", length); put("type", "real") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name)
}
