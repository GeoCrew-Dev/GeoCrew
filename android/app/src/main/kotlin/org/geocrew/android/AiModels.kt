package org.geocrew.android

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import org.geocrew.core.ai.Effort
import org.geocrew.core.ai.ModelConfig
import org.geocrew.core.ai.ModelSet

/**
 * The models the user brings (ADR 0011), the one in use first among equals, kept in the app's own preferences (the app is
 * left out of backups), and the services the user agreed to send their words to.
 */
class AiSettings(context: Context) {
    private val prefs = context.getSharedPreferences("geocrew-ai", Context.MODE_PRIVATE)

    var models by mutableStateOf(readModels())
        private set
    var chosen by mutableStateOf(prefs.getInt(CHOSEN, 0))
        private set

    /** The model in use; null until one is set. */
    val current: ModelSet? get() = models.getOrNull(chosen) ?: models.firstOrNull()

    /** The model in use as the client needs it. */
    val config: ModelConfig? get() = current?.config

    /** Its name, empty until one is set. */
    val model: String get() = current?.model.orEmpty()

    /** Its service's host name, for saying where words go. */
    val host: String get() = hostOf(current?.baseUrl.orEmpty())

    /** The page of the models is open, and what is being typed there: kept here for the phone to turn, or to turn dark. */
    var asking by mutableStateOf(false)
    internal var draft by mutableStateOf<ModelDraft?>(null)

    // Before there could be several, there was one.
    private fun readModels(): List<ModelSet> = prefs.getString(MODELS, null)?.let(ModelSet::read)
        ?: listOf(BASE_URL, KEY, MODEL).map { prefs.getString(it, "").orEmpty() }.takeIf { m -> m.none { it.isBlank() } }?.let { (url, key, model) -> listOf(ModelSet(url, key, model)) }.orEmpty()

    /** [model] at [at] among the models, or after them all; it is the one in use from then on. */
    fun put(at: Int?, model: ModelSet) {
        val i = at?.takeIf { it in models.indices } ?: models.size
        keep(if (i < models.size) models.toMutableList().also { it[i] = model } else models + model, i)
    }

    fun remove(at: Int) = keep(models.filterIndexed { i, _ -> i != at }, if (chosen > at) chosen - 1 else if (chosen == at) 0 else chosen)

    fun choose(at: Int) = keep(models, at)

    private fun keep(now: List<ModelSet>, use: Int) {
        models = now
        chosen = use
        prefs.edit().putString(MODELS, ModelSet.write(now)).putInt(CHOSEN, use).remove(BASE_URL).remove(KEY).remove(MODEL).apply()
    }

    /** One model and no other; none when [baseUrl] is empty. */
    fun set(baseUrl: String, model: String, key: String) = keep(if (baseUrl.isBlank()) emptyList() else listOf(ModelSet(baseUrl.trim(), key.trim(), model.trim())), 0)

