package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/** The points of [layer] with a plane, grouped by the value of [by] (all in one without it; no value one group more), each with its place. */
internal class Grouped(val srs: String, val by: Field?, val groups: List<Pair<String?, List<Pair<Shapes.Xy, Planes.Plane>>>>, val noValue: Int, val notPoint: Int, val empty: Int)

internal fun grouped(project: Project, layer: String, dipDirection: String, dip: String, by: String?): Grouped {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    needFields(store, layer, dipDirection, dip, by)
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")
    val planes = planesOf(features, dipDirection, dip)
    var noValue = 0
    var notPoint = 0
    var empty = 0
    val groups = LinkedHashMap<String?, MutableList<Pair<Shapes.Xy, Planes.Plane>>>()
    features.forEachIndexed { i, f ->
        val place = Shapes.points(f.geometry).firstOrNull()
        when {
            Shapes.box(f.geometry) == null -> empty++
            Shapes.kind(f.geometry) != Shapes.POINT || place == null -> notPoint++
            planes[i] == null -> noValue++
            else -> {
                val key = by?.let { (f.properties[it] as? JsonPrimitive)?.takeUnless { p -> p is JsonNull }?.contentOrNull?.takeIf { s -> s.isNotBlank() } }
                groups.getOrPut(key) { mutableListOf() } += place to planes[i]!!
            }
        }
    }
    if (groups.isEmpty()) throw NothingToMeasure("no point of $layer has a plane in $dipDirection and $dip", AnalysisActions.NO_VALUES)
    val byField = by?.let { Field(it, FieldType.STRING) }
    return Grouped(srs, byField, groups.map { (k, v) -> k to v.toList() }, noValue, notPoint, empty)
}

/** The middle of [places] (in [srs]): the mean of their longitudes and latitudes, back in [srs]. */
internal fun middleOf(places: List<Shapes.Xy>, srs: String): JsonObject {
    val xy = DoubleArray(places.size * 2)
    places.forEachIndexed { i, p -> xy[2 * i] = p.x; xy[2 * i + 1] = p.y }
    val ll = Crs.transform(srs, Crs.LONGITUDE_LATITUDE, xy)
    val mean = doubleArrayOf(places.indices.sumOf { ll[2 * it] } / places.size, places.indices.sumOf { ll[2 * it + 1] } / places.size)
    val back = Crs.transform(Crs.LONGITUDE_LATITUDE, srs, mean)
    return buildJsonObject {
        put("type", "Point")
        put("coordinates", buildJsonArray { add(back[0]); add(back[1]) })
    }
}

/**
 * Adds to [project] a new layer [name] of points: the mean plane
 * ([Planes.mean]) of the planes of fields [dipDirection] and [dip] of the
 * saved points of [layer], of all of them or of those of each value of field
 * [by] (those with no value one group more), at the middle of them, with the
 * value of [by], the number of planes, the mean dip direction (empty for a
 * mean that is level) and dip, Fisher's k and α95 in fields count,
 * dip_direction, dip, k and alpha95 or 个数, 平均倾向, 平均倾角, 集中系数 and 置信角_度
 * by the phone's language. A level bed with no direction counts. Points whose
 * fields make no plane (no_value), lines and areas (not_point) and features
 * with no place (empty) are left out and counted. Throws [MissingField] for a
 * field the layer lacks, [NotPoints] for a layer with no points and
 * [NothingToMeasure] when no point has a plane.
 */
fun attitudeMeanLayer(project: Project, layer: String, dipDirection: String, dip: String, by: String?, name: String): Made {
    val g = grouped(project, layer, dipDirection, dip, by)
    val zh = chinese()
    val taken = listOfNotNull(by).toMutableSet()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val names = listOf(field("count", "个数"), field("dip_direction", "平均倾向"), field("dip", "平均倾角"), field("k", "集中系数"), field("alpha95", "置信角_度"))
    val rows = g.groups.mapCounted { _, (key, members) ->
        val m = Planes.mean(members.map { it.second })
        val values: List<JsonElement> = listOf(
            JsonPrimitive(members.size),
            m?.plane?.dipDirection?.let { JsonPrimitive(it) } ?: JsonNull,
            m?.plane?.dip?.let { JsonPrimitive(it) } ?: JsonNull,
            m?.k?.let { JsonPrimitive(it) } ?: JsonNull,
            m?.alpha95?.let { JsonPrimitive(it) } ?: JsonNull,
        )
        val own: Map<String, JsonElement> = if (by != null) mapOf(by to (key?.let { JsonPrimitive(it) } ?: JsonNull)) else emptyMap()
        middleOf(members.map { it.first }, g.srs) to (own + names.zip(values).toMap())
    }
    val fields = listOfNotNull(g.by) + Field(names[0], FieldType.INTEGER) + names.drop(1).map { Field(it, FieldType.REAL) }
    val counts = mapOf(ToolResult.NO_VALUE to g.noValue, ToolResult.NOT_POINT to g.notPoint, ToolResult.EMPTY to g.empty)
    return Made(importRows(project, "POINT", g.srs, fields, rows, name), counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}

