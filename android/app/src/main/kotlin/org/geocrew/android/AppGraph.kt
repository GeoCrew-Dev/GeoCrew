package org.geocrew.android

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.files.FileActions
import org.geocrew.core.files.PackWatch
import org.geocrew.core.project.LongWork
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.CalculateActions
import org.geocrew.storage.AttachmentActions
import org.geocrew.storage.BasemapActions
import org.geocrew.storage.ChatActions
import org.geocrew.storage.CutActions
import org.geocrew.storage.DeliveryActions
import org.geocrew.storage.FigureActions
import org.geocrew.storage.ChildActions
import org.geocrew.storage.DraftActions
import org.geocrew.storage.CoordinateTool
import org.geocrew.storage.FormActions
import org.geocrew.storage.ImportActions
import org.geocrew.storage.KrigingActions
import org.geocrew.storage.NativeData
import org.geocrew.storage.Probe
import org.geocrew.storage.Projects
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Relocation
import org.geocrew.storage.ReportActions
import org.geocrew.storage.SampleActions
import org.geocrew.storage.ColumnActions
import org.geocrew.storage.SectionActions
import org.geocrew.storage.StyleActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.WordActions
import org.geocrew.storage.WordStore
import org.geocrew.storage.TableActions
import org.geocrew.storage.Workspace
import org.maplibre.android.camera.CameraPosition

/**
 * A layer to show in full, or one feature of it ([fid]), which the map then
 * opens; or with [bounds] (west, south, east, north) a place to show, as a
 * raster's extent. With [profile] the chart of the profile it holds opens too.
 * With [fids], those features of the layer. With [draw] a line is begun in it.
 */
data class Zoom(
    val layer: String,
    val fid: Long? = null,
    val bounds: List<Double>? = null,
    val layers: List<String> = emptyList(),
    val profile: Boolean = false,
    val fids: Set<Long> = emptySet(),
    val draw: Boolean = false,
)

/** A web console login asked for by its QR code (protocol v1 12.1): the server's address and the code. */
data class WebLink(val server: String, val code: String)

/** An invite's QR code (protocol v1 3.4): the server, the invite code, and the key to pin when it has one. */
data class JoinLink(val server: String, val code: String, val pin: String?)

/** The application: it keeps the app's parts for as long as the process lives. */
class GeoCrewApplication : Application() {
    val graph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        // Before anything else, so a crash anywhere is written down (see Crashes).
        Crashes.install(this)
    }
}

/**
 * The app's parts, put together by hand (ADR 0016: no injection framework): the
 * settings, the action registry every screen goes through (ADR 0010) and the
 * workspace of projects.
 */
class AppGraph(private val app: Application) {
    val settings = AppSettings(app)

    /** The app's own updates (protocol/docs/releases.md). */
    val updates = Updates(app)

    /** The AI assistant's model service, the user's own (ADR 0011). */
    val ai = AiSettings(app)

    /** The sample project, and what a newcomer tried on it. */
    val firstSteps = FirstSteps(app)
    val registry = ActionRegistry()

    /** The map's view tools as actions, reaching the map while it shows. */
    val mapActions = MapActions()

    /** The maps the user added on this phone, to show under the layers (ADR 0015). */
    val ownMaps by lazy { OwnMaps(OwnMaps.folder(app)) }

    private val receiverActions by lazy { ReceiverActions({ receiver }, android.os.SystemClock::elapsedRealtimeNanos) }

    /** The outside GNSS receiver positions come from while the user has it so. */
    val receiver by lazy { Receiver(app, OwnMaps.folder(app)).also { it.start() } }

    /** How map services are asked what they offer; a test has its own answer in its place. */
    @Volatile
    var mapNet: MapNet = OnlineMaps()

    /** The maps above as actions. */
    val mapSourceActions by lazy { MapSourceActions(ownMaps, aside = registry, net = { mapNet }, files = PhoneMaps({ root }) { Probe.inspect(app, it.path) }) }

