package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Along
import org.geocrew.core.project.Limits
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Vertices

// A position as numbers.
private fun positionOf(p: JsonArray): DoubleArray = DoubleArray(p.size) { (p[it] as JsonPrimitive).content.toDouble() }

/** A point at [p], a height kept. */
internal fun pointAt(p: DoubleArray): JsonObject =
    JsonObject(mapOf("type" to JsonPrimitive("Point"), "coordinates" to JsonArray(p.map { JsonPrimitive(it) })))

/** Each line part of the saved features of [frame] kept: its feature's index, its positions in the layer's own coordinates and in metres. */
internal fun lineParts(frame: Frame): List<Triple<Int, List<DoubleArray>, List<DoubleArray>>> {
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    return frame.kept.indices.filter { Shapes.kind(frame.kept[it].geometry) == Shapes.LINE }.flatMap { i ->
        val own = Vertices.parts(frame.kept[i].geometry).map { part -> part.positions.map(::positionOf) }
        val inMetres = Vertices.parts(metric[i]).map { part -> part.positions.map(::positionOf) }
        own.indices.mapNotNull { j -> inMetres.getOrNull(j)?.takeIf { it.size == own[j].size && it.size >= 2 }?.let { Triple(i, own[j], it) } }
    }
}

// The chainage field, by the phone's language, numbered past the layer's own.
private fun chainageField(fields: List<Field>) = Shapes.freeName(if (chinese()) "里程_米" else "chainage_m", fields.map { it.name })

/**
 * Adds to [project] a new layer [name] of points: along each saved line of
 * [layer] (each part of a multiline from its own start), one at its start,
 * one every [metres] metres and one at its end, each with its line's values
 * and how far along it lies in a field chainage_m or 里程_米 by the phone's
 * language. Measured in metres around the middle of the layer ([frameOf]),
 * the points put on the line as the layer draws it ([Along]). Points and
 * areas of a layer of mixed shapes, and features with no position, are left
 * out and counted; refused ([NoLines]) for a layer with no lines and
 * ([TooManyVertices]) for more than [Limits.FEATURES] points.
 */
fun pointsAlongLayer(project: Project, layer: String, metres: Double, name: String): Made {
    require(metres > 0) { "metres is more than 0" }
    val frame = frameOf(project, layer)
    val isLine = frame.kept.map { Shapes.kind(it.geometry) == Shapes.LINE }
    if (isLine.none { it }) throw NoLines("$layer holds no lines")
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val chainage = chainageField(fields)
    val rows = ArrayList<Pair<JsonObject?, Map<String, JsonElement>>>()
    val parts = lineParts(frame)
    for ((k, part) in parts.withIndex()) {
        LongWork.at(k, parts.size)
        val (i, own, metric) = part
        val total = Along.cumulative(metric).last()
        val marks = Along.every(total, metres, Limits.FEATURES - rows.size) ?: throw TooManyVertices(rows.size + (total / metres).toLong())
        val values = frame.kept[i].properties.filterKeys { it in names }
        for (d in marks) Along.at(own, metric, d)?.let { rows += pointAt(it) to (values + (chainage to JsonPrimitive(d))) }
    }
    if (rows.isEmpty()) throw NoLines("$layer holds no line with two positions")
    val added = importRows(project, "POINT", frame.srs, fields + Field(chainage, FieldType.REAL), rows, name)
    val counts = mapOf(ToolResult.EMPTY to frame.leftOut, ToolResult.NOT_LINE to isLine.count { !it })
    return Made(added, counts.values.sum(), counts.filterValues { it > 0 }.keys.singleOrNull())
}

/**
 * Adds to [project] a new layer [name] of points: on each saved line of
 * [layer] (each part of a multiline from its own start), the place [metres]
 * metres along it, measured flat on the map, not up and down the slope, with
 * its line's values and the chainage in a field chainage_m or 里程_米.
 * Measured and placed as [pointsAlongLayer]; a line shorter than that is
 * left out and counted (short), as are points, areas and features with no
 * position; refused ([NoLines]) for a layer with no lines and
 * ([NothingToMeasure]) when every line is shorter.
 */
fun pointAtChainageLayer(project: Project, layer: String, metres: Double, name: String): Made {
    require(metres >= 0 && metres.isFinite()) { "metres is 0 or more" }
    val frame = frameOf(project, layer)
    val isLine = frame.kept.map { Shapes.kind(it.geometry) == Shapes.LINE }
    if (isLine.none { it }) throw NoLines("$layer holds no lines")
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val chainage = chainageField(fields)
    var short = 0
    val rows = ArrayList<Pair<JsonObject?, Map<String, JsonElement>>>()
    val parts = lineParts(frame)
    for ((k, part) in parts.withIndex()) {
        LongWork.at(k, parts.size)
        val (i, own, metric) = part
        val p = Along.at(own, metric, metres) ?: run { short++; null } ?: continue
        rows += pointAt(p) to (frame.kept[i].properties.filterKeys { it in names } + (chainage to JsonPrimitive(metres)))
    }
    if (rows.isEmpty()) throw NothingToMeasure("every line of $layer is shorter than $metres m", AnalysisActions.TOO_SHORT)
    val added = importRows(project, "POINT", frame.srs, fields + Field(chainage, FieldType.REAL), rows, name)
    val counts = mapOf(ToolResult.SHORT to short, ToolResult.EMPTY to frame.leftOut, ToolResult.NOT_LINE to isLine.count { !it })
    return Made(added, counts.values.sum(), counts.filterValues { it > 0 }.keys.firstOrNull())
}
