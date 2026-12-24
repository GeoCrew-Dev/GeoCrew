package org.geocrew.storage

import android.util.Log
import java.io.IOException
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.edit.Attachment
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.transaction
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.sync.FieldDef
import org.geocrew.core.sync.FieldValue
import org.geocrew.core.sync.LayerSpec
import org.geocrew.core.sync.MyAccess
import org.geocrew.core.sync.Narrowed
import org.geocrew.core.sync.PulledConflict
import org.geocrew.core.sync.PulledLayer
import org.geocrew.core.sync.PulledRow
import org.geocrew.core.sync.PushResult
import org.geocrew.core.sync.Received
import org.geocrew.core.sync.Sent
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.SyncClient
import org.geocrew.core.sync.receiveFile
import org.geocrew.core.sync.sendFile

/**
 * A project and the team workspace it syncs with (protocol v1 8.4, ADR
 * 0008), through [client], signed in as [account]: sharing the project, then
 * sending what it has to send. A change of a layer's fields here (one the team
 * made, or a name a field of this phone's must give up) goes by way of
 * [changing]: it makes the change with no layer being edited and opens the
 * project's file again, giving the project as it is then, which [project] is
 * from then on; or, while edits are unsaved, it changes nothing and gives null.
 */
internal class ProjectSync(
    project: Project,
    private val client: SyncClient,
    private val account: SyncAccount,
    private val changing: (Project, () -> Unit) -> Project? = { p, change -> change(); p },
    // Whether the project has edits not saved yet, asked again before each page is written: the user may start one
    // while the phone waits on the server (ADR 0010). A pull then stops there and goes on at the next sync.
    private val held: () -> Boolean = { false },
) {
    /** The project, as it is after any change of fields. */
    var project: Project = project
        private set

    /** A field of this phone's that gave its name up to one of the team's (protocol v1 7.4), [from] it [to] another. */
    data class Renamed(val layer: String, val from: String, val to: String)

    /** The fields renamed so, to tell the user. */
    val renamed = mutableListOf<Renamed>()

    /** The layers whose filter may use a field renamed so or by the team, without double quotes: left as it was, to tell the user. */
    val filtersUnsure = linkedSetOf<String>()

    // The names the team gave fields, by the layer and the name before, as this sync heard of them.
    private val moved = HashMap<Pair<String, String>, String>()

    /** The layers whose filter used a field the team deleted, and went with it (ADR 0007), to tell the user. */
    val filtersCleared = linkedSetOf<String>()

    // Layers whose rows came before the layer itself: a page carries a layer only when the layer's own seq falls in it
    // (protocol v1 8.2), so rows of one changed later come first. Once it is made here, it is pulled again from the start.
    private val unmade = mutableSetOf<String>()

    /** A layer the workspace cannot take: one whose features are of mixed kinds (backlog: GEOMETRY layers). */
    class Unsupported(val layer: String) : Exception("layer $layer mixes points, lines and areas")

    // The server's max_file_size, as the push in hand has it.
    private var limit = 0L

    /** What a push did: changes the server has, changes it refused (all so far), conflicts it recorded, and files still to upload. */
    data class Pushed(val sent: Int, val rejected: Int, val conflicts: Int, val files: Int = 0)

    /** What a pull did: rows written, layers made, conflict records kept; [held] when it stopped short for edits not saved yet, to go on at the next sync. */
    data class Pulled(val rows: Int, val layers: Int, val conflicts: Int, val held: Boolean = false) {
        operator fun plus(o: Pulled) = Pulled(rows + o.rows, layers + o.layers, conflicts + o.conflicts, held || o.held)
    }

    /**
     * Shares the project with the workspace (protocol v1 5.6): makes each layer
     * there with the project's ids, links the project, and queues every feature
     * as a new row. It can run again after it was cut short: layers already
     * there and features already queued stay as they are.
     */
    fun share() {
        val specs = specs(project)
        for (spec in specs) {
            val made = client.createLayer(account.workspace, account.token, spec)
            // The layer's row as the workspace has it: its style or place changed here later goes from this seq.
            project.records {
                Outbox.seenSystemRow(it, spec.id, made.seq)
                SharedSchema.put(it, spec.id, made.schemaVersion, made.fields)
            }
        }
        project.link(account.workspace)
        project.records { ds ->
            ds.transaction {
                for (layer in project.layers) {
                    val store = project.target(layer.name).store
                    Outbox.enqueueNew(ds, layer.name, layer.id, store.features(), attachmentsOf = { store.attachments(it) })
                }
            }
        }
    }

    /**
     * Sends what the project has to send, at most [batch] changes a request,
     * until nothing is left or the network fails: the thumbnails first, for
     * [thumbsFor] at most, so the team sees a photo as soon as its row is in
     * (protocol v1 9.3); then the changes; then the original files for
     * [originalsFor], the rest going on from where it stopped the next time.
     * Files the server refused as over its limit are not sent again while its
     * limit stays [maxFileSize] (protocol v1 9.2); once it changes, they are.
     * Without [originals] the original files wait, for a network that does not
     * count the data (protocol v1 9.3).
     */
    fun push(batch: Int, maxFileSize: Long, originals: Boolean = true, thumbsFor: Long = THUMBS_MS, originalsFor: Long = ORIGINALS_MS): Pushed {
        // The structure first (protocol v1 7.4): what the workspace has not taken waits, the rest goes.
        sendStructure()
        project.records { Sending.prepare(it, SharedSchema.unsent(it, project)) }
        project.records { Outbox.limitNow(it, maxFileSize) }
        limit = maxFileSize
        sendFiles(thumbs = true, until = System.currentTimeMillis() + thumbsFor)
        var sent = 0
        var conflicts = 0
        while (true) {
            val changes = project.records { Sending.next(it, batch.coerceAtLeast(1)) }
            if (changes.isEmpty()) break
            val styled = changes.filter { it.layer == Outbox.LAYERS && Outbox.STYLE in it.set }.map { it.row }
            project.records { drawn(it, drawn(it) + styled) }
            val (results, _) = client.push(account.workspace, account.token, Instant.now(), changes)
            project.records { Sending.done(it, results, account.member) }
            sent += results.count { it.status != PushResult.REJECTED }
            conflicts += results.sumOf { it.conflicts.size }
            // A server that answers for none of them would be asked again and again.
            if (results.none { r -> changes.any { it.id == r.id } }) break
        }
        if (originals) sendFiles(thumbs = false, until = System.currentTimeMillis() + originalsFor)
        return Pushed(sent, project.records(Sending::counts).second, conflicts, project.records(Outbox::filesWaiting))
    }

    // The files waiting, thumbnails or originals, until the clock passes [until]. One gone from the phone, or not
    // the file its hash names, can never go: it waits no more.
    private fun sendFiles(thumbs: Boolean, until: Long) {
        val tooLarge = project.records(Outbox::tooLarge).files
        for ((sha, type) in project.records { Outbox.uploads(it, thumbs) }) {
            if (System.currentTimeMillis() > until) return
            if (sha in tooLarge) continue
            val file = AttachmentFiles.fileOf(project.attachments, sha, type)
            val sent = if (!file.isFile) {
                Sent.BROKEN
            } else {
                try {
                    client.sendFile(account.workspace, account.token, file, sha, type, until)
                } catch (e: ServerError) {
                    // Over the server's max_file_size (protocol v1 9.2): only this file waits, the ones after it still go.
                    // It is not sent again till the limit changes.
                    if (e.code == "too_large") {
                        Log.w(TAG, "file $sha is over the server's limit: it waits")
                        project.records { Outbox.refusedTooLarge(it, sha, limit) }
                        continue
                    }
                    // Refused (a member who may edit nothing, an archived workspace): the files wait, the changes and the pull go on.
                    Log.w(TAG, "uploads refused: ${e.code}")
                    return
                }
            }
            if (sent == Sent.LATER) return
            if (sent == Sent.BROKEN) Log.w(TAG, "file $sha cannot be sent: missing, or not what its name says")
            project.records { Outbox.uploaded(it, sha) }
        }
    }

    /**
     * Brings the workspace's changes since the last pull into the project
     * (protocol v1 8.2, 8.4), page by page: a shared layer the project lacks is
     * made, rows are written into their layers, attachments onto their features,
     * conflict records kept. Rows go straight into the file, not through an edit
     * buffer: they are not this phone's edits, so nothing goes to the outbox.
     * Fields this phone still has to send keep its values, and their row keeps
     * its base seq till they are sent, so the server can tell what changed
     * alongside them; every other row's base becomes the page's seq. Then the
     * thumbnails the project lacks come, for [thumbsFor] at most. Call it with
     * nothing unsaved: edit buffers know nothing of what it writes.
     */
    fun pull(batch: Int, thumbsFor: Long = THUMBS_MS): Pulled {
        project.records { ds ->
            Outbox.ensureRows(ds)
            ds.sql(ProjectFormat.CONFLICTS_SCHEMA)
        }
        var since = project.records { ds ->
            rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.PULLED_KEY)}").firstOrNull()?.get("value")?.toLongOrNull() ?: 0L
        }
        var done = Pulled(0, 0, 0)
        do {
            val page = client.pull(account.workspace, account.token, since, batch)
            // Not written, and the pull not marked further on: the next sync asks for the page again.
            if (held()) return done.copy(held = true)
            done += take(page)
            since = page.seq
            // After the page is written: a pull cut short writes it again, to the same end.
            project.records { ds -> ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(ProjectFormat.PULLED_KEY)}, ${quote(since.toString())})") }
        } while (page.more)
        done += backfillOrLater(batch)
        if (done.held) return done
        val made = unmade.filterTo(mutableSetOf()) { id -> project.layers.any { it.id == id } }
        unmade.clear()
        if (made.isNotEmpty()) {
            queueBackfill(made)
            done += backfillOrLater(batch)
            if (done.held) return done
        }
        if (held()) return done.copy(held = true)
        narrow()
        fetchThumbs(until = System.currentTimeMillis() + thumbsFor)
        return done
    }

    /**
     * The rows this member no longer sees taken off the phone (protocol v1 10.4 step 2), as [queueNarrowing] left
     * them: on the layers no longer seen and those showing one's own rows only, the rows other members made, with
     * their attachments, conflicts and the attachments waiting for them. What stays: this member's own rows; rows
     * whose maker is not known; rows with changes still to send, their own or their attachments', the changes
     * marked as refused (4.6) rather than lost; and the rows of a layer the team deleted, hidden here for a restore.
     * Done once all of it went: a pull cut short does it again.
     */
    private fun narrow() {
        val narrowed = project.records { narrowing(it) } ?: return
        val member = account.member
        val ids = narrowed.hidden + narrowed.ownOnly
        val layers = project.layers.filter { it.id in ids }
        val waiting = project.records { ds ->
            Outbox.ensureRows(ds)
            HashSet<String>().apply {
                if (has(ds, ProjectFormat.OUTBOX_TABLE)) rows(ds, "SELECT row FROM ${ProjectFormat.OUTBOX_TABLE}").mapNotNullTo(this) { it["row"] }
                if (has(ds, ProjectFormat.SENDING_TABLE)) rows(ds, "SELECT row FROM ${ProjectFormat.SENDING_TABLE}").mapNotNullTo(this) { it["row"] }
            }
        }
        val gone = HashSet<String>()
        for (layer in layers) {
            // As (fid + 0): GDAL takes a column named fid for the feature id and leaves it out of the fields.
            val theirs = project.records { ds ->
                rows(ds, "SELECT (fid + 0) AS row_fid, uuid FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = ${quote(layer.id)} AND owner IS NOT NULL AND owner <> ${quote(member)}")
            }.mapNotNull { r -> r["row_fid"]?.toLongOrNull()?.let { fid -> r["uuid"]?.let { fid to it } } }
            if (theirs.isEmpty()) continue
            val store = project.target(layer.name).store
            val kept = HashSet<String>()
            val left = ArrayList<String>()
            val dropped = HashSet<String>()
            store.transaction {
                for ((fid, uuid) in theirs) {
                    val attachments = store.attachments(fid).map { it.id }
                    val changes = (attachments + uuid).filter { it in waiting }
                    if (changes.isNotEmpty()) {
                        kept += changes
                        continue
                    }
                    if (store.feature(fid) != null) {
                        store.setAttachments(fid, emptyList())
                        store.delete(fid)
                    }
                    left += uuid
                    dropped += attachments
                }
            }
            gone += left
            project.records { ds ->
                Sending.refuse(ds, kept, REFUSED_UNSEEN)
                for (chunk in left.chunked(500)) {
                    val which = chunk.joinToString { quote(it) }
                    ds.sql("DELETE FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = ${quote(layer.id)} AND uuid IN ($which)")
                    if (has(ds, ProjectFormat.CONFLICTS_TABLE)) ds.sql("DELETE FROM ${ProjectFormat.CONFLICTS_TABLE} WHERE layer_id = ${quote(layer.id)} AND row IN ($which)")
                }
                if (has(ds, ProjectFormat.SYSTEM_ROWS_TABLE)) {
                    for (chunk in dropped.chunked(500)) ds.sql("DELETE FROM ${ProjectFormat.SYSTEM_ROWS_TABLE} WHERE uuid IN (${chunk.joinToString { quote(it) }})")
                }
            }
        }
        project.records { ds ->
            dropPendingAttachments(ds, gone, narrowed.hidden)
            ds.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.NARROWED_KEY)}")
        }
    }

    /** Marks [layers] to be pulled again from the start by the next [pull] (see the companion's queueBackfill). */
    fun queueBackfill(layers: Set<String>) = queueBackfill(project, layers)

    // The queued layers pulled, or left queued for the next sync when that fails: the pull before it stands.
    private fun backfillOrLater(batch: Int): Pulled = try {
        backfill(batch)
    } catch (e: ProjectClosed) {
        throw e // the project is not to be touched any more
    } catch (e: Exception) {
        Log.w(TAG, "backfill left for the next sync: $e")
        Pulled(0, 0, 0)
    }

    // The layers queued by queueBackfill, pulled from the start with the layers parameter (protocol v1 8.2): this
    // pull's seq only carries it on, the project's own stays. Dropped from the queue once all of it came.
    private fun backfill(batch: Int): Pulled {
        val layers = project.records { backfilling(it) }
        if (layers.isEmpty()) return Pulled(0, 0, 0)
        var done = Pulled(0, 0, 0)
        var since = 0L
        do {
            val page = client.pull(account.workspace, account.token, since, batch, layers)
            if (held()) return done.copy(held = true) // the layers stay queued, to come from the start again
            done += take(page)
            since = page.seq
        } while (page.more)
        project.records { ds ->
            val left = backfilling(ds) - layers // queued meanwhile, for the next pull
            if (left.isEmpty()) {
                ds.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.BACKFILL_KEY)}")
            } else {
                ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(ProjectFormat.BACKFILL_KEY)}, ${quote(left.sorted().joinToString(","))})")
            }
        }
        return done
    }

    // One page of a pull into the project: layers made, renamed, restructured; rows, attachments and conflicts written.
    private fun take(page: org.geocrew.core.sync.Pulled): Pulled {
        followDeletions(page.layers, restored = true)
        val layers = makeLayers(page.layers)
        followNames(page.layers)
        val styles = project.styles
        restructure(page.layers)
        writeLayerProps(page.layers, styles)
        val rows = writeRows(page.rows, page.seq)
        val (attachments, features) = page.rows.partition { it.layer == Outbox.ATTACHMENTS }
        writeAttachments(attachments, page.seq, came = features.filterNot { it.deleted }.mapTo(HashSet()) { it.id })
        // Attachment rows waiting for features of a deleted layer wait no longer. A deleted feature's do: it may come back.
        val layersGone = page.layers.filter { it.deleted }.mapTo(HashSet()) { it.id }
        project.records { ds -> dropPendingAttachments(ds, emptySet(), layersGone) }
        keepConflicts(page.conflicts)
        // Hidden after its rows of the page are written: changes made before the deletion stay for a restore.
        followDeletions(page.layers, restored = false)
        return Pulled(rows, layers, page.conflicts.size)
    }

    // The attachment rows of a page onto the features they hang on (protocol v1 9.1): new, changed or taken off. One
    // this phone still has a change of to send stands as it is here; one whose feature is not here yet waits for it
    // ([ProjectFormat.PENDING_ATTACHMENTS_TABLE]), and those waiting for the features in [came] go onto them.
    private fun writeAttachments(rows: List<PulledRow>, seq: Long, came: Set<String>) {
        val waiting = project.records(Outbox::waiting)
        project.records { ds ->
            ds.sql(ProjectFormat.SYSTEM_ROWS_SCHEMA)
            ds.sql(ProjectFormat.PENDING_ATTACHMENTS_SCHEMA)
            val pending = if (came.isEmpty()) emptyList() else rows(ds, "SELECT uuid, row, seq FROM ${ProjectFormat.PENDING_ATTACHMENTS_TABLE}")
            if (rows.isEmpty() && pending.isEmpty()) return@records
            ds.transaction {
                for (p in pending) {
                    val o = Json.parseToJsonElement(p.getValue("row")!!).jsonObject
                    val values = (o["fields"] as? JsonObject).orEmpty()
                    if ((values["target_row"] as? JsonPrimitive)?.contentOrNull !in came) continue
                    val deleted = (o["deleted"] as? JsonPrimitive)?.booleanOrNull == true
                    if (writeAttachment(ds, p.getValue("uuid")!!, values, deleted, p["seq"]?.toLongOrNull() ?: 0)) {
                        ds.sql("DELETE FROM ${ProjectFormat.PENDING_ATTACHMENTS_TABLE} WHERE uuid = ${quote(p.getValue("uuid")!!)}")
                    }
                }
                for (r in rows) {
                    if (r.id in waiting) continue
                    val values = r.fields.mapValues { it.value.value }
                    if (writeAttachment(ds, r.id, values, r.deleted, seq)) {
                        ds.sql("DELETE FROM ${ProjectFormat.PENDING_ATTACHMENTS_TABLE} WHERE uuid = ${quote(r.id)}")
                    } else {
                        val row = buildJsonObject { put("fields", JsonObject(values)); put("deleted", r.deleted) }
                        ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PENDING_ATTACHMENTS_TABLE} (uuid, row, seq) VALUES (${quote(r.id)}, ${quote(row.toString())}, $seq)")
                    }
                }
            }
        }
    }

    // One attachment row onto its feature, seen at [seq]; false when the feature is not here (yet).
    private fun writeAttachment(ds: org.geocrew.nativelib.VectorDataset, id: String, values: Map<String, JsonElement>, deleted: Boolean, seq: Long): Boolean {
        fun text(field: String) = (values[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val layer = project.layers.firstOrNull { it.id == text("target_layer") } ?: return false
        val fid = Outbox.fidOf(ds, layer.id, text("target_row") ?: return false) ?: return false
        val store = project.target(layer.name).store
        // A feature deleted here: a photo waits for it to come back (its fid may go to another); a deletion has nothing to do.
        if (store.feature(fid) == null) return deleted
        val had = store.attachments(fid)
        val now = if (deleted) {
            had.filterNot { it.id == id }
        } else {
            // A row that is no attachment (a field missing or wrong) is left as it was.
            val a = runCatching {
                Attachment(
                    id = id,
                    file = text("file")!!,
                    type = text("type")!!,
                    size = (values["size"] as? JsonPrimitive)?.longOrNull ?: 0,
                    name = text("name").orEmpty(),
                    thumb = text("thumb"),
                    meta = values["meta"] as? JsonObject,
                )
            }.getOrNull() ?: return true
            if (had.any { it.id == id }) had.map { if (it.id == id) a else it } else had + a
        }
        if (now != had) store.setAttachments(fid, now)
        Outbox.seenSystemRow(ds, id, seq)
        return true
    }

    // The thumbnails of the project's attachments that are not here yet, until the clock passes [until]; one not
    // uploaded yet, or that cannot be had, comes another time. The pull is done by now: a failure here is not its.
    private fun fetchThumbs(until: Long) {
        for (thumb in project.records(AttachmentTables::thumbs)) {
            if (System.currentTimeMillis() > until) return
            val file = AttachmentFiles.fileOf(project.attachments, thumb, "image/jpeg")
            if (file.isFile) continue
            try {
                client.receiveFile(account.workspace, account.token, thumb, file)
            } catch (e: ServerError) {
                continue
            } catch (e: IOException) {
                return
            }
        }
    }

    /**
     * Fetches the file [sha] of type [type] into the project's attachment
     * folder (protocol v1 9.2), going on from where an earlier try stopped:
     * the original of a photo someone else took, when it is opened.
     */
    fun fetch(sha: String, type: String, until: Long = Long.MAX_VALUE): Received =
        client.receiveFile(account.workspace, account.token, sha, AttachmentFiles.fileOf(project.attachments, sha, type), until)

    /**
     * The names the team gave its shared layers (protocol v1 7.1), taken
     * here: by way of names no layer has, so that names two layers swapped
     * go too. A name another layer here has, or one a table cannot have, is
     * made one it can ("泉点 2"), and stays so while the team's is the same.
     * A layer whose new name this phone still has to send keeps it.
     */
    private fun followNames(layers: List<PulledLayer>) {
        val waiting = project.records(Outbox::waiting)
        val names = project.layers.associate { it.id to it.name }
        // Every table in the file counts, the layers the team deleted (hidden here) too.
        val tables = project.tableNames
        // id to the team's name, for the layers whose name here is not the team's, nor the team's made one this phone can have.
        val moving = layers.mapNotNull { l ->
            val team = l.name ?: return@mapNotNull null
            val here = names[l.id] ?: return@mapNotNull null
            if (l.deleted || Outbox.NAME in waiting[l.id].orEmpty()) return@mapNotNull null
            if (here == team || here == Project.freeName(team, tables - here)) null else l.id to team
        }
        if (moving.isEmpty()) return
        // The names they go to, worked out first: each free of the tables that stay and of the ones before it.
        val leaving = moving.mapTo(HashSet()) { names.getValue(it.first) }
        val taken = tables.filterNot { it in leaving }.toMutableList()
        val to = moving.map { (id, team) -> id to Project.freeName(team, taken).also { taken += it } }
        // Nothing is unsaved while a pull comes in; were it, the page would come again with the next pull. The file
        // is opened again between the two steps: the second renames what the first named.
        val via = to.associate { (id, _) -> id to "_renaming " + UUID.randomUUID().toString().take(8) }
        project = changing(project) { for ((id, _) in to) project.renameLayer(names.getValue(id), via.getValue(id)) } ?: throw IllegalStateException("edits are unsaved")
        project = changing(project) { for ((id, name) in to) project.renameLayer(via.getValue(id), name) } ?: throw IllegalStateException("edits are unsaved")
    }

    // The merged properties of the shared layers as the workspace has them (protocol v1 7.1): how each is drawn and its
    // place. A layer this phone still has a change of to send stands as it is here; its name comes in [followNames].
    // A style is written with the fields' names: one that is as this phone had it, in [had], before the page's renames
    // and deletions came is of the old ones, and stands as it followed them. Whoever changed a field sends the style anew
    // ([changeField]); one this phone sent just before it heard of that goes again, or the team would keep the old names.
    private fun writeLayerProps(layers: List<PulledLayer>, had: Map<String, JsonObject>) {
        if (layers.isEmpty()) return
        val waiting = project.records(Outbox::waiting)
        val sent = project.records(::drawn)
        val places = ArrayList<Pair<String, Int>>()
        for (l in layers) {
            if (l.deleted || l.id in waiting || project.layers.none { it.id == l.id }) continue
            l.style?.let { style ->
                val now: JsonElement = project.styles[l.id] ?: JsonNull
                if (style == now) return@let
                val behind = if (style != had[l.id]) project.records { draw(l.id, style) } else true
                if (behind && l.id in sent) project.records { Outbox.recordLayer(it, l.id, Outbox.STYLE, project.styles[l.id] ?: JsonNull) }
            }
            // By the fields' ids: no change of the fields leaves it behind but in its expressions, which whoever renamed one sends.
            l.form?.let { form -> if (form != (project.forms[l.id] ?: JsonNull)) project.records { project.setForm(l.id, form) } }
            l.order?.let { places += l.id to it.toInt() }
            project.records { Outbox.seenSystemRow(it, l.id, l.seq) }
        }
        project.records { ds -> drawn(ds, sent - layers.filterNot { it.id in waiting }.map { it.id }.toSet()) }
        if (places.isEmpty()) return
        // A place counts among the shared layers: each to the one it came with, the lowest first (the sender's order),
        // into the slots the shared layers have here; layers only this phone has stay where they are.
        val all = project.layers.map { it.id }
        val shared = project.records(Outbox::systemRows)
        val ranked = all.filter { it in shared }.toMutableList()
        for ((id, at) in places.sortedBy { it.second }) {
            ranked.remove(id)
            ranked.add(at.coerceIn(0, ranked.size), id)
        }
        val next = ranked.iterator()
        val ids = all.map { if (it in shared) next.next() else it }
        if (ids != all) project.setOrder(ids.map { id -> project.layers.first { it.id == id }.name })
    }

    // Layer [id] drawn in [style] as the team has it. Sent before its sender heard of a change of the fields, or by one whose
    // change of them is here before the style that followed it, it follows the change here, and whoever sent it sends it anew
    // when it hears of the change ([writeLayerProps]). Whether it was behind so.
    private fun draw(id: String, style: JsonElement): Boolean {
        project.applyStyle(id, style)
        val missing = project.missing(id, style)
        for (name in missing) project.restyle(id, name, moved[id to name])
        return missing.isNotEmpty()
    }

    // The shared layers the project lacks, made with their ids; how many. A deleted one is left out (backlog).
    private fun makeLayers(layers: List<PulledLayer>): Int {
        var made = 0
        for (l in layers) {
            if (l.deleted || project.layers.any { it.id == l.id } || l.id in project.hiddenLayers()) continue
            val geometry = when (l.geometryType) {
                "Point" -> "POINT"
                "LineString" -> "LINESTRING"
                "Polygon" -> "POLYGON"
                "MultiPoint" -> "MULTIPOINT"
                "MultiLineString" -> "MULTILINESTRING"
                "MultiPolygon" -> "MULTIPOLYGON"
                else -> "NONE"
            }
            val fields = l.fields.map { f -> Triple(f.id, SharedSchema.localName(f.name), SharedSchema.localType(f.type)) }
            project.createSharedLayer(l.id, project.freeLayerName(l.name ?: "layer"), geometry, l.crs, fields)
            project.records { SharedSchema.put(it, l.id, l.schemaVersion, l.fields) }
            made++
        }
        return made
    }

    /**
     * Shared layers the team deleted, hidden here with their features, and
     * ones it restored, shown again (protocol v1 5.6). What a hidden one has
     * to send goes all the same: the server refuses it, and it stays as not
     * accepted (4.6).
     */
    private fun followDeletions(layers: List<PulledLayer>, restored: Boolean) {
        val hidden = project.hiddenLayers()
        val hide = if (restored) emptyList() else layers.filter { l -> l.deleted && project.layers.any { it.id == l.id } }.map { it.id }
        val show = if (restored) layers.filter { !it.deleted && it.id in hidden }.map { it.id } else emptyList()
        if (hide.isEmpty() && show.isEmpty()) return
        // Nothing is unsaved while a pull comes in; were it, the page would come again with the next pull.
        project = changing(project) {
            hide.forEach { project.hideLayer(it, true) }
            show.forEach { project.hideLayer(it, false) }
        } ?: throw IllegalStateException("edits are unsaved")
    }

    /**
     * The fields of the shared layers in [layers] as the team has them now
     * (protocol v1 7.4): one it added, added here with its id; one it renamed,
     * renamed; one it deleted, deleted; the structure is kept as the
     * workspace's then. A field of this phone's own, not sent yet, with a name
     * one of the team's has takes the team's id when that one is new here and
     * of one kind with it, and otherwise gives its name up.
     */
    private fun restructure(layers: List<PulledLayer>) {
        val here = layers.filter { l -> !l.deleted && project.layers.any { it.id == l.id } }
        val changes = here.filter(::differs)
        if (changes.isNotEmpty()) {
            // Nothing is unsaved while a pull comes in; were it, the page would come again with the next pull.
            val had = project.styles
            project = changing(project) { changes.forEach(::follow) } ?: throw IllegalStateException("edits are unsaved")
            changes.forEach { restyled(it.id, had[it.id]) }
        }
        for (l in here) project.records { SharedSchema.put(it, l.id, l.schemaVersion, l.fields) }
    }

    /**
     * Field [field] of shared layer [layer] renamed [to] another name, or with
     * null deleted, with the team (protocol v1 7.3): online, from the version
     * of the layer the phone has; then the field here follows the workspace's
     * answer. The team having changed the layer meanwhile is a [ServerError]
     * stale, and the layer comes in as it is now, to do it again on; a name
     * another field there has is name_taken.
     */
    fun changeField(layer: String, field: String, to: String?) {
        val layerId = project.layers.single { it.name == layer }.id
        var had = project.styles[layerId]
        val form = project.forms[layerId]
        // Should the answer be lost, the pull that brings the change in sends the style that follows it.
        project.records { drawn(it, drawn(it) + layerId) }
        changeSchema(layer, field) { _, version, id ->
            val now = if (to == null) {
                client.deleteField(account.workspace, account.token, layerId, version, id)
            } else {
                client.renameField(account.workspace, account.token, layerId, version, id, to)
            }
            // The style as the team has it, which this phone may not have heard of yet, is the one to follow the change; one
            // that names a field already gone is behind a change of the fields that the one here has followed.
            val style = now.style
            if (style != null && project.missing(layerId, style).isEmpty() && Outbox.STYLE !in project.records(Outbox::waiting)[layerId].orEmpty()) {
                project.records { project.applyStyle(layerId, style) }
                had = project.styles[layerId]
            }
            now
        }
        restyled(layerId, had, always = true)
        val asks = project.forms[layerId]
        if (asks != form) project.records { Outbox.recordLayer(it, layerId, Outbox.FORM, asks ?: JsonNull) }
    }

    // The style of layer [id], which was [had], followed a change of its fields: it goes to the team as it is now when it
    // was to go anyway, so that it does not go with a name the field no longer has; or [always].
    private fun restyled(id: String, had: JsonObject?, always: Boolean = false) {
        val now = project.styles[id]
        if (now == had) return
        project.records { if (always || Outbox.STYLE in Outbox.waiting(it)[id].orEmpty()) Outbox.recordLayer(it, id, Outbox.STYLE, now ?: JsonNull) }
    }

    /** Field [field] of shared layer [layer] given [options], or with null none, with the team, as [changeField] changes one. */
    fun setOptions(layer: String, field: String, options: List<String>?) = changeSchema(layer, field) { layerId, version, id ->
        client.setOptions(account.workspace, account.token, layerId, version, id, options)
    }

    // A change of field [field] of shared layer [layer] by [call] (the layer's id, the version the phone has, the field's id).
    private fun changeSchema(layer: String, field: String, call: (String, Long, String) -> PulledLayer) {
        val l = project.layers.single { it.name == layer }
        val id = project.fieldIds(layer).getValue(field)
        val version = project.records { SharedSchema.of(it, l.id) }?.version ?: 0
        val now = try {
            call(l.id, version, id)
        } catch (e: ServerError) {
            if (e.code == SyncActions.STALE) client.layerIn(e)?.let { restructure(listOf(it)) }
            throw e
        }
        restructure(listOf(now))
    }

    /** Shared layer [layer] deleted with the team (protocol v1 5.6): a tombstone there. One gone there already is too. */
    fun deleteLayer(layer: String) {
        val id = project.layers.single { it.name == layer }.id
        try {
            client.deleteLayer(account.workspace, account.token, id)
        } catch (e: ServerError) {
            if (e.code != "not_found") throw e
        }
    }

    // Whether layer [l]'s fields here are other than the team's: one gone there, one new or renamed there, one of this
    // phone's own with a name one of the team's has, or a text field's options changed there.
    private fun differs(l: PulledLayer): Boolean {
        val layer = project.layers.first { it.id == l.id }.name
        val ids = project.fieldIds(layer) // name -> id
        val team = l.fields.associateBy { it.id }
        val before = project.records { SharedSchema.of(it, l.id) }?.fields.orEmpty()
        return before.any { it.id !in team && it.id in ids.values } ||
            l.fields.any { f -> ids.none { (name, id) -> id == f.id && name == SharedSchema.localName(f.name) } } ||
            ids.any { (name, id) -> id !in team && l.fields.any { SharedSchema.sameName(it.name, name) } } ||
            project.target(layer).store.fields.any { f -> f.type == FieldType.STRING && ids[f.name]?.let(team::get)?.let { optionsOf(it) != f.options } == true }
    }

    // Layer [l]'s fields here made the team's, as [restructure] has it, while the project's file is being changed.
    private fun follow(l: PulledLayer) {
        val layer = project.layers.first { it.id == l.id }.name
        val team = l.fields.associateBy { it.id }
        // The team had them and has them no more: deleted there, deleted here. Ones it never had are this phone's own.
        for (gone in project.records { SharedSchema.of(it, l.id) }?.fields.orEmpty().filter { it.id !in team }) {
            project.fieldIds(layer).entries.firstOrNull { it.value == gone.id }?.let { if (project.deleteField(layer, it.key)) filtersCleared += layer }
        }
        val mineNow = project.target(layer).store.fields.associateBy { it.name }
        for (f in l.fields) {
            val ids = project.fieldIds(layer)
            val mine = ids.entries.firstOrNull { (name, id) -> id !in team && SharedSchema.sameName(name, f.name) }?.key ?: continue
            if (f.id !in ids.values && sameKind(mineNow[mine], f)) {
                project.records { project.adoptFieldId(layer, l.id, mine, f.id) }
            } else {
                giveUp(layer, mine, l.fields)
            }
        }
        // Renamed there: by way of names no field has, so that names two fields swapped go too.
        val moving = project.fieldIds(layer).mapNotNull { (name, id) ->
            val to = team[id]?.let { SharedSchema.localName(it.name) }
            if (to == null || to == name) null else Triple(name, "geocrew_" + UUID.randomUUID().toString().replace("-", ""), to)
        }
        for ((from, _, to) in moving) moved[l.id to from] = to
        for ((from, via, _) in moving) if (project.renameField(layer, from, via)) filtersUnsure += layer
        for ((_, via, to) in moving) project.renameField(layer, via, to)
        // New there: added with their ids.
        val have = project.fieldIds(layer).values.toSet()
        for (f in l.fields) if (f.id !in have) project.addField(layer, SharedSchema.localName(f.name), SharedSchema.localType(f.type), f.id)
        // Options, for text fields: as the team has them.
        val names = project.fieldIds(layer).entries.associate { (name, id) -> id to name }
        val now = project.target(layer).store.fields.associateBy { it.name }
        for (f in l.fields) {
            // A field just added here is not among the store's yet, nor GDAL's till the file opens again: written as such.
            val name = names[f.id] ?: continue
            if (SharedSchema.localType(f.type) == FieldType.STRING && now[name]?.options != optionsOf(f)) {
                project.records { ds -> FieldConstraints.setOptions(ds, layer, name, optionsOf(f)) }
            }
        }
    }

    // Whether this phone's field [mine] and the team's [f] are one (protocol v1 7.4): of one type, with the same options.
    private fun sameKind(mine: Field?, f: FieldDef): Boolean =
        mine != null && SharedSchema.remoteType(mine.type) == f.type && mine.options == optionsOf(f)

    // Field [field] of [layer], this phone's own, takes a name no field of the layer has, here or in [team]: "岩性 2"…
    private fun giveUp(layer: String, field: String, team: List<FieldDef>) {
        val taken = project.fieldIds(layer).keys + team.map { SharedSchema.localName(it.name) }
        val base = field.take(ProjectFormat.MAX_NAME - 4).trimEnd()
        val to = generateSequence(2) { it + 1 }.map { "$base $it" }.first { n -> taken.none { SharedSchema.sameName(it, n) } }
        if (project.renameField(layer, field, to)) filtersUnsure += layer
        renamed += Renamed(layer, field, to)
    }

    /**
     * What the workspace has not taken of the project's structure goes
     * (protocol v1 7.1, 7.3, 7.4): layers made here since it was shared, made
     * there; fields added here, added there. A layer or field the server
     * refuses (a member who may not change the structure) stays here, its
     * values with it; the rest of the sync goes on.
     */
    private fun sendStructure() {
        val shared = project.records(Outbox::systemRows)
        for (layer in project.layers.filter { it.id !in shared }) {
            val spec = runCatching { spec(project, layer) }.getOrNull() ?: continue // a layer the workspace cannot take
            val made = try {
                client.createLayer(account.workspace, account.token, spec)
            } catch (e: ServerError) {
                client.layerIn(e) ?: continue // there already, otherwise: as it is there; refused: stays here
            }
            // Its features go as new rows, as when a project is shared: ones not edited here since (imported, copied with
            // the layer) are not queued yet; ones that are stay as they are.
            val store = project.target(layer.name).store
            project.records { ds ->
                ds.transaction {
                    Outbox.seenSystemRow(ds, made.id, made.seq)
                    SharedSchema.put(ds, made.id, made.schemaVersion, made.fields)
                    Outbox.enqueueNew(ds, layer.name, layer.id, store.features(), attachmentsOf = { store.attachments(it) })
                    // Drawn or named otherwise since it was sent, while the server was at it or after an answer that was
                    // lost: not kept as a change then, the layer not being shared yet, so it is one now.
                    val style = project.styles[layer.id]
                    if (style != made.style) Outbox.recordLayer(ds, layer.id, Outbox.STYLE, style ?: JsonNull)
                    val form = project.forms[layer.id]
                    if (form != made.form) Outbox.recordLayer(ds, layer.id, Outbox.FORM, form ?: JsonNull)
                    if (made.name != null && layer.name != made.name) Outbox.recordLayer(ds, layer.id, Outbox.NAME, JsonPrimitive(layer.name))
                }
            }
        }
        for (layer in project.layers) project.records { SharedSchema.of(it, layer.id) }?.let { sendFields(layer, it) }
    }

    /**
     * The fields of [layer] the workspace, with [remote] of it, has not got,
     * sent as adds: so from any version. A field of the team's with a name one
     * of them has (protocol v1 7.4) takes that one over, values and all, when
     * the two are of one kind; otherwise this phone's gives its name up and
     * goes again under another, unless edits are unsaved: then it waits.
     */
    private fun sendFields(layer: Project.Layer, remote: SharedSchema.Layer) {
        var known = remote
        repeat(3) {
            val fields = project.target(layer.name).store.fields.associateBy { it.name }
            val adds = project.fieldIds(layer.name).filter { (_, id) -> known.fields.none { it.id == id } }
                .map { (name, id) -> FieldDef(id, name, SharedSchema.remoteType(fields[name]?.type ?: FieldType.STRING), optionsJson(fields[name]?.options)) }
            if (adds.isEmpty()) return
            val theirs = try {
                val l = client.addFields(account.workspace, account.token, layer.id, known.version, adds)
                // Only what went is known to be there: a field the team deleted or renamed meanwhile is still to be deleted or
                // renamed here, by the pull that follows ([restructure]), which goes by what this phone knew the team to have.
                val now = known.fields + adds
                val same = l.fields.associateBy { it.id } == now.associateBy { it.id }
                project.records { SharedSchema.put(it, l.id, if (same) l.schemaVersion else known.version, now) }
                return
            } catch (e: ServerError) {
                if (e.code == ID_TAKEN) {
                    known = known.copy(fields = known.fields + overtaken(layer, known, adds))
                    project.records { SharedSchema.put(it, layer.id, known.version, known.fields) }
                    queueBackfill(setOf(layer.id))
                    return@repeat
                }
                client.fieldIn(e) ?: return // refused otherwise: they stay here
            }
            val mine = adds.firstOrNull { SharedSchema.sameName(it.name, theirs.name) } ?: return
            known = known.copy(fields = known.fields.filter { it.id != theirs.id } + theirs)
            if (theirs.id !in project.fieldIds(layer.name).values && sameKind(fields[mine.name], theirs)) {
                // One field made twice offline: this phone's values go into the team's.
                project.records {
                    project.adoptFieldId(layer.name, layer.id, mine.name, theirs.id)
                    SharedSchema.put(it, layer.id, known.version, known.fields)
                }
            } else {
                val had = project.styles[layer.id]
                project = changing(project) { giveUp(layer.name, mine.name, known.fields) } ?: return
                restyled(layer.id, had)
            }
        }
    }

    // Of [adds] to [layer], refused as id_taken, those the team had from this phone already, the answer that said so lost,
    // and has deleted or changed since: known to have been there, they follow it once the layer comes in again.
    private fun overtaken(layer: Project.Layer, known: SharedSchema.Layer, adds: List<FieldDef>): List<FieldDef> =
        if (adds.size == 1) adds else adds.filter { add ->
            try {
                client.addFields(account.workspace, account.token, layer.id, known.version, listOf(add))
                false
            } catch (e: ServerError) {
                e.code == ID_TAKEN
            }
        }

    // [rows] into their layers, each layer in one transaction; how many were written.
    private fun writeRows(rows: List<PulledRow>, seq: Long): Int {
        val waiting = project.records(Outbox::waiting)
        var written = 0
        for ((layerId, layerRows) in rows.groupBy { it.layer }) {
            val layer = project.layers.firstOrNull { it.id == layerId }
            if (layer == null) {
                unmade += layerId // a layer deleted here, or not made yet (pulled again once it is)
                continue
            }
            val names = project.fieldIds(layer.name).entries.associate { (name, id) -> id to name }
            val store = project.target(layer.name).store
            store.transaction {
                for (row in layerRows) {
                    if (write(store, layerId, names, row, waiting[row.id].orEmpty(), seq)) written++
                }
            }
        }
        return written
    }

    // One row into the layer: made, changed, deleted or brought back; the fields in [mine] as this phone has them.
    private fun write(store: org.geocrew.core.edit.LayerStore, layerId: String, names: Map<String, String>, row: PulledRow, mine: Set<String>, seq: Long): Boolean {
        val fid = project.records { Outbox.fidOf(it, layerId, row.id) }
        val existing = fid?.let(store::feature)
        val values = row.fields.entries.filter { (id, _) -> id != Outbox.GEOMETRY && id !in mine }
            .mapNotNull { (id, v) -> names[id]?.let { it to v.value } }.toMap()
        val geometry = row.fields[Outbox.GEOMETRY]?.value as? JsonObject
        val takeGeometry = Outbox.GEOMETRY in row.fields && Outbox.GEOMETRY !in mine
        val wrote = when {
            // A deletion or restoration of this phone's own is on its way: what is here stands.
            Outbox.DELETED in mine && existing == null -> false
            !(Outbox.DELETED in mine) && row.deleted -> existing?.let {
                // Its attachments go with it, as when this phone deletes one (EditBuffer.save).
                val had = store.attachments(it.fid)
                project.records { ds -> Outbox.keepAttachments(ds, layerId, row.id, had) }
                store.setAttachments(it.fid, emptyList())
                store.delete(it.fid)
                true
            } ?: false
            existing == null -> {
                val made = store.add(if (takeGeometry) geometry else null, JsonObject(values))
                project.records { Outbox.map(it, layerId, made, row.id, seq) }
                true
            }
            else -> {
                val changed = values.filter { (name, v) -> existing.properties[name] != v }
                val moved = takeGeometry && existing.geometry != geometry
                if (changed.isNotEmpty() || moved) store.update(existing.fid, JsonObject(changed), moved, geometry)
                changed.isNotEmpty() || moved
            }
        }
        if (row.owner.isNotEmpty()) project.records { Outbox.owned(it, row.id, row.owner) }
        // A row with fields still to send keeps the base they were edited from: the server must see what changed alongside;
        // and this phone stays its last editor. Otherwise whoever made the row's latest change is.
        if (mine.isEmpty()) {
            project.records { ds ->
                Outbox.seen(ds, row.id, seq)
                row.fields.values.maxByOrNull { it.seq }?.by?.takeIf { it.isNotEmpty() }?.let { Outbox.edited(ds, row.id, it) }
            }
        }
        return wrote
    }

    /**
     * Settles conflict [conflict] on the server (protocol v1 8.3): keeps the
     * current value ([SyncClient.KEPT]) or puts the losing one back
     * ([SyncClient.LOST]), which comes in with the next pull; the record is
     * kept as the server now has it.
     */
    fun resolve(conflict: String, choose: String) {
        project.records { it.sql(ProjectFormat.CONFLICTS_SCHEMA) }
        val settled = client.resolve(account.workspace, account.token, conflict, choose)
        // A style put back may be of before the fields were renamed: as this phone draws by it, it goes to the team.
        if (choose == SyncClient.LOST && settled.layer == Outbox.LAYERS && settled.conflict.field == Outbox.STYLE) project.records { drawn(it, drawn(it) + settled.row) }
        keepConflicts(listOf(settled))
    }

    // Conflict records as the pull gives them, new or changed (resolved), for the page that lists them.
    private fun keepConflicts(conflicts: List<PulledConflict>) {
        if (conflicts.isEmpty()) return
        project.records { ds ->
            for (c in conflicts) {
                fun json(v: FieldValue?) = v?.let {
                    buildJsonObject {
                        put("value", it.value)
                        put("by", it.by)
                        put("at", it.at.toString())
                        put("seq", it.seq)
                    }.toString()
                }
                ds.sql(
                    "INSERT OR REPLACE INTO ${ProjectFormat.CONFLICTS_TABLE} (id, layer_id, row, field, kind, kept, lost, resolved) VALUES (" +
                        "${quote(c.id)}, ${quote(c.layer)}, ${quote(c.row)}, ${c.conflict.field?.let(::quote) ?: "NULL"}, ${quote(c.conflict.kind)}, " +
                        "${json(c.conflict.kept)?.let(::quote) ?: "NULL"}, ${json(c.conflict.lost)?.let(::quote) ?: "NULL"}, ${if (c.resolved) 1 else 0})",
                )
            }
        }
    }

    companion object {
        /**
         * Marks [layers] of [project] to be pulled again from the start by the next [pull]: this member came to see or
         * keep more of them (protocol v1 10.4), and their rows from before never came in the pulls since.
         */
        fun queueBackfill(project: Project, layers: Set<String>) {
            if (layers.isEmpty()) return
            project.records { ds ->
                val all = (backfilling(ds) + layers).sorted().joinToString(",")
                ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(ProjectFormat.BACKFILL_KEY)}, ${quote(all)})")
            }
        }

        /**
         * Drops the attachment rows waiting for their features ([ProjectFormat.PENDING_ATTACHMENTS_TABLE]) that hang on
         * a row in [gone] or on any row of a layer in [layers]: those features will not come. Others wait on.
         */
        fun dropPendingAttachments(ds: org.geocrew.nativelib.VectorDataset, gone: Set<String>, layers: Set<String>) {
            if (gone.isEmpty() && layers.isEmpty()) return
            ds.sql(ProjectFormat.PENDING_ATTACHMENTS_SCHEMA)
            for (p in rows(ds, "SELECT uuid, row FROM ${ProjectFormat.PENDING_ATTACHMENTS_TABLE}")) {
                val fields = runCatching { Json.parseToJsonElement(p.getValue("row")!!).jsonObject["fields"] as? JsonObject }.getOrNull() ?: continue
                fun text(field: String) = (fields[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (text("target_row") in gone || text("target_layer") in layers) {
                    ds.sql("DELETE FROM ${ProjectFormat.PENDING_ATTACHMENTS_TABLE} WHERE uuid = ${quote(p.getValue("uuid")!!)}")
                }
            }
        }

        /**
         * Marks the rows [narrowed] took out of this member's sight to go from [project]'s phone with its next [pull]
         * (protocol v1 10.4 step 2), with a narrowing not done yet as access [now] leaves it: a layer seen again
         * keeps its rows. Called whenever the access changes, before it is kept.
         */
        fun queueNarrowing(project: Project, narrowed: Narrowed, now: MyAccess) {
            project.records { ds ->
                val all = (narrowing(ds) ?: Narrowed()).plus(narrowed, now)
                if (all.isEmpty()) {
                    ds.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.NARROWED_KEY)}")
                } else {
                    val json = buildJsonObject {
                        put("hidden", buildJsonArray { all.hidden.sorted().forEach { add(JsonPrimitive(it)) } })
                        put("own", buildJsonArray { all.ownOnly.sorted().forEach { add(JsonPrimitive(it)) } })
                    }
                    ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(ProjectFormat.NARROWED_KEY)}, ${quote(json.toString())})")
                }
            }
        }

        // The narrowing queued and not done yet; null for none.
        private fun narrowing(ds: org.geocrew.nativelib.VectorDataset): Narrowed? {
            val value = rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.NARROWED_KEY)}").firstOrNull()?.get("value") ?: return null
            val o = runCatching { Json.parseToJsonElement(value).jsonObject }.getOrNull() ?: return null
            fun ids(key: String) = runCatching { o[key]?.jsonArray?.mapNotNullTo(HashSet()) { (it as? JsonPrimitive)?.contentOrNull } }.getOrNull().orEmpty()
            return Narrowed(ids("hidden"), ids("own")).takeUnless { it.isEmpty() }
        }

        private fun has(ds: org.geocrew.nativelib.VectorDataset, table: String): Boolean =
            rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${quote(table)}").isNotEmpty()

        // Why a change of a row this member no longer sees stays unsent (protocol v1 4.6), as the server would say it.
        private const val ID_TAKEN = "id_taken"
        private const val REFUSED_UNSEEN = "forbidden: this member no longer sees the row"

        private fun backfilling(ds: org.geocrew.nativelib.VectorDataset): Set<String> =
            rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.BACKFILL_KEY)}").firstOrNull()?.get("value")
                ?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()

        // The layers in ProjectFormat.DRAWN_KEY.
        private fun drawn(ds: org.geocrew.nativelib.VectorDataset): Set<String> =
            rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.DRAWN_KEY)}").firstOrNull()?.get("value")
                ?.split(',')?.filter { it.isNotBlank() }?.toSet().orEmpty()

        private fun drawn(ds: org.geocrew.nativelib.VectorDataset, layers: Set<String>) {
            if (layers == drawn(ds)) return
            if (layers.isEmpty()) ds.sql("DELETE FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${quote(ProjectFormat.DRAWN_KEY)}")
            else ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.PROJECT_TABLE} (key, value) VALUES (${quote(ProjectFormat.DRAWN_KEY)}, ${quote(layers.sorted().joinToString(","))})")
        }

        // How long a sync spends on files: thumbnails, then originals (a phone in the field may have little signal).
        private const val THUMBS_MS = 30_000L
        private const val ORIGINALS_MS = 20_000L
        private const val TAG = "GeoCrewSync"

        /** Each layer of [project] as the workspace will have it; [Unsupported] for one it cannot take, before anything is made. */
        fun specs(project: Project): List<LayerSpec> = project.layers.map { spec(project, it) }

        // A layer as the workspace has it: its kind of geometry, CRS and fields, by the ids the project keeps (protocol v1 7.1, 7.2).
        private fun spec(project: Project, layer: Project.Layer): LayerSpec {
            val geometry = when (layer.geometry?.uppercase()?.removeSuffix(" Z")?.removeSuffix(" M")?.removeSuffix(" ZM")?.trimEnd('Z', 'M')) {
                null, "", "NONE" -> "None"
                "POINT" -> "Point"
                "LINESTRING" -> "LineString"
                "POLYGON" -> "Polygon"
                "MULTIPOINT" -> "MultiPoint"
                "MULTILINESTRING" -> "MultiLineString"
                "MULTIPOLYGON" -> "MultiPolygon"
                else -> throw Unsupported(layer.name)
            }
            val ids = project.fieldIds(layer.name)
            val fields = project.target(layer.name).store.fields.mapNotNull { f ->
                val id = ids[f.name] ?: return@mapNotNull null
                val type = SharedSchema.remoteType(f.type)
                FieldDef(id, f.name, type, optionsJson(f.options))
            }
            return LayerSpec(
                layer.id, layer.name, geometry, layer.srs ?: Crs.LONGITUDE_LATITUDE, fields,
                style = project.styles[layer.id], order = project.layers.indexOf(layer).toDouble(),
                form = project.forms[layer.id],
            )
        }
    }
}

// A field's options as the team has them, as text (protocol v1 7.2), as this phone keeps them: blank and repeated ones
// left out (another client may send them); none for none.
internal fun optionsOf(f: FieldDef): List<String>? =
    f.options?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim()?.ifEmpty { null } }?.distinct()?.ifEmpty { null }

// A text field's options as the team takes them.
internal fun optionsJson(options: List<String>?): JsonArray? = options?.let { JsonArray(it.map(::JsonPrimitive)) }
