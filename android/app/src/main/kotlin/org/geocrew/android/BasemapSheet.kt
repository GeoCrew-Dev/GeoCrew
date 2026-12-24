package org.geocrew.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Satellite
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.MapSource

/**
 * Which map shows under the layers, a tap having it take the place of those there and [onOver] putting it over them ([onGone]: one that shows was deleted): Tianditu's imagery, vector map or terrain, or one the user added, which are
 * added and taken off here too (ADR 0015).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BasemapSheet(graph: AppGraph, shown: List<BasemapInfo>, onPick: (String) -> Unit, onOver: (source: String, name: String) -> Unit, onGone: (BasemapInfo) -> Unit, onDismiss: () -> Unit) {
    val own = graph.ownMaps
    val sources = shown.map { it.source }
    val scope = rememberCoroutineScope()
    val failures = failures()
    var adding by remember { mutableStateOf(false) }
    var addingMapTiler by remember { mutableStateOf(false) }
    var addingFile by remember { mutableStateOf(false) }
    var addingService by remember { mutableStateOf(false) }
    var changingKey by remember { mutableStateOf<MapSource?>(null) }
    var removing by remember { mutableStateOf<MapSource?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf<Pair<File, List<String>>?>(null) }
    var taken by remember { mutableStateOf<Outcome?>(null) }
    val context = LocalContext.current
    val pickList = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) scope.launch { taken = graph.addMapsFrom(context, uri) } }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(stringResource(R.string.tool_basemap), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))
            for ((kind, label, icon) in listOf(
                Triple("img", R.string.basemap_kind_img, Icons.Rounded.Satellite),
                Triple("vec", R.string.basemap_kind_vec, Icons.Rounded.Map),
                Triple("ter", R.string.basemap_kind_ter, Icons.Rounded.Terrain),
            )) {
                ListItem(
                    headlineContent = { Text(stringResource(label)) },
                    leadingContent = { Icon(icon, null) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OverButton(TIANDITU + kind in sources) { onOver(TIANDITU + kind, "") }
                            RadioButton(selected = TIANDITU + kind in sources, onClick = null)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().clickable { onPick(kind) },
                )
            }
            for (map in own.list) {
                ListItem(
                    headlineContent = { Text(map.name) },
                    supportingContent = if (map.keyed && !own.hasKey(map.keyName)) ({ Text(stringResource(R.string.map_needs_key), color = MaterialTheme.colorScheme.error) }) else null,
                    leadingContent = { Icon(if (map.file != null) Icons.Rounded.SdStorage else Icons.Rounded.Public, null) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (map.keyed) IconButton(onClick = { changingKey = map }) { Icon(Icons.Rounded.Key, stringResource(R.string.map_key_change)) }
                            IconButton(onClick = { removing = map }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                            OverButton(map.kind in sources) { onOver(map.kind, map.name) }
                            RadioButton(selected = map.kind in sources, onClick = null)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().clickable { if (map.keyed && !own.hasKey(map.keyName)) changingKey = map else onPick(map.kind) },
                )
            }
            // For those that show: a map beside its places is seen on the map first.
            for (map in own.list.filter { it.kind in sources }) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.map_shifted, map.name)) },
                    supportingContent = {
                        Text(stringResource(R.string.map_shifted_about) + if (map.shifted && own.list.any { it.kind in sources && !it.shifted && it.file != null && it.raster == null }) "\n" + stringResource(R.string.map_shifted_vector) else "")
                    },
                    trailingContent = { Switch(map.shifted, onCheckedChange = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().toggleable(map.shifted, role = Role.Switch) { on ->
                        scope.launch {
                            val done = graph.invoke(MapSourceActions.SHIFTED, buildJsonObject { put("id", map.id); put("shifted", on) })
                            if (done !is Outcome.Done) failure = failures.of(done)
                        }
                    },
                )
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.map_file_add)) },
                supportingContent = { Text(stringResource(R.string.map_file_kinds)) },
                leadingContent = { Icon(Icons.Rounded.Add, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().clickable { addingFile = true },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.maptiler_add)) },
                supportingContent = { Text(stringResource(R.string.maptiler_needs_key)) },
                leadingContent = { Icon(Icons.Rounded.Add, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().clickable { addingMapTiler = true },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.map_service_add)) },
                supportingContent = { Text(stringResource(R.string.map_service_kinds)) },
                leadingContent = { Icon(Icons.Rounded.Add, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().clickable { addingService = true },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.own_map_add)) },
                supportingContent = { Text(stringResource(R.string.own_map_kinds)) },
                leadingContent = { Icon(Icons.Rounded.Add, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().clickable { adding = true },
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.map_list_take)) },
                supportingContent = { Text(stringResource(R.string.map_list_take_about)) },
                leadingContent = { Icon(Icons.Rounded.FileOpen, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                // What sends it may call it anything: a chat app says it is some bytes.
                modifier = Modifier.fillMaxWidth().clickable { pickList.launch(arrayOf("*/*")) },
            )
            if (own.list.any { it.file == null }) {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.map_list_send)) },
                    supportingContent = { Text(stringResource(R.string.map_list_send_about)) },
                    leadingContent = { Icon(Icons.Rounded.Share, null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().clickable { sending = true },
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    if (adding) {
        OwnMapDialog(onDismiss = { adding = false }) { map, keys ->
            adding = false
            scope.launch {
                when (val added = graph.addMap(map, keys)) {
                    is Outcome.Done -> onPick(map.kind)
                    else -> failure = failures.of(added)
                }
            }
        }
    }
    if (addingMapTiler) {
        MapTilerDialog(graph, onDismiss = { addingMapTiler = false }) { kind ->
            addingMapTiler = false
            onPick(kind)
        }
    }
    if (addingFile) {
        MapFileDialog(graph, onDismiss = { addingFile = false }) { kind ->
            addingFile = false
            onPick(kind)
        }
    }
    if (addingService) {
        MapServicePage(graph, onDismiss = { addingService = false }) { kind ->
            addingService = false
            onPick(kind)
        }
    }
    changingKey?.let { map -> MapKeyDialog(graph, map) { changingKey = null } }
    failure?.let { MessageDialog(it) { failure = null } }
    if (sending) {
        MapListDialog(graph, onDismiss = { sending = false }) { file, left ->
            sending = false
            sent = file to left
        }
    }
    sent?.let { (file, left) ->
        val title = stringResource(R.string.share_title)
        val stayed = if (left.isEmpty()) "" else "\n\n" + stringResource(R.string.map_list_left_out, left.joinToString(stringResource(R.string.list_separator)))
        ExportedDialog(exportedText(file.path, null) + stayed, onShare = { sent = null; share(context, file, title) }, onDismiss = { sent = null })
    }
    taken?.let { MessageDialog(addedMapsText(it)) { taken = null } }
    removing?.let { map ->
        AppDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.own_map_remove, map.name)) },
            text = { Text(stringResource(if (map.file != null) R.string.map_file_remove_body else R.string.own_map_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    scope.launch {
                        val removed = graph.invoke(MapSourceActions.REMOVE, buildJsonObject { put("id", map.id) })
                        if (removed !is Outcome.Done) failure = failures.of(removed) else shown.firstOrNull { it.source == map.kind }?.let(onGone)
                    }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

// Puts a map over those that show, for one not among them.
@Composable
private fun OverButton(there: Boolean, onClick: () -> Unit) {
    if (!there) IconButton(onClick = onClick) { Icon(Icons.Rounded.LibraryAdd, stringResource(R.string.basemap_over)) }
}
