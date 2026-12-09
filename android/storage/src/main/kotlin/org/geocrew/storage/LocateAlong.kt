package org.geocrew.storage

import kotlin.math.hypot
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The place [distance] along [parts] ((x, y) in one plane, walked one after
 * the other as if joined, [distance] in its units) from the start of the
 * first; null below 0 or past the end (with a little slack for rounding).
 */
fun placeAlong(parts: List<List<DoubleArray>>, distance: Double): DoubleArray? {
    if (!distance.isFinite() || distance < 0) return null
    var walked = 0.0
    var last: DoubleArray? = null
    for (line in parts) {
        if (line.isNotEmpty() && last == null && distance == 0.0) return line[0].copyOf(2)
        for ((a, b) in line.zipWithNext()) {
            val length = hypot(b[0] - a[0], b[1] - a[1])
            if (length > 0 && distance <= walked + length) {
                val t = ((distance - walked) / length).coerceIn(0.0, 1.0)
                return doubleArrayOf(a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1]))
            }
            walked += length
            last = b
        }
    }
    return last?.takeIf { distance <= walked + 1e-6 * maxOf(1.0, walked) }?.copyOf(2)
}

/**
 * Adds to [project] a new layer [name] of points: for each saved feature of
 * [layer] (its geometry not used, so it may be a table), a point the distance
 * in its [distanceField] (metres, a number or text that reads as one) along
 * the first saved line of [lines] (in its order) whose [linesField] matches
 * its [field] ([JoinIndex]), from the line's start, its parts walked one
 * after the other, such as the beds measured along a section line. Each
 * point has the feature's values. Measured in a projection in metres
 * centred on [lines], in [lines]' CRS. A feature with no matching line, no
 * distance, or a distance below 0 or past the line's end gets no point.
 * Like an imported layer it is saved at once and not undone. Gives the
 * layer and how many features got no point. Throws [NotLines] when [lines]
 * holds no lines, [MissingField] when either lacks its field and
 * [NothingToBuffer] when no point can be placed.
 */
fun locateAlongLayer(
    project: Project,
    layer: String,
    field: String,
    distanceField: String,
    lines: String,
    linesField: String,
    name: String,
): Pair<Project.Layer, Int> {
    require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
    val own = project.layers.firstOrNull { it.name == lines } ?: throw IllegalArgumentException("there is no layer $lines")
    val srs = own.srs ?: throw NoCrs("$lines does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$lines holds no lines")
    val store = project.target(layer).store
    val lineStore = project.target(lines).store
    for (f in listOf(field, distanceField)) if (store.fields.none { it.name == f }) throw MissingField("$layer has no field $f")
    if (lineStore.fields.none { it.name == linesField }) throw MissingField("$lines has no field $linesField")

    val features = store.features()
    val lineFeatures = lineStore.features()
    val index = JoinIndex(lineFeatures.map { it.properties[linesField] })
    val (longitude, latitude) = middleOf(Crs.transform(lineFeatures.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$lines has no line")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(lineFeatures.map { it.geometry }, srs, metric).map { linesOf(it) }

    val places = DoubleArray(features.size * 2) { Double.NaN }
    features.forEachIndexed { i, f ->
        val j = index.first(f.properties[field]) ?: return@forEachIndexed
        val metres = numberOf(f.properties[distanceField]) ?: return@forEachIndexed
        placeAlong(inMetres[j], metres)?.copyInto(places, 2 * i)
    }
    val back = Crs.transform(metric, srs, places)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = features.indices.mapNotNull { i ->
        val x = back[2 * i]
        val y = back[2 * i + 1]
        if (!x.isFinite() || !y.isFinite()) return@mapNotNull null
        val geometry = buildJsonObject {
            put("type", "Point")
            put("coordinates", JsonArray(listOf(JsonPrimitive(x), JsonPrimitive(y))))
        }
        (geometry as JsonObject?) to features[i].properties.filterKeys { it in kept }
    }
    if (rows.isEmpty()) throw NothingToBuffer("no feature of $layer can be placed along $lines")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name) to features.size - rows.size
}
