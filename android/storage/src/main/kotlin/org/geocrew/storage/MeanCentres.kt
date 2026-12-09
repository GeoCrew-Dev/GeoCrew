package org.geocrew.storage

import kotlin.math.sqrt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The mean of [points] ((x, y)) and how far they are from it, as (x, y,
 * standard distance): the square root of the mean of their squared
 * distances to it, each point counted by its weight in [weights] (one each
 * when null; as many as [points], none below 0). Null for no point, or for
 * weights that add up to 0.
 */
fun meanCentre(points: List<DoubleArray>, weights: List<Double>? = null): DoubleArray? {
    if (points.isEmpty()) return null
    val w = weights ?: List(points.size) { 1.0 }
    require(w.size == points.size && w.all { it >= 0 }) { "a weight for each point, none below 0" }
    val total = w.sum()
    if (!(total > 0)) return null
    val x = points.indices.sumOf { w[it] * points[it][0] } / total
    val y = points.indices.sumOf { w[it] * points[it][1] } / total
    val spread = sqrt(points.indices.sumOf { w[it] * ((points[it][0] - x) * (points[it][0] - x) + (points[it][1] - y) * (points[it][1] - y)) } / total)
    return doubleArrayOf(x, y, spread)
}

/**
 * Adds to [project] a new layer [name] of points: the [meanCentre] of the
 * saved features of [layer], each counted once at its centre ([centreOf]),
 * of all of them, or of those of each value of field [by] (those with no
 * value one more), worked out in metres in a projection centred on the
 * layer, with the value of [by], the number of features and the standard
 * distance in metres in fields named in [language] (要素数 and 标准距离_米
 * for zh, features and std_distance_m for en; numbered when [by] has that
 * name), in the layer's CRS. With [weight], each feature counts as much as
 * the number in that field (a number or text that reads as one, 0 or more),
 * such as samples by their grade; a feature with no such number is left
 * out, and so is a group whose weights add up to 0. Features with no
 * position are left out. Like an imported layer it is saved at once and not
 * undone. Gives the layer and how many features with a position were left
 * out for their weight. Throws [MissingField] for a [weight] field the layer
 * does not have and [NothingToBuffer] when no feature has a position (and a
 * weight).
 */
fun meanCentreLayer(project: Project, layer: String, by: String?, name: String, language: String, weight: String? = null): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val group = by?.let { b -> store.fields.singleOrNull { it.name == b } ?: throw IllegalArgumentException("$layer has no field $b") }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    if (weight != null && store.fields.none { it.name == weight }) throw MissingField("$layer has no field $weight")
    val located = store.features().filter { centreOf(it.geometry) != null }
    if (located.isEmpty()) throw NothingToBuffer("$layer has no saved feature with a position")
    val (longitude, latitude) = middleOf(Crs.transform(located.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no saved feature with a position")
    val metric = localMetres(longitude, latitude)
    val centres = Crs.transform(located.map { it.geometry }, srs, metric).map { centreOf(it) }
    val weights = located.map { f -> if (weight == null) 1.0 else numberOf(f.properties[weight])?.takeIf { it.isFinite() && it >= 0 } }
    val withPosition = located.indices.filter { centres[it] != null }
    val placed = withPosition.filter { weights[it] != null }
    if (placed.isEmpty()) throw NothingToBuffer("$layer has no saved feature with a position and a weight")
    val count = freeField(if (language == "zh") "要素数" else "features", listOfNotNull(by))
    val spread = freeField(if (language == "zh") "标准距离_米" else "std_distance_m", listOfNotNull(by, count))
    val groups = placed.groupBy { i -> by?.let { splitKey(located[i].properties[it]) } }.values
        .filter { members -> members.sumOf { weights[it]!! } > 0 }
    if (groups.isEmpty()) throw NothingToBuffer("the weights of $layer add up to 0")
    val means = groups.map { members -> meanCentre(members.map { centres[it]!! }, members.map { weights[it]!! })!! }
    val points: List<JsonObject?> = means.map { m ->
        buildJsonObject {
            put("type", "Point")
            put("coordinates", buildJsonArray { add(JsonPrimitive(m[0])); add(JsonPrimitive(m[1])) })
        }
    }
    val back = Crs.transform(points, metric, srs)
    val rows = groups.indices.filter { back[it] != null }.map { k ->
        back[k] to buildMap<String, JsonElement> {
            if (by != null) put(by, located[groups[k].first()].properties[by] ?: JsonNull)
            put(count, JsonPrimitive(groups[k].size))
            put(spread, JsonPrimitive(means[k][2]))
        }
    }
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
        add(buildJsonObject { put("name", spread); put("type", "real") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name) to withPosition.size - placed.size
}
