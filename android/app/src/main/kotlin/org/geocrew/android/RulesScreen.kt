package org.geocrew.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.ai.Rule
import org.geocrew.core.files.manual.Help

/** The setting a rule holds, as the settings page calls it, and its value. */
@Composable
internal fun settingText(key: String, value: String?): String {
    val s = HeldSetting.of(key) ?: return "$key = ${value.orEmpty()}"
    val name = when (s) {
        HeldSetting.THEME -> R.string.settings_theme
        HeldSetting.DYNAMIC_COLOR -> R.string.settings_dynamic_color
        HeldSetting.LOCK_ROTATION -> R.string.tool_lock_rotation
        HeldSetting.SNAPPING -> R.string.tool_snap
        HeldSetting.SNAP_REACH -> R.string.settings_snap_reach
        HeldSetting.TRACK_INTERVAL -> R.string.settings_track_interval
        HeldSetting.TRACK_STEP -> R.string.settings_track_step
        HeldSetting.FILES_ON_WIFI -> R.string.settings_files_wifi
    }
    val words = when {
        s == HeldSetting.THEME -> stringResource(when (value) { "light" -> R.string.theme_light; "dark" -> R.string.theme_dark; else -> R.string.theme_system })
        s == HeldSetting.TRACK_INTERVAL -> stringResource(R.string.track_interval_value, value?.toIntOrNull() ?: 0)
        s == HeldSetting.TRACK_STEP -> stringResource(R.string.track_step_value, value?.toIntOrNull() ?: 0)
        s == HeldSetting.SNAP_REACH -> "$value dp"
        else -> stringResource(if (value == "on") R.string.rule_on else R.string.rule_off)
    }
    return stringResource(R.string.rule_setting, stringResource(name), words)
}

private fun dayText(day: LocalDate): String = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

