package org.geocrew.android

import android.Manifest
import android.location.Location
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.Hiking
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.Shapes
import org.geocrew.core.sync.MAX_TASK_TEXT

internal fun callIcon(c: JsonObject): ImageVector = when (c.text("kind")) {
    "help" -> Icons.Rounded.Sos
    "rollcall" -> Icons.Rounded.Campaign
    else -> Icons.Rounded.Hiking
}

/**
 * Calling for help, calling the roll and reporting going out (protocol v1
 * 11.6), and those of the team that are open or just over. [onWay] leads to
 * where someone is, on the map.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CallsScreen(graph: AppGraph, project: String, onBack: () -> Unit, onWay: (Guide) -> Unit) {
    val context = LocalContext.current
    val desk = graph.calls
    var located by remember { mutableStateOf(mayLocate(context)) }
    val phone by rememberPhonePosition(located)
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { located = mayLocate(context) }
    var words by remember { mutableStateOf("") }
    var rolling by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    LaunchedEffect(project) { if (desk.list != null) desk.load() }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.call_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (desk.busy) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    HelpButton(Help.CALLS)
                },
            )
        },
    ) { padding ->
        val (open, over) = desk.calls.partition { it.text("open") == "true" }
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (desk.offline) item(key = "offline") { Text(stringResource(R.string.call_offline), color = MaterialTheme.colorScheme.error) }
            if (desk.oldServer) item(key = "old") { Text(stringResource(R.string.call_fail_old_server), color = MaterialTheme.colorScheme.error) }
            // Asked for before it is needed: help called for without it tells no one where.
            if (!located) {
                item(key = "locate") {
                    OutlinedCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(stringResource(R.string.call_help_no_permission), color = MaterialTheme.colorScheme.error)
                            Button(onClick = { askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) { Text(stringResource(R.string.call_allow_location)) }
                        }
                    }
                }
            }
            // One call for help at a time: the one under way is among those below, first.
            if (desk.mine == null) {
                item(key = "help") {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(words, { words = it.take(MAX_TASK_TEXT) }, label = { Text(stringResource(R.string.call_help_text)) }, modifier = Modifier.fillMaxWidth())
                        HoldForHelp {
                            desk.help(words, phone)
                            words = ""
                        }
                        Text(stringResource(R.string.call_help_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                }
            }
            item(key = "others") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
                    if (desk.canRoll) OutlinedButton(onClick = { rolling = true }) { IconAnd(Icons.Rounded.Campaign, stringResource(R.string.call_roll)) }
                    OutlinedButton(onClick = { leaving = true }) { IconAnd(Icons.Rounded.Hiking, stringResource(R.string.call_outing)) }
                }
            }
            if (open.isEmpty()) item(key = "none") { Text(stringResource(R.string.call_none), color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(16.dp)) }
            items(open, key = { it.text("id").orEmpty() }) { CallCard(project, it, desk, phone, onWay) }
            if (over.isNotEmpty()) item(key = "over") { Text(stringResource(R.string.call_over), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp)) }
            items(over, key = { it.text("id").orEmpty() }) { CallCard(project, it, desk, phone, onWay) }
        }
    }
    if (rolling) CallForm(outing = false, desk, onDismiss = { rolling = false }) { text, due -> desk.roll(text, due) { rolling = false } }
    if (leaving) CallForm(outing = true, desk, onDismiss = { leaving = false }) { text, due -> desk.outing(text, due, phone) { leaving = false } }
}

@Composable
private fun IconAnd(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.padding(end = 8.dp).size(18.dp))
    Text(text)
}

/** The button that calls for help once held for three seconds: a ring fills meanwhile, and letting go before calls it off. */
@Composable
private fun HoldForHelp(onHelp: () -> Unit) {
    val held = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val done by rememberUpdatedState(onHelp)
    val label = stringResource(R.string.call_help_hold)
    Box(contentAlignment = Alignment.Center) {
        CircularProgressIndicator({ held.value }, Modifier.size(200.dp), color = MaterialTheme.colorScheme.error, strokeWidth = 10.dp, gapSize = 0.dp)
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
            modifier = Modifier.size(172.dp).clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                // A screen reader's double tap and hold; a double tap alone does not call everyone out.
                onLongClick(label) {
                    done()
                    true
                }
            }.pointerInput(Unit) {
                // The finger may move, in a glove or walking: every move is taken here, so the page under it does not
                // scroll and take the touch away. Only letting go calls it off.
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false).consume()
                    val filling = scope.launch {
                        held.animateTo(1f, tween(HOLD_MS, easing = LinearEasing))
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        done()
                        held.snapTo(0f)
                    }
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        // Let go in time, nothing was sent; the ring runs back.
                        if (held.value < 1f) {
                            filling.cancel()
                            scope.launch { held.animateTo(0f, tween(200)) }
                        }
                    }
                }
            },
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, modifier = Modifier.padding(16.dp)) {
                Icon(Icons.Rounded.Sos, null, Modifier.size(56.dp))
                Text(if (held.value > 0f) stringResource(R.string.call_help_holding) else label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        }
    }
}

