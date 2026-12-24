package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MAX_REVIEW_NOTE
import org.geocrew.core.sync.MAX_REVIEW_ROWS
import org.geocrew.core.sync.Review
import org.geocrew.core.sync.ReviewBook
import org.geocrew.core.sync.ReviewClient
import org.geocrew.core.sync.ReviewPage
import org.geocrew.core.sync.ReviewState
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * Reviews of the open team project (protocol v1 section 15): which layers
 * the leader put under review, which of their features passed, and which were
 * returned to who collected them, with a reason. They are no fields: they are
 * in no table and no export. The phone keeps what it was told, to read
 * without signal; marking needs signal, as what is marked must be what the
 * team has.
 */
class ReviewActions(
    private val workspace: Workspace,
    private val accountsDir: File,
    private val lock: Aside = Aside.DIRECT,
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)
    private val kept = TeamFile(workspace, accounts, accountsDir, ".reviews.json", "reviews.json")

    val actions: List<Action> = listOf(
        ReviewAction(
            LIST, "Reviews", "Where the open team project's features stand: the layers under review, how many of each are pending, passed and returned, and the features themselves by [state] " +
                "(returned unless given; at most [limit]), with the reviewer's note, who collected each (mine: the user), and before: what was said before it changed; seq: how far this phone had synced, for review.mark. " +
                "Asks the server for what changed; without signal, what this phone has, and offline. [cached] does not ask; [again] reads all anew",
            Risk.VIEW, LIST_PARAMS,
        ) { p, c ->
            var offline = false
            if (!p.flag("cached")) {
                try {
                    refresh(c, p.flag("again"))
                } catch (e: IOException) {
                    offline = true
                } catch (e: ServerError) {
                    // Not the server's own word, but a network's that wants a sign-in, say: as without signal.
                    if (e.own || e.status == 404 || e.status == 405) throw e
                    offline = true
                }
            }
            ActionResult.Done(listJson(c, p, offline))
        },
        ReviewAction(
            FEATURE, "A feature's review", "Where feature [fid] of [layer] stands in the reviews, as this phone last read them: under_review, seq, and then as review.list gives it", Risk.VIEW, FEATURE_PARAMS,
        ) { p, c ->
            val layer = c.open.layers.firstOrNull { it.name == p.text("layer") } ?: return@ReviewAction ActionResult.Failed(UNKNOWN_LAYER, "no such layer")
            ActionResult.Done(oneJson(c, layer.name, layer.id, p.getValue("fid").let { (it as JsonPrimitive).longOrNull } ?: -1))
        },
        ReviewAction(
            MARK, "Review features", "Marks [features] (a layer's name and fid each, synced) as [state]: passed, returned with a [note] saying what is missing, or pending to take that back. " +
                "[seen]: the seq that came with what was looked at (else as synced now). Needs review and signal. refused: those not marked, each with why (changed: it changed since, look again; unsent: this phone has a change of it to sync first; unknown_row: deleted; not_reviewed)",
            Risk.SEND, MARK_PARAMS,
        ) { p, c -> mark(c, p) },
        ReviewAction(
            LAYER, "Review a layer", "Puts the shared layer [layer] under review, or ([on] false) no longer: only the leader. What was reviewed is kept", Risk.SEND, LAYER_PARAMS,
        ) { p, c ->
            val layer = c.open.layers.firstOrNull { it.name == p.text("layer") } ?: return@ReviewAction ActionResult.Failed(UNKNOWN_LAYER, "no such layer")
            val on = c.reviews.setLayer(c.account.workspace, c.account.token, layer.id, p.flag("on"))
            stillHere(c)
            putBook(c, book(c).copy(layers = on))
            ActionResult.Done(buildJsonObject { put("on", layer.id in on) })
        },
    )

    // What every review action needs: the open team project and its sign-in.
    private class Context(val open: Project, val folder: File, val online: Boolean, val account: SyncAccount, val reviews: ReviewClient) {
        val project get() = open.id
    }

    private fun mark(c: Context, p: JsonObject): ActionResult {
        val state = ReviewState.of(p.text("state"))
        val note = p.text("note").orEmpty().trim()
        if (state == ReviewState.RETURNED && note.isEmpty()) return ActionResult.Failed(NO_REASON, "say what is missing")
        val wanted = (p["features"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val rows = LinkedHashMap<String, Pair<String, Long>>()
        val refused = ArrayList<Triple<String, Long, String>>()
        val asked = ArrayList<Pair<String, String>>()
        val unsent = unsent(c)
        for (f in wanted) {
            val fid = (f["fid"] as? JsonPrimitive)?.longOrNull ?: continue
            val name = f.text("layer").orEmpty()
            val layer = c.open.layers.firstOrNull { it.name == name }
            val row = layer?.let { c.open.rowId(it.id, fid) }
            if (layer == null || row == null || row in unsent) {
                // The team has it otherwise than the reviewer sees it here, or not yet.
                refused += Triple(name, fid, UNSENT)
            } else if (rows.put(row, name to fid) == null) {
                asked += layer.id to row
            }
        }
        val now = pulled(c)
        // What was looked at, which may be older than what came in since.
        val base = (p["seen"] as? JsonPrimitive)?.longOrNull?.coerceAtMost(now) ?: now
        if (asked.isNotEmpty()) {
            val marked = c.reviews.mark(c.account.workspace, c.account.token, state, if (state == ReviewState.PENDING) "" else note, base, asked)
            stillHere(c)
            putBook(c, book(c).with(marked.reviews))
            for ((row, why) in marked.refused) rows[row]?.let { (layer, fid) -> refused += Triple(layer, fid, why) }
        }
        return ActionResult.Done(buildJsonObject {
            put("marked", wanted.size - refused.size)
            putJsonArray("refused") { for ((layer, fid, why) in refused) addJsonObject { put("layer", layer); put("fid", fid); put("error", why) } }
        })
    }

    // How far the open project has read the team's changes.
    private fun pulled(c: Context): Long =
        c.open.data { ds -> rows(ds, "SELECT value FROM ${ProjectFormat.PROJECT_TABLE} WHERE key = ${ProjectFormat.quote(ProjectFormat.PULLED_KEY)}").firstOrNull()?.get("value")?.toLongOrNull() ?: 0L }

    // Reads what changed since the last time, page by page; with [again] everything, and what is not there any more goes.
    private fun refresh(c: Context, again: Boolean) {
        var anew = ReviewBook()
        var after = if (again) 0 else book(c).seq
        do {
            val page: ReviewPage = c.reviews.changes(c.account.workspace, c.account.token, after)
            stillHere(c)
            if (again) anew = anew.with(page) else putBook(c, book(c).with(page))
            after = page.seq
        } while (page.more)
        if (again) putBook(c, anew)
    }

    private fun stillHere(c: Context) {
        if (accounts.of(c.project)?.token != c.account.token || workspace.current !== c.open) throw Gone()
    }

    private class Gone : RuntimeException()

    // ---- what the phone keeps ----

    private fun book(c: Context) = ReviewBook.of(kept.read(c.project, c.folder, c.online))

    private fun putBook(c: Context, book: ReviewBook) = kept.write(c.project, c.folder, c.online, book.json())

    /** Everything of [project]'s reviews on this phone deleted: for a team the phone is no longer in. */
    fun forget(project: String) = kept.delete(project)

    /** Online [project] is closed: what the team said goes with it. */
    fun putAway(project: String) = kept.putAway(project)

    // ---- what the screens and the assistant are told ----

    // A feature of a layer under review: its row, whose it is (null when the phone does not know), whether the team has it.
    private class Placed(val fid: Long, val row: String, val owner: String?, val sent: Boolean) {
        // One the team has not seen yet is the user's own.
        fun of(member: String) = if (owner == null) !sent else owner == member
    }

    // The features there are of layer [id]: the rows of ones deleted here are kept too, and left out.
    private fun placed(project: Project, id: String, table: String): List<Placed> = project.data { ds ->
        if (rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = ${ProjectFormat.quote(ProjectFormat.ROWS_TABLE)}").isEmpty()) return@data emptyList()
        val owners = rows(ds, "SELECT name FROM pragma_table_info(${ProjectFormat.quote(ProjectFormat.ROWS_TABLE)}) WHERE name = 'owner'").isNotEmpty()
        rows(ds, "SELECT (r.fid + 0) AS feature, r.uuid AS row_uuid, (r.seq + 0) AS seen${if (owners) ", r.owner AS collector" else ""} FROM ${ProjectFormat.ROWS_TABLE} r " +
            "JOIN ${ProjectFormat.identifier(table)} t ON t.fid = r.fid WHERE r.layer_id = ${ProjectFormat.quote(id)} ORDER BY r.fid")
            .mapNotNull { r -> Placed(r["feature"]?.toLongOrNull() ?: return@mapNotNull null, r["row_uuid"] ?: return@mapNotNull null, r["collector"], sent = r["seen"] != "0") }
    }

    private fun mayReview(c: Context) = accounts.teamOf(c.project)?.let { t -> t.leader == c.account.member || t.access?.let { it.leader || it.level(REVIEW) > Level.NONE } == true } == true

    // Changed here and not sent yet: the server does not know, and has it as it was.
    private fun unsent(c: Context) = c.open.data(Outbox::waiting).keys

    private fun oneJson(c: Context, layer: String, id: String, fid: Long): JsonObject {
        val book = book(c)
        val f = if (id in book.layers) placed(c.open, id, layer).firstOrNull { it.fid == fid } else null
        return buildJsonObject {
            put("under_review", id in book.layers)
            put("seq", pulled(c))
            put("can_review", mayReview(c))
            // One not saved yet has no row, and no state.
            if (f != null) put("feature", featureJson(c, layer, f, book.reviews[f.row], c.account.member, accounts.nicknames(c.project), f.row in unsent(c), named = false))
        }
    }

    private fun listJson(c: Context, p: JsonObject, offline: Boolean) = buildJsonObject {
        val book = book(c)
        val me = c.account.member
        val names = accounts.nicknames(c.project)
        val state = ReviewState.of(p.text("state") ?: ReviewState.RETURNED.wire)
        val limit = (p["limit"] as? JsonPrimitive)?.longOrNull?.toInt() ?: MOST_LISTED
        put("can_review", mayReview(c))
        put("can_set", accounts.teamOf(c.project)?.leader == me)
        if (offline) put("offline", true)
        put("seq", pulled(c))
        val unsent = if (book.layers.isEmpty()) emptySet() else unsent(c)
        val listed = ArrayList<Triple<String, Placed, Review?>>()
        val marks = ArrayList<Triple<String, Placed, Review>>()
        var mine = 0
        var todo = 0
        putJsonArray("layers") {
            for (layer in c.open.layers.filter { it.id in book.layers }) {
                val here = placed(c.open, layer.id, layer.name)
                val by = here.groupBy { book.reviews[it.row]?.state ?: ReviewState.PENDING }
                addJsonObject {
                    put("layer", layer.name)
                    put("id", layer.id)
                    ReviewState.entries.forEach { put(it.wire, by[it]?.size ?: 0) }
                }
                for (f in by[ReviewState.RETURNED].orEmpty()) {
                    marks += Triple(layer.name, f, book.reviews.getValue(f.row))
                    if (f.of(me)) mine++
                }
                todo += by[ReviewState.PENDING]?.size ?: 0
                by[state].orEmpty().take(limit - listed.size.coerceAtMost(limit)).forEach { listed += Triple(layer.name, it, book.reviews[it.row]) }
            }
        }
        put("mine_returned", mine)
        put("pending", todo)
        putJsonArray("features") { for ((layer, f, r) in listed) add(featureJson(c, layer, f, r, me, names, f.row in unsent, named = true)) }
        // For the map: every one returned, however many the list shows.
        putJsonArray("returned") { for ((layer, f, r) in marks) add(featureJson(c, layer, f, r, me, names, f.row in unsent, named = false)) }
    }

    private fun featureJson(c: Context, layer: String, f: Placed, r: Review?, me: String, names: Map<String, String>, unsent: Boolean, named: Boolean) = buildJsonObject {
        put("layer", layer)
        put("fid", f.fid)
        if (named) {
            val target = c.open.target(layer)
            val info = c.open.layers.first { it.name == layer }
            val field = Kml.nameField(info, target.store.fields.map { it.name })
            field?.let { (target.store.feature(f.fid)?.properties?.get(it) as? JsonPrimitive)?.contentOrNull }?.takeIf { it.isNotBlank() }?.let { put("name", it) }
        }
        put("state", (r?.state ?: ReviewState.PENDING).wire)
        put("mine", f.of(me))
        f.owner?.let(names::get)?.let { put("collector", it) }
        if (unsent) put("unsent", true)
        r?.verdict?.let { v ->
            if (r.state == ReviewState.PENDING) put("before", v.state.wire)
            put("note", v.note)
            put("by_name", names[v.by].orEmpty())
            put("by_me", v.by == me)
            put("at", v.at.toString())
        }
    }

    private inner class ReviewAction(id: String, name: String, description: String, risk: Risk, params: JsonObject, private val body: suspend (JsonObject, Context) -> ActionResult) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(ChatActions.NO_PROJECT, "no project is open")
            val account = accounts.of(project.id) ?: return ActionResult.Failed(ChatActions.NOT_LINKED, "the project is no team's")
            val c = Context(project, project.folder, workspace.isOnline(project.name), account, ReviewClient(AsideTransport(transport(account.server, account.pin), lock)))
            return try {
                body(params, c)
            } catch (e: Gone) {
                ActionResult.Failed(SyncActions.CLOSED, "the project was closed, or left its team, meanwhile")
            } catch (e: ServerError) {
                // The path itself is not known there: a server from before reviews (protocol 3.3).
                if (e.code == "http_404" || e.code == "http_405") ActionResult.Failed(OLD_SERVER, "the server has no reviews yet: update it") else ActionResult.Failed(if (e.own) e.code else ChatActions.OFFLINE, e.message ?: "the server refused")
            } catch (e: Untrusted) {
                ActionResult.Failed(ChatActions.UNTRUSTED, "the server's certificate is not vouched for")
            } catch (e: KeyChanged) {
                ActionResult.Failed(ChatActions.KEY_CHANGED, "the server's key changed")
            } catch (e: IOException) {
                ActionResult.Failed(ChatActions.OFFLINE, e.message ?: "the server cannot be reached")
            } catch (e: IllegalArgumentException) {
                ActionResult.Failed(ChatActions.INVALID, e.message ?: "invalid")
            }
        }
    }

    companion object {
        const val LIST = "review.list"
        const val FEATURE = "review.feature"
        const val MARK = "review.mark"
        const val LAYER = "review.layer"

        /** Failure codes besides the chat's and the server's own. */
        const val NO_REASON = "no_reason"
        const val UNKNOWN_LAYER = "unknown_layer"
        const val UNKNOWN_ROW = "unknown_row"
        const val UNSENT = "unsent"
        const val CHANGED = "changed"
        const val OLD_SERVER = "old_server"

        private const val REVIEW = "review"
        private const val MOST_LISTED = 200

        private fun obj(required: String, props: String) =
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": [$required], "properties": {$props}}""").jsonObject

        private const val STATE = """"state": {"enum": ["pending", "passed", "returned"]}"""
        private val LIST_PARAMS = obj("", """"cached": {"type": "boolean"}, "again": {"type": "boolean"}, $STATE, "limit": {"type": "integer", "minimum": 1, "maximum": 1000}""")
        private val FEATURE_PARAMS = obj("\"layer\", \"fid\"", """"layer": {"type": "string"}, "fid": {"type": "integer"}""")
        private val MARK_PARAMS = obj(
            "\"state\", \"features\"",
            """$STATE, "note": {"type": "string", "maxLength": $MAX_REVIEW_NOTE}, "seen": {"type": "integer", "minimum": 0}, "features": {"type": "array", "minItems": 1, "maxItems": $MAX_REVIEW_ROWS,
                "items": {"type": "object", "required": ["layer", "fid"], "properties": {"layer": {"type": "string"}, "fid": {"type": "integer"}}}}""",
        )
        private val LAYER_PARAMS = obj("\"layer\", \"on\"", """"layer": {"type": "string"}, "on": {"type": "boolean"}""")
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.flag(key: String): Boolean = text(key) == "true"
}
