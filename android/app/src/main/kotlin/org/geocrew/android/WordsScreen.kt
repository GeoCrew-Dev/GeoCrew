package org.geocrew.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.geology.Ages
import org.geocrew.core.geology.WordList
import org.geocrew.core.geology.WordLists
import org.geocrew.storage.WordActions

/** The phone's word lists as the forms see them, and how a word is put into one. */
internal class Words(val lists: WordLists, val add: (list: String, word: String) -> Unit)

internal val LocalWords = staticCompositionLocalOf { Words(WordLists()) { _, _ -> } }

/** Gives [content] the phone's word lists, as they are now. */
@Composable
internal fun WithWords(graph: AppGraph, content: @Composable () -> Unit) {
    val lists by graph.words.now.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val words = remember(lists) { Words(lists) { list, word -> scope.launch { graph.invoke(WordActions.ADD, wordsOf(list, listOf(word))) } } }
    CompositionLocalProvider(LocalWords provides words, content = content)
}

private fun wordsOf(list: String, words: List<String>, key: String = "words"): JsonObject = buildJsonObject {
    put("list", list)
    putJsonArray(key) { words.forEach { add(it) } }
}

@Composable
private fun chinese(): Boolean = AppLanguage.speaking(LocalContext.current) != "en"

/** The list offered for the field called [name]; null for none. */
@Composable
internal fun wordsFor(name: String): WordList? {
    val lists = LocalWords.current.lists
    val zh = chinese()
    return remember(lists, name, zh) { lists.forField(name, zh) }
}

// As many as a dialog shows at once; the rest are found by typing.
private const val MOST_SHOWN = 80

/**
 * What a form's field comes to with [word] picked: that word instead of one
 * of the [list]'s, or after what was typed before it, "灰色中层状" and then
 * "灰岩".
 */
internal fun withWord(text: String, word: String, list: List<String>): String = text.trim().let { t ->
    if (t.isEmpty() || t in list || Ages.of(t) != null && Ages.of(word) != null) word
    else if (word.first().code > 0x7f) t + word else "$t $word"
}

/** Picks a word of [list] for [field], which holds [text]; what is typed to find one can be put into the list. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WordPicker(list: WordList, field: String, text: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val add = LocalWords.current.add
    var typed by rememberSaveable { mutableStateOf("") }
    val ages = list.id == WordLists.AGES
    // An age is written by its code or its name, as the field is called.
    var code by rememberSaveable { mutableStateOf(listOf("代号", "符号", "code", "symbol").any { it in field.lowercase() }) }
    fun written(word: String): String = if (!ages || ' ' !in word) word else if (code) word.substringBefore(' ') else word.substringAfter(' ')
    val said = typed.trim()
    val found = remember(list, said) { list.words.filter { it.contains(said, ignoreCase = true) } }
    val all = remember(list) { list.words.flatMap { listOf(it, it.substringBefore(' '), it.substringAfter(' ')) } }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(field) },
        // On its side a phone has no room for a title over the list with the keyboard up.
        twoPane = true,
        text = {
            Column {
                OutlinedTextField(typed, { typed = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_words_find)) }, singleLine = true)
                if (ages) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = code, onClick = { code = true }, label = { Text(stringResource(R.string.geo_words_code)) })
                    FilterChip(selected = !code, onClick = { code = false }, label = { Text(stringResource(R.string.geo_words_name)) })
                }
                for (word in found.take(MOST_SHOWN)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPick(withWord(text, written(word), all)) }, verticalAlignment = Alignment.CenterVertically) {
                        if (ages) Swatch(Ages.colorOf(word, LocalWords.current.lists.colors))
                        Text(word)
                    }
                }
                val more = found.size - MOST_SHOWN
                if (more > 0) Text(pluralStringResource(R.plurals.geo_words_more, more, more), style = MaterialTheme.typography.bodySmall)
                // Under those found: with the keyboard up there is little room, and one of them is what is mostly meant.
                if (said.isNotEmpty() && list.words.none { it.equals(said, ignoreCase = true) }) {
                    TextButton(onClick = { add(list.id, said); onPick(withWord(text, said, all)) }) { Text(stringResource(R.string.geo_words_add_this, said)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Swatch(color: Int?, modifier: Modifier = Modifier) {
    Box(modifier.padding(end = 12.dp).size(24.dp).clip(CircleShape).background(color?.let(::Color) ?: Color.Transparent))
}

/** Fills a field's drop-down list from a word list: how a team shares one, as the field's list goes to everybody (protocol v1 7.3). */
@Composable
internal fun WordsToOptions(onWords: (List<String>) -> Unit) {
    val zh = chinese()
    val lists = LocalWords.current.lists.all(zh).filter { it.words.isNotEmpty() }
    PickList(stringResource(R.string.geo_words_fill), lists.map { it.name }, "", required = false, empty = "") { name -> lists.firstOrNull { it.name == name }?.let { onWords(it.words) } }
}

