package org.geocrew.storage

import android.location.Location
import java.io.File
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.sin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import org.geocrew.nativelib.VectorDataset

/**
 * What can be measured of one geometry given in longitude and latitude
 * (CGCS2000 or WGS84): the position of a point, the length of lines, the area
 * of areas (holes taken away) and the length of their edges (holes' edges too).
 * What does not apply is null.
 */
data class Measured(
    val longitude: Double? = null,
    val latitude: Double? = null,
    val length: Double? = null,
    val area: Double? = null,
    val perimeter: Double? = null,
)

/**
 * Measures [geometry] (GeoJSON in longitude and latitude): a point, or a
 * multi-point of one point, gives its position; lines their length along the
 * ellipsoid; areas their area on a sphere of the Earth's mean radius (within a
 * few parts in a thousand, like the measuring tool) and their perimeter. A
 * multi-point of more points, a collection, or no geometry gives nothing.
 */
fun measureGeometry(geometry: JsonObject?): Measured {
    val type = (geometry?.get("type") as? JsonPrimitive)?.contentOrNull ?: return Measured()
    val coordinates = geometry["coordinates"] as? JsonArray ?: return Measured()
    fun position(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return doubleArrayOf(x, y)
    }
    fun line(e: JsonElement?): List<DoubleArray> = (e as? JsonArray).orEmpty().mapNotNull { position(it) }
    fun polygons(): List<List<List<DoubleArray>>> = when (type) {
        "Polygon" -> listOf(coordinates.map { line(it) })
        else -> coordinates.map { p -> (p as? JsonArray).orEmpty().map { line(it) } }
    }
    return when (type) {
        "Point" -> position(coordinates)?.let { Measured(longitude = it[0], latitude = it[1]) } ?: Measured()
        "MultiPoint" -> coordinates.singleOrNull()?.let { position(it) }?.let { Measured(longitude = it[0], latitude = it[1]) } ?: Measured()
        "LineString" -> Measured(length = geodesicLength(line(coordinates)))
        "MultiLineString" -> Measured(length = coordinates.sumOf { geodesicLength(line(it)) })
        "Polygon", "MultiPolygon" -> {
            val all = polygons()
            Measured(
                area = all.sumOf { rings -> (sphereArea(rings.firstOrNull().orEmpty()) - rings.drop(1).sumOf { sphereArea(it) }).coerceAtLeast(0.0) },
                perimeter = all.sumOf { rings -> rings.sumOf { geodesicLength(it) } },
            )
        }
        else -> Measured()
    }
}

/** The length of the line through [points] (longitude, latitude), in metres, along the WGS84 ellipsoid. */
fun geodesicLength(points: List<DoubleArray>): Double {
    val leg = FloatArray(1)
    return points.zipWithNext().sumOf { (a, b) ->
        Location.distanceBetween(a[1], a[0], b[1], b[0], leg)
        leg[0].toDouble()
    }
}

/** The area inside the ring through [points] (longitude, latitude, closed or not), in square metres, on a sphere of the Earth's mean radius. */
fun sphereArea(points: List<DoubleArray>): Double {
    if (points.size < 3) return 0.0
    val ring = if (points.first().contentEquals(points.last())) points else points + listOf(points.first())
    val sum = ring.zipWithNext().sumOf { (a, b) ->
        Math.toRadians(b[0] - a[0]) * (2 + sin(Math.toRadians(a[1])) + sin(Math.toRadians(b[1])))
    }
    return abs(sum * EARTH_RADIUS * EARTH_RADIUS / 2)
}

private const val EARTH_RADIUS = 6_371_008.8

/** Which measures go in a layer of geometry type [geometry]: point, line or area ones, or all for a layer of any type. */
enum class MeasureKind { POSITION, LENGTH, AREA }

/** The kinds of measure for a layer of geometry type [geometry]. */
fun measureKinds(geometry: String?): List<MeasureKind> {
    val type = geometry?.uppercase().orEmpty()
    return when {
        "POINT" in type -> listOf(MeasureKind.POSITION)
        "LINE" in type -> listOf(MeasureKind.LENGTH)
        "POLYGON" in type -> listOf(MeasureKind.AREA)
        else -> MeasureKind.entries
    }
}

