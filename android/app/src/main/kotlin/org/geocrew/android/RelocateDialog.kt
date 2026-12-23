package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.LongWork
import org.geocrew.storage.Relocation

/**
 * Asks whether to move the projects from the app's own folder to the GeoCrew
 * folder on the phone ([Relocation]) and does it, which can be stopped; once
 * done, the app has to start anew and says so. Not while a track is recorded
 * or the phone is a team's server: starting anew would cut them off.
 */
@Composable
internal fun RelocateDialog(graph: AppGraph, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<LongWork?>(null) }
    var at by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    // Whether it was asked to stop, and will; false when it is too late for that, null when not asked.
    var stopping by remember { mutableStateOf<Boolean?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var moved by remember { mutableStateOf<Int?>(null) }
    val open by graph.tracks.track.collectAsState()
    val track = open
    val server by LanService.status.collectAsState()
    val busy = when {
        track != null -> stringResource(R.string.relocate_track, track.projectName)
        server is LanState.Running || server is LanState.Starting -> stringResource(R.string.relocate_server)
        else -> null
    }
    val failures = failures()
    val why = mapOf(
        Relocation.NO_ACCESS to stringResource(R.string.relocate_item_permission),
        Relocation.PROJECT_OPEN to stringResource(R.string.relocate_project_open),
        Relocation.NO_SPACE to stringResource(R.string.relocate_no_space),
        Relocation.NOT_WRITTEN to stringResource(R.string.relocate_not_written),
    )
    val done = moved
    AppDialog(
        onDismissRequest = { if (running == null && done == null) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = running == null && done == null, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.relocate_item)) },
        text = {
            when {
                done != null -> Text(pluralStringResource(R.plurals.relocate_done, done, done))
                running != null -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(
                        when (stopping) {
                            null -> at?.let { (i, n) -> stringResource(R.string.relocate_progress, i, n) } ?: stringResource(R.string.relocate_moving)
                            true -> stringResource(R.string.tool_stopping)
                            false -> stringResource(R.string.relocate_too_late)
                        },
                    )
                }
                else -> (busy ?: failure)?.let { Text(it, color = MaterialTheme.colorScheme.error) } ?: Text(stringResource(R.string.relocate_body))
            }
        },
        confirmButton = {
            if (done != null) {
                TextButton(onClick = graph::startAnew) { Text(stringResource(R.string.relocate_start_anew)) }
            } else if (running == null) {
                TextButton(
                    enabled = busy == null,
                    onClick = {
                        val work = LongWork { i, n -> scope.launch { at = i to n } }
                        running = work
                        at = null
                        stopping = null
                        failure = null
                        scope.launch {
                            val outcome = try {
                                withContext(LongWork.current.asContextElement(work)) { graph.invoke(Relocation.ID) }
                            } catch (_: LongWork.Stopped) {
                                null
                            }
                            running = null
                            when (outcome) {
                                null -> onDismiss()
                                is Outcome.Done -> moved = ((outcome.output as? JsonObject)?.get("moved") as? JsonPrimitive)?.intOrNull ?: 0
                                else -> failure = (outcome as? Outcome.Failed)?.code?.let(why::get) ?: failures.of(outcome)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.relocate_start)) }
            }
        },
        dismissButton = {
            val work = running
            if (done == null) {
                TextButton(enabled = work == null || stopping == null, onClick = { if (work == null) onDismiss() else stopping = work.stop() }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        },
    )
}
