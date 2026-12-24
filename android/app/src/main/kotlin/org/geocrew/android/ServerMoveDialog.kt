package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.ServerMove
import org.geocrew.storage.SyncActions

/**
 * The team's server is at another address: the new one asked for, tried, and
 * taken once the server there turns out to be the team's. One that shows
 * another key than [fingerprint] is checked with the leader first (ADR 0014).
 */
@Composable
internal fun ServerMoveDialog(graph: AppGraph, now: String, fingerprint: String?, onDismiss: () -> Unit, onMoved: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val sync = syncTexts()
    var typed by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var wrong by rememberSaveable { mutableStateOf<String?>(null) }
    var toCheck by remember { mutableStateOf<String?>(null) }
    fun go(pin: String?) = scope.launch {
        busy = true
        wrong = null
        val server = address(typed)
        val done = graph.invoke(ServerMove.MOVE, buildJsonObject { put("server", server); pin?.let { put("pin", it) } })
        val code = (done as? Outcome.Failed)?.code
        if (done is Outcome.Done) {
            busy = false
            onMoved()
            return@launch
        }
        if (pin == null && (code == SyncActions.KEY_CHANGED || code == SyncActions.UNTRUSTED)) {
            val key = (graph.invoke(SyncActions.KEY, buildJsonObject { put("server", server) }) as? Outcome.Done)?.output as? JsonObject
            toCheck = (key?.get("fingerprint") as? JsonPrimitive)?.contentOrNull
        }
        busy = false
        if (toCheck == null) wrong = when (code) {
            SyncActions.OFFLINE -> context.getString(R.string.team_server_moved_offline)
            ServerMove.NOT_THE_TEAM -> context.getString(R.string.team_server_moved_other)
            ServerMove.NO_GEOCREW -> context.getString(R.string.team_server_moved_not_geocrew)
            else -> sync.of(done)
        }
    }
    val key = toCheck
    if (key != null) {
        if (fingerprint == null) KeyDialog(key, onDismiss = { toCheck = null }, onConfirm = { toCheck = null; go(key) })
        else KeyChangedDialog(fingerprint, key, onDismiss = { toCheck = null }, onConfirm = { toCheck = null; go(key) })
        return
    }
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        icon = { Icon(Icons.Rounded.Dns, null) },
        title = { TitleWithHelp(stringResource(R.string.team_server_moved_title), Help.SERVER_MOVED) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.team_server_moved_body))
                Text(now, style = MaterialTheme.typography.bodySmall)
                ServerField(typed) { typed = it; wrong = null }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                wrong?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && usable(typed) && address(typed).trimEnd('/') != now.trimEnd('/'), onClick = { go(null) }) { Text(stringResource(R.string.team_server_moved_action)) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
