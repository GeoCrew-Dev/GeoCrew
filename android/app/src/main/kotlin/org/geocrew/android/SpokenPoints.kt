package org.geocrew.android

import android.Manifest
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlin.math.roundToInt
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.ai.Dictated
import org.geocrew.core.ai.Dictation
import org.geocrew.core.ai.ModelSet
import org.geocrew.core.ai.Order
import org.geocrew.core.ai.Takes
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.PointNumbers
import org.geocrew.core.project.Templates
import org.geocrew.storage.Workspace

/** Where the sound of speech goes, asked before the first goes there; what it needs is said, and the microphone asked for. [onReady] once it may begin. */
@Composable
internal fun SpeechAsks(settings: SpeechSettings, ears: Ears, onDismiss: () -> Unit, onReady: () -> Unit) {
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) onReady() else onDismiss() }
    val service = settings.service
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Mic, null) },
        title = { Text(stringResource(R.string.speech)) },
        text = {
            Text(
                when {
                    service != null -> stringResource(R.string.speech_goes_service, hostOf(service.baseUrl))
                    !ears.able -> stringResource(R.string.speech_none)
                    ears.stays -> stringResource(R.string.speech_stays)
                    else -> stringResource(R.string.speech_goes_phone)
                },
            )
        },
        confirmButton = {
            if (ears.able) TextButton(onClick = {
                settings.agree(ears.stays)
                ask.launch(Manifest.permission.RECORD_AUDIO)
            }) { Text(stringResource(R.string.ai_agree)) }
            else TextButton(onClick = {
                onDismiss()
                settings.asking = true
            }) { Text(stringResource(R.string.speech_settings)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Holding a finger down talks, letting go ends it, wherever the finger has slipped to by then. A touch in passing, of a glove
 * or in a pocket, is no talking ([short]). A screen reader, which cannot hold, begins with one press and ends with another.
 */
internal fun Modifier.talks(ears: Ears, label: String, begin: () -> Unit, end: () -> Unit, short: () -> Unit): Modifier = this
    .semantics {
        role = Role.Button
        contentDescription = label
        onClick {
            if (ears.phase == Ears.Phase.LISTENING) end() else begin()
            true
        }
    }
    .pointerInput(ears) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val begun = ears.phase == Ears.Phase.LISTENING
            if (!begun) begin()
            var up = down.uptimeMillis
            do {
                val e = awaitPointerEvent()
                e.changes.forEach { it.consume() }
                up = e.changes.maxOf { it.uptimeMillis }
            } while (e.changes.any { it.pressed })
            if (ears.phase == Ears.Phase.LISTENING) if (!begun && up - down.uptimeMillis < SHORT_MS) short() else end()
        }
    }

private const val SHORT_MS = 400L

/** The button beside the assistant's field: what is said while it is held is put in the field, to be looked at and sent. */
@Composable
internal fun MicButton(graph: AppGraph, onWords: (String) -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val settings = graph.speech
    val chinese = AppLanguage.speaking(context) != "en"
    val ears = remember { Ears(context, settings) }
    var asks by remember { mutableStateOf(false) }
    var why by remember { mutableStateOf<Int?>(null) }
    val take by rememberUpdatedState(onWords)
    DisposableEffect(ears) {
        ears.onWords = { words, no ->
            view.performHapticFeedback(if (words != null) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
            if (words != null) take(words) else why = no
        }
        onDispose { ears.close() }
    }
    val on = ears.phase == Ears.Phase.LISTENING
    Surface(shape = CircleShape, color = if (on) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondaryContainer, contentColor = if (on) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onSecondaryContainer) {
        Box(
            Modifier.size(48.dp).talks(
                ears, stringResource(if (on) R.string.speech_end else R.string.speech_hold),
                begin = {
                    if (!settings.ready(ears.stays) || !ears.able) asks = true else {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        ears.begin(chinese)
                    }
                },
                end = ears::end,
                short = {
                    ears.cancel()
                    why = R.string.speech_too_short
                },
            ),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Mic, null) }
    }
    if (asks) SpeechAsks(settings, ears, onDismiss = { asks = false }, onReady = { asks = false })
    why?.let { MessageDialog(stringResource(it)) { why = null } }
    if (settings.asking) SpeechDialog(graph) { settings.asking = false }
}

/** Who turns speech into words, and how much of an answer is read out. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeechDialog(graph: AppGraph, onDismiss: () -> Unit) {
    val settings = graph.speech
    val now = settings.service ?: graph.ai.current
    var own by rememberSaveable { mutableStateOf(settings.service != null) }
    var address by rememberSaveable { mutableStateOf(now?.baseUrl ?: "https://") }
    var model by rememberSaveable { mutableStateOf(settings.service?.model ?: "whisper-1") }
    var key by remember { mutableStateOf(now?.key.orEmpty()) }
    val good = !own || (safeAddress(address.trim()) && model.isNotBlank() && key.isNotBlank() && keySigns(key.trim()))
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.RecordVoiceOver, null) },
        title = { Text(stringResource(R.string.speech)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.speech_who), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !own, onClick = { own = false }, label = { Text(stringResource(R.string.speech_phone)) })
                    FilterChip(selected = own, onClick = { own = true }, label = { Text(stringResource(R.string.speech_service)) })
                }
                Text(stringResource(if (own) R.string.speech_service_how else R.string.speech_phone_how), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (own) {
                    OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ai_model_address)) }, singleLine = true)
                    OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ai_model_name)) }, singleLine = true)
                    OutlinedTextField(
                        key, { key = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.ai_model_key)) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        isError = !keySigns(key.trim()), supportingText = if (keySigns(key.trim())) null else ({ Text(stringResource(R.string.ai_key_signs)) }),
                    )
                }
                Text(stringResource(R.string.speech_aloud), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (a in Aloud.entries) FilterChip(
                        selected = settings.aloud == a, onClick = { settings.read(a) },
                        label = { Text(stringResource(when (a) { Aloud.NOTHING -> R.string.speech_aloud_nothing; Aloud.RESULT -> R.string.speech_aloud_result; Aloud.ALL -> R.string.speech_aloud_all })) },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(enabled = good, onClick = {
                settings.use(if (own) ModelSet(address.trim(), key.trim(), model.trim()) else null)
                onDismiss()
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * Points noted one after another by speaking, in gloves and without looking (ADR 0011): the whole lower part of the page is
 * the button, and so are the volume keys. Held, it takes where the phone is and listens; let go, the point is added to the
 * layer picked, and what was understood is read out. "撤销" takes the last one back, "再说一遍" says it again, "结束" ends.
 * [onAdd] adds a point and gives its fid, null when it could not be.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SpokenPointsDialog(graph: AppGraph, layers: List<String>, first: String?, namesOf: (String) -> List<String?>, onAdd: suspend (layer: String, values: JsonObject, at: Position) -> Long?, onUndo: suspend () -> Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val settings = graph.speech
    val chinese = AppLanguage.speaking(context) != "en"
    val ears = remember { Ears(context, settings) }
    val mouth = remember { Mouth(context) }
    var layer by rememberSaveable { mutableStateOf(first?.takeIf { it in layers } ?: layers.singleOrNull()) }
    var fields by remember { mutableStateOf<List<FormField>>(emptyList()) }
    var known by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    var told by rememberSaveable { mutableStateOf("") }
    var added by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var asks by remember { mutableStateOf(false) }
    var fix by remember { mutableStateOf<Deferred<Fix?>?>(null) }
    var adding by remember { mutableStateOf(false) }
    val words = SpokenWords(
        added = stringResource(R.string.spoken_added), noFix = stringResource(R.string.spoken_no_fix), failed = stringResource(R.string.spoken_failed), undone = stringResource(R.string.spoken_undone),
        nothing = stringResource(R.string.spoken_nothing_to_undo), change = stringResource(R.string.spoken_change), unsure = stringResource(R.string.spoken_unsure), metres = stringResource(R.string.spoken_metres), separator = stringResource(R.string.list_separator),
    )

    fun say(text: String) {
        told = text
        mouth.say(text, chinese)
    }

    LaunchedEffect(layer) {
        val name = layer ?: return@LaunchedEffect
        fields = formFields((graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", name) }) as? Outcome.Done)?.output as? JsonObject)
        known = fields.filter { it.type == "string" }.associate { f ->
            f.name to (f.options?.toSet() ?: ((graph.invoke(Workspace.FIELD_VALUES, buildJsonObject { put("layer", name); put("field", f.name) }) as? Outcome.Done)?.output as? JsonObject)
                ?.let { v -> (v["values"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("value") as? JsonPrimitive)?.contentOrNull }.toSet() }.orEmpty())
        }
    }

    // One point from what was said. Said to nobody's loss: with no position the words stay on the page, to be said again.
    fun point(said: String) {
        val into = layer ?: return
        val where = fix
        adding = true
        scope.launch {
            try {
                val names = fields.map { it.name }
                val called = nameField(names)
                val notes = Templates.all.firstNotNullOfOrNull { it.column(Templates.DESCRIPTION, names) }
                val takes = fields.map { it.name to when (it.type) { "integer" -> Takes.WHOLE; "real" -> Takes.NUMBER; "string" -> Takes.TEXT; else -> Takes.OTHER } }
                val read = Dictation(takes, known - listOfNotNull(called).toSet(), notes).read(said)
                val at = where?.await()
                if (at == null) {
                    view.performHapticFeedback(HapticFeedbackConstants.REJECT)
                    return@launch say(words.noFix + " " + said)
                }
                val values = LinkedHashMap(read.values)
                if (called != null && called !in values) values[called] = JsonPrimitive(PointNumbers.next(namesOf(into) + added))
                val name = called?.let { values[it]?.contentOrNull }.orEmpty()
                val fid = onAdd(into, JsonObject(values), Position(at.longitude, at.latitude, org.geocrew.storage.Crs.LONGITUDE_LATITUDE))
                view.performHapticFeedback(if (fid != null) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.REJECT)
                if (fid == null) return@launch say(words.failed + " " + said)
                added = added + name
                say(words.of(name, read, called, notes, at.accuracy))
            } finally {
                adding = false
            }
        }
    }

    fun undo() {
        if (added.isEmpty()) return say(words.nothing)
        scope.launch {
            val name = added.last()
            if (onUndo()) {
                added = added.dropLast(1)
                say(words.undone.format(name))
            } else {
                say(words.failed)
            }
        }
    }

    DisposableEffect(ears) {
        val wasOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = wasOn
            ears.close()
            mouth.close()
        }
    }
    val texts = mapOf(*listOf(R.string.speech_no_mic, R.string.speech_none, R.string.speech_nothing, R.string.speech_offline, R.string.speech_no_language, R.string.speech_failed, R.string.speech_too_short, R.string.speech_refused, R.string.chat_mic_failed, R.string.ai_too_often, R.string.ai_service_down, R.string.ai_offline).map { it to stringResource(it) }.toTypedArray())
    ears.onWords = { said, why ->
        when (said?.let(Dictation::order)) {
            Order.UNDO -> undo()
            Order.AGAIN -> say(told)
            Order.STOP -> onDismiss()
            // Another point here with only what was wrong in the last would leave that one wrong too.
            Order.CHANGE -> say(if (added.isEmpty()) words.nothing else words.change)
            null -> if (said != null) point(said) else {
                view.performHapticFeedback(HapticFeedbackConstants.REJECT)
                say(texts[why].orEmpty())
            }
        }
    }
    fun begin() {
        if (layer == null || adding) return
        if (!settings.ready(ears.stays) || !ears.able) {
            asks = true
            return
        }
        mouth.hush()
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        // Where they stand as they begin to speak, not where they have walked to by the end.
        fix = scope.async { currentFix(context, freshMs = 3_000) }
        // To help a service hear them right: what the layer is made of, and nothing that was noted in it.
        ears.begin(chinese, fields.flatMap { it.options.orEmpty() }.take(40) + fields.map { it.name })
    }
    fun short() {
        ears.cancel()
        fix?.cancel()
        view.performHapticFeedback(HapticFeedbackConstants.REJECT)
        say(texts[R.string.speech_too_short].orEmpty())
    }
    // Whether it was a volume key that began.
    var keyed by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val focus = remember { FocusRequester() }
        LaunchedEffect(layer) { focus.requestFocus() }
        Scaffold(
            Modifier.focusRequester(focus).focusable().onPreviewKeyEvent { e ->
                if (e.key != Key.VolumeUp && e.key != Key.VolumeDown) return@onPreviewKeyEvent false
                // Held, a key says that it is down again and again.
                if (e.type == KeyEventType.KeyDown && ears.phase == Ears.Phase.READY && e.nativeKeyEvent.repeatCount == 0) {
                    begin()
                    keyed = ears.phase == Ears.Phase.LISTENING
                } else if (e.type == KeyEventType.KeyUp) {
                    val ms = e.nativeKeyEvent.run { eventTime - downTime }
                    if (keyed && ears.phase == Ears.Phase.LISTENING && ms < SHORT_MS) short() else ears.end()
                    keyed = false
                }
                true
            },
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.spoken_title)) },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) } },
                    actions = {
                        IconButton(onClick = { settings.asking = true }) { Icon(Icons.Rounded.RecordVoiceOver, stringResource(R.string.speech_settings)) }
                        HelpButton(Help.SPEAKING)
                    },
                )
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (layers.isEmpty()) Text(stringResource(R.string.tool_no_layer))
                    if (layers.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in layers) FilterChip(selected = l == layer, onClick = { layer = l }, label = { Text(l) })
                    }
                    if (added.isEmpty() && told.isEmpty()) Text(stringResource(R.string.spoken_how), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (told.isNotEmpty()) Text(told, style = MaterialTheme.typography.headlineSmall)
                    if (added.isNotEmpty()) TextButton(onClick = { undo() }) { Text(stringResource(R.string.spoken_undo, added.last())) }
                    if (mouth.silent) Text(stringResource(R.string.spoken_silent), color = MaterialTheme.colorScheme.error)
                }
                val on = ears.phase == Ears.Phase.LISTENING
                val label = stringResource(if (on) R.string.speech_end else R.string.spoken_hold)
                Box(
                    Modifier.fillMaxWidth().weight(1.4f).padding(bottom = 16.dp).clip(RoundedCornerShape(28.dp))
                        .background(if (on) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer)
                        .talks(ears, label, ::begin, ears::end, ::short),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val colour = if (on) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer
                        Icon(Icons.Rounded.Mic, null, Modifier.size(56.dp), tint = colour)
                        Text(
                            when {
                                on -> ears.sofar.ifEmpty { stringResource(R.string.spoken_listening) }
                                ears.phase == Ears.Phase.READING || adding -> stringResource(R.string.spoken_working)
                                else -> stringResource(R.string.spoken_hold)
                            },
                            style = MaterialTheme.typography.titleLarge, color = colour, textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
        if (asks) SpeechAsks(settings, ears, onDismiss = { asks = false }, onReady = { asks = false })
        if (settings.asking) SpeechDialog(graph) { settings.asking = false }
    }
}

/** What is read out of a point, in the user's language. */
private class SpokenWords(val added: String, val noFix: String, val failed: String, val undone: String, val nothing: String, val change: String, val unsure: String, val metres: String, val separator: String) {
    fun of(name: String, read: Dictated, called: String?, notes: String?, accuracy: Float?): String = listOfNotNull(
        added.format(name).trim(),
        *read.values.filterKeys { it != called }.map { (k, v) -> if (k == notes || (v.isString && v.content.none(Char::isDigit))) v.content else "$k ${v.content}" }.toTypedArray(),
        *read.unsure.map { unsure.format(it) }.toTypedArray(),
        accuracy?.let { metres.format(it.roundToInt()) },
    ).joinToString(separator)
}
