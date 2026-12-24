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
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
        }
        setContent { GeoCrewTheme(graph.settings) { WithWords(graph) { App(graph, resumed, received, onReceived = { received = emptyList() }) } } }
    }

    // Running already (one instance: singleTask), the app takes what another app sends now.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receivedUris(this, intent).takeIf { it.isNotEmpty() }?.let { received = it }
        finishTrackIfAsked(intent)
        takeWebLogin(intent)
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
    data class Rejected(val name: String) : Screen { override val key = "project-rejected:$name" }
    data class Layers(val name: String) : Screen { override val key = "project-layers:$name" }
    data class Chat(val name: String) : Screen { override val key = "project-chat:$name" }

    // A conversation: the channel's id has no "/", its title (any character) comes last.
    data class Conversation(val name: String, val channel: String, val title: String) : Screen { override val key = "project-conversation:$name/$channel/$title" }

    // The layer's name comes last: it may hold any character, the project's no "/".
    data class Table(val name: String, val layer: String) : Screen { override val key = "project-table:$name/$layer" }

    // A figure of a layer's values: its kind has no "/"; the layer is picked on the page when empty.
    data class Chart(val name: String, val kind: ChartKind, val layer: String) : Screen { override val key = "project-chart:$name/${kind.id}/$layer" }

    data class Section(val name: String) : Screen { override val key = "project-section:$name" }
    data class Notebook(val name: String) : Screen { override val key = "project-notebook:$name" }

    data class Samples(val name: String) : Screen { override val key = "project-samples:$name" }

    data class Delivery(val name: String) : Screen { override val key = "project-delivery:$name" }

    data class Words(val name: String) : Screen { override val key = "project-words:$name" }

    data class Print(val name: String) : Screen { override val key = "project-print:$name" }

    companion object {
        fun of(key: String): Screen = when {
            key.startsWith("project-delivery:") -> Delivery(key.removePrefix("project-delivery:"))
            key.startsWith("project-print:") -> Print(key.removePrefix("project-print:"))
            key.startsWith("project-words:") -> Words(key.removePrefix("project-words:"))
            key.startsWith("project-samples:") -> Samples(key.removePrefix("project-samples:"))
            key.startsWith("project-section:") -> Section(key.removePrefix("project-section:"))
            key.startsWith("project-notebook:") -> Notebook(key.removePrefix("project-notebook:"))
            key.startsWith("project:") -> Project(key.removePrefix("project:"))
            key.startsWith("project-settings:") -> ProjectSettings(key.removePrefix("project-settings:"))
            key.startsWith("project-team:") -> Team(key.removePrefix("project-team:"))
            key.startsWith("project-members:") -> Members(key.removePrefix("project-members:"))
            key.startsWith("project-conflicts:") -> Conflicts(key.removePrefix("project-conflicts:"))
            key.startsWith("project-rejected:") -> Rejected(key.removePrefix("project-rejected:"))
            key.startsWith("project-layers:") -> Layers(key.removePrefix("project-layers:"))
            key.startsWith("project-chat:") -> Chat(key.removePrefix("project-chat:"))
            key.startsWith("project-conversation:") -> key.removePrefix("project-conversation:").split("/", limit = 3).let { Conversation(it[0], it.getOrElse(1) { "" }, it.getOrElse(2) { "" }) }
            key.startsWith("project-table:") -> key.removePrefix("project-table:").split("/", limit = 2).let { Table(it[0], it.getOrElse(1) { "" }) }
            key.startsWith("project-chart:") -> key.removePrefix("project-chart:").split("/", limit = 3).let { Chart(it[0], ChartKind.of(it.getOrElse(1) { "" }), it.getOrElse(2) { "" }) }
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
    fun backToMap(zoom: Zoom) {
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
    val shownProject = when (top) {
        is Screen.Project -> top.name
        is Screen.ProjectSettings -> top.name
        is Screen.Team -> top.name
        is Screen.Members -> top.name
        is Screen.Conflicts -> top.name
        is Screen.Rejected -> top.name
        is Screen.Layers -> top.name
        is Screen.Table -> top.name
        is Screen.Chart -> top.name
        is Screen.Section -> top.name
        is Screen.Notebook -> top.name
        is Screen.Samples -> top.name
        is Screen.Words -> top.name
        is Screen.Delivery -> top.name
        is Screen.Chat -> top.name
        is Screen.Conversation -> top.name
        else -> null
    }
    // Looked at again when a sync moves the project in or out of the online ones.
    val secure = graph.storageMoves.let { shownProject != null && graph.isOnline(shownProject) }
    val activity = LocalActivity.current
    DisposableEffect(secure) {
        val window = activity?.window
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) else window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {}
    }

    val charts = rememberSaveableStateHolder()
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
                onChat = { push(Screen.Chat(screen.name)) },
                onTable = { push(Screen.Table(screen.name, it)) },
                onChart = { graph.charted = null; push(Screen.Chart(screen.name, it, "")) },
                onNotebook = { push(Screen.Notebook(screen.name)) },
                onSection = { push(Screen.Section(screen.name)) },
                onSamples = { push(Screen.Samples(screen.name)) },
                onDelivery = { push(Screen.Delivery(screen.name)) },
                onWords = { push(Screen.Words(screen.name)) },
                onPrint = { push(Screen.Print(screen.name)) },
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
                onRejected = { push(Screen.Rejected(screen.name)) },
            )
            is Screen.Members -> MembersScreen(graph, screen.name, onBack = ::pop)
            is Screen.Conflicts -> ConflictsScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) })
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
            is Screen.Chat -> ChatListScreen(graph, screen.name, onBack = ::pop, onOpen = { channel, title -> push(Screen.Conversation(screen.name, channel, title)) })
            is Screen.Conversation -> ConversationScreen(
                graph, screen.name, screen.channel, screen.title, onBack = ::pop,
                onPlace = { lon, lat -> backToMap(Zoom("", bounds = listOf(lon, lat, lon, lat))) },
                onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) },
            )
            is Screen.Table -> AttributeTableScreen(
                graph, screen.name, screen.layer, onBack = ::pop,
                onFeature = { backToMap(Zoom(screen.layer, it)) },
                // A layer made from this one's rows.
                onTable = { push(Screen.Table(screen.name, it)) },
                onZoom = { backToMap(Zoom(it)) },
                onChart = { kind, fids -> graph.charted = PickedRows(screen.name, screen.layer, fids); push(Screen.Chart(screen.name, kind, screen.layer)) },
            )
            is Screen.Samples -> charts.SaveableStateProvider(screen.key) { SamplesScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) }) }
            is Screen.Delivery -> charts.SaveableStateProvider(screen.key) { DeliveryScreen(graph, screen.name, onBack = ::pop, onZoom = ::backToMap) }
            is Screen.Print -> charts.SaveableStateProvider(screen.key) { PrintScreen(graph, screen.name, onBack = ::pop) }
            is Screen.Words -> WordsScreen(graph, onBack = ::pop)
            is Screen.Section -> charts.SaveableStateProvider(screen.key) { SectionScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) }) }
            is Screen.Notebook -> charts.SaveableStateProvider(screen.key) { NotebookScreen(graph, screen.name, onBack = ::pop) }
            // What was chosen on it is there again when the user comes back from the map.
            is Screen.Chart -> charts.SaveableStateProvider(screen.key) {
                if (screen.kind == ChartKind.KRIGING) KrigingScreen(graph, screen.name, onBack = ::pop, onMap = { backToMap(Zoom("", bounds = it)) }) else
                if (screen.kind == ChartKind.CUT) CutScreen(graph, screen.name, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) }, onDraw = { backToMap(Zoom(it, draw = true)) }) else
                if (screen.kind == ChartKind.COLUMN) ColumnScreen(graph, screen.name, screen.layer, onBack = ::pop, onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) }) else
                ChartScreen(
                    graph, screen.name, screen.kind, screen.layer, onBack = ::pop,
                    onFeature = { layer, fid -> backToMap(Zoom(layer, fid)) },
                    onMarked = { layer, fids ->
                        graph.marked = PickedRows(screen.name, layer, fids)
                        backToMap(Zoom(layer, fids = fids))
                    },
                )
            }
        }
    }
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
