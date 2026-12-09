package org.geocrew.storage

import kotlin.random.Random
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The most random points one go may make. */
const val MAX_RANDOM_POINTS = 10_000

/** The most random points one area may get. */
const val MAX_RANDOM_PER_AREA = 1_000

// How many tries a point may take before the area is given up on, for areas that fill little of their box.
private const val TRIES_PER_POINT = 200

/**
 * Places kept so far, to keep new ones at least [apart] from each, found
 * through a grid of squares [apart] wide so that a place is checked only
 * against those in the squares around it.
 */
class Spacing(private val apart: Double) {
    private val cells = HashMap<Pair<Long, Long>, MutableList<DoubleArray>>()

    private fun cell(v: Double) = kotlin.math.floor(v / apart).toLong()

    /** Whether [p] is at least [apart] from every place [add]ed. */
    fun fits(p: DoubleArray): Boolean {
        val x = cell(p[0])
        val y = cell(p[1])
        for (i in x - 1..x + 1) for (j in y - 1..y + 1) {
            for (q in cells[i to j].orEmpty()) if (kotlin.math.hypot(p[0] - q[0], p[1] - q[1]) < apart) return false
        }
        return true
    }

    fun add(p: DoubleArray) {
        cells.getOrPut(cell(p[0]) to cell(p[1])) { mutableListOf() } += p
    }
}

/**
 * [count] places taken at random, evenly over the area of [geometry]
 * (GeoJSON in one plane): tried in its box, each kept when it falls inside
 * ([inArea]) and, with [spacing], is far enough from those kept before
 * ([Spacing.fits]; each kept one is added to it). Fewer when the area fills
 * so little of its box, or is so full, that [TRIES_PER_POINT] tries a point
 * are not enough; none for no area.
 */
fun randomIn(geometry: JsonObject?, count: Int, random: Random, spacing: Spacing? = null): List<DoubleArray> {
    val all = linesOf(geometry).flatten()
    if (all.isEmpty() || count <= 0) return emptyList()
    val west = all.minOf { it[0] }
    val east = all.maxOf { it[0] }
    val south = all.minOf { it[1] }
    val north = all.maxOf { it[1] }
    if (west >= east || south >= north) return emptyList()
    val found = mutableListOf<DoubleArray>()
    var tries = 0L
    while (found.size < count && tries < count.toLong() * TRIES_PER_POINT) {
        tries++
        val p = doubleArrayOf(west + random.nextDouble() * (east - west), south + random.nextDouble() * (north - south))
        if (inArea(p, geometry) && spacing?.fits(p) != false) {
            found += p
            spacing?.add(p)
        }
    }
    return found
}

/**
 * Adds to [project] a new layer [name] of points: [count] taken at random in
 * each saved area of [layer] ([randomIn], evenly by ground area, in a
 * projection in metres centred on the layer), with the area's values and the
 * point's number within its area (1 for the first) in a field named in
 * [language] (随机点序号 for zh, random_point for en; numbered when taken),
 * in the layer's CRS. [seed], when given, makes the same points each time.
 * With [apart] (metres), no two points, in one area or two, are nearer.
 * Like an imported layer it is saved at once and not undone. Gives the layer
 * and how many points could not be placed. Throws [NotAreas] for a layer of
 * no areas, [NothingToBuffer] when no point could be placed and
 * [TooManyPoints] past [MAX_RANDOM_POINTS].
 */
fun randomPointsLayer(
    project: Project,
    layer: String,
    count: Int,
    seed: Long?,
    name: String,
    language: String,
    apart: Double? = null,
): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    require(count in 1..MAX_RANDOM_PER_AREA) { "count must be 1 to $MAX_RANDOM_PER_AREA" }
    require(apart == null || apart > 0.0 && apart <= MAX_BUFFER_METRES) { "apart must be over 0 and at most $MAX_BUFFER_METRES m" }
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area")
    val total = areas.size.toLong() * count
    if (total > MAX_RANDOM_POINTS) throw TooManyPoints(total, MAX_RANDOM_POINTS)
    val (longitude, latitude) = middleOf(Crs.transform(areas.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no area")
    val metric = localMetres(longitude, latitude)
    val random = seed?.let { Random(it) } ?: Random.Default
    val spacing = apart?.let { Spacing(it) }
    val placed = Crs.transform(areas.map { it.geometry }, srs, metric).map { randomIn(it, count, random, spacing) }
    val leftOut = (total - placed.sumOf { it.size }).toInt()
    if (placed.all { it.isEmpty() }) throw NothingToBuffer("no point could be placed in $layer")
    val back = Crs.transform(
        placed.flatten().map { p -> buildJsonObject { put("type", "Point"); put("coordinates", buildJsonArray { add(JsonPrimitive(p[0])); add(JsonPrimitive(p[1])) }) } },
        metric,
        srs,
    )
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val number = freeField(if (language == "zh") "随机点序号" else "random_point", kept)
    var next = 0
    val rows = areas.flatMapIndexed { i, f ->
        val values = f.properties.filterKeys { it in kept }
        placed[i].indices.map { n -> back[next++] to (values + mapOf<String, JsonElement>(number to JsonPrimitive(n + 1))) }
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", number); put("type", "integer") })
    }.toString()
    return importRows(project, "POINT", srs, described, rows, name) to leftOut
}
