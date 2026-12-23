package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Centres
import org.geocrew.core.project.Cuts
import org.geocrew.core.project.Limits
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Places
import org.geocrew.core.project.Rings
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Vertices
import org.geocrew.core.project.mapChecked
import org.geocrew.core.project.mapCounted

/** A failure: the layer holds no lines. */
class NoLines(message: String) : Exception(message)

// The fields of layer that a new layer can carry over.
private fun carried(project: Project, layer: String) = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }

/**
 * Adds to [project] a new layer [name] of points: the middle of each saved
 * feature of [layer] ([Centres.centre], worked out in metres in a projection
 * centred on the layer), or with [onFeature] a point near it that lies on
 * the feature ([Centres.on]), each with its feature's values. Features with
 * no position are left out and counted.
 */
fun centresLayer(project: Project, layer: String, onFeature: Boolean, name: String): Made {
    val frame = frameOf(project, layer)
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val points = metric.mapCounted { _, g ->
        val c = (if (onFeature) Centres.on(g) else Centres.centre(g)) ?: return@mapCounted null
        JsonObject(mapOf("type" to JsonPrimitive("Point"), "coordinates" to JsonArray(listOf(JsonPrimitive(c.x), JsonPrimitive(c.y)))))
    }
    val back = Crs.transform(points, frame.metric, frame.srs)
    val fields = carried(project, layer)
    val names = fields.map { it.name }.toSet()
    val rows = frame.kept.indices.filter { back[it] != null }.map { i -> back[i] to frame.kept[i].properties.filterKeys { it in names } }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has no feature with a middle")
    val added = importRows(project, "POINT", frame.srs, fields, rows, name)
    val leftOut = frame.features.size - rows.size
    return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
}

/**
 * Adds to [project] a new layer [name] of lines: the edge of each saved area
 * of [layer], every ring a line, outer ones and holes alike ([Rings.edges]),
 * one feature per area with its values. Points and lines of a layer of mixed
 * shapes, and features with no position, are left out and counted; refused
 * ([NotAreas]) when the layer holds no areas.
 */
fun edgesLayer(project: Project, layer: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val features = savedFeatures(project, layer)
    val made = features.mapChecked { Rings.edges(it.geometry) }
    if (made.all { it == null }) {
        val declared = own.geometry?.uppercase().orEmpty()
        if ("POLYGON" !in declared && "GEOMETRY" !in declared) throw NotAreas("$layer holds no areas")
        if (features.none { Places.positions(it.geometry).isNotEmpty() }) throw NothingToMeasure("$layer has no area with a position")
        throw NotAreas("$layer holds no areas")
    }
    val fields = carried(project, layer)
    val names = fields.map { it.name }.toSet()
    val rows = features.indices.filter { made[it] != null }.map { i -> made[i] to features[i].properties.filterKeys { it in names } }
    val added = importRows(project, "MULTILINESTRING", srs, fields, rows, name)
    val noPosition = features.count { Places.positions(it.geometry).isEmpty() }
    val leftOut = features.size - rows.size
    val why = when {
        leftOut == 0 -> null
        noPosition == leftOut -> ToolResult.EMPTY
        noPosition == 0 -> ToolResult.NOT_AREA
        else -> null
    }
    return Made(added, leftOut, why)
}

/**
 * Adds to [project] a new layer [name] of areas: the closed lines of each
 * saved feature of [layer] as areas ([Rings.areas]), a ring inside another a
 * hole in it, so lines made by [edgesLayer] come back as the areas they were.
 * A feature with no closed line is left out and counted (its open lines are
 * no area); open lines beside closed ones in the same feature are dropped.
 * Refused ([NoLines]) when the layer holds no lines.
 */
fun ringsLayer(project: Project, layer: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val features = savedFeatures(project, layer)
    val hasLine = features.any { Shapes.lines(it.geometry).isNotEmpty() }
    if (!hasLine) {
        val declared = own.geometry?.uppercase().orEmpty()
        if ("LINE" !in declared && "GEOMETRY" !in declared) throw NoLines("$layer holds no lines")
        if (features.none { Places.positions(it.geometry).isNotEmpty() }) throw NothingToMeasure("$layer has no line with a position")
        throw NoLines("$layer holds no lines")
    }
    val made = features.mapCounted { _, f -> Shapes.multi(Rings.areas(f.geometry).geometry) }
    val fields = carried(project, layer)
    val names = fields.map { it.name }.toSet()
    val rows = features.indices.filter { made[it] != null }.map { i -> made[i] to features[i].properties.filterKeys { it in names } }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has no closed line", AnalysisActions.NOT_CLOSED)
    val added = importRows(project, "MULTIPOLYGON", srs, fields, rows, name)
    val noPosition = features.count { Places.positions(it.geometry).isEmpty() }
    val leftOut = features.size - rows.size
    val why = when {
        leftOut == 0 -> null
        noPosition == leftOut -> ToolResult.EMPTY
        noPosition == 0 -> ToolResult.NOT_CLOSED
        else -> null
    }
    return Made(added, leftOut, why)
}

