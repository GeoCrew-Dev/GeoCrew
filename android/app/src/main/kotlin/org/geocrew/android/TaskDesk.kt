package org.geocrew.android

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.storage.ChatActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.TaskActions

/** Where a task to give is: a [geometry] picked on the map, or [feature] (its layer's name and fid), called [name]. */
data class TaskPlace(val geometry: JsonObject? = null, val feature: Pair<String, Long>? = null, val name: String = "")

/** A photo to go with a report: this phone's own copy of it, and its type. */
data class TaskPhoto(val file: File, val type: String)

/** What did not work with tasks, in the user's words. */
internal class TaskTexts(private val sync: SyncTexts, private val own: Map<String, String>, private val cannotSee: String) {
    fun of(outcome: Outcome): String {
        val failed = outcome as? Outcome.Failed ?: return sync.of(outcome)
        return when (failed.code) {
            // The names of those who cannot come with it.
            TaskActions.CANNOT_SEE -> cannotSee.format(failed.message)
            else -> own[failed.code] ?: sync.of(outcome)
        }
    }
}

@Composable
internal fun taskTexts() = TaskTexts(
    sync = syncTexts(),
    own = mapOf(
        TaskActions.UNKNOWN_ROW to stringResource(R.string.task_fail_unsynced),
        TaskActions.UNSAVED to stringResource(R.string.task_fail_unsynced),
        TaskActions.STALE to stringResource(R.string.task_fail_stale),
        TaskActions.OLD_SERVER to stringResource(R.string.task_fail_old_server),
        "forbidden" to stringResource(R.string.task_fail_forbidden),
    ),
    cannotSee = stringResource(R.string.task_fail_cannot_see),
)

/**
 * The team's tasks as a screen has them, the map or their list, and what is
 * being done with one: everything through the task actions (ADR 0010). What
 * was typed stays until it has gone: a dialog closes once its action is done.
 */
