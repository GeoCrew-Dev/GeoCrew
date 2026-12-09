package org.geocrew.storage

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** How many sides the circles of [circleLayer] are drawn with. */
const val CIRCLE_SIDES = 72

/**
 * The smallest circle around [points] ((x, y)), as its middle and radius
 * (x, y, r): Welzl's way, the points taken in an order shuffled the same way
 * each time. Null for no point.
 */
fun smallestCircle(points: List<DoubleArray>): DoubleArray? {
    if (points.isEmpty()) return null
    val p = points.shuffled(kotlin.random.Random(0))
    fun inside(c: DoubleArray, q: DoubleArray) = hypot(q[0] - c[0], q[1] - c[1]) <= c[2] * (1 + 1e-12) + 1e-9
    fun two(a: DoubleArray, b: DoubleArray) = doubleArrayOf((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, hypot(a[0] - b[0], a[1] - b[1]) / 2)
    fun three(a: DoubleArray, b: DoubleArray, c: DoubleArray): DoubleArray {
        val bx = b[0] - a[0]
        val by = b[1] - a[1]
        val cx = c[0] - a[0]
        val cy = c[1] - a[1]
        val d = 2 * (bx * cy - by * cx)
        // On one line: the circle on the two that are furthest apart.
        if (d == 0.0) return listOf(two(a, b), two(a, c), two(b, c)).maxBy { it[2] }
        val ux = (cy * (bx * bx + by * by) - by * (cx * cx + cy * cy)) / d
        val uy = (bx * (cx * cx + cy * cy) - cx * (bx * bx + by * by)) / d
        return doubleArrayOf(a[0] + ux, a[1] + uy, hypot(ux, uy))
    }
    var c = doubleArrayOf(p[0][0], p[0][1], 0.0)
    for (i in 1 until p.size) {
        if (inside(c, p[i])) continue
        c = doubleArrayOf(p[i][0], p[i][1], 0.0)
        for (j in 0 until i) {
            if (inside(c, p[j])) continue
            c = two(p[i], p[j])
            for (k in 0 until j) {
                if (!inside(c, p[k])) c = three(p[i], p[j], p[k])
            }
        }
    }
    return c
}

/**
 * Adds to [project] a new layer [name] of areas: the smallest circle around
 * each saved line or area of [layer] ([smallestCircle] of its vertices),
 * worked out in metres in a projection centred on the layer and drawn with
 * [CIRCLE_SIDES] sides, with the feature's values and the radius in metres
 * in a field named in [language] (半径_米 for zh, radius_m for en; numbered
 * when taken), in the layer's CRS. Features with no length (all their
 * vertices at one place) are left out. Like an imported layer it is saved at
 * once and not undone. Gives the layer and how many features with a position
 * were left out. With [whole], one circle around all of them is made instead,
 * with the radius and no other values. Throws [OnlyPoints] for a layer of
 * points and [NothingToBuffer] when no feature has a circle.
 */
fun circleLayer(project: Project, layer: String, name: String, language: String, whole: Boolean = false): Pair<Project.Layer, Int> {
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
    val circles = (if (whole) listOf(corners.flatten()) else corners).map { smallestCircle(it)?.takeIf { c -> c[2] > 1e-6 } }
    fun xy(x: Double, y: Double) = buildJsonArray { add(JsonPrimitive(x)); add(JsonPrimitive(y)) }
    val shapes: List<JsonObject?> = circles.map { c ->
        if (c == null) return@map null
        val ring = (0..CIRCLE_SIDES).map { k ->
            val a = 2 * PI * (k % CIRCLE_SIDES) / CIRCLE_SIDES
            xy(c[0] + c[2] * cos(a), c[1] + c[2] * sin(a))
        }
        buildJsonObject {
            put("type", "Polygon")
            put("coordinates", JsonArray(listOf(JsonArray(ring))))
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val radius = freeField(if (language == "zh") "半径_米" else "radius_m", names)
    val rows = circles.indices.filter { back[it] != null && circles[it] != null }.map { i ->
        val values = if (whole) emptyMap() else placed[i].properties.filterKeys { it in names }
        back[i] to (values + (radius to JsonPrimitive(circles[i]!![2])))
    }
    if (rows.isEmpty()) throw NothingToBuffer("no feature of $layer has a length")
    if (whole) {
        val described = buildJsonArray { add(buildJsonObject { put("name", radius); put("type", "real") }) }.toString()
        return importRows(project, "POLYGON", srs, described, rows, name) to 0
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", radius); put("type", "real") })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (placed.size - rows.size)
}
