package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.SyncActions

/**
 * The changes the server refused in [project] (protocol v1 4.6), kept on the
 * phone: what each was and why, to send again (once the member may) or give
 * up. A feature this phone has opens on the map.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RejectedScreen(graph: AppGraph, project: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit) {
    val scope = rememberCoroutineScope()
    var changes by remember { mutableStateOf<List<JsonObject>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val texts = FailureTexts(
        unsaved = stringResource(R.string.failure_unsaved),
        failed = failures(),
        start = stringResource(R.string.start_failed),
        sync = syncTexts(),
    )

    suspend fun load() {
        val done = graph.invoke(SyncActions.REJECTED)
        if (done !is Outcome.Done) failure = texts.of(done)
        changes = (done as? Outcome.Done)?.output?.jsonObject?.get("rejected")?.jsonArray?.mapNotNull { it as? JsonObject }.orEmpty()
    }

    LaunchedEffect(project) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            changes = emptyList()
            return@LaunchedEffect
        }
        load()
    }

    // [change], or every one, put back to be sent and sent at once: one refused again comes back to the list.
    fun retry(change: String?) = scope.launch {
        busy = true
        val queued = graph.invoke(SyncActions.RETRY, buildJsonObject { change?.let { put("change", it) } })
        val done = if (queued is Outcome.Done) graph.sync() else queued
        busy = false
        if (done !is Outcome.Done && !overtaken(done)) failure = texts.of(done)
        load()
    }

    fun discard(change: String) = scope.launch {
        busy = true
        val done = graph.invoke(SyncActions.DISCARD, buildJsonObject { put("change", change) })
        busy = false
        if (done !is Outcome.Done) failure = texts.of(done)
        load()
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.rejected_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                actions = { HelpButton(Help.REJECTED) },
            )
        },
    ) { padding ->
        val shown = changes
        when {
            shown == null || (busy && shown.isEmpty()) -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            shown.isEmpty() -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.rejected_none), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Not in the bar: beside it the title had a letter to a line, with big letters.
                item(key = "all") {
                    TextButton(onClick = { retry(null) }, enabled = !busy) { Text(stringResource(R.string.rejected_retry_all)) }
                }
                items(shown, key = { it.text("id").orEmpty() }) { c ->
                    val id = c.text("id").orEmpty()
                    val layer = c.text("layer")
                    val fid = (c["fid"] as? JsonPrimitive)?.longOrNull
                    RejectedCard(
                        c,
                        enabled = !busy,
                        onRetry = { retry(id) },
                        onDiscard = { discarding = id },
                        onShow = if (layer != null && fid != null) ({ onFeature(layer, fid) }) else null,
                    )
                }
            }
        }
    }

    discarding?.let { id ->
        AppDialog(
            onDismissRequest = { discarding = null },
            title = { Text(stringResource(R.string.rejected_discard_title)) },
            text = { Text(stringResource(R.string.rejected_discard_body)) },
            confirmButton = {
                TextButton(onClick = {
                    discarding = null
                    discard(id)
                }) { Text(stringResource(R.string.rejected_discard), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { discarding = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    failure?.let { message ->
        AppDialog(
            onDismissRequest = { failure = null },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

// One refused change: the feature (or what else it is) and what it changed, its layer and why it was refused.
@Composable
private fun RejectedCard(c: JsonObject, enabled: Boolean, onRetry: () -> Unit, onDiscard: () -> Unit, onShow: (() -> Unit)?) {
    val feature = c.text("name") ?: (c["fid"] as? JsonPrimitive)?.longOrNull?.let { "#$it" }
    val what = when (c.text("kind")) {
        "attachment" -> stringResource(R.string.attachments)
        "layer" -> stringResource(R.string.rejected_layer)
        else -> (
            listOfNotNull(
                stringResource(R.string.delete).takeIf { c.flag("deleted") },
                stringResource(R.string.conflict_location).takeIf { c.flag("geometry") },
            ) + (c["fields"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ).joinToString(stringResource(R.string.list_separator))
    }
    val why = when (c.text("reason")) {
        "forbidden" -> stringResource(R.string.sync_forbidden)
        "unknown_layer" -> stringResource(R.string.rejected_layer_gone)
        else -> stringResource(R.string.rejected_refused)
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(listOfNotNull(feature, what.ifEmpty { null }).joinToString(" · ").ifEmpty { c.text("layer").orEmpty() }) },
            supportingContent = { Text(listOfNotNull(c.text("layer"), why).joinToString(" · ")) },
            modifier = onShow?.let { Modifier.clickable(onClick = it) } ?: Modifier,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
        Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDiscard, enabled = enabled) { Text(stringResource(R.string.rejected_discard)) }
            TextButton(onClick = onRetry, enabled = enabled) { Text(stringResource(R.string.rejected_retry)) }
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.flag(key: String): Boolean = (this[key] as? JsonPrimitive)?.contentOrNull == "true"
