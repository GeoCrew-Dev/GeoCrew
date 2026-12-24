package org.geocrew.android

import android.graphics.BitmapFactory
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudQueue
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.NameProblem
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

private data class ProjectEntry(
    val name: String,
    val modified: Long,
    val layers: Int?,
    val features: Long?,
    val bytes: Long?,
    val lines: Long? = null,
    val areas: Long? = null,
    val created: Instant?,
    // A team's project kept in the app (ADR 0018): nothing of it is told, no map of it kept, unless it keeps rows while
    // closed ([kept]): then its card has its counts and a picture, sealed until shown here.
    val online: Boolean = false,
    val kept: Boolean = false,
)

/**
 * The home screen: the projects, latest first, each a large card with a picture
 * of its map from when it was last left, opening straight into the map; a new
 * project; Settings and About. The cards stand side by side where the screen
 * is wide, as in landscape. Everything goes through actions (ADR 0010).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(graph: AppGraph, onOpen: (String) -> Unit, onSettings: () -> Unit, onAbout: () -> Unit, onFiles: () -> Unit, onUpdate: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var projects by remember { mutableStateOf<List<ProjectEntry>?>(null) }
    var creating by remember { mutableStateOf(false) }
    var sampling by remember { mutableStateOf(false) }
    // Joining a team's workspace makes a project of it and opens it (ADR 0008).
    var joining by remember { mutableStateOf(false) }
    // An invite scanned with the camera: its address and code fill the join dialog, and its key counts as checked.
    var scanned by remember { mutableStateOf<JoinLink?>(null) }
    // What the join dialog had (server, code, nickname, null for a transfer code), to go back to from checking the key.
    var joinDraft by remember { mutableStateOf<Triple<String, String, String?>?>(null) }
    LaunchedEffect(graph.joinLink) {
        val link = graph.joinLink ?: return@LaunchedEffect
        graph.joinLink = null
        scanned = link
        joinDraft = null
        joining = true
    }
    var joiningBusy by remember { mutableStateOf(false) }
    var keyToCheck by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    // A team whose members keep nothing on their phones, by name, and the join it waits to go on with.
    var onlineTeam by remember { mutableStateOf<Triple<String, List<Int>, () -> Unit>?>(null) }
    val sync = syncTexts()
    var failure by remember { mutableStateOf<String?>(null) }
    val said = failures()
    val startText = stringResource(R.string.start_failed)
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    val grid = rememberLazyGridState()
    val expanded by remember { derivedStateOf { grid.firstVisibleItemIndex == 0 } }

    // Once a day, a look for a newer GeoCrew (protocol/docs/releases.md).
    LaunchedEffect(Unit) { graph.updates.checkDaily() }

    LaunchedEffect(Unit) {
        tidySample(graph)
        when (val listed = graph.invoke(Workspace.LIST)) {
            is Outcome.Done -> listed.output.jsonObject.getValue("projects").jsonArray.map {
                val p = it.jsonObject
                ProjectEntry(
                    name = p.getValue("name").jsonPrimitive.content,
                    modified = p.getValue("modified").jsonPrimitive.long,
                    layers = p["layers"]?.jsonPrimitive?.intOrNull,
                    features = p["points"]?.jsonPrimitive?.longOrNull ?: p["features"]?.jsonPrimitive?.longOrNull,
                    lines = p["lines"]?.jsonPrimitive?.longOrNull,
                    areas = p["areas"]?.jsonPrimitive?.longOrNull,
                    bytes = p["bytes"]?.jsonPrimitive?.longOrNull,
                    created = p["created"]?.jsonPrimitive?.contentOrNull?.let { c -> runCatching { Instant.parse(c) }.getOrNull() },
                    online = p["online"]?.jsonPrimitive?.contentOrNull == "true",
                    kept = p["kept"]?.jsonPrimitive?.contentOrNull == "true",
                )
            }.filterNot { it.name == graph.firstSteps.making }.also { listed ->
                // No picture of an online project's map stays on the phone, one from before it went online neither (ADR 0018).
                withContext(Dispatchers.IO) { listed.filter { it.online }.forEach { graph.thumbnail(it.name).delete() } }
                // On the screen now: what comes after opens projects, and there may be dozens.
                projects = listed
                graph.firstSteps.look(listed.map { it.name }) { name -> graph.projectId(name) }
                // All of them or none: one whose id cannot be read may be the one a conversation is about.
                graph.assistant.tidy { listed.map { graph.projectId(it.name) }.takeIf { ids -> ids.isNotEmpty() && null !in ids }?.filterNotNull()?.toSet() }
            }
            is Outcome.Failed -> failure = if (listed.code == AppGraph.START_FAILED) startText.also { Log.w("GeoCrew", "start failed: ${listed.message}") } else said.of(listed)
            else -> failure = said.of(listed)
        }
    }

    // Started, as the system counts it: once the projects are there to be tapped (scripts/speed.sh reads it from the log).
    val activity = LocalActivity.current
    LaunchedEffect(projects != null) { if (projects != null) withFrameNanos { activity?.reportFullyDrawn() } }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.projects_title)) },
                actions = {
                    IconButton(onClick = { joinDraft = null; joining = true }) { Icon(Icons.Rounded.GroupAdd, stringResource(R.string.team_join)) }
                    IconButton(onClick = onFiles) { Icon(Icons.Rounded.Folder, stringResource(R.string.files)) }
                    IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, stringResource(R.string.settings)) }
                    IconButton(onClick = onAbout) { Icon(Icons.Rounded.Info, stringResource(R.string.about)) }
                    HelpButton(Help.HOME)
                },
                scrollBehavior = scroll,
            )
        },
        floatingActionButton = {
            if (!projects.isNullOrEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { creating = true },
                    expanded = expanded,
                    // The icon carries the name for screen readers: this button hides its text from them.
                    icon = { Icon(Icons.Rounded.Add, stringResource(R.string.project_new)) },
                    text = { Text(stringResource(R.string.project_new)) },
                )
            }
        },
    ) { padding ->
        val shown = projects
        when {
            shown == null -> Box(Modifier.fillMaxSize().padding(padding))
            shown.isEmpty() -> Column(Modifier.padding(padding)) {
                graph.updates.toTell?.let { release ->
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        UpdateBanner(release.version.toString(), graph.updates.ready != null, onClick = onUpdate)
                    }
                }
                EmptyProjects(Modifier.weight(1f), onCreate = { creating = true }, onSample = { sampling = true })
            }
            else -> {
                val direction = LocalLayoutDirection.current
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 320.dp),
                    state = grid,
                    contentPadding = PaddingValues(
                        start = padding.calculateStartPadding(direction) + 16.dp,
                        end = padding.calculateEndPadding(direction) + 16.dp,
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = 112.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    graph.updates.toTell?.let { release ->
                        item(key = "update", span = { GridItemSpan(maxLineSpan) }) {
                            UpdateBanner(release.version.toString(), graph.updates.ready != null, onClick = onUpdate)
                        }
                    }
                    items(shown, key = { it.name }) { project ->
                        ProjectCard(project, picture(graph, project), onClick = { onOpen(project.name) })
                    }
                }
            }
        }
    }

    if (sampling) MakeSampleDialog(graph, onDismiss = { sampling = false }) { sampling = false; onOpen(it) }
    if (creating) {
        NewProjectDialog(
            existing = projects.orEmpty().map { it.name },
            onDismiss = { creating = false },
            onCreate = { name ->
                creating = false
                scope.launch {
                    when (val created = graph.create(name)) {
                        is Outcome.Done -> onOpen(name)
                        else -> failure = said.of(created)
                    }
                }
            },
        )
    }
    if (joining) {
        JoinDialog(
            server0 = joinDraft?.first ?: scanned?.server.orEmpty(),
            code0 = joinDraft?.second ?: scanned?.code.orEmpty(),
            onDismiss = {
                joining = false
                scanned = null
                joinDraft = null
            },
            nickname0 = joinDraft?.third.orEmpty(),
            transfer0 = joinDraft != null && joinDraft?.third == null,
            onJoin = { server, code, nickname ->
                joining = false
                joinDraft = Triple(server, code, nickname)
                joiningBusy = true
                fun join(pin: String?) = scope.launch {
                    joiningBusy = true
                    val params = buildJsonObject {
                        put("server", server)
                        pin?.let { put("pin", it) }
                        if (nickname == null) {
                            put("transfer_code", code)
                        } else {
                            put("invite_code", code)
                            put("nickname", nickname)
                        }
                        put("device", deviceName())
                        put("language", AppLanguage.speaking(context))
                    }
                    val joined = graph.invoke(SyncActions.JOIN, params)
                    joiningBusy = false
                    when (joined) {
                        // The project made for the workspace, with what came in, opens on its map.
                        is Outcome.Done -> (joined.output.jsonObject["project"] as? JsonPrimitive)?.contentOrNull?.let(onOpen)
                        else -> failure = sync.of(joined)
                    }
                }
                // An invite looked at first: a team whose members keep nothing on their phones is said so before joining
                // (ADR 0018). A transfer code is for a member who joined already.
                fun look(pin: String?) = scope.launch {
                    if (nickname == null) {
                        join(pin)
                        return@launch
                    }
                    joiningBusy = true
                    val seen = graph.invoke(SyncActions.INVITE_PREVIEW, buildJsonObject { put("server", server); pin?.let { put("pin", it) }; put("invite_code", code) })
                    joiningBusy = false
                    when {
                        // A server from before the preview does not know it: the join goes on as it did then.
                        seen is Outcome.Failed && seen.code == "not_found" -> join(pin)
                        seen !is Outcome.Done -> failure = sync.of(seen)
                        else -> {
                            // What the team keeps from this phone, said first when it is less than all of it (ADR 0018, 0019).
                            val o = seen.output.jsonObject
                            fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
                            val lines = listOfNotNull(
                                R.string.team_join_sees_own.takeIf { text("view_rows") == "own" },
                                when (text("keep_rows")) {
                                    "none" -> R.string.team_online_join
                                    "own" -> R.string.team_join_keeps_own
                                    "team" -> R.string.team_join_keeps_team
                                    else -> null
                                },
                            )
                            if (lines.isEmpty()) join(pin) else onlineTeam = Triple(text("name").orEmpty(), lines) { join(pin) }
                        }
                    }
                }
                // The server's key first: one no certificate authority vouches for is checked with the leader, then pinned.
                scope.launch {
                    when (val key = checkKey(graph, server)) {
                        KeyCheck.Vouched -> look(null)
                        // The key the scanned invite named is the one checked: nothing to ask.
                        is KeyCheck.Ask -> if (scanned?.pin != null && scanned?.pin == key.fingerprint && scanned?.server == server) {
                            look(key.fingerprint)
                        } else {
                            joiningBusy = false
                            keyToCheck = key.fingerprint to { look(key.fingerprint) }
                        }
                        is KeyCheck.Failed -> {
                            joiningBusy = false
                            failure = sync.of(key.outcome)
                        }
                    }
                }
            },
        )
    }
    keyToCheck?.let { (fingerprint, go) ->
        // Not checked yet: back to what was filled in, not to nothing.
        KeyDialog(fingerprint, onDismiss = { keyToCheck = null; joining = joinDraft != null }, onConfirm = { keyToCheck = null; joinDraft = null; go() })
    }
    onlineTeam?.let { (name, lines, go) ->
        JoinTermsDialog(name, lines, onDismiss = { onlineTeam = null }, onJoin = { onlineTeam = null; go() })
    }
    if (joiningBusy) {
        // Joining brings the whole workspace in: it takes a while, and nothing else should start meanwhile.
        AppDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.team_join)) },
            text = { LinearProgressIndicator(Modifier.fillMaxWidth()) },
            confirmButton = {},
        )
    }
    failure?.let { message ->
        AppDialog(
            onDismissRequest = { failure = null },
            confirmButton = { TextButton(onClick = { failure = null }) { Text(stringResource(R.string.ok)) } },
            text = { Text(message) },
        )
    }
}

// Where a card's picture comes from: the file of an ordinary project's, the sealed one of a team's kept in the app that
// keeps rows, none for one that keeps nothing (ADR 0018).
private fun picture(graph: AppGraph, project: ProjectEntry): (suspend () -> ImageBitmap?)? = when {
    !project.online -> { -> BitmapFactory.decodeFile(graph.thumbnail(project.name).path)?.asImageBitmap() }
    project.kept -> { -> graph.cardPicture(project.name)?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }
    else -> null
}

@Composable
private fun ProjectCard(project: ProjectEntry, picture: (suspend () -> ImageBitmap?)?, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Thumbnail(project, picture, Modifier.fillMaxWidth().aspectRatio(16f / 9f), if (project.online && !project.kept) Icons.Rounded.CloudQueue else Icons.Rounded.Map)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(project.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            // What is in it: points, lines and areas (points even when there are none, unless there are lines or areas), layers, size.
            val context = LocalContext.current
            val lines = project.lines ?: 0
            val areas = project.areas ?: 0
            @Composable fun count(plural: Int, n: Long) = pluralStringResource(plural, n.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), n)
            val contents = listOfNotNull(
                project.features?.takeIf { it > 0 || (lines == 0L && areas == 0L) }?.let { count(R.plurals.points_count, it) },
                lines.takeIf { it > 0 }?.let { count(R.plurals.lines_count, it) },
                areas.takeIf { it > 0 }?.let { count(R.plurals.areas_count, it) },
                project.layers?.let { pluralStringResource(R.plurals.layers_count, it, it) },
                project.bytes?.let { Formatter.formatShortFileSize(context, it) },
            )
            // One kept in the app says so after what it has; one that keeps nothing tells only that.
            val shown = when {
                project.online && !project.kept -> listOf(stringResource(R.string.project_online))
                project.online -> contents + stringResource(R.string.project_online)
                else -> contents
            }
            if (shown.isNotEmpty()) {
                Text(shown.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // When it was made and last changed.
            val ago = DateUtils.getRelativeTimeSpanString(project.modified, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            val dates = listOfNotNull(
                project.created?.let { stringResource(R.string.project_created, CREATED.withLocale(LocalConfiguration.current.locales[0]).format(it)) },
                stringResource(R.string.project_modified, ago),
            )
            Text(dates.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The project's map as it was last left, read by [load]; a plain sign ([sign]) until it has been left once, or with none ([load] null). */
