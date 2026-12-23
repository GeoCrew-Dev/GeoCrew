package org.geocrew.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.SyncActions

/**
 * Signing in on a computer (protocol v1 12.1): the code the team's web page
 * shows, then which computer it is, then the user's yes. The computer then
 * acts as this member, a device of theirs that can be revoked. [code0] is
 * the code from the page's QR code, when it was scanned.
 */
@Composable
fun WebLoginDialog(graph: AppGraph, code0: String = "", onDismiss: () -> Unit) {
    var code by remember { mutableStateOf(code0) }
    var device by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sync = syncTexts()
    val badCode = stringResource(R.string.web_login_bad_code)
    // A server without web login answers the route with not_found: it does not have it, the code may be right.
    fun failed(o: Outcome) = when ((o as? Outcome.Failed)?.code) {
        SyncActions.BAD_CODE -> badCode
        "not_found" -> sync.of(Outcome.Failed(SyncActions.UNSUPPORTED, ""))
        else -> sync.of(o)
    }
    val typed = code.filter { it.isLetterOrDigit() }.uppercase()

    fun run(action: String, then: (String) -> Unit) = scope.launch {
        busy = true
        failure = null
        val o = graph.invoke(action, buildJsonObject { put("code", typed) })
        busy = false
        if (o is Outcome.Done) then((o.output.jsonObject["device"] as? JsonPrimitive)?.contentOrNull.orEmpty()) else failure = failed(o)
    }

    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.Computer, null) },
        title = { Text(stringResource(R.string.web_login_title)) },
        confirmButton = {
            when {
                done != null -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                device != null -> TextButton(enabled = !busy, onClick = { run(SyncActions.WEB_LOGIN) { done = it } }) { Text(stringResource(R.string.web_login_allow)) }
                else -> TextButton(enabled = !busy && typed.length == 8, onClick = { run(SyncActions.WEB_LOGIN_DEVICE) { device = it } }) { Text(stringResource(R.string.web_login_next)) }
            }
        },
        dismissButton = if (done == null) ({ TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }) else null,
        text = {
            Column {
                when {
                    done != null -> Text(stringResource(R.string.web_login_done, done.orEmpty()))
                    device != null -> {
                        Text(stringResource(R.string.web_login_confirm, device.orEmpty()))
                        Text(
                            stringResource(R.string.web_login_warning),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    else -> {
                        Text(stringResource(R.string.web_login_how))
                        OutlinedTextField(
                            code, { code = it.take(12) },
                            label = { Text(stringResource(R.string.web_login_code)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                            modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                        )
                    }
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            }
        },
    )
}
