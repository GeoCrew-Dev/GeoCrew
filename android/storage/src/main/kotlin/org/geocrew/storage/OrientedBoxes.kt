package org.geocrew.storage

import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * A rectangle turned to fit: its [corners] ((x, y), counterclockwise, not
 * closed), the [length] of its long sides, the [width] of its short ones and
 * the [azimuth] of its long sides in degrees clockwise from the y axis, from
 * 0 up to 180.
 */
class OrientedBox(val corners: List<DoubleArray>, val length: Double, val width: Double, val azimuth: Double)

/**
 * The rectangle of least area around [points] ((x, y)), turned as it fits
 * best: one of its sides lies along a side of their [convexHull]. Null when
 * they span no area (fewer than three, or all on one line).
 */
fun smallestBox(points: List<DoubleArray>): OrientedBox? {
    val hull = convexHull(points)?.dropLast(1) ?: return null
    var best: DoubleArray? = null
    var bestArea = Double.POSITIVE_INFINITY
    for (i in hull.indices) {
        val a = hull[i]
        val b = hull[(i + 1) % hull.size]
        val d = hypot(b[0] - a[0], b[1] - a[1]).takeIf { it > 0 } ?: continue
        val ux = (b[0] - a[0]) / d
        val uy = (b[1] - a[1]) / d
        // Along the side (u) and square to it (v, to the left).
        val us = hull.map { it[0] * ux + it[1] * uy }
        val vs = hull.map { -it[0] * uy + it[1] * ux }
        val area = (us.max() - us.min()) * (vs.max() - vs.min())
        if (area < bestArea - 1e-12 * area) {
            bestArea = area
            best = doubleArrayOf(ux, uy, us.min(), us.max(), vs.min(), vs.max())
        }
    }
    val (ux, uy, u0, u1, v0, v1) = best ?: return null
    fun at(u: Double, v: Double) = doubleArrayOf(u * ux - v * uy, u * uy + v * ux)
    val corners = listOf(at(u0, v0), at(u1, v0), at(u1, v1), at(u0, v1))
    val along = u1 - u0
    val across = v1 - v0
    // The direction of the long sides: u, or v (u turned a quarter left).
    val (dx, dy) = if (along >= across) ux to uy else -uy to ux
    // Just under 180 (from rounding) is north too.
    val azimuth = ((Math.toDegrees(atan2(dx, dy)) % 180 + 180) % 180).let { if (it > 180 - 1e-9) 0.0 else it }
    return OrientedBox(corners, maxOf(along, across), minOf(along, across), azimuth)
}

private operator fun DoubleArray.component6() = this[5]

/**
 * Adds to [project] a new layer [name] of areas: the [smallestBox] around
 * each saved line or area of [layer], worked out in metres in a projection
 * centred on the layer, with the feature's values, the length and width in
 * metres and the azimuth of the long sides (from north, 0 up to 180) in
 * fields named in [language] (长_米, 宽_米 and 长轴方位角 for zh, length_m,
 * width_m and azimuth for en; numbered when taken), in the layer's CRS.
 * Features that span no area (a straight line) are left out. Like an
 * imported layer it is saved at once and not undone. Gives the layer and how
 * many features with a position were left out. With [whole], one rectangle
 * around all of them is made instead, with its measures and no other values.
 * Throws [OnlyPoints] for a layer of points and [NothingToBuffer] when no
 * feature spans an area.
 */
fun orientedBoxLayer(project: Project, layer: String, name: String, language: String, whole: Boolean = false): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" in own.geometry?.uppercase().orEmpty()) throw OnlyPoints("$layer holds points")
    val store = project.target(layer).store
    val placed = store.features().filter { verticesOf(it.geometry).isNotEmpty() }
    if (placed.isEmpty()) throw NothingToBuffer("$layer has no line or area")
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line or area")
    val metric = localMetres(longitude, latitude)
    val corners = Crs.transform(placed.map { it.geometry }, srs, metric).map { g ->
        verticesOf(g).map { doubleArrayOf((it[0] as JsonPrimitive).content.toDouble(), (it[1] as JsonPrimitive).content.toDouble()) }
    }
    val boxes = (if (whole) listOf(corners.flatten()) else corners).map { smallestBox(it) }
    fun xy(p: DoubleArray) = buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }
    val shapes: List<JsonObject?> = boxes.map { box ->
        if (box == null) return@map null
        buildJsonObject {
            put("type", "Polygon")
            put("coordinates", JsonArray(listOf(JsonArray(box.corners.map { xy(it) } + listOf(xy(box.corners.first()))))))
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val zh = language == "zh"
    val length = freeField(if (zh) "长_米" else "length_m", names)
    val width = freeField(if (zh) "宽_米" else "width_m", names + length)
    val azimuth = freeField(if (zh) "长轴方位角" else "azimuth", names + length + width)
    val rows = boxes.indices.filter { back[it] != null && boxes[it] != null }.map { i ->
        val box = boxes[i]!!
        back[i] to (
            (if (whole) emptyMap() else placed[i].properties.filterKeys { it in names }) + mapOf(
                length to JsonPrimitive(box.length),
                width to JsonPrimitive(box.width),
                azimuth to JsonPrimitive(box.azimuth),
            )
            )
    }
    if (rows.isEmpty()) throw NothingToBuffer("no feature of $layer spans an area")
    if (whole) {
        val described = buildJsonArray { for (n in listOf(length, width, azimuth)) add(buildJsonObject { put("name", n); put("type", "real") }) }.toString()
        return importRows(project, "POLYGON", srs, described, rows, name) to 0
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in listOf(length, width, azimuth)) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (placed.size - rows.size)
}
