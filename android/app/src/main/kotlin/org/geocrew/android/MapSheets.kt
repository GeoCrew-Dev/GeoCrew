package org.geocrew.android

import android.hardware.GeomagneticField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import java.io.File
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Outcome
import org.geocrew.storage.BasemapActions
import org.geocrew.storage.Crs
import org.geocrew.storage.ExportFormat
import org.geocrew.storage.Projects
import org.geocrew.storage.Workspace
import org.maplibre.android.maps.MapView

/** The map's sheets and dialogs of its own: which are open, and what they show. */
internal class OpenSheets {
    var menu by mutableStateOf(false)
    var editingToolbar by mutableStateOf(false)
    var choosingBasemap by mutableStateOf(false)
    var goingTo by mutableStateOf(false)
    var converting by mutableStateOf(false)
    var pdf by mutableStateOf(false)
    var lan by mutableStateOf(false)
    var webLogin by mutableStateOf(false)

    /** A code from the web console's QR code, brought here by the link. */
    var webLoginCode by mutableStateOf<String?>(null)

    /** The bookmarks sheet: shown with the project's saved views once read. */
    var bookmarks by mutableStateOf<List<MapBookmark>?>(null)

    /** The analysis tool whose form is open. */
    var analysis by mutableStateOf<ActionSpec?>(null)

    /** The layer whose profile's chart shows over the map. */
    var profile by mutableStateOf<String?>(null)

    /** What a ring drawn on the map took in of several layers, to say which layer's to go on with. */
    var circled by mutableStateOf<List<Pair<String, Set<Long>>>>(emptyList())

    var clinometer by mutableStateOf(false)
    var lineation by mutableStateOf(false)
    var satellites by mutableStateOf(false)
    var receiver by mutableStateOf(false)
    var ai by mutableStateOf(false)
    var aiModel by mutableStateOf(false)

    /** Leaving with edits not saved: saved, dropped or stayed with. */
    var leaving by mutableStateOf(false)

    var exporting by mutableStateOf(false)

    /** DXF was picked for the whole project, and only what the map shows or not: how it goes out is asked next. */
    var dxfInView by mutableStateOf<Boolean?>(null)

    /** The file just made, to share. */
    var exported by mutableStateOf<File?>(null)

    /** What of the text the last export in GBK could not hold. */
    var lostInGbk by mutableStateOf<Pair<Int, List<String>>?>(null)

    /** What the last export left out, said. */
    var leftOut by mutableStateOf<String?>(null)
}

/**
 * The sheets of the map's tools: a profile's chart, the bookmarks, the menu, an
 * analysis tool, the toolbar, the basemap, the local network, the web console's
 * sign-in, coordinates. [free]: nothing is being drawn or placed. [near] is
 * where the map looks, in degrees.
 */
