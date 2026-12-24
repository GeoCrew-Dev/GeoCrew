package org.geocrew.android

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.geocrew.core.files.manual.Block
import org.geocrew.core.files.manual.Chapter
import org.geocrew.core.files.manual.Found
import org.geocrew.core.files.manual.Help
import org.geocrew.core.files.manual.Manual
import org.geocrew.core.files.manual.Span
import org.geocrew.core.files.manual.plain

/** The user manual as the app carries it (assets/manual, app/build.gradle.kts), read once in each language. */
internal object Manuals {
    private val read = HashMap<String, Manual>()

    /** The manual in [language], a folder of manual/: zh or en. */
    @Synchronized
    fun of(context: Context, language: String): Manual = read.getOrPut(language) {
        val names = context.assets.list("manual/$language").orEmpty().filter { it.endsWith(".md") }
        Manual.of(names.associateWith { n -> context.assets.open("manual/$language/$n").use { it.readBytes().decodeToString() } })
    }

    /** Where [help] is in the manual in [language]: its chapter, and its section there. */
    fun place(context: Context, help: Help): Pair<Int, Int> = help.chapter to help.section(of(context, "zh")).coerceAtLeast(0)
}

/** A page's "?" ([help]): opens the manual over the page at the section about it; closed, the page is as it was, with what was typed. */
@Composable
fun HelpButton(help: Help) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.HelpOutline, stringResource(R.string.manual_help)) }
    if (open) ManualDialog(help) { open = false }
}

/** The title of a dialog, with the "?" of what it is about ([help]) at its end. */
@Composable
fun TitleWithHelp(title: String, help: Help) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f, fill = false))
        HelpButton(help)
    }
}

