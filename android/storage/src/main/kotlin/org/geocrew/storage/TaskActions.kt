package org.geocrew.storage

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.sync.HttpTransport
import org.geocrew.core.sync.KeyChanged
import org.geocrew.core.sync.Level
import org.geocrew.core.sync.MAX_TASK_FILES
import org.geocrew.core.sync.MAX_TASK_TEXT
import org.geocrew.core.sync.MessageFile
import org.geocrew.core.sync.MessageRef
import org.geocrew.core.sync.ServerError
import org.geocrew.core.sync.TaskBook
import org.geocrew.core.sync.TaskClient
import org.geocrew.core.sync.TaskPage
import org.geocrew.core.sync.TaskReport
import org.geocrew.core.sync.TaskStep
import org.geocrew.core.sync.TeamTask
import org.geocrew.core.sync.Transport
import org.geocrew.core.sync.Untrusted

/**
 * The tasks of the open team project (protocol v1 section 14): a place or a
 * feature given to members, and how far each is. They are no features: they
 * are in no layer. The phone keeps those it was told of, to read without
 * signal; a report made without signal waits, with when it was made, and
 * goes with [FLUSH], its project open or not. Files of reports are kept and sent as the chat's are
 * ([chat]). What the phone keeps is read again after each wait on the server,
 * as other actions run meanwhile (ADR 0010).
 */
