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
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Satellite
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * Which map shows under the layers: Tianditu's imagery, vector map or terrain, or one of the user's [own], which are
 * added and taken off here too (ADR 0015).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BasemapSheet(chosen: String, own: List<OwnMap>, onOwn: (List<OwnMap>) -> Unit, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<OwnMap?>(null) }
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
                    modifier = Modifier.fillMaxWidth().choice(kind == chosen) { onPick(kind) },
                )
            }
            for (map in own) {
                ListItem(
                    headlineContent = { Text(map.name) },
                    leadingContent = { Icon(Icons.Rounded.Public, null) },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { removing = map }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                            RadioButton(selected = map.kind == chosen, onClick = null)
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().choice(map.kind == chosen) { onPick(map.kind) },
                )
            }
            ListItem(
                headlineContent = { Text(stringResource(R.string.own_map_add)) },
                leadingContent = { Icon(Icons.Rounded.Add, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().clickable { adding = true },
            )
            Spacer(Modifier.height(16.dp))
        }
    }
    if (adding) {
        OwnMapDialog(onDismiss = { adding = false }) { map ->
            adding = false
            onOwn(own + map)
            onPick(map.kind)
        }
    }
    removing?.let { map ->
        AppDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.own_map_remove, map.name)) },
            text = { Text(stringResource(R.string.own_map_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    onOwn(own - map)
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
