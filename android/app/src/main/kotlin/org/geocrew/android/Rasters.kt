package org.geocrew.android

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.storage.MAX_BREAKS
import org.geocrew.storage.NativeData
import org.geocrew.storage.Pyramids
import org.geocrew.storage.RasterActions
import org.geocrew.storage.fileVersion
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet

/**
 * A raster of the open project as project.current lists it: its id and name,
 * its file, whether that file has gone, how it shows, and what the probe made
 * of it ([info]: bands, palette, CRS, pixel size, WGS84 extent). [render] says
 * how a single band is drawn: as it is, its hillshade, or coloured by height.
 */
data class RasterInfo(
    val id: String,
    val name: String,
    val file: File,
    val missing: Boolean,
    val visible: Boolean,
    val opacity: Float,
    val info: JsonObject,
    val render: String = RENDER_DEFAULT,
    /** Where its hillshade is lit from: [LIGHT_ALL] or a direction, n to nw. */
    val light: String = LIGHT_ALL,
    /** The colours it runs through when coloured by height: one of [RELIEF_RAMPS]' keys. */
    val ramp: String = RAMP_TERRAIN,
    /** The heights it is broken into bands at when coloured by height, lowest first; none for a smooth run of colours. */
    val breaks: List<Double> = emptyList(),
    /** Whether its relief is shaded too, by its hillshade lit as [light] says. */
    val shade: Boolean = false,
    /** How big the smaller copies it lacks may get, in bytes, when it is slow to draw zoomed out without them; null when it is not. */
    val pyramid: Long? = null,
) {
    /**
     * Where it is: west, south, east, north in WGS84 degrees; null when the probe did not say. A grid of the whole world with
     * a pixel's middle on the pole runs half a pixel past it: it is taken to end there, as MapLibre takes no such latitude.
     */
    val extent: List<Double>? get() = (info["extent"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 && it.all(Double::isFinite) }
        ?.let { (west, south, east, north) -> listOf(west, south.coerceIn(-90.0, 90.0), east, north.coerceIn(-90.0, 90.0)) }

    /**
     * The lowest and highest value of its one band, as stored, read from its
     * pixels when its file was read again; null before that, or when they are
     * the same.
     */
    val range: Pair<Double, Double>?
        get() = (info[RasterActions.RANGE] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }
            ?.takeIf { it.size == 2 && it.all(Double::isFinite) && it[0] < it[1] }?.let { it[0] to it[1] }

    /** Whether it has a single band of values (a DEM, say), which can be shaded or coloured by height. */
    val single: Boolean
        get() = (info["bands"] as? JsonArray)?.size == 1 && (info["palette"] as? JsonPrimitive)?.booleanOrNull != true
}

/** How a single-band raster can be drawn: as it is (grey), its hillshade, or coloured by height. */
const val RENDER_DEFAULT = "default"
const val RENDER_HILLSHADE = "hillshade"
const val RENDER_RELIEF = "relief"

/** A hillshade lit from all directions; the others are lit from one, as GDAL's azimuth has it (0 north, 90 east). */
const val LIGHT_ALL = "all"
val LIGHT_AZIMUTHS = linkedMapOf("n" to 0, "ne" to 45, "e" to 90, "se" to 135, "s" to 180, "sw" to 225, "w" to 270, "nw" to 315)

/**
 * The colours a raster coloured by height runs through, lowest to highest, as
 * GDAL's colour map takes them (a percent of the way from its lowest to its
 * highest value, then red, green, blue): terrain (green lowlands, yellow,
 * brown, white tops), blue to red, earth (pale sand to dark brown).
 */
const val RAMP_TERRAIN = "terrain"
val RELIEF_RAMPS: Map<String, List<String>> = linkedMapOf(
    RAMP_TERRAIN to listOf("0% 0 97 71", "20% 16 122 47", "40% 232 215 125", "60% 161 67 0", "80% 130 30 30", "100% 255 255 255"),
    "blue_red" to listOf("0% 49 54 149", "25% 116 173 209", "50% 255 255 191", "75% 244 109 67", "100% 165 0 38"),
    "earth" to listOf("0% 246 232 195", "35% 223 194 125", "70% 140 81 10", "100% 84 48 5"),
)

/**
 * GDAL's colour map for [ramp], no data clear; a ramp it does not know is
 * terrain. With [range], the lowest and highest value of the raster as we
 * read them, each stop is that far between them; without, a share of what
 * GDAL takes for them, which its side file may keep from another file.
 */
fun reliefRamp(ramp: String, range: Pair<Double, Double>? = null): String =
    (RELIEF_RAMPS[ramp] ?: RELIEF_RAMPS.getValue(RAMP_TERRAIN)).map { stop ->
        if (range == null || !(range.first < range.second)) return@map stop
        val share = stop.substringBefore(' ').removeSuffix("%").toDouble() / 100
        val value = if (share >= 1.0) range.second else range.first + share * (range.second - range.first)
        rampValue(value) + " " + stop.substringAfter(' ')
    }.plus("nv 0 0 0 0").joinToString("\n", postfix = "\n")

// A value in a colour map: twelve significant digits, written out, so a tiny step between two stops is not lost.
internal fun rampValue(value: Double): String =
    java.math.BigDecimal(value).round(java.math.MathContext(12)).stripTrailingZeros().toPlainString().let { if (it == "-0") "0" else it }

/** What tells one [range] from another in a file's name: nothing for none. */
fun rangeKey(range: Pair<Double, Double>?): String =
    if (range == null) "" else "_r" + "${range.first},${range.second}".hashCode().toUInt().toString(16)

/**
 * GDAL's colour map for [ramp] broken into bands at [breaks] (rising): one
 * colour for each band, taken evenly along the ramp, the lowest band below the
 * first break and the highest above the last; no data clear. Each band is a
 * pair of entries of one colour, so nothing is blended but the last
 * hundredth of a metre (or less) under each break. No breaks is the smooth [reliefRamp], over [range].
 */
fun bandedRamp(ramp: String, breaks: List<Double>, range: Pair<Double, Double>? = null): String {
    if (breaks.isEmpty()) return reliefRamp(ramp, range)
    val stops = (RELIEF_RAMPS[ramp] ?: RELIEF_RAMPS.getValue(RAMP_TERRAIN)).map { stop ->
        val parts = stop.split(' ')
        parts[0].removeSuffix("%").toDouble() / 100 to parts.drop(1).map { it.toDouble() }
    }
    fun colourAt(at: Double): String {
        val above = stops.indexOfFirst { it.first >= at }.coerceAtLeast(1)
        val (a, from) = stops[above - 1]
        val (b, to) = stops[above]
        val t = if (b > a) ((at - a) / (b - a)).coerceIn(0.0, 1.0) else 0.0
        return from.zip(to) { x, y -> Math.round(x + (y - x) * t) }.joinToString(" ")
    }
    // Below and above any height on Earth.
    val edges = listOf(-100_000.0) + breaks + 100_000.0
    val bands = edges.size - 1
    fun height(h: Double) = String.format(Locale.ROOT, "%.4f", h)
    return (0 until bands).flatMap { i ->
        val colour = colourAt(if (bands == 1) 0.0 else i.toDouble() / (bands - 1))
        val (low, high) = edges[i] to edges[i + 1]
        listOf("${height(low)} $colour", "${height(high - minOf((high - low) / 2, 0.01))} $colour")
    }.plus("nv 0 0 0 0").joinToString("\n", postfix = "\n")
}

/** A break as it is typed: 1200, not 1200.0. */
fun breakText(height: Double): String =
    if (height == Math.floor(height) && Math.abs(height) < 1e15) height.toLong().toString() else height.toString()

/**
 * The breaks typed in [text]: heights parted by commas, spaces or 、, put in
 * order with any typed twice once; none for an empty [text]. Null when one is
 * not a number or there are more than [MAX_BREAKS].
 */
fun parseBreaks(text: String): List<Double>? {
    val heights = text.split(',', '，', '、', ';', '；', ' ', '\t', '\n').filter { it.isNotBlank() }.map { it.trim().toDoubleOrNull() ?: return null }
    if (heights.any { !it.isFinite() }) return null
    return heights.distinct().sorted().takeIf { it.size <= MAX_BREAKS }
}

/** What tells one set of [breaks] from another in a file's name: nothing for none. */
fun breaksKey(breaks: List<Double>): String =
    if (breaks.isEmpty()) "" else "_b" + breaks.joinToString(",").hashCode().toUInt().toString(16)

/** What tells a shaded relief from one that is not, and one light from another, in a file's name: nothing unshaded. */
fun shadeKey(raster: RasterInfo): String =
    if (!raster.shade) "" else if (raster.light == LIGHT_ALL) "_shaded" else "_shaded_${raster.light}"

/**
 * GDAL's arguments that make the pipeline [made] that shades the coloured
 * relief [relief] by the hillshade [shade]: the colours keep their hue, and
 * take how light they are from the shade.
 */
fun shadedReliefArgs(relief: String, shade: String, made: String): Array<String> =
    arrayOf("raster", "blend", "--of", "GDALG", "--operator", "hsv-value", "--overlay", shade, relief, made)

/** GDAL's arguments that shade [source] into the pipeline [made], lit as [light] says. */
fun hillshadeArgs(light: String, source: String, made: String): Array<String> {
    val azimuth = LIGHT_AZIMUTHS[light]
    // Lit from several directions, so no slope is lost in a shadow; or from one, which brings out what runs across it.
    // GDAL scales degrees to metres itself.
    val how = if (azimuth == null) arrayOf("--variant", "multidirectional") else arrayOf("--azimuth", azimuth.toString())
    return arrayOf("raster", "hillshade", "--of", "GDALG", *how, source, made)
}

/**
 * Whether [raster]'s file is no longer the one the project probed (another file
 * was put in its place), so it is to be read again before it is drawn. A raster
 * added before versions were kept has none and is read again once.
 */
fun probedAnother(raster: RasterInfo): Boolean =
    !raster.missing && (raster.info[RasterActions.FILE_VERSION] as? JsonPrimitive)?.contentOrNull != fileVersion(raster.file)

fun listedRasters(about: JsonObject): List<RasterInfo> = about["rasters"]?.jsonArray.orEmpty().mapNotNull { r ->
    val o = r as? JsonObject ?: return@mapNotNull null
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    RasterInfo(
        id = text("id") ?: return@mapNotNull null,
        name = text("name").orEmpty(),
        file = File(text("path").orEmpty()),
        missing = (o["missing"] as? JsonPrimitive)?.booleanOrNull == true,
        visible = text("visible") != "false",
        opacity = text("opacity")?.toFloatOrNull() ?: 1f,
        info = o["info"] as? JsonObject ?: JsonObject(emptyMap()),
        render = text("render") ?: RENDER_DEFAULT,
        light = text("light")?.takeIf { it in LIGHT_AZIMUTHS } ?: LIGHT_ALL,
        ramp = text("ramp")?.takeIf { it in RELIEF_RAMPS } ?: RAMP_TERRAIN,
        breaks = (o["breaks"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }.orEmpty(),
        shade = (o["shade"] as? JsonPrimitive)?.booleanOrNull == true,
        pyramid = text("wants_pyramid")?.toLongOrNull(),
    )
}

/**
 * The project's rasters as Web Mercator tiles, made by GDAL from the file
 * itself as MapLibre asks for them (ADR 0006): an OkHttp interceptor answers
 * MapLibre's requests for geocrew.tiles and lets every other request through.
 * A raster's tiles name the version of its file, so MapLibre's cache does not
 * show an old one.
 */
object RasterTiles : Interceptor {
    internal const val HOST = "geocrew.tiles"

    /** The client MapLibre makes all its requests with: one for the app, answering raster tiles itself. */
    val client: OkHttpClient by lazy { OkHttpClient.Builder().connectTimeout(CONNECT_S, TimeUnit.SECONDS).addInterceptor(this).build() }

    // How long a server on the internet may take to let the app in: each of its addresses is tried for so long.
    private const val CONNECT_S = 5L

    // The servers that do not answer, so requests to them do not hold up the phone's own tiles; and the last request
    // to one, to try it with again.
    private const val REST_MS = 15_000L
    private val reach = Reach(REST_MS, SystemClock::elapsedRealtime)

    @Volatile private var unanswered: Request? = null

    @Volatile private var back: (() -> Unit)? = null
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val trying = Runnable {
        val request = unanswered
        if (request != null && back != null) {
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit // tried again later (see fromAfar)

                override fun onResponse(call: Call, response: Response) = response.close()
            })
        }
    }

    /**
     * While a map is in front, what it does when a server that did not answer
     * does again: it asks for the tiles it lacks, as MapLibre asks once for
     * each and no more. The server is tried every so often meanwhile. Null
     * when no map is in front. Called on the main thread, as [then] is.
     */
    fun whenBack(then: (() -> Unit)?) {
        back = then
        main.removeCallbacks(trying)
        if (then != null && unanswered != null) main.post(trying)
    }

    // What each raster draws, by raster id: the file, or the pipeline that makes it 8-bit grey, RGB or RGBA.
    private val drawn = ConcurrentHashMap<String, File>()

    /** The tile address of raster [id] at [version], as MapLibre's sources take it. */
    fun url(id: String, version: String) = "https://$HOST/raster/$id/$version/{z}/{x}/{y}.png"

    /** Raster [id]'s tiles come from [file] from now on. */
    fun draw(id: String, file: File) {
        drawn[id] = file
    }

    // A failure is an answer, never an exception: one thrown here would stop OkHttp's thread (M1 spike).
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.url.host != HOST) return fromAfar(chain)
        fun answer(code: Int, png: ByteArray? = null) = Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code == 200) "OK" else "No tile")
            .header("Cache-Control", "no-store")
            .body((png ?: ByteArray(0)).toResponseBody("image/png".toMediaType()))
            .build()
        return try {
            // raster/<id>/<version>/<z>/<x>/<y>.png, or map/ for one made from an online service's
            val parts = request.url.pathSegments
            if (parts.firstOrNull() == MadeTiles.PATH || parts.firstOrNull() == MadeTiles.MOVED) return MadeTiles.answer(request, parts)
            if (parts.firstOrNull() == BaseFiles.PATH) return BaseFiles.tile(parts).let { if (it == null) answer(204) else answer(200, it) }
            val file = drawn[parts.getOrNull(1)] ?: return answer(404)
            val z = parts.getOrNull(3)?.toIntOrNull() ?: return answer(404)
            val x = parts.getOrNull(4)?.toIntOrNull() ?: return answer(404)
            val y = parts.getOrNull(5)?.removeSuffix(".png")?.toIntOrNull() ?: return answer(404)
            if (NativeData.dir == null) return answer(503) // GDAL is not set up yet
            val png = GeoCrewNative.renderTile(file.path, z, x, y)
            if (png.isEmpty()) answer(204) else answer(200, png)
        } catch (e: Throwable) {
            answer(500)
        }
    }

    // A request over the internet, for the basemap.
    private fun fromAfar(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        if (!reach.ask(host)) throw ConnectException("$host did not answer just now")
        try {
            val response = chain.proceed(request)
            if (reach.answered(host)) {
                unanswered = null
                main.post { back?.invoke() }
            }
            return response
        } catch (e: IOException) {
            // A request no longer wanted says nothing of the server.
            if (!chain.call().isCanceled()) {
                reach.silent(host)
                unanswered = request
            }
            if (unanswered != null) {
                main.removeCallbacks(trying)
                main.postDelayed(trying, REST_MS + 500)
            }
            throw e
        }
    }

    /**
     * What the map draws for [raster]: the file itself when GDAL's tiles of
     * it come out right (8-bit grey, RGB or RGBA), else a file made once in
     * the app's own folder that turns it so: a palette into RGB, other types
     * (16-bit, floats) stretched to 8 bits; a single band shaded (a GDAL
     * pipeline that shades each tile as it is drawn) or coloured by height
     * when its [RasterInfo.render] says so. Blocks: call it off the main thread.
     */
    fun fileFor(context: Context, raster: RasterInfo): File {
        val bands = (raster.info["bands"] as? JsonArray).orEmpty().map { it.jsonObject }
        val palette = (raster.info["palette"] as? JsonPrimitive)?.booleanOrNull == true
        val types = bands.mapNotNull { (it["type"] as? JsonPrimitive)?.contentOrNull }
        val how = when {
            // Each light its own pipeline: the native library keeps what it opened by path.
            raster.single && raster.render == RENDER_HILLSHADE -> if (raster.light == LIGHT_ALL) "hillshade" else "hillshade_${raster.light}"
            // Each ramp its own too, the terrain one keeping the name it had.
            // And each set of breaks.
            raster.single && raster.render == RENDER_RELIEF ->
                (if (raster.ramp == RAMP_TERRAIN) "relief" else "relief_${raster.ramp}") + breaksKey(raster.breaks) + rangeKey(raster.range) + shadeKey(raster)
            palette -> "color-map"
            types.any { it != "Byte" } -> "scale"
            else -> return source(raster.file)
        }
        val from = source(raster.file).path
        val dir = File(context.noBackupFilesDir, "raster-display").apply { mkdirs() }
        val current = version(raster.file)
        // Each a GDAL pipeline (GDALG) that GDAL runs as the tiles are drawn: a VRT made in a running app was
        // sometimes not drawn until the app started again, a pipeline always is.
        val made = File(dir, "${raster.id}-$how-$current.gdalg.json")
        if (!made.exists()) {
            // What was made for an earlier version of the file goes. What was made for another way of drawing this
            // version stays: the native library keeps what it opened by path, so a path is never made twice.
            dir.listFiles { f -> f.name.startsWith("${raster.id}-") && !(f.name.contains("-$current.") && f.name.endsWith(".gdalg.json")) }
                ?.forEach { it.delete() }
            // A shaded relief blends the relief and the hillshade, each its own pipeline, made first.
            val blended = if (raster.shade && how.startsWith("relief")) {
                val relief = fileFor(context, raster.copy(shade = false))
                val shade = fileFor(context, raster.copy(render = RENDER_HILLSHADE))
                // One of them not made (GDAL could not), the relief as it is.
                if (!relief.name.contains("-relief") || !shade.name.contains("-hillshade")) return relief
                shadedReliefArgs(relief.path, shade.path, made.path)
            } else {
                null
            }
            val args = blended ?: when (how) {
                "color-map" -> arrayOf("raster", "color-map", "--of", "GDALG", from, made.path)
                "hillshade" -> hillshadeArgs(LIGHT_ALL, from, made.path)
                else -> if (how.startsWith("hillshade_")) {
                    hillshadeArgs(raster.light, from, made.path)
                } else if (how.startsWith("relief")) {
                    val ramp = File(dir, "$how.txt").apply { writeText(bandedRamp(raster.ramp, raster.breaks, raster.range)) }
                    arrayOf("raster", "color-map", "--color-map", ramp.path, "--add-alpha", "--of", "GDALG", from, made.path)
                } else {
                    arrayOf("raster", "scale", "--of", "GDALG", "--ot", "Byte", from, made.path)
                }
            }
            // GDAL may raise a warning (a colour for no data in a raster without it) and still write the file: the file is what counts.
            val failure = runCatching { GeoCrewNative.run(args) }.exceptionOrNull()
            if (!made.exists()) {
                // Shading or colouring that GDAL could not do falls back to the plain way of drawing it.
                if (raster.shade && raster.render == RENDER_RELIEF) return fileFor(context, raster.copy(shade = false))
                if (raster.render != RENDER_DEFAULT) return fileFor(context, raster.copy(render = RENDER_DEFAULT))
                throw failure ?: IllegalStateException("GDAL made no ${made.name}")
            }
        }
        return made
    }

    /** The version of [file] the map shows: its size and when it last changed, and whether it has a pyramid beside it ([Pyramids]). */
    fun version(file: File): String = fileVersion(file) + if (Pyramids.fileOf(file).exists()) "-p" else ""

    /**
     * Raster [file] as the native library is to open it. The library keeps what
     * it opened by path, so one that got a pyramid since is given by its
     * path written another way, for it to be opened anew with the pyramid.
     */
    fun source(file: File): File = if (Pyramids.fileOf(file).exists()) File(file.parentFile, "./" + file.name) else file
}

