package org.geocrew.storage

import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most pieces cutting lines into lengths may make. */
const val MAX_LENGTH_PIECES = 10_000

/** The most equal parts a line may be cut into. */
const val MAX_CUT_PARTS = 1_000

/** A failure: cutting the lines would make [pieces] pieces, more than [MAX_LENGTH_PIECES]. */
class TooManyPieces(val pieces: Long) : Exception("that would make $pieces pieces, more than $MAX_LENGTH_PIECES")

/**
 * [line] ((x, y) in one plane) cut every [every] (in its units) from its
 * start: pieces of that length, the last one what is left. A line of no
 * length gives none; a place given twice in a row counts once.
 */
fun piecesAlong(line: List<DoubleArray>, every: Double): List<List<DoubleArray>> {
    require(every > 0) { "the length of a piece is more than 0" }
    if (line.size < 2) return emptyList()
    val pieces = mutableListOf<List<DoubleArray>>()
    var current = mutableListOf(line[0])
    var walked = 0.0
    var next = every
    for ((a, b) in line.zipWithNext()) {
        val length = hypot(b[0] - a[0], b[1] - a[1])
        if (length == 0.0) continue
        // A tiny slack, so that a cut that falls on a vertex or on the end is made once and leaves no piece of no length.
        while (next < walked + length - 1e-9 * every) {
            val t = (next - walked) / length
            val cut = doubleArrayOf(a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]))
            if (t * length > 1e-9 * every) current += cut
            if (current.size >= 2) pieces += current
            current = mutableListOf(cut)
            next += every
        }
        current += b
        walked += length
    }
    if (current.size >= 2 && planeLength(current) > 1e-9 * every) pieces += current
    return pieces
}

/**
 * Adds to [project] a new layer [name] of lines: each line of each saved line
 * of [layer] (each part on its own) cut into pieces [metres] long from its
 * start, the last piece what is left, such as a traverse cut into 100 m
 * stretches to sample, with the feature's values, the piece's number along its
 * line (1 for the first) and its length in metres (to the centimetre), in
 * fields named in [language] (段号 and 长度_米 for zh, piece and length_m for
 * en; numbered when taken). Measured in a projection in metres centred on the
 * layer and taken back into its CRS; a third coordinate is not kept. Like an
 * imported layer it is saved at once and not undone. Throws [NotLines] for a
 * layer that holds no lines, [NothingToBuffer] for one with no line of any
 * length and [TooManyPieces] past [MAX_LENGTH_PIECES]. With [parts] (2 to
 * [MAX_CUT_PARTS]) each line is cut into that many pieces of the same length
 * instead, and [metres] is not used.
 */
fun cutLengthLayer(project: Project, layer: String, metres: Double, name: String, language: String, parts: Int? = null): Project.Layer {
    if (parts == null) {
        require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "a piece is at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    } else {
        require(parts in 2..MAX_CUT_PARTS) { "a line is cut into 2 to $MAX_CUT_PARTS parts" }
    }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    val store = project.target(layer).store
    val features = store.features().filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line")
    val metric = localMetres(longitude, latitude)
    val lines = Crs.transform(features.map { it.geometry }, srs, metric).map { linesOf(it) }
    fun every(line: List<DoubleArray>) = if (parts == null) metres else planeLength(line) / parts
    val count = lines.sumOf { l ->
        l.sumOf { line ->
            when {
                planeLength(line) <= 0.0 -> 0L
                parts != null -> parts.toLong()
                else -> ceil(planeLength(line) / metres - 1e-9).toLong().coerceAtLeast(0)
            }
        }
    }
    if (count > MAX_LENGTH_PIECES) throw TooManyPieces(count)
    val made = features.indices.flatMap { i ->
        lines[i].filter { planeLength(it) > 0.0 }.flatMap { line -> piecesAlong(line, every(line)).mapIndexed { k, piece -> Triple(i, k + 1, piece) } }
    }
    if (made.isEmpty()) throw NothingToBuffer("$layer has no line of any length")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toMutableSet()
    val zh = language == "zh"
    val number = freeField(if (zh) "段号" else "piece", names).also { names.add(it) }
    val length = freeField(if (zh) "长度_米" else "length_m", names)
    val kept = fields.map { it.name }.toSet()
    val shapes: List<JsonObject?> = made.map { (_, _, piece) ->
        buildJsonObject {
            put("type", "LineString")
            put("coordinates", buildJsonArray { for (p in piece) add(buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }) })
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val rows = made.mapIndexed { j, (i, k, piece) ->
        back[j] to (
            features[i].properties.filterKeys { it in kept } +
                mapOf(number to JsonPrimitive(k), length to JsonPrimitive(round(planeLength(piece) * 100) / 100))
            )
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", number); put("type", "integer") })
        add(buildJsonObject { put("name", length); put("type", "real") })
    }.toString()
    return importRows(project, "LINESTRING", srs, described, rows, name)
}
