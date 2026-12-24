package org.geocrew.android

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.MapList

/** Picks which of the user's maps go into a file for teammates; [onDone] gets the file and what stayed out of it. */
@Composable
internal fun MapListDialog(graph: AppGraph, onDismiss: () -> Unit, onDone: (File, left: List<String>) -> Unit) {
    val scope = rememberCoroutineScope()
    val failures = failures()
    val reasons = mapOf(MapSourceActions.NOT_KEPT to stringResource(R.string.map_source_not_kept), MapListActions.NONE_TO_HAND_ON to stringResource(R.string.map_list_none_to_send))
    val name = stringResource(R.string.map_list_file_name)
    val all = graph.ownMaps.list
    // One whose address may have a key in it has to be ticked by hand.
    var picked by remember { mutableStateOf(all.filter { it.file == null && !MapList.suspicious(it) }.map { it.id }.toSet()) }
    var writing by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.map_list_send)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.map_list_no_keys), style = MaterialTheme.typography.bodyMedium)
                for (map in all) {
                    val here = map.file != null
                    Row(
                        Modifier.fillMaxWidth().toggleable(map.id in picked, enabled = !here, role = Role.Checkbox) { on -> picked = if (on) picked + map.id else picked - map.id }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(checked = map.id in picked, onCheckedChange = null, enabled = !here)
                        Column(Modifier.weight(1f)) {
                            Text(map.name)
                            if (here) {
                                Text(stringResource(R.string.map_list_is_file), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else if (MapList.suspicious(map)) {
                                Text(stringResource(R.string.map_list_maybe_key, map.url), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    writing = true
                    scope.launch {
                        try {
                            val done = graph.invoke(MapListActions.EXPORT, buildJsonObject { putJsonArray("ids") { picked.forEach { add(it) } }; put("name", name) })
                            val output = (done as? Outcome.Done)?.output as? JsonObject
                            if (output == null) {
                                failure = (done as? Outcome.Failed)?.code?.let(reasons::get) ?: failures.of(done)
                            } else {
                                val left = (output["left_out"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
                                onDone(File((output.getValue("path") as JsonPrimitive).content), left)
                            }
                        } finally {
                            writing = false
                        }
                    }
                },
                enabled = picked.isNotEmpty() && !writing,
            ) { Text(stringResource(R.string.map_list_write)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Adds the maps in the file at [uri], as another app gives it. */
internal suspend fun AppGraph.addMapsFrom(context: Context, uri: Uri): Outcome {
    val copy = File(context.cacheDir, "maps-${UUID.randomUUID()}.json")
    try {
        withContext(Dispatchers.IO) {
            // One that cannot be read leaves no copy, which the action then says. Of one far too big, enough to tell that it is.
            runCatching { context.contentResolver.openInputStream(uri)?.use { from -> copy.outputStream().use { to -> copyUpTo(from, to, MOST_COPIED) } } }
        }
        return invoke(MapListActions.IMPORT, buildJsonObject { put("path", copy.path) })
    } finally {
        copy.delete()
    }
}

private const val MOST_COPIED = 5L * 1024 * 1024

private fun copyUpTo(from: java.io.InputStream, to: java.io.OutputStream, most: Long) {
    val buffer = ByteArray(64 * 1024)
    var left = most
    while (left > 0) {
        val n = from.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
        if (n < 0) return
        to.write(buffer, 0, n)
        left -= n
    }
}

/** What came of [addMapsFrom], in the user's words. */
@Composable
internal fun addedMapsText(outcome: Outcome): String {
    val output = (outcome as? Outcome.Done)?.output as? JsonObject ?: return when ((outcome as? Outcome.Failed)?.code) {
        MapListActions.NOT_A_LIST -> stringResource(R.string.map_list_not_one)
        MapSourceActions.FILE_GONE -> stringResource(R.string.map_file_gone)
        MapSourceActions.NOT_KEPT -> stringResource(R.string.map_source_not_kept)
        else -> failures().of(outcome)
    }
    fun number(key: String) = (output[key] as? JsonPrimitive)?.intOrNull ?: 0
    fun names(key: String) = (output[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val added = names("added").size
    val need = names("need_key").size
    return listOfNotNull(
        if (added > 0) pluralStringResource(R.plurals.map_list_added, added, added) else stringResource(R.string.map_list_added_none),
        number("already").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.map_list_already, it, it) },
        number("broken").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.map_list_broken, it, it) },
        need.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.map_list_need_key, it, it) },
    ).joinToString("\n\n")
}
