package org.geocrew.storage

import kotlin.math.floor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The largest distance, in metres, points may be clustered by. */
const val MAX_CLUSTER_METRES = 10_000.0

/** The most points a cluster's core may be asked to need. */
const val MAX_CLUSTER_POINTS = 1_000

/**
 * The cluster of each of [places] (x, y in one plane in metres; null for no
 * position, which is in none) by DBSCAN: a place with at least [least]
 * places (itself among them) within [metres] starts or grows a cluster, and
 * so do those near it in turn; a place near none of them is in none (null).
 * Clusters are numbered from 1 in the order of their first place. Looked up
 * in squares of [metres], so many points stay quick.
 */
fun clustersOf(places: List<DoubleArray?>, metres: Double, least: Int): List<Int?> {
    require(metres > 0) { "metres must be more than 0" }
    require(least >= 1) { "least must be at least 1" }
    fun square(v: Double) = floor(v / metres).toLong()
    val squares = HashMap<Pair<Long, Long>, MutableList<Int>>()
    places.forEachIndexed { i, p -> if (p != null) squares.getOrPut(square(p[0]) to square(p[1])) { mutableListOf() } += i }
    fun near(i: Int): List<Int> {
        val p = places[i] ?: return emptyList()
        val sx = square(p[0])
        val sy = square(p[1])
        val found = mutableListOf<Int>()
        for (x in sx - 1..sx + 1) for (y in sy - 1..sy + 1) {
            for (j in squares[x to y].orEmpty()) {
                val q = places[j] ?: continue
                if ((q[0] - p[0]) * (q[0] - p[0]) + (q[1] - p[1]) * (q[1] - p[1]) <= metres * metres) found += j
            }
        }
        return found
    }
    val cluster = arrayOfNulls<Int>(places.size)
    val seen = BooleanArray(places.size)
    var next = 0
    for (i in places.indices) {
        if (seen[i] || places[i] == null) continue
        seen[i] = true
        val around = near(i)
        if (around.size < least) continue
        next++
        cluster[i] = next
        val queue = ArrayDeque(around)
        while (queue.isNotEmpty()) {
            val j = queue.removeFirst()
            if (cluster[j] == null) cluster[j] = next
            if (seen[j]) continue
            seen[j] = true
            val further = near(j)
            if (further.size >= least) queue.addAll(further)
        }
    }
    return cluster.toList()
}

/**
 * Adds to [project] a new layer [name] of points: the saved point features of
 * [layer], with their values and their cluster ([clustersOf], by their first
 * point, in a projection in metres centred on the layer; empty for one in
 * none) in a field named in [language] (聚类号 for zh, cluster for en;
 * numbered when taken), in the layer's CRS. Like an imported layer it is
 * saved at once and not undone. Gives the layer and how many clusters there
 * are. Throws [NotPoints] for a layer of no points and [NothingToBuffer] for
 * one with no point with a position.
 */
fun clusterLayer(project: Project, layer: String, metres: Double, least: Int, name: String, language: String): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    require(metres > 0 && metres <= MAX_CLUSTER_METRES) { "metres must be more than 0 and at most $MAX_CLUSTER_METRES" }
    require(least in 1..MAX_CLUSTER_POINTS) { "least must be 1 to $MAX_CLUSTER_POINTS" }
    val store = project.target(layer).store
    val features = store.features()
    val located = features.filter { pointsOf(it.geometry).isNotEmpty() }
    if (located.isEmpty()) throw NothingToBuffer("$layer has no point with a position")
    val (longitude, latitude) = middleOf(Crs.transform(located.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point with a position")
    val metric = localMetres(longitude, latitude)
    val clusters = clustersOf(Crs.transform(features.map { it.geometry }, srs, metric).map { pointsOf(it).firstOrNull() }, metres, least)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val number = freeField(if (language == "zh") "聚类号" else "cluster", kept)
    val rows = features.mapIndexed { i, f ->
        f.geometry to (f.properties.filterKeys { it in kept } + mapOf<String, JsonElement>(number to (clusters[i]?.let { JsonPrimitive(it) } ?: JsonNull)))
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", number); put("type", "integer") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name) to (clusters.filterNotNull().maxOrNull() ?: 0)
}
