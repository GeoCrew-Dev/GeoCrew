package org.geocrew.storage

import kotlin.math.round
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * The places of a profile along [line] ((x, y) in one plane): its start, one
 * every [every] (in its units) on, and its end when no step falls on it, each
 * with how far along it is as its third number.
 */
fun profilePlaces(line: List<DoubleArray>, every: Double): List<DoubleArray> {
    val made = pointsAlong(line, every)
    if (line.size < 2) return made
    val length = planeLength(line)
    return if (length - made.last()[2] > 1e-9 * every) made + doubleArrayOf(line.last()[0], line.last()[1], length) else made
}

/**
 * Adds to [project] a new layer [name] of points: a profile of raster
 * [raster] (a single band, such as a DEM) along each saved line of [layer]
 * (each part on its own), a point at its start, one every [metres] on and one
 * at its end, with the feature's values, the distance in metres from the start
 * of its line and the raster's value there (the pixel the point lies in; empty
 * off the raster and where it has no data), in fields named in [language]
 * (距离_米 for zh, distance_m for en) and [field] (numbered when taken).
 * Measured in a projection in metres centred on the layer and taken back into
 * its CRS. Like an imported layer it is saved at once and not undone; the
 * raster's file is only read. Gives the layer and how many points got no
 * value. Throws [NotLines] for a layer that holds no lines, [NotHeights] for
 * a raster of colours, [NoCrs] when either does not say where it is,
 * [NothingToBuffer] for a layer with no line and [TooManyPoints] past
 * [MAX_ALONG_POINTS].
 */
fun profileLayer(
    project: Project,
    layer: String,
    raster: String,
    metres: Double,
    field: String,
    name: String,
    language: String,
): Pair<Project.Layer, Int> {
    require(metres >= 1 && metres <= MAX_BUFFER_METRES) { "points are at least 1 and at most ${MAX_BUFFER_METRES.toInt()} metres apart" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("LINE" !in own.geometry?.uppercase().orEmpty()) throw NotLines("$layer holds no lines")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = store.features().filter { it.geometry != null }
    val (longitude, latitude) = middleOf(Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no line")
    val metric = localMetres(longitude, latitude)
    val lines = Crs.transform(features.map { it.geometry }, srs, metric).map { linesOf(it) }
    val count = lines.sumOf { l -> l.sumOf { kotlin.math.floor(planeLength(it) / metres).toLong() + 2 } }
    if (count > MAX_ALONG_POINTS) throw TooManyPoints(count)
    val made = features.indices.flatMap { i -> lines[i].filter { it.size >= 2 }.flatMap { line -> profilePlaces(line, metres).map { i to it } } }
    if (made.isEmpty()) throw NothingToBuffer("$layer has no line")
    val shapes: List<JsonObject?> = made.map { (_, p) ->
        buildJsonObject {
            put("type", "Point")
            put("coordinates", buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) })
        }
    }
    val back = Crs.transform(shapes, metric, srs)
    val places = back.map { g ->
        val c = (g?.get("coordinates") as? kotlinx.serialization.json.JsonArray)
        val x = (c?.getOrNull(0) as? JsonPrimitive)?.content?.toDoubleOrNull()
        val y = (c?.getOrNull(1) as? JsonPrimitive)?.content?.toDoubleOrNull()
        if (x != null && y != null) x to y else null
    }
    val values = rasterValues(found, srs, places)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toMutableSet()
    val distance = freeField(if (language == "zh") "距离_米" else "distance_m", names).also { names.add(it) }
    val added = freeField(field.ifBlank { raster }, names)
    val kept = fields.map { it.name }.toSet()
    val rows = made.mapIndexed { j, (i, p) ->
        back[j] to (
            features[i].properties.filterKeys { it in kept } +
                mapOf(distance to JsonPrimitive(round(p[2] * 100) / 100), added to (values[j]?.let { JsonPrimitive(it) } ?: JsonNull))
            )
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", distance); put("type", "real") })
        add(buildJsonObject { put("name", added); put("type", "real") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name) to values.count { it == null }
}
