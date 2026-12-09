package org.geocrew.storage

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

/** The largest area, in square metres, below which holes are filled: 100 km². */
const val MAX_HOLE_AREA = 100_000_000.0

/**
 * The holes of [geometry] (GeoJSON), each as a Polygon of its ring alone, in
 * the order they are in: a Polygon's rings after its first, then each part's
 * of a MultiPolygon. None for anything else.
 */
fun holesOf(geometry: JsonObject?): List<JsonObject> {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
    val polygons = when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Polygon" -> listOf(coordinates)
        "MultiPolygon" -> coordinates.mapNotNull { it as? JsonArray }
        else -> return emptyList()
    }
    return polygons.flatMap { rings ->
        rings.drop(1).map { ring -> buildJsonObject { put("type", "Polygon"); put("coordinates", JsonArray(listOf(ring))) } }
    }
}

/**
 * [geometry] less the holes for which [fill] (taken in the order of
 * [holesOf]) is true; its outer rings and every coordinate as they were.
 */
fun withoutHoles(geometry: JsonObject, fill: List<Boolean>): JsonObject {
    var next = 0
    fun polygon(e: JsonElement): JsonElement {
        val rings = e as? JsonArray ?: return e
        return JsonArray(rings.filterIndexed { i, _ -> i == 0 || !fill[next++] })
    }
    val coordinates = geometry["coordinates"] as? JsonArray ?: return geometry
    val made = when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Polygon" -> polygon(coordinates)
        "MultiPolygon" -> JsonArray(coordinates.map(::polygon))
        else -> return geometry
    }
    return JsonObject(geometry + ("coordinates" to made))
}

/**
 * Adds to [project] a new layer [name] of the saved areas of [layer] with
 * their holes filled, those under [below] square metres only when given
 * (measured on the sphere, as [sphereArea], whatever the layer's CRS), with
 * their values, in the layer's CRS. Areas with no hole are copied as they
 * are. Like an imported layer it is saved at once and not undone. Gives the
 * layer and how many holes were filled. Throws [NotAreas] for a layer of no
 * areas, [NothingToBuffer] for one with no saved feature and [NoHoles] when
 * no hole is filled.
 */
fun fillHolesLayer(project: Project, layer: String, below: Double?, name: String): Pair<Project.Layer, Int> {
    require(below == null || below > 0 && below <= MAX_HOLE_AREA) { "the area is more than 0, at most $MAX_HOLE_AREA m²" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    val store = project.target(layer).store
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no saved feature")
    val holes = features.map { holesOf(it.geometry) }
    val fill: List<Boolean> = if (below == null) {
        holes.flatten().map { true }
    } else {
        Crs.transform(holes.flatten(), srs, Crs.LONGITUDE_LATITUDE).map { hole ->
            val ring = (((hole?.get("coordinates") as? JsonArray)?.firstOrNull()) as? JsonArray).orEmpty().mapNotNull { p ->
                val xy = p as? JsonArray
                val x = (xy?.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
                val y = (xy?.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
                if (x != null && y != null) doubleArrayOf(x, y) else null
            }
            // A hole that cannot be measured is left as it is.
            hole != null && sphereArea(ring) < below
        }
    }
    val filled = fill.count { it }
    if (filled == 0) throw NoHoles("no hole of $layer is to be filled")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    var at = 0
    val rows = features.mapIndexed { i, f ->
        val mine = fill.subList(at, at + holes[i].size)
        at += holes[i].size
        (if (mine.any { it }) withoutHoles(f.geometry!!, mine) else f.geometry) to f.properties.filterKeys { it in kept }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "POLYGON", srs, described, rows, name) to filled
}

/** No hole of a layer is to be filled. */
class NoHoles(message: String) : Exception(message)
