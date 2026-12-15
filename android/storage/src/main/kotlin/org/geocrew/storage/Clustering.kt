package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Clusters
import org.geocrew.core.project.Shapes

/** The largest distance, in metres, points may be clustered by. */
const val MAX_CLUSTER_METRES = 10_000.0

/** The most points a cluster's core may be asked to need. */
const val MAX_CLUSTER_POINTS = 1_000

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * their values and shapes and, for each point (a multipoint by its first),
 * its cluster ([Clusters], [metres] and [least]) in a new field named in the
 * phone's language (聚类号 or cluster, numbered past the layer's own), empty
 * for one in no cluster; measured on the plane of [layer]'s frame
 * ([frameOf]). Lines, areas (not_point) and features with no position
 * (empty) are copied in no cluster and counted. Gives the layer and how many
 * clusters there are. Refused ([NotPoints]) for a layer with no points.
 */
fun clusterLayer(project: Project, layer: String, metres: Double, least: Int, name: String): Pair<Made, Int> {
    require(metres > 0 && metres <= MAX_CLUSTER_METRES) { "metres is more than 0 and at most $MAX_CLUSTER_METRES" }
    require(least in 1..MAX_CLUSTER_POINTS) { "least is 1 to $MAX_CLUSTER_POINTS" }
    val frame = frameOf(project, layer)
    if (frame.features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points")
    val at = Crs.transform(frame.features.map { it.geometry }, frame.srs, frame.metric)
    var notPoint = 0
    var empty = 0
    val places = frame.features.mapIndexed { i, f ->
        when {
            Shapes.box(f.geometry) == null -> { empty++; null }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; null }
            else -> Shapes.points(at[i]).firstOrNull() ?: run { empty++; null }
        }
    }
    val clusters = Clusters.of(places, metres, least)
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val number = Shapes.freeName(if (chinese()) "聚类号" else "cluster", kept)
    val rows = frame.features.mapIndexed { i, f ->
        f.geometry to (f.properties.filterKeys { it in kept } + mapOf<String, JsonElement>(number to (clusters[i]?.let { JsonPrimitive(it) } ?: JsonNull)))
    }
    val why = if (notPoint > 0) ToolResult.NOT_POINT else if (empty > 0) ToolResult.EMPTY else null
    val made = Made(importRows(project, frame.own.geometry ?: "GEOMETRY", frame.srs, fields + Field(number, FieldType.INTEGER), rows, name), notPoint + empty, why)
    return made to (clusters.filterNotNull().maxOrNull() ?: 0)
}
