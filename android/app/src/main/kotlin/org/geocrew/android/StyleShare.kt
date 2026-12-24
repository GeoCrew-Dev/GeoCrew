package org.geocrew.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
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
import org.geocrew.storage.Projects
import org.geocrew.storage.StyleActions

/** What can be done with a layer's style besides changing it. */
private enum class StyleUse(val label: Int) { COPY(R.string.style_use_copy), SAVE(R.string.style_use_save), FILE(R.string.style_use_file) }

/** What was left out of a style that went to [layer]: by [what] (a [StyleActions] code), the field's [name] and how many. */
internal data class LostStyle(val layer: String, val what: String, val name: String, val count: Int)

/** What [output], of layer.style.copy or layer.style.use, says was left out. */
internal fun lostStyles(output: JsonObject?): List<LostStyle> = (output?.get("layers") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.flatMap { l ->
    fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
    (l["lost"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.map { LostStyle(l.text("layer"), it.text("what"), it.text("name"), (it["count"] as? JsonPrimitive)?.intOrNull ?: 0) }
}

/** A file with a style in it: its name, and the layer it was made on. */
private class KeptStyle(val path: String, val layer: String)

@Composable
private fun lostText(lost: LostStyle): String = when (lost.what) {
    "field" -> stringResource(R.string.style_lost_field, lost.layer, lost.name)
    "not_numbers" -> stringResource(R.string.style_lost_numbers, lost.layer, lost.name)
    "values" -> stringResource(R.string.style_lost_values, lost.layer, lost.name)
    "rules" -> pluralStringResource(R.plurals.style_lost_rules, lost.count, lost.layer, lost.count)
    "label" -> stringResource(R.string.style_lost_label, lost.layer, lost.name)
    else -> stringResource(R.string.style_lost_words, lost.layer)
}

/**
 * The style of [layer] on other layers (ADR 0006): copied to some of
 * [others], the project's; kept in a file; or taken from one, in place of the
 * one it has. What a layer cannot take of a style is said afterwards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StyleShareDialog(graph: AppGraph, project: String, layer: String, others: List<LayerInfo>, onChanged: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val language = AppLanguage.speaking(context)
    var use by remember { mutableStateOf(if (others.isEmpty()) StyleUse.SAVE else StyleUse.COPY) }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var files by remember { mutableStateOf<List<KeptStyle>?>(null) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    // What went where, once done: how many layers, and what was left out; or the file it is in.
    var done by remember { mutableStateOf<Pair<Int, List<LostStyle>>?>(null) }
    var saved by remember { mutableStateOf<File?>(null) }
    val exportable = graph.exportable(project)
    val failures = failures()
    val words = mapOf(
        StyleActions.NOT_STYLE to stringResource(R.string.style_not_style), StyleActions.NEWER to stringResource(R.string.style_newer), StyleActions.NO_FILE to stringResource(R.string.style_no_file),
    )
    val unread = stringResource(R.string.style_unread)

    fun invoke(action: String, params: JsonObject, then: (JsonObject) -> Unit) = scope.launch {
        busy = true
        problem = null
        val outcome = graph.invoke(action, params)
        busy = false
        if (outcome is Outcome.Done) then(outcome.output as? JsonObject ?: JsonObject(emptyMap())) else problem = (outcome as? Outcome.Failed)?.code?.let(words::get) ?: failures.of(outcome)
    }

    fun put(action: String, params: JsonObject) = invoke(action, params) {
        done = ((it["layers"] as? JsonArray)?.size ?: 0) to lostStyles(it)
        onChanged()
    }

    fun useFile(path: String) = put(StyleActions.USE, buildJsonObject { put("layer", layer); put("path", path) })

    // One from anywhere on the phone, sent by a teammate say: it is copied in first, as every file from outside is.
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val got = withContext(Dispatchers.IO) { receive(context, listOf(uri), File(graph.root, Projects.IMPORTS)) }.files.singleOrNull()
            if (got == null) problem = unread else useFile(got.path)
        }
    }
    LaunchedEffect(use) {
        if (use != StyleUse.FILE || files != null) return@LaunchedEffect
        val listed = (graph.invoke(StyleActions.FILES, JsonObject(emptyMap())) as? Outcome.Done)?.output as? JsonObject
        files = (listed?.get("files") as? JsonArray).orEmpty().mapNotNull { f ->
            fun text(key: String) = ((f as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
            KeptStyle(text("path") ?: return@mapNotNull null, text("layer").orEmpty())
        }
    }

    val now = done
    val file = saved
    val shareTitle = stringResource(R.string.share_title)
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.style_use_title, layer)) },
        confirmButton = {
            when {
                file != null -> TextButton(onClick = { onDismiss(); share(context, file, shareTitle) }) { Text(stringResource(R.string.share)) }
                now != null -> TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
                use == StyleUse.COPY -> TextButton(enabled = !busy && picked.isNotEmpty(), onClick = {
                    put(StyleActions.COPY, buildJsonObject { put("layer", layer); putJsonArray("to") { others.map { it.name }.filter { it in picked }.forEach { add(it) } } })
                }) { Text(stringResource(R.string.style_copy_do)) }
                use == StyleUse.SAVE -> TextButton(enabled = !busy && exportable, onClick = {
                    invoke(StyleActions.SAVE, buildJsonObject { put("layer", layer); put("language", language) }) { saved = (it["path"] as? JsonPrimitive)?.contentOrNull?.let(::File) }
                }) { Text(stringResource(R.string.style_save_do)) }
                else -> TextButton(enabled = !busy && chosen != null, onClick = { chosen?.let(::useFile) }) { Text(stringResource(R.string.style_file_do)) }
            }
        },
        dismissButton = {
            if (file != null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) } else if (now == null) TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (file != null) {
                Text(exportedText(file.path, null))
                return@Column
            }
            if (now != null) {
                Text(pluralStringResource(R.plurals.style_copied, now.first, now.first))
                for (lost in now.second) Text(lostText(lost), color = MaterialTheme.colorScheme.error)
                return@Column
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (u in StyleUse.entries) FilterChip(selected = use == u, enabled = !busy, onClick = { use = u; problem = null }, label = { Text(stringResource(u.label)) })
            }
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            when (use) {
                StyleUse.COPY -> {
                    Text(stringResource(if (others.isEmpty()) R.string.style_copy_none else R.string.style_copy_to))
                    Column {
                        for (other in others) {
                            val on = other.name in picked
                            Row(
                                Modifier.fillMaxWidth().toggleable(on, enabled = !busy, role = Role.Checkbox) { picked = if (it) picked + other.name else picked - other.name }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Checkbox(checked = on, onCheckedChange = null)
                                LegendSwatch(other.geometry, listOf(other.color), visible = true, other.style.drawnFor(null))
                                Text(other.name, Modifier.weight(1f))
                            }
                        }
                    }
                }
                StyleUse.SAVE -> Text(stringResource(if (exportable) R.string.style_save_hint else R.string.failure_online_project), color = if (exportable) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                StyleUse.FILE -> {
                    val kept = files
                    if (kept != null) Text(stringResource(if (kept.isEmpty()) R.string.style_file_none else R.string.style_file_which))
                    Column {
                        for (f in kept.orEmpty()) {
                            Row(
                                Modifier.fillMaxWidth().selectable(chosen == f.path, enabled = !busy, role = Role.RadioButton) { chosen = f.path }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                RadioButton(selected = chosen == f.path, onClick = null)
                                Column(Modifier.weight(1f)) {
                                    Text(File(f.path).name)
                                    if (f.layer.isNotEmpty()) Text(stringResource(R.string.style_file_of, f.layer), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    // Whatever an app that sends files calls it: a style is known by what is in it.
                    TextButton(enabled = !busy, onClick = { pick.launch(arrayOf("*/*")) }) { Text(stringResource(R.string.style_file_other)) }
                }
            }
        }
    }
}