@Composable
internal fun MapToolSheets(
    graph: AppGraph,
    project: String,
    mapView: MapView,
    data: MapProject,
    team: TeamState,
    open: OpenSheets,
    edits: MapEdits,
    free: Boolean,
    near: Pair<Double, Double>?,
    onBasemaps: (action: String, params: JsonObject) -> Unit,
    onGoTo: (longitude: Double, latitude: Double) -> Unit,
    onBookmark: (MapBookmark) -> Unit,
    onAddBookmark: (String) -> Unit,
    onDeleteBookmark: (MapBookmark) -> Unit,
    onTable: (String) -> Unit,
    stateOf: @Composable (MapTool) -> ToolState,
    onTool: (MapTool) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val failedText = stringResource(R.string.profile_save_failed)
    val withoutText = stringResource(R.string.pdf_without)
    val withheldText = stringResource(R.string.pdf_withheld)
    val separator = stringResource(R.string.list_separator)
    val outsideText = stringResource(R.string.go_to_outside)
    // Out of the way while something is drawn or placed; an online project's data does not leave the app (ADR 0018).
    open.profile?.takeIf { free }?.let { layer ->
        ProfilePanel(
            mapView, layer, data.collections[layer],
            folder = File(graph.root, Projects.EXPORTS).takeUnless { team.online },
            onSaved = { file ->
                open.lostInGbk = null
                open.leftOut = null
                if (file != null) open.exported = file else data.failure = failedText
            },
            onDismiss = { open.profile = null },
        )
    }
    open.bookmarks?.let { list ->
        BookmarksSheet(
            bookmarks = list,
            onGo = onBookmark,
            onAdd = onAddBookmark,
            onDelete = onDeleteBookmark,
            onDismiss = { open.bookmarks = null },
        )
    }

    if (open.menu) {
        MapMenu(
            project, graph.settings, team, stateOf, onTool,
            onToolbar = { open.editingToolbar = true },
            onAnalysis = { spec -> open.menu = false; open.analysis = spec },
            onDismiss = { open.menu = false },
        )
    }
    open.analysis?.let { spec ->
        AnalysisDialog(
            graph, spec, data.layers, data.rasters, onRan = { about -> edits.show(about) }, onDismiss = { open.analysis = null }, onTable = onTable,
            onZoom = { layer -> scope.launch { (data.collections[layer]?.get("features") as? JsonArray)?.let { fit(mapView.awaitMap(), it, density) } } },
            onProfile = { open.profile = it },
        )
    }
    if (open.editingToolbar) {
        ToolbarEditor(graph.settings.toolbar, onChange = graph.settings::changeToolbar, onDismiss = { open.editingToolbar = false })
    }
    if (open.choosingBasemap) {
        BasemapSheet(
            graph,
            shown = data.basemaps,
            onPick = { kind ->
                open.choosingBasemap = false
                onBasemaps(BasemapActions.REPLACE, replaceParams(pickedSources(kind, graph.ownMaps.list)))
            },
            onOver = { source, name ->
                open.choosingBasemap = false
                onBasemaps(BasemapActions.ADD, buildJsonObject { put("source", source); put("name", name) })
            },
            onGone = { gone ->
                // The map is not left with nothing under the layers.
                if (data.basemaps.size > 1) onBasemaps(BasemapActions.REMOVE, buildJsonObject { put("basemap", gone.id) }) else onBasemaps(BasemapActions.REPLACE, replaceParams(pickedSources("img", emptyList())))
            },
            onDismiss = { open.choosingBasemap = false },
        )
    }
    if (open.lan) LanDialog(graph, project) { open.lan = false }
    if (open.webLogin) WebLoginDialog(graph, open.webLoginCode.orEmpty()) {
        open.webLogin = false
        open.webLoginCode = null
    }
    if (open.pdf) {
        PdfDialog(graph, project, mapView, data.layers, onDismiss = { open.pdf = false }) { made ->
            open.pdf = false
            open.lostInGbk = null
            open.leftOut = listOfNotNull(
                made.without.takeIf { it.isNotEmpty() }?.let { withoutText.format(it.joinToString(separator)) },
                withheldText.takeIf { made.withheld },
            ).joinToString("\n").ifEmpty { null }
            open.exported = made.file
        }
    }
    if (open.converting) {
        CoordinateConvertDialog(
            graph = graph,
            near = near,
            onDismiss = { open.converting = false },
            onShow = { longitude, latitude ->
                open.converting = false
                onGoTo(longitude, latitude)
            },
        )
    }
    if (open.goingTo) {
        GoToDialog(
            graph = graph,
            near = near,
            onDismiss = { open.goingTo = false },
            onGo = { at ->
                open.goingTo = false
                scope.launch {
                    val degrees = if (Crs.same(at.srs, Crs.LONGITUDE_LATITUDE)) at.x to at.y else edits.convert(at.srs, Crs.LONGITUDE_LATITUDE, at.x, at.y)
                    if (degrees == null) data.failure = outsideText else onGoTo(degrees.first, degrees.second)
                }
            },
        )
    }
}

