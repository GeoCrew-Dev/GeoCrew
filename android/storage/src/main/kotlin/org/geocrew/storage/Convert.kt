package org.geocrew.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Centres
import org.geocrew.core.project.Places
import org.geocrew.core.project.Rings
import org.geocrew.core.project.Shapes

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
    val points = metric.map { g ->
        val c = (if (onFeature) Centres.on(g) else Centres.centre(g)) ?: return@map null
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
    val features = project.target(layer).store.features()
    val made = features.map { Rings.edges(it.geometry) }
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
    val features = project.target(layer).store.features()
    val hasLine = features.any { Shapes.lines(it.geometry).isNotEmpty() }
    if (!hasLine) {
        val declared = own.geometry?.uppercase().orEmpty()
        if ("LINE" !in declared && "GEOMETRY" !in declared) throw NoLines("$layer holds no lines")
        if (features.none { Places.positions(it.geometry).isNotEmpty() }) throw NothingToMeasure("$layer has no line with a position")
        throw NoLines("$layer holds no lines")
    }
    val made = features.map { Shapes.multi(Rings.areas(it.geometry).geometry) }
    val fields = carried(project, layer)
    val names = fields.map { it.name }.toSet()
    val rows = features.indices.filter { made[it] != null }.map { i -> made[i] to features[i].properties.filterKeys { it in names } }
    if (rows.isEmpty()) throw NothingToMeasure("$layer has no closed line")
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
