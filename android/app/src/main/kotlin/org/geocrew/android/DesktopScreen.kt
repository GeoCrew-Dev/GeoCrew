package org.geocrew.android

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.storage.ChatActions
import org.geocrew.storage.DesktopActions
import org.geocrew.storage.StatsActions

/**
 * Opening the team's data in QGIS on a computer (protocol v1 17): the address,
 * how to fill it in, what will not be there, and the read-only tokens, each
 * made here, shown once, and ended here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DesktopScreen(graph: AppGraph, project: String, onBack: () -> Unit) {
    var got by remember { mutableStateOf<JsonObject?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var asks by remember { mutableIntStateOf(0) }
    var naming by rememberSaveable { mutableStateOf(false) }
    // The token just made: the server gives it this once, so turning the phone must not lose it.
    var made by rememberSaveable { mutableStateOf<String?>(null) }
    var ending by remember { mutableStateOf<JsonObject?>(null) }
    val scope = rememberCoroutineScope()
    val offline = stringResource(R.string.desktop_offline)
    val old = stringResource(R.string.desktop_old_server)
    val tooMany = stringResource(R.string.desktop_too_many)
    val sync = syncTexts()
    fun says(done: Outcome) = when ((done as? Outcome.Failed)?.code) {
        ChatActions.OFFLINE -> offline
        StatsActions.OLD_SERVER -> old
        DesktopActions.TOO_MANY -> tooMany
        else -> sync.of(done)
    }

    LaunchedEffect(project, asks) {
        busy = true
        graph.open(project)
        val done = graph.invoke(DesktopActions.LIST)
        busy = false
        if (done is Outcome.Done) {
            got = done.output as JsonObject
            failure = null
        } else if (!overtaken(done)) failure = says(done)
    }
    // [then] hears what came of it; the list is read again whatever did.
    fun act(id: String, key: String, value: String, then: (JsonObject) -> Unit) = scope.launch {
        busy = true
        val done = graph.invoke(id, buildJsonObject { put(key, value) })
        busy = false
        if (done is Outcome.Done) {
            then(done.output as JsonObject)
            asks++
        } else if (!overtaken(done)) failure = says(done)
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.desktop_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = {
                    if (busy) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(24.dp), strokeWidth = 3.dp)
                    HelpButton(Help.DESKTOP)
                },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            failure?.let { item(key = "failure") { Text(it, color = MaterialTheme.colorScheme.error) } }
            val shown = got ?: return@LazyColumn
            if (shown.text("may") != "true") {
                item(key = "none") { Text(stringResource(R.string.desktop_may_not)) }
            } else {
                item(key = "address") {
                    Title(stringResource(R.string.desktop_address))
                    Copied(shown.text("address").orEmpty())
                    Text(stringResource(R.string.desktop_steps), style = MaterialTheme.typography.bodyMedium)
                }
                for ((key, says) in listOf("own" to R.string.desktop_own, "none" to R.string.desktop_none, "unread" to R.string.desktop_unread)) {
                    val names = (shown[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    if (names.isNotEmpty()) item(key = key) { Text(stringResource(says, names.joinToString(stringResource(R.string.desktop_and))), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
            val tokens = shown.objects("tokens")
            item(key = "tokens") { Title(stringResource(R.string.desktop_tokens)) }
            if (tokens.isEmpty()) item(key = "no-tokens") { Text(stringResource(R.string.desktop_no_tokens)) }
            items(tokens, key = { it.text("id").orEmpty() }) { t ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.text("name").orEmpty(), style = MaterialTheme.typography.bodyLarge)
                        val whose = if (t.text("me") == "true") null else t.text("member") ?: stringResource(R.string.task_someone_left)
                        val used = t.text("used")?.let { stringResource(R.string.desktop_used, timeText(it)) } ?: stringResource(R.string.desktop_unused)
                        Text(listOfNotNull(whose, used).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton(onClick = { ending = t }, enabled = !busy) { Icon(Icons.Rounded.Delete, stringResource(R.string.desktop_end_one, t.text("name").orEmpty())) }
                }
            }
            if (shown.text("may") == "true") item(key = "new") {
                Button(onClick = { naming = true }, enabled = !busy) {
                    Icon(Icons.Rounded.Add, null, Modifier.padding(end = 8.dp).size(18.dp))
                    Text(stringResource(R.string.desktop_new))
                }
            }
        }
    }
    if (naming) NameDialog(onDismiss = { naming = false }) { name ->
        naming = false
        act(DesktopActions.CREATE, "name", name) { made = it.text("token") }
    }
    made?.let { token -> TokenDialog(token, got?.text("address").orEmpty()) { made = null } }
    ending?.let { t ->
        AppDialog(
            onDismissRequest = { ending = null },
            title = { Text(stringResource(R.string.desktop_end_title, t.text("name").orEmpty())) },
            text = { Text(stringResource(R.string.desktop_end_body)) },
            confirmButton = {
                TextButton(onClick = {
                    ending = null
                    act(DesktopActions.REVOKE, "id", t.text("id").orEmpty()) {}
                }) { Text(stringResource(R.string.desktop_end), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { ending = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))

// Something to take to the computer: it can be selected, and copied with a tap.
@Composable
private fun Copied(text: String) {
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SelectionContainer(Modifier.weight(1f)) { Text(text, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace) }
        IconButton(onClick = { clipboard.setText(AnnotatedString(text)) }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.copy)) }
    }
}

@Composable
private fun NameDialog(onDismiss: () -> Unit, onName: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Key, null) },
        title = { Text(stringResource(R.string.desktop_new)) },
        text = {
            OutlinedTextField(
                name, { if (it.length <= 64) name = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text(stringResource(R.string.desktop_name)) },
                supportingText = { Text(stringResource(R.string.desktop_name_hint)) },
            )
        },
        confirmButton = { TextButton(onClick = { onName(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.desktop_make)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// Shown this once: a tap beside it or a step back does not close it, only its button.
@Composable
private fun TokenDialog(token: String, address: String, onDone: () -> Unit) {
    AppDialog(
        onDismissRequest = {},
        icon = { Icon(Icons.Rounded.Key, null) },
        title = { Text(stringResource(R.string.desktop_made)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.desktop_once), color = MaterialTheme.colorScheme.error)
                Text(stringResource(R.string.desktop_token), style = MaterialTheme.typography.labelMedium)
                Copied(token)
                Text(stringResource(R.string.desktop_address), style = MaterialTheme.typography.labelMedium)
                Copied(address)
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.desktop_noted)) } },
    )
}

@Composable
private fun timeText(at: String): String {
    val locale = LocalConfiguration.current.locales[0]
    return runCatching {
        Instant.parse(at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale))
    }.getOrDefault(at)
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
