package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.FieldRule
import org.geocrew.core.project.Fitting
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.FormActions
import org.geocrew.storage.Workspace

/** What of a feature is not as its layer asks ([FormActions.CHECK]): in field [field], [what], with the [message] of a condition or the name of the feature [like] it. */
data class RuleBreak(val field: String, val what: String, val message: String? = null, val like: String? = null)

/** The breaks form.check gives in [output]. */
internal fun ruleBreaks(output: JsonObject): List<RuleBreak> = (output["broken"] as? JsonArray).orEmpty().mapNotNull { b ->
    val o = b as? JsonObject ?: return@mapNotNull null
    fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
    RuleBreak(text("field") ?: return@mapNotNull null, text("what") ?: return@mapNotNull null, text("message"), text("like"))
}

@Composable
internal fun RuleBreak.text(): String = when (what) {
    FormActions.REQUIRED -> stringResource(R.string.rule_missing)
    FormActions.UNIQUE -> if (like.isNullOrBlank()) stringResource(R.string.rule_repeated_other) else stringResource(R.string.rule_repeated, like)
    else -> message ?: stringResource(R.string.rule_not_met)
}

// What a new feature can get in a field of a [type].
private fun kindsFor(type: String): List<FieldRule.Kind> = FieldRule.Kind.entries.filter { kind ->
    when (kind) {
        FieldRule.Kind.NOW -> type == "date" || type == "datetime" || type == "string"
        FieldRule.Kind.ME -> type == "string"
        // Neither is typed in a form, and a fixed day is no use to a field book.
        FieldRule.Kind.VALUE -> type != "datetime"
        else -> true
    }
}

@Composable
private fun kindName(kind: FieldRule.Kind): String = stringResource(
    when (kind) {
        FieldRule.Kind.NOW -> R.string.rule_now
        FieldRule.Kind.ME -> R.string.rule_me
        FieldRule.Kind.LAST -> R.string.rule_last
        FieldRule.Kind.VALUE -> R.string.rule_value
        FieldRule.Kind.EXPR -> R.string.rule_expr
    },
)

/** [rule] in a few words, as a field's row says it. */
@Composable
internal fun ruleSummary(rule: FieldRule): String {
    val parts = ArrayList<String>()
    rule.default?.let { parts += stringResource(R.string.rule_summary_fills, if (it.kind == FieldRule.Kind.VALUE) it.text else kindName(it.kind)) }
    if (rule.required) parts += stringResource(R.string.rule_summary_required)
    if (rule.unique) parts += stringResource(R.string.rule_summary_unique)
    if (rule.check != null) parts += stringResource(R.string.rule_summary_check)
    return parts.joinToString(" · ")
}

