package org.geocrew.storage

import kotlin.math.hypot
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The farthest a point may lie from a line, in metres, to cut it. */
const val MAX_CUT_METRES = 100.0

// Cuts nearer than this (in the line's units) to an end or to each other count as one, or none.
private const val CUT_EPSILON = 0.001

/** A failure: no point lies near enough a line to cut it. */
class NoCut(message: String) : Exception(message)

/**
 * [line] ((x, y) in one plane) cut at the places [at] along it from its
 * start, in its units: the pieces in order, each from one cut to the next.
 * Places at or past its ends, or within a millimetre of one, cut nothing,
 * and places that close together count as one.
 */
fun cutLine(line: List<DoubleArray>, at: List<Double>): List<List<DoubleArray>> {
    val total = planeLength(line)
    val cuts = mutableListOf<Double>()
    for (d in at.filter { it > CUT_EPSILON && it < total - CUT_EPSILON }.sorted()) {
        if (cuts.isEmpty() || d - cuts.last() > CUT_EPSILON) cuts += d
    }
    if (cuts.isEmpty()) return listOf(line)
    val pieces = mutableListOf<List<DoubleArray>>()
    var piece = mutableListOf(line[0])
    var start = 0.0
    var c = 0
    for (i in 0 until line.size - 1) {
        val a = line[i]
        val b = line[i + 1]
        val length = hypot(b[0] - a[0], b[1] - a[1])
        if (length > 0.0) {
            while (c < cuts.size && cuts[c] < start + length) {
                val t = ((cuts[c] - start) / length).coerceIn(0.0, 1.0)
                val p = doubleArrayOf(a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]))
                if (!piece.last().contentEquals(p)) piece += p
                pieces += piece
                piece = mutableListOf(p)
                c++
            }
        }
        piece += b
        start += length
    }
    pieces += piece
    return pieces
}

/**
 * Adds to [project] a new layer [name] of lines: the saved lines of [layer]
 * cut where a saved point of [at] lies within [metres] of them, at the place
 * on the line nearest the point ([nearestOnLines]), each piece a feature with
 * the line's values and its place along the line (1 for the first) in a field
 * named in [language] (段序号 for zh, piece for en; numbered when taken).
 * Worked out in a projection in metres centred on the two layers; a piece
 * keeps x and y only, while a line that is not cut is copied as it was. In
 * [layer]'s CRS. Like an imported layer it is saved at once and not undone.
 * Throws [NotLines] for a [layer] of no lines, [NotPoints] for an [at] of no
 * points, [NothingToBuffer] when either has nothing with a position and
 * [NoCut] when no point is near enough a line.
 */
fun cutLayer(project: Project, layer: String, at: String, metres: Double, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val other = project.layers.firstOrNull { it.name == at } ?: throw IllegalArgumentException("there is no layer $at")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val atSrs = other.srs ?: throw NoCrs("$at does not say its CRS")
    val geometry = own.geometry?.uppercase().orEmpty()
    if ("LINE" !in geometry) throw NotLines("$layer holds no lines")
    if ("POINT" !in other.geometry?.uppercase().orEmpty()) throw NotPoints("$at holds no points")
    val store = project.target(layer).store
    val lines = store.features().filter { linesOf(it.geometry).isNotEmpty() }
    val points = project.target(at).store.features().filter { pointsOf(it.geometry).isNotEmpty() }
    if (lines.isEmpty() || points.isEmpty()) throw NothingToBuffer("there is nothing to cut or nothing to cut with")
    val inDegrees = Crs.transform(lines.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(points.map { it.geometry }, atSrs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("there is nothing to cut")
    val metric = localMetres(longitude, latitude)
    val parts = Crs.transform(lines.map { it.geometry }, srs, metric).map { linesOf(it) }
    val knives = Crs.transform(points.map { it.geometry }, atSrs, metric).flatMap { pointsOf(it) }
    val multi = "MULTI" in geometry
    fun asGeometry(piece: List<DoubleArray>): JsonObject {
        val line = buildJsonArray { for (p in piece) add(buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }) }
        return buildJsonObject {
            put("type", if (multi) "MultiLineString" else "LineString")
            put("coordinates", if (multi) buildJsonArray { add(line) } else line)
        }
    }
    // Each line's pieces in metres, or null for a line no point cuts.
    val cut = parts.map { lineParts ->
        val pieces = lineParts.flatMap { part ->
            val west = part.minOf { it[0] } - metres
            val east = part.maxOf { it[0] } + metres
            val south = part.minOf { it[1] } - metres
            val north = part.maxOf { it[1] } + metres
            val places = knives.filter { it[0] in west..east && it[1] in south..north }
                .mapNotNull { k -> nearestOnLines(k, listOf(part))?.takeIf { it.distance <= metres }?.along }
            cutLine(part, places)
        }
        pieces.takeIf { it.size > lineParts.size }
    }
    if (cut.all { it == null }) throw NoCut("no point of $at lies within $metres m of a line of $layer")
    val back = Crs.transform(cut.flatMap { it.orEmpty() }.map { asGeometry(it) }, metric, srs)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val piece = freeField(if (language == "zh") "段序号" else "piece", kept)
    var next = 0
    val rows = lines.flatMapIndexed { i, f ->
        val values = f.properties.filterKeys { it in kept }
        val pieces = cut[i]
        if (pieces == null) {
            listOf(f.geometry to (values + (piece to JsonPrimitive(1))))
        } else {
            pieces.indices.map { n -> back[next++] to (values + mapOf<String, JsonElement>(piece to JsonPrimitive(n + 1))) }
        }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", piece); put("type", "integer") })
    }.toString()
    return importRows(project, if (multi) "MULTILINESTRING" else "LINESTRING", srs, described, rows, name)
}
