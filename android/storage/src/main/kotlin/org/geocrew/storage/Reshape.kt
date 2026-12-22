package org.geocrew.storage

import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Limits
import org.geocrew.core.project.Lines
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/** A failure: the layer holds no lines or areas, only points. */
class NotLines(message: String) : Exception(message)

// Refuses a layer whose features with a position are all points (or that says it holds points and has none).
private fun requireLines(layer: Project.Layer, kept: List<org.geocrew.core.edit.Feature>) {
    val kinds = kept.map { Shapes.kind(it.geometry) }.toSet()
    if (kinds.none { it == Shapes.LINE || it == Shapes.AREA }) {
        val declared = layer.geometry?.uppercase().orEmpty()
        if (kept.isNotEmpty() || "POINT" in declared) throw NotLines("${layer.name} holds no lines or areas")
    }
}

/**
 * Adds to [project] a new layer [name]: the saved lines and areas of [layer]
 * with points taken out where they bend less than [metres] from a straight
 * line (GDAL's simplify, keeping each area an area), measured in metres in a
 * projection centred on the layer ([inMetres]), with their values.
 */
fun simplifyLayer(project: Project, layer: String, metres: Double, name: String): Made {
    require(metres >= AnalysisActions.MIN_METRES && metres <= MAX_BUFFER_METRES)
    val frame = frameOf(project, layer)
    requireLines(frame.own, frame.kept)
    return inMetres(project, layer, name, arrayOf("simplify", "--tolerance", metresArg(metres)))
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * each line and ring of an area [Lines.smooth]ed [times] times (1 to
 * [Lines.MAX_SMOOTH_TIMES]) in the layer's own coordinates, holes kept as
 * holes, with their values; points of a layer of mixed shapes stay as they
 * are. Features with no position are left out and counted.
 */
fun smoothLayer(project: Project, layer: String, times: Int, name: String): Made {
    require(times in 1..Lines.MAX_SMOOTH_TIMES)
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    val kept = features.filter { Places.positions(it.geometry).isNotEmpty() }
    requireLines(own, kept)
    if (kept.isEmpty()) throw NothingToMeasure("$layer has no feature with a position")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val rows = kept.mapCounted { _, f -> Lines.smooth(f.geometry, times) to f.properties.filterKeys { it in names } }
    val added = importRows(project, own.geometry ?: "GEOMETRY", srs, fields, rows, name)
    val leftOut = features.size - kept.size
    return Made(added, leftOut, if (leftOut > 0) ToolResult.EMPTY else null)
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * points put in along each line and ring so that no piece is longer than
 * [metres] ([Lines.densify]): measured in metres in a projection centred on
 * the layer, the new points on the segments as they are in the layer's own
 * coordinates, heights carried along. Refused ([TooManyVertices]) when it
 * would put in more than [Limits.VERTICES] points.
 */
fun densifyLayer(project: Project, layer: String, metres: Double, name: String): Made {
    require(metres >= AnalysisActions.MIN_METRES && metres <= MAX_BUFFER_METRES)
    val frame = frameOf(project, layer)
    requireLines(frame.own, frame.kept)
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val more = metric.fold(0L) { n, g -> (n + Lines.added(g, metres)).coerceAtMost(Long.MAX_VALUE / 2) }
    if (more > Limits.VERTICES) throw TooManyVertices(more)
    val store = project.target(layer).store
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val rows = frame.kept.mapCounted { i, f -> Lines.densify(f.geometry, metric[i], metres) to f.properties.filterKeys { it in names } }
    val added = importRows(project, frame.own.geometry ?: "GEOMETRY", frame.srs, fields, rows, name)
    return Made(added, frame.leftOut, if (frame.leftOut > 0) ToolResult.EMPTY else null)
}
