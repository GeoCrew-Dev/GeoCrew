package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.SyncActions

/**
 * The leader's record of what members asked the team's AI (protocol v1 13.3):
 * who, when, what they said and what the AI answered, newest first, 50 at a time.
 */
@Composable
fun AiRecordDialog(graph: AppGraph, onDismiss: () -> Unit) {
    val entries = remember { mutableStateListOf<JsonObject>() }
    var more by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val sync = syncTexts()
    val context = LocalContext.current

    fun load() = scope.launch {
        busy = true
        val before = entries.lastOrNull()?.let { text(it, "id") }
        val done = withContext(Dispatchers.IO) {
            graph.invoke(SyncActions.TEAM_AI_LOGS, buildJsonObject { before?.let { put("before", it) } })
        }
        busy = false
        if (done is Outcome.Done) {
            val page = ((done.output as? JsonObject)?.get("entries") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            entries += page
            more = page.size >= 50
        } else {
            failure = sync.of(done)
        }
    }
    LaunchedEffect(Unit) { load() }

    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.ai_log_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty() && !busy && failure == null) Text(stringResource(R.string.ai_log_empty))
                for (e in entries) {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(text(e, "nickname").orEmpty() + " · " + whenText(text(e, "at")), style = MaterialTheme.typography.labelMedium)
                            asked(e)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                            answered(e) { id -> ACTION_LABELS[id]?.let(context::getString) ?: id }?.let { (said, did) ->
                                val asked = if (did.isEmpty()) null else stringResource(R.string.ai_log_did, did.joinToString("、"))
                                val line = listOfNotNull(said, asked)
                                Text(line.joinToString("\n"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                if (busy) CircularProgressIndicator()
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (more && entries.isNotEmpty() && !busy) TextButton(onClick = { load() }) { Text(stringResource(R.string.ai_log_more)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

private fun text(o: JsonObject?, key: String) = (o?.get(key) as? JsonPrimitive)?.contentOrNull

private fun whenText(at: String?): String = runCatching {
    OffsetDateTime.parse(at).atZoneSameInstant(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
}.getOrDefault(at.orEmpty())

// What the member said last: the last user message sent.
private fun asked(e: JsonObject): String? {
    val messages = ((e["request"] as? JsonObject)?.get("messages") as? JsonArray).orEmpty()
    return messages.lastOrNull { text(it as? JsonObject, "role") == "user" }?.let { text(it as JsonObject, "content") }
}

// What the AI answered: its words, and the steps it proposed by their names.
private fun answered(e: JsonObject, label: (String) -> String): Pair<String?, List<String>>? {
    val message = (((e["reply"] as? JsonObject)?.get("choices") as? JsonArray)?.firstOrNull() as? JsonObject)?.get("message") as? JsonObject ?: return null
    val calls = (message["tool_calls"] as? JsonArray).orEmpty().mapNotNull {
        text((it as? JsonObject)?.get("function") as? JsonObject, "name")?.replace("__", ".")?.let(label)
    }
    return text(message, "content")?.takeIf { it.isNotBlank() } to calls
}