/** What a step that makes a rule, or changes a setting, comes to, in place of its bare values; null for any other. */
@Composable
internal fun ruleStepText(action: String, params: JsonObject): String? {
    fun text(key: String) = (params[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    if (action != RuleKeeper.ADD && action != RuleKeeper.SET) return null
    val setting = text("setting")?.let { settingText(it, text("value")) }
    if (action == RuleKeeper.SET) return setting
    val until = when (val u = text("until")) {
        null -> stringResource(R.string.rule_always)
        "today" -> stringResource(R.string.rule_today)
        "this_week" -> stringResource(R.string.rule_this_week)
        "this_month" -> stringResource(R.string.rule_this_month)
        else -> stringResource(R.string.rule_until, dateOf(u)?.let(::dayText) ?: u)
    }
    val scope = stringResource(if ((params["this_project"] as? JsonPrimitive)?.booleanOrNull == true) R.string.rule_this_project else R.string.rule_all_projects)
    return "“${text("text").orEmpty()}”\n" + listOf(setting ?: stringResource(R.string.rule_words), scope, until).joinToString(" · ")
}

/** The rules the user set (ADR 0011), each with where and how long it holds: to look at, turn off, change, delete, and add one in words. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesDialog(graph: AppGraph, onDismiss: () -> Unit) {
    val keeper = graph.rules
    val scope = rememberCoroutineScope()
    val today = LocalDate.now()
    // The rule being changed, by its id; empty for a new one.
    var changing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    fun act(action: String, params: JsonObject) = scope.launch { graph.invoke(action, params) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.rules)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                    actions = {
                        IconButton(onClick = { changing = "" }, enabled = keeper.rules.size < Rule.MOST) { Icon(Icons.Rounded.Add, stringResource(R.string.rule_make)) }
                        HelpButton(Help.RULES)
                    },
                )
            },
        ) { padding ->
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                if (keeper.rules.isEmpty()) item { Text(stringResource(R.string.rules_none), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(keeper.rules, key = { it.id }) { r ->
                    val ended = r.ended(today)
                    val about = listOfNotNull(
                        r.setting?.let { settingText(it, r.value) } ?: stringResource(R.string.rule_words),
                        r.projectName ?: stringResource(R.string.rule_all_projects),
                        r.until?.let { stringResource(if (ended) R.string.rule_ended else R.string.rule_until, dayText(it)) } ?: stringResource(R.string.rule_always),
                        stringResource(R.string.rule_overruled).takeIf { r.overruled },
                    )
                    ListItem(
                        headlineContent = { Text(r.text) },
                        supportingContent = { Text(about.joinToString(" · ")) },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Switch(checked = r.on && !ended, enabled = !ended, onCheckedChange = { on -> act(RuleKeeper.CHANGE, buildJsonObject { put("id", r.id); put("on", on) }) }, modifier = Modifier.named(r.text))
                                IconButton(onClick = { deleting = r.id }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { changing = r.id },
                    )
                }
            }
        }
        changing?.let { id ->
            RuleDialog(keeper.rules.firstOrNull { it.id == id }, keeper.project, onDismiss = { changing = null }) { text, project, until ->
                changing = null
                act(if (id.isEmpty()) RuleKeeper.ADD else RuleKeeper.CHANGE, buildJsonObject {
                    if (id.isNotEmpty()) put("id", id)
                    put("text", text)
                    // One for a project other than the open one stays so.
                    if (project == null || project == keeper.project?.first) put("this_project", project != null)
                    if (until != null || id.isNotEmpty()) put("until", until?.toString() ?: RuleKeeper.ALWAYS)
                })
            }
        }
        keeper.rules.firstOrNull { it.id == deleting }?.let { r ->
            AppDialog(
                onDismissRequest = { deleting = null },
                title = { Text(stringResource(R.string.rule_delete_title)) },
                text = { Text(r.text) },
                confirmButton = {
                    TextButton(onClick = {
                        deleting = null
                        act(RuleKeeper.DELETE, buildJsonObject { put("id", r.id) })
                    }) { Text(stringResource(R.string.delete)) }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
            )
        }
    }
}

/** One rule: its words, where it holds and until when. [here] is the project open now, by id and name. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RuleDialog(rule: Rule?, here: Pair<String, String>?, onDismiss: () -> Unit, onDone: (text: String, project: String?, until: LocalDate?) -> Unit) {
    val today = LocalDate.now()
    var text by rememberSaveable { mutableStateOf(rule?.text.orEmpty()) }
    // The project it is for, by id and name; null for all.
    var project by rememberSaveable { mutableStateOf(rule?.project) }
    var until by rememberSaveable { mutableStateOf(rule?.until?.toString()) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val last = until?.let(::dateOf)
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(if (rule == null) R.string.rule_make else R.string.rule_change)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    text, { text = it.take(Rule.MOST_TEXT) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rule_text)) },
                    supportingText = { Text(rule?.setting?.let { settingText(it, rule.value) } ?: stringResource(R.string.rule_text_how)) },
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = project == null, onClick = { project = null }, label = { Text(stringResource(R.string.rule_all_projects)) })
                    // The one it was made for stays to choose, wherever the user is now.
                    for ((id, name) in listOfNotNull(here, rule?.project?.let { it to rule.projectName.orEmpty() }).distinctBy { it.first }) FilterChip(selected = project == id, onClick = { project = id }, label = { Text(stringResource(R.string.rule_only, name)) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = last == null, onClick = { until = null }, label = { Text(stringResource(R.string.rule_always)) })
                    FilterChip(selected = last == today, onClick = { until = today.toString() }, label = { Text(stringResource(R.string.rule_today)) })
                    FilterChip(selected = last != null && last != today, onClick = { picking = true }, label = { Text(if (last != null && last != today) stringResource(R.string.rule_until, dayText(last)) else stringResource(R.string.rule_pick_day)) })
                }
                if (last != null && last < today) Text(stringResource(R.string.rule_past), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank() && (last == null || last >= today), onClick = { onDone(text.trim(), project, last) }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) DateDialog(last ?: today, onDismiss = { picking = false }) { day ->
        picking = false
        until = day.toString()
    }
}
