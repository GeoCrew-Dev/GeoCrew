package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.SyncActions

/** The address the leader's own phone reaches its LAN server at: the same whatever Wi-Fi or hotspot address it has. */
internal val HERE = "https://127.0.0.1:${LanService.PORT}"

/**
 * The LAN workspace on this phone (ADR 0021): starting and stopping its
 * server; putting the open project on it, with this phone as the leader; and
 * the invite members on the same Wi-Fi or hotspot scan or type in.
 */
@Composable
fun LanDialog(graph: AppGraph, project: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by LanService.status.collectAsState()
    val scope = rememberCoroutineScope()
    val sync = syncTexts()
    // Looked at again every few seconds: the hotspot or Wi-Fi may come on after the server.
    var addresses by remember { mutableStateOf(LanService.addresses()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            addresses = LanService.addresses()
        }
    }
    // Where the open project syncs, and the LAN workspace's invite code once it is there.
    var status by remember { mutableStateOf<JsonObject?>(null) }
    var invite by remember { mutableStateOf<String?>(null) }
    var nickname by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val running = state as? LanState.Running
    val server = (status?.get("server") as? JsonPrimitive)?.contentOrNull
    val linked = (status?.get("linked") as? JsonPrimitive)?.contentOrNull == "true"
    val here = linked && server == HERE

    suspend fun look() {
        status = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output?.jsonObject
        val s = (status?.get("server") as? JsonPrimitive)?.contentOrNull
        if (s == HERE) {
            invite = ((graph.invoke(SyncActions.INVITE) as? Outcome.Done)?.output?.jsonObject?.get("invite_code") as? JsonPrimitive)?.contentOrNull
        }
    }
    LaunchedEffect(running) { if (running != null) look() }

    // The open project onto the server running here, this phone leading; its key is the one the server printed.
    fun share(r: LanState.Running) = scope.launch {
        busy = true
        failure = null
        val done = graph.invoke(SyncActions.SHARE, buildJsonObject {
            put("server", HERE)
            put("pin", r.fingerprint)
            put("name", project)
            put("nickname", nickname.trim())
            put("device", deviceName())
            put("type", "shared")
        })
        busy = false
        if (done is Outcome.Done) look() else failure = sync.of(done)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Hub, null) },
        title = { TitleWithHelp(stringResource(R.string.lan_title), Help.LAN) },
        confirmButton = {
            when (state) {
                is LanState.Running, LanState.Starting -> TextButton(onClick = { LanService.stop(context) }) { Text(stringResource(R.string.lan_stop)) }
                else -> TextButton(onClick = {
                    LanService.start(context)
                    // As for a track: the first time, the phone asks whether the app may run unrestricted, so the
                    // server is not stopped to save battery while the screen is off.
                    if (!unrestricted(context) && !graph.settings.batteryPrompted) {
                        graph.settings.markBatteryPrompted()
                        askUnrestricted(context)
                    }
                }) { Text(stringResource(R.string.lan_start)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (val s = state) {
                    LanState.Stopped -> Text(stringResource(R.string.lan_about))
                    LanState.Starting -> Text(stringResource(R.string.lan_starting))
                    is LanState.Failed -> Text(stringResource(if (s.missing) R.string.lan_missing else R.string.lan_failed), color = MaterialTheme.colorScheme.error)
                    is LanState.Running -> when {
                        addresses.isEmpty() -> Text(stringResource(R.string.lan_no_network), color = MaterialTheme.colorScheme.error)
                        // Members scan the code, or type the address and code and check the key.
                        here && invite != null -> {
                            Text(stringResource(R.string.lan_invite_how))
                            QrCode(inviteLink("https://${addresses.first()}:${LanService.PORT}", invite.orEmpty(), s.fingerprint), modifier = Modifier.align(Alignment.CenterHorizontally))
                            SelectionContainer {
                                Column {
                                    for (a in addresses) Text("https://$a:${LanService.PORT}", style = MaterialTheme.typography.titleMedium)
                                    Text(stringResource(R.string.lan_invite_code, invite.orEmpty()), style = MaterialTheme.typography.titleMedium)
                                    Text(stringResource(R.string.lan_key), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                                    Text(s.fingerprint, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        here -> Text(stringResource(R.string.lan_not_inviting))
                        linked -> Text(stringResource(R.string.lan_other_team))
                        status != null -> {
                            Text(stringResource(R.string.lan_share_how))
                            OutlinedTextField(
                                nickname, { nickname = it.take(32) },
                                label = { Text(stringResource(R.string.team_nickname)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Button(enabled = !busy && nickname.isNotBlank(), onClick = { share(s) }, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.lan_share))
                            }
                        }
                    }
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (running != null) {
                    Text(stringResource(R.string.lan_battery), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
    )
}
