package org.geocrew.storage

import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The nearest place to [point] on [lines] ((x, y) in one plane): which line,
 * the place itself, how far it is, how far along that line from its start,
 * and which side of the line the point lies on, going the way it runs (1
 * left, -1 right, 0 on it).
 */
data class OnLine(val line: Int, val x: Double, val y: Double, val distance: Double, val along: Double, val side: Int)

/** [OnLine] for [point] on [lines], or null when they have no position. A line of one point is that point. */
fun nearestOnLines(point: DoubleArray, lines: List<List<DoubleArray>>): OnLine? {
    var best: OnLine? = null
    for ((l, line) in lines.withIndex()) {
        if (line.size == 1) {
            val d = hypot(point[0] - line[0][0], point[1] - line[0][1])
            if (best == null || d < best.distance) best = OnLine(l, line[0][0], line[0][1], d, 0.0, 0)
            continue
        }
        var start = 0.0
        for (i in 0 until line.size - 1) {
            val a = line[i]
            val b = line[i + 1]
            val dx = b[0] - a[0]
            val dy = b[1] - a[1]
            val squared = dx * dx + dy * dy
            val t = if (squared == 0.0) 0.0 else (((point[0] - a[0]) * dx + (point[1] - a[1]) * dy) / squared).coerceIn(0.0, 1.0)
            val x = a[0] + t * dx
            val y = a[1] + t * dy
            val d = hypot(point[0] - x, point[1] - y)
            if (best == null || d < best.distance) {
                val cross = dx * (point[1] - a[1]) - dy * (point[0] - a[0])
                val side = if (d == 0.0 || cross == 0.0) 0 else if (cross > 0) 1 else -1
                best = OnLine(l, x, y, d, start + t * Math.sqrt(squared), side)
            }
            start += Math.sqrt(squared)
        }
    }
    return best
}

/**
 * Adds to [project] a new layer [name] of points: each saved point of [layer]
 * moved to the nearest place on the nearest saved line, or edge of an area,
 * of [to], with its values, how far it was from it and how far along that
 * line from its start, in metres to the centimetre, which side of the line it
 * was on, going the way it runs, and the values of that line's feature in
 * fields named after [to] and an underscore before their own names (numbered
 * when taken). The added fields are named in [language]: 离线距离_米,
 * 沿线距离_米, 在线的哪边 (左, 右) for zh, offset_m, along_m, side (left,
 * right) for en. Worked out in a projection in metres centred on the two
 * layers; a feature of several points goes by the one nearest a line. In
 * [layer]'s CRS. Like an imported layer it is saved at once and not undone.
 * Throws [NotPoints] for a [layer] of no points, [OnlyPoints] for a [to] of
 * points, [NothingToBuffer] for a [layer] with no point and [NoArea] for a
 * [to] with no line.
 */
fun ontoLineLayer(project: Project, layer: String, to: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val other = project.layers.firstOrNull { it.name == to } ?: throw IllegalArgumentException("there is no layer $to")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val toSrs = other.srs ?: throw NoCrs("$to does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if ("POINT" in other.geometry?.uppercase().orEmpty()) throw OnlyPoints("$to holds points")
    val store = project.target(layer).store
    val toStore = project.target(to).store
    val points = store.features().filter { pointsOf(it.geometry).isNotEmpty() }
    if (points.isEmpty()) throw NothingToBuffer("$layer has no point")
    val targets = toStore.features().filter { linesOf(it.geometry).isNotEmpty() }
    if (targets.isEmpty()) throw NoArea("$to has no line")
    val inDegrees = Crs.transform(points.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(targets.map { it.geometry }, toSrs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no point")
    val metric = localMetres(longitude, latitude)
    val from = Crs.transform(points.map { it.geometry }, srs, metric)
    val onto = Crs.transform(targets.map { it.geometry }, toSrs, metric).map { linesOf(it) }
    val zh = language == "zh"
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val toFields = toStore.fields.filter { it.type != FieldType.OTHER }
    val taken = fields.map { it.name }.toMutableList()
    val offset = freeField(if (zh) "离线距离_米" else "offset_m", taken).also { taken += it }
    val along = freeField(if (zh) "沿线距离_米" else "along_m", taken).also { taken += it }
    val side = freeField(if (zh) "在线的哪边" else "side", taken).also { taken += it }
    val renamed = toFields.associate { f -> f.name to freeField("${to}_${f.name}", taken).also { taken += it } }
    val kept = fields.map { it.name }.toSet()
    fun cm(value: Double) = JsonPrimitive(round(value * 100) / 100)
    val placed = points.indices.map { i ->
        var best: OnLine? = null
        var target = -1
        for (p in pointsOf(from[i])) {
            for ((j, lines) in onto.withIndex()) {
                val on = nearestOnLines(p, lines) ?: continue
                if (best == null || on.distance < best.distance) {
                    best = on
                    target = j
                }
            }
        }
        best to target
    }
    val moved = Crs.transform(
        placed.map { (on, _) -> on?.let { buildJsonObject { put("type", "Point"); put("coordinates", buildJsonArray { add(JsonPrimitive(it.x)); add(JsonPrimitive(it.y)) }) } } },
        metric,
        srs,
    )
    val rows = points.mapIndexed { i, f ->
        val (on, j) = placed[i]
        val added: Map<String, JsonElement> = buildMap {
            put(offset, on?.let { cm(it.distance) } ?: JsonNull)
            put(along, on?.let { cm(it.along) } ?: JsonNull)
            put(
                side,
                when (on?.side) {
                    1 -> JsonPrimitive(if (zh) "左" else "left")
                    -1 -> JsonPrimitive(if (zh) "右" else "right")
                    else -> JsonNull
                },
            )
            for (t in toFields) put(renamed.getValue(t.name), targets.getOrNull(j)?.properties?.get(t.name) ?: JsonNull)
        }
        // Where it could not be placed on a line, the point stays where it was.
        (moved[i] ?: f.geometry) to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", offset); put("type", "real") })
        add(buildJsonObject { put("name", along); put("type", "real") })
        add(buildJsonObject { put("name", side); put("type", "string") })
        for (t in toFields) add(buildJsonObject { put("name", renamed.getValue(t.name)); put("type", t.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name)
}
