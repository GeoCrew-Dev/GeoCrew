package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import org.geocrew.nativelib.GeoCrewNative

/** How many places one run of GDAL reads: a long list goes in several runs. */
private const val SAMPLES_AT_ONCE = 500

/**
 * Where [x], [y] (in the raster's CRS) falls on a raster of [width] by
 * [height] pixels laid out by GDAL's geotransform [transform]: its column
 * and line, with their fractions, from the top left corner. Null off the
 * raster, or for a geotransform that cannot be turned round.
 */
fun pixelOf(transform: List<Double>, width: Int, height: Int, x: Double, y: Double): Pair<Double, Double>? {
    if (transform.size != 6 || !x.isFinite() || !y.isFinite()) return null
    val (x0, a, b, y0, c, d) = transform
    val det = a * d - b * c
    if (det == 0.0 || !det.isFinite()) return null
    val dx = x - x0
    val dy = y - y0
    val column = (d * dx - b * dy) / det
    val line = (a * dy - c * dx) / det
    return if (column >= 0 && line >= 0 && column < width && line < height) column to line else null
}

private operator fun <T> List<T>.component6(): T = this[5]

/**
 * The value of the first band at each place GDAL's raster pixel-info gave in
 * [output] (its GeoJSON), in order; null where it gave none, and where it is
 * [noData] or not a number.
 */
fun pixelValues(output: String, noData: Double?): List<Double?> {
    val features = (Json.parseToJsonElement(output).jsonObject["features"] as? JsonArray).orEmpty()
    return features.map { f ->
        val band = (((f as? JsonObject)?.get("properties") as? JsonObject)?.get("bands") as? JsonArray)?.firstOrNull() as? JsonObject
        val value = (band?.get("unscaled_value") as? JsonPrimitive)?.doubleOrNull ?: (band?.get("raw_value") as? JsonPrimitive)?.doubleOrNull
        value?.takeIf { it.isFinite() && it != noData }
    }
}

// The first position of a point or of several.
internal fun firstPosition(geometry: JsonObject?): Pair<Double, Double>? {
    fun position(e: JsonElement?): Pair<Double, Double>? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return x to y
    }
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return null
    return when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Point" -> position(coordinates)
        "MultiPoint" -> position(coordinates.firstOrNull())
        else -> null
    }
}

/** What the file of a raster says of its pixels: its CRS, GDAL's geotransform, its size and the no-data value of its first band. */
internal class RasterGrid(val wkt: String, val transform: List<Double>, val width: Int, val height: Int, val noData: Double?)

/** The pixels of [raster] as its file says. Throws [NoCrs] when the raster does not say where it is. */
internal fun rasterGrid(raster: Project.Raster): RasterGrid {
    val info = Json.parseToJsonElement(GeoCrewNative.run(arrayOf("raster", "info", "--format", "json", raster.file.path))).jsonObject
    val wkt = ((info["coordinateSystem"] as? JsonObject)?.get("wkt") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: throw NoCrs("${raster.name} does not say its CRS")
    val transform = (info["geoTransform"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }.orEmpty()
    val size = (info["size"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }.orEmpty()
    val band = (info["bands"] as? JsonArray)?.firstOrNull() as? JsonObject
    val noData = (band?.get("noDataValue") as? JsonPrimitive)?.doubleOrNull
    return RasterGrid(wkt, transform, size.getOrNull(0) ?: 0, size.getOrNull(1) ?: 0, noData)
}

/**
 * The value of the first band of [raster] at each of [pixels] (column and
 * line, with their fractions, from the top left; all on the raster), in order,
 * a few hundred at a time; null where it has no data ([noData]).
 */
internal fun pixelReads(raster: Project.Raster, noData: Double?, pixels: List<Pair<Double, Double>>): List<Double?> {
    val values = arrayOfNulls<Double>(pixels.size)
    for (batch in pixels.indices.chunked(SAMPLES_AT_ONCE)) {
        val args = arrayOf("raster", "pixel-info") +
            batch.map { i -> pixels[i].let { (column, line) -> "--position=$column,$line" } } +
            arrayOf(raster.file.path)
        val read = pixelValues(GeoCrewNative.run(args), noData)
        batch.forEachIndexed { k, i -> values[i] = read.getOrNull(k) }
    }
    return values.toList()
}

/**
 * The value of the first band of [raster] at each of [points] (in [srs]), in
 * order, from the pixel each lies in; null for none, off the raster and where
 * it has no data. Throws [NoCrs] when the raster does not say where it is.
 */
internal fun rasterValues(raster: Project.Raster, srs: String, points: List<Pair<Double, Double>?>): List<Double?> {
    val grid = rasterGrid(raster)

    // Where each point falls on the raster, in its CRS: the pixels of those on it are read.
    val xy = DoubleArray(points.size * 2) { Double.NaN }
    points.forEachIndexed { i, p -> if (p != null) { xy[2 * i] = p.first; xy[2 * i + 1] = p.second } }
    val moved = Crs.transform(srs, grid.wkt, xy)
    val pixels = points.indices.map { i -> pixelOf(grid.transform, grid.width, grid.height, moved[2 * i], moved[2 * i + 1]) }
    val on = pixels.indices.filter { pixels[it] != null }
    val read = pixelReads(raster, grid.noData, on.map { pixels[it]!! })
    val values = arrayOfNulls<Double>(points.size)
    on.forEachIndexed { k, i -> values[i] = read[k] }
    return values.toList()
}

/**
 * Adds to [project] a new layer [name] of points: each saved point feature of
 * [layer], with its values and the value of raster [raster] (a single band,
 * such as a DEM) at its place (a multipoint at its first point) in field
 * [field] (numbered when the layer has it), the pixel the point lies in, empty
 * off the raster and where it has no data. In the layer's CRS. Like an
 * imported layer it is saved at once and not undone; the raster's file is only
 * read. Gives the layer and how many points got no value. Throws [NotPoints]
 * for a layer of lines or areas, [NotHeights] for a raster of colours and
 * [NoCrs] when either does not say where it is.
 */
fun sampleLayer(project: Project, layer: String, raster: String, field: String, name: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val added = freeField(field.ifBlank { raster }, kept)
    val features = store.features()
    val values = rasterValues(found, srs, features.map { firstPosition(it.geometry) })

    val rows = features.mapIndexed { i, f ->
        f.geometry to (f.properties.filterKeys { it in kept } + (added to (values[i]?.let { JsonPrimitive(it) } ?: JsonNull)))
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", added); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name) to values.count { it == null }
}
