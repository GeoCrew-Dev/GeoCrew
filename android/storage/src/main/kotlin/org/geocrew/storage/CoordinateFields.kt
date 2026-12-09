package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.round

/**
 * The names, in [language] and not among [taken], of the two coordinate
 * fields: 东坐标 and 北坐标 (easting and northing) for a projected CRS, 经度
 * and 纬度 (longitude and latitude) otherwise. East and north, not X and Y,
 * as surveying in China calls north X.
 */
fun coordinateFieldNames(language: String, projected: Boolean, taken: Collection<String>): Pair<String, String> {
    val (east, north) = when {
        projected && language == "zh" -> "东坐标" to "北坐标"
        projected -> "easting" to "northing"
        language == "zh" -> "经度" to "纬度"
        else -> "longitude" to "latitude"
    }
    val first = freeField(east, taken)
    return first to freeField(north, taken + first)
}

/**
 * Adds to [project] a copy [name] of point [layer] with two more fields: the
 * position of each saved point (a multipoint's first point) in [srs], such as
 * the Gauss-Krüger coordinates of field points kept in longitude and latitude
 * to hand to a surveyor, to the millimetre in a projected CRS and to 1e-8 of
 * a degree otherwise ([coordinateFieldNames]). The geometry stays as it was,
 * in the layer's CRS. A point with no position, or one that cannot be moved
 * into [srs], keeps empty coordinates. Like an imported layer it is saved at
 * once and not undone. Gives the layer and how many points have no
 * coordinates. Throws [NotPoints] for a layer of lines or areas and
 * [NothingToBuffer] for a layer with no saved feature.
 */
fun coordinateFieldLayer(project: Project, layer: String, srs: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val projected = (Crs.describe(srs)["projected"] as? JsonPrimitive)?.booleanOrNull == true
    val store = project.target(layer).store
    val features = store.features()
    if (features.isEmpty()) throw NothingToBuffer("$layer has no saved feature")

    val xy = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { i, f -> firstPosition(f.geometry)?.let { (x, y) -> xy[2 * i] = x; xy[2 * i + 1] = y } }
    val moved = Crs.transform(from, srs, xy)
    val scale = if (projected) 1_000.0 else 100_000_000.0

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (east, north) = coordinateFieldNames(language, projected, kept)
    var missing = 0
    val rows = features.indices.map { i ->
        val x = moved[2 * i]
        val y = moved[2 * i + 1]
        val known = x.isFinite() && y.isFinite()
        if (!known) missing++
        val added: Map<String, JsonElement> = mapOf(
            east to (if (known) JsonPrimitive(round(x * scale) / scale) else JsonNull),
            north to (if (known) JsonPrimitive(round(y * scale) / scale) else JsonNull),
        )
        features[i].geometry to (features[i].properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (f in listOf(east, north)) add(buildJsonObject { put("name", f); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", from, described, rows, name) to missing
}
