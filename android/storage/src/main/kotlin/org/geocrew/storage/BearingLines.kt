package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.cos
import kotlin.math.sin

/** The layer has no field of the name asked for. */
class MissingField(message: String) : Exception(message)

/**
 * A line from ([x], [y]), in a projection in metres, [metres] long towards
 * [degrees] (a bearing, clockwise from north, which is up); with [both] it is
 * centred on the place instead, half each way.
 */
fun bearingLine(x: Double, y: Double, degrees: Double, metres: Double, both: Boolean): List<DoubleArray> {
    val r = Math.toRadians(degrees)
    val east = sin(r)
    val north = cos(r)
    val back = if (both) metres / 2 else 0.0
    val ahead = metres - back
    return listOf(doubleArrayOf(x - back * east, y - back * north), doubleArrayOf(x + ahead * east, y + ahead * north))
}

/**
 * Adds to [project] a new layer [name] of lines: from each saved point
 * feature of [layer] (a multipoint's first point), a line [metres] long
 * towards the bearing in its [field] (degrees clockwise from north; a number,
 * or text that reads as one), or centred on it with [both], such as the
 * strike or dip direction of an attitude drawn on the map, with the feature's
 * values, laid out in a projection in metres centred on the layer and taken
 * back into its CRS. Features with no position or no number in the field are
 * left out. Like an imported layer it is saved at once and not undone. Gives
 * the layer and how many were left out. Throws [NotPoints] for a layer of
 * lines or areas, [MissingField] for a field it does not have and
 * [NothingToBuffer] when no point has a position.
 */
fun bearingLayer(project: Project, layer: String, field: String, metres: Double, both: Boolean, name: String): Pair<Project.Layer, Int> {
    require(metres.isFinite() && metres > 0 && metres <= MAX_BUFFER_METRES) { "a line from 0 to $MAX_BUFFER_METRES m" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    if (store.fields.none { it.name == field }) throw MissingField("$layer has no field $field")
    val features = store.features()
    val placed = features.filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point with a position")
    val metric = localMetres(longitude, latitude)

    // Each point in metres, its line laid out there, and the ends taken back.
    val xy = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { i, f -> firstPosition(f.geometry)?.let { (x, y) -> xy[2 * i] = x; xy[2 * i + 1] = y } }
    val inMetres = Crs.transform(srs, metric, xy)
    val ends = DoubleArray(features.size * 4) { Double.NaN }
    features.forEachIndexed { i, f ->
        val bearing = numberOf(f.properties[field]) ?: return@forEachIndexed
        val x = inMetres[2 * i]
        val y = inMetres[2 * i + 1]
        if (!x.isFinite() || !y.isFinite()) return@forEachIndexed
        val (a, b) = bearingLine(x, y, bearing, metres, both)
        a.copyInto(ends, 4 * i)
        b.copyInto(ends, 4 * i + 2)
    }
    val back = Crs.transform(metric, srs, ends)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.indices.mapNotNull { i ->
        val line = (0 until 4).map { back[4 * i + it] }
        if (line.any { !it.isFinite() }) return@mapNotNull null
        val geometry = buildJsonObject {
            put("type", "LineString")
            put("coordinates", JsonArray(listOf(JsonArray(listOf(JsonPrimitive(line[0]), JsonPrimitive(line[1]))), JsonArray(listOf(JsonPrimitive(line[2]), JsonPrimitive(line[3]))))))
        }
        (geometry as JsonObject?) to features[i].properties.filterKeys { it in kept }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name) to features.size - rows.size
}
