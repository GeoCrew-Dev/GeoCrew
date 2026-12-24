package org.geocrew.storage

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Geodesic
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.RasterFormula
import org.geocrew.core.project.Shapes.Xy

/** A failure of a raster tool that its [code] says whole: one of [RasterTools.FAILURES]. */
class RasterRefused(val code: String, message: String) : Exception(message)

/** How big a tool's raster is to be: [width] by [height] pixels, taking at most [bytes] of the phone's room while it is made. */
data class RasterSize(val width: Long, val height: Long, val bytes: Long)

/** What GDAL says of raster [path]: enough to work with it. */
internal class RasterFacts(info: JsonObject, val path: String) {
    class Band(val type: String, val noData: Double?, val scale: Double, val offset: Double, val palette: Boolean)

    val wkt: String = ((info["coordinateSystem"] as? JsonObject)?.get("wkt") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: throw NoCrs("$path does not say its CRS")
    private val size = (info["size"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }
    val width = size[0]
    val height = size[1]
    val transform: List<Double> = (info["geoTransform"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
    val bands: List<Band> = (info["bands"] as? JsonArray).orEmpty().map { it.jsonObject }.map { b ->
        fun number(key: String) = (b[key] as? JsonPrimitive)?.doubleOrNull?.takeIf { it.isFinite() }
        fun text(key: String) = (b[key] as? JsonPrimitive)?.contentOrNull
        // NaN and the like for no data count as saying so: GDAL knows them.
        val none = (b["noDataValue"] as? JsonPrimitive)?.contentOrNull?.let { it.toDoubleOrNull() ?: Double.NaN }
        Band(text("type").orEmpty(), none, number("scale")?.takeIf { it != 0.0 } ?: 1.0, number("offset") ?: 0.0, b["colorTable"] != null || text("colorInterpretation") == "Palette")
    }
    val alpha: Boolean = (info["bands"] as? JsonArray).orEmpty().any { ((it.jsonObject["colorInterpretation"] as? JsonPrimitive)?.contentOrNull) == "Alpha" }
    val single: Boolean get() = bands.size == 1
    val floats: Boolean get() = bands.any { "Float" in it.type }
    val upright: Boolean get() = transform.size == 6 && transform[2] == 0.0 && transform[4] == 0.0 && transform[1] > 0 && transform[5] < 0

    /** Kinds by number (land use, a map scanned in few colours), not amounts: two of them have no middle. Guessed from how they are kept. */
    val classes: Boolean get() = single && (bands[0].palette || bands[0].type in listOf("Byte", "UInt8", "Int8"))

    /** Where its corners are, in its own CRS: west, south, east, north. */
    val box: List<Double> get() {
        fun x(c: Int, l: Int) = transform[0] + c * transform[1] + l * transform[2]
        fun y(c: Int, l: Int) = transform[3] + c * transform[4] + l * transform[5]
        val at = listOf(0 to 0, width to 0, 0 to height, width to height)
        return listOf(at.minOf { x(it.first, it.second) }, at.minOf { y(it.first, it.second) }, at.maxOf { x(it.first, it.second) }, at.maxOf { y(it.first, it.second) })
    }

    companion object {
        fun bytesOf(type: String): Int = when (type) {
            "Byte", "UInt8", "Int8" -> 1
            "Int16", "UInt16", "Float16" -> 2
            "Int32", "UInt32", "Float32" -> 4
            else -> 8
        }
    }
}

/**
 * One run of a raster tool: its files are all in [folder], which whoever
 * asked for it takes away. [run] runs GDAL. Before anything big is written its
 * size is worked out and [room] asked for it; with [only] the size wanted,
 * that is where it ends ([Sized]). No raster it is given is written to: what
 * has to be different about one is a VRT beside it.
 */
internal class RasterJobs(private val folder: File, private val run: (Array<String>) -> String, private val freeSpace: () -> Long, private val only: Boolean = false) {
    /** Thrown with the size, where only that was wanted. */
    class Sized(val size: RasterSize) : Exception()

    private var files = 0

    private fun file(ending: String) = File(folder, "${++files}.$ending")

    /** The whole GeoTIFF a job makes. */
    val made = File(folder, "made.tif")

    private fun gdal(vararg args: String): String = run(arrayOf(*args))

    fun facts(file: File) = RasterFacts(Json.parseToJsonElement(gdal("raster", "info", "--format", "json", file.path)).jsonObject, file.path)

    /** Refuses a raster of [width] by [height] pixels when there is no room for it: [times] as many bytes as it has at most, as many besides for what is on the way. */
    private fun room(width: Long, height: Long, bytesEach: Int, times: Int = 1) {
        val bytes = if (width.toDouble() * height * bytesEach * times > Long.MAX_VALUE / 2) Long.MAX_VALUE / 2 else width * height * bytesEach * times
        if (only) throw Sized(RasterSize(width, height, bytes))
        if (width > MOST_ACROSS || height > MOST_ACROSS || bytes + SPARE > freeSpace()) throw RasterRefused(RasterActions.NO_SPACE, "$width by $height pixels take up to $bytes bytes, ${freeSpace()} are free")
    }

    // Writes [vrt], which reads its sources as it goes, out as the raster made.
    private fun write(vrt: File) {
        val facts = facts(vrt)
        room(facts.width.toLong(), facts.height.toLong(), facts.bands.sumOf { RasterFacts.bytesOf(it.type) })
        run(arrayOf("raster", "convert", *TIFF, vrt.path, made.path))
    }

    /**
     * Raster [path] as the tools want it: its real numbers, a band's scale and
     * offset applied, and, with [gaps], a number that says no data in a single
     * band without one, so what a tool leaves empty is no height of 0. As a
     * VRT where that makes a difference, else the file itself.
     */
    private fun source(path: File, gaps: Boolean = false): RasterFacts {
        var now = facts(path)
        if (now.bands.any { it.scale != 1.0 || it.offset != 0.0 }) {
            val out = file("vrt")
            gdal("raster", "unscale", "--output-format", "VRT", now.path, out.path)
            now = facts(out)
        }
        if (gaps && now.single && !now.bands[0].palette && now.bands[0].noData == null) {
            val (type, none) = when (now.bands[0].type) {
                "Byte", "UInt8", "Int8" -> "Int16" to "-32768"
                "Int16", "UInt16" -> "Int32" to NONE_WHOLE
                "Float32" -> "Float32" to NONE
                else -> "Float64" to NONE
            }
            val out = file("vrt")
            gdal("raster", "convert", "--output-format", "VRT", now.path, out.path)
            val text = out.readText()
            val band = Regex("""<VRTRasterBand dataType="\w+"([^>]*)>""")
            check(band.find(text) != null) { "no band in $out" }
            out.writeText(band.replace(text) { m -> """<VRTRasterBand dataType="$type"${m.groupValues[1]}><NoDataValue>$none</NoDataValue>""" })
            now = facts(out)
        }
        return now
    }

    // Whether pixels between or beside such a raster have to be marked by a band of their own: colours keep no number for it.
    private fun needsAlpha(r: RasterFacts) = !r.alpha && r.bands.all { it.noData == null } && r.bands.size == 3

    // How to work out new pixels of [r]: as told, or else kinds keep to one that is there, and amounts are weighed.
    private fun resampling(r: RasterFacts, told: String?, coarser: Boolean): String = when {
        told != null && told != RasterTools.AUTO -> told
        r.classes -> if (coarser) "mode" else "nearest"
        else -> if (coarser) "average" else "bilinear"
    }

    /** How many units of [srs] across and down a metre is at [x], [y]: 1 in metres; in degrees, and feet, as it is measured there. */
    private fun perMetre(srs: String, x: Double, y: Double): Pair<Double, Double> {
        val said = runCatching { Crs.describe(srs) }.getOrNull()
        if ((said?.get("projected") as? JsonPrimitive)?.booleanOrNull == true && (said["unit"] as? JsonPrimitive)?.contentOrNull?.lowercase() in METRES) return 1.0 to 1.0
        val step = 0.001
        val at = Crs.transform(srs, Crs.LONGITUDE_LATITUDE, doubleArrayOf(x, y, x + step, y, x, y + step))
        fun place(i: Int) = Xy(at[2 * i], at[2 * i + 1])
        val across = Geodesic.distance(place(0), place(1))
        val down = Geodesic.distance(place(0), place(2))
        if (!(across > 0 && down > 0)) throw NothingToMeasure("$x, $y is nowhere on the ground", AnalysisActions.NOT_CONVERTED)
        return step / across to step / down
    }

    private fun perMetre(r: RasterFacts): Pair<Double, Double> = r.box.let { (w, s, e, n) -> perMetre(r.wkt, (w + e) / 2, (s + n) / 2) }

    /** The part of [raster] within the areas of layer [WORK_LAYER] of [areas], whose bounds in the raster's CRS are [bounds]; with [box] all within those bounds. */
    fun clip(raster: File, areas: File, bounds: List<Double>, box: Boolean) {
        val from = source(raster, gaps = !box)
        val (w, s, e, n) = from.box
        val part = listOf(maxOf(w, bounds[0]), maxOf(s, bounds[1]), minOf(e, bounds[2]), minOf(n, bounds[3]))
        if (part[0] >= part[2] || part[1] >= part[3]) throw RasterRefused(RasterTools.APART, "the areas and the raster do not meet")
        val within = file("vrt")
        gdal("raster", "clip", "--bbox", part.joinToString(",", transform = ::plainArg), "--allow-bbox-outside-source", "--output-format", "VRT", from.path, within.path)
        if (box) return write(within)
        val out = file("vrt")
        val alpha = if (needsAlpha(from)) arrayOf("--add-alpha") else emptyArray()
        // The areas reach past the raster here and there; what lies outside them has no data.
        run(arrayOf("raster", "clip", "--like", areas.path, "--like-layer", WORK_LAYER, "--allow-bbox-outside-source", *alpha, "--output-format", "VRT", within.path, out.path))
        val cut = file("vrt")
        gdal("raster", "clip", "--bbox", part.joinToString(",", transform = ::plainArg), "--allow-bbox-outside-source", "--output-format", "VRT", out.path, cut.path)
        write(cut)
    }

    /** [rasters] as one, in the first's CRS and as fine as the finest; where they overlap, the first of them that has data. */
    fun mosaic(rasters: List<File>, told: String?) {
        val all = rasters.map { source(it, gaps = true) }
        if (all.map { it.bands.size }.distinct().size > 1 || all.any { it.bands[0].palette != all[0].bands[0].palette }) throw RasterRefused(RasterTools.NOT_ALIKE, "the rasters have ${all.map { it.bands.size }} bands")
        val types = all.flatMap { r -> r.bands.map { it.type } }.distinct()
        val alpha = all.any(::needsAlpha)
        val alike = all.mapIndexed { i, r ->
            var now = r.path
            if (types.size > 1) {
                val out = file("vrt")
                gdal("raster", "set-type", "--output-data-type", if (types.any { RasterFacts.bytesOf(it) > 4 || it == "Int32" || it == "UInt32" }) "Float64" else "Float32", "--output-format", "VRT", now, out.path)
                now = out.path
            }
            if (i > 0 && !Crs.same(r.wkt, all[0].wkt)) {
                val out = file("vrt")
                val seen = if (alpha) arrayOf("--add-alpha") else emptyArray()
                val into = arrayOf("raster", "reproject", "--dst-crs", all[0].wkt, "--resampling", resampling(r, told, coarser = false), *seen, "--output-format", "VRT", now)
                run(into + out.path)
                now = onPixelsOf(all[0], facts(out))?.let { (box, size) -> file("vrt").also { run(into + arrayOf("--bbox", box, "--resolution", size, it.path)) }.path } ?: out.path
            }
            now
        }
        val bands = alike.map { facts(File(it)).bands.size }
        // One reprojected has a band more, for where it is nothing: then all have.
        val even = if (bands.distinct().size == 1) alike else alike.mapIndexed { i, path ->
            if (bands[i] == bands.max()) path
            else file("vrt").also { out -> gdal("raster", "reproject", "--dst-crs", all[0].wkt, "--resampling", "nearest", "--add-alpha", "--output-format", "VRT", path, out.path) }.path
        }
        val out = file("vrt")
        val own = if (alpha && even === alike) arrayOf("--add-alpha") else emptyArray()
        // GDAL lays each over those before it.
        run(arrayOf("raster", "mosaic", "--resolution", "highest", *own, "--output-format", "VRT", *even.reversed().toTypedArray(), out.path))
        write(out)
    }

    // The box and the pixel size for [r], in [grid]'s CRS now, to lie on [grid]'s own pixels: else those would have to be moved to lie on its. Null when it is finer by far, or [grid] lies askew.
    private fun onPixelsOf(grid: RasterFacts, r: RasterFacts): Pair<String, String>? {
        if (!grid.upright || r.transform[1] < grid.transform[1] * 0.75) return null
        val (x0, dx) = grid.transform[0] to grid.transform[1]
        val (y0, dy) = grid.transform[3] to -grid.transform[5]
        val (w, s, e, n) = r.box
        val box = listOf(x0 + floor((w - x0) / dx) * dx, y0 - ceil((y0 - s) / dy) * dy, x0 + ceil((e - x0) / dx) * dx, y0 - floor((y0 - n) / dy) * dy)
        return box.joinToString(",", transform = ::plainArg) to "${plainArg(dx)},${plainArg(dy)}"
    }

    /** [raster] in CRS [srs]. Gives the name of the CRS it was in. */
    fun reproject(raster: File, srs: String, told: String?): String? {
        val from = source(raster, gaps = true)
        if (Crs.nameOf(srs) == null) throw UnknownCrs("no CRS $srs")
        val out = file("vrt")
        val alpha = if (needsAlpha(from)) arrayOf("--add-alpha") else emptyArray()
        run(arrayOf("raster", "reproject", "--dst-crs", srs, "--resampling", resampling(from, told, coarser = false), *alpha, "--output-format", "VRT", from.path, out.path))
        write(out)
        return Crs.nameOf(from.wkt)
    }

    /** [raster] in pixels of [metres] on the ground. */
    fun resize(raster: File, metres: Double, told: String?) {
        val from = source(raster)
        val (x, y) = perMetre(from)
        val across = metres * x
        val down = metres * y
        val (w, s, e, n) = from.box
        val columns = ((e - w) / across).coerceAtLeast(1.0).toLong()
        val lines = ((n - s) / down).coerceAtLeast(1.0).toLong()
        // Worked out here first: GDAL would fail on more pixels than it can count.
        if (columns > MOST_ACROSS || lines > MOST_ACROSS) room(columns, lines, from.bands.sumOf { RasterFacts.bytesOf(it.type) })
        val out = file("vrt")
        gdal("raster", "resize", "--resolution", "${plainArg(across)},${plainArg(down)}", "--resampling", resampling(from, told, coarser = across > abs(from.transform[1])), "--output-format", "VRT", from.path, out.path)
        write(out)
    }

    /** What [algorithm] ("slope") makes of [raster], a raster of numbers, pixel for pixel, given [args]; its pixels take [bytes] each. */
    fun terrain(algorithm: String, raster: File, args: List<String>, bytes: Int) {
        val from = numbers(raster)
        room(from.width.toLong(), from.height.toLong(), bytes)
        run(arrayOf("raster", algorithm, *args.toTypedArray(), *TIFF, from.path, made.path))
    }

    private fun numbers(raster: File, gaps: Boolean = false): RasterFacts =
        source(raster, gaps).also { if (!it.single || it.bands[0].palette) throw NotHeights("${raster.name} is not a single band of numbers") }

    /** [raster] with its gaps filled from their edges, up to [args]' distance. */
    fun fill(raster: File, args: List<String>) {
        val from = numbers(raster)
        if (from.bands[0].noData == null) throw RasterRefused(RasterTools.NO_GAPS, "${raster.name} has no pixel without data")
        room(from.width.toLong(), from.height.toLong(), RasterFacts.bytesOf(from.bands[0].type))
        run(arrayOf("raster", "fill-nodata", *args.toTypedArray(), *TIFF, from.path, made.path))
    }

    /** [raster] of kinds without patches of fewer pixels than [args] say. */
    fun sieve(raster: File, args: List<String>) {
        val from = source(raster)
        if (!from.single) throw NotHeights("${raster.name} is not a single band of numbers")
        if (from.floats) throw RasterRefused(RasterTools.NOT_CLASSES, "${raster.name} has numbers with decimals")
        room(from.width.toLong(), from.height.toLong(), RasterFacts.bytesOf(from.bands[0].type))
        run(arrayOf("raster", "sieve", *args.toTypedArray(), *TIFF, from.path, made.path))
    }

    /** Areas of [raster]'s pixels with one number, as layer [layer] of a GeoPackage, the number in [field]; its numbers first rounded down to multiples of [every], when given. */
    fun polygonize(raster: File, every: Double?, args: List<String>, field: String, layer: String): File {
        var from = source(raster, gaps = true)
        if (!from.single) throw NotHeights("${raster.name} is not a single band of numbers")
        if (every == null && from.floats && from.width.toLong() * from.height > MOST_ODD) throw RasterRefused(RasterTools.TOO_MANY_KINDS, "${raster.name} has numbers with decimals: no two pixels alike")
        if (every != null) {
            calculate(RasterFormula("floor(A / ${plainArg(every)}) * ${plainArg(every)}"), listOf(raster), then = "vrt")
            from = facts(calculated!!)
        }
        // Its size is not known before; as much as the raster itself is what it takes where the kinds lie in patches.
        room(from.width.toLong(), from.height.toLong(), 1)
        val out = File(folder, "areas.gpkg")
        run(arrayOf("raster", "polygonize", *args.toTypedArray(), "--attribute-name", field, "--output-layer", layer, "--output-format", "GPKG", from.path, out.path))
        return out
    }

    /** The features of layer [WORK_LAYER] of [features], in CRS [srs] and within [bounds], as pixels of [metres]: their numbers in [field] ([whole] when all are), or 1 for all. [areas] when all of them are. */
    fun rasterize(features: File, srs: String, bounds: List<Double>, metres: Double, field: String?, whole: Boolean, areas: Boolean, args: List<String>) {
        val (w, s, e, n) = bounds
        val (x, y) = perMetre(srs, (w + e) / 2, (s + n) / 2)
        val across = metres * x
        val down = metres * y
        // On whole pixels from 0, so two layers' rasters of one size lie on the same ones. A point or a line on the east or
        // the south edge has a pixel to be in; an area ends there.
        val more = if (areas) 0.0 else 1.0
        val left = floor(w / across)
        val top = ceil(n / down)
        val columns = maxOf(ceil(e / across) - left, floor(e / across) + more - left, 1.0).toLong()
        val lines = maxOf(top - floor(s / down), top - ceil(s / down) + more, 1.0).toLong()
        val type = if (field == null) "Byte" else if (whole) "Int32" else "Float32"
        room(columns, lines, RasterFacts.bytesOf(type))
        val none = if (field == null) "0" else if (whole) NONE_WHOLE else NONE
        val what = if (field == null) arrayOf("--burn", "1") else arrayOf("--attribute-name", field)
        val extent = listOf(left * across, (top - lines) * down, (left + columns) * across, top * down)
        run(arrayOf(
            "vector", "rasterize", "--input-layer", WORK_LAYER, *what, *args.toTypedArray(), "--extent", extent.joinToString(",", transform = ::plainArg),
            "--size", "$columns,$lines", "--nodata=$none", "--init=$none", "--output-data-type", type, *TIFF, features.path, made.path,
        ))
    }

    /**
     * What of [raster] (heights) is seen from any of [eyes] (in its CRS), up to
     * [metres] away: 1, and nothing where it is not. GDAL measures in the
     * raster's own units, so one not in metres is taken into the UTM zone the
     * eyes lie in first. [args] are its heights of the eye and of what is
     * looked for.
     */
    fun viewshed(raster: File, eyes: List<Xy>, metres: Double, args: List<String>) {
        var from = numbers(raster)
        var places = eyes
        val on = from.box.let { (w, s, e, n) -> { p: Xy -> p.x in w..e && p.y in s..n } }
        val there = eyes.filter(on)
        if (there.isEmpty()) throw RasterRefused(RasterTools.APART, "no place to look from is on the raster")
        places = there
        val (perX, _) = perMetre(from)
        if (perX != 1.0 || !from.upright) {
            val at = Crs.transform(from.wkt, Crs.LONGITUDE_LATITUDE, places.flatMap { listOf(it.x, it.y) }.toDoubleArray())
            val longitude = (at.filterIndexed { i, _ -> i % 2 == 0 }.let { it.min() + it.max() }) / 2
            val latitude = (at.filterIndexed { i, _ -> i % 2 == 1 }.let { it.min() + it.max() }) / 2
            val zone = "EPSG:${if (latitude < 0) 327 else 326}${(floor((longitude + 180) / 6).toInt().mod(60) + 1).toString().padStart(2, '0')}"
            val moved = Crs.transform(Crs.LONGITUDE_LATITUDE, zone, at)
            places = places.indices.map { Xy(moved[2 * it], moved[2 * it + 1]) }
            val round = listOf(places.minOf { it.x } - metres, places.minOf { it.y } - metres, places.maxOf { it.x } + metres, places.maxOf { it.y } + metres)
            val out = file("vrt")
            gdal("raster", "reproject", "--dst-crs", zone, "--resampling", "bilinear", "--bbox", round.joinToString(",", transform = ::plainArg), "--dst-nodata=$NONE", "--output-format", "VRT", typed(from, "Float32"), out.path)
            from = facts(out)
        }
        val (w, s, e, n) = from.box
        val columns = ((minOf(e, places.maxOf { it.x } + metres) - maxOf(w, places.minOf { it.x } - metres)) / from.transform[1]).toLong() + 1
        val lines = ((minOf(n, places.maxOf { it.y } + metres) - maxOf(s, places.minOf { it.y } - metres)) / -from.transform[5]).toLong() + 1
        room(columns, lines, 1, times = places.size + 1)
        val seen = places.mapIndexed { i, p ->
            LongWork.at(i, places.size)
            file("tif").also { out ->
                run(arrayOf("raster", "viewshed", "--position=${plainArg(p.x)},${plainArg(p.y)}", "--max-distance", plainArg(metres), *args.toTypedArray(), "--visible-value", "1", "--dst-nodata", "0", *TIFF, from.path, out.path))
            }
        }
        val together = file("vrt")
        if (seen.size == 1) gdal("raster", "convert", "--output-format", "VRT", seen[0].path, together.path)
        else run(arrayOf("raster", "mosaic", "--pixel-function", "max", "--output-format", "VRT", *seen.map { it.path }.toTypedArray(), together.path))
        run(arrayOf("raster", "convert", *TIFF, together.path, made.path))
    }

    private fun typed(r: RasterFacts, type: String): String = file("vrt").also { gdal("raster", "set-type", "--output-data-type", type, "--output-format", "VRT", r.path, it.path) }.path

    // The numbers [calculate] worked out, before they are written out.
    private var calculated: File? = null

    /**
     * [formula] on [rasters] (A, B and C by their place; null where none is
     * given), pixel by pixel of the first it names; the others are laid onto
     * its pixels where they are not on them already. Read and written a strip
     * at a time, whatever the size.
     */
    fun calculate(formula: RasterFormula, rasters: List<File?>, then: String = "tif") {
        val asked = formula.rasters.toList()
        if (asked.isEmpty()) throw RasterRefused(RasterTools.NO_RASTER_IN_IT, "the formula names no raster")
        val missing = asked.firstOrNull { rasters.getOrNull(it) == null }
        if (missing != null) throw RasterRefused(RasterTools.RASTER_NOT_GIVEN, "the formula has ${"ABC"[missing]}, and none is given")
        val all = asked.map { numbers(rasters[it]!!) }.toMutableList()
        if (!all[0].upright) all[0] = facts(file("vrt").also { gdal("raster", "reproject", "--dst-crs", all[0].wkt, "--resampling", "nearest", "--dst-nodata=$NONE", "--output-format", "VRT", typed(all[0], "Float64"), it.path) })
        val grid = all[0]
        // The strips on the way, eight bytes a number, are small beside what is made: four bytes a number, and the GeoTIFF of as many.
        room(grid.width.toLong(), grid.height.toLong(), 4, times = 2)
        for (i in 1 until all.size) {
            val r = all[i]
            if (r.width == grid.width && r.height == grid.height && r.wkt == grid.wkt && r.transform == grid.transform) continue
            val coarser = r.upright && perMetre(r).first.let { r.transform[1] / it } < perMetre(grid).first.let { grid.transform[1] / it } * 0.75
            val out = file("vrt")
            gdal(
                "raster", "reproject", "--dst-crs", grid.wkt, "--bbox", grid.box.joinToString(",", transform = ::plainArg), "--size", "${grid.width},${grid.height}",
                "--resampling", resampling(r, null, coarser), "--dst-nodata=$NONE", "--output-format", "VRT", typed(r, "Float64"), out.path,
            )
            all[i] = facts(out)
        }
        val raw = file("raw")
        val row = ByteArray(4 * grid.width)
        val numbers = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val values = DoubleArray(3) { Double.NaN }
        val empty = NONE_WHOLE.toFloat()
        var whole = true
        var some = false
        BufferedOutputStream(raw.outputStream(), 1 shl 20).use { out ->
            for (top in 0 until grid.height step STRIP) {
                val lines = minOf(STRIP, grid.height - top)
                val strips = all.map { strip(it, top, lines) }
                val open = strips.map { Strip(it, grid.width) }
                try {
                    for (l in 0 until lines) {
                        LongWork.at(top + l, grid.height)
                        for (s in open) s.next()
                        for (c in 0 until grid.width) {
                            for (i in asked.indices) values[asked[i]] = open[i][c].let { v -> if (none(all[i].bands[0], v)) Double.NaN else v }
                            val v = formula.at(values).toFloat()
                            if (v.isNaN() || v.isInfinite()) numbers.put(c, empty) else {
                                some = true
                                if (whole && (v % 1f != 0f || abs(v) > 16_777_216f)) whole = false
                                numbers.put(c, v)
                            }
                        }
                        out.write(row)
                    }
                } finally {
                    for (s in open) s.close()
                    for (s in strips) s.delete()
                }
            }
        }
        if (!some) throw RasterRefused(RasterTools.ALL_EMPTY, "no pixel came to a number")
        val vrt = file("vrt")
        vrt.writeText(
            """<VRTDataset rasterXSize="${grid.width}" rasterYSize="${grid.height}"><SRS dataAxisToSRSAxisMapping="${if (Across180.geographic(grid.wkt)) "2,1" else "1,2"}">${xml(grid.wkt)}</SRS><GeoTransform>${grid.transform.joinToString(", ")}</GeoTransform>""" +
                """<VRTRasterBand dataType="Float32" band="1" subClass="VRTRawRasterBand"><NoDataValue>$NONE_WHOLE</NoDataValue><SourceFilename relativeToVRT="1">${raw.name}</SourceFilename><ImageOffset>0</ImageOffset>""" +
                """<PixelOffset>4</PixelOffset><LineOffset>${4L * grid.width}</LineOffset><ByteOrder>LSB</ByteOrder></VRTRasterBand></VRTDataset>""",
        )
        // Whole numbers are kept as such: kinds can be sieved and made areas of.
        val typed = if (!whole) vrt else file("vrt").also { gdal("raster", "set-type", "--output-data-type", "Int32", "--output-format", "VRT", vrt.path, it.path) }
        calculated = typed
        if (then == "tif") {
            run(arrayOf("raster", "convert", *TIFF, typed.path, made.path))
            raw.delete()
        }
    }

    private fun none(band: RasterFacts.Band, v: Double): Boolean = v.isNaN() || band.noData != null && (v == band.noData || band.type == "Float32" && v.toFloat() == band.noData.toFloat())

    // Lines [top] and on, [lines] of them, of [r], as numbers of eight bytes.
    private fun strip(r: RasterFacts, top: Int, lines: Int): File {
        val vrt = file("vrt")
        vrt.writeText(
            """<VRTDataset rasterXSize="${r.width}" rasterYSize="$lines"><VRTRasterBand dataType="Float64" band="1"><SimpleSource><SourceFilename relativeToVRT="0">${xml(r.path)}</SourceFilename><SourceBand>1</SourceBand>""" +
                """<SrcRect xOff="0" yOff="$top" xSize="${r.width}" ySize="$lines"/><DstRect xOff="0" yOff="0" xSize="${r.width}" ySize="$lines"/></SimpleSource></VRTRasterBand></VRTDataset>""",
        )
        val out = file("img")
        gdal("raster", "convert", "--output-format", "ENVI", vrt.path, out.path)
        vrt.delete()
        File(out.path.removeSuffix("img") + "hdr").delete()
        File(out.path + ".aux.xml").delete()
        if (out.length() != 8L * r.width * lines) throw IOException("${out.length()} bytes for ${r.width} by $lines pixels")
        return out
    }

    private class Strip(file: File, private val width: Int) : AutoCloseable {
        private val from: InputStream = BufferedInputStream(file.inputStream(), 1 shl 18)
        private val row = ByteArray(8 * width)
        private val numbers = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN).asDoubleBuffer()

        fun next() {
            var read = 0
            while (read < row.size) {
                val n = from.read(row, read, row.size - read)
                if (n < 0) throw IOException("the strip ends early")
                read += n
            }
        }

        operator fun get(column: Int): Double = numbers.get(column)

        override fun close() = from.close()
    }

    companion object {
        private val TIFF = arrayOf("--output-format", "GTiff", "--co", "COMPRESS=DEFLATE", "--co", "ZLEVEL=3", "--co", "NUM_THREADS=ALL_CPUS", "--co", "TILED=YES", "--co", "BIGTIFF=IF_SAFER")
        private val METRES = setOf("metre", "meter", "m", "metres", "meters")

        // No height and no amount: the lowest number of four bytes with decimals, and of four without.
        const val NONE = "-3.4028234663852886e+38"
        const val NONE_WHOLE = "-2147483648"

        // What is to stay free on the phone.
        const val SPARE = 100_000_000L

        // More pixels across than any map: a pixel size typed wrong.
        private const val MOST_ACROSS = 1_000_000L

        // Of a raster whose every pixel may have a number of its own.
        private const val MOST_ODD = 20_000L

        // Lines read at once: as many as a tile of a tiled GeoTIFF is high, so each is unpacked once.
        private const val STRIP = 512
    }
}