internal class TaskDesk(private val graph: AppGraph, private val context: Context, private val scope: CoroutineScope, private val texts: () -> TaskTexts, private val offlineGiving: () -> String, private val noPeople: () -> String) {
    /** The tasks as task.list gives them; null before the first time. */
    var list by mutableStateOf<JsonObject?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)

    /** The task whose card is open over the map, by id. */
    var open by mutableStateOf<String?>(null)

    /** The task being reported done, the one being cancelled, the one being changed. */
    var finishing by mutableStateOf<JsonObject?>(null)
    var cancelling by mutableStateOf<JsonObject?>(null)
    var editing by mutableStateOf<JsonObject?>(null)

    /** A task being given: where. */
    var giving: TaskPlace?
        get() = place
        set(value) {
            place = value
            givingId = UUID.randomUUID().toString()
        }
    private var place by mutableStateOf<TaskPlace?>(null)

    // The id the task being given will have: sent again after an answer that was lost, it is the same task, not a second one.
    private var givingId = ""

    /** The team's members to give it to, once listed. */
    var people by mutableStateOf<List<JsonObject>?>(null)
        private set

    /** Why the task in the dialog did not go; said there, with what was typed still in it. */
    var refused by mutableStateOf<String?>(null)

    /** A photo of a report shown whole. */
    var viewing by mutableStateOf<JsonObject?>(null)

    val tasks: List<JsonObject> get() = (list?.get("tasks") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val news: List<JsonObject> get() = (list?.get("news") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.let { ids -> tasks.filter { it.text("id") in ids } }
    val canAssign: Boolean get() = list?.text("can_assign") == "true"
    val offline: Boolean get() = list?.text("offline") == "true"

    fun task(id: String?): JsonObject? = tasks.firstOrNull { it.text("id") == id }

    /** Reads the tasks: what this phone has ([cached]), what changed on the server, or all of it [again]. A failure is said unless [quiet]. */
    suspend fun load(cached: Boolean = false, again: Boolean = false, quiet: Boolean = false) {
        if (!cached) busy = true
        val done = graph.invoke(TaskActions.LIST, buildJsonObject { if (cached) put("cached", true); if (again) put("again", true) })
        if (!cached) busy = false
        if (done is Outcome.Done) list = done.output.jsonObject else if (!quiet && !overtaken(done)) failure = texts().of(done)
    }

    /** What waited goes, then what changed comes: when the server answers again. */
    suspend fun catchUp(quiet: Boolean = false) {
        graph.invoke(TaskActions.FLUSH)
        load(quiet = quiet)
    }

    fun told() = scope.launch {
        graph.invoke(TaskActions.TOLD)
        load(cached = true)
    }

    // The tasks said to be seen already, each version once: one refused is not said over and over.
    private val seen = HashSet<String>()

    /** Task [t] was looked at by the user it was given to: whoever gave it sees that. */
    fun seen(t: JsonObject) {
        if (taskMine(t)?.text("step") != "sent" || t.text("cancelled") == "true" || t.text("gone") == "true") return
        if (!seen.add(t.text("id") + "@" + t.text("version"))) return
        report(t, "seen")
    }

    /** Reports [step] on [t]; [after] runs once it is kept on this phone, sent or not. */
    fun report(t: JsonObject, step: String, note: String = "", photos: List<TaskPhoto> = emptyList(), after: () -> Unit = {}) = scope.launch {
        if (step != "seen") busy = true
        val made = withContext(Dispatchers.IO) { photos.map { it to thumbnailOf(it.file, it.type) } }
        val done = graph.invoke(
            TaskActions.REPORT,
            buildJsonObject {
                put("task", t.text("id"))
                put("step", step)
                if (note.isNotBlank()) put("note", note.trim())
                if (made.isNotEmpty()) putJsonArray("files") {
                    for ((photo, thumb) in made) add(
                        buildJsonObject {
                            put("path", photo.file.path)
                            put("type", photo.type)
                            put("name", photo.file.name)
                            thumb?.let { put("thumb_path", it.path) }
                        },
                    )
                }
            },
        )
        if (step != "seen") busy = false
        withContext(Dispatchers.IO) { made.forEach { it.second?.delete() } }
        if (done is Outcome.Done) {
            // The task keeps its own copies.
            withContext(Dispatchers.IO) { photos.forEach { it.file.delete() } }
            after()
        } else if (step != "seen" && !overtaken(done)) {
            failure = texts().of(done)
        }
        load(cached = true)
    }

    /** Sends the user's report on [t] again, which the team refused. */
    fun retry(t: JsonObject) = act(TaskActions.RETRY, buildJsonObject { put("task", t.text("id")) })

    fun discard(t: JsonObject) = act(TaskActions.DISCARD, buildJsonObject { put("task", t.text("id")) })

    fun cancel(t: JsonObject, cancelled: Boolean) = act(TaskActions.CANCEL, buildJsonObject { put("task", t.text("id")); put("cancelled", cancelled) })

    private fun act(action: String, params: JsonObject) = scope.launch {
        busy = true
        val done = graph.invoke(action, params)
        busy = false
        if (done !is Outcome.Done && !overtaken(done)) failure = texts().of(done)
        load(cached = true)
    }

    /** Who there is to give a task to, asked of the server. */
    fun listPeople() = scope.launch {
        val done = graph.invoke(SyncActions.MEMBERS)
        if (done is Outcome.Done) {
            people = (done.output.jsonObject["members"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            refused = null
        } else if (!overtaken(done)) {
            refused = if ((done as? Outcome.Failed)?.code == SyncActions.OFFLINE) noPeople() else texts().of(done)
        }
    }

    /** Gives a task at [place], or changes [task] when given: closed once the server has it, else said in the dialog. */
    fun send(place: TaskPlace?, task: JsonObject?, text: String, due: Instant?, who: List<String>, after: () -> Unit) = scope.launch {
        busy = true
        refused = null
        val params = buildJsonObject {
            put("text", text.trim())
            if (task != null) {
                put("task", task.text("id"))
                put("version", (task["version"] as? JsonPrimitive)?.longOrNull ?: 0)
                put("due", due?.let { JsonPrimitive(it.toString()) } ?: JsonNull)
            } else {
                put("id", givingId)
                due?.let { put("due", it.toString()) }
                place?.geometry?.let { put("geometry", it) }
                place?.feature?.let { (layer, fid) -> putJsonObject("feature") { put("layer", layer); put("fid", fid) } }
            }
            putJsonArray("assignees") { who.forEach { add(JsonPrimitive(it)) } }
        }
        val action = if (task != null) TaskActions.UPDATE else TaskActions.CREATE
        var done = graph.invoke(action, params)
        // A feature just saved may not have gone up yet: it goes now, then the task.
        if ((done as? Outcome.Failed)?.code == TaskActions.UNKNOWN_ROW && graph.sync() is Outcome.Done) done = graph.invoke(action, params)
        busy = false
        load(cached = true)
        when {
            done is Outcome.Done -> after()
            overtaken(done) -> {}
            else -> refused = if ((done as? Outcome.Failed)?.code == ChatActions.OFFLINE) offlineGiving() else texts().of(done)
        }
    }

    /** Where file [sha] of a report is on this phone, fetched the first time; null when it cannot be had now. */
    suspend fun pathOf(sha: String): String? = (graph.invoke(ChatActions.FILE, buildJsonObject { put("sha256", sha) }) as? Outcome.Done)?.output?.jsonObject?.text("path")

    /** Shows photo [f] of a report whole. [unread] is said when it cannot be had now. */
    fun view(f: JsonObject, unread: String) = scope.launch {
        val path = pathOf(f.text("sha256").orEmpty())
        if (path == null) failure = unread else viewing = buildJsonObject { put("path", path); put("name", f.text("name").orEmpty()) }
    }

    /** What another app gave, as a photo of a report; null when it cannot be read. */
    suspend fun copied(uri: Uri): TaskPhoto? = withContext(Dispatchers.IO) { copyIn(context, uri) }?.let { (file, type) -> TaskPhoto(file, type) }
}

@Composable
internal fun rememberTaskDesk(graph: AppGraph): TaskDesk {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val texts = rememberUpdatedState(taskTexts())
    val offline = rememberUpdatedState(stringResource(R.string.task_fail_offline))
    val people = rememberUpdatedState(stringResource(R.string.task_fail_people))
    return remember { TaskDesk(graph, context, scope, { texts.value }, { offline.value }, { people.value }) }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
