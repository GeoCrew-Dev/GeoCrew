package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.Alignment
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
import org.geocrew.core.project.Numbers
import org.geocrew.storage.MAX_CONTOUR_LEVELS
import org.geocrew.storage.RasterActions
import org.geocrew.storage.indexField

/** Every how many levels the dialog marks an index contour, as maps mostly do. */
const val INDEX_CONTOUR_EVERY = 5

/** The interval between contours as typed: more than 0; null for anything else. */
fun contourInterval(text: String): Double? = Numbers.double(text)?.takeIf { it > 0 && it.isFinite() }

/** The message for a failure of raster.contour, by its code. */
fun contourProblem(code: String?): Int = when (code) {
    RasterActions.TOO_MANY_CONTOURS -> R.string.contour_too_many
    RasterActions.NO_CONTOURS -> R.string.contour_none
    RasterActions.NOT_HEIGHTS -> R.string.contour_not_heights
    RasterActions.NOT_FOUND -> R.string.contour_missing
    else -> R.string.contour_failed
}

/**
 * Contours of a DEM (the tool 等高线 under 分析): the raster, the interval
 * and the new layer's name, named after the two until the user types their
 * own; the height goes into a field named 高程 (elevation). Ticked, every
 * fifth level is marked 1 in a field 计曲线 (index_contour), to style the
 * index contours thicker by; off at first. Made with the
 * action raster.contour; [onDone] gets the project as it is then and the new
 * layer's name.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContourDialog(graph: AppGraph, rasters: List<String>, onDismiss: () -> Unit, onDone: (about: JsonObject, name: String) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var raster by remember { mutableStateOf(rasters.firstOrNull()) }
    var indexed by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("10") }
    var typedName by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<Int?>(null) }
    val interval = contourInterval(typed)
    val named = stringResource(R.string.contour_name, raster.orEmpty(), interval?.let(::metresText) ?: typed.trim())
    val name = typedName ?: named
    val field = stringResource(R.string.contour_field)
    val valid = raster != null && interval != null && name.isNotBlank() && !running
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Terrain, null) },
        title = { Text(stringResource(R.string.tool_contour)) },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = valid,
                onClick = make@{
                    val r = raster ?: return@make
                    val i = interval ?: return@make
                    running = true
                    problem = null
                    scope.launch {
                        val made = graph.invoke(
                            RasterActions.CONTOUR,
                            buildJsonObject {
                                put("name", r)
                                put("interval", i)
                                put("field", field)
                                put("layer", name.trim())
                                if (indexed) put("index", INDEX_CONTOUR_EVERY)
                                put("language", AppLanguage.speaking(context))
                            },
                        )
                        running = false
                        if (made is Outcome.Done) onDone(made.output.jsonObject, name.trim()) else problem = contourProblem((made as? Outcome.Failed)?.code)
                    }
                },
            ) { Text(stringResource(if (running) R.string.contour_making else R.string.buffer_make)) }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (rasters.isEmpty()) Text(stringResource(R.string.contour_no_rasters))
                if (rasters.isNotEmpty()) Text(stringResource(R.string.contour_raster), style = MaterialTheme.typography.labelLarge)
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
                    value = typed,
                    onValueChange = { typed = it; problem = null },
                    label = { Text(stringResource(R.string.contour_interval)) },
                    singleLine = true,
                    isError = interval == null,
                    supportingText = { if (interval == null) Text(stringResource(R.string.contour_interval_wrong)) },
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
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { indexed = !indexed }) {
                    Checkbox(indexed, { indexed = it })
                    Text(stringResource(R.string.contour_index, INDEX_CONTOUR_EVERY, indexField(AppLanguage.speaking(context))))
                }
                Text(
                    stringResource(R.string.contour_body, field, MAX_CONTOUR_LEVELS.toInt()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}
