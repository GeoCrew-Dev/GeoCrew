package org.geocrew.storage

import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.sync.FieldEdit
import org.geocrew.core.sync.PushChange
import org.geocrew.core.sync.PushResult
import org.geocrew.nativelib.VectorDataset

/**
 * Changes on their way to a linked project's workspace (protocol v1 8.1, 8.4;
 * ADR 0008): what the outbox holds becomes one change a row, with an id of its
 * own and the row's base seq ([ProjectFormat.SENDING_TABLE]). A change goes
 * again, the same, until the server has it, so a push cut short is never
 * applied twice; one the server refused stays on the phone with why, sent no
 * more (protocol 4.6). A row with a change on its way gets its next change
 * once the server has that one.
 */
internal object Sending {
    /** Takes what the outbox holds into changes, in one transaction; edits made after this go to the outbox again. */
    fun prepare(ds: VectorDataset, unsent: SharedSchema.Unsent? = null) {
        if (!exists(ds, ProjectFormat.OUTBOX_TABLE)) return
        val pending = rows(ds, "SELECT row, layer_id, field, value, edited_at FROM ${ProjectFormat.OUTBOX_TABLE} ORDER BY row, field")
        if (pending.isEmpty()) return
        ds.sql(ProjectFormat.SENDING_SCHEMA)
        val waiting = rows(ds, "SELECT row FROM ${ProjectFormat.SENDING_TABLE} WHERE rejected IS NULL").mapNotNull { it["row"] }.toSet()
        val seqs = HashMap<String?, Long>()
        for (table in listOf(ProjectFormat.ROWS_TABLE, ProjectFormat.SYSTEM_ROWS_TABLE)) {
            if (exists(ds, table)) rows(ds, "SELECT uuid, seq FROM $table").forEach { seqs[it["uuid"]] = it["seq"]?.toLongOrNull() ?: 0L }
        }
        // Attachment rows after the feature rows: the server takes an attachment only on a row it has (protocol v1 9.1).
        val changes = pending.groupBy { it.getValue("row")!! }.entries.sortedBy { it.value.first()["layer_id"] == Outbox.ATTACHMENTS }
        ds.begin()
        try {
            for ((row, all) in changes) {
                if (row in waiting) continue
                // What the workspace has not taken yet waits here (protocol v1 7.4): a layer made here, a field added here.
                val entries = all.filter { unsent == null || goes(it, all, unsent) }
                if (entries.isEmpty()) continue
                val made = body(entries)
                ds.sql(
                    "INSERT INTO ${ProjectFormat.SENDING_TABLE} (change, row, layer_id, base_seq, body) VALUES " +
                        "(${quote(UUID.randomUUID().toString())}, ${quote(row)}, ${quote(entries.first().getValue("layer_id")!!)}, ${seqs[row] ?: 0}, ${quote(made.toString())})",
                )
                for (e in entries) ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE} WHERE row = ${quote(row)} AND field = ${quote(e.getValue("field")!!)}")
            }
            ds.commit()
        } catch (e: Exception) {
            runCatching { ds.rollback() }
            throw e
        }
    }

    // Whether outbox entry [e] of a row (with [all] its entries) may go: it is in no layer or field the workspace has not
    // taken ([unsent]). A layer's own row goes once the layer is shared; an attachment's once its feature's layer is. A
    // value of a field the team deleted goes too, for the workspace's conflict records (protocol v1 6.4).
    private fun goes(e: Map<String, String?>, all: List<Map<String, String?>>, unsent: SharedSchema.Unsent): Boolean = when (val layer = e["layer_id"]) {
        Outbox.LAYERS -> e["row"] !in unsent.layers
        Outbox.ATTACHMENTS -> all.firstOrNull { it["field"] == "target_layer" }?.let { t ->
            runCatching { Json.parseToJsonElement(t["value"].orEmpty()).let { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull() !in unsent.layers
        } ?: true
        else -> layer !in unsent.layers && e["field"] !in unsent.fields[layer].orEmpty()
    }

    /**
     * The changes of rows [rowIds] marked as refused, for [why] ("code: message"), in one transaction: what the outbox holds
     * of them becomes one change a row, as [prepare] makes it, and those on their way are refused too. They stay on the
     * phone, sent no more, to be sent again or given up (protocol v1 4.6). For rows this member no longer sees (10.4).
     */
    fun refuse(ds: VectorDataset, rowIds: Set<String>, why: String) {
        if (rowIds.isEmpty()) return
        ds.sql(ProjectFormat.SENDING_SCHEMA)
        val which = rowIds.joinToString { quote(it) }
        val pending = if (exists(ds, ProjectFormat.OUTBOX_TABLE)) {
            rows(ds, "SELECT row, layer_id, field, value, edited_at FROM ${ProjectFormat.OUTBOX_TABLE} WHERE row IN ($which) ORDER BY row, field")
        } else {
            emptyList()
        }
        val seqs = HashMap<String?, Long>()
        for (table in listOf(ProjectFormat.ROWS_TABLE, ProjectFormat.SYSTEM_ROWS_TABLE)) {
            if (exists(ds, table)) rows(ds, "SELECT uuid, seq FROM $table WHERE uuid IN ($which)").forEach { seqs[it["uuid"]] = it["seq"]?.toLongOrNull() ?: 0L }
        }
        ds.begin()
        try {
            ds.sql("UPDATE ${ProjectFormat.SENDING_TABLE} SET rejected = ${quote(why)} WHERE rejected IS NULL AND row IN ($which)")
            for ((row, entries) in pending.groupBy { it.getValue("row")!! }) {
                ds.sql(
                    "INSERT INTO ${ProjectFormat.SENDING_TABLE} (change, row, layer_id, base_seq, body, rejected) VALUES " +
                        "(${quote(UUID.randomUUID().toString())}, ${quote(row)}, ${quote(entries.first().getValue("layer_id")!!)}, ${seqs[row] ?: 0}, " +
                        "${quote(body(entries).toString())}, ${quote(why)})",
                )
                ds.sql("DELETE FROM ${ProjectFormat.OUTBOX_TABLE} WHERE row = ${quote(row)}")
            }
            ds.commit()
        } catch (e: Exception) {
            runCatching { ds.rollback() }
            throw e
        }
    }

    // A change's body from a row's outbox entries: the fields it sets, and its deletion.
    private fun body(entries: List<Map<String, String?>>) = buildJsonObject {
        val set = entries.filter { it["field"] != Outbox.DELETED }
        if (set.isNotEmpty()) put("set", JsonObject(set.associate { it.getValue("field")!! to edit(it) }))
        entries.firstOrNull { it["field"] == Outbox.DELETED }?.let { put("delete", edit(it)) }
    }

    /** At most [max] changes to send, oldest first: those the server has not refused. */
    fun next(ds: VectorDataset, max: Int): List<PushChange> {
        if (!exists(ds, ProjectFormat.SENDING_TABLE)) return emptyList()
        return rows(ds, "SELECT change, row, layer_id, base_seq, body FROM ${ProjectFormat.SENDING_TABLE} WHERE rejected IS NULL ORDER BY rowid LIMIT $max").map { r ->
            val body = Json.parseToJsonElement(r.getValue("body")!!).jsonObject
            PushChange(
                id = r.getValue("change")!!,
                layer = r.getValue("layer_id")!!,
                row = r.getValue("row")!!,
                baseSeq = r["base_seq"]?.toLongOrNull() ?: 0,
                set = (body["set"] as? JsonObject).orEmpty().mapValues { (_, e) -> fieldEdit(e.jsonObject) },
                delete = (body["delete"] as? JsonObject)?.let(::fieldEdit),
            )
        }
    }

    /**
     * What became of sent changes: applied or duplicate ones leave; refused
     * ones stay, with why. A row they made is [member]'s (protocol v1 4.4).
     */
    fun done(ds: VectorDataset, results: List<PushResult>, member: String? = null) {
        ds.begin()
        try {
            for (r in results) {
                when (r.status) {
                    PushResult.APPLIED, PushResult.DUPLICATE -> {
                        r.seq?.let { firstSeen(ds, r.id, it, member) }
                        ds.sql("DELETE FROM ${ProjectFormat.SENDING_TABLE} WHERE change = ${quote(r.id)}")
                    }
                    PushResult.REJECTED -> {
                        val why = listOfNotNull(r.error, r.message).joinToString(": ").ifEmpty { "rejected" }
                        ds.sql("UPDATE ${ProjectFormat.SENDING_TABLE} SET rejected = ${quote(why)} WHERE change = ${quote(r.id)}")
                    }
                }
            }
            ds.commit()
        } catch (e: Exception) {
            runCatching { ds.rollback() }
            throw e
        }
    }

    /**
     * A row the server did not have before change [change] made it, at [seq]:
     * that seq is its base from now on. Nobody can have changed it on the
     * server before it was there, so nothing goes unseen (protocol v1 8.2 asks
     * a row's base to come from a pull for that reason); without this, its next
     * change would be taken for one made alongside its own creation, and a
     * deletion of it refused. A row a pull has seen already keeps that pull's seq.
     */
    private fun firstSeen(ds: VectorDataset, change: String, seq: Long, member: String?) {
        val row = rows(ds, "SELECT row FROM ${ProjectFormat.SENDING_TABLE} WHERE change = ${quote(change)}").firstOrNull()?.get("row") ?: return
        val owners = exists(ds, ProjectFormat.ROWS_TABLE) &&
            rows(ds, "SELECT name FROM pragma_table_info(${quote(ProjectFormat.ROWS_TABLE)}) WHERE name = 'owner'").isNotEmpty()
        if (member != null && owners) {
            ds.sql("UPDATE ${ProjectFormat.ROWS_TABLE} SET owner = ${quote(member)} WHERE uuid = ${quote(row)} AND seq = 0 AND owner IS NULL")
        }
        for (table in listOf(ProjectFormat.ROWS_TABLE, ProjectFormat.SYSTEM_ROWS_TABLE)) {
            if (exists(ds, table)) ds.sql("UPDATE $table SET seq = $seq WHERE uuid = ${quote(row)} AND seq = 0")
        }
    }

    /** How many changes wait to be sent, and how many the server refused. */
    fun counts(ds: VectorDataset): Pair<Int, Int> {
        val queued = if (exists(ds, ProjectFormat.OUTBOX_TABLE)) {
            rows(ds, "SELECT COUNT(DISTINCT row) AS n FROM ${ProjectFormat.OUTBOX_TABLE}").firstOrNull()?.get("n")?.toIntOrNull() ?: 0
        } else {
            0
        }
        if (!exists(ds, ProjectFormat.SENDING_TABLE)) return queued to 0
        val sending = rows(ds, "SELECT COUNT(*) AS n FROM ${ProjectFormat.SENDING_TABLE} WHERE rejected IS NULL").firstOrNull()?.get("n")?.toIntOrNull() ?: 0
        val rejected = rows(ds, "SELECT COUNT(*) AS n FROM ${ProjectFormat.SENDING_TABLE} WHERE rejected IS NOT NULL").firstOrNull()?.get("n")?.toIntOrNull() ?: 0
        return queued + sending to rejected
    }

    // One outbox entry as a change's edit: its value (JSON) and when it was edited.
    private fun edit(entry: Map<String, String?>) = buildJsonObject {
        put("value", Json.parseToJsonElement(entry.getValue("value")!!))
        put("edited_at", entry.getValue("edited_at")!!)
    }

    private fun fieldEdit(o: JsonObject) =
        FieldEdit(o["value"] ?: JsonNull, Instant.parse((o["edited_at"] as? JsonPrimitive)?.contentOrNull ?: error("an edit without its time")))

    private fun exists(ds: VectorDataset, table: String): Boolean =
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()
}
