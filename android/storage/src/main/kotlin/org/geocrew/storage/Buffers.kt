package org.geocrew.storage

import java.io.File
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.nativelib.GeoCrewNative
import org.geocrew.nativelib.VectorDataset

/** The widest buffer, in metres: beyond it a local projection bends too far to measure by. */
const val MAX_BUFFER_METRES = 100_000.0

/** A failure: the layer has no feature with a position to buffer. */
class NothingToBuffer(message: String) : Exception(message)

/**
 * The box around every position in [geometries] (GeoJSON): west, south, east,
 * north in their own coordinates; null with no position at all.
 */
fun boxOf(geometries: List<JsonObject?>): List<Double>? {
    var west = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    var south = Double.POSITIVE_INFINITY
    var north = Double.NEGATIVE_INFINITY
    fun walk(e: JsonElement?) {
        val array = e as? JsonArray ?: return
        val x = (array.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
        val y = (array.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
        if (x != null && y != null) {
            if (!x.isFinite() || !y.isFinite()) return
            west = minOf(west, x)
            east = maxOf(east, x)
            south = minOf(south, y)
            north = maxOf(north, y)
        } else {
            array.forEach(::walk)
        }
    }
    fun geometry(g: JsonObject?) {
        walk(g?.get("coordinates"))
        (g?.get("geometries") as? JsonArray)?.forEach { geometry(it as? JsonObject) }
    }
    geometries.forEach(::geometry)
    return if (west.isFinite()) listOf(west, south, east, north) else null
}

/**
 * The middle of [geometries] (GeoJSON, longitude and latitude): the middle of
 * the box around every position in them; null with no position at all.
 */
fun middleOf(geometries: List<JsonObject?>): Pair<Double, Double>? =
    boxOf(geometries)?.let { (w, s, e, n) -> (w + e) / 2 to (s + n) / 2 }

/**
 * A projection in metres centred on [longitude], [latitude], where distances
 * from the middle are true and others nearly so across a field area: the
 * azimuthal equidistant on the WGS84 ellipsoid.
 */
fun localMetres(longitude: Double, latitude: Double): String =
    String.format(Locale.ROOT, "+proj=aeqd +lat_0=%.8f +lon_0=%.8f +x_0=0 +y_0=0 +ellps=WGS84 +units=m +no_defs", latitude, longitude)

/**
 * GDAL's pipeline that reads [layer] of [source], takes it into [metric],
 * runs [step] there (a pipeline step and its arguments, in metres), and
 * writes it back in [srs] into layer [out] of [made].
 */
fun inMetresArgs(source: File, layer: String, metric: String, step: Array<String>, srs: String, made: File, out: String): Array<String> =
    arrayOf(
        "vector", "pipeline",
        "read", "--oo", "LIST_ALL_TABLES=NO", "--input-layer", layer, source.path,
        "!", "reproject", "--dst-crs", metric,
        "!",
    ) + step + arrayOf(
        "!", "reproject", "--dst-crs", srs,
        "!", "write", "--output-format", "GPKG", "--output-layer", out, made.path,
    )

/** A distance in metres as GDAL takes it: to the millimetre. */
fun metresArg(metres: Double): String = String.format(Locale.ROOT, "%.3f", metres)

/** GDAL's pipeline that buffers [layer] of [source] by [metres] in [metric], back in [srs], into layer [out] of [made]. */
fun bufferArgs(source: File, layer: String, metric: String, metres: Double, srs: String, made: File, out: String): Array<String> =
    inMetresArgs(source, layer, metric, bufferStep(metres), srs, made, out)

/** The steps that buffer by [metres]: the step keeps the layer's own geometry type (points, say), and what it makes is areas. */
fun bufferStep(metres: Double): Array<String> =
    arrayOf("buffer", "--distance", metresArg(metres), "!", "set-geom-type", "--layer-only", "--geometry-type", "POLYGON")

/**
 * Adds to [project] a new layer [name] of areas: the saved features of
 * [layer], each grown by [metres] all round (a point a circle, a line a band),
 * with its values. Measured in metres whatever the layer's CRS, in a
 * projection centred on the layer. Like an imported layer it is saved at once
 * and not undone.
 */
fun bufferLayer(project: Project, layer: String, metres: Double, name: String): Project.Layer {
    require(metres > 0 && metres <= MAX_BUFFER_METRES) { "the distance is more than 0 and at most ${MAX_BUFFER_METRES.toInt()} metres" }
    return inMetres(project, layer, name, bufferStep(metres))
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * [step] of GDAL's vector pipeline run on them in metres, in a projection
 * centred on the layer, with their values. Like an imported layer it is saved
 * at once and not undone.
 */
internal fun inMetres(project: Project, layer: String, name: String, step: Array<String>): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val geometries = project.target(layer).store.features().map { it.geometry }
    val (longitude, latitude) = middleOf(Crs.transform(geometries, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no feature with a position")
    val made = File.createTempFile("geocrew-${step.first()}", ".gpkg").also { it.delete() }
    try {
        GeoCrewNative.run(inMetresArgs(project.file, layer, localMetres(longitude, latitude), step, srs, made, "made"))
        return VectorDataset.open(made.path, update = false, wal = false).use { project.importLayer(it, "made", project.freeLayerName(name)) }
    } finally {
        made.delete()
    }
}

/** The largest simplifying tolerance, in metres. */
const val MAX_SIMPLIFY_METRES = 10_000.0

/** A failure: the layer holds points, which simplifying leaves as they are. */
class OnlyPoints(message: String) : Exception(message)

/**
 * Adds to [project] a new layer [name]: the saved lines and areas of [layer]
 * with fewer vertices, none moved by more than [metres] (GDAL's simplify,
 * Douglas–Peucker that keeps each feature's own shape valid), with their
 * values. For a GPS track, say, that wanders where it stood still. Refused
 * for a layer of points. With [together], a layer of areas meant to fit
 * together (a geological map) is simplified as a whole, each shared edge
 * once, so that no gap or overlap opens between them (GDAL's
 * simplify-coverage, Visvalingam–Whyatt); refused for any other layer.
 */
fun simplifyLayer(project: Project, layer: String, metres: Double, name: String, together: Boolean = false): Project.Layer {
    require(metres > 0 && metres <= MAX_SIMPLIFY_METRES) { "the tolerance is more than 0 and at most ${MAX_SIMPLIFY_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val geometry = own.geometry?.uppercase().orEmpty()
    if ("POINT" in geometry) throw OnlyPoints("$layer holds points")
    if (together && "POLYGON" !in geometry) throw NotAreas("$layer holds no areas")
    return inMetres(project, layer, name, simplifyStep(metres, together))
}

/** The step that simplifies by [metres]: each feature on its own, or, [together], a layer of areas as a whole. */
fun simplifyStep(metres: Double, together: Boolean): Array<String> =
    if (together) arrayOf("simplify-coverage", "--tolerance", metresArg(metres)) else arrayOf("simplify", "--tolerance", metresArg(metres))

/**
 * Adds to [project] a new layer [name]: the saved lines and areas of [layer]
 * with vertices added so that no segment is longer than [metres] (GDAL's
 * segmentize), with their values; the shapes stay as they are. For a straight
 * line that has to follow the curve of another CRS, say. Refused for a layer
 * of points.
 */
fun densifyLayer(project: Project, layer: String, metres: Double, name: String): Project.Layer {
    require(metres > 0 && metres <= MAX_SIMPLIFY_METRES) { "the length is more than 0 and at most ${MAX_SIMPLIFY_METRES.toInt()} metres" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val geometry = own.geometry?.uppercase().orEmpty()
    if ("POINT" in geometry) throw OnlyPoints("$layer holds points")
    return inMetres(project, layer, name, arrayOf("segmentize", "--max-length", metresArg(metres)))
}
