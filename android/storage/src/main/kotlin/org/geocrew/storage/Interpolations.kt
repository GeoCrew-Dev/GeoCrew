package org.geocrew.storage

import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most samples times places an interpolation weighs at once. */
const val MAX_IDW_PAIRS = 10_000_000

/** The least and greatest power of the distance an interpolation weighs by. */
const val MIN_IDW_POWER = 0.5
const val MAX_IDW_POWER = 5.0

/** Within this many metres of a sample, a place takes its value (the mean of all so near). */
private const val IDW_SAME_PLACE = 0.001

/**
 * The value at ([x], [y]) weighed by inverse distance from [samples] (x, y and
 * value, all in one plane in metres): each sample weighs one over its
 * distance to the [power], and a place within a millimetre of samples takes
 * their mean. Null with no sample.
 */
fun idw(samples: List<Triple<Double, Double, Double>>, x: Double, y: Double, power: Double): Double? {
    if (samples.isEmpty()) return null
    var weights = 0.0
    var sum = 0.0
    var near = 0
    var nearSum = 0.0
    for ((sx, sy, v) in samples) {
        val d = hypot(sx - x, sy - y)
        if (d < IDW_SAME_PLACE) {
            near++
            nearSum += v
        } else if (near == 0) {
            val w = 1 / d.pow(power)
            weights += w
            sum += w * v
        }
    }
    return if (near > 0) nearSum / near else sum / weights
}

/** The name, in [language], of the field a value interpolated from [field] goes in: 插值_ and the field for zh, idw_ and the field for en. */
fun idwField(field: String, language: String): String = (if (language == "zh") "插值_" else "idw_") + field

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer] (a multipoint by its first point), with its values and the value of
 * the numeric field [field] of the saved point features of [samples] there,
 * weighed by inverse distance to the [power] ([idw]; those with no number
 * left out), to six decimals, in a field named by [idwField] (numbered when
 * taken; empty for a point with no place), such as grades between samples or
 * on the centres of a grid. Measured in a projection in metres centred on the
 * two layers; in the layer's CRS. Like an imported layer it is saved at once
 * and not undone. Throws [NotPoints] when either layer holds no points,
 * [MissingField] when [samples] has no such field, [NothingToBuffer] when no
 * sample has a number and a place or [layer] has no point, and
 * [TooManyPoints] past [MAX_IDW_PAIRS] samples times points.
 */
fun idwLayer(project: Project, layer: String, samples: String, field: String, power: Double, name: String, language: String): Project.Layer {
    require(power in MIN_IDW_POWER..MAX_IDW_POWER) { "the power is at least $MIN_IDW_POWER and at most $MAX_IDW_POWER" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = project.layers.firstOrNull { it.name == samples } ?: throw IllegalArgumentException("there is no layer $samples")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val sampleSrs = from.srs ?: throw NoCrs("$samples does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if ("POINT" !in from.geometry?.uppercase().orEmpty()) throw NotPoints("$samples holds no points")
    val sampleStore = project.target(samples).store
    if (sampleStore.fields.none { it.name == field }) throw MissingField("$samples has no field $field")
    val measured = sampleStore.features().filter { firstPosition(it.geometry) != null && numberOf(it.properties[field]) != null }
    if (measured.isEmpty()) throw NothingToBuffer("no point of $samples has a number in $field")
    val store = project.target(layer).store
    val features = store.features()
    if (features.none { firstPosition(it.geometry) != null }) throw NothingToBuffer("$layer has no point")
    val pairs = measured.size.toLong() * features.size
    if (pairs > MAX_IDW_PAIRS) throw TooManyPoints(pairs, MAX_IDW_PAIRS)

    val inDegrees = Crs.transform(measured.map { it.geometry }, sampleSrs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no point")
    val metric = localMetres(longitude, latitude)
    val weighed = Crs.transform(measured.map { it.geometry }, sampleSrs, metric).mapIndexedNotNull { i, g ->
        firstPosition(g)?.let { (x, y) -> Triple(x, y, numberOf(measured[i].properties[field])!!) }
    }
    val places = Crs.transform(features.map { it.geometry }, srs, metric).map { firstPosition(it) }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val made = freeField(idwField(field, language), kept)
    val rows = features.mapIndexed { i, f ->
        val value = places[i]?.let { (x, y) -> idw(weighed, x, y, power) }
        val added: Map<String, JsonElement> = mapOf(made to (value?.let { JsonPrimitive(round(it * 1e6) / 1e6) } ?: JsonNull))
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", made); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name)
}