/** The measuring tools that take the whole screen: the clinometer for a plane or a line, the satellites, and the receiver outside the phone. */
@Composable
internal fun MeterSheets(graph: AppGraph, open: OpenSheets) {
    val context = LocalContext.current
    // The clinometer for the moment, from the measuring tools: nothing is recorded.
    if (open.clinometer) {
        ClinometerScreen(
            declination = remember {
                lastLocation(context, 600_000)?.let { GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), 0f, System.currentTimeMillis()).declination }
            },
            onRecord = null,
            onDismiss = { open.clinometer = false },
        )
    }
    // The same for a lineation, along the phone's long edge.
    if (open.lineation) {
        ClinometerScreen(
            declination = remember {
                lastLocation(context, 600_000)?.let { GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), 0f, System.currentTimeMillis()).declination }
            },
            onRecord = null,
            onDismiss = { open.lineation = false },
            line = true,
        )
    }
    // What the satellite receiver hears, from the location tools.
    if (open.satellites) GnssScreen(onDismiss = { open.satellites = false })
    if (open.receiver) ReceiverScreen(graph, onDismiss = { open.receiver = false })
}

/** What is asked before a drawing is dropped, or the map is left with edits not saved. */
@Composable
internal fun LeavingSheets(open: OpenSheets, draw: DrawingState, onLeave: () -> Unit, onSave: () -> Unit, onDiscard: () -> Unit) {
    if (draw.cancelling) {
        DropDrawingDialog(
            onDrop = {
                draw.cancelling = false
                draw.drawing = null
            },
            onDismiss = { draw.cancelling = false },
        )
    }
    if (draw.dropping) {
        DropDrawingDialog(
            onDrop = {
                draw.dropping = false
                draw.drawing = null
                onLeave()
            },
            onDismiss = { draw.dropping = false },
        )
    }
    if (open.leaving) {
        UnsavedDialog(
            onSave = {
                open.leaving = false
                onSave()
            },
            onDiscard = {
                open.leaving = false
                onDiscard()
            },
            onDismiss = { open.leaving = false },
        )
    }
}

/** The AI assistant and the choice of its model; [onRan] is given the project as it is once an action of the AI's has run. */
@Composable
internal fun AiSheets(graph: AppGraph, open: OpenSheets, onRan: suspend (JsonObject) -> Unit) {
    if (open.ai) {
        AiSheet(
            graph,
            onSettings = { open.aiModel = true },
            onRan = { (graph.invoke(Workspace.CURRENT) as? Outcome.Done)?.let { onRan(it.output.jsonObject) } },
            onDismiss = { open.ai = false },
        )
    }
    if (open.aiModel) AiModelDialog(graph.ai) { open.aiModel = false }
}

/** Exporting the whole project: its format, for one DXF its CRS, then the file to share. */
@Composable
internal fun ExportSheets(
    graph: AppGraph,
    project: String,
    data: MapProject,
    open: OpenSheets,
    near: Pair<Double, Double>?,
    onExport: (format: String, inView: Boolean, drawing: String?) -> Unit,
) {
    val context = LocalContext.current
    if (open.exporting) {
        ExportSheet(
            title = stringResource(R.string.layer_export_title, project),
            geometry = null,
            wholeProject = true,
            viewable = true,
            filtered = data.layers.any { it.text("filter") != null },
            onPick = { format, inView ->
                open.exporting = false
                if (format == ExportFormat.DXF) open.dxfInView = inView else onExport(format.id, inView, null)
            },
            onDismiss = { open.exporting = false },
        )
    }
    open.dxfInView?.let { inView ->
        DxfDialog(
            graph,
            layers = data.layers.mapNotNull { it.text("srs") },
            near = near,
            onExport = { drawing ->
                open.dxfInView = null
                onExport(ExportFormat.DXF.id, inView, drawing)
            },
            onDismiss = { open.dxfInView = null },
        )
    }
    open.exported?.let { file ->
        val title = stringResource(R.string.share_title)
        ExportedDialog(
            listOfNotNull(exportedText(file.path, open.lostInGbk), open.leftOut).joinToString("\n\n"),
            onShare = {
                open.exported = null
                share(context, file, title)
            },
            onDismiss = { open.exported = null },
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
