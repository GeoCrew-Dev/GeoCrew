package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.PositionField
import org.geocrew.core.project.ProjectFormat
import org.geocrew.storage.Workspace

/** The field types a user can add, in the order offered. */
private val TYPES = listOf("string", "real", "integer", "date", "datetime", "boolean", ATTITUDE, LINEATION, POSITION)

/** The attitude, a field of its own kind: a dip direction and a dip, whole degrees, measured with the phone. */
const val ATTITUDE = "attitude"

/** The lineation, a field of its own kind: a trend and a plunge, whole degrees, measured with the phone. */
const val LINEATION = "lineation"

/** What a new field takes, set with it: a number field's range ends, a text field's options; none, anything. */
data class FieldLimits(val min: Double? = null, val max: Double? = null, val options: List<String> = emptyList())

/**
 * Adds a field of the user's own to a layer: GeoCrew's point layers carry only
 * the basic fields, and every field worker adds what their work needs. A
 * number field can get its range and a text field its dropdown list here too,
 * as the field menu sets them later; [rangeOnlyHere] on a team's shared layer,
 * whose range stays on this phone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AddFieldDialog(
    existing: List<String>,
    onDismiss: () -> Unit,
    // Whether the layer has points, which have a place that something found.
    point: Boolean = false,
    rangeOnlyHere: Boolean = false,
    onAdd: (name: String, type: String, limits: FieldLimits) -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(TYPES.first()) }
    var min by remember { mutableStateOf("") }
    var max by remember { mutableStateOf("") }
    var lines by remember { mutableStateOf("") }
    val number = type == "real" || type == "integer"
    val low = Numbers.double(min)
    val high = Numbers.double(max)
    val minProblem = if (number && min.isNotBlank() && low == null) R.string.field_not_a_number else null
    val maxProblem = when {
        !number -> null
        max.isNotBlank() && high == null -> R.string.field_not_a_number
        low != null && high != null && high < low -> R.string.range_max_below_min
        else -> null
    }
    val options = if (type == "string") lines.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct() else emptyList()
    val trimmed = name.trim()
    val taken = (existing + Workspace.RESERVED).any { it.equals(trimmed, ignoreCase = true) }
    // The attitude's fields are named for it, and a layer has one attitude.
    val attitudeTaken = attitudeTaken(existing, attitudeNames())
    // So are the lineation's, and a layer has one lineation.
    val lineationTaken = lineationTaken(existing, lineationNames())
    val positionTaken = PositionField.taken(existing)
    val valid = if (type == POSITION) {
        !positionTaken
    } else if (type == ATTITUDE) {
        !attitudeTaken
    } else if (type == LINEATION) {
        !lineationTaken
    } else {
        trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME && !taken && minProblem == null && maxProblem == null
    }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
        title = { Text(stringResource(R.string.field_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (type != ATTITUDE && type != LINEATION && type != POSITION) OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.field_name)) },
                    singleLine = true,
                    isError = taken,
                    supportingText = { if (taken) Text(stringResource(R.string.field_name_taken)) },
                )
                Text(stringResource(R.string.field_type), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (t in TYPES) if (t != POSITION || point) {
                        FilterChip(selected = type == t, onClick = { type = t }, label = { Text(typeName(t)) })
                    }
                }
                if (type == POSITION) Text(stringResource(if (positionTaken) R.string.position_fields_taken else R.string.position_fields_hint), style = MaterialTheme.typography.bodyMedium)
                if (number) {
                    Text(stringResource(R.string.field_add_range), style = MaterialTheme.typography.labelLarge)
                    Column {
                        RangeEnd(min, { min = it }, stringResource(R.string.range_min), minProblem)
                        RangeEnd(max, { max = it }, stringResource(R.string.range_max), maxProblem)
                        if (rangeOnlyHere) {
                            Text(
                                stringResource(R.string.field_range_only_here),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (type == "string") {
                    Text(stringResource(R.string.field_add_options), style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = lines,
                        onValueChange = { lines = it },
                        label = { Text(stringResource(R.string.field_options_lines)) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onAdd(trimmed, type, if (number) FieldLimits(min = low, max = high) else FieldLimits(options = options)) },
                enabled = valid,
            ) { Text(stringResource(R.string.field_add)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A field type as the user reads it. */
@Composable
fun typeName(type: String): String = when (type) {
    "string" -> stringResource(R.string.type_string)
    "real" -> stringResource(R.string.type_real)
    "integer", "integer64" -> stringResource(R.string.type_integer)
    "date" -> stringResource(R.string.type_date)
    "datetime" -> stringResource(R.string.type_datetime)
    "boolean" -> stringResource(R.string.type_boolean)
    ATTITUDE -> stringResource(R.string.type_attitude)
    LINEATION -> stringResource(R.string.type_lineation)
    POSITION -> stringResource(R.string.type_position)
    else -> type
}

/** The names the attitude's fields get: dip direction and dip, in the app's language (attitudeFields finds them). */
@Composable
fun attitudeNames(): List<String> = listOf(stringResource(R.string.clino_dip_direction), stringResource(R.string.clino_dip))

/** The names the lineation's fields get: trend and plunge, in the app's language (lineationFields finds them). */
@Composable
fun lineationNames(): List<String> = listOf(stringResource(R.string.clino_trend), stringResource(R.string.clino_plunge))