@Composable
private fun Thumbnail(project: ProjectEntry, load: (suspend () -> ImageBitmap?)?, modifier: Modifier, sign: ImageVector = Icons.Rounded.Map) {
    val picture by produceState<ImageBitmap?>(null, project) {
        value = load?.let { withContext(Dispatchers.IO) { runCatching { it() }.getOrNull() } }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
        val shown = picture
        if (shown != null) {
            Image(shown, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(sign, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(40.dp))
        }
    }
}

// A date in the app's language and the phone's time zone, such as 2026年11月26日 or 26 Nov 2026.
private val CREATED = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withZone(ZoneId.systemDefault())

@Composable
private fun EmptyProjects(modifier: Modifier, onCreate: () -> Unit, onSample: () -> Unit) {
    // Centred while it fits; landscape leaves little height, so there the picture is
    // smaller and the rest scrolls if it must.
    BoxWithConstraints(modifier.fillMaxSize()) {
        val short = maxHeight < 420.dp
        val picture = if (short) 80.dp else 112.dp
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(horizontal = 32.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(picture).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Map, null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(picture / 2))
            }
            Spacer(Modifier.height(if (short) 16.dp else 24.dp))
            Text(stringResource(R.string.projects_empty_title), style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.projects_empty_body),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            FilledTonalButton(onClick = onCreate) {
                Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.project_new))
            }
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = onSample) { Text(stringResource(R.string.first_try)) }
        }
    }
}