/** The word lists of this phone: their words, the fields they are offered for, words out of a CSV, lists of one's own, and the colours of ages. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun WordsScreen(graph: AppGraph, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zh = chinese()
    val lists = LocalWords.current.lists
    val all = remember(lists, zh) { lists.all(zh) }
    var chosen by rememberSaveable { mutableStateOf(WordLists.ROCKS) }
    val list = all.firstOrNull { it.id == chosen } ?: all.first()
    var word by rememberSaveable { mutableStateOf("") }
    var making by rememberSaveable { mutableStateOf(false) }
    var offering by rememberSaveable { mutableStateOf(false) }
    var dropping by rememberSaveable { mutableStateOf(false) }
    var painting by rememberSaveable { mutableStateOf<String?>(null) }
    // A CSV with several columns, waiting to be told which.
    var csv by remember { mutableStateOf<Pair<File, List<String>>?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    val noWords = stringResource(R.string.geo_words_none_in_file)
    val tooBig = stringResource(R.string.geo_words_file_too_big)
    val unread = stringResource(R.string.geo_words_unread)
    val failed = failures()

    fun run(action: String, params: JsonObject, done: (JsonObject) -> Unit = {}) = scope.launch {
        when (val o = graph.invoke(action, params)) {
            is Outcome.Done -> done(o.output.jsonObject)
            else -> said = when ((o as? Outcome.Failed)?.code) { WordActions.NO_WORDS -> noWords; WordActions.TOO_BIG -> tooBig; else -> failed.of(o) }
        }
    }

    val firstHeading = stringResource(R.string.geo_words_first_heading)
    val firstWord = stringResource(R.string.geo_words_first_word)

    fun import(file: File, column: String?) = run(
        WordActions.IMPORT,
        buildJsonObject { put("list", list.id); put("path", file.path); column?.let { put("column", it) } },
    ) { o ->
        val n = o.getValue("added").jsonPrimitive.int
        val first = (o["first"] as? JsonPrimitive)?.content
        val taken = if ((o["first_is"] as? JsonPrimitive)?.content == "heading") firstHeading else firstWord
        said = context.resources.getQuantityString(R.plurals.geo_words_added, n, n) + first?.let { "\n" + taken.format(it) }.orEmpty()
        file.delete()
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    File.createTempFile("words", ".csv", context.cacheDir).also { f -> checkNotNull(context.contentResolver.openInputStream(uri)).use { from -> f.outputStream().use { from.copyTo(it) } } }
                }.getOrNull()
            }
            val columns = file?.let { f -> withContext(Dispatchers.IO) { runCatching { WordActions.columns(f) }.getOrNull() } }
            when {
                file == null || columns == null -> said = unread
                columns.size > 1 -> csv = file to columns.filter { it.isNotBlank() }
                else -> import(file, null)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.geo_words)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = { HelpButton(Help.WORDS) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding).imePadding(), contentPadding = PaddingValues(16.dp)) {
            item(key = "lists") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (l in all) FilterChip(selected = l.id == list.id, onClick = { chosen = l.id; word = "" }, label = { Text(l.name) })
                        TextButton(onClick = { making = true }) { Text(stringResource(R.string.geo_words_new_list)) }
                    }
                    Text(
                        if (list.fields.isEmpty()) stringResource(R.string.geo_words_no_field) else stringResource(R.string.geo_words_for, list.fields.joinToString(stringResource(R.string.list_separator))),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { offering = true }) { Text(stringResource(R.string.geo_words_fields)) }
                        OutlinedButton(onClick = { pickFile.launch("*/*") }) { Text(stringResource(R.string.geo_words_import)) }
                        TextButton(onClick = { dropping = true }) { Text(stringResource(if (list.id in GIVEN) R.string.geo_words_reset else R.string.geo_words_drop)) }
                    }
                    OutlinedTextField(
                        word, { word = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.geo_words_add)) }, singleLine = true,
                        isError = word.trim().length > WordLists.LONGEST,
                        supportingText = if (word.trim().length > WordLists.LONGEST) ({ Text(stringResource(R.string.geo_words_too_long, WordLists.LONGEST)) }) else null,
                        trailingIcon = {
                            IconButton(onClick = { val w = word; run(WordActions.ADD, wordsOf(list.id, listOf(w))) { word = "" } }, enabled = word.isNotBlank() && word.trim().length <= WordLists.LONGEST) { Icon(Icons.Rounded.Add, stringResource(R.string.geo_words_do_add)) }
                        },
                    )
                    if (list.id == WordLists.AGES) Text(stringResource(R.string.geo_words_tap_colour), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(list.words, key = { "word:$it" }) { w ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    val age = if (list.id == WordLists.AGES) Ages.of(w)?.age else null
                    if (age != null) {
                        val change = stringResource(R.string.geo_words_colour_of, w)
                        Box(Modifier.size(48.dp).clip(CircleShape).clickable(onClickLabel = change, role = Role.Button) { painting = age.code }, contentAlignment = Alignment.Center) { Swatch(Ages.colorOf(age.code, lists.colors), Modifier.padding(start = 12.dp)) }
                    }
                    Text(w, Modifier.weight(1f))
                    IconButton(onClick = { run(WordActions.REMOVE, wordsOf(list.id, listOf(w))) }) { Icon(Icons.Rounded.Close, stringResource(R.string.geo_words_remove, w)) }
                }
            }
        }
    }

    if (making) NamesDialog(stringResource(R.string.geo_words_new_list), stringResource(R.string.geo_words_list_name), "", lines = false, onDismiss = { making = false }) { name ->
        making = false
        // Made with its first words, or empty: then a list with no word yet, which is not offered.
        run(WordActions.ADD, wordsOf(name.trim(), listOf(name.trim()))) { o ->
            val id = o.getValue("list").jsonPrimitive.content
            chosen = id
            run(WordActions.REMOVE, wordsOf(id, listOf(name.trim())))
        }
    }
    if (offering) NamesDialog(stringResource(R.string.geo_words_fields), stringResource(R.string.geo_words_fields_lines), list.fields.joinToString("\n"), lines = true, onDismiss = { offering = false }) { text ->
        offering = false
        run(WordActions.OFFER, wordsOf(list.id, text.lines(), key = "fields"))
    }
    if (dropping) AppDialog(
        onDismissRequest = { dropping = false },
        text = { Text(if (list.id in GIVEN) stringResource(R.string.geo_words_reset_ask, list.name) else stringResource(R.string.geo_words_drop_ask, list.name)) },
        confirmButton = { TextButton(onClick = { dropping = false; run(WordActions.REMOVE, buildJsonObject { put("list", list.id) }) { if (list.id !in GIVEN) chosen = WordLists.ROCKS } }) { Text(stringResource(if (list.id in GIVEN) R.string.geo_words_reset else R.string.geo_words_drop)) } },
        dismissButton = { TextButton(onClick = { dropping = false }) { Text(stringResource(R.string.cancel)) } },
    )
    painting?.let { code ->
        val age = Ages.ALL.first { it.code == code }
        ColorPickerDialog("$code ${if (zh) age.zh else age.en}", Color(lists.colors[code] ?: age.color), onDismiss = { painting = null }, alpha = false) { c ->
            painting = null
            run(WordActions.PAINT, buildJsonObject { put("age", code); put("color", colorHex(c)) })
        }
    }
    csv?.let { (file, columns) ->
        var column by remember(file) { mutableStateOf("") }
        AppDialog(
            onDismissRequest = { csv = null; file.delete() },
            title = { Text(stringResource(R.string.geo_words_import)) },
            text = { PickList(stringResource(R.string.geo_words_which_column), columns, column, required = true, empty = "") { column = it } },
            confirmButton = { TextButton(onClick = { csv = null; import(file, column) }, enabled = column.isNotEmpty()) { Text(stringResource(R.string.geo_words_import)) } },
            dismissButton = { TextButton(onClick = { csv = null; file.delete() }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    said?.let { MessageDialog(it) { said = null } }
}

private val GIVEN = setOf(WordLists.ROCKS, WordLists.AGES)

// A name to type, or several, one a line.
@Composable
private fun NamesDialog(title: String, label: String, start: String, lines: Boolean, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(start) }
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text(label) }, singleLine = !lines, minLines = if (lines) 3 else 1) },
        confirmButton = { TextButton(onClick = { onSave(text) }, enabled = if (lines) text != start else text.isNotBlank() && text.trim().length <= WordLists.LONGEST) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
