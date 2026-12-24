package org.geocrew.android

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * How a whole project goes out as DXF (ADR 0004): a file a layer, or one
 * drawing of them all, in one CRS. The layers' own ([layers]) are offered for
 * it, and any other; of several none is picked beforehand, and a drawing in
 * degrees is warned about. [onExport] has the drawing's CRS, null for a file
 * a layer. [near] is where the map is, for the CRSs that apply there.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DxfDialog(graph: AppGraph, layers: List<String>, near: Pair<Double, Double>?, onExport: (String?) -> Unit, onDismiss: () -> Unit) {
    val own = remember(layers) { layers.distinctBy { it.lowercase() } }
    var together by remember { mutableStateOf(false) }
    var srs by remember { mutableStateOf(own.singleOrNull()) }
    var picking by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf<String?>(null) }
    var degrees by remember { mutableStateOf(false) }
    LaunchedEffect(srs) {
        name = null
        degrees = false
        srs?.let {
            degrees = isProjected(graph, it) == false
            name = crsNamed(crsName(graph, it))
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.dxf_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !together, onClick = { together = false }, label = { Text(stringResource(R.string.dxf_file_each)) })
                    FilterChip(selected = together, onClick = { together = true }, label = { Text(stringResource(R.string.dxf_one_file)) })
                }
                if (together) {
                    Text(stringResource(if (own.size > 1) R.string.dxf_crs_differ else R.string.dxf_crs), modifier = Modifier.padding(top = 8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (one in own + listOfNotNull(srs).filter { picked -> own.none { it.equals(picked, ignoreCase = true) } }) {
                            FilterChip(selected = one.equals(srs, ignoreCase = true), onClick = { srs = one }, label = { Text(crsShort(one)) })
                        }
                        FilterChip(selected = false, onClick = { picking = true }, label = { Text(stringResource(R.string.dxf_crs_other)) })
                    }
                    name?.let { Text(crsShown(it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    if (degrees) Text(stringResource(R.string.dxf_degrees), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onExport(srs.takeIf { together }) }, enabled = !together || srs != null) { Text(stringResource(R.string.dxf_go)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) {
        CrsPickerDialog(
            graph = graph,
            current = srs,
            near = near,
            onPick = {
                picking = false
                graph.settings.usedCrs(it)
                srs = it
            },
            onDismiss = { picking = false },
        )
    }
}

/**
 * What did not go into an export, from project.export's [output]: features a drawing's CRS cannot take and those with no
 * position, texts longer than a Shapefile takes, and files of a GeoPackage with photos the phone has not got or that are too big; null when all went.
 */
internal fun leftOutOf(context: Context, output: JsonObject): String? = listOf(
    R.plurals.dxf_not_in_crs to "not_in_crs",
    R.plurals.dxf_no_position to "no_position",
    R.plurals.export_cut_short to "cut_short",
    R.plurals.export_files_missing to "files_missing",
    R.plurals.export_files_too_big to "files_too_big",
)
    .mapNotNull { (text, key) ->
        val n = (output[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        if (n > 0) context.resources.getQuantityString(text, n, n) else null
    }
    .joinToString("\n").ifEmpty { null }
