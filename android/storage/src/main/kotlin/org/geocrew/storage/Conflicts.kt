package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/**
 * The conflict records a project keeps from its pulls (protocol v1 6.5), as
 * the user sees them: the feature and field, and the value kept against the
 * one that lost, each with who set it and when.
 */
internal object Conflicts {
    /** How many conflicts wait to be settled. */
    fun open(project: Project): Int = project.data { ds ->
        if (!exists(ds)) 0 else rows(ds, "SELECT COUNT(*) AS n FROM ${ProjectFormat.CONFLICTS_TABLE} WHERE resolved = 0").first()["n"]?.toIntOrNull() ?: 0
    }

    /**
     * The conflicts waiting to be settled, in the order their records last
     * came (a record that comes again moves to the end). [me] is this phone's
     * member, [members] the nicknames by member id. A feature this phone does
     * not have (a layer not here, a row deleted) comes without its fid. The two
     * places of a geometry in conflict are in the layer's CRS, or in [srs]
     * when given (as the map wants them). Each says whether this phone may
     * settle it (settles): the leader ([leader]) and the two sides may, as the
     * server checks (protocol v1 8.3); one whose sides are unknown, yes.
     */
    fun list(project: Project, me: String, members: Map<String, String>, srs: String? = null, leader: Boolean = false): JsonArray {
        val records = project.data { ds ->
            if (!exists(ds)) {
                emptyList()
            } else {
                rows(ds, "SELECT id, layer_id, row, field, kind, kept, lost FROM ${ProjectFormat.CONFLICTS_TABLE} WHERE resolved = 0 ORDER BY rowid")
            }
        }
        return buildJsonArray {
            for (r in records) {
                val layer = project.layers.firstOrNull { it.id == r["layer_id"] }
                val store = layer?.let { project.target(it.name).store }
                val fid = layer?.let { l -> project.data { Outbox.fidOf(it, l.id, r["row"].orEmpty()) } }
                val feature = fid?.let { store?.feature(it) }
                val field = r["field"]
                add(
                    buildJsonObject {
                        put("id", r["id"])
                        put("kind", r["kind"])
                        layer?.let { put("layer", it.name) }
                        if (layer != null && store != null && feature != null) {
                            put("fid", feature.fid)
                            val name = Kml.nameField(layer, store.fields.map { it.name })
                            name?.let { (feature.properties[it] as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                        }
                        when (field) {
                            null -> {}
                            Outbox.GEOMETRY -> put("geometry", true)
                            else -> put("field", layer?.let { l -> project.fieldIds(l.name).entries.firstOrNull { it.value == field }?.key } ?: field)
                        }
                        val place = if (field == Outbox.GEOMETRY) layer?.srs else null
                        val sides = listOf(r["kept"], r["lost"]).map(::byOf)
                        put("settles", leader || me in sides || sides.all { it == null })
                        side(r["kept"], me, members)?.let { put("kept", moved(it, place, srs)) }
                        side(r["lost"], me, members)?.let { put("lost", moved(it, place, srs)) }
                    },
                )
            }
        }
    }

    // Side [side] with its geometry value from [from] to [to]; as it is with either unknown, without its value when the
    // geometry cannot be taken there.
    private fun moved(side: JsonObject, from: String?, to: String?): JsonObject {
        if (from == null || to == null) return side
        val geometry = side["value"] as? JsonObject ?: return side
        val there = Crs.transform(listOf(geometry), from, to).single() ?: return JsonObject(side - "value")
        return JsonObject(side + ("value" to there))
    }

    // Whose side [text] is, when it says.
    private fun byOf(text: String?): String? =
        text?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }?.let { (it["by"] as? JsonPrimitive)?.contentOrNull }

    // One side of a conflict as kept: the value, whose it is (a nickname when known) and when.
    private fun side(text: String?, me: String, members: Map<String, String>): JsonObject? {
        val o = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
        val by = (o["by"] as? JsonPrimitive)?.contentOrNull
        return buildJsonObject {
            o["value"]?.let { put("value", it) }
            members[by]?.let { put("by", it) }
            put("mine", by != null && by == me)
            (o["at"] as? JsonPrimitive)?.contentOrNull?.let { put("at", it) }
        }
    }

    private fun exists(ds: VectorDataset): Boolean =
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(ProjectFormat.CONFLICTS_TABLE)}").isNotEmpty()
}