// The zoom levels where a raster of this pixel size shows: from where it is a few pixels across to where
// a tile's pixel is as fine as its own (MapLibre stretches those beyond); 0 to 22 without a pixel size.
internal fun zoomsOf(raster: RasterInfo): Pair<Float, Float> {
    val pixel = (raster.info["pixel"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.minOrNull()
    val extent = raster.extent
    if (pixel == null || pixel <= 0 || extent == null) return 0f to 22f
    val latitude = (extent[1] + extent[3]) / 2
    val geographic = (raster.info["crs"] as? JsonObject)?.get("geographic")?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
    val metres = if (geographic) pixel * 111_320 * cos(latitude * PI / 180) else pixel
    // At zoom z a Web Mercator pixel is 156543 m × cos(latitude) / 2^z.
    val native = ln(156_543.034 * cos(latitude * PI / 180) / metres) / ln(2.0)
    val max = ceil(native).coerceIn(0.0, 22.0)
    val min = (floor(native) - 8).coerceIn(0.0, max)
    return min.toFloat() to max.toFloat()
}

/**
 * Puts [rasters] on the map under the layer [below] (the project's lines and
 * areas), the first on top, each from the file [files] gives for it, shown or
 * hidden and as opaque as the project says; sources of rasters no longer
 * listed go. A raster shown already only has its display changed.
 */
fun showRasters(style: Style, rasters: List<RasterInfo>, files: Map<String, File>, below: String) {
    val wanted = rasters.filter { files.containsKey(it.id) }.map { it to "$RASTER_PREFIX${it.id}-${RasterTiles.version(files.getValue(it.id))}" + if (MapShift.on) "-" + MadeTiles.MOVED else "" }
    val keep = wanted.map { it.second }.toSet()
    for (layer in style.layers.filter { it.id.startsWith(RASTER_PREFIX) && it.id !in keep }) {
        style.removeLayer(layer)
    }
    for (source in style.sources.filter { it.id.startsWith(RASTER_PREFIX) && it.id !in keep }) {
        style.removeSource(source)
    }
    // Rasters moved into another order: their layers go and come back in the new one; their sources (and tiles) stay.
    if (outOfOrder(style.layers.map { it.id }.filter { it.startsWith(RASTER_PREFIX) }, wanted.map { it.second })) {
        for (layer in style.layers.filter { it.id.startsWith(RASTER_PREFIX) }) style.removeLayer(layer)
    }
    // From the bottom up, each new one just under [below], so the first ends on top.
    for ((raster, id) in wanted.reversed()) {
        val properties = arrayOf(
            PropertyFactory.rasterOpacity(raster.opacity),
            PropertyFactory.visibility(if (raster.visible) Property.VISIBLE else Property.NONE),
        )
        val shown = style.getLayer(id)
        if (shown != null) {
            shown.setProperties(*properties)
            continue
        }
        if (style.getSource(id) == null) {
            val file = files.getValue(raster.id)
            RasterTiles.draw(raster.id, file)
            val (min, max) = zoomsOf(raster)
            val from = RasterTiles.url(raster.id, RasterTiles.version(file))
            val tiles = TileSet("2.2.0", if (MapShift.on) MadeTiles.over(listOf(from), 256, fromSouth = false) else from).apply {
                raster.extent.let { if (MapShift.on) MadeTiles.wider(it) else it }?.let { (west, south, east, north) -> setBounds(west.toFloat(), south.toFloat(), east.toFloat(), north.toFloat()) }
                setMinZoom(min)
                setMaxZoom(max)
            }
            style.addSource(RasterSource(id, tiles, 256))
        }
        style.addLayerBelow(RasterLayer(id, id).withProperties(*properties), below)
    }
}

/**
 * Whether the map's raster layers [shown], bottom up as the style lists them,
 * are in another order than [wanted] (top first) asks; ones not in both are
 * left out of the reckoning.
 */
fun outOfOrder(shown: List<String>, wanted: List<String>): Boolean {
    val bottomUp = wanted.reversed().filter { it in shown }
    return shown.filter { it in bottomUp } != bottomUp
}

// Map sources and layers of rasters: the prefix, then the raster's id and its file's version.
private const val RASTER_PREFIX = "geocrew-raster-"
