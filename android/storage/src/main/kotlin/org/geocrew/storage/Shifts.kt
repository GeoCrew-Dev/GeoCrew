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

/** The farthest a layer is moved east or north at once, in metres. */
const val MAX_SHIFT_METRES = 100_000.0

/**
 * [geometry] (GeoJSON of any type) with every position moved [east] along x
 * and [north] along y; a third coordinate, such as elevation, stays.
 */
fun shiftedGeometry(geometry: JsonObject, east: Double, north: Double): JsonObject {
    fun move(e: JsonElement): JsonElement {
        val a = e as? JsonArray ?: return e
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
        if (a.firstOrNull() is JsonPrimitive) {
            if (x == null || y == null) return a
            return JsonArray(listOf(JsonPrimitive(x + east), JsonPrimitive(y + north)) + a.drop(2))
        }
        return JsonArray(a.map(::move))
    }
    return JsonObject(
        geometry.mapValues { (key, value) ->
            when (key) {
                "coordinates" -> move(value)
                "geometries" -> JsonArray((value as? JsonArray).orEmpty().map { g -> (g as? JsonObject)?.let { shiftedGeometry(it, east, north) } ?: g })
                else -> value
            }
        },
    )
}

/**
 * Adds to [project] a new layer [name]: a copy of the saved features of
 * [layer], with their values, each moved [east] and [north] metres on the
 * ground (west and south below 0; each at most [MAX_SHIFT_METRES]), such as a
 * layer drawn a little off, measured in a projection in metres centred on
 * the layer and taken back into its CRS. Features with no position stay as
 * they are. Like an imported layer it is saved at once and not undone.
 * Throws [NothingToBuffer] when no feature has a position.
 */
fun shiftLayer(project: Project, layer: String, east: Double, north: Double, name: String): Project.Layer {
    require(east.isFinite() && north.isFinite() && kotlin.math.abs(east) <= MAX_SHIFT_METRES && kotlin.math.abs(north) <= MAX_SHIFT_METRES) {
        "move at most $MAX_SHIFT_METRES m each way"
    }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = store.features()
    val placed = features.filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(features.map { it.geometry }, srs, metric)
    val back = Crs.transform(inMetres.map { g -> g?.let { shiftedGeometry(it, east, north) } }, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.mapIndexed { i, f -> (if (f.geometry == null) null else back[i]) to f.properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name)
}
