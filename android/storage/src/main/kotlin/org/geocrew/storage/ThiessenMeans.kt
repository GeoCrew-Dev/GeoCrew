package org.geocrew.storage

import kotlin.math.abs
import kotlin.math.round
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

/** The size of the area within [ring] ((x, y) corners in one plane, closed or not), whichever way round it goes. */
fun ringArea(ring: List<DoubleArray>): Double {
    var twice = 0.0
    for (i in ring.indices) {
        val a = ring[i]
        val b = ring[(i + 1) % ring.size]
        twice += a[0] * b[1] - b[0] * a[1]
    }
    return abs(twice) / 2
}

/**
 * The part of [ring] ((x, y) corners in one plane, any shape) within [cell]
 * (the corners of a convex polygon, anticlockwise, not closed), by cutting it
 * along each side of the cell in turn. A ring that bends in and out of the
 * cell may come back with sides running along the cell's edges both ways;
 * its [ringArea] is still that of the part within.
 */
fun ringWithin(ring: List<DoubleArray>, cell: List<DoubleArray>): List<DoubleArray> {
    var kept = if (ring.size > 1 && ring.first()[0] == ring.last()[0] && ring.first()[1] == ring.last()[1]) ring.dropLast(1) else ring
    for (i in cell.indices) {
        if (kept.isEmpty()) break
        val a = cell[i]
        val b = cell[(i + 1) % cell.size]
        fun side(p: DoubleArray) = (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0])
        val next = mutableListOf<DoubleArray>()
        for (j in kept.indices) {
            val p = kept[j]
            val q = kept[(j + 1) % kept.size]
            val sp = side(p)
            val sq = side(q)
            if (sp >= 0) next += p
            if ((sp > 0 && sq < 0) || (sp < 0 && sq > 0)) {
                val t = sp / (sp - sq)
                next += doubleArrayOf(p[0] + t * (q[0] - p[0]), p[1] + t * (q[1] - p[1]))
            }
        }
        kept = next
    }
    return kept
}

