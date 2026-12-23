package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Areas
import org.geocrew.core.project.Ground
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.Places
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/** The most classes counting by class gives. */
const val MAX_COUNTED_CLASSES = 100

/** A value as a number: a number field's, or text that is a plain number ([Numbers.double]); null for anything else. */
internal fun numberOf(v: JsonElement?): Double? {
    val p = v as? JsonPrimitive ?: return null
    if (p is JsonNull) return null
    return if (!p.isString) p.content.toDoubleOrNull()?.takeIf { it.isFinite() } else Numbers.double(p.content)
}

/**
 * Adds to [project] a new layer [name]: the features of [areas] with their
 * values and shapes, and new fields (names in the phone's language, numbered
 * past the layer's own): how many saved points of [layer] lie in each area
 * (a point in two areas that overlap counts in both; a multipoint by its
 * first point), with [sum], the sum of that field's numbers over them
 * ("<0.05" and other text adds nothing), and the count per square kilometre
 * on the ellipsoid ([Areas]), kept whole, not rounded. Each area's box is
 * looked at before its rings. Lines and areas of [layer] are left out
 * (not_point), as are features with no shape (empty) and points PROJ cannot
 * take to the areas' CRS (not_transformed). Refused ([NotPoints]) when
 * [layer] holds no points and ([NotAreas]) when [areas] holds no areas.
 */
fun countInAreasLayer(project: Project, layer: String, areas: String, sum: String?, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == areas } ?: throw IllegalArgumentException("there is no layer $areas")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$areas does not say its CRS")
    val store = project.target(layer).store
    if (sum != null && store.fields.none { it.name == sum }) throw MissingField("$layer has no field $sum")
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")
    val areaStore = project.target(areas).store
    val areaFeatures = savedFeatures(project, areas)
    if (areaFeatures.none { isArea(it.geometry) && Shapes.box(it.geometry) != null }) throw NotAreas("$areas holds no areas").orNoShapes(by, areaFeatures, "POLYGON")

    var notPoint = 0
    var empty = 0
    var lost = 0
    val at = Crs.transform(features.map { it.geometry }, srs, areaSrs)
    val points = features.indices.mapNotNull { i ->
        val f = features[i]
        when {
            f.geometry == null || Places.positions(f.geometry).isEmpty() -> { empty++; null }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; null }
            else -> Shapes.points(at[i]).firstOrNull()?.let { it to (if (sum != null) numberOf(f.properties[sum]) else null) } ?: run { lost++; null }
        }
    }
    val boxes = areaFeatures.map { if (isArea(it.geometry)) Shapes.box(it.geometry) else null }
    val square = Crs.transform(areaFeatures.map { it.geometry }, areaSrs, Crs.LONGITUDE_LATITUDE).mapIndexed { k, g ->
        if (isArea(areaFeatures[k].geometry)) Shapes.areas(g).sumOf { Areas.area(it) }.takeIf { g != null } else null
    }

    val fields = areaStore.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toSet()
    val zh = chinese()
    val taken = names.toMutableSet()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val countField = field("count", "个数")
    val sumField = sum?.let { field("sum_$it", "合计_$it") }
    val densityField = field("per_km2", "每平方公里个数")
    val rows = areaFeatures.mapCounted { k, a ->
        val values = LinkedHashMap<String, JsonElement>(a.properties.filterKeys { it in names })
        if (isArea(a.geometry)) {
            val ground = Ground(Shapes.areas(a.geometry))
            val inside = points.filter { (p, _) -> boxes[k]?.contains(p) != false && ground.holds(p) }
            values[countField] = JsonPrimitive(inside.size)
            if (sumField != null) values[sumField] = JsonPrimitive(inside.mapNotNull { it.second }.sum())
            val km2 = square[k]?.div(1e6)
            values[densityField] = if (km2 != null && km2 > 0) JsonPrimitive(inside.size / km2) else JsonNull
        } else {
            values[countField] = JsonNull
            sumField?.let { values[it] = JsonNull }
            values[densityField] = JsonNull
        }
        a.geometry to values
    }
    val added = listOfNotNull(Field(countField, FieldType.INTEGER), sumField?.let { Field(it, FieldType.REAL) }, Field(densityField, FieldType.REAL))
    val why = when {
        notPoint > 0 -> ToolResult.NOT_POINT
        empty > 0 -> ToolResult.EMPTY
        lost > 0 -> ToolResult.NOT_TRANSFORMED
        else -> null
    }
    return Made(importRows(project, by.geometry ?: "GEOMETRY", areaSrs, fields + added, rows, name), notPoint + empty + lost, why)
}
