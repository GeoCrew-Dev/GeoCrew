package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Landscape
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.MAX_ALONG_POINTS
import org.geocrew.storage.MAX_BUFFER_METRES
import org.geocrew.storage.RasterActions

/** The message for a failure of raster.profile, by its code. */
fun profileProblem(code: String?): Int = when (code) {
    RasterActions.UNSAVED -> R.string.sample_unsaved
    RasterActions.NOT_HEIGHTS -> R.string.contour_not_heights
    RasterActions.NOT_FOUND -> R.string.sample_missing
    RasterActions.NO_CRS -> R.string.sample_no_crs
    RasterActions.NOT_LINES -> R.string.cut_lengths_no_layers
    RasterActions.NO_LINE -> R.string.simplify_nothing
    RasterActions.TOO_MANY_POINTS -> R.string.along_too_many
    else -> R.string.profile_failed
}

/**
 * A profile along lines (the tool 沿线剖面 under 分析): a layer of lines, a
 * single-band raster such as a DEM, how many metres apart the points are, and
 * the new layer's name. Made with the action raster.profile, the distance's
 * field named in the app's language and the value's after the raster;
 * [onDone] gets the project as it is then and the new layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileDialog(graph: AppGraph, layers: List<String>, rasters: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var raster by remember { mutableStateOf(rasters.firstOrNull()) }
    var every by remember { mutableStateOf("20") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val metres = alongMetres(every)
    val name = typedName ?: stringResource(R.string.profile_name, layer.orEmpty())
    val valid = layer != null && raster != null && metres != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Landscape, null) },
        title = { Text(stringResource(R.string.tool_profile)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val l = layer ?: return@make
                    val r = raster ?: return@make
                    val m = metres ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            RasterActions.PROFILE,
                            buildJsonObject {
                                put("name", r)
                                put("layer", l)
                                put("metres", m)
                                put("new_layer", name.trim())
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = profileProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(if (running) R.string.contour_making else R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.cut_lengths_no_layers))
                if (rasters.isEmpty()) Text(stringResource(R.string.sample_no_rasters))
                if (layers.isNotEmpty()) Text(stringResource(R.string.profile_layer), style = MaterialTheme.typography.labelLarge)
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
                    value = every,
                    onValueChange = { every = it; problem = null },
                    label = { Text(stringResource(R.string.along_every)) },
                    singleLine = true,
                    isError = metres == null,
                    supportingText = { if (metres == null) Text(stringResource(R.string.along_every_wrong, MAX_BUFFER_METRES.toInt())) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { typedName = it },
                    label = { Text(stringResource(R.string.buffer_layer_name)) },
                    singleLine = true,
                    isError = name.isBlank(),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    stringResource(R.string.profile_body, raster.orEmpty(), MAX_ALONG_POINTS),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