/**
 * The names, in [language], of the fields that hold the measures of [kinds],
 * in order: 经度, 纬度 (longitude, latitude); 长度_米 (length_m); 面积_平方米,
 * 周长_米 (area_m2, perimeter_m). One taken by [taken], in any case, is numbered.
 */
fun measureFields(kinds: List<MeasureKind>, language: String, taken: Collection<String>): List<String> {
    val zh = language == "zh"
    val wanted = kinds.flatMap {
        when (it) {
            MeasureKind.POSITION -> if (zh) listOf("经度", "纬度") else listOf("longitude", "latitude")
            MeasureKind.LENGTH -> listOf(if (zh) "长度_米" else "length_m")
            MeasureKind.AREA -> if (zh) listOf("面积_平方米", "周长_米") else listOf("area_m2", "perimeter_m")
        }
    }
    val lower = taken.map { it.lowercase() }.toMutableSet()
    return wanted.map { base ->
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base$it" }.first { lower.add(it.lowercase()) }
    }
}

// The values of [kinds] in [measured], in the order of [measureFields]: degrees to 7 places (about a centimetre), metres to 2.
private fun measureValues(kinds: List<MeasureKind>, measured: Measured): List<Double?> {
    fun places(value: Double?, n: Int): Double? {
        if (value == null || value.isNaN()) return null
        val scale = Math.pow(10.0, n.toDouble())
        return round(value * scale) / scale
    }
    return kinds.flatMap {
        when (it) {
            MeasureKind.POSITION -> listOf(places(measured.longitude, 7), places(measured.latitude, 7))
            MeasureKind.LENGTH -> listOf(places(measured.length, 2))
            MeasureKind.AREA -> listOf(places(measured.area, 2), places(measured.perimeter, 2))
        }
    }
}

/**
 * Adds to [project] a new layer [name]: the saved features of [layer] with
 * their values and, in fields named in [language] ([measureFields]), what can
 * be measured of each ([measureGeometry]): longitude and latitude for points, length
 * in metres for lines, area in square metres and perimeter in metres for
 * areas; all of them for a layer of any type. Measured in longitude and
 * latitude whatever the layer's CRS, which the new layer keeps. Like an
 * imported layer it is saved at once and not undone. Throws [NothingToBuffer]
 * for a layer with no feature with a position.
 */
fun measureLayer(project: Project, layer: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    val features = store.features()
    if (features.none { it.geometry != null }) throw NothingToBuffer("$layer has no feature with a position")
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kinds = measureKinds(own.geometry)
    val added = measureFields(kinds, language, fields.map { it.name })
    val inDegrees = Crs.transform(features.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (f in added) add(buildJsonObject { put("name", f); put("type", "real") })
    }.toString()
    val kept = fields.map { it.name }.toSet()
    val rows = features.mapIndexed { i, f ->
        val values = measureValues(kinds, measureGeometry(inDegrees[i]))
        f.geometry to (f.properties.filterKeys { it in kept } + added.zip(values).associate { (k, v) -> k to (v?.let { JsonPrimitive(it) } ?: JsonNull) })
    }
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name)
}

/**
 * Adds to [project] a new layer [name] of geometry type [geometry] in CRS
 * [srs], with the fields [described] (as VectorDataset takes them) and the
 * features [rows] (geometry, values), by way of a file of its own, as an
 * import ([Project.importLayer]): saved at once and not undone.
 */
internal fun importRows(
    project: Project,
    geometry: String,
    srs: String,
    described: String,
    rows: List<Pair<JsonObject?, Map<String, JsonElement>>>,
    name: String,
): Project.Layer {
    val made = File.createTempFile("geocrew-rows", ".gpkg").also { it.delete() }
    try {
        VectorDataset.create(made.path, "GPKG").use { ds ->
            ds.createLayer("made", geometry, srs, described)
            ds.begin()
            for ((g, properties) in rows) {
                ds.add("made", buildJsonObject { put("geometry", g ?: JsonNull); put("properties", JsonObject(properties)) }.toString())
            }
            ds.commit()
        }
        return VectorDataset.open(made.path, update = false, wal = false).use { ds -> project.importLayer(ds, "made", project.freeLayerName(name)) }
    } finally {
        made.delete()
    }
}
