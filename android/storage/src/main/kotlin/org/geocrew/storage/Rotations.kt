package org.geocrew.storage

import kotlin.math.cos
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * [geometry] (GeoJSON of any type) with every position turned [degrees]
 * clockwise (as a bearing turns; anticlockwise below 0) about (0, 0); a third
 * coordinate, such as elevation, stays.
 */
fun rotatedGeometry(geometry: JsonObject, degrees: Double): JsonObject {
    val r = Math.toRadians(degrees)
    val c = cos(r)
    val s = sin(r)
    fun turn(e: JsonElement): JsonElement {
        val a = e as? JsonArray ?: return e
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
        if (a.firstOrNull() is JsonPrimitive) {
            if (x == null || y == null) return a
            return JsonArray(listOf(JsonPrimitive(x * c + y * s), JsonPrimitive(y * c - x * s)) + a.drop(2))
        }
        return JsonArray(a.map(::turn))
    }
    return JsonObject(
        geometry.mapValues { (key, value) ->
            when (key) {
                "coordinates" -> turn(value)
                "geometries" -> JsonArray((value as? JsonArray).orEmpty().map { g -> (g as? JsonObject)?.let { rotatedGeometry(it, degrees) } ?: g })
                else -> value
            }
        },
    )
}

/**
 * Adds to [project] a new layer [name]: a copy of the saved features of
 * [layer], with their values, turned [degrees] clockwise (anticlockwise below
 * 0; at most 360 either way) about the middle of the layer's extent, such as
 * a sketch map drawn with north the wrong way, turned in a projection in
 * metres centred on that middle and taken back into its CRS. Features with
 * no position stay as they are. Like an imported layer it is saved at once
 * and not undone. Throws [NothingToBuffer] when no feature has a position.
 */
fun rotateLayer(project: Project, layer: String, degrees: Double, name: String): Project.Layer {
    require(degrees.isFinite() && kotlin.math.abs(degrees) <= 360) { "turn at most 360 degrees either way" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = store.features()
    val placed = features.filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(features.map { it.geometry }, srs, metric)
    val back = Crs.transform(inMetres.map { g -> g?.let { rotatedGeometry(it, degrees) } }, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.mapIndexed { i, f -> (if (f.geometry == null) null else back[i]) to f.properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name)
}
