package org.geocrew.android

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.sync.MAX_TASK_FILES
import org.geocrew.core.sync.MAX_TASK_TEXT

// A task as the list and the map show it, and what is asked for it: reporting it done, giving or changing one.

/** What a task's card can do besides what its [TaskDesk] does. */
internal class TaskWays(val onGo: (JsonObject) -> Unit, val onShow: ((JsonObject) -> Unit)?)

/** How far away the place of a task is, in metres, when both are known. */
internal typealias TaskAway = (JsonObject) -> Double?

@Composable
internal fun shownTime(text: String?): String = text?.let { shownDateTime("datetime", it, LocalConfiguration.current.locales[0]) }.orEmpty()

private fun stepLabel(step: String?): Int = when (step) {
    "sent" -> R.string.task_step_sent
    "doing" -> R.string.task_step_doing
    "done" -> R.string.task_step_done
    else -> R.string.task_step_seen
}

/** Whether the user's report on [t] waits on this phone with words or photos in it. */
internal fun reportWaits(t: JsonObject): Boolean =
    taskMine(t)?.let { it.text("waiting") == "true" && (!it.text("note").isNullOrEmpty() || !(it["files"] as? JsonArray).isNullOrEmpty()) } == true

// Why a report did not go, by the server's code.
private fun failedLabel(code: String?): Int = when (code) {
    "not_found" -> R.string.task_failed_gone
    "too_large" -> R.string.task_failed_large
    "archived" -> R.string.task_failed_archived
    else -> R.string.task_failed_other
}

