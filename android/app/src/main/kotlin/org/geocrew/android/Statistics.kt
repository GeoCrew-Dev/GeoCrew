package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Workspace

/** A layer the statistics tool offers, with its fields' names. */
data class StatLayer(val name: String, val fields: List<String>)

/**
 * A statistic as the tool shows it: 6 significant digits, or the whole number
 * when it has more digits than that, with no trailing zeros and no exponent
 * ("12.3457", "1234568", "0.000123").
 */
fun statText(value: Double): String {
    if (!value.isFinite()) return value.toString()
    if (value == 0.0) return "0"
    val whole = if (abs(value) >= 1) floor(log10(abs(value))).toInt() + 1 else 0
    return BigDecimal(value).round(MathContext(maxOf(6, whole))).stripTrailingZeros().toPlainString()
}

/** The summary of a field that the action layer.stats gave, as label and value rows; a text field has no number rows. */
fun statRows(summary: JsonObject): List<Pair<Int, String>> {
    fun count(o: JsonObject?, key: String) = (o?.get(key) as? JsonPrimitive)?.intOrNull ?: 0
    fun number(o: JsonObject, key: String) = (o[key] as? JsonPrimitive)?.doubleOrNull?.let(::statText)
    val rows = mutableListOf(
        R.string.stats_features to count(summary, "features").toString(),
        R.string.stats_empty to count(summary, "empty").toString(),
    )
    (summary["numbers"] as? JsonObject)?.let { n ->
        rows += R.string.stats_numbers to count(n, "count").toString()
        for ((label, key) in listOf(
            R.string.stats_min to "min", R.string.stats_max to "max", R.string.stats_sum to "sum",
            R.string.stats_mean to "mean", R.string.stats_median to "median", R.string.stats_sd to "sd",
        )) {
            number(n, key)?.let { rows += label to it }
        }
    }
    rows += R.string.stats_distinct to count(summary, "distinct").toString()
    return rows
}

/**
 * The statistics of one field of a layer (the tool 统计 under 分析): how many
 * features and empty values, for a number field the min, max, sum, mean,
 * median and standard deviation, and the most common values. Read with the
 * action layer.stats, the layer as edited.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StatisticsDialog(graph: AppGraph, layers: List<StatLayer>, onDismiss: () -> Unit) {
    var layer by remember { mutableStateOf(layers.firstOrNull()) }
    var field by remember { mutableStateOf(layers.firstOrNull()?.fields?.firstOrNull()) }
    var summary by remember { mutableStateOf<JsonObject?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(layer, field) {
        summary = null
        failed = false
        val name = layer?.name ?: return@LaunchedEffect
        val wanted = field ?: return@LaunchedEffect
        when (val read = graph.invoke(Workspace.STATS, buildJsonObject { put("layer", name); put("field", wanted) })) {
            is Outcome.Done -> summary = read.output.jsonObject
            else -> failed = true
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
        icon = { Icon(Icons.Rounded.BarChart, null) },
        title = { Text(stringResource(R.string.tool_statistics)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (layers.isEmpty()) Text(stringResource(R.string.stats_no_layers))
                if (layers.isNotEmpty()) Text(stringResource(R.string.stats_layer), style = MaterialTheme.typography.labelLarge)
                if (layers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (l in layers) {
                        FilterChip(
                            selected = l.name == layer?.name,
                            onClick = {
                                if (l.name != layer?.name) {
                                    layer = l
                                    field = l.fields.firstOrNull()
                                }
                            },
                            label = { Text(l.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
                if (layers.isNotEmpty()) Text(stringResource(R.string.stats_field), style = MaterialTheme.typography.labelLarge)
                if (layers.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (f in layer?.fields.orEmpty()) {
                        FilterChip(selected = f == field, onClick = { field = f }, label = { Text(f, maxLines = 1, overflow = TextOverflow.Ellipsis) })
                    }
                }
                val shown = summary
                when {
                    layers.isEmpty() -> Unit
                    failed -> Text(stringResource(R.string.stats_failed), color = MaterialTheme.colorScheme.error)
                    field == null -> Text(stringResource(R.string.stats_no_fields))
                    shown == null -> CircularProgressIndicator(Modifier.padding(8.dp))
                    else -> {
                        Column {
                            for ((label, value) in statRows(shown)) StatRow(stringResource(label), value)
                        }
                        val common = (shown["common"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                        if (common.isNotEmpty()) {
                            Text(stringResource(R.string.stats_common), style = MaterialTheme.typography.labelLarge)
                            Column {
                                for (c in common) {
                                    StatRow(
                                        (c["value"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                                        ((c["count"] as? JsonPrimitive)?.intOrNull ?: 0).toString(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(value, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
    }
}
