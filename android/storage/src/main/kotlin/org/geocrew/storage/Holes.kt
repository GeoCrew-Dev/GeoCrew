package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Areas
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapChecked

/** The largest area a tool takes as a limit, in square metres: 100 km². */
const val MAX_AREA_SQUARE_METRES = 100_000_000.0

/** A failure: no hole of a layer is to be filled. */
class NoHoles(message: String) : Exception(message)

/** A failure: no area of a layer is under the size given. */
class NoSmallAreas(message: String) : Exception(message)

/** The Polygons of [geometry]: the Polygon itself or each part of a MultiPolygon, as their rings' coordinates; none for anything else. */
private fun polygonsOf(geometry: JsonObject?): List<JsonArray>? {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return null
    return when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Polygon" -> listOf(coordinates)
        "MultiPolygon" -> coordinates.mapNotNull { it as? JsonArray }
        else -> null
    }
}

private fun polygon(rings: JsonArray): JsonObject = buildJsonObject { put("type", "Polygon"); put("coordinates", rings) }

/** The area of each of [rings] (as Polygons of one ring, in [srs]) in square metres, null for one PROJ cannot take to longitude and latitude. */
private fun ringAreas(rings: List<JsonArray>, srs: String): List<Double?> =
    Crs.transform(rings.map { polygon(JsonArray(listOf(it))) }, srs, Crs.LONGITUDE_LATITUDE).map { g ->
        Shapes.areas(g).firstOrNull()?.let { Areas.ring(it[0]) }
    }

private fun areasLayer(project: Project, layer: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    own.srs ?: throw NoCrs("$layer does not say its CRS")
    val declared = own.geometry?.uppercase().orEmpty()
    if ("POLYGON" !in declared && "GEOMETRY" !in declared) throw NotAreas("$layer holds no areas")
    return own
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * the holes of their areas filled, all of them or, with [below], only those
 * under [below] square metres (on the ellipsoid, [Areas]); outer rings and
 * every other coordinate as they were, with their values, in the layer's
 * CRS. Other features (with no shape, points or lines of a mixed layer, areas
 * with no hole) go along as they are. A hole PROJ cannot measure stays.
 * Refused ([NotAreas]) for a layer that holds no areas and ([NoHoles]) when
 * no hole is filled.
 */
fun fillHolesLayer(project: Project, layer: String, below: Double?, name: String): Made {
    require(below == null || below > 0 && below <= MAX_AREA_SQUARE_METRES) { "the area is more than 0, at most $MAX_AREA_SQUARE_METRES m²" }
    val own = areasLayer(project, layer)
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val holes = features.mapChecked { f -> polygonsOf(f.geometry).orEmpty().flatMap { rings -> rings.drop(1).mapNotNull { it as? JsonArray } } }
    val fill: List<Boolean> = if (below == null) holes.flatten().map { true } else ringAreas(holes.flatten(), own.srs!!).map { it != null && it < below }
    if (fill.none { it }) throw NoHoles("no hole of $layer is to be filled")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    var at = 0
    val rows = features.mapIndexed { i, f ->
        var next = at
        at += holes[i].size
        val values: Map<String, JsonElement> = f.properties.filterKeys { it in names }
        val polygons = polygonsOf(f.geometry) ?: return@mapIndexed f.geometry to values
        val kept = polygons.map { rings ->
            JsonArray(rings.filterIndexed { i, ring -> i == 0 || ring !is JsonArray || !fill[next++] })
        }
        val geometry = if ((f.geometry!!["type"] as JsonPrimitive).content == "Polygon") kept.single() else JsonArray(kept)
        JsonObject(f.geometry!! + ("coordinates" to geometry)) to values
    }
    return Made(importRows(project, own.geometry ?: "POLYGON", own.srs!!, fields, rows, name))
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] less
 * each area (a Polygon, or a part of a MultiPolygon) under [below] square
 * metres, its holes taken off (on the ellipsoid, [Areas]), such as the
 * specks an overlay or tracing leaves. A feature with no part left is not
 * copied and is counted (why: small); every other feature (with no shape,
 * points or lines of a mixed layer, areas PROJ cannot measure) goes along
 * with its values, in the layer's CRS. Refused ([NotAreas]) for a layer that
 * holds no areas and ([NoSmallAreas]) when none is under [below].
 */
fun dropSmallAreasLayer(project: Project, layer: String, below: Double, name: String): Made {
    require(below > 0 && below <= MAX_AREA_SQUARE_METRES) { "the area is more than 0, at most $MAX_AREA_SQUARE_METRES m²" }
    val own = areasLayer(project, layer)
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val parts = features.mapChecked { polygonsOf(it.geometry).orEmpty() }
    val all = parts.flatten()
    val rings = all.map { p -> p.mapNotNull { it as? JsonArray } }
    val ringArea = ringAreas(rings.flatten(), own.srs!!)
    var r = 0
    val small = rings.map { mine ->
        val areas = ringArea.subList(r, r + mine.size)
        r += mine.size
        // A part that cannot be measured stays.
        if (areas.isEmpty() || areas.any { it == null }) false else areas[0]!! - areas.drop(1).sumOf { it!! } < below
    }
    if (small.none { it }) throw NoSmallAreas("no area of $layer is under $below m²")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    var p = 0
    var dropped = 0
    val rows = features.indices.mapNotNull { i ->
        val f = features[i]
        val mine = small.subList(p, p + parts[i].size)
        p += parts[i].size
        val values: Map<String, JsonElement> = f.properties.filterKeys { it in names }
        when {
            mine.none { it } -> f.geometry to values
            mine.all { it } -> { dropped++; null }
            else -> {
                val left = parts[i].filterIndexed { j, _ -> !mine[j] }
                // A Polygon stays a Polygon; a MultiPolygon stays a MultiPolygon, of the parts left.
                JsonObject(f.geometry!! + ("coordinates" to JsonArray(left))) to values
            }
        }
    }
    return Made(importRows(project, own.geometry ?: "POLYGON", own.srs!!, fields, rows, name), dropped, if (dropped > 0) ToolResult.SMALL else null)
}
