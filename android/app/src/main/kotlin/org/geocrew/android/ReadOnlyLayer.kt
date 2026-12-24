package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.SyncActions

/** The shared layers the team deleted (id and name), each with a way to bring it back (protocol v1 5.6). */
@Composable
fun DeletedLayersDialog(layers: List<Pair<String, String>>, onDismiss: () -> Unit, onRestore: (String) -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.layer_deleted_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((id, name) in layers) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, modifier = Modifier.weight(1f))
                        TextButton(onClick = { onRestore(id) }) { Text(stringResource(R.string.layer_restore)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

/**
 * Whether shared layer [layer] is read-only for the team (ADR 0009: an
 * override on the base role, the leader's to set): read from the server, then
 * a switch to save.
 */
@Composable
fun ReadOnlyLayerDialog(graph: AppGraph, layer: String, onDismiss: () -> Unit, onFailed: (String) -> Unit) {
    var was by remember { mutableStateOf<Boolean?>(null) }
    var on by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sync = syncTexts()
    LaunchedEffect(layer) {
        when (val done = graph.invoke(SyncActions.LAYER_READ_ONLY_STATE, buildJsonObject { put("layer", layer) })) {
            is Outcome.Done -> {
                was = (done.output as? JsonObject)?.get("read_only") == JsonPrimitive(true)
                on = was == true
            }
            else -> {
                onDismiss()
                onFailed(sync.of(done))
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Lock, null) },
        title = { Text(stringResource(R.string.layer_read_only_title, layer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (was == null) {
                    CircularProgressIndicator()
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.layer_read_only_switch), modifier = Modifier.weight(1f))
                        Switch(on, { on = it }, Modifier.named(stringResource(R.string.layer_read_only_switch)), enabled = !busy)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = was != null && !busy, onClick = {
                if (on == was) {
                    onDismiss()
                    return@TextButton
                }
                scope.launch {
                    busy = true
                    val done = graph.invoke(SyncActions.LAYER_READ_ONLY, buildJsonObject { put("layer", layer); put("on", on) })
                    busy = false
                    onDismiss()
                    if (done !is Outcome.Done) onFailed(sync.of(done))
                }
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