    /** The maps above handed to teammates as a file, and taken from one. */
    private val mapListActions by lazy { MapListActions(ownMaps, { root }) { ownMaps.allKeys() + listOfNotNull(TiandituKey.read(app)) } }

    /** The GPS track being recorded or paused, whichever screen is showing. */
    val tracks = TrackRecorder(app) { settings.trackStep.toDouble() }

    /** Where each project's map was looking, for the next visit in this session. */
    val cameras = HashMap<String, CameraPosition>()

    /** The part of each project's map on the screen when it was last left (west, south, east, north), for exporting what is in it. */
    val views = HashMap<String, List<Double>>()

    /** What the map shows when it comes back, as asked from the layers page or a table; it is taken once. */
    var zoomTo: Zoom? = null

    /** The features picked on the map, until their layer's table takes them. */
    var picked: PickedRows? = null

    /** The rows picked in a layer's table to draw a figure of; the figure's page is of these while it is open. */
    var charted: PickedRows? = null

    /** What the map showed as the page that prints it was opened; null once the app was closed in between. */
    internal var printing: PrintPlace? = null

    /** The layouts for maps on paper kept as templates. */
    val printTemplates by lazy { PrintTemplates(app) }

    /** The features marked together on their project's map, as those a figure found, until the user puts the marks away. */
    var marked by mutableStateOf<PickedRows?>(null)

    /** The place the user is being led to on foot, on its project's map; it stays when they look at another screen. */
    var guide by mutableStateOf<Guide?>(null)

    /** A web console login the phone was asked for by its QR code, until a team project takes it. */
    var webLink by mutableStateOf<WebLink?>(null)

    /** An invite scanned with the camera, until the home screen takes it into its join dialog. */
    var joinLink by mutableStateOf<JoinLink?>(null)

    /** A web login code for team project (first) to ask about, once its map shows: taken once. */
    var webLoginFor by mutableStateOf<Pair<String, String>?>(null)

    /** A word for the file manager to show once, such as how many files came from another app. */
    var notice by mutableStateOf<String?>(null)

    // Work that outlives the screen that starts it.
    private val background = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Closes the open project soon, from a screen that is going away. */
    fun closeLater() {
        background.launch { invoke(Workspace.CLOSE) }
    }
    private var workspace: Workspace? = null
    private var workspaceRoot: File? = null
    private var sync: SyncActions? = null

    /** The words to pick for text fields and the colours of ages, this phone's own (ADR 0027). */
    val words by lazy { WordStore(File(app.filesDir, "words.json")) }

    /** Whether projects can go in /sdcard/GeoCrew, read and written by path (ADR 0002). */
    val hasAllFilesAccess: Boolean get() = Environment.isExternalStorageManager()

