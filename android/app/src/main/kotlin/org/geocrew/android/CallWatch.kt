package org.geocrew.android

import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Shapes
import org.geocrew.core.sync.NewCode
import org.geocrew.core.sync.NewDevice
import org.geocrew.storage.TaskActions
import org.geocrew.storage.Workspace

/**
 * Keeps the calls of the team whose [project] is on some screen, whichever
 * it is (null when none is): follows the team while the app is in front,
 * sends what waits, says where the user is while they call for help, and
 * rings for another's; and tells of devices signed in as the user. [onWay] leads to a call's place on the map.
 */
@Composable
internal fun TeamCalls(graph: AppGraph, project: String?, onWay: (Guide) -> Unit) {
    val desk = graph.calls
    val inFront = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    // What waited when the app went off goes now, of whatever project.
    LaunchedEffect(Unit) { desk.keepTrying() }
    // The reports on tasks too, with their project closed as well, as long as the app is in front.
    LaunchedEffect(inFront) {
        while (inFront) {
            graph.invoke(TaskActions.FLUSH)
            delay(REPORTS_MS)
        }
    }
    var team by remember { mutableStateOf<String?>(null) }
    var added by remember { mutableStateOf<List<NewDevice>>(emptyList()) }
    var made by remember { mutableStateOf<List<NewCode>>(emptyList()) }
    LaunchedEffect(project) {
        desk.clear()
        team = null
        added = emptyList()
        made = emptyList()
        // The screen opens the project; this waits for it to.
        while (project != null && team == null) {
            val now = (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject
            if (now?.text("name") == project) team = now.text("id") else delay(OPENED_MS)
        }
        // Those the user said nothing to, the app put away meanwhile: asked again.
        team?.let { id -> withContext(Dispatchers.IO) { graph.newDevices.open(id) } }?.let { (devices, codes) ->
            added = devices
            made = codes
        }
    }
    LaunchedEffect(team, inFront) {
        val id = team
        if (id == null || !inFront) return@LaunchedEffect
        // A project may become a team's while it is open, and stop being one.
        while (true) {
            while (!desk.load(cached = true)) delay(LINKED_MS)
            graph.followTeam(id) { m ->
                val device = graph.newDevices.heard(id, m)
                val code = NewCode.of(m)
                withContext(Dispatchers.Main) {
                    // One after the other: a second device does not take the first from sight.
                    device?.let { if (it !in added) added = added + it }
                    code?.let { if (it !in made) made = made + it }
                    when (m.text("type")) {
                        "hello" -> {
                            desk.keepTrying()
                            desk.load()
                        }
                        "access_changed" -> desk.load()
                        // As it is now, by whatever it is told: the call is whole in each.
                        "message", "message_changed", "call_due" -> (m["message"] as? JsonObject)?.takeIf { it["call"] is JsonObject }?.let { desk.heard(it) }
                    }
                }
            }
            delay(LINKED_MS)
        }
    }

    val context = LocalContext.current
    val mine = desk.mine
    val phone by rememberPhonePosition(mine != null && mayLocate(context))
    val at = rememberUpdatedState(phone)
    LaunchedEffect(mine?.text("id")) {
        val id = mine?.text("id") ?: return@LaunchedEffect
        while (true) {
            at.value?.let { desk.move(id, it) }
            delay(if (at.value == null) 1_000 else MOVED_MS)
        }
    }

    // One at a time; the next once the user has done something about this one.
    val next = desk.next()
    LaunchedEffect(next, desk.ringing) { if (desk.ringing == null && next != null) desk.ring(next) }
    val ringing = desk.call(desk.ringing)
    // Over meanwhile: there is nothing to do about it any more.
    LaunchedEffect(desk.ringing, ringing?.text("open")) { if (desk.ringing != null && ringing?.text("open") != "true") desk.ringing = null }
    if (project != null && ringing != null && ringing.text("open") == "true") {
        CallAlarm(project, ringing, desk, onWay = { desk.ringing = null; onWay(it) })
    }
    // Only while its project is on screen: signing a device out is done in the project that is open.
    if (project != null) {
        added.firstOrNull()?.let { d ->
            NewDeviceDialog(graph, d) {
                added = added - d
                team?.let { graph.newDevices.answered(it, d) }
            }
        }
        made.firstOrNull()?.let { c ->
            NewCodeDialog(graph, c) {
                made = made - c
                team?.let { graph.newDevices.answered(it, c) }
            }
        }
    }
    desk.failure?.let { code -> FailureDialog(callFailure(code)) { desk.failure = null } }
}

/** [content], with the strip over it while there is something to say there: tapped, it opens them all. */
@Composable
internal fun UnderCallStrip(desk: CallDesk, onOpen: () -> Unit, content: @Composable () -> Unit) {
    val stripped = callsOnStrip(desk.calls).isNotEmpty() || desk.helpUnsent || desk.helpFailed != null
    Column(Modifier.fillMaxSize()) {
        CallStrip(desk, onOpen)
        // The strip stands under the status bar when it shows: the page under it needs no room for that any more.
        Box(Modifier.weight(1f).then(if (stripped) Modifier.consumeWindowInsets(WindowInsets.statusBars) else Modifier)) { content() }
    }
}

// Help called for, someone late back, a roll call that waits for the user: over whatever page is up.
@Composable
private fun CallStrip(desk: CallDesk, onOpen: () -> Unit) {
    val shown = callsOnStrip(desk.calls)
    val first = shown.firstOrNull()
    // With its project closed too, a call for help that has not gone must not look as if it had.
    val failed = desk.helpFailed
    if (first == null && !desk.helpUnsent && failed == null) return
    val help = first == null || first.text("kind") == "help"
    val colors = MaterialTheme.colorScheme
    Surface(color = if (help) colors.error else colors.tertiaryContainer, contentColor = if (help) colors.onError else colors.onTertiaryContainer, onClick = onOpen, enabled = first != null, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(first?.let(::callIcon) ?: Icons.Rounded.Sos, null)
            // What the user said they would do may still wait on this phone: whoever called does not know yet.
            val waits = first != null && first.text("by_me") != "true" && first.text("unsent") == "true"
            val line = when {
                first != null -> callLine(first) + if (waits) " · " + stringResource(R.string.call_answer_unsent) else ""
                failed != null -> stringResource(R.string.call_help_failed, callFailure(failed))
                else -> stringResource(R.string.call_help_unsent)
            }
            Text(line, style = MaterialTheme.typography.titleSmall, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (shown.size > 1) Text("+${shown.size - 1}", style = MaterialTheme.typography.titleSmall)
        }
    }
}

/** Another's call for help, or that someone is late back, over the whole screen and out loud, until something is done about it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CallAlarm(project: String, c: JsonObject, desk: CallDesk, onWay: (Guide) -> Unit) {
    val context = LocalContext.current
    val id = c.text("id").orEmpty()
    val help = c.text("kind") == "help"
    val phone by rememberPhonePosition(remember { mayLocate(context) })
    val here = phone?.let { Shapes.Xy(it.longitude, it.latitude) }
    val name = callLine(c)
    LaunchedEffect(id) { desk.told(id) }
    Ringing(id)
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(color = if (help) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiaryContainer, contentColor = if (help) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.fillMaxSize()) {
            // The words scroll when they are long; what to do about it stays in sight.
            Column(Modifier.safeDrawingPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
                    Icon(if (help) Icons.Rounded.Sos else callIcon(c), null, Modifier.size(72.dp))
                    Text(name, style = MaterialTheme.typography.headlineMedium)
                    c.text("text")?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.titleLarge) }
                    Text(clock(c.text("made")), style = MaterialTheme.typography.titleMedium)
                    metresToCall(c, here)?.let { Text(stringResource(R.string.task_distance, distanceText(it)), style = MaterialTheme.typography.titleLarge) }
                    if (help) CallAnswers(c)
                }
                val color = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                    if (help) {
                        Button(onClick = {
                            desk.answer(id, "coming")
                            val to = placeOf(c)
                            if (to == null) desk.ringing = null else onWay(Guide(project, name, to.x, to.y))
                        }, colors = color) { Text(stringResource(R.string.call_coming)) }
                        Button(onClick = { desk.answer(id, "cannot"); desk.ringing = null }, colors = color) { Text(stringResource(R.string.call_cannot)) }
                    }
                    if (!help) placeOf(c)?.let { to -> Button(onClick = { onWay(Guide(project, name, to.x, to.y)) }, colors = color) { Text(stringResource(R.string.task_go)) } }
                    Button(onClick = { desk.ringing = null }, colors = color) { Text(stringResource(R.string.call_heard)) }
                }
            }
        }
    }
}

// The phone's own alarm sound for call [id], as an alarm is heard: with the ringer off too. A minute of it, no longer.
@Composable
private fun Ringing(id: String) {
    val context = LocalContext.current
    var sound by remember { mutableStateOf<Ringtone?>(null) }
    DisposableEffect(id) {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        // Some phones have none, or do not let it be read: then the screen alone tells.
        sound = runCatching {
            RingtoneManager.getRingtone(context, uri)?.apply {
                audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                isLooping = true
                play()
            }
        }.getOrNull()
        onDispose { runCatching { sound?.stop() } }
    }
    LaunchedEffect(id) {
        delay(RING_MS)
        runCatching { sound?.stop() }
    }
}

// How long to wait before looking again whether the project shown is open, and whether it has become a team's.
private const val OPENED_MS = 300L
private const val LINKED_MS = 10_000L
private const val REPORTS_MS = 60_000L

// How often the place of one calling for help is looked at.
private const val MOVED_MS = 15_000L

private const val RING_MS = 60_000L

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
