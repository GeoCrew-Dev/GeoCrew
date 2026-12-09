package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The areas of [geometry] (GeoJSON), each as a Polygon of its rings: the
 * Polygon itself or each part of a MultiPolygon. None for anything else.
 */
fun areaParts(geometry: JsonObject?): List<JsonObject> {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
    val polygons = when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Polygon" -> listOf(coordinates)
        "MultiPolygon" -> coordinates.mapNotNull { it as? JsonArray }
        else -> return emptyList()
    }
    return polygons.map { rings -> buildJsonObject { put("type", "Polygon"); put("coordinates", rings) } }
}

/**
 * Adds to [project] a new layer [name] of the saved areas of [layer] less
 * each area (a Polygon, or a part of a MultiPolygon) under [below] square
 * metres, its holes taken off, measured on the sphere as [sphereArea]
 * whatever the layer's CRS, such as the specks left by tracing a map or by
 * an overlay. A feature with no part left is left out; one with no geometry
 * is kept. With their values, in the layer's CRS. Like an imported layer it
 * is saved at once and not undone. Gives the layer and how many areas were
 * left out. Throws [NotAreas] for a layer of no areas, [NothingToBuffer] for
 * one with no saved feature and [NoSmallAreas] when none is under [below].
 */
fun dropSmallAreasLayer(project: Project, layer: String, below: Double, name: String): Pair<Project.Layer, Int> {
    require(below > 0 && below <= MAX_HOLE_AREA) { "the area is more than 0, at most $MAX_HOLE_AREA m²" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    val store = project.target(layer).store
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no saved feature")
    val parts = features.map { areaParts(it.geometry) }
    val small = Crs.transform(parts.flatten(), srs, Crs.LONGITUDE_LATITUDE).map { part ->
        // A part that cannot be measured is kept.
        val rings = partsOf(part ?: return@map false).firstOrNull() ?: return@map false
        sphereArea(rings.firstOrNull().orEmpty()) - rings.drop(1).sumOf { sphereArea(it) } < below
    }
    val dropped = small.count { it }
    if (dropped == 0) throw NoSmallAreas("no area of $layer is under $below m²")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    var at = 0
    val rows = features.indices.mapNotNull { i ->
        val f = features[i]
        val mine = small.subList(at, at + parts[i].size)
        at += parts[i].size
        val values = f.properties.filterKeys { it in kept }
        when {
            mine.none { it } -> f.geometry to values
            mine.all { it } -> null
            else -> {
                val left = parts[i].filterIndexed { j, _ -> !mine[j] }.map { it.getValue("coordinates") }
                val geometry = if (left.size == 1 && (f.geometry?.get("type") as? JsonPrimitive)?.contentOrNull == "Polygon") {
                    buildJsonObject { put("type", "Polygon"); put("coordinates", left.single()) }
                } else {
                    buildJsonObject { put("type", "MultiPolygon"); put("coordinates", JsonArray(left)) }
                }
                geometry to values
            }
        }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "POLYGON", srs, described, rows, name) to dropped
}

/** No area of a layer is small enough to be left out. */
class NoSmallAreas(message: String) : Exception(message)