private const val HOLD_MS = 3_000

/** Everything about call [c], and what the user may do about it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CallCard(project: String, c: JsonObject, desk: CallDesk, phone: Location?, onWay: (Guide) -> Unit) {
    val id = c.text("id").orEmpty()
    val kind = c.text("kind")
    val open = c.text("open") == "true"
    val mine = c.text("by_me") == "true"
    val late = c.text("late") == "true"
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val alarm = MaterialTheme.colorScheme.error
    val title = when (kind) {
        "help" -> if (mine) stringResource(R.string.call_help_mine) else stringResource(R.string.call_help_by, callerOf(c))
        "rollcall" -> if (mine) stringResource(R.string.call_roll_mine) else stringResource(R.string.call_roll_by, callerOf(c))
        else -> if (mine) stringResource(R.string.call_outing_mine) else stringResource(R.string.call_outing_by, callerOf(c))
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(callIcon(c), null, tint = if (open && (kind == "help" || late)) alarm else quiet)
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Text(clock(c.text("made")), style = MaterialTheme.typography.bodyMedium, color = quiet)
            }
            c.text("text")?.takeIf { it.isNotEmpty() }?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            if (c.text("failed") != null) {
                Text(if (kind == "help" && mine) callLine(c) else stringResource(R.string.call_failed_line, callFailure(c.text("failed").orEmpty())), color = alarm)
            } else if (c.text("in_the_way") != null) {
                Text(if (kind == "help" && mine && open) callInTheWay(c.text("in_the_way")) else stringResource(R.string.call_unsent), color = alarm)
            } else if (c.text("unsent") == "true") {
                Text(stringResource(if (kind == "help" && mine && open) R.string.call_help_unsent else R.string.call_unsent), color = alarm)
            }
            if (c.text("no_room") == "true") Text(stringResource(R.string.call_no_room), color = alarm)
            c.text("due")?.let { due ->
                val by = stringResource(if (kind == "rollcall") R.string.call_roll_by_when else R.string.call_outing_until, clock(due))
                val gone = when {
                    !open || !late -> null
                    kind == "rollcall" -> stringResource(R.string.call_roll_late)
                    mine -> stringResource(R.string.call_outing_late_mine)
                    else -> stringResource(R.string.call_outing_late, callerOf(c), clock(due))
                }
                Text(by, style = MaterialTheme.typography.bodyMedium)
                gone?.let { Text(it, color = alarm) }
            }
            if (kind == "help") {
                // Without the permission no place ever comes: not said as if one did.
                if (open && mine && placeOf(c) == null) Text(stringResource(if (mayLocate(LocalContext.current)) R.string.call_help_no_place else R.string.call_help_no_permission), color = alarm)
                if (open && c.text("unsent") != "true" || c.people("answers").isNotEmpty()) Text(seenBy(c), style = MaterialTheme.typography.bodyMedium)
            }
            if (!mine) metresToCall(c, phone?.let { Shapes.Xy(it.longitude, it.latitude) })?.takeIf { open }?.let { Text(stringResource(R.string.task_distance, distanceText(it))) }
            CallAnswers(c, onWay = { a -> xy(a["place"] as? JsonObject)?.let { onWay(Guide(project, a.text("name").orEmpty(), it.x, it.y)) } })
            if (kind == "rollcall") {
                val waiting = c.people("waiting")
                val names = waiting.map { nameOf(it.text("name"), it.text("me") == "true") }.joinToString("、")
                Text(if (waiting.isEmpty()) stringResource(R.string.call_all_here) else stringResource(R.string.call_waiting, waiting.size, names), color = if (late && waiting.isNotEmpty()) alarm else MaterialTheme.colorScheme.onSurface)
            }
            c.text("ended")?.let { Text(stringResource(R.string.call_over_by, nameOf(c.text("ended_by_name"), c.text("ended_by_me") == "true"), clock(it)), style = MaterialTheme.typography.bodySmall, color = quiet) }
            if (open) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val said = c.text("my_answer")
                if (kind == "help" && !mine) {
                    if (said != "coming") Button(onClick = { desk.answer(id, "coming") }) { Text(stringResource(R.string.call_coming)) }
                    if (said != "cannot") OutlinedButton(onClick = { desk.answer(id, "cannot") }) { Text(stringResource(R.string.call_cannot)) }
                }
                if (kind == "rollcall" && !mine && said == null) {
                    Button(onClick = { desk.answer(id, "here") }) { Text(stringResource(R.string.call_here)) }
                    OutlinedButton(onClick = { desk.answer(id, "here", phone) }, enabled = phone != null) { Text(stringResource(R.string.call_here_place)) }
                }
                if (!mine) placeOf(c)?.let { to -> OutlinedButton(onClick = { onWay(Guide(project, title, to.x, to.y)) }) { Text(stringResource(R.string.task_go)) } }
                if (c.text("can_end") == "true") {
                    val end = when {
                        kind == "help" && mine -> if (c.text("unsent") == "true") R.string.call_help_drop else R.string.call_help_over
                        kind == "help" -> R.string.call_help_over_other
                        kind == "rollcall" -> R.string.call_roll_end
                        else -> if (mine) R.string.call_outing_back else R.string.call_outing_back_other
                    }
                    if (mine && kind != "rollcall") Button(onClick = { desk.end(id) }) { Text(stringResource(end)) } else TextButton(onClick = { desk.end(id) }) { Text(stringResource(end)) }
                }
            }
        }
    }
}

/** Who answered call [c], and what; [onWay] leads to the place an answer came with. */
@Composable
internal fun CallAnswers(c: JsonObject, onWay: ((JsonObject) -> Unit)? = null) {
    for (a in c.people("answers")) {
        val state = when (a.text("state")) {
            "coming" -> R.string.call_state_coming
            "cannot" -> R.string.call_state_cannot
            "here" -> R.string.call_state_here
            else -> R.string.call_state_seen
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val line = listOfNotNull(nameOf(a.text("name"), a.text("me") == "true"), stringResource(state), clock(a.text("at")), a.text("text")).joinToString(" · ")
            Text(line, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f, fill = false))
            if (onWay != null && a["place"] is JsonObject && a.text("me") != "true") TextButton(onClick = { onWay(a) }) { Text(stringResource(R.string.task_go)) }
        }
    }
}