    /** How hard the model in use is to think; null leaves it to the service. */
    fun think(effort: String?) {
        val i = models.indexOf(current ?: return)
        keep(models.toMutableList().also { it[i] = it[i].copy(effort = effort) }, i)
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

    /** What agreeing to the user's own service is kept as: with what goes there, so that they are asked again when that grows. */
    val agreement: String get() = "$host|$SENT"

    private var agreed = prefs.getStringSet(AGREED, null).orEmpty().toSet()

    /** The user agreed to their words going to [service]: the user's own ([agreement]), or the team's. */
    fun agree(service: String) {
        agreed = if (service.isEmpty()) emptySet() else (agreed + service).toList().takeLast(MOST_AGREED).toSet()
        prefs.edit().putStringSet(AGREED, agreed).apply()
    }

    /** Whether the user agreed to a service that [fits]. */
    fun agreedTo(fits: (String) -> Boolean): Boolean = agreed.any(fits)

    companion object {
        /** What is sent beside the user's words: the names of the project, its layers and fields, and which feature is selected (ADR 0028). */
        const val SENT = "names+fields+selected+rules"

        private const val MOST_AGREED = 30
        private const val MODELS = "models"
        private const val CHOSEN = "chosen"
        private const val BASE_URL = "base_url"
        private const val MODEL = "model"
        private const val KEY = "key"
        private const val AGREED = "agreed"
        private const val USE_MONTH = "use_month"
        private const val USE_CALLS = "use_calls"
        private const val USE_TOKENS = "use_tokens"
    }
}

internal fun hostOf(url: String): String = runCatching { Uri.parse(url).host }.getOrNull().orEmpty()

/** A model as it is being typed: the [at]th, or a new one; [more] of its settings are shown. */
internal data class ModelDraft(
    val at: Int?,
    val baseUrl: String = "https://",
    val model: String = "",
    val key: String = "",
    val context: String = ModelSet.CONTEXT.toString(),
    val reply: String = ModelSet.REPLY.toString(),
    val stream: Boolean = true,
    val efforts: List<Effort> = Effort.USUAL,
    val effort: String? = null,
    val more: Boolean = false,
) {
    constructor(at: Int, m: ModelSet) : this(at, m.baseUrl, m.model, m.key, m.contextTokens.toString(), m.maxTokens.toString(), m.stream, m.efforts, m.effort)

    val contextTokens = context.toIntOrNull()?.takeIf { it in ModelSet.CONTEXTS }

    // Half of what it takes at most: the rest is for what it is asked.
    val replyTokens = reply.toIntOrNull()?.takeIf { r -> r in ModelSet.REPLIES && contextTokens?.let { r <= it / 2 } != false }

    /** The model; null while something is missing or wrong. */
    fun made(): ModelSet? {
        if (!safeAddress(baseUrl.trim()) || model.isBlank() || key.isBlank() || !keySigns(key.trim())) return null
        return ModelSet(baseUrl.trim(), key.trim(), model.trim(), contextTokens ?: return null, replyTokens ?: return null, stream, efforts, effort?.takeIf { e -> efforts.any { it.name == e } })
    }
}

/** What a level of thinking is called: the usual ones in the user's language, others as the user named them. */
@Composable
internal fun effortName(name: String): String = when (name) {
    "low" -> stringResource(R.string.ai_effort_low)
    "medium" -> stringResource(R.string.ai_effort_medium)
    "high" -> stringResource(R.string.ai_effort_high)
    else -> name
}

/** The user's models: which one is in use, and setting them; with none yet, setting the first at once. */
@Composable
fun AiModelsDialog(settings: AiSettings) {
    val close = {
        settings.asking = false
        settings.draft = null
    }
    val draft = settings.draft ?: if (settings.models.isEmpty()) ModelDraft(null) else null
    if (draft != null) {
        ModelDialog(draft, settings) { if (settings.models.isEmpty()) close() else settings.draft = null }
        return
    }
    AppDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(R.string.ai_model_title)) },
        text = {
            Column {
                settings.models.forEachIndexed { i, m ->
                    val on = m === settings.current
                    Row(Modifier.fillMaxWidth().selectable(selected = on, role = Role.RadioButton) { settings.choose(i) }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = on, onClick = null)
                        Column(Modifier.weight(1f)) {
                            Text(m.model)
                            Text(hostOf(m.baseUrl), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { settings.draft = ModelDraft(i, m) }) { Icon(Icons.Rounded.Edit, stringResource(R.string.ai_model_change)) }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = { settings.draft = ModelDraft(null) }) { Text(stringResource(R.string.ai_model_add)) } },
        confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.ok)) } },
    )
}

