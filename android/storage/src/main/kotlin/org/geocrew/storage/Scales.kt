package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most a layer is made larger at once, and the inverse the most it is made smaller. */
const val MAX_SCALE = 100.0

/**
 * [geometry] (GeoJSON of any type) with every position moved [factor] times
 * as far from (0, 0); a third coordinate, such as elevation, stays.
 */
fun scaledGeometry(geometry: JsonObject, factor: Double): JsonObject {
    fun grow(e: JsonElement): JsonElement {
        val a = e as? JsonArray ?: return e
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
        if (a.firstOrNull() is JsonPrimitive) {
            if (x == null || y == null) return a
            return JsonArray(listOf(JsonPrimitive(x * factor), JsonPrimitive(y * factor)) + a.drop(2))
        }
        return JsonArray(a.map(::grow))
    }
    return JsonObject(
        geometry.mapValues { (key, value) ->
            when (key) {
                "coordinates" -> grow(value)
                "geometries" -> JsonArray((value as? JsonArray).orEmpty().map { g -> (g as? JsonObject)?.let { scaledGeometry(it, factor) } ?: g })
                else -> value
            }
        },
    )
}

/**
 * Adds to [project] a new layer [name]: a copy of the saved features of
 * [layer], with their values, made [factor] times as large (below 1 smaller;
 * from 1/[MAX_SCALE] to [MAX_SCALE]) about the middle of the layer's extent,
 * such as a sketch drawn to the wrong scale, scaled in a projection in metres
 * centred on that middle and taken back into its CRS. Features with no
 * position stay as they are. Like an imported layer it is saved at once and
 * not undone. Throws [NothingToBuffer] when no feature has a position.
 */
fun scaleLayer(project: Project, layer: String, factor: Double, name: String): Project.Layer {
    require(factor.isFinite() && factor >= 1 / MAX_SCALE && factor <= MAX_SCALE) { "scale by 1/$MAX_SCALE to $MAX_SCALE" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = store.features()
    val placed = features.filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(features.map { it.geometry }, srs, metric)
    val back = Crs.transform(inMetres.map { g -> g?.let { scaledGeometry(it, factor) } }, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.mapIndexed { i, f -> (if (f.geometry == null) null else back[i]) to f.properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name)
}
