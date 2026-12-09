package org.geocrew.storage

import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The distance from [p] to the segment from [a] to [b], all (x, y) in one plane. */
private fun toSegment(p: DoubleArray, a: DoubleArray, b: DoubleArray): Double {
    val dx = b[0] - a[0]
    val dy = b[1] - a[1]
    val length = dx * dx + dy * dy
    val t = if (length == 0.0) 0.0 else (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / length).coerceIn(0.0, 1.0)
    return hypot(p[0] - (a[0] + t * dx), p[1] - (a[1] + t * dy))
}

/**
 * The distance from [point] (x, y) to [geometry] (GeoJSON in the same plane
 * coordinates): to its nearest point, the nearest place on its lines, or 0
 * within its areas and else the nearest place on their edges. Null when the
 * geometry has no position.
 */
fun distanceTo(point: DoubleArray, geometry: JsonObject?): Double? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return null
    if (type == "GeometryCollection") {
        return (geometry["geometries"] as? JsonArray).orEmpty().mapNotNull { distanceTo(point, it as? JsonObject) }.minOrNull()
    }
    fun xy(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return doubleArrayOf(x, y)
    }
    fun line(e: JsonElement?) = (e as? JsonArray).orEmpty().mapNotNull { xy(it) }
    fun alongLines(lines: List<List<DoubleArray>>): Double? = lines.flatMap { l ->
        if (l.size == 1) listOf(hypot(point[0] - l[0][0], point[1] - l[0][1])) else l.zipWithNext { a, b -> toSegment(point, a, b) }
    }.minOrNull()
    val coordinates = geometry["coordinates"] as? JsonArray
    return when (type) {
        "Point" -> xy(coordinates)?.let { hypot(point[0] - it[0], point[1] - it[1]) }
        "MultiPoint" -> coordinates.orEmpty().mapNotNull { xy(it) }.minOfOrNull { hypot(point[0] - it[0], point[1] - it[1]) }
        "LineString" -> alongLines(listOf(line(coordinates)))
        "MultiLineString" -> alongLines(coordinates.orEmpty().map { line(it) })
        "Polygon", "MultiPolygon" -> if (inArea(point, geometry)) 0.0 else {
            val rings = if (type == "Polygon") coordinates.orEmpty().map { line(it) } else coordinates.orEmpty().flatMap { p -> (p as? JsonArray).orEmpty().map { line(it) } }
            alongLines(rings)
        }
        else -> null
    }
}

