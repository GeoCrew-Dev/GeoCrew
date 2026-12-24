package org.geocrew.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.sample.FirstStep
import org.geocrew.storage.Workspace

// Each step: what it is, and which button to press for it.
private val STEPS = mapOf(
    FirstStep.POINT to (R.string.first_point to R.string.first_point_how),
    FirstStep.PHOTO to (R.string.first_photo to R.string.first_photo_how),
    FirstStep.LINE to (R.string.first_line to R.string.first_line_how),
    FirstStep.TABLE to (R.string.first_table to R.string.first_table_how),
    FirstStep.EXPORT to (R.string.first_export to R.string.first_export_how),
)

/**
 * On the sample project's map, how many of the first things to try were tried; tapped, the list of them ([FirstSteps]),
 * where the sample can be deleted too: [onGone] then. Nothing on any other project's map.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FirstStepsOnMap(graph: AppGraph, project: String, modifier: Modifier = Modifier, onGone: () -> Unit) {
    val steps = graph.firstSteps
    if (steps.project != project) return
    var open by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    // The first time, without being asked for.
    LaunchedEffect(steps.shownOnce) {
        if (!steps.shownOnce) {
            open = true
            steps.shown()
        }
    }
    Surface(
        onClick = { open = true },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shadowElevation = 3.dp,
        modifier = modifier,
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Checklist, null, Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.first_count, steps.done.size, FirstStep.entries.size), style = MaterialTheme.typography.labelLarge)
        }
    }
    if (open) {
        ModalBottomSheet(onDismissRequest = { open = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.first_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
                Text(
                    stringResource(if (steps.done.size == FirstStep.entries.size) R.string.first_all_done else R.string.first_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                for (step in FirstStep.entries) {
                    val (what, how) = STEPS.getValue(step)
                    val done = step in steps.done
                    ListItem(
                        headlineContent = { Text(stringResource(what)) },
                        supportingContent = { Text(stringResource(how)) },
                        leadingContent = { Checkbox(checked = done, onCheckedChange = null) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth().toggleable(done, role = Role.Checkbox) { steps.tick(step, it) },
                    )
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    TextButton(onClick = { open = false; deleting = true }) { Text(stringResource(R.string.first_delete), color = MaterialTheme.colorScheme.error) }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
    if (deleting) DeleteSample(graph, onDismiss = { deleting = false }, onGone = onGone)
}

// The sample goes with all that was tried in it, unless it was shared with a team: that is left first.
@Composable
private fun DeleteSample(graph: AppGraph, onDismiss: () -> Unit, onGone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val said = failures()
    val inTeam = stringResource(R.string.first_delete_in_team)
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.first_delete_title)) },
        text = {
            when {
                busy -> CircularProgressIndicator()
                else -> Text(failure ?: stringResource(R.string.first_delete_body), color = if (failure != null) MaterialTheme.colorScheme.error else Color.Unspecified)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && failure == null, onClick = {
                scope.launch {
                    busy = true
                    val about = (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject
                    if ((about?.get("linked") as? JsonPrimitive)?.contentOrNull == "true") {
                        busy = false
                        failure = inTeam
                        return@launch
                    }
                    graph.invoke(Editing.DISCARD_ALL)
                    val closed = graph.invoke(Workspace.CLOSE)
                    val gone = if (closed is Outcome.Done) removeSample(graph) else closed
                    busy = false
                    if (gone is Outcome.Done) onGone() else failure = said.of(gone)
                }
            }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The sample being made ([made] gets its name): it takes some seconds; what went wrong is said here, and [onDismiss] puts it away. */
@Composable
fun MakeSampleDialog(graph: AppGraph, onDismiss: () -> Unit, made: (String) -> Unit) {
    val context = LocalContext.current
    var failure by remember { mutableStateOf<String?>(null) }
    val said = failures()
    LaunchedEffect(Unit) {
        when (val done = makeSample(graph, context)) {
            is Outcome.Done -> made((done.output as JsonPrimitive).content)
            else -> failure = said.of(done)
        }
    }
    AppDialog(
        onDismissRequest = { if (failure != null) onDismiss() },
        title = { Text(stringResource(R.string.first_sample)) },
        text = {
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) } ?: Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Spacer(Modifier.width(16.dp))
                Text(stringResource(R.string.first_making))
            }
        },
        confirmButton = { if (failure != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } },
    )
}
