package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The box around [geometry] (GeoJSON) as an area in the same coordinates,
 * corner after corner from the south-west, anticlockwise; null when it has no
 * position or the box has no width or no height (a single point, or a line
 * straight along x or y).
 */
fun envelopeOf(geometry: JsonObject?): JsonObject? {
    val (west, south, east, north) = boxOf(listOf(geometry)) ?: return null
    if (east <= west || north <= south) return null
    fun xy(x: Double, y: Double) = buildJsonArray { add(JsonPrimitive(x)); add(JsonPrimitive(y)) }
    val ring = JsonArray(listOf(xy(west, south), xy(east, south), xy(east, north), xy(west, north), xy(west, south)))
    return buildJsonObject {
        put("type", "Polygon")
        put("coordinates", JsonArray(listOf(ring)))
    }
}

/**
 * Adds to [project] a new layer [name] of areas: the box around each saved
 * feature of [layer] ([envelopeOf]), lined up on the layer's own x and y, with
 * the feature's values, in the layer's CRS. Features whose box has no width or
 * height are left out. Like an imported layer it is saved at once and not
 * undone. Gives the layer and how many features with a position were left
 * out. With [whole], one box around all of them is made instead, with no
 * values, such as the extent of a survey. Throws [OnlyPoints] for a layer of
 * points and [NothingToBuffer] when no feature has a box.
 */
fun envelopeLayer(project: Project, layer: String, name: String, whole: Boolean = false): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val placed = store.features().filter { boxOf(listOf(it.geometry)) != null }
    if (whole) {
        val around = envelopeOf(buildJsonObject {
            put("type", "GeometryCollection")
            put("geometries", JsonArray(placed.mapNotNull { it.geometry }))
        }) ?: throw NothingToBuffer("the features of $layer have no box with width and height")
        return importRows(project, "POLYGON", srs, "[]", listOf(around to emptyMap()), name) to 0
    }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = placed.mapNotNull { f -> envelopeOf(f.geometry)?.let { it to f.properties.filterKeys { k -> k in kept } } }
    if (rows.isEmpty()) throw NothingToBuffer("no feature of $layer has a box with width and height")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (placed.size - rows.size)
}
