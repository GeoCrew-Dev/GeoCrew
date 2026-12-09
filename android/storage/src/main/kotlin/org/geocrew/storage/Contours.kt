package org.geocrew.storage

import java.io.File
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.FieldType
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

/** The fewest and most levels from one index contour to the next: every second to every tenth. */
const val MIN_INDEX_EVERY = 2
const val MAX_INDEX_EVERY = 10

/** The field that marks index contours, 1 for one and 0 for the others, in the project's [language]. */
fun indexField(language: String): String = if (language == "zh") "计曲线" else "index_contour"

/**
 * Whether the contour at [height] is an index contour: its level, [height]
 * over [interval], a multiple of [every], as when every fifth line of a map
 * is drawn thicker and labelled. Heights below 0 count the same way.
 */
fun isIndexContour(height: Double, interval: Double, every: Int): Boolean =
    Math.floorMod((height / interval).roundToLong(), every.toLong()) == 0L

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
 * draw no level or more than [MAX_CONTOUR_LEVELS]. With [index], every
 * [index]th level (counted from 0) is marked 1 in the field [indexField] in
 * the project's [language], and the others 0, to draw index contours by.
 * Like an imported layer it is saved at once and not undone; the raster's
 * file is only read.
 */
fun contourLayer(
    project: Project,
    raster: String,
    interval: Double,
    field: String,
    name: String,
    index: Int? = null,
    language: String = "en",
): Project.Layer {
    require(index == null || index in MIN_INDEX_EVERY..MAX_INDEX_EVERY) { "index contours come every $MIN_INDEX_EVERY to $MAX_INDEX_EVERY levels" }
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
        return VectorDataset.open(made.path, update = false, wal = false).use { ds ->
            if (index == null) project.importLayer(ds, "contour", project.freeLayerName(name))
            else indexContours(project, ds, field, interval, index, name, language)
        }
    } finally {
        made.delete()
    }
}

/** GDAL's contours in [ds], each with its height in [field], as a new layer with the index contours marked. */
private fun indexContours(project: Project, ds: VectorDataset, field: String, interval: Double, every: Int, name: String, language: String): Project.Layer {
    val info = Json.parseToJsonElement(ds.layerInfo("contour")).jsonObject
    val srs = (info["srs"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: throw NoCrs("the contours do not say their CRS")
    val declared = (info["geometryType"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: "LINESTRING"
    val fields = info.getValue("fields").jsonArray.map { it.jsonObject }
        .map { it.getValue("name").jsonPrimitive.content to FieldType.of(it.getValue("type").jsonPrimitive.content) }
        .filter { (n, t) -> t != FieldType.OTHER && n.isNotBlank() }
    val kept = fields.map { it.first }.toSet()
    val marked = freeField(indexField(language), kept)
    val features = Json.decodeFromString(ListSerializer(Feature.serializer()), ds.features("contour"))
    val multi = features.any { (it.geometry?.get("type") as? JsonPrimitive)?.contentOrNull?.startsWith("Multi") == true }
    val geometry = if (multi && !declared.startsWith("MULTI")) "MULTI$declared" else declared
    val rows = features.map { f ->
        val height = (f.properties[field] as? JsonPrimitive)?.doubleOrNull
        val mark: JsonElement = JsonPrimitive(if (height != null && isIndexContour(height, interval, every)) 1 else 0)
        f.geometry to (f.properties.filterKeys { it in kept } + (marked to mark))
    }
    val described = buildJsonArray {
        for ((n, t) in fields) add(buildJsonObject { put("name", n); put("type", t.name.lowercase()) })
        add(buildJsonObject { put("name", marked); put("type", "integer") })
    }.toString()
    return importRows(project, geometry, srs, described, rows, project.freeLayerName(name))
}
