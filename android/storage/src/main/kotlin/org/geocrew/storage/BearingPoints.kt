package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * Adds to [project] a new layer [name] of points: from each saved point
 * feature of [layer] (a multipoint's first point), the point the distance in
 * its [distanceField] (metres, 0 to [MAX_BUFFER_METRES]) away towards the
 * bearing in its [bearingField] (degrees clockwise from north), each a
 * number or text that reads as one, such as an outcrop seen 50 m north-east
 * of a station, with the feature's values, laid out in a projection in
 * metres centred on the layer and taken back into its CRS. Features with no
 * position, or no such number in either field, are left out. Like an
 * imported layer it is saved at once and not undone. Gives the layer and how
 * many were left out. Throws [NotPoints] for a layer of lines or areas,
 * [MissingField] for a field it does not have and [NothingToBuffer] when no
 * point can be placed.
 */
fun bearingPointLayer(project: Project, layer: String, bearingField: String, distanceField: String, name: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    for (f in listOf(bearingField, distanceField)) if (store.fields.none { it.name == f }) throw MissingField("$layer has no field $f")
    val features = store.features()
    val placed = features.filter { firstPosition(it.geometry) != null }
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point with a position")
    val metric = localMetres(longitude, latitude)

    val xy = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { i, f -> firstPosition(f.geometry)?.let { (x, y) -> xy[2 * i] = x; xy[2 * i + 1] = y } }
    val inMetres = Crs.transform(srs, metric, xy)
    val moved = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { i, f ->
        val bearing = numberOf(f.properties[bearingField])?.takeIf { it.isFinite() } ?: return@forEachIndexed
        val metres = numberOf(f.properties[distanceField])?.takeIf { it.isFinite() && it >= 0 && it <= MAX_BUFFER_METRES } ?: return@forEachIndexed
        val x = inMetres[2 * i]
        val y = inMetres[2 * i + 1]
        if (!x.isFinite() || !y.isFinite()) return@forEachIndexed
        bearingLine(x, y, bearing, metres, false)[1].copyInto(moved, 2 * i)
    }
    val back = Crs.transform(metric, srs, moved)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.indices.mapNotNull { i ->
        val x = back[2 * i]
        val y = back[2 * i + 1]
        if (!x.isFinite() || !y.isFinite()) return@mapNotNull null
        val geometry = buildJsonObject {
            put("type", "Point")
            put("coordinates", JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y))))
        }
        (geometry as JsonObject?) to features[i].properties.filterKeys { it in kept }
    }
    if (rows.isEmpty()) throw NothingToBuffer("no point of $layer has a bearing and a distance")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name) to features.size - rows.size
}
