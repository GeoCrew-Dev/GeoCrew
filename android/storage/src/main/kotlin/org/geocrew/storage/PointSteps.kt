package org.geocrew.storage

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType

/** The azimuth from ([x0], [y0]) to ([x1], [y1]) in degrees clockwise from the y axis (north), from 0 up to 360. */
fun azimuthOf(x0: Double, y0: Double, x1: Double, y1: Double): Double =
    ((Math.toDegrees(atan2(x1 - x0, y1 - y0)) % 360 + 360) % 360).let { if (it >= 360 - 1e-9) 0.0 else it }

/**
 * The names, in [language], of the fields of each step from point to point:
 * the step's number, the distance from the point before in metres, the
 * azimuth from it and the distance along from the first (序号, 距上一点_米,
 * 方位角 and 累计_米 for zh; step, from_previous_m, azimuth and along_m for
 * en), each numbered when [taken] has it.
 */
fun pointStepFields(language: String, taken: Collection<String>): List<String> =
    (if (language == "zh") listOf("序号", "距上一点_米", "方位角", "累计_米") else listOf("step", "from_previous_m", "azimuth", "along_m"))
        .fold(emptyList<String>()) { made, n -> made + freeField(n, taken + made) }

/**
 * Adds to [project] a new layer [name] of points: the saved points of [layer]
 * with a place (a multipoint by its first point) in the order of field
 * [order] ([inOrder]; the order they were added when null), counted afresh
 * for each value of field [by] (one run for all when null), each with its
 * values, its number in the run from 1, the distance from the point before in
 * metres to the centimetre, the azimuth from it in degrees (from north,
 * clockwise, to a tenth) and the distance along the run so far, in fields
 * named by [pointStepFields]; the first of a run has no distance or azimuth
 * and 0 along. Worked out in metres in a projection centred on the layer,
 * so the azimuth is from grid north there; in the layer's CRS. Like an
 * imported layer it is saved at once and not undone. Throws [NotPoints] for
 * a layer that holds no points and [NothingToBuffer] when fewer than two
 * points have a place.
 */
fun pointStepLayer(project: Project, layer: String, order: String?, by: String?, name: String, language: String): Project.Layer {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    if ("POINT" !in own.geometry?.uppercase().orEmpty()) throw NotPoints("$layer holds no points")
    val store = project.target(layer).store
    for (f in listOfNotNull(order, by)) require(store.fields.any { it.name == f }) { "$layer has no field $f" }
    val placed = inOrder(store.features(), order).filter { firstPosition(it.geometry) != null }
    if (placed.size < 2) throw NothingToBuffer("$layer has fewer than two points")
    val (longitude, latitude) = middleOf(Crs.transform(placed.map { it.geometry }, srs, Crs.LONGITUDE_LATITUDE))
        ?: throw NothingToBuffer("$layer has no point")
    val places = Crs.transform(placed.map { it.geometry }, srs, localMetres(longitude, latitude)).map { firstPosition(it) }

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val (step, apart, azimuth, along) = pointStepFields(language, kept)
    val last = mutableMapOf<String?, Triple<Int, Pair<Double, Double>, Double>>()
    val rows = placed.indices.mapNotNull { i ->
        val here = places[i] ?: return@mapNotNull null
        val f = placed[i]
        val key = by?.let { splitKey(f.properties[it]) }
        val before = last[key]
        val added: Map<String, JsonElement> = if (before == null) {
            last[key] = Triple(1, here, 0.0)
            mapOf(step to JsonPrimitive(1), apart to JsonNull, azimuth to JsonNull, along to JsonPrimitive(0.0))
        } else {
            val (n, at, sum) = before
            val (x0, y0) = at
            val d = hypot(here.first - x0, here.second - y0)
            val total = sum + d
            last[key] = Triple(n + 1, here, total)
            mapOf(
                step to JsonPrimitive(n + 1),
                apart to JsonPrimitive(round(d * 100) / 100),
                azimuth to if (d > 0) JsonPrimitive((round(azimuthOf(x0, y0, here.first, here.second) * 10) / 10).let { if (it >= 360) 0.0 else it }) else JsonNull,
                along to JsonPrimitive(round(total * 100) / 100),
            )
        }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        add(buildJsonObject { put("name", step); put("type", "integer") })
        for (n in listOf(apart, azimuth, along)) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "POINT", srs, described, rows, name)
}
