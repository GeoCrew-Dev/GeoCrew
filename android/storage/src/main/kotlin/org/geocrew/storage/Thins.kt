package org.geocrew.storage

import kotlin.math.floor
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The largest spacing, in metres, points may be thinned to. */
const val MAX_THIN_METRES = 10_000.0

/**
 * Which of [places] (x, y in one plane in metres, in their order) to keep so
 * that no two kept lie closer than [metres]: each in turn is kept unless one
 * kept before it is that close. A null place (no position) is never kept.
 * Looked up in squares of [metres], so many points stay quick.
 */
fun thinned(places: List<DoubleArray?>, metres: Double): List<Boolean> {
    require(metres > 0) { "metres must be more than 0" }
    val squares = HashMap<Pair<Long, Long>, MutableList<DoubleArray>>()
    fun square(v: Double) = floor(v / metres).toLong()
    return places.map { p ->
        if (p == null) return@map false
        val sx = square(p[0])
        val sy = square(p[1])
        val near = (sx - 1..sx + 1).any { x ->
            (sy - 1..sy + 1).any { y ->
                squares[x to y].orEmpty().any { q -> (q[0] - p[0]) * (q[0] - p[0]) + (q[1] - p[1]) * (q[1] - p[1]) < metres * metres }
            }
        }
        if (!near) squares.getOrPut(sx to sy) { mutableListOf() } += p
        !near
    }
}

/**
 * Adds to [project] a new layer [name] of the saved point features of
 * [layer] thinned so that no two lie closer than [metres] ([thinned], in the
 * order they were added, by their first point, in a projection in metres
 * centred on the layer), with their values, in the layer's CRS. With [by],
 * each value of that field ([splitKey]; no value is one more) is thinned on
 * its own, so that points of two values never thin each other. Like an
 * imported layer it is saved at once and not undone. Gives the layer and how
 * many features were left out for lying too close (those with no position
 * are left out too, and not counted). Throws [NotPoints] for a layer of no
 * points, [NothingToBuffer] for one with no point with a position and
 * [MissingField] when it lacks the field [by].
 */
fun thinLayer(project: Project, layer: String, metres: Double, name: String, by: String? = null): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    require(metres > 0 && metres <= MAX_THIN_METRES) { "metres must be more than 0 and at most $MAX_THIN_METRES" }
    val store = project.target(layer).store
    if (by != null && store.fields.none { it.name == by }) throw MissingField("$layer has no field $by")
    val features = store.features()
    val located = features.filter { pointsOf(it.geometry).isNotEmpty() }
    if (located.isEmpty()) throw NothingToBuffer("$layer has no point with a position")
    val (longitude, latitude) = middleOf(Crs.transform(located.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point with a position")
    val metric = localMetres(longitude, latitude)
    val places = Crs.transform(located.map { it.geometry }, srs, metric).map { pointsOf(it).firstOrNull() }
    val keep = BooleanArray(places.size)
    for (group in places.indices.groupBy { i -> by?.let { splitKey(located[i].properties[it]) } }.values) {
        thinned(group.map { places[it] }, metres).forEachIndexed { j, k -> keep[group[j]] = k }
    }
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val rows = located.filterIndexed { i, _ -> keep[i] }.map { f -> f.geometry to f.properties.filterKeys { it in kept } }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name) to (located.size - rows.size)
}
