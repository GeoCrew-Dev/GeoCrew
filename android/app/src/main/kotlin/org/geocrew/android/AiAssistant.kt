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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.ai.ModelClient
import org.geocrew.core.ai.ModelConfig
import org.geocrew.core.ai.ModelError
import org.geocrew.core.ai.OfflineCommands
import org.geocrew.core.ai.Plan
import org.geocrew.core.ai.Planner
import org.geocrew.core.ai.Step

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

    fun agree() {
        agreedHost = host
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
    val scope = rememberCoroutineScope()
    val failures = failures()
    val offline = stringResource(R.string.ai_offline)
    val refused = stringResource(R.string.ai_refused)
    val unclear = stringResource(R.string.ai_unclear)
    val doneText = stringResource(R.string.ai_done)
    val noModel = stringResource(R.string.ai_no_model)
    val config = settings.config
    val context = LocalContext.current
    // A step as the user reads it: the action's name in their language where the app has one, else its own.
    fun label(s: Step): String = ACTION_LABELS[s.action]?.let(context::getString) ?: s.name

    fun ask() = scope.launch {
        failure = null
        result = null
        plan = null
        // A few short commands need no model: no signal, no service, nothing sent (ADR 0011).
        OfflineCommands.match(said, graph.registry.specs())?.let {
            plan = it
            return@launch
        }
        if (config == null) {
            failure = noModel
            return@launch
        }
        busy = true
        val asked = withContext(Dispatchers.IO) {
            runCatching {
                // Where the user is: the open project and its layers, so the model names them as they are.
                val about = (graph.invoke(org.geocrew.storage.Workspace.CURRENT) as? Outcome.Done)?.output as? JsonObject
                val where = buildString {
                    about?.get("name")?.let { append("Open project: ").append((it as? JsonPrimitive)?.contentOrNull).append('\n') }
                    val layers = (about?.get("layers") as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull }
                    if (layers.isNotEmpty()) append("Layers: ").append(layers.joinToString(", "))
                }
                val planner = Planner(ModelClient(config!!))
                planner.plan(said.trim(), graph.registry.specs(), where).also {
                    withContext(Dispatchers.Main) { settings.recordUse(planner.usage?.let { (p, r) -> p + r } ?: 0) }
                }
            }
        }
        busy = false
        asked.onSuccess { plan = it }.onFailure { e ->
            failure = when (e) {
                is ModelError -> refused
                is IOException -> offline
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

    // Words go to the service only once the user agreed to that service (ADR 0011: data may leave the country).
    if (config != null && settings.agreedHost != settings.host) {
        AppDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(Icons.Rounded.AutoAwesome, null) },
            title = { Text(stringResource(R.string.map_ai)) },
            text = { Text(stringResource(R.string.ai_notice, settings.host)) },
            confirmButton = { TextButton(onClick = { settings.agree() }) { Text(stringResource(R.string.ai_agree)) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }

    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.map_ai)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (config == null) Text(stringResource(R.string.ai_offline_only), style = MaterialTheme.typography.bodySmall)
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
                if (config == null && plan !is Plan.Do) TextButton(onClick = onSettings) { Text(stringResource(R.string.ai_set_model)) }
                TextButton(onClick = { if (plan is Plan.Do) plan = null else onDismiss() }) {
                    Text(stringResource(if (plan is Plan.Do) R.string.cancel else R.string.close))
                }
            }
        },
    )
}

// The actions people most often ask for, by their names in the user's language; the rest by their own names.
private val ACTION_LABELS = mapOf(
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
