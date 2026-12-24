package org.geocrew.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.storage.Projects
import org.geocrew.storage.SyncActions

/** The app's only activity (ADR 0016): every screen is a Compose destination inside it. */
class MainActivity : ComponentActivity() {
    private val graph get() = (application as GeoCrewApplication).graph

    // Counts returns from elsewhere (the system settings), so screens read permissions again.
    private var resumed by mutableIntStateOf(0)

    // Files another app opened with GeoCrew or shared to it, until the app has taken them in.
    private var received by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only a fresh start: brought back after the system stopped it, the files were taken in already.
        if (savedInstanceState == null) {
            received = receivedUris(this, intent)
            finishTrackIfAsked(intent)
            takeWebLogin(intent)
            takeTeamLink(intent)
        }
        setContent { GeoCrewTheme(graph.settings) { App(graph, resumed, received, onReceived = { received = emptyList() }) } }
    }

    // Running already (one instance: singleTask), the app takes what another app sends now.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receivedUris(this, intent).takeIf { it.isNotEmpty() }?.let { received = it }
        finishTrackIfAsked(intent)
        takeWebLogin(intent)
        takeTeamLink(intent)
    }

    // A team's notification tapped: what it is about, taken once.
    private fun takeTeamLink(intent: Intent) {
        val project = intent.getStringExtra(EXTRA_TEAM_PROJECT) ?: return
        val page = TeamLink.Page.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_TEAM_PAGE) } ?: TeamLink.Page.MAP
        intent.removeExtra(EXTRA_TEAM_PROJECT)
        graph.teamLink = TeamLink(project, page)
    }

    override fun onStart() {
        super.onStart()
        graph.cameToFront(true)
    }

    override fun onStop() {
        graph.cameToFront(false)
        super.onStop()
    }

    // The web console's QR code, scanned with the camera (protocol v1 12.1): its server and code, for the app to take.
    private fun takeWebLogin(intent: Intent) {
        val data = intent.data ?: return
        if (data.scheme == "geocrew" && data.host == "join") {
            val server = data.getQueryParameter("server")?.takeIf { it.isNotBlank() } ?: return
            val code = data.getQueryParameter("code")?.takeIf { it.isNotBlank() } ?: return
            intent.data = null
            graph.joinLink = JoinLink(server, code, data.getQueryParameter("pin")?.takeIf { it.isNotBlank() })
            return
        }
        if (data.scheme != "geocrew" || data.host != "web-login") return
        val server = data.getQueryParameter("server")?.takeIf { it.isNotBlank() } ?: return
        val code = data.getQueryParameter("code")?.takeIf { it.isNotBlank() } ?: return
        intent.data = null
        graph.webLink = WebLink(server, code)
    }

    // The track notification's "end": the track pauses and the map asks where it goes. Taken once.
    private fun finishTrackIfAsked(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_FINISH_TRACK, false)) return
        intent.removeExtra(EXTRA_FINISH_TRACK)
        graph.tracks.requestFinish()
    }

    override fun onResume() {
        super.onResume()
        resumed++
    }
}

/** A screen of the app. */
private sealed interface Screen {
    val key: String

    data object Permissions : Screen { override val key = "permissions" }
    data object Home : Screen { override val key = "home" }
    data object Settings : Screen { override val key = "settings" }
    data object About : Screen { override val key = "about" }
    data object Update : Screen { override val key = "update" }
    // The file manager, at [folder] when given, else at the GeoCrew folder.
    data class Files(val folder: String = "") : Screen { override val key = if (folder.isEmpty()) "files" else "files:$folder" }
    data class Project(val name: String) : Screen { override val key = "project:$name" }
    data class ProjectSettings(val name: String) : Screen { override val key = "project-settings:$name" }
    data class Team(val name: String) : Screen { override val key = "project-team:$name" }
    data class Members(val name: String) : Screen { override val key = "project-members:$name" }
    data class Conflicts(val name: String) : Screen { override val key = "project-conflicts:$name" }
    data class SameNames(val name: String) : Screen { override val key = "project-same-names:$name" }
    data class Rejected(val name: String) : Screen { override val key = "project-rejected:$name" }
    data class Layers(val name: String) : Screen { override val key = "project-layers:$name" }
    data class Chat(val name: String) : Screen { override val key = "project-chat:$name" }
    data class Reviews(val name: String) : Screen { override val key = "project-reviews:$name" }
    data class Stats(val name: String) : Screen { override val key = "project-stats:$name" }
    data class Desktop(val name: String) : Screen { override val key = "project-desktop:$name" }
    data class Tasks(val name: String) : Screen { override val key = "project-tasks:$name" }
    data class Calls(val name: String) : Screen { override val key = "project-calls:$name" }