/** The place on the segment from [a] to [b] nearest [p], all (x, y) in one plane. */
private fun onSegment(p: DoubleArray, a: DoubleArray, b: DoubleArray): DoubleArray {
    val dx = b[0] - a[0]
    val dy = b[1] - a[1]
    val length = dx * dx + dy * dy
    val t = if (length == 0.0) 0.0 else (((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / length).coerceIn(0.0, 1.0)
    return doubleArrayOf(a[0] + t * dx, a[1] + t * dy)
}

/**
 * The place of [geometry] (GeoJSON in the same plane coordinates as [point])
 * nearest [point]: its nearest point, the nearest place on its lines, or
 * [point] itself within its areas and else the nearest place on their edges.
 * As far from [point] as [distanceTo] says. Null when the geometry has no
 * position.
 */
fun closestOn(point: DoubleArray, geometry: JsonObject?): DoubleArray? {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return null
    fun far(q: DoubleArray) = hypot(point[0] - q[0], point[1] - q[1])
    if (type == "GeometryCollection") {
        return (geometry["geometries"] as? JsonArray).orEmpty().mapNotNull { closestOn(point, it as? JsonObject) }.minByOrNull { far(it) }
    }
    if ((type == "Polygon" || type == "MultiPolygon") && inArea(point, geometry)) return point.copyOf()
    val lines = linesOf(geometry)
    return lines.flatMap { l ->
        if (l.size == 1) listOf(l[0]) else l.zipWithNext { a, b -> onSegment(point, a, b) }
    }.minByOrNull { far(it) } ?: pointsOf(geometry).minByOrNull { far(it) }
}

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer], with its values, the distance in metres (to the centimetre) to the
 * nearest saved feature of [to] (another feature when [to] is [layer] itself),
 * and when [field] is given that feature's value of it, in fields named in
 * [language] (最近距离_米 and 最近_ and the field for zh, nearest_m and
 * nearest_ and the field for en; numbered when taken). Measured in a
 * projection in metres centred on the two layers; a point feature of several
 * points goes by the nearest of them. In the layer's CRS. With [lines], a
 * layer of lines instead, each from the point to the nearest place of that
 * feature (none for a point within an area or right on the place). Like an
 * imported layer it is saved at once and not undone. With [within] (metres,
 * more than 0, at most [MAX_BUFFER_METRES]), only the points at most that far
 * away are kept, such as the samples within 50 m of a fault. Gives the layer
 * and how many points were left out for being further. Throws [NotPoints]
 * for a [layer] of no points, [NothingToBuffer] for a [layer] with no point,
 * [NoArea] for a [to] with nothing to measure to and [NoneWithin] when no
 * point is within [within].
 */
fun nearestLayer(
    project: Project,
    layer: String,
    to: String,
    field: String?,
    name: String,
    language: String,
    lines: Boolean = false,
    within: Double? = null,
): Pair<Project.Layer, Int> {
    require(within == null || within > 0 && within <= MAX_BUFFER_METRES) { "within is more than 0 and at most $MAX_BUFFER_METRES" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val other = project.layers.firstOrNull { it.name == to } ?: throw IllegalArgumentException("there is no layer $to")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val toSrs = other.srs ?: throw NoCrs("$to does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    val toStore = project.target(to).store
    val carried = field?.let { f -> toStore.fields.singleOrNull { it.name == f } ?: throw IllegalArgumentException("$to has no field $f") }
    require(carried?.type != FieldType.OTHER) { "$field is not a field GeoCrew can edit" }
    val points = store.features().filter { pointsOf(it.geometry).isNotEmpty() }
    if (points.isEmpty()) throw NothingToBuffer("$layer has no point")
    val targets = toStore.features().filter { it.geometry != null }
    if (targets.isEmpty()) throw NoArea("$to has nothing to measure to")
    val inDegrees = Crs.transform(points.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(targets.map { it.geometry }, toSrs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no point")
    val metric = localMetres(longitude, latitude)
    val from = Crs.transform(points.map { it.geometry }, srs, metric)
    val onto = Crs.transform(targets.map { it.geometry }, toSrs, metric)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val taken = fields.map { it.name }.toMutableList()
    val distance = freeField(if (language == "zh") "最近距离_米" else "nearest_m", taken).also { taken += it }
    val value = carried?.let { freeField((if (language == "zh") "最近_" else "nearest_") + it.name, taken) }
    val kept = fields.map { it.name }.toSet()
    val links = mutableListOf<JsonObject?>()
    val keep = mutableListOf<Boolean>()
    val rows = points.mapIndexed { i, f ->
        var best: Double? = null
        var nearest: org.geocrew.core.edit.Feature? = null
        var link: JsonObject? = null
        for ((j, t) in targets.withIndex()) {
            if (to == layer && t.fid == f.fid) continue
            val d = pointsOf(from[i]).mapNotNull { distanceTo(it, onto[j]) }.minOrNull() ?: continue
            if (best == null || d < best) {
                best = d
                nearest = t
                if (lines) {
                    val start = pointsOf(from[i]).minByOrNull { distanceTo(it, onto[j]) ?: Double.POSITIVE_INFINITY }
                    val end = start?.let { closestOn(it, onto[j]) }
                    link = if (start == null || end == null || (start[0] == end[0] && start[1] == end[1])) null else buildJsonObject {
                        put("type", "LineString")
                        put("coordinates", buildJsonArray { for (q in listOf(start, end)) add(buildJsonArray { add(JsonPrimitive(q[0])); add(JsonPrimitive(q[1])) }) })
                    }
                }
            }
        }
        links += link
        val values = f.properties.filterKeys { it in kept } + buildMap<String, JsonElement> {
            put(distance, best?.let { JsonPrimitive(round(it * 100) / 100) } ?: JsonNull)
            if (value != null && carried != null) put(value, nearest?.properties?.get(carried.name) ?: JsonNull)
        }
        keep += within == null || best != null && best <= within
        f.geometry to values
    }
    if (keep.none { it }) throw NoneWithin("no point of $layer is within $within m of $to")
    fun <T> keptOf(all: List<T>) = all.filterIndexed { i, _ -> keep[i] }
    val leftOut = keep.count { !it }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", distance); put("type", "real") })
        if (value != null && carried != null) add(buildJsonObject { put("name", value); put("type", carried.type.name.lowercase()) })
    }.toString()
    if (!lines) return importRows(project, own.geometry ?: "POINT", srs, described, keptOf(rows), name) to leftOut
    val back = Crs.transform(links, metric, srs)
    return importRows(project, "LINESTRING", srs, described, keptOf(rows.mapIndexed { i, (_, values) -> back[i] to values }), name) to leftOut
}

/** No point is within the distance asked for. */
class NoneWithin(message: String) : Exception(message)
