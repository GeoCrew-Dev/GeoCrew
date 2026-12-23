package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Along
import org.geocrew.core.project.Crossings
import org.geocrew.core.project.Limits
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Nearest
import org.geocrew.core.project.Runs
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Vertices

// A position as numbers.
private fun positionOf(p: JsonArray): DoubleArray = DoubleArray(p.size) { (p[it] as JsonPrimitive).content.toDouble() }

/**
 * Adds to [project] a new layer [name] of points: each saved point of [layer]
 * (a multipoint by its first) moved to the nearest place on the nearest
 * saved line of [lines], with its own values, that line's (its fields named
 * with [lines]' name and _ before them, numbered when taken), how far along
 * the line from its start (that part's start, for a multiline) and how far
 * the point was off it, in metres (chainage_m and off_m, or 里程_米 and
 * 离线_米 by the phone's language). Measured flat in metres around the middle
 * of [layer] ([frameOf]), each line's box looked at first ([Nearest]), the
 * place put on the line as [lines] draws it ([Along]). Lines and areas of
 * [layer] (not_point) and features with no position (empty) are left out and
 * counted. Refused ([NotPoints]) for a layer with no points and ([NoLines])
 * when [lines] holds no lines.
 */
fun snapToLineLayer(project: Project, layer: String, lines: String, name: String): Made {
    val frame = frameOf(project, layer)
    if (frame.features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points")
    val by = project.layers.firstOrNull { it.name == lines } ?: throw IllegalArgumentException("there is no layer $lines")
    val lineSrs = by.srs ?: throw NoCrs("$lines does not say its CRS")
    val lineStore = project.target(lines).store
    val lineFeatures = savedFeatures(project, lines)
    val own = lineFeatures.map { f -> f.geometry.takeIf { Shapes.kind(it) == Shapes.LINE } }
    if (own.all { it == null }) throw NoLines("$lines holds no lines").orNoShapes(by, lineFeatures, "LINE")
    val metric = Crs.transform(own, lineSrs, frame.metric)
    val near = Nearest(metric)
    val at = Crs.transform(frame.features.map { it.geometry }, frame.srs, frame.metric)

    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val joined = lineStore.fields.filter { it.type != FieldType.OTHER }
    val prefix = Shapes.prefixFor(lines, joined.map { it.name }, kept)
    val taken = (kept + joined.map { prefix + it.name }).toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val chainage = field("chainage_m", "里程_米")
    val off = field("off_m", "离线_米")
    var notPoint = 0
    var empty = 0
    var lost = 0
    val placed = ArrayList<Pair<JsonObject, Map<String, JsonElement>>>()
    // Each line's positions, in its own CRS and in metres, read once however many points lie by it.
    fun partsOf(g: JsonObject?) = Vertices.parts(g).map { part -> part.positions.map(::positionOf) }
    val parts = HashMap<Int, Pair<List<List<DoubleArray>>, List<List<DoubleArray>>>>()
    frame.features.forEachIndexed { i, f ->
        LongWork.at(i, frame.features.size)
        val p = when {
            Shapes.box(f.geometry) == null -> { empty++; null }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; null }
            else -> Shapes.points(at[i]).firstOrNull() ?: run { empty++; null }
        } ?: return@forEachIndexed
        val (k, _) = near.of(p) ?: run { lost++; null } ?: return@forEachIndexed
        val (ownParts, metricParts) = parts.getOrPut(k) { partsOf(own[k]) to partsOf(metric[k]) }
        val best = ownParts.indices.mapNotNull { j -> metricParts.getOrNull(j)?.let { m -> Along.nearest(ownParts[j], m, p.x, p.y) } }
            .minByOrNull { it.second } ?: run { lost++; null } ?: return@forEachIndexed
        val values = LinkedHashMap<String, JsonElement>(f.properties.filterKeys { it in kept })
        for (j in joined) values[prefix + j.name] = lineFeatures[k].properties[j.name] ?: JsonNull
        values[chainage] = JsonPrimitive(best.first)
        values[off] = JsonPrimitive(best.second)
        placed += pointAt(best.third) to values
    }
    if (placed.isEmpty()) throw NothingToMeasure("no point of $layer could be put on a line of $lines")
    // From the lines' CRS to the points' own.
    val moved = Crs.transform(placed.map { it.first }, lineSrs, frame.srs)
    val rows = placed.indices.mapNotNull { r -> moved[r]?.let { it to placed[r].second } ?: run { lost++; null } }
    val added = joined.map { Field(prefix + it.name, it.type) } + Field(chainage, FieldType.REAL) + Field(off, FieldType.REAL)
    val counts = mapOf(ToolResult.NOT_POINT to notPoint, ToolResult.EMPTY to empty, ToolResult.NOT_TRANSFORMED to lost)
    return Made(importRows(project, "POINT", frame.srs, fields + added, rows, name), counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}

/**
 * Adds to [project] a new layer [name] of points: where the saved lines of
 * [layer] meet those of [other] (or, with no [other], each other; a line
 * does not meet itself), each place given once for a pair ([Crossings]) with
 * the values of both lines, the second's fields named with its layer's name
 * and _ before them (numbered when taken). Worked out on the map in
 * [layer]'s own CRS, [other]'s lines taken to it, each pair's boxes looked
 * at first. Points, areas and features with no position are left out and
 * counted (not_line, empty), and lines PROJ cannot take to [layer]'s CRS
 * (not_transformed). Refused ([NoLines]) when either holds no lines,
 * ([NothingToMeasure]) when no lines meet and ([TooManyVertices]) past
 * [Limits.FEATURES] places.
 */
fun lineCrossingsLayer(project: Project, layer: String, other: String?, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val second = other ?: layer
    val by = project.layers.firstOrNull { it.name == second } ?: throw IllegalArgumentException("there is no layer $second")
    val otherSrs = by.srs ?: throw NoCrs("$second does not say its CRS")
    val otherStore = project.target(second).store
    val others = if (other == null) features else savedFeatures(project, second)

    var notLine = 0
    var empty = 0
    var lost = 0
    fun linesOf(list: List<org.geocrew.core.edit.Feature>, from: String): List<List<Runs>?> {
        val at = Crs.transform(list.map { it.geometry }, from, srs)
        return list.indices.map { i ->
            val g = list[i].geometry
            when {
                Shapes.box(g) == null -> { empty++; null }
                Shapes.kind(g) != Shapes.LINE -> { notLine++; null }
                at[i] == null -> { lost++; null }
                else -> Shapes.lines(at[i]).filter { it.size >= 2 }.map { Runs(it) }
            }
        }
    }
    fun boxOf(parts: List<Runs>?) = parts?.mapNotNull { it.box }?.flatMap { listOf(Shapes.Xy(it.minX, it.minY), Shapes.Xy(it.maxX, it.maxY)) }?.let { Shapes.box(it) }
    val a = linesOf(features, srs)
    val b = if (other == null) a else linesOf(others, otherSrs)
    if (a.all { it.isNullOrEmpty() }) throw NoLines("$layer holds no lines").orNoShapes(own, features, "LINE")
    if (b.all { it.isNullOrEmpty() }) throw NoLines("$second holds no lines").orNoShapes(by, others, "LINE")
    val aBoxes = a.map(::boxOf)
    val bBoxes = if (other == null) aBoxes else b.map(::boxOf)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val joined = otherStore.fields.filter { it.type != FieldType.OTHER }
    val prefix = Shapes.prefixFor(second, joined.map { it.name }, kept)
    val rows = ArrayList<Pair<JsonObject?, Map<String, JsonElement>>>()
    for (i in a.indices) {
        LongWork.at(i, a.size)
        val boxI = aBoxes[i] ?: continue
        for (j in (if (other == null) i + 1 until b.size else b.indices)) {
            val boxJ = bBoxes[j] ?: continue
            if (!boxI.meets(boxJ)) continue
            LongWork.check()
            val places = mutableListOf<Shapes.Xy>()
            for (p in a[i]!!) for (q in b[j]!!) for (xy in Crossings.of(p, q)) if (places.none { it == xy }) places += xy
            for (xy in places) {
                val values = LinkedHashMap<String, JsonElement>(features[i].properties.filterKeys { it in kept })
                for (f in joined) values[prefix + f.name] = others[j].properties[f.name] ?: JsonNull
                rows += pointAt(doubleArrayOf(xy.x, xy.y)) to values
                if (rows.size > Limits.FEATURES) throw TooManyVertices(rows.size.toLong())
            }
        }
    }
    if (rows.isEmpty()) throw NothingToMeasure("no line of $layer meets a line of $second", AnalysisActions.NOT_MEETING)
    val added = joined.map { Field(prefix + it.name, it.type) }
    val counts = mapOf(ToolResult.NOT_LINE to notLine, ToolResult.EMPTY to empty, ToolResult.NOT_TRANSFORMED to lost)
    return Made(importRows(project, "POINT", srs, fields + added, rows, name), counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}
