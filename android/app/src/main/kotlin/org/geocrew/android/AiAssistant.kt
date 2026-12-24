package org.geocrew.android

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

/**
 * The team's model service the assistant asks through the team's server (protocol v1 13): for which project, its
 * host and model, and, while the leader keeps what members ask (13.3), the days it keeps and since when.
 */
internal data class TeamService(val project: String, val host: String, val model: String, val logDays: Int? = null, val logSince: String? = null) {
    // What the user agrees to: this service through the team, and the record as it stands when it is on.
    fun agreement() = "$TEAM_PREFIX$host|${AiSettings.SENT}" + (logSince?.let { "|record:$it" } ?: "")

    // With no record on, agreeing to this service while one was on still holds.
    fun agreedBy(agreed: String) = agreed == agreement() || (logSince == null && agreed.startsWith("$TEAM_PREFIX$host|${AiSettings.SENT}|record:"))
}

// Agreeing to the team's service is agreeing to it through the team's server: kept apart from the user's own service.
private const val TEAM_PREFIX = "team:"

// The open project's team's model service when it is on; null for none, or no team, or no answer.
internal suspend fun teamService(graph: AppGraph): TeamService? {
    val about = (graph.invoke(org.geocrew.storage.Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject ?: return null
    if (about["linked"] != JsonPrimitive(true)) return null
    val project = (about["id"] as? JsonPrimitive)?.contentOrNull ?: return null
    val ai = (graph.invoke(SyncActions.TEAM_AI) as? Outcome.Done)?.output as? JsonObject ?: return null
    if (ai["enabled"] != JsonPrimitive(true)) return null
    val logging = (ai["logging"] as? JsonObject)?.takeIf { it["enabled"] == JsonPrimitive(true) }
    return TeamService(
        project, (ai["host"] as? JsonPrimitive)?.contentOrNull.orEmpty(), (ai["model"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        logging?.let { (it["days"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 7 }, logging?.let { (it["since"] as? JsonPrimitive)?.contentOrNull ?: "" },
    )
}

/**
 * The team's model service on the team page (protocol v1 13.1): its model
 * and this member's use; the leader sets the address, model, key and each
 * member's monthly tokens. The key is written, never read back.
 */
@Composable
fun TeamAiDialog(current: JsonObject, leads: Boolean, onDismiss: () -> Unit, onLogs: () -> Unit, onSave: (JsonObject?, JsonObject?) -> Unit) {
    fun text(o: JsonObject?, key: String) = (o?.get(key) as? JsonPrimitive)?.contentOrNull
    val used = current["used"] as? JsonObject
    var enabled by remember { mutableStateOf(text(current, "enabled") == "true" || text(current, "key_set") == "true") }
    var baseUrl by remember { mutableStateOf(text(current, "base_url") ?: "https://") }
    var model by remember { mutableStateOf(text(current, "model").orEmpty()) }
    var key by remember { mutableStateOf("") }
    // The team's allowance: the leader is told it apart from their own, which may differ (protocol v1 13.1);
    // a server from before that tells only their own.
    var monthly by remember { mutableStateOf((if ("team_monthly_tokens" in current) text(current, "team_monthly_tokens") else text(current, "monthly_tokens")).orEmpty()) }
    val keySet = text(current, "key_set") == "true"
    // The leader's record (protocol v1 13.3); a server from before has none.
    val logging = current["logging"] as? JsonObject
    val wasLogging = text(logging, "enabled") == "true"
    val wasDays = text(logging, "days")?.toIntOrNull() ?: 7
    var logOn by remember { mutableStateOf(wasLogging) }
    var logDays by remember { mutableStateOf(wasDays.toString()) }
    val days = logDays.toIntOrNull()?.takeIf { it in 1..30 }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = leads,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.ai_team_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val calls = text(used, "requests")?.toIntOrNull() ?: 0
                val tokens = text(used, "tokens")?.toIntOrNull() ?: 0
                val limit = text(current, "monthly_tokens")?.toLongOrNull()?.let { "，" + stringResource(R.string.ai_team_limit, it) } ?: ""
                Text(
                    when {
                        text(current, "enabled") != "true" -> stringResource(R.string.ai_team_none)
                        else -> text(current, "model").orEmpty() + " · " + pluralStringResource(R.plurals.ai_month_use, calls, calls, tokens) + limit
                    },
                )
                if (wasLogging) Text(pluralStringResource(if (leads) R.plurals.ai_log_status else R.plurals.ai_logged, wasDays, wasDays), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (leads) {
                    Text(stringResource(R.string.ai_team_how), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.ai_team_on), modifier = Modifier.weight(1f))
                        androidx.compose.material3.Switch(enabled, { enabled = it }, Modifier.named(stringResource(R.string.ai_team_on)))
                    }
                    OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text(stringResource(R.string.ai_model_address)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.ai_model_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(key, { key = it }, label = { Text(stringResource(R.string.ai_model_key)) }, singleLine = true,
                        placeholder = { if (keySet) Text(stringResource(R.string.ai_team_key_kept)) },
                        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(monthly, { v -> monthly = v.filter { it.isDigit() }.take(12) }, label = { Text(stringResource(R.string.ai_team_monthly)) },
                        placeholder = { Text(stringResource(R.string.ai_team_no_limit)) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                    if (logging != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.ai_log_on), modifier = Modifier.weight(1f))
                            androidx.compose.material3.Switch(logOn, { logOn = it }, Modifier.named(stringResource(R.string.ai_log_on)))
                        }
                        if (logOn) {
                            OutlinedTextField(logDays, { v -> logDays = v.filter { it.isDigit() }.take(2) }, label = { Text(stringResource(R.string.ai_log_days)) },
                                singleLine = true, isError = days == null,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth())
                        } else if (wasLogging) {
                            Text(stringResource(R.string.ai_log_off_deletes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (wasLogging) TextButton(onClick = onLogs) { Text(stringResource(R.string.ai_log_view)) }
                    }
                }
            }
        },
        confirmButton = {
            if (leads) {
                TextButton(enabled = safeAddress(baseUrl.trim()) && model.isNotBlank() && (!enabled || keySet || key.isNotBlank()) && (!logOn || days != null), onClick = {
                    val record = if (logging != null && (logOn != wasLogging || (logOn && days != wasDays))) {
                        buildJsonObject {
                            put("enabled", logOn)
                            if (logOn) days?.let { put("days", it) }
                        }
                    } else {
                        null
                    }
                    val service = buildJsonObject {
                        put("enabled", enabled)
                        put("base_url", baseUrl.trim())
                        put("model", model.trim())
                        if (key.isNotBlank()) put("key", key.trim())
                        monthly.toLongOrNull()?.let { put("monthly_tokens", it) }
                    }
                    // The service is saved again only when it changed: the team's log notes each time it is.
                    val same = enabled == (text(current, "enabled") == "true" || keySet) && baseUrl.trim() == text(current, "base_url") &&
                        model.trim() == text(current, "model") && key.isBlank() &&
                        monthly == (if ("team_monthly_tokens" in current) text(current, "team_monthly_tokens") else text(current, "monthly_tokens")).orEmpty()
                    onSave(service.takeUnless { same && record != null }, record)
                }) { Text(stringResource(R.string.save)) }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.ok)) }
            }
        },
        dismissButton = if (leads) ({ TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } }) else null,
    )
}

// The actions people most often ask for, by their names in the user's language; the rest by their own names.
internal val ACTION_LABELS = mapOf(
    "data.query" to R.string.ai_action_data_query,
    PhoneReadings.ID to R.string.ai_action_phone_read,
    RuleKeeper.ADD to R.string.ai_action_rule_add,
    RuleKeeper.CHANGE to R.string.ai_action_rule_change,
    RuleKeeper.DELETE to R.string.ai_action_rule_delete,
    RuleKeeper.SET to R.string.ai_action_setting_set,
    "layer.create" to R.string.ai_action_layer_create,
    "layer.rename" to R.string.ai_action_layer_rename,
    "layer.delete" to R.string.ai_action_layer_delete,
    "layer.display" to R.string.ai_action_layer_display,
    "layer.filter" to R.string.layer_filter,
    "layer.style" to R.string.ai_action_layer_style,
    "layer.field.add" to R.string.ai_action_layer_field_add,
    "layer.field.rename" to R.string.ai_action_layer_field_rename,
    "layer.field.delete" to R.string.ai_action_layer_field_delete,
    "layer.edit.start" to R.string.ai_action_layer_edit_start,
    "layer.edit.save" to R.string.ai_action_layer_edit_save,
    "layer.edit.discard" to R.string.ai_action_layer_edit_discard,
    "edits.save" to R.string.ai_action_edits_save,
    "edits.discard" to R.string.ai_action_edits_discard,
    "feature.add" to R.string.ai_action_feature_add,
    "feature.delete" to R.string.ai_action_feature_delete,
    "feature.values" to R.string.ai_action_feature_values,
    "feature.move" to R.string.ai_action_feature_move,
    "feature.copy" to R.string.ai_action_feature_copy,
    "feature.geometry" to R.string.ai_action_feature_geometry,
    "bookmark.add" to R.string.ai_action_bookmark_add,
    MapActions.SHOW_ALL to R.string.tool_show_all,
    MapActions.GO_TO to R.string.ai_action_map_go_to,
    MapActions.NORTH_UP to R.string.tool_north_up,
    MapActions.MEASURE to R.string.ai_action_map_measure,
    MapActions.GUIDE to R.string.ai_action_map_guide,
    org.geocrew.storage.Workspace.LAYER_COPY to R.string.ai_action_layer_copy,
    MapActions.TRACK_START to R.string.ai_action_track_start,
    MapActions.TRACK_PAUSE to R.string.ai_action_track_pause,
    MapActions.TRACK_RESUME to R.string.ai_action_track_resume,
    MapActions.TRACK_FINISH to R.string.ai_action_track_finish,
    "basemap.display" to R.string.ai_action_basemap_display,
    "project.export" to R.string.ai_action_project_export,
    "project.create" to R.string.ai_action_project_create,
    "project.open" to R.string.ai_action_project_open,
    "sync.now" to R.string.ai_action_sync_now,
    "chat.send" to R.string.ai_action_chat_send,
    "app.undo" to R.string.ai_action_app_undo,
    "app.redo" to R.string.ai_action_app_redo,
)

// An address the key may go to: https, or plain http to this phone or a private network (a team's own model nearby).
internal fun safeAddress(url: String): Boolean {
    val u = runCatching { Uri.parse(url) }.getOrNull() ?: return false
    val host = u.host?.lowercase() ?: return false
    if (host.isEmpty()) return false
    return when (u.scheme?.lowercase()) {
        "https" -> true
        "http" -> host == "localhost" || privateIpv4(host)
        else -> false
    }
}

private fun privateIpv4(host: String): Boolean {
    val p = host.split(".").mapNotNull { it.toIntOrNull() }
    if (p.size != 4 || p.any { it !in 0..255 }) return false
    return p[0] == 10 || p[0] == 127 || (p[0] == 192 && p[1] == 168) || (p[0] == 172 && p[1] in 16..31)
}
