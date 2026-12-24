package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import java.util.UUID
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.maps.MapService
import org.geocrew.core.project.maps.MapSource

/** A layer of a map service as basemap.service.layers lists it; [why] it cannot be shown, null when it can. */
internal data class ServiceLayer(val name: String, val title: String, val groups: List<String>, val credit: String, val why: String?, val crs: List<String>) {
    /** Whether it has all of [words] somewhere a person would look. */
    fun has(words: List<String>): Boolean = words.all { w -> title.contains(w, ignoreCase = true) || name.contains(w, ignoreCase = true) || groups.any { it.contains(w, ignoreCase = true) } }
}

internal fun listedServiceLayers(output: JsonObject): List<ServiceLayer> = (output["layers"] as? JsonArray).orEmpty().mapNotNull { l ->
    val o = l as? JsonObject ?: return@mapNotNull null
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    fun texts(key: String) = (o[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    ServiceLayer(text("name") ?: return@mapNotNull null, text("title").orEmpty(), texts("groups"), text("credit").orEmpty(), if ((o["shown"] as? JsonPrimitive)?.booleanOrNull == true) null else text("why").orEmpty(), texts("crs"))
}

/** Why a service was not read, or a layer of it not added, in the user's words. */
@Composable
private fun serviceFailures(): Map<String, String> = mapOf(
    MapSourceActions.NOT_HTTPS to stringResource(R.string.own_map_not_https),
    MapSourceActions.KEY_REFUSED to stringResource(R.string.map_service_key),
    MapSourceActions.NO_CONNECTION to stringResource(R.string.map_service_no_connection),
    MapSourceActions.NO_ANSWER to stringResource(R.string.map_service_error),
    MapSourceActions.NOT_A_SERVICE to stringResource(R.string.map_service_not_one),
    MapSourceActions.REFUSED to stringResource(R.string.map_service_refused),
    MapSourceActions.BROKEN to stringResource(R.string.map_service_broken),
    MapSourceActions.EMPTY to stringResource(R.string.map_service_empty),
    MapSourceActions.NOT_SHOWN to stringResource(R.string.map_service_not_shown),
    MapSourceActions.NOT_KEPT to stringResource(R.string.map_source_not_kept),
)

/**
 * Adds a layer of a WMTS or WMS server: its address is typed, what it offers
 * is read, and one of its layers picked and named. [onAdded] gets the map's kind.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MapServicePage(graph: AppGraph, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val reasons = serviceFailures()
    val failures = failures()
    val keyboard = LocalSoftwareKeyboardController.current
    val id = remember { UUID.randomUUID().toString() }
    var address by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }
    var reading by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    // What was read, and the address it was read at, its key taken out.
    var layers by remember { mutableStateOf<List<ServiceLayer>?>(null) }
    var service by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var more by remember { mutableStateOf(false) }
    var find by remember { mutableStateOf("") }
    var picked by remember { mutableStateOf<ServiceLayer?>(null) }
    fun said(outcome: Outcome) = (outcome as? Outcome.Failed)?.code?.let(reasons::get) ?: failures.of(outcome)
    // Leaving ends the reading; keys typed for nothing are forgotten.
    DisposableEffect(Unit) {
        onDispose {
            graph.mapSourceActions.stop()
            graph.ownMaps.withdraw(id)
        }
    }
    val tidy = MapSource.tidy(address)
    val keyPlace = MapSource.keyPlaces(tidy) == 1
    fun read() {
        val (url, lifted) = MapSource.liftKeys(tidy)
        val keys = if (keyPlace) listOf(key.trim()) + lifted else lifted
        keyboard?.hide()
        failure = null
        // The key typed now is not that of the service read before: its layers go with it.
        layers = null
        title = ""
        picked = null
        reading = true
        scope.launch {
            try {
                if (keys.isEmpty()) graph.ownMaps.withdraw(id) else graph.ownMaps.offer(id, keys)
                val done = graph.invoke(MapSourceActions.LAYERS, buildJsonObject { put("url", url); put("id", id); put("limit", MapService.MOST_LAYERS) })
                val output = (done as? Outcome.Done)?.output as? JsonObject
                if (output == null) {
                    failure = said(done)
                } else {
                    layers = listedServiceLayers(output)
                    title = (output["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    more = (output["more"] as? JsonPrimitive)?.booleanOrNull == true
                    service = url
                    find = ""
                }
            } finally {
                reading = false
            }
        }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BarsOverSurface()
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(title.ifEmpty { stringResource(R.string.map_service_add) }, maxLines = 1) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = { HelpButton(Help.MAP_SERVICE) },
                )
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding()) {
                item(key = "address") {
                    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            address, { address = it; failure = null }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.map_service_address)) }, maxLines = 4, isError = failure != null,
                            supportingText = { Text(failure ?: stringResource(R.string.map_service_address_hint)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { if (tidy.isNotEmpty() && !reading) read() }),
                        )
                        if (keyPlace) KeyField(key, { key = it; failure = null }, stringResource(R.string.map_key), had = false, wrong = null)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Button(onClick = ::read, enabled = !reading && tidy.isNotEmpty() && (!keyPlace || key.isNotBlank())) { Text(stringResource(R.string.map_service_read)) }
                            if (reading) {
                                CircularProgressIndicator(Modifier.size(24.dp))
                                TextButton(onClick = { graph.mapSourceActions.stop() }) { Text(stringResource(R.string.map_service_stop)) }
                            }
                        }
                    }
                }
                val all = layers ?: return@LazyColumn
                item(key = "find") {
                    OutlinedTextField(
                        find, { find = it }, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), label = { Text(stringResource(R.string.map_service_find)) },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true,
                        trailingIcon = if (find.isNotEmpty()) ({ IconButton(onClick = { find = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.measure_clear)) } }) else null,
                    )
                }
                val found = all.filter { it.has(find.trim().split(Regex("""\s+""")).filter(String::isNotEmpty)) }
                if (found.isEmpty()) item(key = "none") { Text(stringResource(R.string.map_service_none_found), Modifier.padding(16.dp)) }
                // A server may give two layers one name: the place in the list tells them apart.
                itemsIndexed(found) { _, layer ->
                    val why = layer.why?.let { if (it == "format") stringResource(R.string.map_service_format) else layer.crs.joinToString("、").let { crs -> if (crs.isEmpty()) stringResource(R.string.map_service_no_grid) else stringResource(R.string.map_service_grid, crs) } }
                    ListItem(
                        headlineContent = { Text(layer.title) },
                        supportingContent = (why ?: layer.groups.joinToString(" / ").ifEmpty { null })?.let { { Text(it) } },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.fillMaxWidth().alpha(if (why == null) 1f else 0.6f).clickable(enabled = why == null) { picked = layer },
                    )
                }
                if (more) item(key = "more") { Text(stringResource(R.string.map_service_more, all.size), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        picked?.let { layer ->
            ServiceLayerDialog(layer, onDismiss = { picked = null }) { name, credit ->
                val added = graph.invoke(MapSourceActions.ADD, buildJsonObject { put("id", id); put("name", name); put("service", service); put("layer", layer.name); put("credit", credit) })
                if (added is Outcome.Done) {
                    onAdded(MapSource.PREFIX + id)
                    null
                } else {
                    said(added)
                }
            }
        }
    }
}

/** What a picked layer is called, and whom it is credited to, both as the server says them until changed; [onAdd] gives why it was not added, null when it was. */
@Composable
private fun ServiceLayerDialog(layer: ServiceLayer, onDismiss: () -> Unit, onAdd: suspend (name: String, credit: String) -> String?) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(layer.title) }
    var credit by remember { mutableStateOf(layer.credit) }
    var adding by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.map_service_add_layer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_name)) }, singleLine = true)
                OutlinedTextField(
                    credit, { credit = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.own_map_credit)) }, maxLines = 3,
                    supportingText = { Text(stringResource(R.string.own_map_credit_hint)) },
                )
                Text(failure ?: stringResource(R.string.own_map_about), style = MaterialTheme.typography.bodySmall, color = if (failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    adding = true
                    scope.launch {
                        try {
                            failure = onAdd(name.trim(), credit.trim())
                        } finally {
                            adding = false
                        }
                    }
                },
                enabled = !adding && name.isNotBlank() && credit.isNotBlank(),
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** In a dialog as big as the screen, behind the system's bars: has the status bar's icons show on the dialog's own surface. */
@Composable
internal fun BarsOverSurface() {
    val view = LocalView.current
    val light = MaterialTheme.colorScheme.surface.luminance() > 0.5f
    SideEffect { (view.parent as? DialogWindowProvider)?.window?.let { WindowCompat.getInsetsController(it, view).isAppearanceLightStatusBars = light } }
}
