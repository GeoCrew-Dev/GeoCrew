package org.geocrew.storage

import kotlin.math.atan2
import kotlin.math.hypot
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

/**
 * How a line of [points] ((x, y), in metres) runs from its start to its end:
 * the straight distance between them, the length along it, how many times
 * longer the line is than the straight distance (its sinuosity, 1 for a
 * straight line) and the bearing from start to end in degrees clockwise from
 * north (0 up to 360), as (chord, length, sinuosity, azimuth). Null for
 * fewer than two points or a line that ends where it starts.
 */
fun chordOf(points: List<DoubleArray>): DoubleArray? {
    if (points.size < 2) return null
    val dx = points.last()[0] - points.first()[0]
    val dy = points.last()[1] - points.first()[1]
    val chord = hypot(dx, dy)
    if (chord <= 1e-9) return null
    val length = points.zipWithNext { a, b -> hypot(b[0] - a[0], b[1] - a[1]) }.sum()
    var azimuth = Math.toDegrees(atan2(dx, dy))
    if (azimuth < 0) azimuth += 360.0
    if (azimuth >= 360.0 - 1e-9) azimuth = 0.0
    return doubleArrayOf(chord, length, length / chord, azimuth)
}

/** The lines of a LineString or MultiLineString, as their positions, a line of fewer than two left as it is. */
private fun linePartsOf(geometry: JsonObject?): List<List<JsonArray>> {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
    fun position(e: JsonElement?): JsonArray? {
        val a = e as? JsonArray ?: return null
        if ((a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull == null || (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull == null) return null
        return a
    }
    val parts = when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "LineString" -> listOf(coordinates)
        "MultiLineString" -> coordinates.mapNotNull { it as? JsonArray }
        else -> emptyList()
    }
    return parts.map { part -> part.mapNotNull { position(it) } }
}

/**
 * Adds to [project] a new layer [name] of lines: a straight line from the
 * start to the end of each saved line of [layer] (of each part of a
 * multipart line), such as for the overall trend of a fault or a vein, with
 * the line's values and [chordOf] it, worked out in metres in a projection
 * centred on the layer, in fields named in [language] (首尾距离_米, 线长_米,
 * 曲折度 and 方位角 for zh, chord_m, length_m, sinuosity and azimuth for en;
 * numbered when taken), in the layer's CRS. Lines that end where they start
 * are left out. Like an imported layer it is saved at once and not undone.
 * Gives the layer and how many lines (parts) were left out. Throws
 * [NotLines] for a layer that holds no lines and [NothingToBuffer] when no
 * line has two ends apart.
 */
fun chordLayer(project: Project, layer: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val placed = store.features().filter { f -> linePartsOf(f.geometry).any { it.size >= 2 } }
    if (placed.isEmpty()) throw NothingToBuffer("$layer has no line of two points or more")
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line of two points or more")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(placed.map { it.geometry }, srs, metric)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toMutableSet()
    val zh = language == "zh"
    val added = listOf(if (zh) "首尾距离_米" else "chord_m", if (zh) "线长_米" else "length_m", if (zh) "曲折度" else "sinuosity", if (zh) "方位角" else "azimuth")
        .map { base -> freeField(base, names).also { names.add(it) } }
    val kept = fields.map { it.name }.toSet()
    var leftOut = 0
    val rows = placed.indices.flatMap { i ->
        val parts = linePartsOf(placed[i].geometry)
        val metricParts = linePartsOf(inMetres[i])
        parts.indices.mapNotNull { k ->
            if (parts[k].size < 2) return@mapNotNull null
            val chord = metricParts.getOrNull(k)
                ?.map { doubleArrayOf((it[0] as JsonPrimitive).content.toDouble(), (it[1] as JsonPrimitive).content.toDouble()) }
                ?.let { chordOf(it) }
            if (chord == null) {
                leftOut++
                return@mapNotNull null
            }
            val geometry = buildJsonObject {
                put("type", "LineString")
                put("coordinates", JsonArray(listOf(parts[k].first(), parts[k].last())))
            }
            geometry to (placed[i].properties.filterKeys { it in kept } + added.zip(chord.toList()).associate { (n, v) -> n to JsonPrimitive(v) })
        }
    }
    if (rows.isEmpty()) throw NothingToBuffer("every line of $layer ends where it starts")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in added) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name) to leftOut
}
