package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.FieldType
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.tan

/**
 * The apparent dip, in degrees, of a plane dipping [dip] degrees towards
 * [dipDirection] in a section running towards [azimuth] (degrees clockwise
 * from north), with the way it dips along the section: [azimuth] or the way
 * back (the azimuth plus 180, below 360); tan apparent = tan dip × |cos of the
 * angle between the dip direction and the section|. Null for a dip outside 0
 * to 90 or a dip direction outside 0 to 360.
 */
fun apparentDip(dipDirection: Double, dip: Double, azimuth: Double): DoubleArray? {
    if (!(dip in 0.0..90.0) || !(dipDirection in 0.0..360.0)) return null
    val angle = Math.toRadians(dipDirection - azimuth)
    val c = cos(angle)
    val apparent = if (dip == 90.0) 90.0 else Math.toDegrees(atan(tan(Math.toRadians(dip)) * abs(c)))
    val way = if (c >= -1e-12) azimuth else (azimuth + 180) % 360
    return doubleArrayOf(apparent, way)
}

/**
 * The names, in [language], of the fields of an apparent dip and the way it
 * dips along the section; numbered against [taken] and each other.
 */
fun apparentDipFields(language: String, taken: Collection<String>): List<String> {
    val names = if (language == "zh") listOf("视倾角", "视倾向") else listOf("apparent_dip", "apparent_dip_direction")
    val used = taken.toMutableSet()
    return names.map { freeField(it, used).also { used += it } }
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved feature of
 * [layer], with its values and the [apparentDip] in a section running towards
 * [azimuth] of the plane of its fields [dipDirection] and [dip] (numbers, or
 * text that reads as one), to a tenth of a degree, in fields named in
 * [language]; both empty where either value is missing or out of range. In
 * the layer's CRS. Like an imported layer it is saved at once and not undone.
 * Gives the layer and how many features got no apparent dip. Throws
 * [MissingField] when the layer lacks either field.
 */
fun apparentDipLayer(project: Project, layer: String, dipDirection: String, dip: String, azimuth: Double, name: String, language: String): Pair<Project.Layer, Int> {
    require(azimuth in 0.0..360.0) { "the section's azimuth is 0 to 360" }
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    for (f in listOf(dipDirection, dip)) if (store.fields.none { it.name == f }) throw MissingField("$layer has no field $f")

    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val named = apparentDipFields(language, kept)
    var leftOut = 0
    val rows = store.features().map { f ->
        val d = numberOf(f.properties[dipDirection])
        val a = numberOf(f.properties[dip])
        val found = if (d != null && a != null) apparentDip(d, a, azimuth % 360) else null
        if (found == null) leftOut++
        val added: Map<String, JsonElement> = named.indices.associate { k -> named[k] to (found?.let { JsonPrimitive(round(it[k] * 10) / 10) } ?: JsonNull) }
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val described = buildJsonArray {
        for (f in fields) add(buildJsonObject { put("name", f.name); put("type", f.type.name.lowercase()) })
        for (n in named) add(buildJsonObject { put("name", n); put("type", "real") })
    }.toString()
    return importRows(project, own.geometry ?: "GEOMETRY", srs, described, rows, name) to leftOut
}
