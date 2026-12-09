package org.geocrew.android

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.ai.ModelClient
import org.geocrew.core.ai.ModelConfig
import org.geocrew.core.ai.ModelError
import org.geocrew.core.ai.ModelTransport
import org.geocrew.core.ai.OfflineCommands
import org.geocrew.core.ai.Plan
import org.geocrew.core.ai.Planner
import org.geocrew.core.ai.Step
import org.geocrew.storage.RasterActions
import org.geocrew.storage.SyncActions

/**
 * The model service the user brings (ADR 0011): its address, the model and
 * the key, kept in the app's own preferences (the app is left out of
 * backups), and the service the user agreed to send their words to.
 */
class AiSettings(context: Context) {
    private val prefs = context.getSharedPreferences("geocrew-ai", Context.MODE_PRIVATE)

    var baseUrl by mutableStateOf(prefs.getString(BASE_URL, "").orEmpty())
        private set
    var model by mutableStateOf(prefs.getString(MODEL, "").orEmpty())
        private set
    var key by mutableStateOf(prefs.getString(KEY, "").orEmpty())
        private set
    var agreedHost by mutableStateOf(prefs.getString(AGREED, "").orEmpty())
        private set

    /** The service as the client needs it; null until it is set. */
    val config: ModelConfig? get() = if (baseUrl.isBlank() || model.isBlank() || key.isBlank()) null else ModelConfig(baseUrl, key, model)

    /** The service's host name, for saying where words go. */
    val host: String get() = runCatching { Uri.parse(baseUrl).host }.getOrNull().orEmpty()

    fun set(baseUrl: String, model: String, key: String) {
        this.baseUrl = baseUrl.trim()
        this.model = model.trim()
        this.key = key.trim()
        prefs.edit().putString(BASE_URL, this.baseUrl).putString(MODEL, this.model).putString(KEY, this.key).apply()
    }

    /** This month's requests to the model service and the tokens they took, as the service counted them (ADR 0011). */
    var monthUse by mutableStateOf(readUse())
        private set

    /** One request done: counted to this month; a new month starts from nothing. */
    fun recordUse(tokens: Int) {
        val now = month()
        val (m, calls, total) = monthUse
        monthUse = if (m == now) Triple(now, calls + 1, total + tokens) else Triple(now, 1, tokens)
        prefs.edit().putString(USE_MONTH, monthUse.first).putInt(USE_CALLS, monthUse.second).putLong(USE_TOKENS, monthUse.third.toLong()).apply()
    }

    private fun readUse(): Triple<String, Int, Int> {
        val m = prefs.getString(USE_MONTH, "").orEmpty()
        return if (m != month()) Triple(month(), 0, 0) else Triple(m, prefs.getInt(USE_CALLS, 0), prefs.getLong(USE_TOKENS, 0).toInt())
    }

    private fun month(): String = java.time.YearMonth.now().toString()

    /** The user agreed to their words going to [service]: a host, or the team's by its host. */
    fun agree(service: String) {
        agreedHost = service
        prefs.edit().putString(AGREED, agreedHost).apply()
    }

    private companion object {
        const val BASE_URL = "base_url"
        const val MODEL = "model"
        const val KEY = "key"
        const val AGREED = "agreed_host"
        const val USE_MONTH = "use_month"
        const val USE_CALLS = "use_calls"
        const val USE_TOKENS = "use_tokens"
    }
}

