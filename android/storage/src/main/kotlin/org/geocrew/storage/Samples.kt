package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.PixelRuns
import org.geocrew.core.project.Pixels
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.Shapes.Xy

/** How many places one run of GDAL reads: a long list goes in several runs. */
private const val SAMPLES_AT_ONCE = 500

/**
 * The value of the first band at each place GDAL's raster pixel-info gave in
 * [output] (its GeoJSON), in order, with the band's scale and offset applied;
 * null where it gave none, and where the stored value is [noData] or not a
 * number.
 */
internal fun pixelValues(output: String, noData: Double?): List<Double?> {
    val features = (Json.parseToJsonElement(output).jsonObject["features"] as? JsonArray).orEmpty()
    return features.map { f ->
        val band = (((f as? JsonObject)?.get("properties") as? JsonObject)?.get("bands") as? JsonArray)?.firstOrNull() as? JsonObject
        val raw = (band?.get("raw_value") as? JsonPrimitive)?.doubleOrNull
        val value = (band?.get("unscaled_value") as? JsonPrimitive)?.doubleOrNull ?: raw
        value?.takeIf { it.isFinite() && raw != noData }
    }
}

/** What the file of a raster says of its pixels: its CRS, GDAL's geotransform, its size and, of its first band, the no-data value, the scale and offset from what is stored to the real values, and whether it keeps [floats] of four bytes. */
internal class RasterGrid(
    val wkt: String,
    val transform: List<Double>,
    val width: Int,
    val height: Int,
    val noData: Double?,
    val scale: Double = 1.0,
    val offset: Double = 0.0,
    private val floats: Boolean = false,
) {
    /** Whether the stored [raw] says no data. GDAL gives that number with the digits a float needs, or a file as it was typed, so floats are compared as floats. */
    fun empty(raw: Double): Boolean = noData != null && (raw == noData || floats && raw.toFloat() == noData.toFloat())

    // The longitude of its middle; null when it is not in longitude and latitude.
    private val middle: Double? = if (transform.size == 6 && Across180.geographic(wkt)) transform[0] + transform[1] * width / 2 + transform[2] * height / 2 else null

    /**
     * What to add to longitude [x] to have it as this raster counts them: -179.99
     * is 180.01 on one that goes on past 180, 180.01 is -179.99 on one that begins
     * before -180. 0 when it is not in longitude and latitude.
     */
    fun turn(x: Double): Double = middle?.let { Across180.turn(x, it) } ?: 0.0
}

