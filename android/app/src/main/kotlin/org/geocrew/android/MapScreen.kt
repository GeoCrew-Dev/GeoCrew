package org.geocrew.android

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.project.maps.Credit as MapCredit
import org.geocrew.core.project.maps.MapSource
import org.geocrew.core.project.maps.MapTiler
import org.geocrew.core.project.tracks.PhotoPlace
import org.geocrew.core.project.Templates
import org.geocrew.storage.AttachmentActions
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds

/**
 * A project's main screen: its map (ADR 0006). The map fills the screen and the
 * buttons float over it. The fixed ones are opaque and always there: leave and
 * the title at the top left, save at the top right, and the menu, placing a
 * point and the AI along the bottom. The others (layers, undo, redo) are
 * translucent: they are the ones the user will be able to arrange. Editing goes
 * the QGIS way, through actions (ADR 0005, 0010): a change starts editing its
 * layer, one undo history and one save cover the whole project, and leaving
 * asks about edits not saved.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    graph: AppGraph,
    project: String,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onProjectSettings: () -> Unit,
    onTeam: () -> Unit,
    onChat: () -> Unit,
    onLayers: () -> Unit,
    onFiles: () -> Unit,
    onConflicts: () -> Unit,
    onTable: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val mapView = rememberMapView(graph.settings.mapCacheMb)
    val key = remember { TiandituKey.read(context) }
    // The map itself: its style, where it looks.
    val shown = remember { ShownMap() }
    // The project as it stands: its layers and what is in them.
    val data = remember { MapProject() }
    // A team's project: how it stands with the team, the sync, the teammates.
    val team = remember { TeamState() }
    // The features to snap to: those of the layers the user took out of snapping are left out.
    // Read at each use, as that choice is kept in the settings, not in a state the map sees change.
    fun snapFeatures(): Map<String, JsonObject> {
        val unsnapped = data.id?.let(graph.settings::unsnapped).orEmpty()
        val skipped = data.layers.filter { it.text("id") in unsnapped }.map { mapId(mapKey(it), "") }
        return if (skipped.isEmpty()) data.featuresById else data.featuresById.filterKeys { id -> skipped.none { id.startsWith(it) } }
    }

    // Adding to the map: the layer it goes into, and a point being placed.
    val adding = remember { PlacingState() }
    // The line or area being drawn, and the measuring tool.
    val draw = remember { DrawingState() }
    val measuring = remember { MeasuringState() }
    // The sheets and dialogs open over the map.
    val open = remember { OpenSheets() }
    // The feature whose form is open, and what is being done with one.
    val form = remember { SelectedState() }
    LaunchedEffect(form.selected) {
        form.files = null
        val (layer, fid) = form.selected ?: return@LaunchedEffect
        val listed = graph.invoke(AttachmentActions.LIST, buildJsonObject { put("layer", layer); put("fid", fid) })
        form.files = ((listed as? Outcome.Done)?.output as? JsonObject)?.get("attachments")?.jsonArray?.map { it.jsonObject }
    }
    // The phone's position: the system asks for permission the first time; no fix is said plainly.
    val screenshotFailedText = stringResource(R.string.map_screenshot_failed)
    val attributionText = stringResource(R.string.attribution_tianditu)
    // Whether the map may show where the phone is; granted later, it shows from then on.
    var located by remember { mutableStateOf(mayLocate(context)) }
    val preciseText = stringResource(R.string.location_precise_needed)
    // Fine and coarse together: from Android 12 the system ignores a request for fine location alone.
    val askLocation = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (granted) located = true
        if (!granted && result[Manifest.permission.ACCESS_COARSE_LOCATION] == true) data.failure = preciseText
        if (granted && team.wantsSharing) {
            team.sharing = true
            data.id?.let { graph.settings.sharePosition(it, true) }
        }
        team.wantsSharing = false
    }
    val askForLocation: () -> Unit = { askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }
    // Only while the app is in front: the map stays composed when the user goes elsewhere.
    val inFront = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.STARTED)
    val phone by rememberPhonePosition(located && inFront)
    val heading by rememberHeading(located && inFront)
    val locate: suspend () -> Fix? = {
        if (receiverOf(context) == null && !mayLocate(context)) {
            askForLocation()
            null
        } else {
            currentFix(context).also { if (it == null) data.failure = noFixReason(context) }
        }
    }
    // Taken by this project's map only, whether it was showing already or opens for it; nothing suspends before it
    // is taken, so clearing the key cannot cancel it.
    LaunchedEffect(graph.webLoginFor) {
        val (forProject, code) = graph.webLoginFor ?: return@LaunchedEffect
        if (forProject != project) return@LaunchedEffect
        graph.webLoginFor = null
        open.webLoginCode = code
        open.webLogin = true
    }
    // Which maps show under the layers is in the project; one from before that has it put there first.
    val credit = creditsOf(data.basemaps, graph.ownMaps.list, MapCredit(attributionText).takeIf { key != null })
    // MapTiler lets no picture of its maps be kept (docs/compliance.md, section 4): what is saved goes without the basemap.
    val byMapTiler = byMapTiler(data.basemaps, graph.ownMaps.list)
    val unkept = graph.ownMaps.list.filter { it.provider == MapTiler.ID }.map { it.id }
    val okText = stringResource(R.string.ok)
    val noBaseText = stringResource(R.string.map_file_gone_shown)
    val notHereText = stringResource(R.string.basemap_not_here_shown)
    val withoutBasemapText = stringResource(R.string.screenshot_without_basemap)
    // The GPS track recording or paused; the map shows it when it goes into this project.
    val track by graph.tracks.track.collectAsStateWithLifecycle()
    val ownTrack = track?.takeIf { it.projectId == data.id }
    // The project was renamed since the track began.
    LaunchedEffect(ownTrack?.projectId) { ownTrack?.let { graph.tracks.renamed(it.projectId, project) } }
    val saving = remember { TrackSaving() }
    val snackbar = remember { SnackbarHostState() }
    val modified = data.collections.values.any { it.flag("projectModified") }
    val readable = data.layers.filter { it.name() !in data.tooBig }
    val drawables = drawLayers(readable) { name -> allFeatures(data.collections[name]).size }
    val snapshotFailedText = stringResource(R.string.snapshot_failed)
    val texts = FailureTexts(
        unsaved = stringResource(R.string.failure_unsaved),
        failed = failures(),
        start = stringResource(R.string.start_failed),
        empty = stringResource(R.string.failure_empty),
        crs = stringResource(R.string.failure_crs),
    )

    val edits = MapEdits(
        invoke = graph::invoke,
        history = { graph.registry.canUndo(Workspace.PROJECT_SCOPE) to graph.registry.canRedo(Workspace.PROJECT_SCOPE) },
        editorsShown = graph.settings::editorsShown,
        sharingPosition = graph.settings::sharingPosition,
        data, team, form, scope, snackbar, texts, mapEditTexts(),
        adopt = graph::adoptBasemap,
    )
    // One per layer, kept while the layers stay: the form keys its state on it.
    val formCrs = remember(data.projected) { data.projected.mapValues { (_, srs) -> FormCrs(srs, edits::convert) } }

    LaunchedEffect(project) {
        when (val opened = graph.open(project)) {
            is Outcome.Done -> {
                edits.show(opened.output.jsonObject)
                // The day's snapshot could not be made (ADR 0004): said once, the project opens all the same.
                if (opened.output.jsonObject["snapshotFailure"] != null) {
                    scope.launch { snackbar.showSnackbar(snapshotFailedText, duration = SnackbarDuration.Long) }
                }
                // Every layer opens for editing, so edits left unsaved when the app was
                // stopped come back at once: they show, and new points are named after them.
                val closed = data.layers.mapNotNull { it.name() }.filterNot { data.collections[it].flag("editing") }
                for (name in closed) {
                    val started = graph.invoke(Editing.START, buildJsonObject { put("layer", name) })
                    if (started !is Outcome.Done) data.failure = texts.of(started)
                }
                if (closed.isNotEmpty()) edits.reload()
                // An online project keeps only what it had to send while closed: the team's rows come in now.
                if (team.online) team.comingIn = true
                // Back from the layers page with a layer to show in full, or from a table with a feature to open.
                graph.zoomTo?.let { zoom ->
                    graph.zoomTo = null
                    val bounds = zoom.bounds
                    if (bounds != null && bounds.size == 4) {
                        // A raster's extent, from the layers page.
                        val (west, south, east, north) = bounds
                        mapView.awaitMap().animateCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), (48 * density).toInt()))
                    } else {
                        // A layer's features, or those of a group's layers together.
                        val shown = if (zoom.fid == null) {
                            (listOf(zoom.layer) + zoom.layers).flatMap { (data.collections[it]?.get("features") as? JsonArray).orEmpty() }
                        } else {
                            // Also one its layer's filter leaves off the map: it was asked for by name.
                            listOfNotNull(featureOf(data.collections[zoom.layer], zoom.fid))
                        }
                        fit(mapView.awaitMap(), JsonArray(shown), density)
                        if (zoom.fid != null && shown.isNotEmpty()) form.selected = zoom.layer to zoom.fid
                        if (zoom.profile) open.profile = zoom.layer
                    }
                }
            }
            else -> data.failure = texts.of(opened)
        }
    }

    MapSetup(graph, project, mapView, shown, data, adding, draw, measuring, snapFeatures = ::snapFeatures, onFeature = { layer, fid -> form.selected = layer to fid })
    val pictures = remember { StylePictures() }
    MapContents(
        graph, project, mapView, shown, data, team, draw, measuring, edits, pictures,
        snapFeatures = ::snapFeatures,
        tianditu = key,
        track = ownTrack,
        phone = phone,
        heading = heading,
        inFront = inFront,
        onNoBase = { name, onPhone -> scope.launch { snackbar.tell((if (onPhone) noBaseText else notHereText).format(name), okText) } },
    )

    val adds = MapAdding(
        edits, data, adding, draw, measuring, scope, drawables,
        addKind = { graph.settings.addKind },
        rememberedLayer = graph.settings::placingLayer,
        rememberLayer = graph.settings::setPlacingLayer,
        language = { AppLanguage.speaking(context) },
        crosshair = { mapView.awaitMap().cameraPosition.target?.wrap() },
        onTrackLayer = { saving.layer = it },
    )

    // The map goes to the picked vertex, which then stands at the crosshair, moving with the map until put down.
    fun moveVertex() {
        val d = draw.drawing ?: return
        val at = d.picked?.let { d.vertices.getOrNull(it) } ?: return
        scope.launch {
            mapView.awaitMap().moveCamera(CameraUpdateFactory.newLatLng(at))
            draw.center = at
            draw.drawing = draw.drawing?.copy(moving = true)
        }
    }

    // Leaves the map. A picture of it goes to the project's card at home first, if
    // the map has been drawn and gives one in time; then the project closes, its layers stopping.
    suspend fun close() {
        try {
            if (shown.drawn && !team.online) withTimeoutOrNull(THUMBNAIL_WAIT_MS) { saveThumbnail(mapView.awaitMap(), graph.thumbnail(project), unkept) }
            // A team's project in the app keeps its picture sealed, and only if the member keeps rows of every layer once it
            // is closed: putting it away decides (ADR 0018, 2026-11-29).
            if (shown.drawn && team.online) withTimeoutOrNull(THUMBNAIL_WAIT_MS) {
                val plain = File(context.noBackupFilesDir, "card-${UUID.randomUUID()}.jpg")
                try {
                    saveThumbnail(mapView.awaitMap(), plain, unkept)
                    if (plain.isFile) withContext(Dispatchers.IO) { graph.keepCardPicture(project, plain) }
                } finally {
                    plain.delete()
                }
            }
        } catch (e: IOException) {
            // The card keeps the picture it had.
        }
        when (val closed = graph.invoke(Workspace.CLOSE)) {
            is Outcome.Done -> {
                // Nobody could stop it from elsewhere.
                if (graph.walker.line?.project == project) graph.walker.stop()
                graph.contours.on = false
                graph.search.found = null
                graph.search.text = ""
                graph.search.open = false
                onBack()
            }
            else -> data.failure = texts.of(closed)
        }
    }

    fun requestLeave() {
        when {
            draw.drawing?.vertices?.isNotEmpty() == true -> draw.dropping = true // a shape half drawn is asked about first
            modified -> open.leaving = true
            else -> edits.once { close() }
        }
    }

    // Every point of every layer in view.
    // Every feature of every layer in view, and the rasters shown, by their extents.
    fun showAll() = scope.launch {
        val boxes = data.rasters.filter { it.visible && !it.missing }.mapNotNull { it.extent }.map { (west, south, east, north) ->
            buildJsonObject {
                put("type", "Feature")
                putJsonObject("geometry") {
                    put("type", "MultiPoint")
                    putJsonArray("coordinates") {
                        addJsonArray { add(west); add(south) }
                        addJsonArray { add(east); add(north) }
                    }
                }
            }
        }
        fit(mapView.awaitMap(), data.shownFeatures() + boxes, density)
    }

    fun northUp() = scope.launch { mapView.awaitMap().resetNorth() }

    fun goTo(longitude: Double, latitude: Double, zoom: Double? = null) = scope.launch {
        val map = mapView.awaitMap()
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(latitude, longitude), zoom ?: maxOf(map.cameraPosition.zoom, 15.0)))
    }

    // To where the phone is: the map's last position at once, else one asked for.
    fun showMe() {
        if (receiverOf(context) == null && !mayLocate(context)) {
            askForLocation()
            return
        }
        scope.launch {
            val map = mapView.awaitMap()
            val at = phone?.let { LatLng(it.latitude, it.longitude) } ?: locate()?.let { LatLng(it.latitude, it.longitude) } ?: return@launch
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(at, maxOf(map.cameraPosition.zoom, 16.0)))
        }
    }

    // A bookmark action; its output is the bookmarks as they now are.
    fun bookmarkAction(action: String, params: JsonObject = JsonObject(emptyMap())) = edits.once {
        when (val outcome = graph.invoke(action, params)) {
            is Outcome.Done -> open.bookmarks = listedBookmarks(outcome.output.jsonObject)
            else -> data.failure = texts.of(outcome)
        }
    }

    fun addBookmark(name: String) = scope.launch {
        val camera = mapView.awaitMap().cameraPosition
        val at = camera.target?.wrap() ?: return@launch
        bookmarkAction(
            Workspace.BOOKMARK_ADD,
            buildJsonObject {
                put("name", name)
                put("longitude", at.longitude)
                put("latitude", at.latitude)
                put("zoom", camera.zoom)
                put("bearing", camera.bearing)
            },
        )
    }

    fun goToBookmark(b: MapBookmark) = scope.launch {
        open.bookmarks = null
        val position = CameraPosition.Builder().target(LatLng(b.latitude, b.longitude)).zoom(b.zoom).bearing(if (graph.settings.rotationLocked) 0.0 else b.bearing).build()
        mapView.awaitMap().animateCamera(CameraUpdateFactory.newCameraPosition(position))
    }

    val lines = trackLines(data.layers, drawables)
    val tracks = mapTracks(
        graph, project, data, edits, saving, scope, snackbar, ownTrack, lines,
        free = !adding.placing && draw.drawing == null && measuring.mode == null,
        askLocation = askForLocation,
    )

    val measures = MapMeasuring(adding, draw, measuring)

    // What the ring drawn takes in goes on in its layer's table, picked there.
    val nothingCircledText = stringResource(R.string.circle_none)
    fun openCircled(layer: String, fids: Set<Long>) {
        open.circled = emptyList()
        measuring.stop()
        graph.picked = PickedRows(project, layer, fids)
        onTable(layer)
    }
    fun pickCircled() = edits.once {
        val corners = measuring.points.map { it.longitude to it.latitude }
        val found = withContext(Dispatchers.Default) { circled(atZoom(data.layers, shown.wholeZoom), data.collections, corners) }
        when (found.size) {
            0 -> data.failure = nothingCircledText
            1 -> openCircled(found[0].first, found[0].second)
            else -> open.circled = found
        }
    }

    // Leads the user to a place; the phone's position is asked for when the map may not have it yet.
    val guide = graph.guide?.takeIf { it.project == project }
    fun leadTo(to: Guide) {
        graph.walker.stop()
        graph.guide = to
        if (!mayLocate(context)) askForLocation()
    }
    GuideLine(mapView, shown.styleLoads, guide, phone)
    val walker = graph.walker
    val walked = walker.line?.takeIf { it.project == project }
    WalkLine(mapView, shown.styleLoads, walked, walker.place.takeIf { walked != null }, walker.at)
    fun walkAlong(line: LineToWalk) {
        if (receiverOf(context) == null && !mayLocate(context)) {
            askForLocation()
            return
        }
        // One of the two leads at a time.
        graph.guide = null
        form.walkAlong = null
        walker.start(line)
    }
    form.walkAlong?.let { line -> WalkDialog(line, graph.settings, onStart = ::walkAlong, onDismiss = { form.walkAlong = null }) }

    // The same view tools, track steps and measuring as actions (ADR 0010), for the AI assistant and plugins, while this map is on
    // the screen; each as this screen has it now.
    val showEverything by rememberUpdatedState({ showAll() })
    val moveTo by rememberUpdatedState({ longitude: Double, latitude: Double, zoom: Double? -> goTo(longitude, latitude, zoom) })
    val turnNorth by rememberUpdatedState({ northUp() })
    val stepTrack by rememberUpdatedState(tracks::step)
    val measureOnMap by rememberUpdatedState(measures::show)
    val leadOnMap by rememberUpdatedState(::leadTo)
    val walkOnMap by rememberUpdatedState { layer: String, fid: Long, backwards: Boolean ->
        val feature = featureOf(data.collections[layer], fid)
        val line = linePartsOf(feature)?.let { LineToWalk(project, featureName(feature?.get("properties") as? JsonObject, data.collections[layer], null) ?: layer, it) }
        line != null && (receiverOf(context) != null || mayLocate(context)).also { if (it) walkAlong(if (backwards) line.reversed() else line) else askForLocation() }
    }
    DisposableEffect(graph) {
        val control = object : MapControl {
            override suspend fun showAll() = showEverything().join()

            override suspend fun goTo(longitude: Double, latitude: Double, zoom: Double?) = moveTo(longitude, latitude, zoom).join()

            override suspend fun northUp() = turnNorth().join()

            override suspend fun track(step: TrackStep): String? = withContext(Dispatchers.Main) { stepTrack(step) }

            override suspend fun measure(mode: MeasureMode, points: List<Pair<Double, Double>>): Double? =
                withContext(Dispatchers.Main) { measureOnMap(mode, points.map { (longitude, latitude) -> LatLng(latitude, longitude) }) }

            override suspend fun guide(longitude: Double, latitude: Double, name: String) =
                withContext(Dispatchers.Main) { leadOnMap(Guide(project, name, longitude, latitude)) }

            override suspend fun walk(layer: String, fid: Long, backwards: Boolean): Boolean = withContext(Dispatchers.Main) { walkOnMap(layer, fid, backwards) }
        }
        graph.mapActions.map = control
        onDispose { if (graph.mapActions.map === control) graph.mapActions.map = null }
    }

    val sync = MapSync(
        graph::sync, graph::invoke, data, team, edits, scope, snackbar, mapSyncTexts(),
        failed = syncTexts()::of,
        renamedIn = { renamedFields(context, it) },
        conflictsOpen = { context.resources.getQuantityString(R.plurals.team_conflicts_open, it, it) },
        onMoved = graph::storageMoved,
        onConflicts = onConflicts,
        onTeam = onTeam,
    )
    TeamLive(graph, mapView, data, team, sync, inFront, phone = { phone }, shown.styleLoads, pictures)

    // The whole project, in a format chosen from the list.
    // [inView]: only what shows on the screen now. [drawing]: as one DXF, in this CRS.
    fun export(format: String, inView: Boolean, drawing: String? = null) = edits.once {
        val view = if (inView) viewOf(mapView.awaitMap(), mapView.width, mapView.height) else null
        val params = buildJsonObject {
            put("format", format)
            put("language", AppLanguage.speaking(context))
            view?.let { v -> putJsonArray("view") { v.forEach { add(it) } } }
            drawing?.let { put("one_file", true); put("srs", it) }
        }
        when (val outcome = graph.invoke(Workspace.EXPORT, params)) {
            is Outcome.Done -> {
                open.leftOut = leftOutOf(context, outcome.output.jsonObject)
                open.lostInGbk = unencodableOf(outcome.output.jsonObject)
                open.exported = File(outcome.output.jsonObject.getValue("path").jsonPrimitive.content)
            }
            else -> data.failure = texts.of(outcome)
        }
    }

    val noHeightsText = stringResource(R.string.contours_no_heights)
    ContoursOfView(mapView, shown.styleLoads, graph.contours, data.rasters)

    // Runs a map tool, from the menu or the toolbar.
    fun runTool(tool: MapTool) {
        val projectScope = buildJsonObject { put("scope", Workspace.PROJECT_SCOPE) }
        when (tool) {
            MapTool.LAYERS -> onLayers()
            MapTool.UNDO -> edits.once { edits.act(ActionRegistry.UNDO, projectScope) }
            MapTool.REDO -> edits.once { edits.act(ActionRegistry.REDO, projectScope) }
            MapTool.ADD_FEATURE -> adds.pickLayer()
            MapTool.SHOW_ALL -> showAll()
            MapTool.CONTOURS -> when {
                graph.contours.on -> graph.contours.on = false
                data.rasters.none { !it.missing && it.single } -> data.failure = noHeightsText
                else -> graph.contours.on = true
            }
            MapTool.SEARCH -> graph.search.open = true
            MapTool.GO_TO -> open.goingTo = true
            MapTool.NORTH_UP -> northUp()
            MapTool.BASEMAP -> open.choosingBasemap = true
            MapTool.SCREENSHOT -> scope.launch {
                // The map alone, without the buttons; saved with the exports, then offered to share.
                val file = saveScreenshot(mapView.awaitMap(), File(graph.root, Projects.EXPORTS), project, credit.filter { it !in MapTiler.CREDIT || !byMapTiler }.joinToString(" ") { it.text }.ifEmpty { null }, density, unkept)
                if (file != null && byMapTiler) scope.launch { snackbar.tell(withoutBasemapText, okText) }
                open.lostInGbk = null
                if (file != null) open.exported = file else data.failure = screenshotFailedText
            }
            MapTool.PDF -> open.pdf = true
            MapTool.BOOKMARKS -> bookmarkAction(Workspace.BOOKMARKS)
            MapTool.LOCK_ROTATION -> graph.settings.lockRotation(!graph.settings.rotationLocked)
            MapTool.SNAP -> graph.settings.changeSnapping(!graph.settings.snapping)
            MapTool.MEASURE_DISTANCE -> measures.startOrStop(MeasureMode.DISTANCE)
            MapTool.MEASURE_AREA -> measures.startOrStop(MeasureMode.AREA)
            MapTool.AZIMUTH -> measures.startOrStop(MeasureMode.AZIMUTH)
            MapTool.PICK -> measures.startOrStop(MeasureMode.PICK)
            MapTool.PHOTOS -> graph.photoPoints = graph.photoPoints?.takeIf { it.project == project }?.also { it.onMap = false } ?: PhotoPoints(project)
            MapTool.CIRCLE -> measures.startOrStop(MeasureMode.CIRCLE)
            MapTool.CLINOMETER -> open.clinometer = true
            MapTool.LINEATION -> open.lineation = true
            MapTool.GNSS -> open.satellites = true
            MapTool.RECEIVER -> open.receiver = true
            MapTool.SKY -> open.sky = true
            MapTool.MY_LOCATION -> showMe()
            MapTool.TRACK -> if (ownTrack == null) tracks.request() else tracks.finish()
            MapTool.SHARE_POSITION -> {
                if (!team.sharing && !mayLocate(context)) {
                    team.wantsSharing = true
                    askForLocation()
                } else {
                    team.sharing = !team.sharing
                    data.id?.let { graph.settings.sharePosition(it, team.sharing) }
                    if (!team.sharing) team.outgoing.trySend(STOP_SHARING)
                }
            }
            MapTool.CONVERT -> open.converting = true
            MapTool.SYNC -> sync.now()
            MapTool.EDITORS -> {
                team.editorsShown = !team.editorsShown
                data.id?.let { graph.settings.showEditors(it, team.editorsShown) }
                // Only the labels change: not held up by another map action.
                scope.launch { team.editors = if (team.editorsShown && team.linked) edits.loadEditors(data.collections.keys) else emptyMap() }
            }
            MapTool.EXPORT -> open.exporting = true
            MapTool.FILES -> onFiles()
            MapTool.PROJECT_SETTINGS -> onProjectSettings()
            MapTool.TEAM -> onTeam()
            MapTool.CHAT -> onChat()
            MapTool.WEB_LOGIN -> open.webLogin = true
            MapTool.LAN -> open.lan = true
            MapTool.CLOSE_PROJECT -> requestLeave()
        }
    }

    // Photos on their way to becoming points: on their page, or shown on the map.
    val photos = graph.photoPoints?.takeIf { it.project == project && data.id != null }
    val going = photos?.takeIf { it.onMap }?.let { batch -> batch.fates(remember(batch.using, batch.lines.toMap()) { batch.line() }).filter { it.goes } }.orEmpty()
    // A place searched for, marked until the user takes the mark away.
    val search = graph.search
    val sought = search.found?.takeIf { it.project == project }
    MapPreview(mapView, shown.styleLoads, going.mapNotNull { it.place?.spot }.map { it.longitude to it.latitude } + listOfNotNull(sought?.let { it.longitude to it.latitude }))
    var photoLayer by remember { mutableStateOf(false) }
    val notKeptText = stringResource(R.string.photos_not_kept)
    val photoHow = mapOf(PhotoPlace.By.PHOTO to stringResource(R.string.photos_by_photo_value), PhotoPlace.By.TRACK to stringResource(R.string.photos_by_track_value))
    val photosAddedText = stringResource(R.string.photos_added)
    fun savePhotos(batch: PhotoPoints, wanted: List<PhotoFate>) {
        val layer = batch.layer ?: return
        if (batch.kept != null || wanted.isEmpty()) return
        scope.launch {
            val files = batch.store(context, graph, wanted)
            if (files == null) {
                data.failure = notKeptText
                return@launch
            }
            val places = wanted.map { it.place!!.spot!!.let { s -> s.longitude to s.latitude } }
            if (!edits.addPoints(layer, places, photoValues(data.collections[layer], wanted, batch.numbered) { photoHow.getValue(it) }, files)) return@launch
            graph.photoPoints = null
            fit(mapView.awaitMap(), previewFeatures(wanted), density)
            snackbar.showSnackbar(photosAddedText.format(wanted.size, layer), duration = SnackbarDuration.Long)
        }
    }

    suspend fun placeAt(fix: Fix) {
        adding.fix = fix
        val map = mapView.awaitMap()
        map.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(fix.latitude, fix.longitude), maxOf(map.cameraPosition.zoom, 17.0)))
    }

    // The crosshair goes to where the phone is.
    fun placeAtMe() {
        if (!adding.locating) {
            adding.locating = true
            scope.launch {
                val fix = locate()
                adding.locating = false
                if (fix != null) placeAt(fix)
            }
        }
    }

    // How a tool shows now.
    val stateOf: @Composable (MapTool) -> ToolState = { tool -> mapToolState(tool, graph.settings, team, measuring, data.history, opened = data.id != null, track = ownTrack, contours = graph.contours.on) }

    BackHandler(enabled = !adding.placing && draw.drawing == null) { requestLeave() }
    // Back first stops a move, then puts the pick down, then goes back one change; with nothing to go back on, the drawing ends.
    BackHandler(enabled = draw.drawing != null) { draw.back() }
    BackHandler(enabled = adding.placing) { adding.placing = false }

    LightStatusIcons()

    Box(Modifier.fillMaxSize()) {
        AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize())
        // A soft shade under the status bar keeps its light icons readable on any imagery.
        Box(
            Modifier.fillMaxWidth()
                .height(WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 24.dp)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent))),
        )
        if (adding.placing || draw.drawing != null) Crosshair(Modifier.align(Alignment.Center))

        // The buttons keep clear of the system bars and the camera, in either orientation.
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // The toolbar's tools stand in columns from the right edge: as many to a column as fit between the
            // title and the bottom buttons (few in landscape), so none is hidden.
            val toolbar = graph.settings.toolbar
            // The credit has the line under the buttons; in large letters, or with several basemaps, it takes more, and they go up by that.
            var creditHeight by remember { mutableIntStateOf(0) }
            val lift = if (credit.isEmpty()) 0.dp else (with(LocalDensity.current) { creditHeight.toDp() } + CREDIT_BOTTOM - BOTTOM_MARGIN).coerceAtLeast(0.dp)
            val perColumn = ((maxHeight - TOOLBAR_TOP - TOOLBAR_BOTTOM - lift + TOOL_GAP) / (TOOL_SIZE + TOOL_GAP)).toInt().coerceAtLeast(1)
            // At most two columns: the toolbar holds the user's everyday tools; the menu holds them all.
            val toolColumns = toolbar.chunked(perColumn).take(2)
            Column(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(12.dp)) {
                MapTitleRow(project, modified, team, onLeave = ::requestLeave, onSave = { edits.save() })
                if (graph.receiver.settings.on) {
                    ReceiverStrip(graph.receiver, Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size)) { open.receiver = true }
                }
                // Clear of the toolbar on the right.
                MapToolPanels(
                    adding, draw, measuring, ownTrack,
                    keyed = key != null || data.basemaps.none { it.visible && it.source.startsWith(TIANDITU) },
                    modifier = Modifier.padding(end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size),
                    onLocate = ::placeAtMe,
                    onMoveVertex = ::moveVertex,
                    onCircled = ::pickCircled,
                    onSettings = onSettings,
                    onPauseTrack = { graph.tracks.pause() },
                    onResumeTrack = tracks::resume,
                    onFinishTrack = tracks::finish,
                    onDiscardTrack = { saving.discarding = true },
                )
                form.replay?.takeIf { !adding.placing && draw.drawing == null && measuring.mode == null }?.let { again ->
                    ReplayPanel(mapView, shown.styleLoads, again, Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size)) { form.replay = null }
                }
                photos?.takeIf { it.onMap && !adding.placing && draw.drawing == null }?.let { batch ->
                    PhotoPointsPanel(
                        going.size, batch.kept, batch.layer, Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size),
                        onBack = { batch.onMap = false }, onSave = { savePhotos(batch, going) },
                    )
                }
                if (graph.contours.on && !adding.placing && draw.drawing == null && measuring.mode == null) {
                    ContoursPanel(graph.contours, Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size))
                }
                if (sought != null && !adding.placing && draw.drawing == null && measuring.mode == null) {
                    FoundPanel(
                        sought, Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size),
                        onWay = { leadTo(Guide(project, sought.name, sought.longitude, sought.latitude)); search.found = null },
                        onSearch = { search.open = true }, onClose = { search.found = null },
                    )
                }
                if (walked != null && !adding.placing && draw.drawing == null && measuring.mode == null) {
                    WalkPanel(walker, graph.settings, heading, tracking = track?.recording == true, modifier = Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size))
                }
                if (!adding.placing && draw.drawing == null && measuring.mode == null) {
                    FirstStepsOnMap(graph, project, Modifier.padding(top = 8.dp), onGone = onBack)
                }
                if (guide != null && !adding.placing && draw.drawing == null && measuring.mode == null) {
                    GuidePanel(
                        guide, phone, heading,
                        modifier = Modifier.padding(top = 8.dp, end = (TOOL_SIZE + TOOL_GAP) * toolColumns.size),
                        onStop = { graph.guide = null },
                    )
                }
            }

            Box(Modifier.fillMaxSize().padding(top = TOOLBAR_TOP, bottom = TOOLBAR_BOTTOM + lift, end = 12.dp), contentAlignment = Alignment.CenterEnd) {
                MapToolbar(toolColumns, stateOf, ::runTool)
            }

            MapBottomButtons(
                adding, draw, opened = data.id != null, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = lift),
                onPlace = { adds.place() },
                onAddVertex = {
                    scope.launch {
                        val at = draw.snapped ?: mapView.awaitMap().cameraPosition.target?.wrap() ?: return@launch
                        draw.addVertex(at)
                    }
                },
                onReshaped = { edits.reshape(it) },
                onMenu = { open.menu = true },
                onAdd = adds::requestPlace,
                onAi = { open.ai = true },
            )
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 96.dp + lift))
            MapCredits(credit, byMapTiler, Modifier.align(Alignment.BottomEnd).padding(horizontal = 12.dp).padding(bottom = CREDIT_BOTTOM).onSizeChanged { creditHeight = it.height })
        }
    }

    MapToolSheets(
        graph, project, mapView, data, team, open, edits,
        free = !adding.placing && draw.drawing == null,
        near = shown.center?.let { it.longitude to it.latitude },
        onBasemaps = { action, params -> scope.launch { edits.basemaps(action, params) } },
        onGoTo = { longitude, latitude -> goTo(longitude, latitude) },
        onBookmark = ::goToBookmark,
        onAddBookmark = ::addBookmark,
        onDeleteBookmark = { b -> bookmarkAction(Workspace.BOOKMARK_DELETE, buildJsonObject { put("id", b.id) }) },
        onTable = onTable,
        stateOf = stateOf,
        onTool = ::runTool,
    )
    FeatureSheets(
        graph, data, team, adding, draw, form, edits, adds, drawables, snackbar,
        formCrs = formCrs,
        near = shown.center?.let { it.longitude to it.latitude },
        locate = locate,
        project = project,
        onGuide = ::leadTo,
    )
    if (adding.averaging) {
        // Without leave to ask the phone where it is, that is asked for first.
        if (receiverOf(context) == null && !located) {
            LaunchedEffect(Unit) {
                adding.averaging = false
                askForLocation()
            }
        } else {
            AverageDialog(onDismiss = { adding.averaging = false }) { fix ->
                adding.averaging = false
                scope.launch { placeAt(fix) }
            }
        }
    }
    if (search.open) {
        SearchPage(
            graph, project, search,
            layers = data.layers.mapNotNull { l -> l.name()?.let { name -> name to labelField(styleOf(l, layerColor(madeIndex(l))), data.collections[name]) } },
            collections = data.collections, unread = data.tooBig, near = shown.center?.let { it.longitude to it.latitude },
            onPlace = { place ->
                search.open = false
                search.found = place
                goTo(place.longitude, place.latitude)
            },
            onBookmark = { search.open = false; goToBookmark(it) },
            onFeature = { layer, fid ->
                search.open = false
                scope.launch {
                    fit(mapView.awaitMap(), JsonArray(listOfNotNull(featureOf(data.collections[layer], fid))), density)
                    form.selected = layer to fid
                }
            },
            onDismiss = { search.open = false },
        )
    }
    photos?.takeIf { !it.onMap }?.let { batch ->
        PhotoPointsPage(
            graph, batch,
            layers = drawables.filter { it.visible && it.geometry == "POINT" },
            track = ownTrack,
            nameOf = { layer, fid -> featureOf(data.collections[layer], fid)?.let { f -> featureName(f["properties"] as? JsonObject, data.collections[layer], null) } },
            firstOf = { firstNumber(data.collections[it]) },
            hidden = drawables.any { !it.visible && it.geometry == "POINT" },
            onNewLayer = { photoLayer = true },
            onMap = {
                batch.onMap = true
                scope.launch { fit(mapView.awaitMap(), previewFeatures(batch.fates(batch.line()).filter { it.goes }), density) }
            },
            onSave = { savePhotos(batch, it) },
            onDismiss = { graph.photoPoints = null },
        )
        if (photoLayer) {
            NewLayerDialog(
                existing = data.layers.mapNotNull { it.name() },
                suggested = stringResource(R.string.layer_default_name),
                onDismiss = { photoLayer = false },
                onCreate = { name, srs, _ ->
                    photoLayer = false
                    edits.once {
                        val params = buildJsonObject { put("name", name); put("language", AppLanguage.speaking(context)); srs?.let { put("srs", it) } }
                        if (edits.make(Workspace.LAYER_CREATE, params) != null) batch.layer = name
                    }
                },
                graph = graph,
                near = shown.center?.let { it.longitude to it.latitude },
            )
        }
    }
    if (open.circled.isNotEmpty()) CircledDialog(open.circled, onPick = ::openCircled, onDismiss = { open.circled = emptyList() })
    MeterSheets(graph, open, near = shown.center?.let { it.longitude to it.latitude })
    TrackSheets(
        saving, data,
        projectNow = { trackProject(graph) },
        onTakeOver = tracks::takeOver,
        ownTrack, lines, handOut = !team.online,
        onCreate = { name ->
            adding.rememberNew = false // a track layer never becomes the layer points go into
            adds.createLayer(name, null, Templates.TRACK.id)
        },
        onSave = tracks::save,
        onDiscard = { graph.tracks.discard() },
    )
    LeavingSheets(
        open, draw,
        onLeave = ::requestLeave,
        onSave = { edits.once { if (edits.act(Editing.SAVE_ALL, NONE)) close() } },
        onDiscard = { edits.once { if (edits.act(Editing.DISCARD_ALL, NONE)) close() } },
    )
    AiSheets(graph, open, onRan = { edits.show(it) })
    ExportSheets(graph, project, data, open, near = shown.center?.let { it.longitude to it.latitude }, onExport = { format, inView, drawing -> export(format, inView, drawing) })
    data.failure?.let { message -> MessageDialog(message) { data.failure = null } }
    team.gone?.let { message -> MessageDialog(message, onBack) }
}

// What turns this phone's shared position off for the team (protocol v1 10.3).
private const val STOP_SHARING = """{"type":"position_stop"}"""

private val NONE = JsonObject(emptyMap())

// The toolbar's place: below the title row, above the bottom buttons.
private val TOOLBAR_TOP = 76.dp
private val TOOLBAR_BOTTOM = 100.dp

// The credit's place: at the very bottom, in the margin the bottom buttons leave (MapBottomButtons).
private val CREDIT_BOTTOM = 2.dp
private val BOTTOM_MARGIN = 16.dp

// How long leaving waits for the map's picture.
private const val THUMBNAIL_WAIT_MS = 2_000L

private fun JsonObject?.flag(name: String): Boolean = (this?.get(name) as? JsonPrimitive)?.booleanOrNull == true

private fun JsonObject.name(): String? = (this["name"] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