// The one reason for what was left out when all of it was left out for the same reason; null for several.
private fun onlyReason(counts: Map<String, Int>): String? = counts.filterValues { it > 0 }.keys.singleOrNull()

/**
 * Adds to [project] a new layer [name] of lines: the saved points of [layer]
 * joined up in order of field [orderBy] (numbers, also written as text,
 * before texts; ties and no [orderBy] by their order in the layer), one line
 * for each value of field [groupBy] carrying that field, or one line of all
 * of them. Left out and counted: points with no position, points with no
 * value in [orderBy] or [groupBy], and a group of one point, which makes no
 * line. Refused ([NotPoints]) for a layer with no points, ([MissingField])
 * for a field it does not have.
 */
fun pointsToLineLayer(project: Project, layer: String, orderBy: String?, groupBy: String?, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    for (f in listOfNotNull(orderBy, groupBy)) if (store.fields.none { it.name == f }) throw MissingField("$layer has no field $f")
    val features = savedFeatures(project, layer)
    val points = features.filter { Shapes.kind(it.geometry) == Shapes.POINT && Places.positions(it.geometry).isNotEmpty() }
    if (points.isEmpty()) {
        val declared = own.geometry?.uppercase().orEmpty()
        throw if ("POINT" in declared || "GEOMETRY" in declared) NothingToMeasure("$layer has no point with a position") else NotPoints("$layer holds no points")
    }
    fun text(v: JsonElement?) = (v as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content?.trim()?.takeIf { it.isNotEmpty() }
    var noValue = 0
    val stops = ArrayList<Vertices.Stop>()
    val firstValue = HashMap<String, JsonElement>()
    points.forEachIndexed { i, f ->
        LongWork.check()
        val group = groupBy?.let { text(f.properties[it]) }
        val order = orderBy?.let { f.properties[it] as? JsonPrimitive }?.takeIf { text(it) != null }
        if ((groupBy != null && group == null) || (orderBy != null && order == null)) {
            noValue++
            return@forEachIndexed
        }
        if (group != null) firstValue.getOrPut(group) { f.properties.getValue(groupBy!!) }
        stops += Vertices.Stop(group, order, i, Vertices.vertices(f.geometry, endsOnly = false))
    }
    val chains = Vertices.chains(stops)
    val fields = if (groupBy != null) store.fields.filter { it.name == groupBy && it.type != FieldType.OTHER } else emptyList()
    val made = chains.filter { (_, line) -> line.size >= 2 }
    val inGroup = stops.groupingBy { it.group }.eachCount()
    val alone = chains.filter { (_, line) -> line.size < 2 }.sumOf { (group, _) -> inGroup.getValue(group) }
    if (made.isEmpty()) throw NothingToMeasure("$layer has no two points to join", AnalysisActions.TOO_FEW)
    val rows = made.map { (group, line) ->
        val geometry = JsonObject(mapOf("type" to JsonPrimitive("LineString"), "coordinates" to JsonArray(line)))
        geometry to (if (group != null && fields.isNotEmpty()) mapOf(groupBy!! to firstValue.getValue(group)) else emptyMap())
    }
    val added = importRows(project, "LINESTRING", srs, fields, rows, name)
    val counts = mapOf(
        ToolResult.EMPTY to features.size - points.size,
        ToolResult.NO_VALUE to noValue,
        ToolResult.ALONE to alone,
    )
    return Made(added, counts.values.sum(), onlyReason(counts))
}

/**
 * Adds to [project] a new layer [name] of points: the vertices of each saved
 * feature of [layer] ([Vertices.vertices]; with
 * [endsOnly] only the ends of each line and the start of each ring), heights
 * kept, each with its feature's values and its place along the feature from
 * 1 in a new field (vertex, numbered when taken). Features with no position
 * are left out and counted; refused ([TooManyVertices]) for more than
 * [Limits.FEATURES] points.
 */
fun verticesLayer(project: Project, layer: String, endsOnly: Boolean, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val each = features.mapChecked { Vertices.vertices(it.geometry, endsOnly) }
    val total = each.sumOf { it.size.toLong() }
    if (total > Limits.FEATURES) throw TooManyVertices(total)
    if (total == 0L) throw NothingToMeasure("$layer has no feature with a position")
    val ownFields = carried(project, layer)
    val number = Shapes.freeName(if (chinese()) "折点号" else "vertex", ownFields.map { it.name })
    val fields = ownFields + Field(number, FieldType.INTEGER)
    val names = ownFields.map { it.name }.toSet()
    val rows = features.indices.flatMap { i ->
        val values = features[i].properties.filterKeys { it in names }
        each[i].mapIndexed { k, p ->
            JsonObject(mapOf("type" to JsonPrimitive("Point"), "coordinates" to p)) to (values + (number to JsonPrimitive(k + 1)))
        }
    }
    val added = importRows(project, "POINT", srs, fields, rows, name)
    val leftOut = each.count { it.isEmpty() }
    return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
}

// A position of a line as numbers.
private fun numbers(p: JsonArray): DoubleArray = DoubleArray(p.size) { (p[it] as JsonPrimitive).content.toDouble() }

private fun lineOf(points: List<DoubleArray>) =
    JsonObject(mapOf("type" to JsonPrimitive("LineString"), "coordinates" to JsonArray(points.map { p -> JsonArray(p.map { JsonPrimitive(it) }) })))

/**
 * Adds to [project] a new layer [name] of lines: each saved line of [layer]
 * cut up [how]: [SPLIT_LENGTH] into pieces of [metres] from its start (the
 * last one what is left), [SPLIT_POINTS] where the points of layer [points]
 * that lie within [within] metres of it come nearest it, [SPLIT_SEGMENTS]
 * into one piece for each segment. Measured in metres in a projection
 * centred on the layer; the cut points on the segments as drawn in the
 * layer's own coordinates, heights carried along ([Cuts]). Each piece keeps
 * its line's values and its place from 1 in field piece (numbered when
 * taken). Areas and points of a layer of mixed shapes, and features with no
 * position, are left out and counted; refused ([NoLines]) for a layer with
 * no lines and ([TooManyVertices]) for more than [Limits.FEATURES] pieces.
 */
fun splitLinesLayer(project: Project, layer: String, how: String, metres: Double, points: String?, within: Double, name: String): Made {
    val frame = frameOf(project, layer)
    val lines = frame.kept.map { f -> Shapes.kind(f.geometry) == Shapes.LINE }
    if (lines.none { it }) throw NoLines("$layer holds no lines")
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val marks: List<Pair<Double, Double>> = if (how == SPLIT_POINTS) {
        val by = project.layers.firstOrNull { it.name == points } ?: throw IllegalArgumentException("there is no layer $points")
        val bySrs = by.srs ?: throw NoCrs("$points does not say its CRS")
        val found = savedFeatures(project, by.name).filter { Shapes.kind(it.geometry) == Shapes.POINT }
        if (found.isEmpty()) throw NotPoints("$points holds no points")
        Crs.transform(found.map { it.geometry }, bySrs, frame.metric).flatMap { Places.positions(it) }
    } else {
        emptyList()
    }
    val ownFields = carried(project, layer)
    val number = Shapes.freeName(if (chinese()) "段号" else "piece", ownFields.map { it.name })
    val names = ownFields.map { it.name }.toSet()
    val rows = ArrayList<Pair<JsonObject?, Map<String, JsonElement>>>()
    for (i in frame.kept.indices) {
        LongWork.at(i, frame.kept.size)
        if (!lines[i]) continue
        val values = frame.kept[i].properties.filterKeys { it in names }
        val own = Vertices.parts(frame.kept[i].geometry).map { part -> part.positions.map(::numbers) }
        val inMetres = Vertices.parts(metric[i]).map { part -> part.positions.map(::numbers) }
        var k = 0
        own.forEachIndexed { j, part ->
            val m = inMetres.getOrNull(j) ?: part
            val pieces = when (how) {
                SPLIT_SEGMENTS -> Cuts.segments(part)
                SPLIT_POINTS -> Cuts.at(part, m, Cuts.nearestOf(m, marks, within), Cuts.LEAST_AT_POINTS)
                else -> Cuts.at(part, m, Cuts.every(m, metres, Limits.FEATURES) ?: throw TooManyVertices(Limits.FEATURES + 1))
            }
            for (piece in pieces) {
                k++
                rows += lineOf(piece) to (values + (number to JsonPrimitive(k)))
                if (rows.size > Limits.FEATURES) throw TooManyVertices(rows.size.toLong())
            }
        }
    }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has no line of any length")
    val added = importRows(project, "LINESTRING", frame.srs, ownFields + Field(number, FieldType.INTEGER), rows, name)
    val notLines = lines.count { !it }
    val counts = mapOf(ToolResult.EMPTY to frame.leftOut, ToolResult.NOT_LINE to notLines)
    return Made(added, counts.values.sum(), counts.filterValues { it > 0 }.keys.singleOrNull())
}

/** How [splitLinesLayer] cuts: into pieces of a length. */
const val SPLIT_LENGTH = "length"

/** How [splitLinesLayer] cuts: at points. */
const val SPLIT_POINTS = "points"

/** How [splitLinesLayer] cuts: at every vertex. */
const val SPLIT_SEGMENTS = "segments"
