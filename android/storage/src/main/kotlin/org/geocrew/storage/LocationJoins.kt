package org.geocrew.storage

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * Adds to [project] a new layer [name]: a copy of each saved point feature of
 * [layer], with its values and those of the first saved area of [areas] (in
 * its order) that its first point lies within ([inArea]; a point right on an
 * edge may fall either way), each field of [areas] named with [areas]' name
 * and _ in front (numbered when taken), empty for a point in no area, such as
 * the unit of the geological map each sample was taken in. In the layer's CRS
 * (the points are taken into that of [areas] to look). Like an imported layer
 * it is saved at once and not undone. With [matchedOnly] a point in no area
 * is left out of the new layer instead. Gives the layer and how many points
 * lie in no area. Throws [NotPoints] for a layer of no points, [NotAreas] for
 * an [areas] layer of no areas and [NoMatch] when [matchedOnly] would leave
 * nothing.
 */
fun locationJoinLayer(project: Project, layer: String, areas: String, name: String, matchedOnly: Boolean = false): Pair<Project.Layer, Int> {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val by = project.layers.firstOrNull { it.name == areas } ?: throw IllegalArgumentException("there is no layer $areas")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val areaSrs = by.srs ?: throw NoCrs("$areas does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    if ("POLYGON" !in by.geometry?.uppercase().orEmpty()) throw NotAreas("$areas holds no areas")

    val store = project.target(layer).store
    val areaStore = project.target(areas).store
    val areaFeatures = areaStore.features().filter { it.geometry != null }
    val boxes = areaFeatures.map { f ->
        val all = partsOf(f.geometry).flatten().flatten()
        if (all.isEmpty()) null else doubleArrayOf(all.minOf { it[0] }, all.minOf { it[1] }, all.maxOf { it[0] }, all.maxOf { it[1] })
    }
    val features = store.features()
    val located = Crs.transform(features.map { it.geometry }, srs, areaSrs).map { pointsOf(it).firstOrNull() }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val joined = areaStore.fields.filter { it.type != FieldType.OTHER }
    val used = kept.toMutableSet()
    val named = joined.map { j -> freeField("${areas}_${j.name}", used).also { used += it } }
    var leftOut = 0
    val rows = features.indices.mapNotNull { i ->
        val f = features[i]
        val at = located[i]
        val match = at?.let { p ->
            areaFeatures.indices.firstOrNull { k ->
                val b = boxes[k]
                b != null && p[0] >= b[0] && p[1] >= b[1] && p[0] <= b[2] && p[1] <= b[3] && inArea(p, areaFeatures[k].geometry)
            }
        }?.let { areaFeatures[it].properties }
        if (match == null) leftOut++
        if (match == null && matchedOnly) return@mapNotNull null
        val added = joined.indices.associate { k -> named[k] to (match?.get(joined[k].name) ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    if (matchedOnly && rows.isEmpty()) throw NoMatch("no point of $layer lies in an area of $areas")
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        joined.forEachIndexed { k, j -> add(buildJsonObject { put("name", named[k]); put("type", j.type.name.lowercase()) }) }
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name) to leftOut
}
