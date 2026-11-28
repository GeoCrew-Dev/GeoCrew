package org.geocrew.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote

/**
 * The changes the server refused (protocol v1 4.6), which stay on the phone
 * and are not sent again by themselves: what each was and why it was refused,
 * to send again (once the member may) or to give up.
 */
internal object Rejected {
    /** A feature's change: its fields, its geometry, its deletion. */
    const val FEATURE = "feature"

    /** A change of an attachment (protocol v1 9.1). */
    const val ATTACHMENT = "attachment"

    /** A change of a layer's own row: its style or its place (protocol v1 7.1). */
    const val LAYER = "layer"

    /**
     * The changes refused, oldest first: the change's id, the reason's code
     * (forbidden, unknown_layer, ...), what it is ([FEATURE], [ATTACHMENT],
     * [LAYER]) and where: the layer and, for one of a feature this phone has,
     * its fid and name, the fields it changed (by name) and whether it moved it
     * or deleted it.
     */
    fun list(project: Project): JsonArray {
        val records = project.data { ds ->
            if (!exists(ds)) emptyList() else rows(ds, "SELECT change, row, layer_id, body, rejected FROM ${ProjectFormat.SENDING_TABLE} WHERE rejected IS NOT NULL ORDER BY rowid")
        }
        return buildJsonArray {
            for (r in records) {
                val body = runCatching { Json.parseToJsonElement(r["body"].orEmpty()) as? JsonObject }.getOrNull()
                val set = (body?.get("set") as? JsonObject).orEmpty()
                val layerId = r["layer_id"]
                add(
                    buildJsonObject {
                        put("id", r["change"])
                        // Stored as "code: message".
                        put("reason", r["rejected"].orEmpty().substringBefore(":").trim())
                        when (layerId) {
                            Outbox.ATTACHMENTS -> put("kind", ATTACHMENT)
                            Outbox.LAYERS -> {
                                put("kind", LAYER)
                                project.layers.firstOrNull { it.id == r["row"] }?.let { put("layer", it.name) }
                            }
                            else -> {
                                put("kind", FEATURE)
                                val layer = project.layers.firstOrNull { it.id == layerId }
                                layer?.let { put("layer", it.name) }
                                val store = layer?.let { project.target(it.name).store }
                                val fid = layer?.let { l -> project.data { Outbox.fidOf(it, l.id, r["row"].orEmpty()) } }
                                val feature = fid?.let { store?.feature(it) }
                                if (layer != null && store != null && feature != null) {
                                    put("fid", feature.fid)
                                    Kml.nameField(layer, store.fields.map { it.name })
                                        ?.let { (feature.properties[it] as? JsonPrimitive)?.contentOrNull }
                                        ?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                                }
                                val names = layer?.let { l -> project.fieldIds(l.name).entries.associate { (name, id) -> id to name } }.orEmpty()
                                putJsonArray("fields") { for (id in set.keys - Outbox.GEOMETRY) add(JsonPrimitive(names[id] ?: id)) }
                                if (Outbox.GEOMETRY in set) put("geometry", true)
                                if ("delete" in body.orEmpty()) put("deleted", true)
                            }
                        }
                    },
                )
            }
        }
    }

    /** Change [change], or with null every one refused, sent again at the next sync, from where it was; how many. */
    fun retry(project: Project, change: String?): Int = project.data { ds ->
        if (!exists(ds)) return@data 0
        val which = if (change == null) "rejected IS NOT NULL" else "change = ${quote(change)} AND rejected IS NOT NULL"
        val n = rows(ds, "SELECT COUNT(*) AS n FROM ${ProjectFormat.SENDING_TABLE} WHERE $which").firstOrNull()?.get("n")?.toIntOrNull() ?: 0
        ds.sql("UPDATE ${ProjectFormat.SENDING_TABLE} SET rejected = NULL WHERE $which")
        n
    }

    /** Refused change [change] given up: it is not sent, and what this phone has stays as it is. Whether there was one. */
    fun discard(project: Project, change: String): Boolean = project.data { ds ->
        if (!exists(ds)) return@data false
        val which = "change = ${quote(change)} AND rejected IS NOT NULL"
        val found = rows(ds, "SELECT change FROM ${ProjectFormat.SENDING_TABLE} WHERE $which").isNotEmpty()
        if (found) ds.sql("DELETE FROM ${ProjectFormat.SENDING_TABLE} WHERE $which")
        found
    }

    private fun exists(ds: org.geocrew.nativelib.VectorDataset): Boolean =
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(ProjectFormat.SENDING_TABLE)}").isNotEmpty()
}