class TaskActions(
    private val workspace: Workspace,
    private val accountsDir: File,
    private val chat: ChatActions,
    private val lock: Aside = Aside.DIRECT,
    private val transport: (server: String, pin: String?) -> Transport = { server, pin -> HttpTransport(server, pin) },
) {
    private val accounts = SyncAccounts(accountsDir)
    private val kept = TeamFile(workspace, accounts, accountsDir, ".tasks.json", "tasks.json")

    // The projects whose waiting reports are being sent: one pass over them at a time.
    private val flushing = ConcurrentHashMap.newKeySet<String>()

    init {
        // The files a report has still to send stay when an online project's chat files go.
        chat.alsoNeeded = { project -> reports(project).flatMap { r -> r.files.flatMap { listOfNotNull(it.sha256, it.thumb) } }.toSet() }
    }

    val actions: List<Action> = listOf(
        TaskAction(
            LIST, "Tasks", "The open team project's tasks the user sees, what they have to do first: text, due, place, who it is given to and how far each is (step: sent, seen, doing, done). " +
                "Asks the server for what changed; without signal, those this phone has, and offline. [cached] does not ask; [again] reads all anew. news: the ids of tasks newly given to the user",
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
            ActionResult.Done(listJson(c, offline))
        },
        TaskAction(TOLD, "Task news told", "The user was told of the tasks newly given to them: they are no news any more", Risk.VIEW, NONE) { _, c ->
            val out = outbox(c.project)
            val news = news(c)
            if (news.isNotEmpty()) putOutbox(c.project, out.copy(told = out.told + news.associate { it.id to it.version }))
            ActionResult.Done()
        },
        TaskAction(
            CREATE, "Give a task", "Gives [assignees] (member ids, from sync.members) a task: [text] says what to do, [due] by when (ISO 8601), and where: a [geometry] (GeoJSON in WGS84 longitude and latitude) " +
                "or a [feature] of the project (its layer's name and fid, saved and synced). They are told at once",
            Risk.SEND, CREATE_PARAMS,
        ) { p, c ->
            val text = p.text("text").orEmpty().trim()
            if (text.isEmpty()) return@TaskAction ActionResult.Failed(EMPTY, "a task says what to do")
            val feature = p["feature"] as? JsonObject
            val place = if (feature != null) {
                featureOf(feature) ?: return@TaskAction ActionResult.Failed(UNSAVED, "the feature is not the team's yet: save it first")
            } else {
                Place((p["geometry"] as? JsonObject) ?: return@TaskAction ActionResult.Failed(NOWHERE, "a task is somewhere: give a geometry or a feature"), null)
            }
            // Tried again with the same [id] after an answer that was lost, it is the same task there.
            val made = c.tasks.create(c.account.workspace, c.account.token, p.text("id") ?: UUID.randomUUID().toString(), text, p.time("due"), place.geometry, place.ref, p.strings("assignees").orEmpty())
            answered(c, made)
        },
        TaskAction(
            UPDATE, "Change a task", "Changes [task]: its [text], [due] (ISO 8601, null for none) or [assignees] (the whole new list of member ids); those it is taken from no longer see it. Only one with can_edit",
            Risk.SEND, UPDATE_PARAMS,
        ) { p, c ->
            val t = known(c, p) ?: return@TaskAction ActionResult.Failed(NOT_FOUND, "no such task")
            val text = p.text("text")?.trim()
            if (text != null && text.isEmpty()) return@TaskAction ActionResult.Failed(EMPTY, "a task says what to do")
            // The version the user looked at, so another's change in between is not written over.
            changed(c) { c.tasks.update(c.account.workspace, c.account.token, t.id, p.long("version") ?: t.version, text, setDue = "due" in p, due = p.time("due"), assignees = p.strings("assignees")) }
        },
        TaskAction(CANCEL, "Cancel a task", "Cancels [task], or with [cancelled] false brings it back; those it was given to are told. Only one with can_edit", Risk.SEND, CANCEL_PARAMS) { p, c ->
            val t = known(c, p) ?: return@TaskAction ActionResult.Failed(NOT_FOUND, "no such task")
            changed(c) { c.tasks.update(c.account.workspace, c.account.token, t.id, t.version, cancelled = (p["cancelled"] as? JsonPrimitive)?.booleanOrNull != false) }
        },
        TaskAction(
            REPORT, "Report on a task", "Says how far the user is with [task] given to them: [step] seen, doing or done, with a [note] and [files] (photos of this phone). Without signal it waits on the phone and goes later (queued)",
            Risk.SEND, REPORT_PARAMS,
        ) { p, c ->
            val t = known(c, p) ?: return@TaskAction ActionResult.Failed(NOT_FOUND, "no such task")
            val mine = t.of(c.account.member) ?: return@TaskAction ActionResult.Failed(NOT_FOUND, "the task is not the user's")
            val step = TaskStep.of(p.text("step"))
            val waiting = outbox(c.project).reports.firstOrNull { it.task == t.id }
            // Seen once is seen; it never takes the place of a report on the work.
            if (step == TaskStep.SEEN && (mine.step != TaskStep.SENT || waiting != null)) return@TaskAction ActionResult.Done(buildJsonObject { put("queued", false) })
            val report = Waiting(
                UUID.randomUUID().toString(), t.id, step, p.text("note").orEmpty().trim(),
                (p["files"] as? JsonArray).orEmpty().map { chat.keep(c.project, it.jsonObject) }, Instant.now(),
            )
            // Kept first, in place of an earlier one on the same task: only the last word on it counts.
            putReports(c.project, reports(c.project).filter { it.task != t.id } + report)
            val refused = flush(c.project)[report.id]
            stillHere(c)
            if (refused != null && step == TaskStep.SEEN) putReports(c.project, reports(c.project).filter { it.id != report.id })
            ActionResult.Done(
                buildJsonObject {
                    put("queued", reports(c.project).any { it.id == report.id && it.failed == null })
                    refused?.let { put("failed", it.code) }
                },
            )
        },
        TaskAction(RETRY, "Send a refused report again", "Sends the user's report on [task] again, with its note and files, after the team refused it (failed)", Risk.SEND, TASK_PARAMS) { p, c ->
            val r = reports(c.project).firstOrNull { it.task == p.text("task") } ?: return@TaskAction ActionResult.Failed(NOT_FOUND, "nothing waits on that task")
            putReports(c.project, reports(c.project).map { if (it.id == r.id) it.copy(failed = null) else it })
            val refused = flush(c.project)[r.id]
            stillHere(c)
            ActionResult.Done(
                buildJsonObject {
                    put("queued", reports(c.project).any { it.id == r.id && it.failed == null })
                    refused?.let { put("failed", it.code) }
                },
            )
        },
        object : Action {
            override val spec = ActionSpec(
                FLUSH, "Send waiting reports",
                "Sends the reports on tasks that waited on this phone for signal, of every team project, open or not; waiting: how many still do. One the team refuses stays, marked failed, until sent again or discarded",
                NONE, Risk.SEND, Stability.PREVIEW,
            )

            override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
                val projects = accountsDir.listFiles().orEmpty().filter { it.name.endsWith(REPORTS) }.mapNotNull { kept.read(it)?.text("project") }
                fun waiting() = projects.sumOf { p -> reports(p).count { it.failed == null } }
                val before = waiting()
                projects.filter { p -> reports(p).any { it.failed == null } }.forEach(::flush)
                val left = waiting()
                return ActionResult.Done(buildJsonObject { put("sent", (before - left).coerceAtLeast(0)); put("waiting", left) })
            }
        },
        TaskAction(DISCARD, "Discard waiting report", "Drops the user's report on [task] that waits on this phone or was refused, unsent", Risk.DELETE, TASK_PARAMS) { p, c ->
            val id = p.text("task")
            putReports(c.project, reports(c.project).filter { it.task != id })
            val book = book(c)
            // One kept only for the report goes with it.
            if (book.tasks[id]?.flag(TaskBook.GONE) == true) putBook(c, book.copy(tasks = book.tasks - id!!))
            ActionResult.Done()
        },
    )

    private class Place(val geometry: JsonObject?, val ref: MessageRef?)

    // Where feature [o] ({layer: a layer's name, fid}) of the open project is, as saved, and the team's ids of it; null when it has no row id yet.
    private fun featureOf(o: JsonObject): Place? {
        val project = workspace.current ?: return null
        val fid = o.long("fid") ?: return null
        val layer = project.layers.firstOrNull { it.name == o.text("layer") } ?: return null
        val row = project.rowId(layer.id, fid) ?: return null
        val geometry = project.target(layer.name).store.feature(fid)?.geometry
        val there = geometry?.let { g -> layer.srs?.let { Crs.transform(listOf(g), it, Crs.LONGITUDE_LATITUDE).single() } ?: g }?.takeIf(Crs::onEarth)
        return Place(there, MessageRef.feature(layer.id, row))
    }

    // What every task action needs: the open team project and its sign-in.
    private class Context(val project: String, val folder: File, val online: Boolean, val account: SyncAccount, val tasks: TaskClient)

    private fun known(c: Context, p: JsonObject): TeamTask? = book(c).tasks[p.text("task")]?.let(TeamTask::of)

    // A task the server answered with, kept.
    private fun answered(c: Context, task: JsonObject): ActionResult {
        stillHere(c)
        putBook(c, book(c).with(task))
        val t = TeamTask.of(task) ?: throw IOException("the server's answer is no task")
        return ActionResult.Done(taskJson(c, t, null, gone = false))
    }

    // A change of a task; one someone else changed meanwhile comes in as it is now, for the user to look at again.
    private fun changed(c: Context, change: () -> JsonObject): ActionResult = try {
        answered(c, change())
    } catch (e: ServerError) {
        if (e.code == STALE) {
            stillHere(c)
            TaskClient.taskIn(e)?.let { putBook(c, book(c).with(it)) }
        }
        throw e
    }

    // Reads what changed since the last time, page by page; with [again] everything, and what is not there any more goes.
    private fun refresh(c: Context, again: Boolean) {
        fun waitedFor() = reports(c.project).map { it.task }.toSet()
        var after = if (again) 0 else book(c).seq
        val pages = mutableListOf<TaskPage>()
        do {
            val page = c.tasks.changes(c.account.workspace, c.account.token, after)
            stillHere(c)
            if (again) pages += page else putBook(c, book(c).with(page, waitedFor()))
            after = page.seq
        } while (page.more)
        if (again) putBook(c, book(c).again(pages, waitedFor()))
    }

    // Sends the reports that wait, in order, stopping where signal fails; a refusal stays, marked, and the rest go on.
    // What the refusals were, by report id. While one waits on the server the user may report again on the same task,
    // or leave the team: so what waits is read again each time, and only the one that went is taken out.
    private fun flush(project: String): Map<String, ServerError> {
        val refused = LinkedHashMap<String, ServerError>()
        if (!flushing.add(project)) return refused
        try {
            while (true) {
                val account = accounts.of(project) ?: break
                fun left() = accounts.of(project)?.token != account.token
                val tasks = TaskClient(reach(account))
                val r = reports(project).firstOrNull { it.failed == null } ?: break
                try {
                    // The words first: photos take long over a weak signal, and the leader need not wait for them to know.
                    if (r.files.isNotEmpty() && !r.worded) {
                        val answer = tasks.report(account.workspace, account.token, r.task, TaskReport(r.step, r.note, at = r.at))
                        if (left()) break
                        putReports(project, reports(project).map { if (it.id == r.id) it.copy(worded = true) else it })
                        open(project)?.let { putBook(it, book(it).with(answer)) }
                    }
                    if (r.files.isNotEmpty()) chat.upload(project, account, r.files)
                    val answer = tasks.report(account.workspace, account.token, r.task, TaskReport(r.step, r.note, r.files, r.at))
                    if (left()) break
                    putReports(project, reports(project).filter { it.id != r.id })
                    open(project)?.let { putBook(it, book(it).with(answer)) }
                } catch (e: IOException) {
                    break
                } catch (e: ServerError) {
                    // The server's own trouble, the phone's sign-in's, or not the server's word at all (a Wi-Fi to sign in to): it goes another time.
                    if (!e.own || e.status >= 500 || e.status == 429 || e.status == 401) break
                    if (left()) break
                    refused[r.id] = e
                    putReports(project, reports(project).map { if (it.id == r.id) it.copy(failed = e.code) else it })
                }
            }
        } finally {
            flushing.remove(project)
        }
        return refused
    }

    // What an action needs of [project] while it is the open one; null otherwise: then only what waits is kept of it.
    private fun open(project: String): Context? {
        val now = workspace.current?.takeIf { it.id == project } ?: return null
        val account = accounts.of(project) ?: return null
        return Context(project, now.folder, workspace.isOnline(now.name), account, TaskClient(reach(account)))
    }

    // The project closed, or left its team, while the server was waited on: nothing of the team is written any more.
    private fun stillHere(c: Context) {
        if (accounts.of(c.project)?.token != c.account.token || workspace.current?.id != c.project) throw Gone()
    }

    private class Gone : RuntimeException()

    // ---- what the phone keeps ----

    /** A report that waits to go: [worded] once the server has it without its files, [failed] when it was refused. */
    private data class Waiting(val id: String, val task: String, val step: TaskStep, val note: String, val files: List<MessageFile>, val at: Instant, val worded: Boolean = false, val failed: String? = null)

    /** What waits to go, and the versions of tasks the user was told of. */
    private data class Outbox(val reports: List<Waiting>, val told: Map<String, Long>)

    private fun outboxFile(project: String) = File(accountsDir, kept.safe(project) + REPORTS)

    private fun book(c: Context): TaskBook {
        val o = kept.read(c.project, c.folder, c.online) ?: return TaskBook()
        return TaskBook(o.long("seq") ?: 0, (o["tasks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { t -> t.text("id")?.let { it to t } }.toMap())
    }

    private fun putBook(c: Context, book: TaskBook) =
        kept.write(c.project, c.folder, c.online, buildJsonObject { put("seq", book.seq); put("tasks", JsonArray(book.tasks.values.toList())) })

    private fun reports(project: String) = outbox(project).reports

    private fun putReports(project: String, reports: List<Waiting>) = putOutbox(project, outbox(project).copy(reports = reports))

    private fun outbox(project: String): Outbox {
        val o = kept.read(outboxFile(project)) ?: return Outbox(emptyList(), emptyMap())
        return Outbox(
            (o["reports"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { r ->
                Waiting(
                    r.text("id") ?: return@mapNotNull null, r.text("task") ?: return@mapNotNull null, TaskStep.of(r.text("step")), r.text("note").orEmpty(),
                    (r["files"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { f ->
                        MessageFile(f.text("sha256").orEmpty(), f.text("type").orEmpty(), f.long("size") ?: 0, f.text("name").orEmpty(), f.text("thumb"), f.long("duration_ms"))
                    },
                    r.time("at") ?: Instant.now(), r.flag("worded"), r.text("failed"),
                )
            },
            (o["told"] as? JsonObject).orEmpty().mapNotNull { (id, v) -> (v as? JsonPrimitive)?.longOrNull?.let { id to it } }.toMap(),
        )
    }

    private fun putOutbox(project: String, out: Outbox) = kept.write(
        outboxFile(project),
        buildJsonObject {
            put("project", project)
            putJsonArray("reports") {
                for (r in out.reports) addJsonObject {
                    put("id", r.id)
                    put("task", r.task)
                    put("step", r.step.wire)
                    put("note", r.note)
                    putJsonArray("files") { r.files.forEach { add(fileJson(it)) } }
                    put("at", r.at.toString())
                    if (r.worded) put("worded", true)
                    r.failed?.let { put("failed", it) }
                }
            }
            putJsonObject("told") { out.told.forEach { (id, version) -> put(id, version) } }
        },
    )

    /** Everything of [project]'s tasks on this phone deleted: for a team the phone is no longer in. */
    fun forget(project: String) {
        kept.delete(project)
        outboxFile(project).delete()
    }

    /** Online [project] is closed: the tasks not sealed with it go; reports still to send stay (as the chat's messages do). */
    fun putAway(project: String) = kept.putAway(project)

    // ---- what the screens and the assistant are told ----

    private fun news(c: Context): List<TeamTask> = TaskBook.news(book(c).tasks.values.mapNotNull(TeamTask::of), c.account.member, outbox(c.project).told)

    private fun listJson(c: Context, offline: Boolean) = buildJsonObject {
        val book = book(c)
        val waiting = reports(c.project).associateBy { it.task }
        val team = accounts.teamOf(c.project)
        put("me", c.account.member)
        // Not known before the first sync: then the server says.
        put("can_assign", team == null || team.leader == c.account.member || team.access == null || team.access.level(ASSIGN) > Level.NONE)
        if (offline) put("offline", true)
        putJsonArray("tasks") {
            for (t in TaskBook.ordered(book.tasks.values.mapNotNull(TeamTask::of), c.account.member)) add(taskJson(c, t, waiting[t.id], book.tasks[t.id].flag(TaskBook.GONE)))
        }
        put("news", buildJsonArray { news(c).forEach { add(JsonPrimitive(it.id)) } })
    }

    // A task as the screens show it; the user's own report that waits ([mine]) stands for the one the server has.
    private fun taskJson(c: Context, t: TeamTask, mine: Waiting?, gone: Boolean): JsonObject = buildJsonObject {
        val names = accounts.nicknames(c.project)
        put("id", t.id)
        put("version", t.version)
        put("text", t.text)
        put("by", t.by)
        put("by_name", names[t.by].orEmpty())
        put("by_me", t.by == c.account.member)
        put("at", t.at.toString())
        t.due?.let { put("due", it.toString()) }
        t.geometry?.let { put("geometry", it) }
        t.ref?.let { r ->
            if (r.hidden) put("hidden", true)
            here(r)?.let { (layer, fid) -> put("layer", layer); put("fid", fid) }
        }
        put("cancelled", t.cancelled)
        put("closed", t.closed)
        put("can_edit", t.canEdit && !gone)
        if (gone) put("gone", true)
        putJsonArray("assignees") {
            for (a in t.assignees) addJsonObject {
                val me = a.member == c.account.member
                val w = mine.takeIf { me }
                put("member", a.member)
                put("name", names[a.member].orEmpty())
                put("me", me)
                put("step", (w?.step ?: a.step).wire)
                (w?.at ?: a.at)?.let { put("at", it.toString()) }
                note(w?.note ?: a.note, w?.files ?: a.files)
                // That it was seen goes by itself, and is nothing to wait for.
                if (w != null && w.step != TaskStep.SEEN) put("waiting", true)
                if (w?.worded == true) put("worded", true)
                w?.failed?.let { put("failed", it) }
            }
        }
    }

    private fun JsonObjectBuilder.note(note: String, files: List<MessageFile>) {
        if (note.isNotEmpty()) put("note", note)
        if (files.isNotEmpty()) putJsonArray("files") { files.forEach { add(fileJson(it)) } }
    }

    // Where the feature a task was given for is in the open project, when it is here: its layer's name and its fid.
    private fun here(r: MessageRef): Pair<String, Long>? {
        if (r.hidden) return null
        val project = workspace.current ?: return null
        val layer = project.layers.firstOrNull { it.id == r.layer } ?: return null
        return project.fidOf(layer.id, r.row ?: return null)?.let { layer.name to it }
    }

    private fun reach(account: SyncAccount): Transport = AsideTransport(transport(account.server, account.pin), lock)

    private inner class TaskAction(id: String, name: String, description: String, risk: Risk, params: JsonObject, private val body: suspend (JsonObject, Context) -> ActionResult) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            // A path on the phone could name any file the app can read: only the user, on screen, attaches (as in the chat).
            if (caller != Caller.USER && params["files"] != null) return ActionResult.Failed(ChatActions.USER_ONLY, "only the user attaches files, on screen")
            val project = workspace.current ?: return ActionResult.Failed(ChatActions.NO_PROJECT, "no project is open")
            val c = open(project.id) ?: return ActionResult.Failed(ChatActions.NOT_LINKED, "the project is no team's")
            return try {
                body(params, c)
            } catch (e: Gone) {
                ActionResult.Failed(SyncActions.CLOSED, "the project was closed, or left its team, meanwhile")
            } catch (e: ServerError) {
                when {
                    // The path itself is not known there: a server from before tasks (protocol 3.3).
                    e.code == "http_404" || e.code == "http_405" -> ActionResult.Failed(OLD_SERVER, "the server has no tasks yet: update it")
                    e.code == CANNOT_SEE -> ActionResult.Failed(CANNOT_SEE, TaskClient.blindIn(e).map { accounts.nicknames(c.project)[it] ?: it }.joinToString("、"))
                    else -> ActionResult.Failed(if (e.own) e.code else ChatActions.OFFLINE, e.message ?: "the server refused")
                }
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
        const val LIST = "task.list"
        const val TOLD = "task.told"
        const val CREATE = "task.create"
        const val UPDATE = "task.update"
        const val CANCEL = "task.cancel"
        const val REPORT = "task.report"
        const val RETRY = "task.retry"
        const val FLUSH = "task.flush"
        const val DISCARD = "task.discard"

        /** Failure codes besides the chat's and the server's own; [CANNOT_SEE]'s message is who cannot. */
        const val EMPTY = "empty"
        const val NOWHERE = "nowhere"
        const val UNSAVED = "unsaved_feature"
        const val UNKNOWN_ROW = "unknown_row"
        const val CANNOT_SEE = "cannot_see"
        const val STALE = "stale"
        const val NOT_FOUND = "not_found"
        const val OLD_SERVER = "old_server"

        private const val ASSIGN = "assign_tasks"
        private const val REPORTS = ".reports.json"

        private fun obj(required: String, props: String) =
            Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": [$required], "properties": {$props}}""").jsonObject

        private const val TASK = """"task": {"type": "string"}"""
        private const val TEXT = """"text": {"type": "string", "maxLength": $MAX_TASK_TEXT}"""
        private const val DUE = """"due": {"type": ["string", "null"], "format": "date-time"}"""
        private const val WHO = """"assignees": {"type": "array", "minItems": 1, "maxItems": 100, "items": {"type": "string"}}"""
        private val NONE = obj("", "")
        private val TASK_PARAMS = obj("\"task\"", TASK)
        private val LIST_PARAMS = obj("", """"cached": {"type": "boolean"}, "again": {"type": "boolean"}""")
        private val CREATE_PARAMS = obj(
            "\"text\", \"assignees\"",
            """"id": {"type": "string", "format": "uuid"}, $TEXT, $DUE, $WHO, "geometry": {"type": "object", "required": ["type", "coordinates"], "properties": {"type": {"type": "string"}, "coordinates": {"type": "array"}}},
                "feature": {"type": "object", "required": ["layer", "fid"], "properties": {"layer": {"type": "string"}, "fid": {"type": "integer"}}}""",
        )
        private val UPDATE_PARAMS = obj("\"task\"", """$TASK, $TEXT, $DUE, $WHO, "version": {"type": "integer"}""")
        private val CANCEL_PARAMS = obj("\"task\"", """$TASK, "cancelled": {"type": "boolean"}""")
        private val REPORT_PARAMS = obj(
            "\"task\", \"step\"",
            """$TASK, "step": {"enum": ["seen", "doing", "done"]}, "note": {"type": "string", "maxLength": $MAX_TASK_TEXT},
                "files": {"type": "array", "maxItems": $MAX_TASK_FILES, "items": {"type": "object", "required": ["path", "type"], "properties": {"path": {"type": "string"},
                "type": {"type": "string"}, "name": {"type": "string"}, "thumb_path": {"type": "string"}}}}""",
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject?.flag(key: String): Boolean = (this?.get(key) as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.strings(key: String): List<String>? = (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
private fun JsonObject.time(key: String): Instant? = text(key)?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrElse { _ -> throw IllegalArgumentException("$key is no date and time") } }

private fun fileJson(f: MessageFile): JsonElement = buildJsonObject {
    put("sha256", f.sha256)
    put("type", f.type)
    put("size", f.size)
    put("name", f.name)
    f.thumb?.let { put("thumb", it) }
    f.durationMs?.let { put("duration_ms", it) }
}
