package org.geocrew.storage

import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The names, in [language], of the fields of a point density; numbered against [taken] and each other. */
fun densityFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") listOf("点数", "面积_平方公里", "点密度_每平方公里") else listOf("points", "area_km2", "points_per_km2")
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/** How many points [count] make per square kilometre over [squareMetres], to a hundredth; null for no area. */
fun pointDensity(count: Int, squareMetres: Double): Double? =
    if (squareMetres <= 0) null else round(count / (squareMetres / 1e6) * 100) / 100

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values, how many saved point features of [points] lie within it
 * (a feature of several points counts once when any of them does), its area
 * in square kilometres (on a sphere, as [measureGeometry] measures it, to a
 * millionth) and the [pointDensity], in fields named in [language] by
 * [densityFields], in the layer's CRS (the points are taken into it). Like an
 * imported layer it is saved at once and not undone. Throws [NotAreas],
 * [NotPoints] and [NothingToBuffer] as [countPointsLayer] does.
 */
fun densityLayer(project: Project, layer: String, points: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == points } ?: throw IllegalArgumentException("there is no layer $points")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val pointSrs = by.srs ?: throw NoCrs("$points does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if ("POINT" !in by.geometry?.uppercase().orEmpty()) throw NotPoints("$points holds no points")
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area with a position")
    val located = Crs.transform(project.target(points).store.features().map { it.geometry }, pointSrs, srs)
        .map { pointsOf(it) }
        .filter { it.isNotEmpty() }
    val sizes = Crs.transform(areas.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE).map { measureGeometry(it).area }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (count, size, density) = densityFields(language, kept)
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
        add(buildJsonObject { put("name", size); put("type", "real") })
        add(buildJsonObject { put("name", density); put("type", "real") })
    }.toString()
    val rows = areas.mapIndexed { i, f ->
        val n = located.count { ps -> ps.any { inArea(it, f.geometry) } }
        val metres = sizes[i]
        val added: Map<String, JsonElement> = mapOf(
            count to JsonPrimitive(n),
            size to (metres?.let { JsonPrimitive(round(it) / 1e6) } ?: JsonNull),
            density to (metres?.let { pointDensity(n, it) }?.let { JsonPrimitive(it) } ?: JsonNull),
        )
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name)
}
