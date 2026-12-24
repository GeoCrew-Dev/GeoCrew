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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.geology.IntervalFields
import org.geocrew.core.geology.Intervals
import org.geocrew.core.geology.Values
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.PointNumbers
import org.geocrew.storage.Workspace

/** What is wrong with the depths [from] and [to] as typed: for each a string resource, null when it can be taken; either may be missing from the layer. */
internal fun depthProblems(from: String?, to: String?): Pair<Int?, Int?> {
    val a = from?.let { sectionNumberProblem(it, 0.0, MOST_DEPTH, needed = true) }
    val b = to?.let { sectionNumberProblem(it, 0.0, MOST_DEPTH, needed = true) }
    if (a != null || b != null || from == null || to == null) return a to b
    return null to if (Numbers.double(to.trim())!! <= Numbers.double(from.trim())!!) R.string.geo_col_not_deeper else null
}

/** Deeper than anybody bored. */
internal const val MOST_DEPTH = 15_000.0

/**
 * A new bed of [hole] in [layer], beginning where the last one ends, or with
 * [another] the first of a new hole: put where the hole's other beds are, or
 * where the phone is, as an edit to be saved with the others on the map.
 * [onAdded] gets the hole it is of.
 */
@Composable
internal fun ColumnBedDialog(graph: AppGraph, layer: String, rows: List<JsonObject>, fields: IntervalFields, hole: String?, another: Boolean, onDismiss: () -> Unit, onAdded: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shown = remember(fields) { listOfNotNull(fields.hole, fields.name, fields.from, fields.to, fields.rock, fields.unit, fields.text).distinct() }
    val begun = remember(rows, fields, another) {
        val of = if (another) PointNumbers.following(rows.map { Values.text((it["properties"] as? JsonObject)?.get(fields.hole ?: "")) }, "ZK") else hole
        val first = Intervals.next(rows, fields, of)
        shown.map { first[it].orEmpty() }
    }
    var typed by rememberSaveable { mutableStateOf(begun) }
    var tried by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val texts = FailureTexts(unsaved = stringResource(R.string.failure_unsaved), failed = failures(), start = stringResource(R.string.start_failed))
    fun of(field: String?) = field?.let { typed[shown.indexOf(it)] }
    val (wrongFrom, wrongTo) = depthProblems(of(fields.from), of(fields.to))
    val wrongs = shown.map { if (it == fields.from) wrongFrom else if (it == fields.to) wrongTo else null }
    // Where the hole's other beds are; with none, where the phone is.
    val place: JsonElement? = remember(rows, typed) { rows.firstOrNull { r -> fields.hole != null && Values.text((r["properties"] as? JsonObject)?.get(fields.hole)).orEmpty() == of(fields.hole)?.trim() && r["geometry"].let { it != null && it !is JsonNull } }?.get("geometry") }

    fun add() {
        tried = true
        if (wrongs.any { it != null }) return
        busy = true
        scope.launch {
            val at = lastLocation(context, 120_000)
            val values = buildJsonObject {
                for ((f, t) in shown.zip(typed)) if (t.isNotBlank()) put(f, if (f == fields.from || f == fields.to) JsonPrimitive(Numbers.double(t.trim())) else JsonPrimitive(t.trim()))
            }
            graph.invoke(Editing.START, buildJsonObject { put("layer", layer) }) // one being edited already stays so
            val done = graph.invoke(
                Editing.ADD,
                buildJsonObject {
                    put("layer", layer)
                    if (place != null) put("geometry", place) else if (at != null) putJsonObject("geometry") {
                        put("type", "Point")
                        putJsonArray("coordinates") { add(round7(at.longitude)); add(round7(at.latitude)) }
                    }
                    put("properties", values)
                },
            )
            // The next one put in on the map goes on from it too.
            if (done is Outcome.Done) graph.settings.keepNumber((graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject, layer, values)
            busy = false
            if (done is Outcome.Done) onAdded(of(fields.hole)?.trim().orEmpty()) else failure = texts.of(done)
        }
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (another) R.string.geo_col_add_hole else R.string.geo_col_add_bed)) },
        confirmButton = { TextButton(onClick = ::add, enabled = !busy) { Text(stringResource(R.string.geo_section_add)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                shown.forEachIndexed { i, f ->
                    val wrong = wrongs[i]?.takeIf { tried || (it != R.string.geo_section_needed) }
                    OutlinedTextField(
                        typed[i], { t -> typed = typed.toMutableList().also { it[i] = t } }, Modifier.fillMaxWidth(), label = { Text(f) }, isError = wrong != null, singleLine = f != fields.text,
                        supportingText = wrong?.let { { Text(if (it == R.string.geo_section_out_of_range) stringResource(it, "0", "15000") else stringResource(it)) } },
                        keyboardOptions = KeyboardOptions(keyboardType = if (f == fields.from || f == fields.to) KeyboardType.Decimal else KeyboardType.Text),
                    )
                }
                if (place == null && lastLocation(context, 120_000) == null) Text(stringResource(R.string.geo_section_no_place), style = MaterialTheme.typography.bodySmall)
            }
        },
    )
}
