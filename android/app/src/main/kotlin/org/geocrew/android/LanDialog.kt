package org.geocrew.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * The LAN workspace on this phone (ADR 0021): starting and stopping its
 * server, and where members on the same Wi-Fi or hotspot find it.
 */
@Composable
fun LanDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by LanService.status.collectAsState()
    // Looked at again every few seconds: the hotspot or Wi-Fi may come on after the server.
    var addresses by remember { mutableStateOf(LanService.addresses()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(3000)
            addresses = LanService.addresses()
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Hub, null) },
        title = { Text(stringResource(R.string.lan_title)) },
        confirmButton = {
            when (state) {
                is LanState.Running, LanState.Starting -> TextButton(onClick = { LanService.stop(context) }) { Text(stringResource(R.string.lan_stop)) }
                else -> TextButton(onClick = { LanService.start(context) }) { Text(stringResource(R.string.lan_start)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        text = {
            Column {
                when (val s = state) {
                    LanState.Stopped -> Text(stringResource(R.string.lan_about))
                    LanState.Starting -> Text(stringResource(R.string.lan_starting))
                    is LanState.Failed -> Text(stringResource(if (s.missing) R.string.lan_missing else R.string.lan_failed), color = MaterialTheme.colorScheme.error)
                    is LanState.Running -> {
                        Text(stringResource(R.string.lan_running_here))
                        SelectionContainer {
                            Column(Modifier.padding(top = 12.dp)) {
                                if (addresses.isEmpty()) Text(stringResource(R.string.lan_no_network), color = MaterialTheme.colorScheme.error)
                                for (a in addresses) Text("https://$a:${LanService.PORT}", style = MaterialTheme.typography.titleMedium)
                                Text(stringResource(R.string.lan_key), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 12.dp))
                                Text(s.fingerprint, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Text(
                            stringResource(R.string.lan_battery),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
        },
    )
}