/** Names a new project, other than the [existing] ones; [initial] is there to begin with. */
@Composable
internal fun NewProjectDialog(existing: List<String>, initial: String = "", onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val problem = ProjectFormat.nameProblem(name)
    val taken = existing.any { it.equals(name, ignoreCase = true) } // memory cards ignore case
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        icon = { Icon(Icons.Rounded.CreateNewFolder, null) },
        title = { Text(stringResource(R.string.project_new)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.project_name)) },
                singleLine = true,
                isError = name.isNotEmpty() && (problem != null || taken),
                supportingText = {
                    when {
                        name.isEmpty() -> Unit
                        taken -> Text(stringResource(R.string.name_taken))
                        problem != null -> Text(nameProblemText(problem))
                    }
                },
            )
        },
        confirmButton = {
            TextButton(onClick = { onCreate(name) }, enabled = problem == null && !taken) { Text(stringResource(R.string.project_create)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun nameProblemText(problem: NameProblem): String = when (problem) {
    NameProblem.EMPTY -> stringResource(R.string.name_empty)
    NameProblem.SPACE -> stringResource(R.string.name_space)
    NameProblem.TOO_LONG -> pluralStringResource(R.plurals.name_too_long, ProjectFormat.MAX_NAME, ProjectFormat.MAX_NAME)
    NameProblem.DOT -> stringResource(R.string.name_dot)
    NameProblem.CHARACTER -> stringResource(R.string.name_character)
}

/** A newer GeoCrew, [version], over the projects, [downloaded] already or not: tapped, what is new in it and installing it. */
@Composable
private fun UpdateBanner(version: String, downloaded: Boolean, onClick: () -> Unit) {
    ElevatedCard(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        ListItem(
            headlineContent = { Text(stringResource(if (downloaded) R.string.update_downloaded else R.string.update_banner, version)) },
            leadingContent = { Icon(Icons.Rounded.SystemUpdate, null) },
            trailingContent = { Text(stringResource(R.string.update_look), color = MaterialTheme.colorScheme.primary) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        )
    }
}