    // A conversation: the channel's id has no "/", its title (any character) comes last.
    data class Conversation(val name: String, val channel: String, val title: String) : Screen { override val key = "project-conversation:$name/$channel/$title" }

    // The layer's name comes last: it may hold any character, the project's no "/".
    data class Table(val name: String, val layer: String) : Screen { override val key = "project-table:$name/$layer" }

    companion object {
        fun of(key: String): Screen = when {
            key.startsWith("project:") -> Project(key.removePrefix("project:"))
            key.startsWith("project-settings:") -> ProjectSettings(key.removePrefix("project-settings:"))
            key.startsWith("project-team:") -> Team(key.removePrefix("project-team:"))
            key.startsWith("project-members:") -> Members(key.removePrefix("project-members:"))
            key.startsWith("project-conflicts:") -> Conflicts(key.removePrefix("project-conflicts:"))
            key.startsWith("project-same-names:") -> SameNames(key.removePrefix("project-same-names:"))
            key.startsWith("project-rejected:") -> Rejected(key.removePrefix("project-rejected:"))
            key.startsWith("project-layers:") -> Layers(key.removePrefix("project-layers:"))
            key.startsWith("project-stats:") -> Stats(key.removePrefix("project-stats:"))
            key.startsWith("project-desktop:") -> Desktop(key.removePrefix("project-desktop:"))
            key.startsWith("project-reviews:") -> Reviews(key.removePrefix("project-reviews:"))
            key.startsWith("project-tasks:") -> Tasks(key.removePrefix("project-tasks:"))
            key.startsWith("project-calls:") -> Calls(key.removePrefix("project-calls:"))
            key.startsWith("project-chat:") -> Chat(key.removePrefix("project-chat:"))
            key.startsWith("project-conversation:") -> key.removePrefix("project-conversation:").split("/", limit = 3).let { Conversation(it[0], it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
            key.startsWith("project-table:") -> key.removePrefix("project-table:").split("/", limit = 2).let { Table(it[0], it.getOrElse(1) { "" }) }
            key == Permissions.key -> Permissions
            key == Settings.key -> Settings
            key == About.key -> About
            key == Update.key -> Update
            key == "files" -> Files()
            key.startsWith("files:") -> Files(key.removePrefix("files:"))
            else -> Home
        }
    }
}

/**
 * The screens as a stack, the top one shown: the permission screen first when
 * something is missing, then the projects; a project opens straight into its map.
 */
@Composable
private fun App(graph: AppGraph, resumed: Int, received: List<Uri>, onReceived: () -> Unit) {
    val context = LocalContext.current
    var stack by rememberSaveable {
        mutableStateOf(listOf(if (graph.needsPermissions(context)) Screen.Permissions.key else Screen.Home.key))
    }
    val top = Screen.of(stack.last())
    fun push(screen: Screen) {
        stack = stack + screen.key
    }
    fun pop() {
        if (stack.size > 1) stack = stack.dropLast(1)
    }

    // Back to the project's map, with what it should show.
    fun backToMap(zoom: Zoom?) {
        graph.zoomTo = zoom
        val map = stack.indexOfLast { Screen.of(it) is Screen.Project }
        if (map >= 0) stack = stack.take(map + 1)
    }

    // Files another app opened with GeoCrew or shared to it (once the permissions are settled): copied into
    // the GeoCrew folder, as GDAL reads files by path, and shown there, where they can go into a project.
    var receiving by remember { mutableStateOf(false) }
    LaunchedEffect(received, top is Screen.Permissions) {
        if (received.isEmpty() || top is Screen.Permissions) return@LaunchedEffect
        val folder = File(graph.root, Projects.IMPORTS)
        receiving = true
        val got = try {
            withContext(Dispatchers.IO) { receive(context, received, folder) }
        } finally {
            receiving = false
        }
        val words = listOfNotNull(
            context.resources.getQuantityString(R.plurals.files_received, got.files.size, got.files.size).takeIf { got.files.isNotEmpty() },
            context.resources.getQuantityString(R.plurals.files_receive_failed, got.failed, got.failed).takeIf { got.failed > 0 },
        )
        graph.notice = words.joinToString(" · ")
        val screen = Screen.Files(folder.path)
        if (stack.last() != screen.key) push(screen)
        // Last, and with nothing after it to wait on: taking them clears [received], which starts this effect over.
        onReceived()
    }
    if (receiving) ReceivingDialog()

    // The track notification's "end" with no project open: the track's project opens, and its map asks where the
    // track goes. With another screen up, the map asks once it shows the track's project.
    val finishing by graph.tracks.finishing.collectAsStateWithLifecycle()
    LaunchedEffect(finishing) {
        val track = graph.tracks.track.value
        if (finishing && track != null && top == Screen.Home) push(Screen.Project(track.projectName))
    }

    // The web console's QR code (protocol v1 12.1): the team project on its server opens and asks; with several,
    // the user picks one; with none, the phone says so.
    var linkChoices by remember { mutableStateOf<Pair<WebLink, List<String>>?>(null) }
    var linkNowhere by remember { mutableStateOf(false) }
    fun openFor(name: String, link: WebLink) {
        graph.webLoginFor = name to link.code
        stack = listOf(Screen.Home.key, Screen.Project(name).key)
    }
    LaunchedEffect(graph.webLink, top is Screen.Permissions) {
        val link = graph.webLink ?: return@LaunchedEffect
        if (top is Screen.Permissions) return@LaunchedEffect
        val done = graph.invoke(SyncActions.TEAMS_ON, buildJsonObject { put("server", link.server) })
        // Taken only now: clearing it changes this effect's key, which would cancel the lookup.
        graph.webLink = null
        val names = ((done as? Outcome.Done)?.output as? JsonObject)?.get("projects")?.jsonArray.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        when (names.size) {
            0 -> linkNowhere = true
            1 -> openFor(names.single(), link)
            else -> linkChoices = link to names
        }
    }
    // A team's notification: its project, open already or opened now, and there the page it is about.
    LaunchedEffect(graph.teamLink, top is Screen.Permissions) {
        val link = graph.teamLink ?: return@LaunchedEffect
        if (top is Screen.Permissions) return@LaunchedEffect
        graph.teamLink = null
        val map = stack.indexOfLast { it == Screen.Project(link.project).key }
        val under = if (map >= 0) stack.take(map + 1) else listOf(Screen.Home.key, Screen.Project(link.project).key)
        stack = under + listOfNotNull(
            when (link.page) {
                TeamLink.Page.MAP -> null
                TeamLink.Page.CALLS -> Screen.Calls(link.project).key
                TeamLink.Page.TASKS -> Screen.Tasks(link.project).key
                TeamLink.Page.REVIEWS -> Screen.Reviews(link.project).key
                TeamLink.Page.CHAT -> Screen.Chat(link.project).key
            },
        )
    }

    linkChoices?.let { (link, names) ->
        AppDialog(
            onDismissRequest = { linkChoices = null },
            confirmButton = { TextButton(onClick = { linkChoices = null }) { Text(stringResource(R.string.cancel)) } },
            title = { Text(stringResource(R.string.web_login_pick_project)) },
            text = {
                Column {
                    for (name in names) {
                        TextButton(onClick = {
                            linkChoices = null
                            openFor(name, link)
                        }) { Text(name) }
                    }
                }
            },
        )
    }
    if (linkNowhere) {
        AppDialog(
            onDismissRequest = { linkNowhere = false },
            confirmButton = { TextButton(onClick = { linkNowhere = false }) { Text(stringResource(R.string.ok)) } },
            title = { Text(stringResource(R.string.web_login_title)) },
            text = { Text(stringResource(R.string.web_login_no_team)) },
        )
    }

    // The map asks about unsaved edits before it goes, so it handles back itself.
    BackHandler(enabled = stack.size > 1 && top !is Screen.Project) { pop() }
    // A team's online project (ADR 0018), on any of its pages: no screenshots, no screen recording, a blank thumbnail
    // among the recent apps.
    val shownProject = projectOf(top)
    // Looked at again when a sync moves the project in or out of the online ones.
    val secure = graph.storageMoves.let { shownProject != null && graph.isOnline(shownProject) }
    val activity = LocalActivity.current
    DisposableEffect(secure) {
        val window = activity?.window
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {}
    }

    // The way to a place, on the project's map.
    fun lead(way: Guide) {
        graph.taskWay = way
        backToMap(null)
    }
    // Help called for reaches the user on any page, the settings opened over the map too.
    val openProject = stack.mapNotNull { projectOf(Screen.of(it)) }.lastOrNull()
    val channel = (top as? Screen.Conversation)?.channel
    DisposableEffect(openProject, channel) {
        graph.shownProject = openProject
        graph.shownChannel = channel
        onDispose {}
    }
    TeamCalls(graph, openProject, onWay = ::lead)
    UnderCallStrip(graph.calls, onOpen = { if (openProject != null && top !is Screen.Calls) push(Screen.Calls(openProject)) }) {
    AnimatedContent(
        targetState = top,
        transitionSpec = { (fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 10 }) togetherWith fadeOut(tween(150)) },
        contentKey = { it.key },
        label = "screen",
    ) { screen ->
        when (screen) {
            Screen.Permissions -> PermissionScreen(
                graph, resumed,
                // At start it leads home; from the settings it goes back to them.
                onDone = { if (stack.size > 1) pop() else stack = listOf(Screen.Home.key) },
                onBack = if (stack.size > 1) ::pop else null,
            )
            Screen.Home -> HomeScreen(
                graph,
                onOpen = { push(Screen.Project(it)) },
                onSettings = { push(Screen.Settings) },
                onFiles = { push(Screen.Files()) },
                onAbout = { push(Screen.About) },
                onUpdate = { push(Screen.Update) },
            )
            Screen.Settings -> SettingsScreen(graph, onBack = ::pop, onAbout = { push(Screen.About) }, onPermissions = { push(Screen.Permissions) })
            Screen.About -> AboutScreen(graph.updates, onBack = ::pop, onUpdate = { push(Screen.Update) })
            Screen.Update -> UpdateScreen(graph.updates, onBack = ::pop)
            is Screen.Files -> FilesScreen(
                graph, onBack = ::pop,
                start = screen.folder.ifEmpty { null },
                // A project a file went into, from the file manager opened at home: its map, with home under it.
                onOpenProject = { stack = listOf(Screen.Home.key, Screen.Project(it).key) },
            )
            is Screen.Project -> MapScreen(
                graph, screen.name, onBack = ::pop,
                onSettings = { push(Screen.Settings) },
                onProjectSettings = { push(Screen.ProjectSettings(screen.name)) },
                onTeam = { push(Screen.Team(screen.name)) },
                onLayers = { push(Screen.Layers(screen.name)) },
                onFiles = { push(Screen.Files()) },
                onConflicts = { push(Screen.Conflicts(screen.name)) },
                onSameNames = { push(Screen.SameNames(screen.name)) },
                onChat = { push(Screen.Chat(screen.name)) },
                onTasks = { push(Screen.Tasks(screen.name)) },
                onReviews = { push(Screen.Reviews(screen.name)) },
                onCalls = { push(Screen.Calls(screen.name)) },
                onTable = { push(Screen.Table(screen.name, it)) },
            )
            is Screen.ProjectSettings -> ProjectSettingsScreen(
                graph, screen.name, onBack = ::pop, onTeam = { push(Screen.Team(screen.name)) },
                // A snapshot made a new project: its map, with home under it.
                onOpenProject = { stack = listOf(Screen.Home.key, Screen.Project(it).key) },
            )
            is Screen.Team -> TeamScreen(
                graph,
                screen.name,
                onBack = ::pop,
                onMembers = { push(Screen.Members(screen.name)) },
                onGone = { stack = listOf(Screen.Home.key) },
                onConflicts = { push(Screen.Conflicts(screen.name)) },
                onSameNames = { push(Screen.SameNames(screen.name)) },
                onRejected = { push(Screen.Rejected(screen.name)) },
                onTasks = { push(Screen.Tasks(screen.name)) },
                onReviews = { push(Screen.Reviews(screen.name)) },
                onStats = { push(Screen.Stats(screen.name)) },
                onDesktop = { push(Screen.Desktop(screen.name)) },
            )
            is Screen.Members -> MembersScreen(graph, screen.name, onBack = ::pop)
            is Screen.Conflicts -> ConflictsScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) })
            is Screen.SameNames -> SameNamesScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) })
            is Screen.Rejected -> RejectedScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) })
            is Screen.Layers -> LayersScreen(
                graph, screen.name, onBack = ::pop,
                onZoom = { backToMap(Zoom(it)) },
                onProfile = { backToMap(Zoom(it, profile = true)) },
                onTable = { push(Screen.Table(screen.name, it)) },
                onZoomTo = { backToMap(Zoom("", bounds = it)) },
                onZoomLayers = { backToMap(Zoom("", layers = it)) },
                onAddFile = { push(Screen.Files()) },
            )
            is Screen.Tasks -> TasksScreen(
                graph, screen.name, onBack = ::pop,
                onGive = {
                    graph.giveTaskIn = screen.name
                    backToMap(null)
                },
                onWay = ::lead,
                onShow = ::backToMap,
            )
            is Screen.Stats -> StatsScreen(graph, screen.name, onBack = ::pop)
            is Screen.Desktop -> DesktopScreen(graph, screen.name, onBack = ::pop)
            is Screen.Reviews -> ReviewsScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) })
            is Screen.Calls -> CallsScreen(graph, screen.name, onBack = ::pop, onWay = ::lead)
            is Screen.Chat -> ChatListScreen(graph, screen.name, onBack = ::pop, onOpen = { channel, title -> push(Screen.Conversation(screen.name, channel, title)) })
            is Screen.Conversation -> ConversationScreen(
                graph, screen.name, screen.channel, screen.title, onBack = ::pop,
                onPlace = { lon, lat -> backToMap(Zoom("", bounds = listOf(lon, lat, lon, lat))) },
                onCalls = { push(Screen.Calls(screen.name)) },
                onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) },
            )
            is Screen.Table -> AttributeTableScreen(
                graph, screen.name, screen.layer, onBack = ::pop,
                onFeature = { backToMap(Zoom(screen.layer, it)) },
                // A layer made from this one's rows.
                onTable = { push(Screen.Table(screen.name, it)) },
                onZoom = { backToMap(Zoom(it)) },
            )
        }
    }
    }
}

// The project whose page [screen] is; null for a page of none.
private fun projectOf(screen: Screen): String? = when (screen) {
    is Screen.Project -> screen.name
    is Screen.ProjectSettings -> screen.name
    is Screen.Team -> screen.name
    is Screen.Members -> screen.name
    is Screen.Conflicts -> screen.name
    is Screen.SameNames -> screen.name
    is Screen.Rejected -> screen.name
    is Screen.Layers -> screen.name
    is Screen.Table -> screen.name
    is Screen.Chat -> screen.name
    is Screen.Tasks -> screen.name
    is Screen.Reviews -> screen.name
    is Screen.Stats -> screen.name
    is Screen.Desktop -> screen.name
    is Screen.Calls -> screen.name
    is Screen.Conversation -> screen.name
    else -> null
}

// While files from another app are copied in: a big one takes a while.
@Composable
private fun ReceivingDialog() {
    Dialog(onDismissRequest = {}, properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = AlertDialogDefaults.containerColor, tonalElevation = AlertDialogDefaults.TonalElevation) {
            Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(32.dp))
                Spacer(Modifier.width(20.dp))
                Text(stringResource(R.string.files_receiving), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
