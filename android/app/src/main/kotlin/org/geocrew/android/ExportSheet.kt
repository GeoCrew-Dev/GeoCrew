package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Architecture
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GridOn
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.TableRows
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.ExportFormat
import org.geocrew.storage.NO_SHAPES

/** A format's name in the list. */
private fun labelOf(format: ExportFormat): Int = when (format) {
    ExportFormat.GPKG -> R.string.format_gpkg
    ExportFormat.GPKG_PHOTOS -> R.string.format_gpkg_photos
    ExportFormat.SHP -> R.string.format_shp
    ExportFormat.SHP_GBK -> R.string.format_shp_gbk
    ExportFormat.KML -> R.string.format_kml
    ExportFormat.KMZ -> R.string.format_kmz
    ExportFormat.GEOJSON -> R.string.format_geojson
    ExportFormat.CSV -> R.string.format_csv
    ExportFormat.XLSX -> R.string.format_xlsx
    ExportFormat.GPX -> R.string.format_gpx
    ExportFormat.DXF -> R.string.format_dxf
}

private fun iconOf(format: ExportFormat): ImageVector = when (format) {
    ExportFormat.GPKG -> Icons.Rounded.Layers
    ExportFormat.SHP, ExportFormat.SHP_GBK -> Icons.Rounded.FolderZip
    ExportFormat.KML -> Icons.Rounded.Public
    ExportFormat.KMZ, ExportFormat.GPKG_PHOTOS -> Icons.Rounded.PhotoLibrary
    ExportFormat.GEOJSON -> Icons.Rounded.DataObject
    ExportFormat.CSV -> Icons.Rounded.TableRows
    ExportFormat.XLSX -> Icons.Rounded.GridOn
    ExportFormat.GPX -> Icons.Rounded.Route
    ExportFormat.DXF -> Icons.Rounded.Architecture
}

/**
 * The formats to export in, a button each (ADR 0004): for one layer, whose
 * [geometry] decides whether GPX can hold it, or for the whole project
 * ([geometry] null), where a format of one layer comes as a zip. When
 * [viewable], a choice above them of all or only what the map shows; the
 * format is picked with it, true for the map's part. When [filtered], it says
 * that only what a layer's filter shows goes, or a copy kept as a backup
 * would lack features unseen.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ExportSheet(
    title: String,
    geometry: String?,
    wholeProject: Boolean,
    onPick: (ExportFormat, Boolean) -> Unit,
    onDismiss: () -> Unit,
    viewable: Boolean = false,
    filtered: Boolean = false,
) {
    val kind = geometry?.uppercase().orEmpty()
    val formats = ExportFormat.entries.filter { if (geometry == NO_SHAPES) it in OF_ROWS else it != ExportFormat.GPX || wholeProject || "POINT" in kind || "LINE" in kind || kind == "GEOMETRY" }
    var inView by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                HelpButton(Help.EXPORT)
            }
            if (viewable) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 4.dp)) {
                    FilterChip(selected = !inView, onClick = { inView = false }, label = { Text(stringResource(R.string.export_all)) })
                    FilterChip(selected = inView, onClick = { inView = true }, label = { Text(stringResource(R.string.export_in_view)) })
                }
            }
            if (filtered) {
                Text(
                    stringResource(R.string.export_filtered),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            for (format in formats) {
                Surface(
                    onClick = { onPick(format, inView) },
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(iconOf(format), null)
                        Spacer(Modifier.width(16.dp))
                        Text(stringResource(labelOf(format)), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(
                            "." + if (wholeProject && !format.layers) "zip" else format.extension,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// What a table without shapes can be written as: a map format would be empty.
private val OF_ROWS = setOf(ExportFormat.CSV, ExportFormat.XLSX, ExportFormat.GPKG)
