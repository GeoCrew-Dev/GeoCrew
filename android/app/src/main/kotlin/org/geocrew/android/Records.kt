package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.ProjectFormat
import org.geocrew.storage.Crs

/** The records under a feature (ADR 0026) in one of the tables of its layer: each its fid there and its values. */
internal data class RecordTable(val name: String, val rows: List<Pair<Long, JsonObject>>)

/** The tables child.list gives in [output]. */
internal fun recordTables(output: JsonObject): List<RecordTable> = (output["tables"] as? JsonArray).orEmpty().mapNotNull { t ->
    val table = t as? JsonObject ?: return@mapNotNull null
    RecordTable(
        (table["table"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null,
        (table["rows"] as? JsonArray).orEmpty().mapNotNull { r ->
            val row = r as? JsonObject ?: return@mapNotNull null
            ((row["fid"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null) to (row["properties"] as? JsonObject ?: JsonObject(emptyMap()))
        },
    )
}

/** A record in one line: the values of the first of [fields] that have any, or null for one with none. */
internal fun recordLine(fields: List<FormField>, values: JsonObject): String? =
    fields.mapNotNull { f -> (values[f.name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() } }
        .take(LINE_VALUES).joinToString(" · ").ifEmpty { null }

private const val LINE_VALUES = 4

/** Names of GeoPackage's, SQLite's and GeoCrew's own tables begin with these. */
private val RESERVED = listOf("gpkg_", "rtree_", "sqlite_", "geocrew_")

/** The kinds of records a new table can be for, as child.create has them, and what such a table is first called. */
private val KINDS = listOf(
    "attitude" to R.string.records_attitude,
    "sample" to R.string.records_sample,
    "bed" to R.string.records_bed,
    "note" to R.string.records_note,
)

/**
 * The records under feature [fid] of [layer] in its form: a heading for each of the [tables] under the layer, its
 * records below it, one more with its button; and a button for a table of another kind. A record opens in a form of
 * its own, above the feature's, which stays as it is.
 */
@Composable
internal fun Records(layer: String, fid: Long, tables: List<RecordTable>, data: MapProject, edits: MapEdits) {
    // The record whose form is open: its table and fid, null for a new one.
    var open by remember { mutableStateOf<Pair<String, Long?>?>(null) }
    var making by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    FormHeader(stringResource(R.string.records_title))
    if (tables.isEmpty()) Text(stringResource(R.string.records_about), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (table in tables) {
        val fields = shownFields(data.collections[table.name])
        Text(stringResource(R.string.records_count, table.name, table.rows.size), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall)
        for ((row, values) in table.rows) {
            Text(
                recordLine(fields, values) ?: stringResource(R.string.records_empty),
                Modifier.fillMaxWidth().clickable(role = Role.Button) { open = table.name to row }.heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
            )
            HorizontalDivider()
        }
        AddButton(stringResource(R.string.records_add, table.name)) { open = table.name to null }
    }
    AddButton(stringResource(R.string.records_new_kind)) { making = true }

    if (making) {
        NewRecordsDialog(
            existing = data.layers.mapNotNull { (it["name"] as? JsonPrimitive)?.contentOrNull },
            onDismiss = { making = false },
            onCreate = { name, kind ->
                making = false
                edits.makeRecords(layer, name, kind, AppLanguage.speaking(context))
            },
        )
    }
    open?.let { (table, row) ->
        val values = if (row == null) null else tables.firstOrNull { it.name == table }?.rows?.firstOrNull { it.first == row }?.second ?: return@let
        // What the form fills in for a new one is worked out first: the form opens with it.
        val given by produceState(values, table, values) { value = values ?: edits.startValues(table, null, JsonObject(emptyMap())) }
        FeatureForm(
            title = table,
            fields = shownFields(data.collections[table]),
            properties = given ?: return@let,
            coordinates = null,
            isNew = row == null,
            onDismiss = { open = null },
            onSave = { typed, _, _ ->
                open = null
                if (row == null) edits.addRecord(layer, fid, table, typed) else if (typed.isNotEmpty()) edits.change(table, row, typed, null, null)
            },
            onDelete = if (row == null) {
                null
            } else {
                {
                    open = null
                    edits.delete(table, row)
                }
            },
            record = true,
            check = { typed, _ -> edits.breaks(table, row, typed, null, Crs.LONGITUDE_LATITUDE) },
        )
    }
}

@Composable
private fun AddButton(text: String, onClick: () -> Unit) = TextButton(onClick = onClick) {
    Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
    Spacer(Modifier.width(8.dp))
    Text(text)
}

/** Asks what a new table of records is for and is called, none of [existing]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewRecordsDialog(existing: List<String>, onDismiss: () -> Unit, onCreate: (name: String, kind: String) -> Unit) {
    fun free(text: String) = generateSequence(1) { it + 1 }.map { if (it == 1) text else "$text $it" }.first { n -> existing.none { it.equals(n, ignoreCase = true) } }
    val names = KINDS.associate { (kind, text) -> kind to free(stringResource(text)) }
    var kind by rememberSaveable { mutableStateOf(KINDS.first().first) }
    // Follows the kind until the user types one.
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val name = (typed ?: names.getValue(kind)).trim()
    val problem = when {
        existing.any { it.equals(name, ignoreCase = true) } -> R.string.layer_name_taken
        RESERVED.any { name.startsWith(it, ignoreCase = true) } -> R.string.layer_name_reserved
        ProjectFormat.startsWithSymbol(name) -> R.string.layer_name_symbol
        else -> null
    }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.records_new_kind)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((k, text) in KINDS) FilterChip(kind == k, onClick = { kind = k }, label = { Text(stringResource(text)) })
                }
                OutlinedTextField(
                    typed ?: names.getValue(kind), { typed = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.records_name)) }, singleLine = true,
                    isError = problem != null, supportingText = problem?.let { { Text(stringResource(it)) } },
                )
                Text(stringResource(R.string.records_kind_about), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(name, kind) }, enabled = problem == null && name.isNotEmpty() && name.length <= ProjectFormat.MAX_NAME) { Text(stringResource(R.string.records_make)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
