package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.geology.SectionFields
import org.geocrew.core.geology.Sections
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Numbers
import org.geocrew.storage.Workspace

/** What is wrong with [text] as the number of a section's row: a string resource, null when it can be taken; a blank one only where it must not be ([needed]). */
internal fun sectionNumberProblem(text: String, least: Double, most: Double, needed: Boolean): Int? {
    if (text.isBlank()) return if (needed) R.string.geo_section_needed else null
    val v = Numbers.double(text.trim()) ?: return R.string.geo_section_not_number
    return if (v < least || v > most) R.string.geo_section_out_of_range else null
}

/** One field of the dialog: [name] is the layer's field, [value] what is typed, a number between [least] and [most] when [number]. */
private class RowField(val name: String, val number: Boolean, val needed: Boolean, val least: Double = -1e9, val most: Double = 1e9)

private fun legRow(f: SectionFields) = listOfNotNull(
    f.section?.let { RowField(it, number = false, needed = false) }, RowField(f.leg, number = false, needed = true), RowField(f.azimuth, true, true, 0.0, 360.0), RowField(f.slope, true, true, -90.0, 90.0),
    RowField(f.length, true, true, 0.01, 100_000.0), f.height?.let { RowField(it, true, false) }, f.legNote?.let { RowField(it, number = false, needed = false) },
)

private fun bedRow(f: SectionFields) = listOfNotNull(
    f.bedSection?.let { RowField(it, number = false, needed = false) }, RowField(f.bed, number = false, needed = true), RowField(f.bedLeg, number = false, needed = true), RowField(f.at, true, false, 0.0, 100_000.0),
    f.rock?.let { RowField(it, number = false, needed = false) }, f.unit?.let { RowField(it, number = false, needed = false) }, f.direction?.let { RowField(it, true, false, 0.0, 360.0) }, f.dip?.let { RowField(it, true, false, 0.0, 90.0) },
    f.bedNote?.let { RowField(it, number = false, needed = false) },
)

/**
 * A new leg ([leg]) or bed of a section, its number filled in after the last
 * one's: put into its layer where the phone is, as an edit to be saved with
 * the others on the map. [onAdded] gets the section it is of.
 */
@Composable
internal fun SectionRowDialog(graph: AppGraph, leg: Boolean, layers: SectionLayers, section: String?, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fields = remember(layers, leg) { if (leg) legRow(layers.fields) else bedRow(layers.fields) }
    val sectionField = if (leg) layers.fields.section else layers.fields.bedSection
    val begun = remember(layers, leg) {
        // After the last row of the section in view, not of whichever was added last.
        val rows = (if (leg) layers.legRows else layers.bedRows).filter { r -> section == null || Values.text((r["properties"] as? JsonObject)?.get(sectionField ?: "")).orEmpty() == section }
        val first = Sections.next(fields.map { it.name }, rows).orEmpty()
        // A first bed starts on the first leg, and in the section in view.
        fields.map { f -> if (f.name == sectionField && section != null) section else first[f.name].orEmpty() }
    }
    var typed by rememberSaveable { mutableStateOf(begun) }
    var tried by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val texts = FailureTexts(unsaved = stringResource(R.string.failure_unsaved), failed = failures(), start = stringResource(R.string.start_failed))
    val problems = fields.zip(typed) { f, t ->
        if (f.number) sectionNumberProblem(t, f.least, f.most, f.needed) else if (f.needed && t.isBlank()) R.string.geo_section_needed else null
    }
    val layer = if (leg) layers.legs else layers.beds

    fun add() {
        tried = true
        if (problems.any { it != null }) return
        busy = true
        scope.launch {
            val at = lastLocation(context, 120_000)
            val values = buildJsonObject {
                for ((f, t) in fields.zip(typed)) if (t.isNotBlank()) put(f.name, if (f.number) JsonPrimitive(Numbers.double(t.trim())) else JsonPrimitive(t.trim()))
            }
            graph.invoke(Editing.START, buildJsonObject { put("layer", layer) }) // one being edited already stays so
            val done = graph.invoke(
                Editing.ADD,
                buildJsonObject {
                    put("layer", layer)
                    if (at != null) putJsonObject("geometry") {
                        put("type", "Point")
                        putJsonArray("coordinates") { add(round7(at.longitude)); add(round7(at.latitude)) }
                    }
                    put("properties", values)
                },
            )
            // The next one put in on the map goes on from it too.
            if (done is Outcome.Done) graph.settings.keepNumber((graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject, layer, values)
            busy = false
            if (done is Outcome.Done) onAdded(sectionField?.let { s -> typed[fields.indexOfFirst { it.name == s }].trim() }.orEmpty()) else failure = texts.of(done)
        }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (leg) R.string.geo_section_add_leg else R.string.geo_section_add_bed)) },
        confirmButton = { TextButton(onClick = ::add, enabled = !busy) { Text(stringResource(R.string.geo_section_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                fields.forEachIndexed { i, f ->
                    val wrong = problems[i]?.takeIf { tried || (it != R.string.geo_section_needed) }
                    val hint = when (f.name) {
                        layers.fields.slope -> R.string.geo_section_slope_hint
                        layers.fields.at -> R.string.geo_section_at_hint
                        layers.fields.direction -> R.string.geo_section_dip_hint
                        else -> null
                    }
                    OutlinedTextField(
                        typed[i], { t -> typed = typed.toMutableList().also { it[i] = t } }, Modifier.fillMaxWidth(), label = { Text(f.name) }, isError = wrong != null, singleLine = f.name != layers.fields.legNote && f.name != layers.fields.bedNote,
                        supportingText = (wrong ?: hint)?.let { { Text(if (it == R.string.geo_section_out_of_range) stringResource(it, plain(f.least), plain(f.most)) else stringResource(it)) } },
                        // The number pads of some phones have no minus sign.
                        keyboardOptions = KeyboardOptions(keyboardType = if (f.number && f.least >= 0) KeyboardType.Decimal else KeyboardType.Text),
                    )
                }
                if (lastLocation(context, 120_000) == null) Text(stringResource(R.string.geo_section_no_place), style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}

private fun plain(v: Double): String = if (v % 1 == 0.0) v.toLong().toString() else v.toString()
