package org.geocrew.core.sync

import java.io.IOException
import java.time.Instant
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

// Tasks (protocol v1 section 14): a place or a feature given to members, who report how far they are.

/** The most text a task or a report's note holds, in characters (14.1, 14.3). */
const val MAX_TASK_TEXT = 2000

/** The most files a report carries (14.3). */
const val MAX_TASK_FILES = 9

/** How far an assignee is with a task (14.1), least first. */
enum class TaskStep(val wire: String) {
    SENT("sent"), SEEN("seen"), DOING("doing"), DONE("done");

    companion object {
        // One a newer server adds counts as seen: under way, not done.
        fun of(wire: String?): TaskStep = entries.firstOrNull { it.wire == wire } ?: SEEN
    }
}

/** How far [member] is with a task; [note] and [files] only when this member may read them (14.1). */
data class TaskAssignee(val member: String, val step: TaskStep, val at: Instant?, val note: String = "", val files: List<MessageFile> = emptyList())

/**
 * A task as this member sees it (14.1). [geometry] is GeoJSON in WGS84
 * longitude and latitude; [ref] is the feature it was given for.
 */
data class TeamTask(
    val id: String,
    val seq: Long,
    val version: Long,
    val by: String,
    val at: Instant,
    val text: String,
    val due: Instant?,
    val geometry: JsonObject?,
    val ref: MessageRef?,
    val cancelled: Boolean,
    val canEdit: Boolean,
    val assignees: List<TaskAssignee>,
) {
    fun of(member: String): TaskAssignee? = assignees.firstOrNull { it.member == member }

    /** Whether nothing is left to do on it: cancelled, or everyone given it is done. */
    val closed: Boolean get() = cancelled || (assignees.isNotEmpty() && assignees.all { it.step == TaskStep.DONE })

    /** Whether [member] still has it to do. */
    fun openFor(member: String): Boolean = !cancelled && of(member)?.let { it.step != TaskStep.DONE } == true

    companion object {
        /** A task as the server writes it; null when it is none. */
        fun of(o: JsonObject): TeamTask? {
            return TeamTask(
                id = o.text("id") ?: return null,
                seq = o.long("seq"),
                version = o.long("version"),
                by = o.text("by").orEmpty(),
                at = time(o.text("at")) ?: Instant.EPOCH,
                text = o.text("text").orEmpty(),
                due = time(o.text("due")),
                geometry = o["geometry"] as? JsonObject,
                ref = messageRefOf(o["ref"]),
                cancelled = o.text("cancelled_at") != null,
                canEdit = (o["can_edit"] as? JsonPrimitive)?.booleanOrNull == true,
                assignees = (o["assignees"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { a ->
                    TaskAssignee(a.text("member").orEmpty(), TaskStep.of(a.text("state")), time(a.text("at")), a.text("note").orEmpty(), messageFilesOf(a["files"]))
                },
            )
        }
    }
}

/** What an assignee reports (14.3); [at] is when it was tapped, by this phone's clock. */
data class TaskReport(val step: TaskStep, val note: String = "", val files: List<MessageFile> = emptyList(), val at: Instant)

/** What changed after a seq (14.4): tasks as the server writes them, to keep as they came, and the ids no longer seen. */
data class TaskPage(val tasks: List<JsonObject>, val gone: List<String>, val seq: Long, val more: Boolean)

/** The calls of protocol v1 section 14. Tasks come as the server writes them ([TeamTask.of] reads one). */
class TaskClient(private val transport: Transport) {
    private fun tasks(workspace: String) = "/api/v1/workspaces/${segment(workspace)}/tasks"

    fun changes(workspace: String, token: String, after: Long): TaskPage {
        val o = call("GET", tasks(workspace) + "?after=$after", token, null)
        return TaskPage(
            (o["tasks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject },
            (o["gone"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            o.long("seq"),
            (o["more"] as? JsonPrimitive)?.booleanOrNull == true,
        )
    }

    /** Gives a task (assign_tasks); sending the same [id] again gives the one made before. */
    fun create(workspace: String, token: String, id: String, text: String, due: Instant?, geometry: JsonObject?, ref: MessageRef?, assignees: List<String>): JsonObject =
        call("POST", tasks(workspace), token, buildJsonObject {
            put("id", id)
            put("text", text)
            due?.let { put("due", it.toString()) }
            place(geometry, ref)
            putJsonArray("assignees") { assignees.forEach { add(JsonPrimitive(it)) } }
        })

    /**
     * Changes a task from [baseVersion]; what is null stays. [due] is applied
     * with [setDue], null taking it away. A stale version is a [ServerError]
     * stale with the task in its body.
     */
    fun update(
        workspace: String,
        token: String,
        id: String,
        baseVersion: Long,
        text: String? = null,
        setDue: Boolean = false,
        due: Instant? = null,
        assignees: List<String>? = null,
        cancelled: Boolean? = null,
    ): JsonObject = call("PATCH", tasks(workspace) + "/" + segment(id), token, buildJsonObject {
        put("base_version", baseVersion)
        text?.let { put("text", it) }
        if (setDue) put("due", due?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
        assignees?.let { a -> putJsonArray("assignees") { a.forEach { add(JsonPrimitive(it)) } } }
        cancelled?.let { put("cancelled", it) }
    })

    /** Reports how far this member is; [now] is this phone's clock, for the server to set [TaskReport.at] against its own. */
    fun report(workspace: String, token: String, id: String, r: TaskReport, now: Instant = Instant.now()): JsonObject =
        call("PUT", tasks(workspace) + "/" + segment(id) + "/report", token, buildJsonObject {
            put("state", r.step.wire)
            if (r.note.isNotEmpty()) put("note", r.note)
            if (r.files.isNotEmpty()) putJsonArray("files") { r.files.forEach { f -> addJsonObject { fileJson(f) } } }
            put("at", r.at.toString())
            put("client_now", now.toString())
        })

    private fun JsonObjectBuilder.place(geometry: JsonObject?, ref: MessageRef?) {
        put("geometry", geometry ?: JsonNull)
        ref?.let { putJsonObject("ref") { refJson(it) } }
    }

    private fun call(method: String, path: String, token: String?, body: JsonObject?): JsonObject =
        transport.ask(method, path, token, body) as? JsonObject ?: throw IOException("the server's answer to $method $path is not a JSON object")

    companion object {
        /** The task a stale change's refusal carries: as it is now. */
        fun taskIn(error: ServerError): JsonObject? = error.body?.get("task") as? JsonObject

        /** The assignees a cannot_see refusal names. */
        fun blindIn(error: ServerError): List<String> = (error.body?.get("members") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    }
}

/**
 * The tasks as a phone keeps them: as the server wrote them, up to [seq].
 * This phone's own reports that wait to go are kept apart from them.
 */
data class TaskBook(val seq: Long = 0, val tasks: Map<String, JsonObject> = emptyMap()) {
    /** This book with [page] read into it. A task gone stays while a report on it still waits ([keep]): what was done there is not lost with it. */
    fun with(page: TaskPage, keep: Set<String> = emptySet()): TaskBook {
        val now = LinkedHashMap(tasks)
        for (id in page.gone) {
            val t = now[id] ?: continue
            if (id in keep) now[id] = JsonObject(t + (GONE to JsonPrimitive(true))) else now.remove(id)
        }
        for (t in page.tasks) t.text("id")?.let { now[it] = t }
        return TaskBook(maxOf(seq, page.seq), now)
    }

    /** This book with [task], one the server just answered with; an older one than the one here changes nothing. */
    fun with(task: JsonObject): TaskBook {
        val id = task.text("id") ?: return this
        return if ((tasks[id]?.long("seq") ?: -1) > task.long("seq")) this else copy(tasks = tasks + (id to task))
    }

    /** This book read again from the start ([pages]): what is not in it goes, but for [keep]. */
    fun again(pages: List<TaskPage>, keep: Set<String> = emptySet()): TaskBook {
        val fresh = pages.fold(TaskBook()) { b, p -> b.with(p) }
        val kept = tasks.filterKeys { it in keep && it !in fresh.tasks }.mapValues { (_, t) -> JsonObject(t + (GONE to JsonPrimitive(true))) }
        return fresh.copy(tasks = fresh.tasks + kept)
    }

    companion object {
        /** Marks a kept task the server no longer shows this member. */
        const val GONE = "gone"

        /**
         * The tasks [member] has yet to be told of: given to them by someone
         * else, to do, and not seen by them, neither this one nor a change
         * since. [told] are the versions this phone told of already, by id.
         */
        fun news(tasks: Collection<TeamTask>, member: String, told: Map<String, Long>): List<TeamTask> =
            tasks.filter { t -> t.by != member && !t.cancelled && t.of(member)?.step == TaskStep.SENT && (told[t.id] ?: 0) < t.version }.sortedBy { it.seq }

        /**
         * [tasks] in the order a list shows them: what [member] has to do, the
         * soonest due first and those without a due time after; then others
         * under way; then those closed or done, the newest first.
         */
        fun ordered(tasks: Collection<TeamTask>, member: String): List<TeamTask> {
            fun rank(t: TeamTask) = when {
                t.openFor(member) -> 0
                !t.closed && t.of(member)?.step != TaskStep.DONE -> 1
                else -> 2
            }
            return tasks.sortedWith(
                compareBy<TeamTask> { rank(it) }
                    .thenBy { if (rank(it) == 2) Long.MAX_VALUE else it.due?.toEpochMilli() ?: Long.MAX_VALUE }
                    .thenByDescending { it.at }
                    .thenBy { it.id },
            )
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
private fun JsonObject.long(key: String): Long = (this[key] as? JsonPrimitive)?.longOrNull ?: 0

private fun time(s: String?): Instant? = s?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }
