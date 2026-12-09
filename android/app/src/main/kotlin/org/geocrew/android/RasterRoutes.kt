package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.MAX_ZONE_PIXELS
import org.geocrew.storage.RasterActions

/** The message for a failure of raster.route, by its code. */
fun routeProblem(code: String?): Int = when (code) {
    RasterActions.UNSAVED -> R.string.sample_unsaved
    RasterActions.NOT_HEIGHTS -> R.string.contour_not_heights
    RasterActions.NOT_FOUND -> R.string.sample_missing
    RasterActions.NO_CRS -> R.string.sample_no_crs
    RasterActions.NOT_POINTS -> R.string.sample_no_points
    RasterActions.TOO_FEW_POINTS -> R.string.route_too_few
    RasterActions.OFF_RASTER -> R.string.route_off_raster
    RasterActions.TOO_MANY_PIXELS -> R.string.route_too_many
    RasterActions.NO_ROUTE -> R.string.route_none
    else -> R.string.route_failed
}

/**
 * The quickest way on foot between points (the tool 最省时路线 under 分析):
 * a layer of points, a single-band raster of heights such as a DEM, and the
 * new layer's name. Made with the action raster.route, the fields named in
 * the app's language; [onDone] gets the project as it is then and the new
 * layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RouteDialog(graph: AppGraph, layers: List<String>, rasters: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var raster by remember { mutableStateOf(rasters.firstOrNull()) }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val name = typedName ?: stringResource(R.string.route_name, layer.orEmpty())
    val valid = layer != null && raster != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.AltRoute, null) },
        title = { Text(stringResource(R.string.tool_route)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val r = raster ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            RasterActions.ROUTE,
                            buildJsonObject {
                                put("name", r)
                                put("layer", l)
                                put("new_layer", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = routeProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(if (running) R.string.contour_making else R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.sample_no_points))
                if (rasters.isEmpty()) Text(stringResource(R.string.sample_no_rasters))
                if (layers.isNotEmpty()) Text(stringResource(R.string.sample_layer), style = MaterialTheme.typography.labelLarge)
                if (layers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in layers) {
                        FilterChip(
                            selected = l == layer,
                            onClick = { layer = l; problem = null },
                            label = { Text(l, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                if (rasters.isNotEmpty()) Text(stringResource(R.string.sample_raster), style = MaterialTheme.typography.labelLarge)
                if (rasters.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (r in rasters) {
                        FilterChip(
                            selected = r == raster,
                            onClick = { raster = r; problem = null },
                            label = { Text(r, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { typedName = it },
                    label = { Text(stringResource(R.string.buffer_layer_name)) },
                    singleLine = true,
                    isError = name.isBlank(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.route_body, raster.orEmpty(), MAX_ZONE_PIXELS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
