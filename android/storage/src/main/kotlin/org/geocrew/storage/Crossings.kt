package org.geocrew.storage

import kotlin.math.abs
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most crossings a layer of them may have. */
const val MAX_CROSSINGS = 10_000

/** A failure: no line of one layer crosses or touches a line of the other. */
class NoCrossing(message: String) : Exception(message)

/**
 * Where the segment from [a] to [b] meets the one from [c] to [d], ends
 * included, all (x, y) in one plane; null when they do not meet, or lie along
 * each other (no single place).
 */
fun crossing(a: DoubleArray, b: DoubleArray, c: DoubleArray, d: DoubleArray): DoubleArray? {
    val rx = b[0] - a[0]
    val ry = b[1] - a[1]
    val sx = d[0] - c[0]
    val sy = d[1] - c[1]
    val across = rx * sy - ry * sx
    val scale = maxOf(abs(rx), abs(ry), abs(sx), abs(sy))
    if (scale == 0.0 || abs(across) <= 1e-12 * scale * scale) return null
    val qx = c[0] - a[0]
    val qy = c[1] - a[1]
    val t = (qx * sy - qy * sx) / across
    val u = (qx * ry - qy * rx) / across
    val slack = 1e-9
    if (t < -slack || t > 1 + slack || u < -slack || u > 1 + slack) return null
    return doubleArrayOf(a[0] + t.coerceIn(0.0, 1.0) * rx, a[1] + t.coerceIn(0.0, 1.0) * ry)
}

/**
 * The places where the lines [first] and [second] ((x, y) in one plane, each
 * a list of lines) cross or touch, each once: a place found on two segments
 * at once, at a shared vertex, counts once.
 */
fun crossingsOf(first: List<List<DoubleArray>>, second: List<List<DoubleArray>>): List<DoubleArray> {
    val found = mutableListOf<DoubleArray>()
    fun near(p: DoubleArray, q: DoubleArray): Boolean {
        val size = maxOf(1.0, abs(p[0]), abs(p[1]))
        return abs(p[0] - q[0]) <= 1e-9 * size && abs(p[1] - q[1]) <= 1e-9 * size
    }
    for (l in first) for ((a, b) in l.zipWithNext()) for (m in second) for ((c, d) in m.zipWithNext()) {
        val p = crossing(a, b, c, d) ?: continue
        if (found.none { near(it, p) }) found += p
    }
    return found
}

/**
 * Adds to [project] a new layer [name] of points where the saved lines (or
 * edges of areas) of [layer] cross or touch those of [with], each pair of
 * features once (with [with] the same layer, two different features), with
 * the values of the [layer] feature and those of the [with] feature in fields
 * named after [with] and an underscore before their own names (numbered when
 * taken), in [layer]'s CRS, worked out there. Like an imported layer it is
 * saved at once and not undone. Throws [OnlyPoints] when either holds points,
 * [NothingToBuffer] when either has no line, [NoCrossing] when none crosses
 * and [TooManyPoints] past [MAX_CROSSINGS].
 */
fun crossingLayer(project: Project, layer: String, with: String, name: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val other = project.layers.firstOrNull { it.name == with } ?: throw IllegalArgumentException("there is no layer $with")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val withSrs = other.srs ?: throw NoCrs("$with does not say its CRS")
    for (l in listOf(own, other)) if ("POINT" in l.geometry?.uppercase().orEmpty()) throw OnlyPoints("${l.name} holds points")
    val store = project.target(layer).store
    val withStore = project.target(with).store
    val mine = store.features().filter { it.geometry != null }
    val theirs = if (with == layer) mine else withStore.features().filter { it.geometry != null }
    val myLines = mine.map { linesOf(it.geometry) }
    val theirLines = if (with == layer) myLines else Crs.transform(theirs.map { it.geometry }, withSrs, srs).map { linesOf(it) }
    if (myLines.all { it.isEmpty() } || theirLines.all { it.isEmpty() }) throw NothingToBuffer("there is no line to cross")
    fun extentOf(lines: List<List<DoubleArray>>): DoubleArray? {
        val all = lines.flatten()
        if (all.isEmpty()) return null
        return doubleArrayOf(all.minOf { it[0] }, all.minOf { it[1] }, all.maxOf { it[0] }, all.maxOf { it[1] })
    }
    val myBoxes = myLines.map { extentOf(it) }
    val theirBoxes = if (with == layer) myBoxes else theirLines.map { extentOf(it) }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val withFields = withStore.fields.filter { it.type != FieldType.OTHER }
    val taken = fields.map { it.name }.toMutableList()
    val renamed = withFields.associate { f -> f.name to freeField("${with}_${f.name}", taken).also { taken += it } }
    val kept = fields.map { it.name }.toSet()
    val rows = mutableListOf<Pair<JsonObject?, Map<String, JsonElement>>>()
    for (i in mine.indices) {
        val box = myBoxes[i] ?: continue
        for (j in theirs.indices) {
            if (with == layer && j <= i) continue
            val theirBox = theirBoxes[j] ?: continue
            if (theirBox[0] > box[2] || theirBox[2] < box[0] || theirBox[1] > box[3] || theirBox[3] < box[1]) continue
            for (p in crossingsOf(myLines[i], theirLines[j])) {
                if (rows.size >= MAX_CROSSINGS) throw TooManyPoints(rows.size + 1L, MAX_CROSSINGS)
                val values = mine[i].properties.filterKeys { it in kept } +
                    withFields.associate { f -> renamed.getValue(f.name) to (theirs[j].properties[f.name] ?: JsonNull) }
                val point = buildJsonObject {
                    put("type", "Point")
                    put("coordinates", buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) })
                }
                rows += point to values
            }
        }
    }
    if (rows.isEmpty()) throw NoCrossing("no line of $layer crosses one of $with")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (f in withFields) add(buildJsonObject { put("name", renamed.getValue(f.name)); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name)
}
