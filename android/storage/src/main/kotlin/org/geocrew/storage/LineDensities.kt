package org.geocrew.storage

import kotlin.math.PI
import kotlin.math.round
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * How much of the segment from ([ax], [ay]) to ([bx], [by]) lies within
 * [r] of ([cx], [cy]), in the same units: 0 when it misses the circle.
 */
fun lengthWithin(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double, r: Double): Double {
    val dx = bx - ax
    val dy = by - ay
    val a = dx * dx + dy * dy
    if (a == 0.0) return 0.0
    val fx = ax - cx
    val fy = ay - cy
    val b = 2 * (dx * fx + dy * fy)
    val c = fx * fx + fy * fy - r * r
    val disc = b * b - 4 * a * c
    if (disc <= 0) return 0.0
    val root = sqrt(disc)
    val from = maxOf(0.0, (-b - root) / (2 * a))
    val to = minOf(1.0, (-b + root) / (2 * a))
    return if (to > from) (to - from) * sqrt(a) else 0.0
}

/**
 * How many kilometres of [lines] (each a list of (x, y) in one plane in
 * metres) lie within [metres] of ([x], [y]), per square kilometre of the
 * circle: the simple line density, as of faults or streams round a place.
 */
fun lineDensity(lines: List<List<DoubleArray>>, x: Double, y: Double, metres: Double): Double {
    require(metres > 0)
    var length = 0.0
    for (line in lines) {
        for (i in 1 until line.size) {
            length += lengthWithin(line[i - 1][0], line[i - 1][1], line[i][0], line[i][1], x, y, metres)
        }
    }
    // Metres per square metre are a thousand times kilometres per square kilometre.
    return length / (PI * metres * metres) * 1000
}

/** The name, in [language], of the field of a line density: 线密度_公里每平方公里 for zh, line_km_per_km2 for en. */
fun lineDensityField(language: String): String = if (language == "zh") "线密度_公里每平方公里" else "line_km_per_km2"

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer] (a multipoint by its first point), with its values and the
 * [lineDensity] of the saved lines of [lines] within [metres] of it, to three
 * decimals, in a field named by [lineDensityField] (numbered when taken;
 * empty for a point with no place), such as how thickly faults cut the
 * ground round each sample. Measured in a projection in metres centred on
 * the two layers; in the layer's CRS. Like an imported layer it is saved at
 * once and not undone. Throws [NotPoints] when [layer] holds no points,
 * [NotLines] when [lines] holds no lines, [NothingToBuffer] when either has
 * nothing with a place, and [TooManyPoints] past [MAX_IDW_PAIRS] segments
 * times points.
 */
fun lineDensityLayer(project: Project, layer: String, lines: String, metres: Double, name: String, language: String): Project.Layer {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "the radius is at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = project.layers.firstOrNull { it.name == lines } ?: throw IllegalArgumentException("there is no layer $lines")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val lineSrs = from.srs ?: throw NoCrs("$lines does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if ("LINE" !in from.geometry?.uppercase().orEmpty()) throw NotLines("$lines holds no lines")
    val counted = project.target(lines).store.features().filter { linesOf(it.geometry).isNotEmpty() }
    if (counted.isEmpty()) throw NothingToBuffer("$lines has no line")
    val store = project.target(layer).store
    val features = store.features()
    if (features.none { firstPosition(it.geometry) != null }) throw NothingToBuffer("$layer has no point")
    val segments = counted.sumOf { f -> linesOf(f.geometry).sumOf { maxOf(0, it.size - 1) }.toLong() }
    val pairs = segments * features.size
    if (pairs > MAX_IDW_PAIRS) throw TooManyPoints(pairs, MAX_IDW_PAIRS)

    val inDegrees = Crs.transform(counted.map { it.geometry }, lineSrs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no point")
    val metric = localMetres(longitude, latitude)
    val drawn = Crs.transform(counted.map { it.geometry }, lineSrs, metric).flatMap { linesOf(it) }
    val places = Crs.transform(features.map { it.geometry }, srs, metric).map { firstPosition(it) }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val made = freeField(lineDensityField(language), kept)
    val rows = features.mapIndexed { i, f ->
        val value = places[i]?.let { (x, y) -> lineDensity(drawn, x, y, metres) }
        val added: Map<String, JsonElement> = mapOf(made to (value?.let { JsonPrimitive(round(it * 1000) / 1000) } ?: JsonNull))
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", made); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name)
}
