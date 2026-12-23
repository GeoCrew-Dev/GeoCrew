package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.Ground
import org.geocrew.core.project.LineClip
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/**
 * Adds to [project] a new layer [name]: the features of [areas] with their
 * values and shapes, and a new field (line_m or 线长_米 by the phone's
 * language, numbered past the layer's own): the length in metres of the
 * saved lines of [layer] within each area. Each line is taken to the areas'
 * CRS and cut by each area there ([LineClip]: a line along the edge two areas
 * share counts in both), only for an area whose box meets the line's; each
 * piece is measured on the ellipsoid ([Geodesic]) and the sum kept whole,
 * not rounded, so a few centimetres keep their digits. Points and areas of
 * [layer] are left out (not_line), as are features with no shape (empty)
 * and lines PROJ cannot take to the areas' CRS (not_transformed); a feature
 * of [areas] that is no area gets the field empty. Refused ([NoLines]) when
 * [layer] holds no lines and ([NotAreas]) when [areas] holds no areas.
 */
fun lineLengthInAreasLayer(project: Project, layer: String, areas: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == areas } ?: throw IllegalArgumentException("there is no layer $areas")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$areas does not say its CRS")
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.LINE }) throw NoLines("$layer holds no lines").orNoShapes(own, features, "LINE")
    val areaStore = project.target(areas).store
    val areaFeatures = savedFeatures(project, areas)
    if (areaFeatures.none { isArea(it.geometry) && Shapes.box(it.geometry) != null }) throw NotAreas("$areas holds no areas").orNoShapes(by, areaFeatures, "POLYGON")

    var notLine = 0
    var empty = 0
    var lost = 0
    val at = Crs.transform(features.map { it.geometry }, srs, areaSrs)
    val lines = features.indices.flatMap { i ->
        val f = features[i]
        when {
            f.geometry == null || Places.positions(f.geometry).isEmpty() -> { empty++; emptyList() }
            Shapes.kind(f.geometry) != Shapes.LINE -> { notLine++; emptyList() }
            at[i] == null -> { lost++; emptyList() }
            else -> Shapes.lines(at[i]).filter { it.size >= 2 }
        }
    }
    val lineBoxes = lines.map { Shapes.box(it) }
    val lengths = areaFeatures.mapCounted { _, a ->
        if (!isArea(a.geometry)) return@mapCounted null
        val box = Shapes.box(a.geometry) ?: return@mapCounted null
        val pieces = Shapes.areas(a.geometry).flatMap { rings ->
            val ringBox = Shapes.box(rings.flatten())
            val ground = Ground(listOf(rings))
            lines.indices.filter { k -> ringBox != null && lineBoxes[k]?.meets(ringBox) == true && lineBoxes[k]!!.meets(box) }
                .flatMap { k -> LongWork.check(); LineClip.inside(lines[k], ground) }
        }
        if (pieces.isEmpty()) return@mapCounted 0.0
        val lineStrings = pieces.map { (p, q) ->
            kotlinx.serialization.json.buildJsonObject {
                put("type", JsonPrimitive("LineString"))
                put("coordinates", kotlinx.serialization.json.buildJsonArray {
                    for (xy in listOf(p, q)) add(kotlinx.serialization.json.buildJsonArray { add(JsonPrimitive(xy.x)); add(JsonPrimitive(xy.y)) })
                })
            }
        }
        Crs.transform(lineStrings, areaSrs, Crs.LONGITUDE_LATITUDE).sumOf { g -> Shapes.lines(g).sumOf { Geodesic.length(it) } }
    }

    val fields = areaStore.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val lengthField = Shapes.freeName(if (chinese()) "线长_米" else "line_m", names)
    val rows = areaFeatures.mapIndexed { k, a ->
        a.geometry to (a.properties.filterKeys { it in names } + mapOf<String, JsonElement>(lengthField to (lengths[k]?.let { JsonPrimitive(it) } ?: JsonNull)))
    }
    val why = when {
        notLine > 0 -> ToolResult.NOT_LINE
        empty > 0 -> ToolResult.EMPTY
        lost > 0 -> ToolResult.NOT_TRANSFORMED
        else -> null
    }
    return Made(importRows(project, by.geometry ?: "GEOMETRY", areaSrs, fields + Field(lengthField, FieldType.REAL), rows, name), notLine + empty + lost, why)
}
