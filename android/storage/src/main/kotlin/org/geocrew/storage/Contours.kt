package org.geocrew.storage

import java.io.File
import kotlin.math.floor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** The most contour levels one run draws: more lie too close to read, and take long on a phone. */
const val MAX_CONTOUR_LEVELS = 500L

/** A failure: the raster is not a single band of heights. */
class NotHeights(message: String) : Exception(message)

/** A failure: no multiple of the interval lies between the raster's lowest and highest values. */
class NoContours(message: String) : Exception(message)

/** A failure: the interval would draw [levels] contours, more than [MAX_CONTOUR_LEVELS]. */
class TooManyContours(val levels: Long) : Exception("$levels contour levels, more than $MAX_CONTOUR_LEVELS")

/**
 * How many contours at every multiple of [interval] lie above [lowest] and
 * at or below [highest]: one a level.
 */
fun contourLevels(lowest: Double, highest: Double, interval: Double): Long {
    require(interval > 0 && interval.isFinite()) { "the interval is more than 0" }
    if (highest < lowest) return 0
    return floor(highest / interval).toLong() - floor(lowest / interval).toLong()
}

/** Whether the probe's [info] is a single band of values, such as a DEM: not a picture's colours, nor a palette. */
fun heights(info: JsonObject): Boolean =
    (info["bands"] as? JsonArray)?.size == 1 && (info["palette"] as? JsonPrimitive)?.booleanOrNull != true

/**
 * The lowest and highest value of the first band of [info], GDAL's raster
 * info as JSON with the minimum and maximum worked out; null when it gives none.
 */
fun lowestAndHighest(info: JsonObject): Pair<Double, Double>? {
    val band = (info["bands"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
    fun number(vararg keys: String): Double? = keys.firstNotNullOfOrNull { (band[it] as? JsonPrimitive)?.doubleOrNull?.takeIf(Double::isFinite) }
    val low = number("computedMin", "minimum") ?: return null
    val high = number("computedMax", "maximum") ?: return null
    return low to high
}

/** GDAL's contours of [raster]'s first band every [interval], each with its height in [field], as layer [out] of [made]. */
fun contourArgs(raster: File, interval: Double, field: String, made: File, out: String): Array<String> = arrayOf(
    "raster", "contour",
    "--interval", interval.toBigDecimal().stripTrailingZeros().toPlainString(),
    "--elevation-name", field,
    "--output-format", "GPKG", "--output-layer", out,
    raster.path, made.path,
)

/**
 * Adds to [project] a new layer [name] of lines: the contours of raster
 * [raster] (a DEM) every [interval] of its values, each with its height in
 * field [field]. Refused for a raster of colours, and when the interval would
 * draw no level or more than [MAX_CONTOUR_LEVELS]. Like an imported layer it is
 * saved at once and not undone; the raster's file is only read.
 */
fun contourLayer(project: Project, raster: String, interval: Double, field: String, name: String): Project.Layer {
    require(interval > 0 && interval.isFinite()) { "the interval is more than 0" }
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    // Its lowest and highest values say how many levels the interval makes, before drawing any.
    val read = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("raster", "info", "--format", "json", "--mm", found.file.path))).jsonObject
    lowestAndHighest(read)?.let { (low, high) ->
        val levels = contourLevels(low, high, interval)
        if (levels > MAX_CONTOUR_LEVELS) throw TooManyContours(levels)
        if (levels == 0L) throw NoContours("no level every $interval lies between $low and $high")
    }
    val made = File.createTempFile("geocrew-contour", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(contourArgs(found.file, interval, field, made, "contour"))
        return VectorDataset.open(made.path, update = false, wal = false).use { project.importLayer(it, "contour", project.freeLayerName(name)) }
    } finally {
        made.delete()
    }
}
