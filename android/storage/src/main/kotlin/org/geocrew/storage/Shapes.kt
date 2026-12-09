package org.geocrew.storage

import kotlin.math.PI
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/**
 * How round an area of [area] square metres and [perimeter] metres is: 4πA
 * over the perimeter squared (the Polsby–Popper score), 1 for a circle,
 * about 0.785 for a square and near 0 for a long thin strip. Null when
 * either is not more than 0.
 */
fun compactness(area: Double, perimeter: Double): Double? =
    if (area <= 0 || perimeter <= 0) null else (4 * PI * area / (perimeter * perimeter)).coerceAtMost(1.0)

/**
 * Adds to [project] a new layer [name], a copy of the saved areas of [layer]
 * with their values and how each is shaped, in fields named in [language]:
 * how round it is ([compactness]; 紧凑度 for zh, compactness for en), how
 * many times longer than wide its smallest turned rectangle is ([smallestBox],
 * in metres in a projection centred on the layer; 长宽比, elongation) and
 * which way that rectangle's long side runs (长轴方位角, azimuth: 0 up to
 * 180 clockwise from north), numbered when taken; empty for an area with no
 * width. In the layer's CRS. Like an imported layer it is saved at once and
 * not undone. Throws [NotAreas] for a layer that holds no areas and
 * [NothingToBuffer] when it has no area.
 */
fun shapeLayer(project: Project, layer: String, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POLYGON" !in own.geometry?.uppercase().orEmpty()) throw NotAreas("$layer holds no areas")
    val store = project.target(layer).store
    val placed = store.features().filter { verticesOf(it.geometry).isNotEmpty() }
    if (placed.isEmpty()) throw NothingToBuffer("$layer has no area")
    val inDegrees = Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE)
    val (longitude, latitude) = middleOf(inDegrees) ?: throw NothingToBuffer("$layer has no area")
    val metric = localMetres(longitude, latitude)
    val inMetres = Crs.transform(placed.map { it.geometry }, srs, metric)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val names = fields.map { it.name }.toMutableSet()
    val zh = language == "zh"
    val added = listOf(if (zh) "紧凑度" else "compactness", if (zh) "长宽比" else "elongation", if (zh) "长轴方位角" else "azimuth")
        .map { base -> freeField(base, names).also { names.add(it) } }
    val kept = fields.map { it.name }.toSet()
    val rows = placed.indices.map { i ->
        val measured = measureGeometry(inDegrees[i])
        val round = compactness(measured.area ?: 0.0, measured.perimeter ?: 0.0)
        val box = smallestBox(verticesOf(inMetres[i]).map { doubleArrayOf((it[0] as JsonPrimitive).content.toDouble(), (it[1] as JsonPrimitive).content.toDouble()) })
            ?.takeIf { it.width > 1e-9 && round != null }
        val values = listOf(round, box?.let { it.length / it.width }, box?.azimuth)
        placed[i].geometry to (placed[i].properties.filterKeys { it in kept } + added.zip(values).associate { (k, v) -> k to (v?.let { JsonPrimitive(it) } ?: JsonNull) })
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (f in added) add(buildJsonObject { put("name", f); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POLYGON", srs, described, rows, name)
}
