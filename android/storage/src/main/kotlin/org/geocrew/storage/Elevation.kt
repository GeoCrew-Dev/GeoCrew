package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.Contours
import org.geocrew.core.project.Limits
import org.geocrew.core.project.Shapes
import org.geocrew.nativelib.VectorDataset

/** A failure: the raster is not a single band of heights. */
class NotHeights(message: String) : Exception(message)

/** A failure: no level of the interval lies between the raster's lowest and highest heights. */
class NoContours(message: String) : Exception(message)

/** A failure: the layer would come to about [size] features or vertices, more than one may have ([Limits]). */
class TooManyVertices(val size: Long) : Exception("about $size, more than a layer may have")

/** Whether the probe's [info] is a single band of values, such as a DEM: not a picture's colours, nor a palette. */
fun heights(info: JsonObject): Boolean =
    (info["bands"] as? JsonArray)?.size == 1 && (info["palette"] as? JsonPrimitive)?.booleanOrNull != true

/** A number as GDAL takes it on its command line: in full, with no exponent, so 1e-7 is 0.0000001. */
fun plainArg(x: Double): String = x.toBigDecimal().stripTrailingZeros().toPlainString()

/** GDAL's contours of [raster]'s first band, a level every [interval] of its stored values from [offset], each with its value in [field], as layer [out] of [made]. */
fun contourArgs(raster: File, interval: Double, offset: Double, field: String, made: File, out: String): Array<String> = arrayOf(
    "raster", "contour",
    "--interval", plainArg(interval),
    "--offset", plainArg(offset),
    "--elevation-name", field,
    "--output-format", "GPKG", "--output-layer", out,
    raster.path, made.path,
)

/** An SQL name in double quotes. */
private fun sqlName(name: String): String = "\"" + name.replace("\"", "\"\"") + "\""

/**
 * Adds to [project] a new layer [name] of lines: the contours of raster
 * [raster] (a DEM) at every multiple of [interval] of its heights, each with
 * its height in field [field]. The band's scale and offset are applied
 * first (a DEM kept in decimetres, say), so the levels and the heights are
 * in its real units. Refused for a raster of colours ([NotHeights]), when no
 * level lies between its lowest and highest heights ([NoContours]), and when
 * the contours would come to more than [Limits.VERTICES] vertices
 * ([TooManyVertices]), worked out from its size before drawing any. Like an
 * imported layer it is saved at once and not undone; the raster's file is
 * only read.
 */
fun contourLayer(project: Project, raster: String, interval: Double, field: String, name: String): Made {
    require(interval > 0 && interval.isFinite()) { "the interval is more than 0" }
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val read = Json.parseToJsonElement(gdal(arrayOf("raster", "info", "--format", "json", "--mm", found.file.path))).jsonObject
    val band = (read["bands"] as? JsonArray)?.firstOrNull() as? JsonObject ?: throw NotHeights("$raster has no band")
    fun number(o: JsonObject, key: String): Double? = (o[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf(Double::isFinite)
    val scale = number(band, "scale")?.takeIf { it != 0.0 } ?: 1.0
    val offset = number(band, "offset") ?: 0.0
    val min = number(band, "computedMin") ?: number(band, "minimum") ?: throw NoContours("$raster has no heights")
    val max = number(band, "computedMax") ?: number(band, "maximum") ?: throw NoContours("$raster has no heights")
    val (lowest, highest) = Contours.heights(min, max, scale, offset)
    val levels = Contours.levels(lowest, highest, interval)
    if (levels == 0L) throw NoContours("no level every $interval lies between $lowest and $highest")
    val size = (read["size"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.longOrNull }
    if (size != null && size.size == 2) {
        val vertices = Contours.vertices(size[0], size[1], levels)
        if (vertices > Limits.VERTICES) throw TooManyVertices(vertices)
    }
    val (storedInterval, storedOffset) = Contours.stored(interval, scale, offset)
    val made = File.createTempFile("geocrew-contour", ".gpkg").also { it.delete() }
    try {
        gdal(contourArgs(found.file, storedInterval, storedOffset, field, made, "contour"))
        return VectorDataset.open(made.path, update = true, wal = false).use { ds ->
            // The stored values back to heights, each the exact multiple of the interval it stands for (Contours.height).
            val f = sqlName(field)
            ds.sql("UPDATE contour SET $f = ROUND(($f * ${plainArg(scale)} + ${plainArg(offset)}) / ${plainArg(interval)}) * ${plainArg(interval)}")
            // GDAL numbers the lines in a field of its own.
            if (chinese()) ds.sql("ALTER TABLE contour RENAME COLUMN \"ID\" TO ${sqlName(Shapes.freeName("编号", setOf(field)))}")
            if (rowCount(ds, "contour") == 0L) throw NoContours("no contour of $raster every $interval")
            Made(takeMade(project, ds, "contour", name))
        }
    } finally {
        made.delete()
    }
}