/** The pixels of [raster] as its file says. Throws [NoCrs] when the raster does not say where it is. */
internal fun rasterGrid(raster: Project.Raster): RasterGrid {
    val info = Json.parseToJsonElement(gdal(arrayOf("raster", "info", "--format", "json", raster.file.path))).jsonObject
    val wkt = ((info["coordinateSystem"] as? JsonObject)?.get("wkt") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        ?: throw NoCrs("${raster.name} does not say its CRS")
    val transform = (info["geoTransform"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }.orEmpty()
    val size = (info["size"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }.orEmpty()
    val band = (info["bands"] as? JsonArray)?.firstOrNull() as? JsonObject
    fun number(key: String): Double? = (band?.get(key) as? JsonPrimitive)?.doubleOrNull
    return RasterGrid(
        wkt, transform, size.getOrNull(0) ?: 0, size.getOrNull(1) ?: 0,
        number("noDataValue"), number("scale")?.takeIf { it.isFinite() } ?: 1.0, number("offset")?.takeIf { it.isFinite() } ?: 0.0,
        floats = (band?.get("type") as? JsonPrimitive)?.contentOrNull == "Float32",
    )
}

/**
 * The value of the first band of [raster] in each of [pixels] (column to
 * line from the top left, all on the raster), in order, null where it has no
 * data: read in blocks where they lie close together, else one by one ([readRuns]).
 */
internal fun pixelReads(raster: Project.Raster, grid: RasterGrid, pixels: List<Pair<Int, Int>>): List<Double?> {
    val values = DoubleArray(pixels.size) { Double.NaN }
    val runs = PixelRuns()
    pixels.forEachIndexed { i, (column, line) -> runs.add(i, line, column, column) }
    readRuns(raster, grid, runs) { i, _, _, value -> values[i] = value }
    return values.map { v -> v.takeUnless { it.isNaN() } }
}

/** As [pixelReads], each pixel by itself from its middle, a few hundred a run of GDAL. */
internal fun singleReads(raster: Project.Raster, grid: RasterGrid, pixels: List<Pair<Int, Int>>): List<Double?> {
    val values = arrayOfNulls<Double>(pixels.size)
    for (batch in pixels.indices.chunked(SAMPLES_AT_ONCE)) {
        val args = arrayOf("raster", "pixel-info") +
            batch.map { i -> pixels[i].let { (column, line) -> "--position=${column + 0.5},${line + 0.5}" } } +
            arrayOf(raster.file.path)
        val read = pixelValues(gdal(args), grid.noData)
        batch.forEachIndexed { k, i -> values[i] = read.getOrNull(k) }
    }
    return values.toList()
}

/**
 * Where each of [places] (in [srs]) falls on [grid]: its column and line with
 * fractions, null for none, off the raster and where PROJ cannot take it to
 * the raster's CRS.
 */
internal fun pixelsOf(grid: RasterGrid, srs: String, places: List<Xy?>): List<Xy?> {
    val xy = DoubleArray(places.size * 2) { Double.NaN }
    places.forEachIndexed { i, p -> if (p != null) { xy[2 * i] = p.x; xy[2 * i + 1] = p.y } }
    val moved = Crs.transform(srs, grid.wkt, xy)
    return places.indices.map { i -> Pixels.of(grid.transform, grid.width, grid.height, moved[2 * i] + grid.turn(moved[2 * i]), moved[2 * i + 1]) }
}

/**
 * The value of [raster] at each of [pixels] (column and line with fractions,
 * null for none), weighed from the four pixels round it ([Pixels.bilinear]);
 * each pixel is read once however many places need it.
 */
internal fun bilinearReads(raster: Project.Raster, grid: RasterGrid, pixels: List<Xy?>): List<Double?> {
    val needed = pixels.filterNotNull().flatMap { Pixels.around(it.x, it.y, grid.width, grid.height) }.distinct()
    val read = needed.zip(pixelReads(raster, grid, needed)).toMap()
    return pixels.map { p -> p?.let { Pixels.bilinear(it.x, it.y, grid.width, grid.height) { c, l -> read[c to l] } } }
}

/**
 * Adds to [project] a new layer [name] of points: each saved point of
 * [layer] (a multipoint by its first), with its values and the value of
 * raster [raster] (a single band, such as a DEM, its scale and offset
 * applied) at its place in field [field] (numbered when the layer has it).
 * The value is weighed from the four pixels round the place (bilinear), so it
 * changes smoothly from pixel to pixel; next to a pixel with no data it is
 * the value of the pixel the point is in. In the layer's CRS; the raster's
 * file is only read. Points off the raster (off_raster) and on a pixel with no
 * data (no_data) are kept with the field empty and counted, as are lines and
 * areas (not_point) and features with no place (empty), which are left out.
 * Throws [NotPoints] for a layer with no points, [NotHeights] for a raster of
 * colours and [NoCrs] when either does not say where it is.
 */
fun sampleLayer(project: Project, layer: String, raster: String, field: String, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val found = project.rasters.firstOrNull { it.name == raster } ?: throw IllegalArgumentException("there is no raster $raster")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if (!heights(found.info)) throw NotHeights("$raster is not a single band of heights")
    val store = project.target(layer).store
    val features = savedFeatures(project, layer)
    if (features.none { Shapes.kind(it.geometry) == Shapes.POINT }) throw NotPoints("$layer holds no points").orNoShapes(own, features, "POINT")
    val grid = rasterGrid(found)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val added = Shapes.freeName(field.ifBlank { raster }, kept)

    var empty = 0
    var notPoint = 0
    val points = features.filter { f ->
        when {
            Shapes.box(f.geometry) == null -> { empty++; false }
            Shapes.kind(f.geometry) != Shapes.POINT -> { notPoint++; false }
            else -> true
        }
    }
    val pixels = pixelsOf(grid, srs, points.map { Shapes.points(it.geometry).firstOrNull() })
    val values = bilinearReads(found, grid, pixels)
    val off = pixels.count { it == null }
    val noData = values.indices.count { pixels[it] != null && values[it] == null }
    val rows = points.mapIndexed { i, f ->
        val value: JsonElement = values[i]?.let { JsonPrimitive(it) } ?: JsonNull
        f.geometry to (f.properties.filterKeys { it in kept } + (added to value))
    }
    val counts = mapOf(ToolResult.OFF_RASTER to off, ToolResult.NO_DATA to noData, ToolResult.NOT_POINT to notPoint, ToolResult.EMPTY to empty)
    return Made(
        importRows(project, own.geometry ?: "POINT", srs, fields + Field(added, FieldType.REAL), rows, name),
        counts.values.sum(),
        counts.filterValues { it > 0 }.keys.firstOrNull(),
    )
}
