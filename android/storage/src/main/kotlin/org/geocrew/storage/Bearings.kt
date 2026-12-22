package org.geocrew.storage

import kotlin.math.ceil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes

/** The farthest, in metres, a point may be pushed. */
const val MAX_PUSH_METRES = 1_000_000.0

/**
 * Adds to [project] a new layer [name]: from each saved point of [layer] (a
 * multipoint by its first), the place [distance] metres away (or the number
 * in field [distanceField]) at [bearing] degrees clockwise from true north
 * (or field [bearingField]'s), the shortest way on the ellipsoid
 * ([Geodesic.destination]); as that point, or with [asLine] as a line from
 * the point to it, with a vertex every kilometre along the same way. Each
 * keeps the point's values and the bearing and distance used, in fields
 * bearing_deg and distance_m or 方位_度 and 距离_米 by the phone's language.
 * A point whose field has no number, a negative distance or one past
 * [MAX_PUSH_METRES] is left out and counted (no_value), as are lines, areas
 * (not_point) and features with no position (empty). Refused ([NotPoints])
 * for a layer with no points, ([MissingField]) for a field it lacks and
 * ([NothingToMeasure]) when no point could be pushed.
 */
fun pushPointsLayer(
    project: Project,
    layer: String,
    bearing: Double?,
    bearingField: String?,
    distance: Double?,
    distanceField: String?,
    asLine: Boolean,
    name: String,
): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    for (f in listOfNotNull(bearingField, distanceField)) if (store.fields.none { it.name == f }) throw MissingField("$layer has no field $f")
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")
    val lonLat = Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val taken = kept.toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val bearingName = field("bearing_deg", "方位_度")
    val distanceName = field("distance_m", "距离_米")
    var notPoint = 0
    var empty = 0
    var noValue = 0
    val made = ArrayList<Pair<JsonObject, Map<String, JsonElement>>>()
    features.forEachIndexed { i, f ->
        LongWork.at(i, features.size)
        val from = when {
            Shapes.box(f.geometry) == null -> { empty++; null }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; null }
            else -> Shapes.points(lonLat[i]).firstOrNull() ?: run { empty++; null }
        } ?: return@forEachIndexed
        val b = bearing ?: numberOf(f.properties[bearingField!!])
        val d = distance ?: numberOf(f.properties[distanceField!!])
        if (b == null || d == null || d < 0 || d > MAX_PUSH_METRES) {
            noValue++
            return@forEachIndexed
        }
        val positions = if (asLine) {
            val steps = ceil(d / 1000.0).toInt().coerceIn(1, 1000)
            (0..steps).map { k -> Geodesic.destination(from, b, d * k / steps) }
        } else {
            listOf(Geodesic.destination(from, b, d))
        }
        val coordinates = positions.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) }
        val geometry = if (asLine) {
            JsonObject(mapOf("type" to JsonPrimitive("LineString"), "coordinates" to JsonArray(coordinates)))
        } else {
            JsonObject(mapOf("type" to JsonPrimitive("Point"), "coordinates" to coordinates.single()))
        }
        made += geometry to (f.properties.filterKeys { it in kept } + mapOf(bearingName to JsonPrimitive(b), distanceName to JsonPrimitive(d)))
    }
    if (made.isEmpty()) throw NothingToMeasure("no point of $layer has a bearing and distance to go", AnalysisActions.NO_VALUES)
    // Back to the layer's own CRS.
    val back = Crs.transform(made.map { it.first }, Crs.LONGITUDE_LATITUDE, srs)
    var lost = 0
    val rows = made.indices.mapNotNull { k -> back[k]?.let { it to made[k].second } ?: run { lost++; null } }
    val counts = mapOf(ToolResult.NO_VALUE to noValue, ToolResult.NOT_POINT to notPoint, ToolResult.EMPTY to empty, ToolResult.NOT_TRANSFORMED to lost)
    val added = listOf(Field(bearingName, FieldType.REAL), Field(distanceName, FieldType.REAL))
    return Made(
        importRows(project, if (asLine) "LINESTRING" else "POINT", srs, fields + added, rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