/** The parts of a Polygon or MultiPolygon, each its outer ring and then its holes, as (x, y). */
internal fun polygonsOf(geometry: JsonObject?): List<List<List<DoubleArray>>> {
    val coordinates = geometry?.get("coordinates") as? JsonArray ?: return emptyList()
    fun xy(e: JsonElement?): DoubleArray? {
        val a = e as? JsonArray ?: return null
        val x = (a.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
        val y = (a.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
        return doubleArrayOf(x, y)
    }
    fun polygon(e: JsonElement?) = (e as? JsonArray).orEmpty().map { r -> (r as? JsonArray).orEmpty().mapNotNull { xy(it) } }.filter { it.size >= 3 }
    return when ((geometry["type"] as? JsonPrimitive)?.contentOrNull) {
        "Polygon" -> listOf(polygon(coordinates))
        "MultiPolygon" -> coordinates.map { polygon(it) }
        else -> emptyList()
    }.filter { it.isNotEmpty() }
}

/** How much of [polygons] (as [polygonsOf] gives them) lies within [cell] (convex, anticlockwise): each outer ring's part less its holes'. */
fun areaWithin(polygons: List<List<List<DoubleArray>>>, cell: List<DoubleArray>): Double =
    polygons.sumOf { rings -> (ringArea(ringWithin(rings[0], cell)) - rings.drop(1).sumOf { ringArea(ringWithin(it, cell)) }).coerceAtLeast(0.0) }

/**
 * The names, in [language], of the fields of a Thiessen mean of [field]: how
 * many samples' polygons reach into the area and the mean weighed by how
 * much of it each covers (样品数 and field_加权平均 for zh; samples and
 * field_weighted_mean for en). One [taken] has is numbered.
 */
fun thiessenMeanFields(field: String, language: String, taken: Collection<String>): List<String> {
    val wanted = if (language == "zh") listOf("样品数", "${field}_加权平均") else listOf("samples", "${field}_weighted_mean")
    val used = taken.toMutableSet()
    return wanted.map { freeField(it, used).also { n -> used += n } }
}

/**
 * Adds to [project] a new layer [name] of areas: each saved area of [layer],
 * with its values, how many of the saved point features of [samples] with a
 * number in [field] (each by its first point; several at one place as one,
 * with their mean) have a Thiessen polygon reaching into it, and the mean of
 * their numbers weighed by how much of the area each polygon covers (the
 * polygon method), to six decimals, both empty when none does, in fields
 * named by [thiessenMeanFields], such as the mean grade of each block. Worked
 * out in metres in a projection centred on the two layers; in the layer's
 * CRS. Like an imported layer it is saved at once and not undone. Throws
 * [NotAreas] for a [layer] of no areas, [NotPoints] for [samples] of no
 * points, [MissingField] when [samples] has no such field, [NothingToBuffer]
 * when no sample has a number and a place or [layer] has no area, and
 * [TooManyPoints] past [MAX_VORONOI_POINTS] places of samples.
 */
fun thiessenMeanLayer(project: Project, layer: String, samples: String, field: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val from = project.layers.firstOrNull { it.name == samples } ?: throw IllegalArgumentException("there is no layer $samples")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val sampleSrs = from.srs ?: throw NoCrs("$samples does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    if ("POINT" !in from.geometry?.uppercase().orEmpty()) throw NotPoints("$samples holds no points")
    val sampleStore = project.target(samples).store
    if (sampleStore.fields.none { it.name == field }) throw MissingField("$samples has no field $field")
    val measured = sampleStore.features().filter { firstPosition(it.geometry) != null && numberOf(it.properties[field]) != null }
    if (measured.isEmpty()) throw NothingToBuffer("no point of $samples has a number in $field")
    val store = project.target(layer).store
    val areas = store.features().filter { it.geometry != null }
    if (areas.isEmpty()) throw NothingToBuffer("$layer has no area")

    val inDegrees = Crs.transform(measured.map { it.geometry }, sampleSrs, Crs.LONGITUDE_LATITUDE) +
        Crs.transform(areas.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no area")
    val metric = localMetres(longitude, latitude)
    // Samples at one place become one site with their mean.
    val atPlace = LinkedHashMap<Pair<Double, Double>, MutableList<Double>>()
    Crs.transform(measured.map { it.geometry }, sampleSrs, metric).forEachIndexed { i, g ->
        firstPosition(g)?.let { atPlace.getOrPut(it) { mutableListOf() } += numberOf(measured[i].properties[field])!! }
    }
    if (atPlace.size > MAX_VORONOI_POINTS) throw TooManyPoints(atPlace.size.toLong(), MAX_VORONOI_POINTS)
    val sites = atPlace.keys.map { doubleArrayOf(it.first, it.second) }
    val values = atPlace.values.map { it.average() }
    val shapes = Crs.transform(areas.map { it.geometry }, srs, metric).map { polygonsOf(it) }

    val xs = sites.map { it[0] } + shapes.flatMap { s -> s.flatMap { r -> r.flatMap { ring -> ring.map { it[0] } } } }
    val ys = sites.map { it[1] } + shapes.flatMap { s -> s.flatMap { r -> r.flatMap { ring -> ring.map { it[1] } } } }
    val margin = maxOf(100.0, maxOf(xs.max() - xs.min(), ys.max() - ys.min()) / 10)
    val cells = voronoiCells(sites, xs.min() - margin, ys.min() - margin, xs.max() + margin, ys.max() + margin)

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (countField, meanField) = thiessenMeanFields(field, language, kept)
    val rows = areas.mapIndexed { i, f ->
        var covered = 0.0
        var sum = 0.0
        var count = 0
        for ((k, cell) in cells.withIndex()) {
            if (cell.size < 3) continue
            val part = areaWithin(shapes[i], cell)
            if (part <= 1e-6) continue
            covered += part
            sum += part * values[k]
            count++
        }
        val added: Map<String, JsonElement> = mapOf(
            countField to (if (count > 0) JsonPrimitive(count) else JsonNull),
            meanField to (if (covered > 0) JsonPrimitive(round(sum / covered * 1e6) / 1e6) else JsonNull),
        )
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", countField); put("type", "integer") })
        add(buildJsonObject { put("name", meanField); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "MULTIPOLYGON", srs, described, rows, name)
}
