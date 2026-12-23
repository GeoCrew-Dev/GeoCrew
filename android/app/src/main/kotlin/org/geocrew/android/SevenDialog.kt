package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.geocrew.core.project.Degrees
import org.geocrew.core.project.GaussCrs
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.SevenParameters

/**
 * A CRS on an old datum with a place's seven parameters, as typed so far:
 * nothing is filled in for the user but what the map tells (the [meridian])
 * and the usual false [easting]. [seven] are the shifts, the turns and the
 * scale, in the order people list them.
 */
internal data class SevenForm(
    val datum: SevenParameters.Datum? = null,
    val projected: Boolean = true,
    val meridian: String = "",
    val easting: String = plainNumber(GaussCrs.EASTING),
    val seven: List<String> = List(7) { "" },
) {
    val meridianValue: Double? get() = Degrees.parse(meridian, Degrees.Axis.LONGITUDE)?.takeIf { it in -180.0..180.0 }
    val eastingValue: Double? get() = Numbers.double(easting)

    /** How far from nought parameter [i] may be: past it, it is in another unit or not a parameter at all. */
    fun most(i: Int): Double = if (i < 3) SevenParameters.MOST_SHIFT else if (i < 6) SevenParameters.MOST_TURN else SevenParameters.MOST_SCALE

    /** Whether parameter [i] is a number, but not one a place can have. */
    fun tooBig(i: Int): Boolean = Numbers.double(seven[i])?.let { it < -most(i) || it > most(i) } == true

    /** The CRS as WKT; null while something is missing or wrong. */
    val wkt: String?
        get() {
            val of = datum ?: return null
            val v = seven.map { Numbers.double(it) ?: return null }
            val parameters = SevenParameters(v[0], v[1], v[2], v[3], v[4], v[5], v[6]).takeIf { it.plausible } ?: return null
            if (!projected) return parameters.wkt(of)
            return parameters.wkt(of, meridianValue ?: return null, eastingValue ?: return null)
        }
}

private val SEVEN_LABELS = listOf(
    R.string.crs_seven_dx, R.string.crs_seven_dy, R.string.crs_seven_dz, R.string.crs_seven_rx, R.string.crs_seven_ry, R.string.crs_seven_rz, R.string.crs_seven_ds,
)

/**
 * Xian 1980 or Beijing 1954 with a place's own seven parameters
 * ([SevenParameters]), so that it converts to CGCS2000 exactly; in longitude
 * and latitude, or in a Gauss-Krüger projection. [last] are the parameters
 * used before, filled in when asked for. [onPick] gets the form and its WKT.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SevenDialog(start: SevenForm, last: List<String>, onDismiss: () -> Unit, onPick: (SevenForm, String) -> Unit) {
    var form by remember { mutableStateOf(start) }
    val wkt = form.wkt
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.crs_seven)) },
        text = {
            Column {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(form.datum == SevenParameters.Datum.XIAN_1980, { form = form.copy(datum = SevenParameters.Datum.XIAN_1980) }, { Text(stringResource(R.string.crs_seven_xian)) })
                    FilterChip(form.datum == SevenParameters.Datum.BEIJING_1954, { form = form.copy(datum = SevenParameters.Datum.BEIJING_1954) }, { Text(stringResource(R.string.crs_seven_beijing)) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(form.projected, { form = form.copy(projected = true) }, { Text(stringResource(R.string.crs_seven_gauss)) })
                    FilterChip(!form.projected, { form = form.copy(projected = false) }, { Text(stringResource(R.string.crs_seven_degrees)) })
                }
                if (form.projected) {
                    GaussNumber(
                        form.meridian, { form = form.copy(meridian = it) }, stringResource(R.string.crs_gauss_meridian),
                        form.meridianValue == null && form.meridian.isNotBlank(), R.string.crs_gauss_meridian_range, KeyboardType.Text,
                    )
                    GaussNumber(form.easting, { form = form.copy(easting = it) }, stringResource(R.string.crs_gauss_easting), form.eastingValue == null, R.string.field_not_a_number)
                    Small(stringResource(R.string.crs_seven_easting))
                }
                Small(stringResource(R.string.crs_seven_direction))
                if (last.size == form.seven.size && form.seven.all { it.isBlank() }) {
                    TextButton(onClick = { form = form.copy(seven = last) }) { Text(stringResource(R.string.crs_seven_last)) }
                }
                form.seven.forEachIndexed { i, text ->
                    val problem = when {
                        text.isBlank() -> null
                        Numbers.double(text) == null -> stringResource(R.string.field_not_a_number)
                        form.tooBig(i) -> stringResource(R.string.crs_seven_too_big, plainNumber(form.most(i)))
                        else -> null
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { typed -> form = form.copy(seven = form.seven.mapIndexed { j, t -> if (j == i) typed else t }) },
                        label = { Text(stringResource(SEVEN_LABELS[i])) },
                        singleLine = true,
                        isError = problem != null,
                        supportingText = problem?.let { { Text(it) } },
                        // A number keyboard may have no minus sign.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { wkt?.let { onPick(form, it) } }, enabled = wkt != null) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Small(text: String) = Text(text, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
