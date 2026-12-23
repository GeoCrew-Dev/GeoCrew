package org.geocrew.android

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.LongWork
import org.geocrew.storage.RasterActions

/**
 * Asks whether to make the smaller copies [raster] is quick to draw from
 * zoomed out ([RasterActions.PYRAMID]), saying what file that makes and how big
 * it may get; makes them, which can be stopped, and says why when they could not be.
 * [onMade] once they are there.
 */
@Composable
internal fun PyramidDialog(graph: AppGraph, raster: RasterInfo, bytes: Long, onDismiss: () -> Unit, onMade: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<LongWork?>(null) }
    // Whether it was asked to stop, and will; false when it is too late for that, null when not asked.
    var stopping by remember { mutableStateOf<Boolean?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val failures = failures()
    val why = mapOf(
        RasterActions.NO_SPACE to stringResource(R.string.pyramid_no_space),
        RasterActions.NO_WRITING to stringResource(R.string.pyramid_no_writing),
        RasterActions.NOT_MADE to stringResource(R.string.pyramid_not_made),
        RasterActions.MAKING to stringResource(R.string.pyramid_making_already),
    )
    AppDialog(
        onDismissRequest = { if (running == null) onDismiss() },
        properties = DialogProperties(dismissOnBackPress = running == null, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.pyramid_title, raster.name)) },
        text = {
            if (running != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(
                        stringResource(
                            when (stopping) {
                                null -> R.string.pyramid_making
                                true -> R.string.tool_stopping
                                false -> R.string.tool_too_late
                            },
                        ),
                    )
                }
            } else {
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    ?: Text(stringResource(R.string.pyramid_body, raster.file.name + ".ovr", Formatter.formatFileSize(context, bytes)))
            }
        },
        confirmButton = {
            if (running == null) {
                TextButton(
                    onClick = {
                        val work = LongWork()
                        running = work
                        stopping = null
                        failure = null
                        scope.launch {
                            val outcome = try {
                                withContext(LongWork.current.asContextElement(work)) {
                                    graph.invoke(RasterActions.PYRAMID, buildJsonObject { put("name", raster.name) })
                                }
                            } catch (_: LongWork.Stopped) {
                                null
                            }
                            running = null
                            when (outcome) {
                                null -> onDismiss()
                                is Outcome.Done -> onMade()
                                else -> failure = (outcome as? Outcome.Failed)?.code?.let(why::get) ?: failures.of(outcome)
                            }
                        }
                    },
                ) { Text(stringResource(R.string.pyramid_make)) }
            }
        },
        dismissButton = {
            val work = running
            TextButton(enabled = work == null || stopping == null, onClick = { if (work == null) onDismiss() else stopping = work.stop() }) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
