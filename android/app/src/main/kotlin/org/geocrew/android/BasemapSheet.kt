package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Satellite
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.maps.MapSource

/**
 * Which map shows under the layers: Tianditu's imagery, vector map or terrain, or one the user added, which are
 * added and taken off here too (ADR 0015).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BasemapSheet(graph: AppGraph, chosen: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val own = graph.ownMaps
    val scope = rememberCoroutineScope()
    val failures = failures()
    var adding by remember { mutableStateOf(false) }
    var addingMapTiler by remember { mutableStateOf(false) }
    var addingFile by remember { mutableStateOf(false) }
    var addingService by remember { mutableStateOf(false) }
    var changingKey by remember { mutableStateOf<MapSource?>(null) }
    var removing by remember { mutableStateOf<MapSource?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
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
                    trailingContent = { RadioButton(selected = kind == chosen, onClick = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().clickable { onPick(kind) },
                )
            }
            for (map in own.list) {
                ListItem(
                    headlineContent = { Text(map.name) },
                    leadingContent = { Icon(if (map.file != null) Icons.Rounded.SdStorage else Icons.Rounded.Public, null) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (map.keyed) IconButton(onClick = { changingKey = map }) { Icon(Icons.Rounded.Key, stringResource(R.string.map_key_change)) }
                            IconButton(onClick = { removing = map }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                            RadioButton(selected = map.kind == chosen, onClick = null)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().clickable { onPick(map.kind) },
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
                        if (removed !is Outcome.Done) failure = failures.of(removed)
                    }
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
