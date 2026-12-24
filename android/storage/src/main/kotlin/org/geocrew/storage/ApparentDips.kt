package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ToolResult
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.mapChecked

/**
 * The planes of fields [dipDirection] and [dip] of [features] (numbers, or text that reads as one), null where they make none
 * ([Planes.of]: a level bed needs no direction). With [strike] the first holds strikes, the dip to their right.
 */
internal fun planesOf(features: List<Feature>, dipDirection: String, dip: String, strike: Boolean = false): List<Planes.Plane?> =
    features.mapChecked { f -> Planes.of(numberOf(f.properties[dipDirection])?.let { if (strike && it in 0.0..360.0) (it + 90) % 360 else it }, numberOf(f.properties[dip])) }

internal fun needFields(store: LayerStore, layer: String, vararg names: String?) {
    for (n in names) if (n != null && store.fields.none { it.name == n }) throw MissingField("$layer has no field $n")
}

/**
 * Adds to [project] a new layer [name]: a copy of each saved feature of
 * [layer] with its values and the apparent dip ([Planes.apparentDip]) of the
 * plane of its fields [dipDirection] and [dip] in a section running towards
 * [azimuth], and the way it dips along it, in fields apparent_dip and
 * apparent_dip_direction or 视倾角 and 视倾向 by the phone's language; a
 * level bed, with or without a direction, has 0 and no way. Features whose
 * fields make no plane are kept with both empty and counted (no_value).
 * Throws [MissingField] when the layer lacks either field.
 */
fun apparentDipLayer(project: Project, layer: String, dipDirection: String, dip: String, azimuth: Double, name: String): Made {
    val own = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
    val srs = own.srs ?: throw NoCrs("$layer does not say its CRS")
    val store = project.target(layer).store
    needFields(store, layer, dipDirection, dip)
    val features = savedFeatures(project, layer)
    val planes = planesOf(features, dipDirection, dip)
    val fields = store.fields.filter { it.type != FieldType.OTHER }
    val kept = fields.map { it.name }.toSet()
    val taken = kept.toMutableSet()
    val zh = chinese()
    fun field(english: String, chinese: String) = Shapes.freeName(if (zh) chinese else english, taken).also { taken += it }
    val dipName = field("apparent_dip", "视倾角")
    val wayName = field("apparent_dip_direction", "视倾向")
    val rows = features.mapIndexed { i, f ->
        val a = planes[i]?.let { Planes.apparentDip(it, azimuth) }
        val added: Map<String, JsonElement> = mapOf(
            dipName to (a?.first?.let { JsonPrimitive(it) } ?: JsonNull),
            wayName to (a?.second?.let { JsonPrimitive(it) } ?: JsonNull),
        )
        f.geometry to (f.properties.filterKeys { it in kept } + added)
    }
    val none = planes.count { it == null }
    return Made(
        importRows(project, own.geometry ?: "GEOMETRY", srs, fields + Field(dipName, FieldType.REAL) + Field(wayName, FieldType.REAL), rows, name),
        none,
        if (none > 0) ToolResult.NO_VALUE else null,
    )
}

