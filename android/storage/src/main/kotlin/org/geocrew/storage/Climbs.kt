package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.floor
import kotlin.math.round

/**
 * The names, in [language], of the fields of a line's climb: its lowest and
 * highest height and how far it climbs and descends in all; numbered against
 * [taken] and each other.
 */
fun climbFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") {
        listOf("最低高程", "最高高程", "累计爬升", "累计下降")
    } else {
        listOf("min_height", "max_height", "ascent", "descent")
    }
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * The lowest and highest of [parts] (heights along each part of a line, in
 * order; null where there is none) and how far they climb and descend in all,
 * from each height to the next known one of its part; null when none is known.
 */
fun climbOf(parts: List<List<Double?>>): DoubleArray? {
    val known = parts.flatten().filterNotNull()
    if (known.isEmpty()) return null
    var up = 0.0
    var down = 0.0
    for (part in parts) {
        for ((a, b) in part.filterNotNull().zipWithNext()) {
            if (b > a) up += b - a else down += a - b
        }
    }
    return doubleArrayOf(known.min(), known.max(), up, down)
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved line of [layer],
 * with its values and, from raster [raster] (a single band of heights in
 * metres, such as a DEM) read at its start, every [metres] along it and at
 * its end (each part on its own; the pixel each place lies in), its lowest
 * and highest height and how far it climbs and descends in all, in fields
 * named in [language]; all empty for a line with no height. Measured in a
 * projection in metres centred on the layer. Like an imported layer it is
 * saved at once and not undone; the raster's file is only read. Gives the
 * layer and how many lines got no height. Throws [NotLines] for a layer that
 * holds no lines, [NotHeights] for a raster of colours, [NoCrs] when either
 * does not say where it is, [NothingToBuffer] for a layer with no line and
 * [TooManyPoints] past [MAX_ALONG_POINTS] places.
 */
fun climbLayer(project: Project, layer: String, raster: String, metres: Double, name: String, language: String): Pair<Project.Layer, Int> {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "places are at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres apart" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = store.features()
    val (longitude, latitude) = middleOf(Crs.transform(features.filter { it.geometry != null }.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line")
    val metric = localMetres(longitude, latitude)
    val lines = Crs.transform(features.map { it.geometry }, srs, metric).map { g -> linesOf(g).filter { it.size >= 2 } }
    val count = lines.sumOf { l -> l.sumOf { floor(planeLength(it) / metres).toLong() + 2 } }
    if (count > MAX_ALONG_POINTS) throw TooManyPoints(count)

    // The places along each part, taken back into the layer's CRS to read the raster there.
    val places = lines.map { l -> l.map { profilePlaces(it, metres) } }
    val flat = places.flatten().flatten()
    val xy = DoubleArray(flat.size * 2).also { a -> flat.forEachIndexed { k, p -> a[2 * k] = p[0]; a[2 * k + 1] = p[1] } }
    val back = Crs.transform(metric, srs, xy)
    val read = rasterValues(found, srs, flat.indices.map { k -> back[2 * k] to back[2 * k + 1] })
    var at = 0
    val climbs = places.map { l -> climbOf(l.map { part -> part.map { read[at++] } }) }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val named = climbFields(language, kept)
    val rows = features.mapIndexed { i, f ->
        val c = climbs[i]
        val added: Map<String, JsonElement> = named.indices.associate { k -> named[k] to (c?.let { JsonPrimitive(round(it[k] * 100) / 100) } ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in named) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTILINESTRING", srs, described, rows, name) to climbs.count { it == null }
}
