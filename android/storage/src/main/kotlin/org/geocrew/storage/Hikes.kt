package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.round

/** Walking speed in km/h on a slope of [rise] over run (Tobler's hiking function): fastest, 6 km/h, a little downhill. */
fun toblerSpeed(rise: Double): Double = 6 * exp(-3.5 * abs(rise + 0.05))

/**
 * The names, in [language], of the fields of a line's walking time there and
 * back; numbered against [taken] and each other.
 */
fun hikeFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") listOf("去程_分钟", "返程_分钟") else listOf("there_min", "back_min")
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * How many minutes it takes to walk [parts] of a line (each place along a part
 * as how far along it is in metres and its height, null where there is none)
 * from the start to the end and back, by [toblerSpeed]: from each known height
 * to the next known one of its part by the slope between them, and the rest
 * of each part, where no slope is known, as on the flat; null when no height
 * is known.
 */
fun hikeOf(parts: List<List<Pair<Double, Double?>>>): DoubleArray? {
    if (parts.all { p -> p.all { it.second == null } }) return null
    var there = 0.0
    var back = 0.0
    var flat = 0.0
    for (part in parts) {
        val length = part.lastOrNull()?.first ?: 0.0
        var sloped = 0.0
        for ((a, b) in part.filter { it.second != null }.zipWithNext()) {
            val run = b.first - a.first
            if (run <= 0) continue
            val rise = (b.second!! - a.second!!) / run
            there += run / 1000 / toblerSpeed(rise) * 60
            back += run / 1000 / toblerSpeed(-rise) * 60
            sloped += run
        }
        flat += (length - sloped).coerceAtLeast(0.0)
    }
    val level = flat / 1000 / toblerSpeed(0.0) * 60
    return doubleArrayOf(there + level, back + level)
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved line of [layer],
 * with its values and how many minutes it takes to walk from its start to its
 * end and back ([hikeOf]), with heights from raster [raster] (a single band
 * of heights in metres, such as a DEM) read at its start, every [metres]
 * along it and at its end (each part on its own; the pixel each place lies
 * in), in fields named in [language]; both empty for a line with no height.
 * Measured in a projection in metres centred on the layer. Like an imported
 * layer it is saved at once and not undone; the raster's file is only read.
 * Gives the layer and how many lines got no height. Throws as [climbLayer].
 */
fun hikeLayer(project: Project, layer: String, raster: String, metres: Double, name: String, language: String): Pair<Project.Layer, Int> {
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
    val hikes = places.map { l -> hikeOf(l.map { part -> part.map { it[2] to read[at++] } }) }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val named = hikeFields(language, kept)
    val rows = features.mapIndexed { i, f ->
        val h = hikes[i]
        val added: Map<String, JsonElement> = named.indices.associate { k -> named[k] to (h?.let { JsonPrimitive(round(it[k] * 10) / 10) } ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in named) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTILINESTRING", srs, described, rows, name) to hikes.count { it == null }
}