    fun hasLocation(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Whether the permission screen has something to ask: it is left out once each permission is granted or skipped. */
    fun needsPermissions(context: Context): Boolean =
        (!hasAllFilesAccess && !settings.ownFolderChosen) || (!hasLocation(context) && !settings.locationAsked) ||
            (!mayUseCamera(context) && !settings.cameraAsked) || (!mayRecord(context) && !settings.micAsked) || (!notificationsShown(context) && !settings.notificationsAsked) ||
            (!unrestricted(context) && !settings.batteryAsked && !settings.batteryPrompted)

    /**
     * The GeoCrew folder: the shared one with all-files access, else the app's
     * own. A user who chose the app's own folder keeps it, so no project drops
     * out of sight. Fixed once [start] has run.
     */
    val root: File get() = workspaceRoot ?: if (settings.ownFolderChosen || !hasAllFilesAccess) ownFolder else sharedFolder

    private val ownFolder get() = File(app.getExternalFilesDir(null), "GeoCrew")

    @Suppress("DEPRECATION") // with all-files access the shared storage is read by path
    private val sharedFolder get() = File(Environment.getExternalStorageDirectory(), "GeoCrew")

    // Unsaved edits, by project.
    private val journals get() = File(app.noBackupFilesDir, "journals")

    /** Whether the projects are in the app's own folder, from where they can move to the shared one ([Relocation]). */
    val inOwnFolder: Boolean get() = root == ownFolder

    /** Starts the app anew, for it to find the projects where they have moved to. */
    fun startAnew() {
        val main = app.packageManager.getLaunchIntentForPackage(app.packageName)?.component
        app.startActivity(Intent.makeRestartActivityTask(main))
        Runtime.getRuntime().exit(0)
    }

    /** Gets the native library and the workspace ready, once. It blocks: call it off the main thread. */
    @Synchronized
    fun start(): Workspace {
        workspace?.let { return it }
        NativeData.setup(app)
        val relocation = Relocation(ownFolder, sharedFolder, journals)
        if (relocation.copied && hasAllFilesAccess) {
            // Everything is in the shared folder: that one from now on, then what was copied goes.
            settings.leaveOwnFolder()
            relocation.finish { old, new -> thumbnail(old).renameTo(thumbnail(new)) }
        } else if (relocation.copied) {
            relocation.stay()
        }
        val folder = root
        // Online projects (ADR 0018) in the app's own files, kept out of backups.
        val projects = Projects(folder, journals, online = File(app.noBackupFilesDir, "online"))
        // Ones the app left open when it last stopped are put away before anything opens.
        projects.putAwayLeftovers(except = null)
        val ws = Workspace(projects)
        ws.actions.forEach(registry::register)
        mapActions.actions.forEach(registry::register)
        mapSourceActions.actions.forEach(registry::register)
        mapListActions.actions.forEach(registry::register)
        receiverActions.actions.forEach(registry::register)
        // Sums, units and dates, for the assistant not to work them out itself (ADR 0011).
        org.geocrew.core.ai.tools.ToolActions().actions.forEach(registry::register)
        registry.register(CoordinateTool)
        if (folder == ownFolder) registry.register(relocation.action(ws) { hasAllFilesAccess })
        // The file manager reaches all of the shared storage with all-files access, else the GeoCrew folder;
        // the open project's files stay as they are.
        @Suppress("DEPRECATION") // with all-files access the shared storage is read by path
        val storage = { if (hasAllFilesAccess) Environment.getExternalStorageDirectory() else folder }
        // Files are probed in a process of their own (ADR 0003).
        val watch = object : PackWatch {
            override fun at(index: Int, of: Int) = LongWork.at(index, of)

            override fun last() = LongWork.last()
        }
        FileActions(folder, top = storage, busy = { ws.current?.folder }, probe = { Probe.inspect(app, it.path) }, aside = registry, watch = watch)
            .actions.forEach(registry::register)
        // Rasters go under a project's layers, probed the same way first; a big one's smaller copies are made with the lock let go.
        BasemapActions(ws).actions.forEach(registry::register)
        RasterActions(ws, folder, aside = registry) { Probe.inspect(app, it.path) }.actions.forEach(registry::register)
        // Vector files are imported into the open project the same way (ADR 0002).
        ImportActions(ws, folder) { Probe.inspect(app, it.path) }.actions.forEach(registry::register)
        // The analysis tools, each a new layer made from saved features (ADR 0017).
        AnalysisActions(ws).actions.forEach(registry::register)
        CalculateActions(ws).actions.forEach(registry::register)
        // What a layer's figures come to, in numbers (ADR 0027).
        FigureActions(ws).actions.forEach(registry::register)
        // Reports of the project, written beside the exports with the lock let go.
        ReportActions(ws, File(folder, Projects.EXPORTS), AndroidReportHands, aside = registry).actions.forEach(registry::register)
        SampleActions(ws, File(folder, Projects.EXPORTS), AndroidReportHands, aside = registry).actions.forEach(registry::register)
        ColumnActions(ws, File(folder, Projects.EXPORTS), AndroidReportHands, textWidth(), aside = registry).actions.forEach(registry::register)
        SectionActions(ws, File(folder, Projects.EXPORTS), AndroidReportHands, textWidth(), aside = registry).actions.forEach(registry::register)
        CutActions(ws, File(folder, Projects.EXPORTS), AndroidReportHands, textWidth(), aside = registry).actions.forEach(registry::register)
        KrigingActions(ws, aside = registry) { Probe.inspect(app, it.path) }.actions.forEach(registry::register)
        DeliveryActions(ws, folder, AndroidReportHands, aside = registry).actions.forEach(registry::register)
        WordActions(words, folder).actions.forEach(registry::register)
        MapPrintActions(app, registry, ws, File(folder, Projects.EXPORTS), printTemplates) { mapActions.map }.actions.forEach(registry::register)
        TableActions(ws).actions.forEach(registry::register)
        DraftActions(ws).actions.forEach(registry::register)
        FormActions(ws) { sync?.me(it) }.actions.forEach(registry::register)
        ChildActions(ws).actions.forEach(registry::register)
        StyleActions(ws, File(folder, Projects.EXPORTS)).actions.forEach(registry::register)
        // Photos and other files go with features (ADR 0004).
        AttachmentActions(ws, folder).actions.forEach(registry::register)
        // The team's chat, with its sign-in; files of messages stay in the app's own storage (ADR 0022), and an online
        // project's received ones go when it is put away.
        val chat = ChatActions(ws, File(app.noBackupFilesDir, "sync"), File(app.noBackupFilesDir, "chat-files"), lock = registry)
        chat.actions.forEach(registry::register)
        projects.onPutAway = chat::putAway
        // A project syncs with a team's workspace (ADR 0008); each project's sign-in stays in the app's own storage. A team
        // the phone is no longer in takes its chat with it, and the copies handed to other apps.
        // The team's server is waited on with the registry's lock let go: other actions go on meanwhile.
        sync = SyncActions(ws, File(app.noBackupFilesDir, "sync"), forgetTeam = { id ->
            chat.forget(id)
            File(app.cacheDir, "chat-open").deleteRecursively()
        }, lock = registry, originals = { server -> !settings.filesOnWifi || nearbyServer(server) || unmetered(app) }).also {
            it.actions.forEach(registry::register)
            // A copy of a team's project opened becomes a project of its own (ADR 0008).
            ws.afterOpen = it::adopt
        }
        workspaceRoot = folder
        workspace = ws
        return ws
    }

    /**
     * Follows team project [project]'s realtime channel (protocol v1 10) until
     * cancelled, each message to [onMessage]; nothing when the workspace cannot start.
     */
    suspend fun followTeam(project: String, outgoing: ReceiveChannel<String>? = null, onMessage: suspend (JsonObject) -> Unit) {
        withContext(Dispatchers.IO) { runCatching { start() } }
        sync?.follow(project, outgoing, onMessage)
    }

    /** Runs an action for [caller], as the AI's on the user's yes (ADR 0010, 0011), off the main thread once the workspace is ready. */
    suspend fun invokeAs(caller: Caller, action: String, params: JsonObject): Outcome =
        withContext(Dispatchers.IO) {
            runCatching { start() }.exceptionOrNull()?.let { return@withContext Outcome.Failed(START_FAILED, it.message ?: it.toString()) }
            registry.invoke(caller, action, params)
        }

    /**
     * Asks the team's model service through the server of project [projectId]
     * (protocol v1 13.2): the request and the answer as the service gave it.
     * Blocking: call it off the main thread.
     */
    fun teamAIPost(projectId: String, body: String): org.geocrew.storage.TeamAIAnswer =
        sync?.teamAIPost(projectId, body) ?: throw java.io.IOException("the workspace has not started")

    /** Runs an action for the user, off the main thread, once the workspace is ready. */
    suspend fun invoke(action: String, params: JsonObject = JsonObject(emptyMap())): Outcome =
        withContext(Dispatchers.IO) {
            runCatching { start() }.exceptionOrNull()?.let { return@withContext Outcome.Failed(START_FAILED, it.message ?: it.toString()) }
            registry.invoke(Caller.USER, action, params).also { if (it is Outcome.Done) firstSteps.saw(workspace?.current?.id, action, params) }
        }

    /**
     * Syncs the open project now (sync.now). While another sync of it is under
     * way it waits, then syncs: that one may have sent what there was already,
     * without what was just saved.
     */
    suspend fun sync(): Outcome {
        while (true) {
            val done = invoke(SyncActions.NOW)
            if ((done as? Outcome.Failed)?.code != SyncActions.BUSY) return done
            delay(SYNC_AGAIN_MS)
        }
    }

    /**
     * Opens [project] unless it is open already: just made, back from another
     * screen, or still open when the app comes back. Done gives the project as
     * project.current describes it.
     */
    suspend fun open(project: String): Outcome {
        val current = invoke(Workspace.CURRENT)
        val name = ((current as? Outcome.Done)?.output as? JsonObject)?.get("name") as? JsonPrimitive
        return if (name?.contentOrNull == project) current else invoke(Workspace.OPEN, buildJsonObject { put("name", project) })
    }

    /** Makes project [name] in the language the app speaks and opens it; the outcome is project.create's. */
    suspend fun create(name: String): Outcome {
        val created = invoke(Workspace.CREATE, buildJsonObject { put("name", name); put("language", AppLanguage.speaking(app)) })
        // A picture left by an earlier project of the same name is not this one's.
        if (created is Outcome.Done) withContext(Dispatchers.IO) { thumbnail(name).delete() }
        return created
    }

    /** The picture of [project]'s map from when it was last left, for its card on the home screen. */
    fun thumbnail(project: String): File = File(app.filesDir, "thumbnails/$project.jpg")

    /**
     * The picture of online [project]'s map for its card, kept sealed while
     * it is closed (ADR 0018, 2026-11-29); null when it keeps none. Blocking.
     */
    fun cardPicture(project: String): ByteArray? = workspace?.cardPicture(project)

    /** [jpeg], a picture of online [project]'s map as it was left, kept sealed for its card; the file goes. Blocking. */
    fun keepCardPicture(project: String, jpeg: File) {
        workspace?.keepCardPicture(project, jpeg) ?: jpeg.delete()
    }

    /** The id of [project], by which it is known under another name too; null for none that can be read. Blocking. */
    fun projectId(project: String): String? = workspace?.projectId(project)

    /** Whether [project] is a team's online project (ADR 0018), shown only with screenshots off; false until the workspace starts. */
    fun isOnline(project: String): Boolean = workspace?.isOnline(project) == true

    /** Whether [project] may be exported: not an online project, or a team's that lets what may stay out (protocol v1 4.9). */
    fun exportable(project: String): Boolean = workspace?.exportable(project) != false

    /** Of layer [layer] of [project], the rows that may not be taken out of it, as an export leaves them out (protocol v1 4.9): none unless it is a team's online project; null when nothing of it may. */
    fun notTaken(project: String, layer: String): Set<Long>? = workspace?.notTaken(project, layer)

    /** Goes up each time a project moved in or out of the online ones while shown, for pages that depend on it to look again. */
    var storageMoves by mutableIntStateOf(0)
        private set

    /** A project moved in or out of the online ones (ADR 0018). */
    fun storageMoved() {
        storageMoves++
    }

    companion object {
        /** The code of an action that could not run because GeoCrew did not start. */
        const val START_FAILED = "start"

        // How often a sync waiting for the one under way looks whether it is done.
        private const val SYNC_AGAIN_MS = 500L
    }
}