/** One model: its address, name and key, shown as dots, and under "more" how much it takes and answers and how it thinks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelDialog(d: ModelDraft, settings: AiSettings, onDone: () -> Unit) {
    var removing by rememberSaveable { mutableStateOf(false) }
    // The level being changed: its place among them, or one past the last.
    var level by rememberSaveable { mutableStateOf<Int?>(null) }
    fun set(now: ModelDraft) {
        settings.draft = now
    }
    AppDialog(
        onDismissRequest = onDone,
        twoPane = true,
        icon = { Icon(Icons.Rounded.AutoAwesome, null) },
        title = { Text(stringResource(if (d.at == null) R.string.ai_model_title else R.string.ai_model_change)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ai_model_how), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(d.baseUrl, { set(d.copy(baseUrl = it)) }, label = { Text(stringResource(R.string.ai_model_address)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
                OutlinedTextField(d.model, { set(d.copy(model = it)) }, label = { Text(stringResource(R.string.ai_model_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    d.key, { set(d.copy(key = it)) }, label = { Text(stringResource(R.string.ai_model_key)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    isError = !keySigns(d.key.trim()), supportingText = if (keySigns(d.key.trim())) null else ({ Text(stringResource(R.string.ai_key_signs)) }),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth(),
                )
                if (!d.more) {
                    TextButton(onClick = { set(d.copy(more = true)) }) { Text(stringResource(R.string.ai_model_more)) }
                } else {
                    OutlinedTextField(
                        d.context, { v -> set(d.copy(context = v.filter(Char::isDigit).take(7))) }, label = { Text(stringResource(R.string.ai_model_context)) }, singleLine = true, isError = d.contextTokens == null,
                        supportingText = { Text(if (d.contextTokens == null) stringResource(R.string.ai_model_between, ModelSet.CONTEXTS.first, ModelSet.CONTEXTS.last) else stringResource(R.string.ai_model_context_how)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    )
                    val most = minOf(ModelSet.REPLIES.last, (d.contextTokens ?: ModelSet.CONTEXT) / 2)
                    OutlinedTextField(
                        d.reply, { v -> set(d.copy(reply = v.filter(Char::isDigit).take(6))) }, label = { Text(stringResource(R.string.ai_model_reply)) }, singleLine = true, isError = d.replyTokens == null,
                        supportingText = { Text(if (d.replyTokens == null) stringResource(R.string.ai_model_between, ModelSet.REPLIES.first, most) else stringResource(R.string.ai_model_reply_how)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth().toggleable(d.stream, role = Role.Switch) { set(d.copy(stream = it)) }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.ai_model_stream), Modifier.weight(1f))
                        Switch(checked = d.stream, onCheckedChange = null)
                    }
                    Text(stringResource(R.string.ai_effort), style = MaterialTheme.typography.labelLarge)
                    Text(stringResource(R.string.ai_effort_how), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        d.efforts.forEachIndexed { i, e -> AssistChip(onClick = { level = i }, label = { Text(effortName(e.name)) }) }
                        AssistChip(onClick = { level = d.efforts.size }, label = { Text(stringResource(R.string.ai_effort_add)) }, leadingIcon = { Icon(Icons.Rounded.Add, null) })
                    }
                    if (d.at != null) TextButton(onClick = { removing = true }) { Text(stringResource(R.string.ai_model_delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            val made = d.made()
            TextButton(enabled = made != null, onClick = {
                settings.put(d.at, made!!)
                settings.draft = null
                settings.asking = false
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.cancel)) } },
    )
    level?.let { i ->
        EffortDialog(d.efforts.getOrNull(i), taken = d.efforts.map { it.name } - listOfNotNull(d.efforts.getOrNull(i)?.name).toSet(), onDismiss = { level = null }) { e ->
            level = null
            set(d.copy(efforts = d.efforts.toMutableList().also { l -> if (i < l.size) l.removeAt(i); if (e != null) l.add(minOf(i, l.size), e) }))
        }
    }
    if (removing) {
        AppDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.ai_model_delete_title, d.model)) },
            text = { Text(stringResource(R.string.ai_model_delete_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = false
                    d.at?.let(settings::remove)
                    settings.draft = null
                    if (settings.models.isEmpty()) settings.asking = false
                }) { Text(stringResource(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** A level of thinking: what it is called and what goes with each request; null for one that goes. */
@Composable
private fun EffortDialog(level: Effort?, taken: List<String>, onDismiss: () -> Unit, onDone: (Effort?) -> Unit) {
    val shown = level?.let { effortName(it.name) }.orEmpty()
    var name by rememberSaveable { mutableStateOf(shown) }
    var extra by rememberSaveable { mutableStateOf(level?.extra?.toString().orEmpty()) }
    val made = remember(extra) { Effort.extra(extra) }
    // A usual one keeps its own name while the user leaves it as it is shown, to be said in the app's language.
    val called = if (level != null && name == shown) level.name else name.trim()
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.ai_effort)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it.take(20) }, label = { Text(stringResource(R.string.ai_effort_name)) }, singleLine = true, isError = called in taken, supportingText = if (called in taken) ({ Text(stringResource(R.string.ai_effort_taken)) }) else null, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(extra, { extra = it.take(2_000) }, label = { Text(stringResource(R.string.ai_effort_extra)) }, isError = made == null && extra.isNotBlank(), supportingText = { Text(stringResource(if (made == null && extra.isNotBlank()) R.string.ai_effort_bad else R.string.ai_effort_extra_how)) }, modifier = Modifier.fillMaxWidth())
                if (level != null) TextButton(onClick = { onDone(null) }) { Text(stringResource(R.string.ai_effort_delete), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = made != null && called.isNotEmpty() && called !in taken, onClick = { onDone(Effort(called, made!!)) }) { Text(stringResource(R.string.ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
