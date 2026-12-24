package org.geocrew.android

import android.content.Context
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.sync.NewCode
import org.geocrew.core.sync.NewDevice
import org.geocrew.storage.SyncActions

/** That [device] signed in as the user (protocol v1 10.2): it was them, or it is signed out here and now. */
@Composable
internal fun NewDeviceDialog(graph: AppGraph, device: NewDevice, onDone: () -> Unit) {
    var busy by remember(device) { mutableStateOf(false) }
    // What came of signing it out: shown until read, a failure with the question still open.
    var out by remember(device) { mutableStateOf(false) }
    var failure by remember(device) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val sync = syncTexts()
    val at = device.at.atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(LocalConfiguration.current.locales[0]))
    val says = when (device.via) {
        NewDevice.TRANSFER_CODE -> R.string.device_added_code
        NewDevice.WEB_LOGIN -> R.string.device_added_web
        else -> R.string.device_added_any
    }
    AppDialog(
        // It is asked until answered: a tap beside it is no answer.
        onDismissRequest = {},
        icon = { Icon(Icons.Rounded.Smartphone, null) },
        title = { Text(stringResource(R.string.device_added_title)) },
        text = {
            Text(if (out) stringResource(R.string.device_out) else listOfNotNull(failure, stringResource(says, device.name, at)).joinToString("\n\n"))
        },
        confirmButton = { TextButton(onClick = onDone, enabled = !busy) { Text(stringResource(if (out) R.string.ok else R.string.device_mine)) } },
        dismissButton = {
            if (!out) {
                TextButton(onClick = {
                    scope.launch {
                        busy = true
                        val done = graph.invoke(SyncActions.SIGN_OUT_DEVICE, buildJsonObject { put("id", device.id) })
                        busy = false
                        if (done is Outcome.Done) out = true else failure = sync.of(done)
                    }
                }, enabled = !busy) { Text(stringResource(R.string.device_not_mine), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

/** That a code was made with which anyone can sign in as the user: by themselves elsewhere, or by the leader. */
@Composable
internal fun NewCodeDialog(graph: AppGraph, code: NewCode, onDone: () -> Unit) {
    val context = LocalContext.current
    var by by remember(code) { mutableStateOf<String?>(null) }
    LaunchedEffect(code) {
        val members = ((graph.invoke(SyncActions.MEMBERS) as? Outcome.Done)?.output as? JsonObject)?.get("members") as? JsonArray
        val who = members.orEmpty().filterIsInstance<JsonObject>().firstOrNull { it.text("id") == code.by }
        by = if (who == null || who.text("me") == "true") "" else who.text("nickname").orEmpty()
    }
    val name = by ?: return
    AppDialog(
        onDismissRequest = onDone,
        icon = { Icon(Icons.Rounded.Smartphone, null) },
        title = { Text(stringResource(R.string.device_code_title)) },
        text = { Text(codeWords(context, name, clock(code.until.toString()))) },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.ok)) } },
    )
}

/** Who made the code, [name] empty for the user themselves, and until when it is good. */
internal fun codeWords(context: Context, name: String, until: String): String =
    if (name.isEmpty()) context.getString(R.string.device_code_own, until) else context.getString(R.string.device_code_leader, name, until)

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