/**
 * The user manual, in the app's language, with no signal: its chapters and a search over all of them, or with [help] the
 * section about one page at once.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualDialog(help: Help? = null, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val language = stringResource(R.string.manual_language)
    val manual by produceState<Manual?>(null, language) { value = withContext(Dispatchers.IO) { Manuals.of(context, language) } }
    // Where the reader is and came from, as chapter * 1000 + section; the chapters' list for none.
    var path by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    var opened by rememberSaveable { mutableStateOf(help == null) }
    var query by rememberSaveable { mutableStateOf<String?>(null) }
    // One more each time the reader is sent somewhere: also to the section they are in, after reading on.
    var jumps by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(help) {
        if (opened || help == null) return@LaunchedEffect
        path = listOf(withContext(Dispatchers.IO) { Manuals.place(context, help) }.let { (c, s) -> c * 1000 + s })
        opened = true
    }
    fun go(chapter: Int, section: Int = 0) {
        query = null
        path = path + (chapter * 1000 + section)
        jumps++
    }
    fun back() = when {
        query != null -> query = null
        path.isNotEmpty() && !(help != null && path.size == 1) -> {
            path = path.dropLast(1)
            jumps++
        }
        else -> onDismiss()
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        BackHandler(onBack = ::back)
        val at = path.lastOrNull()
        val chapter = at?.let { manual?.chapter(it / 1000) }
        Scaffold(
            containerColor = MaterialTheme.colorScheme.surface,
            topBar = {
                val asked = query
                if (asked != null) {
                    TopAppBar(
                        title = { SearchField(asked, onChange = { query = it }, hint = stringResource(R.string.manual_search_hint)) },
                        navigationIcon = { IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                        actions = { if (asked.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Close, stringResource(R.string.files_clear)) } },
                    )
                } else {
                    TopAppBar(
                        title = { Text(chapter?.title ?: stringResource(R.string.manual), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        navigationIcon = {
                            if (at == null || (help != null && path.size == 1)) {
                                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.close)) }
                            } else {
                                IconButton(onClick = ::back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                            }
                        },
                        actions = {
                            IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Search, stringResource(R.string.files_search)) }
                            if (chapter != null) SectionsMenu(chapter) {
                                path = path.dropLast(1) + (chapter.number * 1000 + it)
                                jumps++
                            }
                        },
                    )
                }
            },
        ) { padding ->
            val m = manual
            // The window stays as big with the keyboard up: the last of what was found is kept above it.
            Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
                when {
                    m == null || !opened -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                    query != null -> Results(m, query.orEmpty()) { go(it.chapter.number, it.section) }
                    chapter != null && at != null -> Page(
                        m, chapter, at % 1000, jumps, language,
                        onChapter = { go(it) },
                        onChapters = { path = emptyList() },
                    )
                    else -> Chapters(m) { go(it) }
                }
            }
        }
    }
}

// The sections of a chapter, to go to one.
@Composable
private fun SectionsMenu(chapter: Chapter, onSection: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.AutoMirrored.Rounded.List, stringResource(R.string.manual_sections)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((i, s) in chapter.sections.withIndex().drop(1)) {
                DropdownMenuItem(
                    text = { Text(s.title, Modifier.padding(start = 16.dp * (s.level - 2).coerceAtLeast(0))) },
                    onClick = {
                        open = false
                        onSection(i)
                    },
                )
            }
        }
    }
}

@Composable
private fun Chapters(manual: Manual, onChapter: (Int) -> Unit) {
    val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
    LazyColumn(Modifier.widthIn(max = PAGE).fillMaxSize()) {
        for (c in manual.chapters.filter { it.number > 0 }) {
            item(key = c.number) { ListItem(headlineContent = { Text(c.title) }, colors = clear, modifier = Modifier.clickable { onChapter(c.number) }) }
        }
    }
}

@Composable
private fun Results(manual: Manual, query: String, onOpen: (Found) -> Unit) {
    val found by produceState<List<Found>?>(null, manual, query) { value = if (query.isBlank()) null else withContext(Dispatchers.Default) { manual.find(query) } }
    val shown = found ?: return
    if (shown.isEmpty()) {
        Text(stringResource(R.string.manual_not_found), Modifier.padding(32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val mark = SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
    // Another search begins at its top.
    val list = rememberLazyListState()
    LaunchedEffect(shown) { list.scrollToItem(0) }
    LazyColumn(Modifier.widthIn(max = PAGE).fillMaxSize(), state = list) {
        itemsIndexed(shown) { _, f ->
            val section = f.chapter.sections[f.section]
            ListItem(
                overlineContent = if (f.section > 0) ({ Text(f.chapter.title) }) else null,
                headlineContent = { Text(section.title) },
                supportingContent = if (f.passage.isBlank()) null else ({
                    Text(
                        buildAnnotatedString {
                            append(f.passage)
                            for (r in f.marks) addStyle(mark, r.first, r.last + 1)
                        },
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }),
                colors = clear,
                modifier = Modifier.clickable { onOpen(f) },
            )
        }
    }
}

// A chapter, at its [section] after each [jump]; its links to other chapters open them here.
@Composable
private fun Page(manual: Manual, chapter: Chapter, section: Int, jump: Int, language: String, onChapter: (Int) -> Unit, onChapters: () -> Unit) {
    val context = LocalContext.current
    // At the section's heading; the title of the chapter is in the bar already. With the phone turned the reader stays
    // where they had read to.
    val first = chapter.sections.getOrNull(section)?.at ?: 0
    val list = rememberLazyListState((first - 1).coerceAtLeast(0))
    var jumped by rememberSaveable { mutableIntStateOf(-1) }
    LaunchedEffect(jump) {
        if (jumped == jump) return@LaunchedEffect
        list.scrollToItem((first - 1).coerceAtLeast(0))
        jumped = jump
    }
    fun follow(link: String) {
        val number = link.substringAfterLast('/').takeWhile { it.isDigit() }.toIntOrNull()
        when {
            ':' in link -> openPage(context, link)
            number != null && manual.chapter(number) != null -> onChapter(number)
            else -> onChapters()
        }
    }
    LazyColumn(Modifier.widthIn(max = PAGE).fillMaxSize(), state = list, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks(chapter.blocks.drop(1), language, ::follow)
        val next = manual.chapter(chapter.number + 1)
        if (next != null) {
            item(key = "next") { TextButton(onClick = { onChapter(next.number) }) { Text(stringResource(R.string.manual_next, next.title)) } }
        }
    }
}

private fun openPage(context: Context, link: String) {
    if (!link.startsWith("https://")) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // No browser on the phone: the address is there to read.
    }
}

// An item for each block, so that a section is found by its heading's place.
private fun LazyListScope.blocks(blocks: List<Block>, language: String, onLink: (String) -> Unit) {
    itemsIndexed(blocks) { _, block ->
        when (block) {
            is Block.Heading -> Text(
                block.spans.shown(onLink),
                style = when (block.level) { 1 -> MaterialTheme.typography.headlineSmall; 2 -> MaterialTheme.typography.titleLarge; else -> MaterialTheme.typography.titleMedium },
                modifier = Modifier.padding(top = if (block.level <= 2) 16.dp else 8.dp).semantics { heading() },
            )
            is Block.Paragraph -> Text(block.spans.shown(onLink), style = MaterialTheme.typography.bodyLarge)
            is Block.Item -> Row(Modifier.padding(start = 16.dp * block.depth)) {
                Text(block.number?.let { "$it." } ?: "•", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.widthIn(min = 24.dp).padding(end = 6.dp))
                Text(block.spans.shown(onLink), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
            is Block.Quote -> Text(
                block.spans.shown(onLink),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(12.dp),
            )
            is Block.Table -> Rows(block, onLink)
            is Block.Picture -> Picture(block, language)
        }
    }
}

// A table on a phone: each row a card, its first cell the title, the others under the names of their columns. Columns side
// by side leave a word to a line, with big letters most of all.
@Composable
private fun Rows(table: Block.Table, onLink: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in table.rows) {
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.first().shown(onLink), style = MaterialTheme.typography.titleSmall)
                    for ((i, cell) in row.withIndex().drop(1)) {
                        if (cell.plain().isBlank()) continue
                        // With one more column its name is plain from what it says.
                        if (row.size > 2) Text(table.header[i].plain(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(cell.shown(onLink), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Picture(picture: Block.Picture, language: String) {
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(null, picture.path, language) {
        value = withContext(Dispatchers.IO) {
            val bytes = runCatching { context.assets.open("manual/$language/${picture.path}").use { it.readBytes() } }.getOrNull()
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
        }
    }
    bitmap?.let { Image(it, picture.spans.plain(), Modifier.heightIn(max = 480.dp).clip(MaterialTheme.shapes.medium)) }
}

@Composable
private fun List<Span>.shown(onLink: (String) -> Unit): AnnotatedString {
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = MaterialTheme.colorScheme.surfaceContainerHighest)
    val link = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary))
    return buildAnnotatedString {
        for (s in this@shown) {
            val style = (if (s.code) code else SpanStyle()).merge(if (s.bold) SpanStyle(fontWeight = FontWeight.SemiBold) else SpanStyle())
            val to = s.link
            if (to == null) withStyle(style) { append(s.text) } else withLink(LinkAnnotation.Clickable(to, link) { onLink(to) }) { withStyle(style) { append(s.text) } }
        }
    }
}

// Not too wide to read across, on a tablet or with the phone sideways.
private val PAGE = 720.dp
