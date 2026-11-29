package org.geocrew.android

import android.content.Intent
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.launch

/**
 * A newer GeoCrew (protocol/docs/releases.md): this build's version and the
 * new one with their kinds, when it came out in local time, its size and its
 * notes; downloading, checking and installing it; and not being told of it
 * again, until a look by hand or a newer one.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateScreen(updates: Updates, onBack: () -> Unit) {
    val release = updates.newer
    if (release == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var allowFirst by remember { mutableStateOf(false) }
    val busy = progress != null && apk == null && problem == null
    fun install(file: File) {
        allowFirst = !updates.install(context, file)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.update_page)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                val clear = ListItemDefaults.colors(containerColor = Color.Transparent)
                ListItem(
                    headlineContent = { Text(stringResource(R.string.update_current)) },
                    supportingContent = { Text(stringResource(R.string.update_version_kind, updates.current, kindName(updates.currentNightly))) },
                    colors = clear,
                )
                HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                ListItem(
                    headlineContent = { Text(stringResource(R.string.update_new)) },
                    supportingContent = { Text(stringResource(R.string.update_version_kind, release.version.toString(), kindName(release.version.nightly))) },
                    colors = clear,
                )
                localTime(release.published)?.let { time ->
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    ListItem(headlineContent = { Text(stringResource(R.string.update_published)) }, supportingContent = { Text(time) }, colors = clear)
                }
                release.sizes[Updates.apkName(release)]?.let { bytes ->
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.update_size)) },
                        supportingContent = { Text(stringResource(R.string.update_megabytes, (bytes + 999_999) / 1_000_000)) },
                        colors = clear,
                    )
                }
            }
            Text(stringResource(R.string.update_notes), style = MaterialTheme.typography.titleMedium)
            Notes(release.notes)
            Row(
                Modifier.fillMaxWidth().clickable { updates.ignore(release, updates.ignored != release.version.toString()) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = updates.ignored == release.version.toString(), onCheckedChange = { updates.ignore(release, it) })
                Text(stringResource(R.string.update_ignore))
            }
            progress?.takeIf { busy }?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
            problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
            if (allowFirst) Text(stringResource(R.string.update_allow_first), color = MaterialTheme.colorScheme.primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val file = apk
                when {
                    file != null -> Button(onClick = { install(file) }) { Text(stringResource(R.string.update_install)) }
                    problem != R.string.update_not_here -> Button(
                        enabled = !busy,
                        onClick = {
                            problem = null
                            progress = 0f
                            scope.launch {
                                try {
                                    val got = updates.download(release) { p -> scope.launch { progress = p } }
                                    apk = got
                                    install(got)
                                } catch (e: Updates.Problem) {
                                    problem = when (e.reason) {
                                        Updates.Reason.NOT_HERE -> R.string.update_not_here
                                        Updates.Reason.CHANGED -> R.string.update_changed
                                        Updates.Reason.NOT_OURS -> R.string.update_not_ours
                                    }
                                } catch (e: IOException) {
                                    Log.w("GeoCrew", "update download failed", e)
                                    problem = R.string.update_failed
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.update_download)) }
                }
                if (release.page.isNotEmpty()) {
                    OutlinedButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }) {
                        Text(stringResource(R.string.update_open_page))
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// What kind of version: a release, or a nightly build.
@Composable
private fun kindName(nightly: Boolean): String = stringResource(if (nightly) R.string.update_kind_nightly else R.string.update_kind_release)

// When a release came out, in this phone's time zone and way of writing dates; null when the feed did not say.
@Composable
private fun localTime(published: String?): String? {
    val locale = LocalConfiguration.current.locales[0]
    return remember(published, locale) {
        published?.let { runCatching { Instant.parse(it) }.getOrNull() }?.let { at ->
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).format(at.atZone(ZoneId.systemDefault()))
        }
    }
}

/**
 * Release notes as the release workflow writes them (Markdown): headings as
 * headings, list items with a bullet, bold as bold, the rest as it is; a long
 * list cut short.
 */
@Composable
private fun Notes(markdown: String) {
    val lines = markdown.lines().map { it.trimEnd() }.dropWhile { it.isBlank() }.dropLastWhile { it.isBlank() }
    if (lines.isEmpty()) {
        Text(stringResource(R.string.update_no_notes), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        var shown = 0
        for (line in lines) {
            if (shown >= NOTES_SHOWN) {
                Text("…")
                break
            }
            shown++
            val heading = Regex("""^#+\s*(.*)""").matchEntire(line)
            val item = Regex("""^[-*]\s+(.*)""").matchEntire(line)
            when {
                line.isBlank() -> Spacer(Modifier.height(4.dp))
                heading != null -> Text(bold(heading.groupValues[1]), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
                item != null -> Row {
                    Text("•", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(8.dp))
                    Text(bold(item.groupValues[1]), style = MaterialTheme.typography.bodyMedium)
                }
                else -> Text(bold(line), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// **bold** as bold, the marks gone.
private fun bold(text: String) = buildAnnotatedString {
    var rest = text
    while (true) {
        val start = rest.indexOf("**")
        val end = if (start >= 0) rest.indexOf("**", start + 2) else -1
        if (start < 0 || end < 0) {
            append(rest)
            break
        }
        append(rest.substring(0, start))
        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(rest.substring(start + 2, end)) }
        rest = rest.substring(end + 2)
    }
}

// How many lines of notes show: a nightly build's since the last release can be long.
private const val NOTES_SHOWN = 80
