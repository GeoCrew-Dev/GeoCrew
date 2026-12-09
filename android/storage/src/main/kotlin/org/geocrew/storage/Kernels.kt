package org.geocrew.storage

import kotlin.math.PI
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * How many [points] (x, y, in one plane in metres) there are per square
 * kilometre round ([x], [y]), by a quartic kernel of radius [metres]: each
 * point within the radius counts 3 / (π r²) × (1 − (d / r)²)², the nearer
 * the more, and none beyond it; so a point spread over the circle round it
 * comes to one in all.
 */
fun kernelDensity(points: List<Pair<Double, Double>>, x: Double, y: Double, metres: Double): Double {
    require(metres > 0)
    val r2 = metres * metres
    var sum = 0.0
    for ((px, py) in points) {
        val d2 = (px - x) * (px - x) + (py - y) * (py - y)
        if (d2 < r2) {
            val t = 1 - d2 / r2
            sum += t * t
        }
    }
    return sum * 3 / (PI * r2) * 1e6
}

/** The name, in [language], of the field of a kernel density: 核密度_每平方公里 for zh, kde_per_km2 for en. */
fun kernelField(language: String): String = if (language == "zh") "核密度_每平方公里" else "kde_per_km2"

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer] (a multipoint by its first point), with its values and the
 * [kernelDensity] there of the saved point features of [points] (each by its
 * first point) within [metres], per square kilometre to a thousandth, in a
 * field named by [kernelField] (numbered when taken; empty for a point with
 * no place), such as how thickly outcrops or samples lie round the centres
 * of a grid. Measured in a projection in metres centred on the two layers;
 * in the layer's CRS. Like an imported layer it is saved at once and not
 * undone. Throws [NotPoints] when either layer holds no points,
 * [NothingToBuffer] when either has no point with a place, and
 * [TooManyPoints] past [MAX_IDW_PAIRS] points times points.
 */
fun kernelLayer(project: Project, layer: String, points: String, metres: Double, name: String, language: String): Project.Layer {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "the radius is at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = project.layers.firstOrNull { it.name == points } ?: throw IllegalArgumentException("there is no layer $points")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val pointSrs = from.srs ?: throw NoCrs("$points does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if ("POINT" !in from.geometry?.uppercase().orEmpty()) throw NotPoints("$points holds no points")
    val counted = project.target(points).store.features().filter { firstPosition(it.geometry) != null }
    if (counted.isEmpty()) throw NothingToBuffer("$points has no point")
    val store = project.target(layer).store
    val features = store.features()
    if (features.none { firstPosition(it.geometry) != null }) throw NothingToBuffer("$layer has no point")
    val pairs = counted.size.toLong() * features.size
    if (pairs > MAX_IDW_PAIRS) throw TooManyPoints(pairs, MAX_IDW_PAIRS)

    val inDegrees = Crs.transform(counted.map { it.geometry }, pointSrs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no point")
    val metric = localMetres(longitude, latitude)
    val around = Crs.transform(counted.map { it.geometry }, pointSrs, metric).mapNotNull { firstPosition(it) }
    val places = Crs.transform(features.map { it.geometry }, srs, metric).map { firstPosition(it) }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val made = freeField(kernelField(language), kept)
    val rows = features.mapIndexed { i, f ->
        val value = places[i]?.let { (x, y) -> kernelDensity(around, x, y, metres) }
        val added: Map<String, JsonElement> = mapOf(made to (value?.let { JsonPrimitive(round(it * 1000) / 1000) } ?: JsonNull))
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", made); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name)
}