/** Everything about task [t], and the buttons for what the user may do with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TaskCardContent(t: JsonObject, desk: TaskDesk, ways: TaskWays, away: TaskAway, now: Instant) {
    val mine = taskMine(t)
    val gone = t.text("gone") == "true"
    val cancelled = t.text("cancelled") == "true"
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val unread = stringResource(R.string.task_photo_unread)
    // What was said and photographed as done has not gone yet: only the last report counts, so taking it back drops it.
    var dropping by remember { mutableStateOf(false) }
    if (dropping) {
        AppDialog(
            onDismissRequest = { dropping = false },
            title = { Text(stringResource(R.string.task_not_done)) },
            text = { Text(stringResource(R.string.task_not_done_drops)) },
            confirmButton = { TextButton(onClick = { dropping = false; desk.report(t, "doing") }) { Text(stringResource(R.string.task_not_done)) } },
            dismissButton = { TextButton(onClick = { dropping = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(t.text("text").orEmpty(), style = MaterialTheme.typography.bodyLarge)
        val given = shownTime(t.text("at"))
        Text(
            if (t.text("by_me") == "true") stringResource(R.string.task_by_me, given) else stringResource(R.string.task_by, t.text("by_name").orEmpty().ifEmpty { stringResource(R.string.task_someone_left) }, given),
            style = MaterialTheme.typography.bodySmall,
            color = quiet,
        )
        t.text("due")?.let { due ->
            val late = taskLate(t, now)
            Text(
                stringResource(if (late) R.string.task_overdue else R.string.task_due, shownTime(due)),
                style = MaterialTheme.typography.bodyMedium,
                color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        }
        if (cancelled) Text(stringResource(R.string.task_cancelled), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
        if (t.text("hidden") == "true") Text(stringResource(R.string.task_hidden), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        away(t)?.let { Text(stringResource(R.string.task_distance, distanceText(it)), style = MaterialTheme.typography.bodyMedium) }
        for (a in (t["assignees"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }) Assignee(a, desk, unread)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val step = mine?.text("step")
            if (mine != null && !gone && !cancelled) {
                if (step != "done") {
                    Button(onClick = { desk.finishing = t }, enabled = !desk.busy) { Text(stringResource(R.string.task_done)) }
                } else {
                    OutlinedButton(onClick = { if (reportWaits(t)) dropping = true else desk.report(t, "doing") }, enabled = !desk.busy) { Text(stringResource(R.string.task_not_done)) }
                }
            }
            if (t["geometry"] is JsonObject) {
                if (!cancelled && step != "done") OutlinedButton(onClick = { ways.onGo(t) }) { Text(stringResource(R.string.task_go)) }
                ways.onShow?.let { show -> TextButton(onClick = { show(t) }) { Text(stringResource(R.string.task_show)) } }
            }
            // Not for a task that is gone: nobody would take it.
            if (mine?.text("failed") != null && !gone) OutlinedButton(onClick = { desk.retry(t) }, enabled = !desk.busy) { Text(stringResource(R.string.rejected_retry)) }
            if (mine?.text("failed") != null) TextButton(onClick = { desk.discard(t) }, enabled = !desk.busy) { Text(stringResource(R.string.task_drop_report)) }
            if (t.text("can_edit") == "true") {
                if (cancelled) {
                    TextButton(onClick = { desk.cancel(t, false) }, enabled = !desk.busy) { Text(stringResource(R.string.task_restore)) }
                } else {
                    TextButton(onClick = { desk.refused = null; desk.editing = t }, enabled = !desk.busy) { Text(stringResource(R.string.task_edit)) }
                    TextButton(onClick = { desk.cancelling = t }, enabled = !desk.busy) { Text(stringResource(R.string.task_cancel), color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }
}

// One person a task was given to: how far they are, what they said and sent, and whether it has gone.
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Assignee(a: JsonObject, desk: TaskDesk, unread: String) {
    val name = a.text("name").orEmpty().ifEmpty { stringResource(R.string.task_someone_left) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (a.text("me") == "true") stringResource(R.string.task_someone_me, name) else name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f, fill = false))
            Text(
                stringResource(stepLabel(a.text("step"))),
                style = MaterialTheme.typography.titleSmall,
                color = if (a.text("step") == "done") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            a.text("at")?.let { Text(shownTime(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterVertically)) }
        }
        a.text("note")?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        val files = (a["files"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        if (files.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (f in files) Thumb(f.text("thumb") ?: f.text("sha256").orEmpty(), video = false, desk::pathOf) { desk.view(f, unread) }
            }
        }
        when {
            a.text("failed") != null -> Text(stringResource(failedLabel(a.text("failed"))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            a.text("worded") == "true" -> Text(stringResource(R.string.task_waiting_photos), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            a.text("waiting") == "true" -> Text(stringResource(R.string.task_waiting), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
        }
    }
}

/** The dialogs of [desk]: done, giving, changing, cancelling, a photo, and what went wrong. [handOut]: photos may go to other apps. */
@Composable
internal fun TaskDialogs(desk: TaskDesk, handOut: Boolean, onGiven: () -> Unit = {}) {
    desk.finishing?.let { t -> TaskDoneDialog(desk, t) { desk.finishing = null } }
    desk.giving?.let { place -> TaskForm(desk, place, null, onDismiss = { desk.giving = null }) { desk.giving = null; onGiven() } }
    desk.editing?.let { t -> TaskForm(desk, null, t, onDismiss = { desk.editing = null }) { desk.editing = null } }
    desk.cancelling?.let { t ->
        AppDialog(
            onDismissRequest = { desk.cancelling = null },
            title = { Text(stringResource(R.string.task_cancel_title)) },
            text = { Text(taskName(t, 60) + "\n\n" + stringResource(R.string.task_cancel_body)) },
            confirmButton = {
                TextButton(onClick = {
                    desk.cancelling = null
                    desk.cancel(t, true)
                }) { Text(stringResource(R.string.task_cancel), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { desk.cancelling = null }) { Text(stringResource(R.string.task_keep)) } },
        )
    }
    desk.viewing?.let { PhotoViewer(it, handOut = handOut) { desk.viewing = null } }
    desk.failure?.let { message -> MessageDialog(message) { desk.failure = null } }
}

/** Reports task [t] done, with a word and photos if there are any; what was put in stays when it does not work. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskDoneDialog(desk: TaskDesk, t: JsonObject, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var note by remember { mutableStateOf("") }
    val photos = remember { mutableStateListOf<TaskPhoto>() }
    var shooting by remember { mutableStateOf(false) }
    val unreadable = stringResource(R.string.task_photo_failed)
    val denied = stringResource(R.string.camera_denied)
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) shooting = true else desk.failure = denied }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_TASK_FILES)) { uris ->
        scope.launch {
            for (uri in uris) desk.copied(uri)?.let { if (photos.size < MAX_TASK_FILES) photos += it } ?: run { desk.failure = unreadable }
        }
    }
    fun leave() {
        photos.forEach { it.file.delete() }
        onDismiss()
    }
    if (shooting) {
        CameraScreen(
            onTaken = { shot ->
                shooting = false
                photos += TaskPhoto(shot.file, "image/jpeg")
            },
            onDismiss = { shooting = false },
        )
        return
    }
    AppDialog(
        // A tap beside it does not throw away what was written.
        onDismissRequest = { if (note.isBlank() && photos.isEmpty()) leave() },
        title = { Text(stringResource(R.string.task_done)) },
        twoPane = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(taskName(t, 60), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(note, { note = it.take(MAX_TASK_TEXT) }, label = { Text(stringResource(R.string.task_note)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                for ((n, p) in photos.withIndex()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.task_photo) + " " + (n + 1), modifier = Modifier.weight(1f))
                        IconButton(onClick = {
                            photos.remove(p)
                            p.file.delete()
                        }) { Icon(Icons.Rounded.Close, stringResource(R.string.task_photo_remove)) }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val room = photos.size < MAX_TASK_FILES
                    OutlinedButton(onClick = { if (mayUseCamera(context)) shooting = true else askCamera.launch(Manifest.permission.CAMERA) }, enabled = room) {
                        Icon(Icons.Rounded.PhotoCamera, null, Modifier.padding(end = 8.dp).size(18.dp))
                        Text(stringResource(R.string.task_photo_take))
                    }
                    OutlinedButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = room) {
                        Icon(Icons.Rounded.PhotoLibrary, null, Modifier.padding(end = 8.dp).size(18.dp))
                        Text(stringResource(R.string.task_photo_pick))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { desk.report(t, "done", note, photos.toList()) { onDismiss() } }, enabled = !desk.busy) { Text(stringResource(R.string.task_done)) }
        },
        dismissButton = { TextButton(onClick = ::leave, enabled = !desk.busy) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A new task at [place], or [task] to change: what to do, by when, and who. No one is picked beforehand. */
@Composable
private fun TaskForm(desk: TaskDesk, place: TaskPlace?, task: JsonObject?, onDismiss: () -> Unit, onSent: () -> Unit) {
    val before = remember { (task?.get("assignees") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject } }
    var text by remember { mutableStateOf(task?.text("text").orEmpty()) }
    var due by remember { mutableStateOf(task?.text("due")?.let { runCatching { Instant.parse(it) }.getOrNull() }) }
    val who = remember { mutableStateListOf<String>().apply { before.mapNotNullTo(this) { it.text("member") } } }
    LaunchedEffect(Unit) { desk.listPeople() }
    val people = desk.people
    AppDialog(
        onDismissRequest = { if (text.isBlank() && who.isEmpty()) onDismiss() },
        title = { Text(stringResource(if (task == null) R.string.task_give else R.string.task_edit)) },
        twoPane = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                place?.let { Text(placeText(it), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                OutlinedTextField(text, { text = it.take(MAX_TASK_TEXT) }, label = { Text(stringResource(R.string.task_what)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.task_when), style = MaterialTheme.typography.titleSmall)
                DueRow(due, clears = true) { due = it }
                Text(stringResource(R.string.task_who), style = MaterialTheme.typography.titleSmall)
                if (people == null && desk.refused == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
                // Those it was given to who have left are listed too, to be left on it or taken off.
                val listed = people.orEmpty().map { it.text("id").orEmpty() to (it.text("nickname").orEmpty() to (it.text("me") == "true")) } +
                    before.filter { b -> people.orEmpty().none { it.text("id") == b.text("member") } }.map { it.text("member").orEmpty() to (it.text("name").orEmpty().ifEmpty { stringResource(R.string.task_someone_left) } to false) }
                for ((id, about) in listed) {
                    val (name, me) = about
                    fun turn() {
                        if (!who.remove(id)) who += id
                    }
                    Row(Modifier.fillMaxWidth().clickable { turn() }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(id in who, { turn() })
                        Text(if (me) stringResource(R.string.task_someone_me, name) else name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                desk.refused?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (people == null && desk.refused != null) TextButton(onClick = { desk.listPeople() }) { Text(stringResource(R.string.task_try_again)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { desk.send(place, task, text, due, who.toList(), onSent) }, enabled = !desk.busy && text.isNotBlank() && who.isNotEmpty()) {
                Text(stringResource(if (task == null) R.string.task_send else R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !desk.busy) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The time the clock starts at for [day], at [now]: six in the evening, or when that is nearer than an hour or past, two hours on, still that day. */
internal fun usualTime(day: LocalDate, now: ZonedDateTime): LocalTime {
    val evening = LocalTime.of(18, 0)
    if (day != now.toLocalDate() || now.toLocalTime().isBefore(LocalTime.of(17, 0))) return evening
    val on = now.plusHours(2)
    return if (on.toLocalDate() == day) LocalTime.of(on.hour, on.minute / 5 * 5) else LocalTime.of(23, 55)
}

/** A moment to choose, shown and changed: a day, then a time of it. [clears]: none may be chosen too. */
@Composable
internal fun DueRow(due: Instant?, clears: Boolean, onDue: (Instant?) -> Unit) {
    val zone = ZoneId.systemDefault()
    var day by remember { mutableStateOf<LocalDate?>(null) }
    var pickingDay by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(due?.let { shownTime(it.toString()) } ?: if (clears) stringResource(R.string.task_when_none) else "", modifier = Modifier.weight(1f))
        if (due != null && clears) IconButton(onClick = { onDue(null) }) { Icon(Icons.Rounded.Close, stringResource(R.string.task_when_clear)) }
        TextButton(onClick = { pickingDay = true }) { Text(stringResource(R.string.task_when_set)) }
    }
    if (pickingDay) {
        DateDialog(due?.atZone(zone)?.toLocalDate(), onDismiss = { pickingDay = false }) {
            pickingDay = false
            day = it
        }
    }
    day?.let { d ->
        TimeDialog(due?.atZone(zone)?.toLocalTime() ?: usualTime(d, ZonedDateTime.now(zone)), onDismiss = { day = null }) { time ->
            day = null
            onDue(ZonedDateTime.of(d, time, zone).toInstant())
        }
    }
}

@Composable
private fun placeText(p: TaskPlace): String = when {
    p.feature != null -> stringResource(R.string.task_where_feature, p.name)
    p.geometry?.text("type") == "Polygon" -> stringResource(R.string.task_where_area)
    p.geometry?.text("type") == "LineString" -> stringResource(R.string.task_where_line)
    else -> stringResource(R.string.task_where_point)
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