/** Setting the model service: address, model, key; the key is shown as dots. */
@Composable
fun AiModelDialog(settings: AiSettings, onDismiss: () -> Unit) {
    var baseUrl by remember { mutableStateOf(settings.baseUrl.ifEmpty { "https://" }) }
    var model by remember { mutableStateOf(settings.model) }
    var key by remember { mutableStateOf(settings.key) }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.ai_model_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ai_model_how), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(baseUrl, { baseUrl = it }, label = { Text(stringResource(R.string.ai_model_address)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(model, { model = it }, label = { Text(stringResource(R.string.ai_model_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(key, { key = it }, label = { Text(stringResource(R.string.ai_model_key)) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = safeAddress(baseUrl.trim()) && model.isNotBlank() && key.isNotBlank(), onClick = {
                settings.set(baseUrl, model, key)
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * The AI assistant on the map (ADR 0011, "do it" with a confirmation card):
 * the user says what to do; the model picks actions of the registry; the
 * card lists them, and nothing runs before the user's yes. They then run as
 * the AI's (ADR 0010), and the reply is made from what they did, not written
 * by the model. [onRan] lets the map show what changed.
 */
@Composable
fun AiSheet(graph: AppGraph, onSettings: () -> Unit, onRan: suspend () -> Unit, onDismiss: () -> Unit) {
    val settings = graph.ai
    var said by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf<Plan?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    // Where words would go, to be agreed to first: the service's host, and whether it is the team's.
    var notice by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    // The leader turned the record on after this sheet looked (protocol v1 13.3): told as soon as an answer says so.
    var recordNow by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    val failures = failures()
    val offline = stringResource(R.string.ai_offline)
    val refused = stringResource(R.string.ai_refused)
    val unclear = stringResource(R.string.ai_unclear)
    val doneText = stringResource(R.string.ai_done)
    val noModel = stringResource(R.string.ai_no_model)
    val quotaUsedUp = stringResource(R.string.ai_quota_used_up)
    val teamOff = stringResource(R.string.ai_team_off)
    val context = LocalContext.current
    // A step as the user reads it: the action's name in their language where the app has one, else its own.
    fun label(s: Step): String = ACTION_LABELS[s.action]?.let(context::getString) ?: s.name

    // The team's model service, when the open project's team has one on (protocol v1 13): looked for in the
    // background, as a server out of reach would keep the offline commands waiting.
    var team by remember { mutableStateOf<TeamService?>(null) }
    val teamLookup = remember {
        // A lookup that fails is no team service: the user's own, or the offline commands, still answer.
        scope.async(Dispatchers.IO) { runCatching { teamService(graph) }.getOrNull().also { found -> team = found } }
    }
    val usable = team != null || settings.config != null

    fun ask() = scope.launch {
        failure = null
        result = null
        plan = null
        // A few short commands need no model: no signal, no service, nothing sent (ADR 0011).
        OfflineCommands.match(said, graph.registry.specs())?.let {
            plan = it
            return@launch
        }
        busy = true
        val t = teamLookup.await()
        val own = settings.config
        if (t == null && own == null) {
            busy = false
            failure = noModel
            return@launch
        }
        // Words go to a service only once the user agreed to that one (ADR 0011: data may leave the country),
        // and, through the team, agreed again each time the leader starts keeping them (protocol v1 13.3).
        val agreed = if (t != null) t.agreedBy(settings.agreedHost) else settings.agreedHost == settings.host
        if (!agreed) {
            busy = false
            notice = (t?.host ?: settings.host) to (t != null)
            return@launch
        }
        var kept = false
        val asked = withContext(Dispatchers.IO) {
            runCatching {
                // Where the user is: the open project and its layers, so the model names them as they are.
                val about = (graph.invoke(org.geocrew.storage.Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject
                val where = buildString {
                    about?.get("name")?.let { append("Open project: ").append((it as? JsonPrimitive)?.contentOrNull).append('\n') }
                    val layers = (about?.get("layers") as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
                    if (layers.isNotEmpty()) append("Layers: ").append(layers.joinToString(", "))
                }
                // The team's service through its server, whose model and key the server fills in; else the user's own.
                val client = if (t != null) {
                    ModelClient(ModelConfig(TEAM_URL, "", t.model), ModelTransport { _, _, body ->
                        graph.teamAIPost(t.project, body).also { kept = kept || it.kept }.let { it.status to it.body }
                    })
                } else {
                    ModelClient(own!!)
                }
                val planner = Planner(client)
                planner.plan(said.trim(), graph.registry.specs(), where).also {
                    // The team's use is counted by its server; the user's own here.
                    if (t == null) withContext(Dispatchers.Main) { settings.recordUse(planner.usage?.let { (p, r) -> p + r } ?: 0) }
                }
            }
        }
        busy = false
        // Kept by a record this sheet did not know of: look again, and say so.
        if (t != null && kept && t.logDays == null) {
            val now = withContext(Dispatchers.IO) { runCatching { teamService(graph) }.getOrNull() }
            team = now
            now?.logDays?.let { days ->
                recordNow = days
                settings.agree(now.agreement())
            }
        }
        asked.onSuccess { plan = it }.onFailure { e ->
            failure = when {
                e is ModelError && e.status == 429 && t != null -> quotaUsedUp
                e is ModelError && e.status == 409 && t != null -> teamOff
                e is ModelError -> refused
                e is IOException -> offline
                // Not the network: said plainly, and kept in the log for whoever looks into it.
                else -> unclear.also { android.util.Log.w("GeoCrew", "AI request failed", e) }
            }
        }
    }

    // Each step as the AI's, in order, stopping at the first that does not go; the reply says what was done.
    fun run(steps: List<Step>) = scope.launch {
        busy = true
        val lines = ArrayList<String>()
        for (s in steps) {
            val o = withContext(Dispatchers.IO) { graph.invokeAs(Caller.AI, s.action, s.params) }
            if (o is Outcome.Done) {
                lines += "✓ ${label(s)}"
            } else {
                lines += "✗ ${label(s)}：${failures.of(o)}"
                break
            }
        }
        onRan()
        busy = false
        plan = null
        said = ""
        result = doneText + "\n" + lines.joinToString("\n")
    }

    notice?.let { (host, viaTeam) ->
        AppDialog(
            onDismissRequest = { notice = null },
            icon = { Icon(Icons.Rounded.AutoAwesome, null) },
            title = { Text(stringResource(R.string.map_ai)) },
            text = {
                val days = team?.logDays?.takeIf { viaTeam }
                Text(stringResource(if (viaTeam) R.string.ai_notice_team else R.string.ai_notice, host) +
                    (days?.let { "\n\n" + pluralStringResource(R.plurals.ai_logged, it, it) } ?: ""))
            },
            confirmButton = {
                TextButton(onClick = {
                    settings.agree(team?.takeIf { viaTeam }?.agreement() ?: host)
                    notice = null
                    ask()
                }) { Text(stringResource(R.string.ai_agree)) }
            },
            dismissButton = { TextButton(onClick = { notice = null }) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }

    recordNow?.let { days ->
        AppDialog(
            onDismissRequest = { recordNow = null },
            icon = { Icon(Icons.Rounded.AutoAwesome, null) },
            title = { Text(stringResource(R.string.map_ai)) },
            text = { Text(stringResource(R.string.ai_logged_now) + "\n\n" + pluralStringResource(R.plurals.ai_logged, days, days)) },
            confirmButton = { TextButton(onClick = { recordNow = null }) { Text(stringResource(R.string.ok)) } },
        )
        return
    }

    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.map_ai)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!usable) Text(stringResource(R.string.ai_offline_only), style = MaterialTheme.typography.bodySmall)
                team?.let { Text(stringResource(R.string.ai_using_team, it.model), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                // Shown the whole time the leader keeps what is said here (ADR 0011).
                team?.logDays?.let { Text(pluralStringResource(R.plurals.ai_logged, it, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                OutlinedTextField(
                    said, { said = it.take(500) },
                    label = { Text(stringResource(R.string.ai_ask)) },
                    enabled = !busy && plan == null,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (busy) Row(verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.padding(end = 12.dp)) }
                when (val p = plan) {
                    is Plan.Do -> Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(stringResource(R.string.ai_will_do), style = MaterialTheme.typography.titleSmall)
                            p.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            for ((i, s) in p.steps.withIndex()) {
                                Text("${i + 1}. ${label(s)}", style = MaterialTheme.typography.bodyLarge)
                                paramsText(s.params).takeIf { it.isNotEmpty() }?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    is Plan.Say -> Text(p.text)
                    is Plan.Unclear -> Text(unclear, color = MaterialTheme.colorScheme.error)
                    null -> {}
                }
                result?.let { Text(it) }
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            when {
                plan is Plan.Do -> TextButton(enabled = !busy, onClick = { run((plan as Plan.Do).steps) }) { Text(stringResource(R.string.ai_run)) }
                else -> TextButton(enabled = !busy && said.isNotBlank(), onClick = { ask() }) { Text(stringResource(R.string.ai_send)) }
            }
        },
        dismissButton = {
            Row {
                if (!usable && plan !is Plan.Do) TextButton(onClick = onSettings) { Text(stringResource(R.string.ai_set_model)) }
                TextButton(onClick = { if (plan is Plan.Do) plan = null else onDismiss() }) {
                    Text(stringResource(if (plan is Plan.Do) R.string.cancel else R.string.close))
                }
            }
        },
    )
}

/**
 * The team's model service the assistant asks through the team's server (protocol v1 13): for which project, its
 * host and model, and, while the leader keeps what members ask (13.3), the days it keeps and since when.
 */
private data class TeamService(val project: String, val host: String, val model: String, val logDays: Int? = null, val logSince: String? = null) {
    // What the user agrees to: this service through the team, and the record as it stands when it is on.
    fun agreement() = TEAM_PREFIX + host + (logSince?.let { "|record:$it" } ?: "")

    // With no record on, agreeing to this service while one was on still holds.
    fun agreedBy(agreed: String) = agreed == agreement() || (logSince == null && agreed.startsWith("$TEAM_PREFIX$host|record:"))
}

// Agreeing to the team's service is agreeing to it through the team's server: kept apart from the user's own service.
private const val TEAM_PREFIX = "team:"

// The team's service has no address of the phone's: its server knows it. The client needs one all the same.
private const val TEAM_URL = "https://team.invalid/v1"

// The open project's team's model service when it is on; null for none, or no team, or no answer.
private suspend fun teamService(graph: AppGraph): TeamService? {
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
                        androidx.compose.material3.Switch(enabled, { enabled = it })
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
                            androidx.compose.material3.Switch(logOn, { logOn = it })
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
    "layer.create" to R.string.ai_action_layer_create,
    "layer.rename" to R.string.ai_action_layer_rename,
    "layer.delete" to R.string.ai_action_layer_delete,
    "layer.display" to R.string.ai_action_layer_display,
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
    "feature.geometry" to R.string.ai_action_feature_geometry,
    "bookmark.add" to R.string.ai_action_bookmark_add,
    MapActions.SHOW_ALL to R.string.tool_show_all,
    MapActions.GO_TO to R.string.ai_action_map_go_to,
    MapActions.NORTH_UP to R.string.tool_north_up,
    MapActions.MEASURE to R.string.ai_action_map_measure,
    "layer.stats" to R.string.tool_statistics,
    "layer.buffer" to R.string.ai_action_layer_buffer,
    org.geocrew.storage.Workspace.LAYER_COPY to R.string.ai_action_layer_copy,
    org.geocrew.storage.Workspace.SIMPLIFY to R.string.ai_action_layer_simplify,
    org.geocrew.storage.Workspace.CLIP to R.string.ai_action_layer_clip,
    org.geocrew.storage.Workspace.COVERAGE to R.string.ai_action_layer_check_coverage,
    org.geocrew.storage.Workspace.CLEAN_COVERAGE to R.string.ai_action_layer_clean_coverage,
    org.geocrew.storage.Workspace.CHECK to R.string.ai_action_layer_check,
    org.geocrew.storage.Workspace.MAKE_VALID to R.string.ai_action_layer_make_valid,
    org.geocrew.storage.Workspace.EXPLODE to R.string.ai_action_layer_explode,
    org.geocrew.storage.Workspace.SWAP_XY to R.string.ai_action_layer_swap_xy,
    org.geocrew.storage.Workspace.SPLIT to R.string.ai_action_layer_split,
    org.geocrew.storage.Workspace.MEASURE to R.string.ai_action_layer_measure,
    org.geocrew.storage.Workspace.CENTROIDS to R.string.ai_action_layer_centroids,
    org.geocrew.storage.Workspace.BOUNDARIES to R.string.ai_action_layer_boundaries,
    org.geocrew.storage.Workspace.POINT_LINES to R.string.ai_action_layer_point_lines,
    org.geocrew.storage.Workspace.LINES_TO_AREAS to R.string.ai_action_layer_lines_to_areas,
    org.geocrew.storage.Workspace.COUNT_POINTS to R.string.ai_action_layer_count_points,
    org.geocrew.storage.Workspace.VERTICES to R.string.ai_action_layer_vertices,
    org.geocrew.storage.Workspace.HULL to R.string.ai_action_layer_hull,
    org.geocrew.storage.Workspace.GRID to R.string.ai_action_layer_grid,
    org.geocrew.storage.Workspace.NEAREST to R.string.ai_action_layer_nearest,
    org.geocrew.storage.Workspace.ALONG to R.string.ai_action_layer_along,
    org.geocrew.storage.Workspace.REVERSE to R.string.ai_action_layer_reverse,
    org.geocrew.storage.Workspace.ENVELOPE to R.string.ai_action_layer_envelope,
    org.geocrew.storage.Workspace.VORONOI to R.string.ai_action_layer_voronoi,
    org.geocrew.storage.Workspace.SMOOTH to R.string.ai_action_layer_smooth,
    org.geocrew.storage.Workspace.CROSSINGS to R.string.ai_action_layer_crossings,
    org.geocrew.storage.Workspace.SEGMENTS to R.string.ai_action_layer_segments,
    org.geocrew.storage.Workspace.ONTO_LINE to R.string.ai_action_layer_onto_line,
    org.geocrew.storage.Workspace.CUT_AT_POINTS to R.string.ai_action_layer_cut_at_points,
    org.geocrew.storage.Workspace.RANDOM_POINTS to R.string.ai_action_layer_random_points,
    org.geocrew.storage.Workspace.SUMMARIZE to R.string.ai_action_layer_summarize,
    org.geocrew.storage.Workspace.THIN to R.string.ai_action_layer_thin,
    org.geocrew.storage.Workspace.CLUSTER to R.string.ai_action_layer_cluster,
    org.geocrew.storage.Workspace.LINE_LENGTH to R.string.ai_action_layer_line_length,
    org.geocrew.storage.Workspace.DEDUPE to R.string.ai_action_layer_dedupe,
    org.geocrew.storage.Workspace.REPROJECT to R.string.ai_action_layer_reproject,
    org.geocrew.storage.Workspace.FILL_HOLES to R.string.ai_action_layer_fill_holes,
    org.geocrew.storage.Workspace.COLLECT to R.string.ai_action_layer_collect,
    org.geocrew.storage.Workspace.DROP_SMALL to R.string.ai_action_layer_drop_small,
    org.geocrew.storage.Workspace.DELAUNAY to R.string.ai_action_layer_delaunay,
    org.geocrew.storage.Workspace.MIN_CIRCLE to R.string.ai_action_layer_min_circle,
    org.geocrew.storage.Workspace.MEAN_CENTRE to R.string.ai_action_layer_mean_centre,
    org.geocrew.storage.Workspace.ORIENTED_BOX to R.string.ai_action_layer_oriented_box,
    org.geocrew.storage.Workspace.ELLIPSE to R.string.ai_action_layer_ellipse,
    org.geocrew.storage.Workspace.ENDPOINTS to R.string.ai_action_layer_endpoints,
    org.geocrew.storage.Workspace.INSCRIBED to R.string.ai_action_layer_inscribed,
    org.geocrew.storage.Workspace.JOIN_LINES to R.string.ai_action_layer_join_lines,
    org.geocrew.storage.Workspace.CHORDS to R.string.ai_action_layer_chords,
    org.geocrew.storage.Workspace.SHAPE to R.string.ai_action_layer_shape,
    org.geocrew.storage.Workspace.SHIFT to R.string.ai_action_layer_shift,
    org.geocrew.storage.Workspace.CUT_LENGTHS to R.string.ai_action_layer_cut_lengths,
    org.geocrew.storage.Workspace.ROTATE to R.string.ai_action_layer_rotate,
    org.geocrew.storage.Workspace.OFFSET to R.string.ai_action_layer_offset,
    org.geocrew.storage.Workspace.SCALE to R.string.ai_action_layer_scale,
    org.geocrew.storage.Workspace.ERASE to R.string.ai_action_layer_erase,
    org.geocrew.storage.Workspace.INTERSECT to R.string.ai_action_layer_intersect,
    org.geocrew.storage.Workspace.IDENTITY to R.string.ai_action_layer_identity,
    org.geocrew.storage.Workspace.UNION to R.string.ai_action_layer_union,
    org.geocrew.storage.Workspace.SYM_DIFFERENCE to R.string.ai_action_layer_sym_difference,
    org.geocrew.storage.Workspace.MERGE to R.string.ai_action_layer_merge,
    org.geocrew.storage.Workspace.DENSIFY to R.string.ai_action_layer_densify,
    RasterActions.CONTOUR to R.string.ai_action_raster_contour,
    RasterActions.SAMPLE to R.string.ai_action_raster_sample,
    RasterActions.PROFILE to R.string.ai_action_raster_profile,
    RasterActions.ZONAL to R.string.ai_action_raster_zonal,
    RasterActions.SLOPE to R.string.ai_action_raster_slope,
    org.geocrew.storage.Workspace.BEARING_LINES to R.string.ai_action_layer_bearing_lines,
    RasterActions.GRADIENT to R.string.ai_action_raster_gradient,
    org.geocrew.storage.Workspace.JOIN_FIELDS to R.string.ai_action_layer_join_fields,
    RasterActions.CLIMB to R.string.ai_action_raster_climb,
    RasterActions.RELIEF to R.string.ai_action_raster_relief,
    org.geocrew.storage.Workspace.NUMBER to R.string.ai_action_layer_number,
    org.geocrew.storage.Workspace.JOIN_LOCATION to R.string.ai_action_layer_join_location,
    RasterActions.HIKE to R.string.ai_action_raster_hike,
    org.geocrew.storage.Workspace.APPARENT_DIP to R.string.ai_action_layer_apparent_dip,
    org.geocrew.storage.Workspace.ATTITUDE_MEAN to R.string.ai_action_layer_attitude_mean,
    org.geocrew.storage.Workspace.FOLD_AXIS to R.string.ai_action_layer_fold_axis,
    org.geocrew.storage.Workspace.COUNT_BY to R.string.ai_action_layer_count_by,
    org.geocrew.storage.Workspace.DENSITY to R.string.ai_action_layer_density,
    RasterActions.ROUTE to R.string.ai_action_raster_route,
    org.geocrew.storage.Workspace.IDW to R.string.ai_action_layer_idw,
    org.geocrew.storage.Workspace.KERNEL_DENSITY to R.string.ai_action_layer_kernel_density,
    org.geocrew.storage.Workspace.THIESSEN_MEAN to R.string.ai_action_layer_thiessen_mean,
    org.geocrew.storage.Workspace.NEAREST_NEIGHBOURS to R.string.ai_action_layer_nearest_neighbours,
    org.geocrew.storage.Workspace.LINE_DENSITY to R.string.ai_action_layer_line_density,
    org.geocrew.storage.Workspace.POINT_STEPS to R.string.ai_action_layer_point_steps,
    org.geocrew.storage.Workspace.HUB_LINES to R.string.ai_action_layer_hub_lines,
    org.geocrew.storage.Workspace.RANDOM_SUBSET to R.string.ai_action_layer_random_subset,
    org.geocrew.storage.Workspace.BEARING_POINTS to R.string.ai_action_layer_bearing_points,
    org.geocrew.storage.Workspace.LOCATE_ALONG to R.string.ai_action_layer_locate_along,
    org.geocrew.storage.Workspace.COORDINATE_FIELDS to R.string.ai_action_layer_coordinate_fields,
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

// A step's values as a short line for the card, the long ones cut: the step's label says what they are.
private fun paramsText(params: JsonObject): String = params.values.joinToString(" · ") { v ->
    ((v as? JsonPrimitive)?.contentOrNull ?: v.toString()).take(40)
}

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
