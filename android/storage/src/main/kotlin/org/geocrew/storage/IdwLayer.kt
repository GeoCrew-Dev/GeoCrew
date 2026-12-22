package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.Idw
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapCounted

/** The most samples times points an interpolation weighs at once. */
const val MAX_IDW_PAIRS = 5_000_000L

/**
 * Adds to [project] a new layer [name] of points: each saved point of
 * [layer] (a multipoint by its first), with its values and the value of
 * field [field] of the saved points of [samples] there, weighed by inverse
 * distance to the [power] ([Idw.at]; measured in metres in a projection
 * centred on the samples), in a new field named idw_ or 插值_ and the field
 * by the phone's language. A sample whose field holds no number, such as
 * "<0.05" below a detection limit or nothing, is passed over and counted
 * (no_value), as are samples that are not points (not_point); points of
 * [layer] with no place are left out and counted (empty). Throws
 * [NotPoints] when either layer holds no points, [MissingField] when
 * [samples] has no field [field], [NothingToMeasure] when no sample has a
 * place and a number and [TooManyPoints] past [MAX_IDW_PAIRS] samples times
 * points.
 */
fun idwLayer(project: Project, layer: String, samples: String, field: String, power: Double, name: String): Made {
    require(power > 0 && power.isFinite()) { "power is more than 0" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val sampleStore = project.target(samples).store
    if (sampleStore.fields.none { it.name == field }) throw MissingField("$samples has no field $field")
    val frame = frameOf(project, samples)
    val sampleIsPoint = frame.kept.map { Shapes.kind(it.geometry) == Shapes.POINT }
    if (sampleIsPoint.none { it }) throw NotPoints("$samples holds no points")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")

    var noValue = 0
    val sampled = frame.kept.filterIndexed { i, _ -> sampleIsPoint[i] }.filter { f ->
        (numberOf(f.properties[field]) != null).also { if (!it) noValue++ }
    }
    if (sampled.isEmpty()) throw NothingToMeasure("no sample of $samples has a number in $field", AnalysisActions.NO_VALUES)
    var empty = 0
    var notPoint = 0
    val points = features.filter { f ->
        when {
            Shapes.box(f.geometry) == null -> { empty++; false }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; false }
            else -> true
        }
    }
    if (sampled.size.toLong() * points.size > MAX_IDW_PAIRS) {
        throw TooManyPoints(points.size, (MAX_IDW_PAIRS / sampled.size).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
    fun metres(places: List<Shapes.Xy?>, from: String): List<Shapes.Xy?> {
        val xy = DoubleArray(places.size * 2) { Double.NaN }
        places.forEachIndexed { i, p -> if (p != null) { xy[2 * i] = p.x; xy[2 * i + 1] = p.y } }
        val moved = Crs.transform(from, frame.metric, xy)
        return places.indices.map { i -> Shapes.Xy(moved[2 * i], moved[2 * i + 1]).takeIf { it.x.isFinite() && it.y.isFinite() } }
    }
    val sampleAt = metres(sampled.map { Shapes.points(it.geometry).firstOrNull() }, frame.srs)
    val weighed = sampled.indices.mapNotNull { i ->
        sampleAt[i]?.let { Triple(it.x, it.y, numberOf(sampled[i].properties[field])!!) }
    }
    val pointAt = metres(points.map { Shapes.points(it.geometry).firstOrNull() }, srs)
    val values = pointAt.mapCounted { _, p -> p?.let { Idw.at(weighed, it.x, it.y, power) } }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val added = Shapes.freeName((if (chinese()) "插值_" else "idw_") + field, kept)
    val rows = points.mapIndexed { i, f ->
        val value: JsonElement = values[i]?.let { JsonPrimitive(it) } ?: JsonNull
        f.geometry to (f.properties.filterKeys { it in kept } + (added to value))
    }
    val counts = mapOf(
        ToolResult.NO_VALUE to noValue,
        ToolResult.NOT_POINT to notPoint + sampleIsPoint.count { !it },
        ToolResult.EMPTY to empty + frame.leftOut,
    )
    return Made(
        importRows(project, own.geometry ?: "POINT", srs, fields + Field(added, FieldType.REAL), rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
