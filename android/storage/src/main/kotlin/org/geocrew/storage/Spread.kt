package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Ellipses
import org.geocrew.core.project.Shapes

/**
 * Adds to [project] two layers: [name], an area for each group of the saved
 * points of [layer] (all of them, or one group for each value of field
 * [groupBy], no value a group of its own), its standard deviational ellipse
 * ([Ellipses], measured on the plane of the layer's frame, [frameOf]) with
 * the group's value, how many points, the half-axes in metres and the major
 * axis's bearing; and [name] with _centre, the groups' mean centres as
 * points with the value and the count. Field names follow the phone's
 * language. A group of fewer than three points or all on one line gives no
 * ellipse and its points are counted (flat); lines and areas (not_point) and
 * features with no position (empty) too. Refused ([NotPoints]) for a layer
 * with no points, ([MissingField]) for a field it lacks and ([Flat]) when no
 * group gives an ellipse.
 */
fun ellipseLayers(project: Project, layer: String, groupBy: String?, name: String): Made {
    val frame = frameOf(project, layer)
    if (frame.features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    val group = groupBy?.let { g -> store.fields.firstOrNull { it.name == g } ?: throw MissingField("$layer has no field $g") }
    val at = Crs.transform(frame.features.map { it.geometry }, frame.srs, frame.metric)
    var notPoint = 0
    var empty = 0
    val groups = LinkedHashMap<String?, MutableList<Shapes.Xy>>()
    val values = HashMap<String?, JsonElement>()
    frame.features.forEachIndexed { i, f ->
        val p = when {
            Shapes.box(f.geometry) == null -> { empty++; null }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; null }
            else -> Shapes.points(at[i]).firstOrNull() ?: run { empty++; null }
        } ?: return@forEachIndexed
        val v = group?.let { f.properties[it.name] }?.takeUnless { it is JsonNull }
        val key = v?.toString()
        values.putIfAbsent(key, v ?: JsonNull)
        groups.getOrPut(key) { mutableListOf() } += p
    }
    val ellipses = groups.mapValues { (_, points) -> Ellipses.of(points) }
    val flat = ellipses.filterValues { it == null }.keys.sumOf { groups.getValue(it).size }
    val made = ellipses.filterValues { it != null }.mapValues { it.value!! }
    if (made.isEmpty()) throw Flat("no group of $layer gives an ellipse: each has fewer than three points or all on one line")

    fun polygon(ring: List<Shapes.Xy>): JsonObject = buildJsonObject {
        put("type", "Polygon")
        putJsonArray("coordinates") { addJsonArray { for (p in ring) addJsonArray { add(p.x); add(p.y) } } }
    }
    fun point(p: Shapes.Xy): JsonObject = buildJsonObject {
        put("type", "Point")
        put("coordinates", buildJsonArray { add(p.x); add(p.y) })
    }
    val keys = made.keys.toList()
    val outlines = Crs.transform(keys.map { polygon(Ellipses.ring(made.getValue(it))) }, frame.metric, frame.srs)
    val centres = Crs.transform(keys.map { point(made.getValue(it).centre) }, frame.metric, frame.srs)
    val zh = chinese()
    val taken = mutableSetOf<String>()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val groupField = group?.let { field(it.name, it.name) }
    val count = field("points", "点数")
    val major = field("major_m", "长半轴_米")
    val minor = field("minor_m", "短半轴_米")
    val bearing = field("bearing_deg", "长轴方向_度")
    val rows = keys.mapIndexed { k, key ->
        val e = made.getValue(key)
        val v = buildMap<String, JsonElement> {
            groupField?.let { put(it, values.getValue(key)) }
            put(count, JsonPrimitive(e.points))
            put(major, JsonPrimitive(e.major))
            put(minor, JsonPrimitive(e.minor))
            put(bearing, JsonPrimitive(e.azimuth))
        }
        outlines[k] to v
    }
    val centreRows = keys.mapIndexed { k, key ->
        centres[k] to buildMap<String, JsonElement> {
            groupField?.let { put(it, values.getValue(key)) }
            put(count, JsonPrimitive(made.getValue(key).points))
        }
    }
    val groupFields = listOfNotNull(group?.let { g -> Field(groupField!!, if (g.type == FieldType.OTHER) FieldType.STRING else g.type) })
    val ellipseLayer = importRows(
        project, "POLYGON", frame.srs,
        groupFields + Field(count, FieldType.INTEGER) + listOf(major, minor, bearing).map { Field(it, FieldType.REAL) }, rows, name,
    )
    val centreLayer = importRows(project, "POINT", frame.srs, groupFields + Field(count, FieldType.INTEGER), centreRows, "${ellipseLayer.name}_${if (chinese()) "中心" else "centre"}")
    val why = when {
        flat > 0 -> ToolResult.FLAT
        notPoint > 0 -> ToolResult.NOT_POINT
        empty > 0 -> ToolResult.EMPTY
        else -> null
    }
    return Made(ellipseLayer, flat + notPoint + empty, why, listOf(centreLayer))
}