/** What a roll call says and by when to answer, or where the user goes and when they are back. */
@Composable
private fun CallForm(outing: Boolean, desk: CallDesk, onDismiss: () -> Unit, onSend: (String, Instant) -> Unit) {
    val usual = stringResource(R.string.call_roll_default)
    var text by remember { mutableStateOf(if (outing) "" else usual) }
    // When someone is back is theirs to say: a time put there for them may go out as if they had.
    var due by remember { mutableStateOf(if (outing) null else rollDue(Instant.now())) }
    val now = rememberMinute()
    val past = due?.isAfter(now) == false
    AppDialog(
        onDismissRequest = { if (outing && text.isBlank()) onDismiss() },
        title = { Text(stringResource(if (outing) R.string.call_outing else R.string.call_roll)) },
        twoPane = true,
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it.take(MAX_TASK_TEXT) }, label = { Text(stringResource(if (outing) R.string.call_outing_where else R.string.call_roll_text)) }, modifier = Modifier.fillMaxWidth())
                Text(stringResource(if (outing) R.string.call_outing_due else R.string.call_roll_due), style = MaterialTheme.typography.titleSmall)
                DueRow(due, clears = false) { at -> at?.let { due = it } }
                // Past already, everyone's phone would ring at once.
                if (past) Text(stringResource(R.string.call_due_past), color = MaterialTheme.colorScheme.error)
                if (outing) Text(stringResource(R.string.call_outing_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(onClick = { due?.takeIf { it.isAfter(Instant.now()) }?.let { onSend(text, it) } }, enabled = !desk.busy && due != null && !past && (!outing || text.isNotBlank())) { Text(stringResource(if (outing) R.string.call_outing_send else R.string.call_roll_send)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The time a roll call starts with at [now]: half an hour on, on a whole five minutes. */
internal fun rollDue(now: Instant): Instant = Instant.ofEpochSecond((now.epochSecond + 1_800 + 299) / 300 * 300)

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
