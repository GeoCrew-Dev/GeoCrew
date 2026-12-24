package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.LongWork
import org.geocrew.storage.SampleActions
import org.geocrew.storage.Workspace

/** What the samples page makes: labels to stick on them, or the form that goes with them to the laboratory. */
internal enum class SampleOutput(val label: Int) { LABELS(R.string.geo_sample_labels), FORM(R.string.geo_sample_form) }

/** How many places [text] says are used on a sheet of [count]; blank is none, null for what no sheet has. */
internal fun usedPlaces(text: String, count: Int): Int? = if (text.isBlank()) 0 else text.trim().toIntOrNull()?.takeIf { it in 0 until count }

/** The samples of [project] (ADR 0027): labels with QR codes for them, the form for the laboratory, and one found by its label ([onFeature]). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SamplesScreen(graph: AppGraph, project: String, onBack: () -> Unit, onFeature: (layer: String, fid: Long) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var layers by remember { mutableStateOf<List<Pair<String, List<FormField>>>?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var layer by rememberSaveable { mutableStateOf("") }
    var output by rememberSaveable { mutableStateOf(SampleOutput.LABELS) }
    var without by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var perPage by rememberSaveable { mutableIntStateOf(24) }
    var used by rememberSaveable { mutableStateOf("") }
    var format by rememberSaveable { mutableStateOf("xlsx") }
    var sender by rememberSaveable { mutableStateOf("") }
    var person by rememberSaveable { mutableStateOf("") }
    var phone by rememberSaveable { mutableStateOf("") }
    var laboratory by rememberSaveable { mutableStateOf("") }
    var work by remember { mutableStateOf<LongWork?>(null) }
    var made by remember { mutableStateOf<JsonObject?>(null) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var filters by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val nothing = stringResource(R.string.geo_book_nothing)
    val noNumbers = stringResource(R.string.geo_sample_no_numbers)
    val texts = FailureTexts(unsaved = stringResource(R.string.geo_book_unsaved), failed = failures(), start = stringResource(R.string.start_failed))

    LaunchedEffect(project) {
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            layers = emptyList()
            return@LaunchedEffect
        }
        // Only layers with a field for the number: the others have nothing to put on a label.
        val listed = listedLayers(opened.output.jsonObject)
        filters = listed.mapNotNull { l -> l.filter?.let { l.name to it } }.toMap()
        val found = listed.mapNotNull { l ->
            val info = (graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", l.name) }) as? Outcome.Done)?.output as? JsonObject
            val fields = formFields(info)
            (l.name to fields).takeIf { SampleActions.numberField(fields.map { it.name }) != null }
        }
        layers = found
        if (found.none { it.first == layer }) layer = found.singleOrNull()?.first.orEmpty()
    }

    val fields = layers.orEmpty().firstOrNull { it.first == layer }?.second.orEmpty().map { it.name }
    val number = SampleActions.numberField(fields)
    val shown = fields.filter { it != number }
    val places = usedPlaces(used, perPage)
    val exportable = graph.exportable(project)

    fun make() = scope.launch {
        val run = LongWork()
        work = run
        val params = buildJsonObject {
            put("layer", layer)
            putJsonArray("fields") { shown.filter { it !in without }.forEach { add(it) } }
            put("language", AppLanguage.speaking(context))
            if (output == SampleOutput.LABELS) {
                put("per_page", perPage)
                put("skip", places ?: 0)
            } else {
                put("format", format)
                for ((key, text) in listOf("sender" to sender, "person" to person, "phone" to phone, "laboratory" to laboratory)) if (text.isNotBlank()) put(key, text.trim())
            }
        }
        try {
            val outcome = withContext(LongWork.current.asContextElement(run)) { graph.invoke(if (output == SampleOutput.LABELS) SampleActions.LABELS else SampleActions.FORM, params) }
            if (outcome is Outcome.Done) {
                made = outcome.output.jsonObject
            } else {
                failure = when ((outcome as? Outcome.Failed)?.code) {
                    SampleActions.NO_NUMBERS -> noNumbers
                    Workspace.NOTHING_TO_EXPORT -> nothing
                    else -> texts.of(outcome)
                }
            }
        } catch (_: LongWork.Stopped) {
            // Nothing is left of it, and nothing to say.
        } finally {
            work = null
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_samples)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    HelpButton(Help.SAMPLES)
                    // At the top, where the keyboard never lies over it.
                    Button(onClick = { make() }, enabled = layer.isNotEmpty() && exportable && work == null && (output == SampleOutput.FORM || places != null), modifier = Modifier.padding(end = 12.dp)) { Text(stringResource(R.string.geo_book_make)) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (!layers.isNullOrEmpty()) {
                    OutlinedButton(onClick = { scanning = true }) {
                        Icon(Icons.Rounded.QrCodeScanner, null)
                        Text(stringResource(R.string.geo_scan), Modifier.padding(start = 8.dp))
                    }
                }
                if (!exportable) Text(stringResource(R.string.failure_online_project), color = MaterialTheme.colorScheme.error)
                if (layers?.isEmpty() == true && failure == null) Text(stringResource(R.string.geo_sample_no_layer))
                Choices(stringResource(R.string.geo_sample_layer), layers.orEmpty().map { (n, _) -> Triple(n, n == layer) { layer = n } })
                FilterNotes(listOfNotNull(filters[layer]?.let { layer to it }))
                Choices(stringResource(R.string.geo_sample_what), SampleOutput.entries.map { o -> Triple(stringResource(o.label), output == o) { output = o } })
                if (shown.isNotEmpty()) Choices(stringResource(R.string.geo_book_fields), shown.map { f -> Triple(f, f !in without) { without = if (f in without) without - f else without + f } })
                if (output == SampleOutput.LABELS) {
                    Choices(stringResource(R.string.geo_sample_per_page), listOf(10, 24, 40).map { n -> Triple(n.toString(), perPage == n) { perPage = n } })
                    OutlinedTextField(
                        used, { used = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_sample_used)) }, isError = places == null, singleLine = true,
                        supportingText = { Text(stringResource(R.string.geo_sample_used_note, perPage - 1)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                } else {
                    Choices(stringResource(R.string.geo_book_format), listOf("xlsx" to "Excel", "docx" to "Word", "pdf" to "PDF").map { (kind, label) -> Triple(label, format == kind) { format = kind } })
                    Text(stringResource(R.string.geo_sample_by_hand), style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(sender, { sender = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_sample_sender)) }, singleLine = true)
                    OutlinedTextField(person, { person = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_sample_person)) }, singleLine = true)
                    OutlinedTextField(phone, { phone = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_sample_phone)) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
                    OutlinedTextField(laboratory, { laboratory = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_sample_laboratory)) }, singleLine = true)
                }
            }
        }
    }

    if (scanning) {
        SampleScan(graph, onFound = { l, fid ->
            scanning = false
            onFeature(l, fid)
        }, onDismiss = { scanning = false })
    }
    work?.let { PackingDialog(stringResource(R.string.geo_sample_making), it, null) }
    made?.let { m ->
        fun count(key: String) = (m[key] as? JsonPrimitive)?.intOrNull ?: 0
        val file = File(m.getValue("path").jsonPrimitive.content)
        val share = stringResource(R.string.share_title)
        val repeated = (m["repeated"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
        val noNumber = count("no_number")
        val said = listOfNotNull(
            exportedText(file.path, null), pluralStringResource(R.plurals.geo_sample_made, count("samples"), count("samples")),
            if (noNumber > 0) pluralStringResource(if (output == SampleOutput.LABELS) R.plurals.geo_sample_unlabelled else R.plurals.geo_sample_unnumbered, noNumber, noNumber) else null,
            if (repeated.isNotEmpty()) stringResource(R.string.geo_sample_repeated, repeated.take(10).joinToString("  ") + if (repeated.size > 10) " …" else "") else null,
            count("filtered_out").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_filtered_out, it, it) },
            count("not_kept").takeIf { it > 0 }?.let { pluralStringResource(R.plurals.geo_book_not_kept, it, it) },
        )
        ExportedDialog(said.joinToString("\n\n"), onShare = { made = null; share(context, file, share) }, onDismiss = { made = null })
    }
    failure?.let { MessageDialog(it) { failure = null } }
}