/**
 * What the form does with [field] of [layer] ([FieldRule]): what it fills in
 * for a new feature, and what it asks for. [fields] are the layer's, to write
 * expressions with; [linked] says the layer is a team's, for whom it then holds.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FieldRuleDialog(graph: AppGraph, layer: String, field: FormField, fields: List<FormField>, linked: Boolean, onSaved: () -> Unit, onDismiss: () -> Unit) {
    val start = field.rule ?: FieldRule()
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf(start.default?.kind) }
    var value by rememberSaveable { mutableStateOf(start.default?.takeIf { it.kind == FieldRule.Kind.VALUE }?.text.orEmpty()) }
    var expression by rememberSaveable { mutableStateOf(start.default?.takeIf { it.kind == FieldRule.Kind.EXPR }?.text.orEmpty()) }
    var required by rememberSaveable { mutableStateOf(start.required) }
    var unique by rememberSaveable { mutableStateOf(start.unique) }
    var checked by rememberSaveable { mutableStateOf(start.check != null) }
    var check by rememberSaveable { mutableStateOf(start.check.orEmpty()) }
    var message by rememberSaveable { mutableStateOf(start.message.orEmpty()) }
    // What is wrong, and with which rule: another one is not judged yet. [ofCheck] is whether it is the condition's.
    var problem by remember { mutableStateOf<Triple<FieldRule, Boolean, String>?>(null) }
    var saving by remember { mutableStateOf(false) }
    val valueProblem = if (kind == FieldRule.Kind.VALUE) valueProblem(field, value) else null
    val words = FunctionNames.FAILURES.mapValues { (_, id) -> stringResource(id) } +
        mapOf(AnalysisActions.BAD_CONDITION to stringResource(R.string.calculate_bad), Fitting.OUT_OF_RANGE to stringResource(R.string.rule_value_not_taken), Fitting.NOT_OPTION to stringResource(R.string.rule_value_not_taken))
    val failures = failures()
    val rule = FieldRule(
        default = kind?.let { k ->
            when (k) {
                FieldRule.Kind.VALUE -> FieldRule.Default(k, value.trim())
                FieldRule.Kind.EXPR -> FieldRule.Default(k, expression.trim())
                else -> FieldRule.Default(k)
            }
        },
        required = required, unique = unique, check = check.trim().takeIf { checked }, message = message.trim().takeIf { checked && it.isNotEmpty() },
    )
    // Nothing is left out quietly: a choice with its box still empty cannot be saved.
    val whole = (rule.default?.let { !it.kind.worded || it.text.isNotEmpty() } ?: true) && rule.check?.isEmpty() != true && valueProblem == null

    fun save() {
        saving = true
        scope.launch {
            val done = graph.invoke(Workspace.FIELD_RULE, JsonObject(rule.json() + mapOf("layer" to JsonPrimitive(layer), "field" to JsonPrimitive(field.name))))
            saving = false
            if (done is Outcome.Done) {
                onSaved()
                return@launch
            }
            val said = (done as? Outcome.Failed)?.code?.let(words::get) ?: failures.of(done)
            val ofCheck = (done as? Outcome.Failed)?.message?.startsWith(FormActions.IN_CHECK) == true
            problem = Triple(rule, ofCheck, said)
        }
    }

    val wrong = problem?.takeIf { it.first == rule }
    AppDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        twoPane = true,
        title = { Text(stringResource(R.string.rule_title, field.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.rule_default), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(kind == null, onClick = { kind = null }, label = { Text(stringResource(R.string.rule_none)) })
                        for (k in kindsFor(field.type)) FilterChip(kind == k, onClick = { kind = k }, label = { Text(kindName(k)) })
                    }
                    when (kind) {
                        FieldRule.Kind.VALUE -> if (field.type == "boolean") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(value == "1", onClick = { value = "1" }, label = { Text(stringResource(R.string.rule_yes)) })
                                FilterChip(value == "0", onClick = { value = "0" }, label = { Text(stringResource(R.string.rule_no)) })
                            }
                        } else if (field.options != null) {
                            PickList(stringResource(R.string.rule_value_label), field.options, value, required = true, empty = "") { value = it }
                        } else {
                            OutlinedTextField(
                                value, { value = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rule_value_label)) }, singleLine = true,
                                isError = valueProblem != null || wrong?.second == false, supportingText = (valueProblem?.message() ?: wrong?.takeIf { !it.second }?.third)?.let { { Text(it) } },
                            )
                        }
                        FieldRule.Kind.EXPR -> ExpressionField(expression, { expression = it }, stringResource(R.string.rule_expr_label), fields.map { it.name }, problem = wrong?.takeIf { !it.second }?.third)
                        FieldRule.Kind.ME -> Text(stringResource(if (linked) R.string.rule_me_about else R.string.rule_me_no_team), style = MaterialTheme.typography.bodySmall)
                        else -> Unit
                    }
                }
                Column {
                    Text(stringResource(R.string.rule_checks), style = MaterialTheme.typography.labelLarge)
                    if (field.type != "boolean") {
                        SwitchRow(stringResource(R.string.rule_required), required) { required = it }
                        SwitchRow(stringResource(R.string.rule_unique), unique) { unique = it }
                    }
                    SwitchRow(stringResource(R.string.rule_check), checked) { checked = it }
                    if (checked) {
                        ExpressionField(check, { check = it }, stringResource(R.string.rule_check_label), fields.map { it.name }, problem = wrong?.takeIf { it.second }?.third)
                        OutlinedTextField(message, { message = it.take(MESSAGE_LENGTH) }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(stringResource(R.string.rule_message)) })
                    }
                    Text(stringResource(R.string.rule_checks_about), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
                if (linked) Text(stringResource(R.string.rule_team), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = ::save, enabled = whole && !saving && rule != start) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun SwitchRow(text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Text(text, Modifier.weight(1f))
    Switch(on, onCheckedChange = null)
}

private const val MESSAGE_LENGTH = 200
