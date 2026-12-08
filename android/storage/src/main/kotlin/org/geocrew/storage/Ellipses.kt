package org.geocrew.storage

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * How [points] ((x, y)) spread around their mean: one standard deviation
 * along the way they spread most and across it, as (x, y of the mean, the
 * standard deviation along, across, and the azimuth of the way along in
 * degrees clockwise from the y axis, from 0 up to 180). Null for fewer than
 * three points or points all on one line.
 */
fun spreadEllipse(points: List<DoubleArray>): DoubleArray? {
    if (points.size < 3) return null
    val n = points.size
    val mx = points.sumOf { it[0] } / n
    val my = points.sumOf { it[1] } / n
    val a = points.sumOf { (it[0] - mx) * (it[0] - mx) } / n
    val c = points.sumOf { (it[1] - my) * (it[1] - my) } / n
    val b = points.sumOf { (it[0] - mx) * (it[1] - my) } / n
    val half = sqrt(((a - c) / 2) * ((a - c) / 2) + b * b)
    val major = (a + c) / 2 + half
    val minor = (a + c) / 2 - half
    if (minor <= 1e-12 * major) return null
    // The angle of the way along from the x axis, anticlockwise.
    val theta = 0.5 * atan2(2 * b, a - c)
    // Just under 180 (from rounding) is north too.
    val azimuth = (((90 - Math.toDegrees(theta)) % 180 + 180) % 180).let { if (it > 180 - 1e-9) 0.0 else it }
    return doubleArrayOf(mx, my, sqrt(major), sqrt(minor), azimuth)
}

/** How many points the ellipses of [ellipseLayer] are drawn with. */
const val ELLIPSE_SIDES = 72

/**
 * Adds to [project] a new layer [name] of areas: the [spreadEllipse] of the
 * saved features of [layer], each counted once at its centre ([centreOf]),
 * of all of them, or of those of each value of field [by] (those with no
 * value one more), worked out in metres in a projection centred on the
 * layer and drawn with [ELLIPSE_SIDES] sides, with the value of [by], the
 * number of features, the standard deviations along and across in metres
 * and the azimuth of the way along in fields named in [language] (要素数,
 * 长半轴_米, 短半轴_米 and 长轴方位角 for zh, features, major_m, minor_m and
 * azimuth for en; numbered when [by] has that name), in the layer's CRS.
 * Groups of fewer than three features or all on one line are left out. Like
 * an imported layer it is saved at once and not undone. Gives the layer and
 * how many groups were left out. Throws [NothingToBuffer] when no group has
 * an ellipse.
 */
fun ellipseLayer(project: Project, layer: String, by: String?, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val group = by?.let { b -> store.fields.singleOrNull { it.name == b } ?: throw IllegalArgumentException("$layer has no field $b") }
    require(group?.type != FieldType.OTHER) { "$by is not a field GeoCrew can edit" }
    val located = store.features().filter { centreOf(it.geometry) != null }
    if (located.isEmpty()) throw NothingToBuffer("$layer has no saved feature with a position")
    val (longitude, latitude) = middleOf(Crs.transform(located.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no saved feature with a position")
    val metric = localMetres(longitude, latitude)
    val centres = Crs.transform(located.map { it.geometry }, srs, metric).map { centreOf(it) }
    val placed = located.indices.filter { centres[it] != null }
    val groups = placed.groupBy { i -> by?.let { splitKey(located[i].properties[it]) } }.values.toList()
    val ellipses = groups.map { members -> spreadEllipse(members.map { centres[it]!! }) }
    val shapes: List<JsonObject?> = ellipses.map { e ->
        if (e == null) return@map null
        val theta = Math.toRadians(90 - e[4])
        val ring = (0..ELLIPSE_SIDES).map { k ->
            val t = 2 * PI * (k % ELLIPSE_SIDES) / ELLIPSE_SIDES
            val u = e[2] * cos(t)
            val v = e[3] * sin(t)
            buildJsonArray {
                add(JsonPrimitive(e[0] + u * cos(theta) - v * sin(theta)))
                add(JsonPrimitive(e[1] + u * sin(theta) + v * cos(theta)))
            }
        }
        buildJsonObject {
            put("type", "Polygon")
            put("coordinates", JsonArray(listOf(JsonArray(ring))))
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val zh = language == "zh"
    val taken = listOfNotNull(by)
    val count = freeField(if (zh) "要素数" else "features", taken)
    val major = freeField(if (zh) "长半轴_米" else "major_m", taken + count)
    val minor = freeField(if (zh) "短半轴_米" else "minor_m", taken + count + major)
    val azimuth = freeField(if (zh) "长轴方位角" else "azimuth", taken + count + major + minor)
    val rows = groups.indices.filter { back[it] != null && ellipses[it] != null }.map { k ->
        val e = ellipses[k]!!
        back[k] to buildMap<String, JsonElement> {
            if (by != null) put(by, located[groups[k].first()].properties[by] ?: JsonNull)
            put(count, JsonPrimitive(groups[k].size))
            put(major, JsonPrimitive(e[2]))
            put(minor, JsonPrimitive(e[3]))
            put(azimuth, JsonPrimitive(e[4]))
        }
    }
    if (rows.isEmpty()) throw NothingToBuffer("no group of $layer has three features or more off one line")
    val described = buildJsonArray {
        if (group != null) add(buildJsonObject { put("name", group.name); put("type", group.type.name.lowercase()) })
        add(buildJsonObject { put("name", count); put("type", "integer") })
        for (f in listOf(major, minor, azimuth)) add(buildJsonObject { put("name", f); put("type", "real") })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (groups.size - rows.size)
}
