package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.ask.Condition
import org.geocrew.core.project.ask.Figure
import org.geocrew.core.project.ask.Question

/** A question the assistant put to the project's data (data.query): its [params] and what came of it. */
data class Answered(val params: JsonObject, val output: JsonObject)

private fun JsonObject.said(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
private fun JsonObject.list(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
private fun JsonObject.number(key: String): Int = (this[key] as? JsonPrimitive)?.intOrNull ?: 0

/**
 * The answer, put together here from what was found, not by the model (ADR 0011, 0028): what was looked at and how, so that a
 * question taken wrongly shows, then the figures and the features found. One tapped goes to it on the map ([onFeature]); all
 * those of one layer open in its table ([onTable]).
 */
@Composable
fun AnswerCard(a: Answered, onFeature: (layer: String, fid: Long) -> Unit, onTable: (layer: String, fids: Set<Long>) -> Unit) {
    val (asked, out) = a
    val layers = (out["layers"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    val count = out.number("count")
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val among = if (layers.size <= 3) layers.joinToString(stringResource(R.string.list_separator)) else pluralStringResource(R.plurals.ai_answer_layers, layers.size, layers.size)
            val from = out.said("from")
            val scope = listOfNotNull(
                among,
                conditionsText(asked).takeIf { it.isNotEmpty() },
                from?.let { f -> out.said("to").let { t -> if (t == null || t == f) f else "$f – $t" } }?.let { stringResource(R.string.ai_answer_made, it) },
            )
            Text(scope.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = faint)
            Text(pluralStringResource(R.plurals.ai_answer_count, count, count), style = MaterialTheme.typography.titleMedium)
            figureText(asked, out)?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            for (g in out.list("groups")) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val value = g.said("value") ?: stringResource(if (asked.said("by") == Question.DAY) R.string.ai_answer_no_day else R.string.ai_answer_no_value)
                    Text(value, Modifier.weight(1f))
                    Text(listOfNotNull(figureText(asked, g, short = true), g.number("count").toString()).joinToString(" · "))
                }
            }
            out.number("more_groups").takeIf { it > 0 }?.let { Text(pluralStringResource(R.plurals.ai_answer_more_groups, it, it), style = MaterialTheme.typography.bodySmall, color = faint) }
            val winds = stringArrayResource(R.array.way_winds)
            // Grouped, single features are beside the point.
            if (asked.said("by") == null) for (r in out.list("rows")) {
                val layer = r.said("layer") ?: continue
                val fid = (r["fid"] as? JsonPrimitive)?.longOrNull ?: continue
                Row(
                    Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = stringResource(R.string.ai_answer_on_map)) { onFeature(layer, fid) }.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Rounded.Place, null, tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f)) {
                        Text((r.said("name") ?: "#$fid") + if (layers.size > 1) " · $layer" else "")
                        val metres = (r["metres"] as? JsonPrimitive)?.doubleOrNull
                        val azimuth = (r["azimuth"] as? JsonPrimitive)?.doubleOrNull
                        val more = listOfNotNull(
                            metres?.let(::distanceText),
                            azimuth?.takeIf { (metres ?: 0.0) > 0 }?.let { stringResource(R.string.way_bearing, winds[(it / 45).roundToInt() % 8], azimuthText(it)) },
                            asked.said("order")?.let { f -> r.said("value")?.let { "$f $it" } },
                        )
                        if (more.isNotEmpty()) Text(more.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = faint)
                    }
                }
            }
            out.number("hidden").takeIf { it > 0 }?.let { Text(pluralStringResource(R.plurals.ai_answer_hidden, it, it), style = MaterialTheme.typography.bodySmall, color = faint) }
            out.number("blank").takeIf { it > 0 }?.let { Text(pluralStringResource(R.plurals.ai_answer_blank, it, it), style = MaterialTheme.typography.bodySmall, color = faint) }
            out.number("unread").takeIf { it > 0 }?.let { Text(pluralStringResource(R.plurals.ai_answer_unread, it, it), style = MaterialTheme.typography.bodySmall, color = faint) }
            if (((out["agree"] as? JsonPrimitive)?.doubleOrNull ?: 1.0) < 0.5) Text(stringResource(R.string.ai_answer_scattered), style = MaterialTheme.typography.bodySmall, color = faint)
            out.number("undated").takeIf { it > 0 }?.let { Text(pluralStringResource(R.plurals.ai_answer_undated, it, it), style = MaterialTheme.typography.bodySmall, color = faint) }
            // Those not saved yet have no row in the table to pick.
            val found = (out["fids"] as? JsonObject)?.entries?.singleOrNull()?.let { (layer, fids) -> layer to (fids as? JsonArray).orEmpty().mapNotNullTo(LinkedHashSet()) { (it as? JsonPrimitive)?.longOrNull } }
            if (found != null && found.second.size == count && count > 0) TextButton(onClick = { onTable(found.first, found.second) }) { Text(stringResource(R.string.ai_answer_table)) }
        }
    }
}

// What the features had to meet, as it was understood: 倾角 > 60.
@Composable
private fun conditionsText(asked: JsonObject): String {
    val words = asked.list("where").map { c ->
        val field = c.said("field").orEmpty()
        val value = c.said("value").orEmpty()
        when (val op = Condition.Op.of(c.said("is").orEmpty())) {
            Condition.Op.EQUALS -> "$field = $value"
            Condition.Op.NOT_EQUALS -> "$field ≠ $value"
            Condition.Op.AT_LEAST -> "$field ≥ $value"
            Condition.Op.AT_MOST -> "$field ≤ $value"
            Condition.Op.CONTAINS -> stringResource(R.string.ai_answer_contains, field, value)
            Condition.Op.EMPTY -> stringResource(R.string.ai_answer_empty, field)
            Condition.Op.FILLED -> stringResource(R.string.ai_answer_filled, field)
            else -> "$field ${op?.sign.orEmpty()} $value"
        }
    }
    return words.joinToString(if (asked.said("any") == "true") " " + stringResource(R.string.ai_answer_or) + " " else stringResource(R.string.list_separator))
}

// A sum, a mean, the least or the greatest, and of how many it is when some had no number.
@Composable
private fun figureText(asked: JsonObject, of: JsonObject, short: Boolean = false): String? {
    val what = when (asked.said("what") ?: return null) {
        "sum" -> R.string.ai_answer_sum
        "mean" -> R.string.ai_answer_mean
        "min" -> R.string.ai_answer_min
        else -> R.string.ai_answer_max
    }
    val field = asked.said("of").orEmpty()
    val v = of["figure"]?.takeIf { it !is JsonNull }?.let { (it as? JsonPrimitive)?.doubleOrNull }
    val value = when {
        v == null -> stringResource(R.string.ai_answer_no_numbers)
        field == Figure.LENGTH -> distanceText(v)
        field == Figure.AREA -> areaText(v)
        else -> Numbers.significant(v)
    }
    if (short) return value
    val name = when (field) {
        Figure.LENGTH -> stringResource(R.string.ai_answer_length)
        Figure.AREA -> stringResource(R.string.ai_answer_area)
        else -> field
    }
    val numbers = of.number("numbers")
    return stringResource(what, name, value) + if (v != null && numbers < of.number("count")) stringResource(R.string.ai_answer_of_numbers, numbers) else ""
}
