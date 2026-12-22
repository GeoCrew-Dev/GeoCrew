package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Offsets
import org.geocrew.core.project.Shapes

/** Which side [parallelLayer] draws on: left, looking along the line. */
const val SIDE_LEFT = "left"

/** Which side [parallelLayer] draws on: right. */
const val SIDE_RIGHT = "right"

/** Which side [parallelLayer] draws on: both, each a feature with its side in field side. */
const val SIDE_BOTH = "both"

/**
 * Adds to [project] a new layer [name] of lines beside each saved line of
 * [layer], [metres] away on [side] ([SIDE_LEFT], [SIDE_RIGHT] or [SIDE_BOTH])
 * looking along it ([Offsets.beside]), worked out in a projection in metres
 * centred on the layer, each with its line's values; with both sides each
 * line gives two features, field side saying which. Features with no
 * position, and points and areas of a layer of mixed shapes, are left out
 * and counted; refused ([NoLines]) for a layer with no lines.
 */
fun parallelLayer(project: Project, layer: String, metres: Double, side: String, name: String): Made {
    val frame = frameOf(project, layer)
    val lines = frame.kept.map { Shapes.kind(it.geometry) == Shapes.LINE }
    if (lines.none { it }) throw NoLines("$layer holds no lines")
    val metric = Crs.transform(frame.kept.map { it.geometry }, frame.srs, frame.metric)
    val sides = when (side) {
        SIDE_LEFT -> listOf(SIDE_LEFT to metres)
        SIDE_RIGHT -> listOf(SIDE_RIGHT to -metres)
        else -> listOf(SIDE_LEFT to metres, SIDE_RIGHT to -metres)
    }
    val fields = project.target(layer).store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val sideField = if (side == SIDE_BOTH) Shapes.freeName(if (chinese()) "哪一侧" else "side", names) else null
    val drawn = ArrayList<Pair<Int, String>>()
    val shapes = ArrayList<JsonObject?>()
    for (i in frame.kept.indices) {
        LongWork.at(i, frame.kept.size)
        if (!lines[i]) continue
        for ((which, d) in sides) {
            val parts = Shapes.lines(metric[i]).mapNotNull { Offsets.beside(it, d) }
            if (parts.isEmpty()) continue
            drawn += i to which
            shapes += JsonObject(
                mapOf(
                    "type" to JsonPrimitive("MultiLineString"),
                    "coordinates" to JsonArray(parts.map { part -> JsonArray(part.map { JsonArray(listOf(JsonPrimitive(it.x), JsonPrimitive(it.y))) }) }),
                ),
            )
        }
    }
    val back = Crs.transform(shapes, frame.metric, frame.srs)
    val rows = drawn.indices.filter { back[it] != null }.map { k ->
        val (i, which) = drawn[k]
        val values: Map<String, JsonElement> = frame.kept[i].properties.filterKeys { it in names }
        back[k] to (if (sideField != null) values + (sideField to JsonPrimitive(if (!chinese()) which else if (which == SIDE_LEFT) "左" else "右")) else values)
    }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has no line of any length")
    val added = importRows(project, "MULTILINESTRING", frame.srs, fields + listOfNotNull(sideField?.let { Field(it, FieldType.STRING) }), rows, name)
    val lineCount = lines.count { it }
    // A line none of whose sides came out (no length, or back out of the projection) is left out as having nothing to draw.
    val keptLines = drawn.indices.filter { back[it] != null }.map { drawn[it].first }.toSet().size
    val counts = mapOf(ToolResult.EMPTY to frame.leftOut + (lineCount - keptLines), ToolResult.NOT_LINE to lines.count { !it })
    return Made(added, counts.values.sum(), counts.filterValues { it > 0 }.keys.singleOrNull())
}
