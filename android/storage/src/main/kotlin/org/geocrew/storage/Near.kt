package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Nearest
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * their values and shapes, and for each point (a multipoint by its first)
 * the values of the nearest saved feature of [other], its fields named with
 * [other]'s name and _ before them (numbered when taken), and how far it is
 * in metres (a field named in the phone's language): to a point, to the
 * closest place on a line, 0 within an area. Measured on the plane of
 * [layer]'s frame ([frameOf]), each feature's box first ([Nearest]). Lines
 * and areas of [layer] (not_point) and features with no position (empty) are
 * copied with the new fields empty and counted. Refused ([NotPoints]) for a
 * layer with no points and ([NothingToMeasure]) when [other] has no feature
 * with a position.
 */
fun nearestLayer(project: Project, layer: String, other: String, name: String): Made {
    val frame = frameOf(project, layer)
    val by = project.layers.firstOrNull { it.name == other } ?: throw IllegalArgumentException("there is no layer $other")
    val otherSrs = by.srs ?: throw NoCrs("$other does not say its CRS")
    if (frame.features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points")
    val otherStore = project.target(other).store
    val others = savedFeatures(project, other)
    val shapes = Crs.transform(others.map { it.geometry }, otherSrs, frame.metric)
    val near = Nearest(shapes)
    if (shapes.none { Shapes.box(it) != null }) throw NothingToMeasure("$other has no feature with a position")
    val at = Crs.transform(frame.features.map { it.geometry }, frame.srs, frame.metric)

    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val joined = otherStore.fields.filter { it.type != FieldType.OTHER }
    val prefix = Shapes.prefixFor(other, joined.map { it.name }, kept)
    val distance = Shapes.freeName(if (chinese()) "距离_米" else "distance_m", kept + joined.map { prefix + it.name })
    var notPoint = 0
    var empty = 0
    val rows = frame.features.mapCounted { i, f ->
        val values = LinkedHashMap<String, JsonElement>(f.properties.filterKeys { it in kept })
        val found = when {
            Shapes.box(f.geometry) == null -> { empty++; null }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; null }
            else -> Shapes.points(at[i]).firstOrNull()?.let { near.of(it) } ?: run { empty++; null }
        }
        val match = found?.let { others[it.first].properties }
        for (j in joined) values[prefix + j.name] = match?.get(j.name) ?: JsonNull
        values[distance] = found?.let { JsonPrimitive(it.second) } ?: JsonNull
        f.geometry to values
    }
    val added = joined.map { Field(prefix + it.name, it.type) } + Field(distance, FieldType.REAL)
    val why = if (notPoint > 0) ToolResult.NOT_POINT else if (empty > 0) ToolResult.EMPTY else null
    return Made(importRows(project, frame.own.geometry ?: "GEOMETRY", frame.srs, fields + added, rows, name), notPoint + empty, why)
}
