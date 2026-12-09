package org.geocrew.storage

import java.util.PriorityQueue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most squares [largestInscribedCircle] looks at for one area. */
const val MAX_INSCRIBED_CELLS = 200_000

/**
 * How far (x, y) is from the edges of [rings] (each a closed list of (x, y)),
 * more than 0 inside the area they make (by the even-odd rule, so holes and
 * the parts of a multipart area count) and less than 0 outside.
 */
fun edgeDistance(x: Double, y: Double, rings: List<List<DoubleArray>>): Double {
    var inside = false
    var nearest = Double.POSITIVE_INFINITY
    for (ring in rings) {
        for (i in 0 until ring.size - 1) {
            val a = ring[i]
            val b = ring[i + 1]
            if ((a[1] > y) != (b[1] > y) && x < (b[0] - a[0]) * (y - a[1]) / (b[1] - a[1]) + a[0]) inside = !inside
            val dx = b[0] - a[0]
            val dy = b[1] - a[1]
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else (((x - a[0]) * dx + (y - a[1]) * dy) / length).coerceIn(0.0, 1.0)
            nearest = min(nearest, hypot(x - (a[0] + t * dx), y - (a[1] + t * dy)))
        }
    }
    return if (inside) nearest else -nearest
}

/**
 * The largest circle inside the area of [rings] (each a closed list of
 * (x, y): outer rings, holes and the rings of other parts), as its middle and
 * radius (x, y, r), found to within a thousandth of the area's longer side:
 * squares over the area are split into four, the most promising first, until
 * no square could hold a larger circle (the pole of inaccessibility). Null
 * when the area has no width.
 */
fun largestInscribedCircle(rings: List<List<DoubleArray>>): DoubleArray? {
    val all = rings.flatten()
    if (all.isEmpty()) return null
    val minX = all.minOf { it[0] }
    val maxX = all.maxOf { it[0] }
    val minY = all.minOf { it[1] }
    val maxY = all.maxOf { it[1] }
    val width = maxX - minX
    val height = maxY - minY
    if (min(width, height) <= 0.0) return null
    // Squares no smaller than a two-hundredth of the longer side, so a long thin area starts with at most 200 of them.
    val side = max(min(width, height), max(width, height) / 200)
    val precision = max(width, height) / 1000
    class Cell(val x: Double, val y: Double, val half: Double) {
        val d = edgeDistance(x, y, rings)
        val most = d + half * sqrt(2.0)
    }
    val queue = PriorityQueue<Cell>(compareByDescending { it.most })
    var x = minX
    while (x < maxX) {
        var y = minY
        while (y < maxY) {
            queue.add(Cell(x + side / 2, y + side / 2, side / 2))
            y += side
        }
        x += side
    }
    var best = Cell(minX + width / 2, minY + height / 2, 0.0)
    var looked = queue.size
    while (queue.isNotEmpty() && looked < MAX_INSCRIBED_CELLS) {
        val cell = queue.poll()!!
        if (cell.d > best.d) best = cell
        if (cell.most - best.d <= precision) continue
        val h = cell.half / 2
        for ((dx, dy) in listOf(-1 to -1, 1 to -1, -1 to 1, 1 to 1)) queue.add(Cell(cell.x + dx * h, cell.y + dy * h, h))
        looked += 4
    }
    return if (best.d > 0) doubleArrayOf(best.x, best.y, best.d) else null
}

/** The rings of a Polygon or MultiPolygon, each a closed list of (x, y). */
private fun ringsOf(geometry: JsonObject?): List<List<DoubleArray>> {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
    fun ring(r: JsonArray) = r.map { p -> p.jsonArray.let { doubleArrayOf((it[0] as JsonPrimitive).content.toDouble(), (it[1] as JsonPrimitive).content.toDouble()) } }
    return when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Polygon" -> coordinates.map { ring(it.jsonArray) }
        "MultiPolygon" -> coordinates.flatMap { part -> part.jsonArray.map { ring(it.jsonArray) } }
        else -> emptyList()
    }.filter { it.size >= 4 }
}

/**
 * Adds to [project] a new layer [name] of areas: the largest circle inside
 * each saved area of [layer] ([largestInscribedCircle], in the widest of its
 * parts), worked out in metres in a projection centred on the layer and drawn
 * with [CIRCLE_SIDES] sides, with the feature's values and the radius in
 * metres in a field named in [language] (半径_米 for zh, radius_m for en;
 * numbered when taken), in the layer's CRS. Areas with no width are left out.
 * Like an imported layer it is saved at once and not undone. Gives the layer
 * and how many areas were left out. Throws [NotAreas] for a layer that holds
 * no areas and [NothingToBuffer] when no area has a circle.
 */
fun inscribedLayer(project: Project, layer: String, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    val store = project.target(layer).store
    val placed = store.features().filter { ringsOf(it.geometry).isNotEmpty() }
    if (placed.isEmpty()) throw NothingToBuffer("$layer has no area")
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no area")
    val metric = localMetres(longitude, latitude)
    val circles = Crs.transform(placed.map { it.geometry }, srs, metric).map { g ->
        largestInscribedCircle(ringsOf(g))?.takeIf { it[2] > 1e-6 }
    }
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
    val rows = placed.indices.filter { back[it] != null && circles[it] != null }.map { i ->
        back[i] to (placed[i].properties.filterKeys { it in names } + (radius to JsonPrimitive(circles[i]!![2])))
    }
    if (rows.isEmpty()) throw NothingToBuffer("no area of $layer has a width")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", radius); put("type", "real") })
    }.toString()
    return importRows(project, "POLYGON", srs, described, rows, name) to (placed.size - rows.size)
}
