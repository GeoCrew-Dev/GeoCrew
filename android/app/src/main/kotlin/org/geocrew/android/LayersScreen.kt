package org.geocrew.android

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.Rule
import androidx.compose.material.icons.automirrored.rounded.ShowChart
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowDropDownCircle
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Event
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.FilterAlt
import androidx.compose.material.icons.rounded.FilterAltOff
import androidx.compose.material.icons.rounded.FilterCenterFocus
import androidx.compose.material.icons.rounded.FormatPaint
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Landscape
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Numbers
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Terrain
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.ToggleOn
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.files.manual.Help
import org.geocrew.core.project.Filters
import org.geocrew.core.project.Numbers
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.StyleMode
import org.geocrew.core.style.valuesFound
import org.geocrew.storage.AnalysisActions
import org.geocrew.storage.BasemapActions
import org.geocrew.storage.MAX_BREAKS
import org.geocrew.storage.NO_SHAPES
import org.geocrew.storage.RasterActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.OriginalActions
import org.geocrew.storage.Workspace

/** A layer of the open project, in its colour on the map, with its fields and how many features it has once read. */
data class LayerInfo(
    val name: String,
    val srs: String? = null,
    val id: String,
    val point: Boolean,
    val color: Color,
    val count: Int = 0,
    /** With a filter on: how many of them it lets through; null with none, or one that cannot be used. */
    val filtered: Int? = null,
    val fields: List<FormField> = emptyList(),
    /** In a project shared with a team: one the team's workspace has not taken yet (protocol v1 7.4). */
    val unsent: Boolean = false,
    /** Edited, and not saved yet. */
    val modified: Boolean = false,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val geometry: String? = null,
    val style: LayerStyle = LayerStyle(color.ofStyle),
    val group: String? = null,
    val shown: Boolean = visible,
    /** Its filter (ADR 0007), an SQLite expression; null for none. */
    val filter: String? = null,
    /** Too big for this phone's memory: not on the map nor in a table. */
    val tooBig: Boolean = false,
    /** The file of the user's it is changed with (ADR 0005); null for none. */
    val original: OriginalInfo? = null,
)

/** A group in the layer list (ADR 0017): its id, name, whether it is a vector layer, whether it shows, and what is in it in order, by the keys of its [rows]. */
data class GroupInfo(val id: String, val name: String, val vector: Boolean, val visible: Boolean, val rows: List<String>) {
    /** The layers in it, by name. */
    val layers: List<String> get() = rows.mapNotNull(::layerOf)
}

/** A node at the top of the layer list: a layer, a raster or a basemap by its row's key ([layerKey], [rasterKey], [basemapKey]), or a group with what is in it. */
sealed interface TopNode {
    data class Single(val row: String) : TopNode
    data class Group(val group: GroupInfo) : TopNode
}

/** The layer list's top nodes in order, as project.current gives them (ADR 0017); the layers alone for a project without a tree. */
fun listedTree(about: JsonObject): List<TopNode> {
    fun rowOf(node: JsonObject): String? {
        fun text(key: String) = (node[key] as? JsonPrimitive)?.contentOrNull
        return text("layer")?.let(::layerKey) ?: text("raster")?.let(::rasterKey) ?: text("basemap")?.let(::basemapKey)
    }

    val groups = about["groups"]?.jsonArray.orEmpty().mapNotNull { g ->
        val o = g.jsonObject
        val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        id to o
    }.toMap()
    val tree = about["tree"]?.jsonArray ?: return listedLayers(about).map { TopNode.Single(layerKey(it.name)) }
    return tree.mapNotNull { n ->
        val node = n.jsonObject
        rowOf(node)?.let { return@mapNotNull TopNode.Single(it) }
        val id = (node["group"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        val g = groups[id] ?: return@mapNotNull null
        TopNode.Group(
            GroupInfo(
                id,
                (g["name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                (g["vector"] as? JsonPrimitive)?.contentOrNull == "true",
                (g["visible"] as? JsonPrimitive)?.contentOrNull != "false",
                node["nodes"]?.jsonArray?.mapNotNull { rowOf(it.jsonObject) } ?: node["layers"]?.jsonArray.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(::layerKey) },
            ),
        )
    }
}

/** The layers project.current lists, in order, each in its colour on the map. */
fun listedLayers(about: JsonObject): List<LayerInfo> = about["layers"]?.jsonArray.orEmpty().mapNotNull { l ->
    val listed = l.jsonObject
    val name = (listed["name"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
    LayerInfo(
        name,
        (listed["srs"] as? JsonPrimitive)?.contentOrNull,
        (listed["id"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        (listed["geometry"] as? JsonPrimitive)?.contentOrNull == "POINT",
        styleOf(listed, layerColor(madeIndex(listed))).color.ui,
        geometry = (listed["geometry"] as? JsonPrimitive)?.contentOrNull,
        style = styleOf(listed, layerColor(madeIndex(listed))),
        // Its own switch; whether it shows also takes its group's.
        visible = ((listed["ownVisible"] ?: listed["visible"]) as? JsonPrimitive)?.contentOrNull != "false",
        opacity = (listed["opacity"] as? JsonPrimitive)?.contentOrNull?.toFloatOrNull() ?: 1f,
        group = (listed["group"] as? JsonPrimitive)?.contentOrNull,
        shown = (listed["visible"] as? JsonPrimitive)?.contentOrNull != "false",
        filter = (listed["filter"] as? JsonPrimitive)?.contentOrNull,
        original = OriginalInfo.of(listed),
    )
}

/** The plural for a count of a layer's features: points, lines or areas. */
fun countOf(geometry: String?): Int = when {
    geometry?.contains("LINE") == true -> R.plurals.lines_count
    geometry?.contains("POLYGON") == true -> R.plurals.areas_count
    geometry == NO_SHAPES -> R.plurals.rows_count
    else -> R.plurals.points_count
}

/** A layer's features as the layer page and the attribute table say them: "340 points", or with a filter on "12 / 340 points". */
@Composable
fun countText(geometry: String?, count: Int, filtered: Int?): String = ofAll(filtered, pluralStringResource(countOf(geometry), count, count))

/** [filtered] of [all], when a filter is on; else [all] alone. */
fun ofAll(filtered: Int?, all: String): String = if (filtered == null) all else "$filtered / $all"

// Where a hillshade can be lit from, in the order the chips show them.
private val LIGHT_LABELS = listOf(
    LIGHT_ALL to R.string.raster_light_all,
    "nw" to R.string.raster_light_nw, "n" to R.string.raster_light_n, "ne" to R.string.raster_light_ne, "e" to R.string.raster_light_e,
    "se" to R.string.raster_light_se, "s" to R.string.raster_light_s, "sw" to R.string.raster_light_sw, "w" to R.string.raster_light_w,
)

// The colours a relief can run through, in the order the chips show them.
private val RAMP_LABELS = listOf(RAMP_TERRAIN to R.string.raster_ramp_terrain, "blue_red" to R.string.raster_ramp_blue_red, "earth" to R.string.raster_ramp_earth)

/**
 * The heights [raster]'s relief is broken into bands at, typed as a line of
 * numbers; left empty, a smooth run of colours again.
 */
@Composable
private fun BreaksDialog(raster: RasterInfo, onDismiss: () -> Unit, onDone: (List<Double>) -> Unit) {
    var text by remember { mutableStateOf(raster.breaks.joinToString(", ", transform = ::breakText)) }
    val breaks = parseBreaks(text)
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.raster_breaks_title, raster.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.raster_breaks_body, MAX_BREAKS))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.raster_breaks)) },
                    singleLine = true,
                    isError = breaks == null,
                    supportingText = if (breaks == null) ({ Text(stringResource(R.string.raster_breaks_wrong, MAX_BREAKS)) }) else null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                )
            }
        },
        confirmButton = { TextButton(onClick = { breaks?.let(onDone) }, enabled = breaks != null) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A raster in a line: its format, its size in pixels, and [slow] when it is slow to draw zoomed out. */
private fun rasterDetail(raster: RasterInfo, slow: String): String {
    fun text(key: String) = (raster.info[key] as? JsonPrimitive)?.contentOrNull
    val size = text("width")?.let { w -> text("height")?.let { h -> "$w × $h" } }
    return listOfNotNull(text("format") ?: text("driver"), size, slow.takeIf { raster.pyramid != null }).joinToString(" · ")
}

/** A row of the layer list being put in a group: its [key], what it is called, and the group it is in now. */
private class Grouping(val key: String, val name: String, val group: String?)

/** A change to a layer's fields, made in a project with nothing unsaved: tried again once the edits are saved. */
private sealed interface FieldChange {
    val layer: String

    data class Add(override val layer: String, val name: String, val type: String, val limits: FieldLimits = FieldLimits()) : FieldChange

    data class Rename(override val layer: String, val field: String, val to: String) : FieldChange

    data class Delete(override val layer: String, val field: String) : FieldChange
}

/**
 * The project's layers and their fields (ADR 0004), from the map's layers
 * button: each layer's fields fold open under it; fields and layers are added
 * here, and fields renamed and deleted. Everything goes through actions (ADR 0010).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun LayersScreen(
    graph: AppGraph,
    project: String,
    onBack: () -> Unit,
    onZoom: (String) -> Unit = {},
    onTable: (String) -> Unit = {},
    onProfile: (String) -> Unit = {},
    onZoomTo: (List<Double>) -> Unit = {},
    onZoomLayers: (List<String>) -> Unit = {},
    onAddFile: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var layers by remember { mutableStateOf<List<LayerInfo>>(emptyList()) }
    // Until the layers are read, which may wait for another action to end, the page does not say there are none.
    var read by remember { mutableStateOf(false) }
    var tree by remember { mutableStateOf<List<TopNode>>(emptyList()) }
    // Groups are open until folded.
    val folded = remember { mutableStateMapOf<String, Boolean>() }
    var renamingGroup by remember { mutableStateOf<GroupInfo?>(null) }
    var grouping by remember { mutableStateOf<Grouping?>(null) }
    var newGroupFor by remember { mutableStateOf<Grouping?>(null) }
    var basemaps by remember { mutableStateOf<List<BasemapInfo>>(emptyList()) }
    var rasters by remember { mutableStateOf<List<RasterInfo>>(emptyList()) }
    var removing by remember { mutableStateOf<RasterInfo?>(null) }
    var breaking by remember { mutableStateOf<RasterInfo?>(null) }
    var speeding by remember { mutableStateOf<RasterInfo?>(null) }
    // The project's id, and the layers (by id) the crosshair does not snap to on this phone.
    var projectId by remember { mutableStateOf<String?>(null) }
    var unsnapped by remember { mutableStateOf(emptySet<String>()) }
    val open = remember { mutableStateMapOf<String, Boolean>() }
    // Which raster and basemap rows are open, by id.
    val folds = remember { mutableStateMapOf<String, Boolean>() }
    var fieldsOf by remember { mutableStateOf<String?>(null) }
    var describing by remember { mutableStateOf<LayerInfo?>(null) }
    var filtering by remember { mutableStateOf<LayerInfo?>(null) }
    var calculating by remember { mutableStateOf<LayerInfo?>(null) }
    // The layer whose filtered features to save as a layer of their own.
    var extracting by remember { mutableStateOf<LayerInfo?>(null) }
    // Whether this phone leads the team the project shares with: then it may make a shared layer read-only (ADR 0009).
    var leads by remember { mutableStateOf(false) }
    // Whether the project shares with a team at all: a range set on a shared layer stays on this phone.
    var linked by remember { mutableStateOf(false) }
    LaunchedEffect(project) {
        val status = (graph.invoke(SyncActions.STATUS) as? Outcome.Done)?.output as? JsonObject
        linked = status?.get("linked") == JsonPrimitive(true)
        leads = status?.get("linked") == JsonPrimitive(true) && status["leader"] == JsonPrimitive(true) && status["archived"] != JsonPrimitive(true)
    }
    var lockingOf by remember { mutableStateOf<LayerInfo?>(null) }
    // Shared layers the team deleted, hidden here (protocol v1 5.6): id and name, to bring back; the list when it is open.
    var deleted by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var showDeleted by remember { mutableStateOf(false) }
    val sync = syncTexts()
    var liking by remember { mutableStateOf<LayerInfo?>(null) }
    var copying by remember { mutableStateOf<LayerInfo?>(null) }
    var exporting by remember { mutableStateOf<LayerInfo?>(null) }
    var exported by remember { mutableStateOf<java.io.File?>(null) }
    // What of the text the last export in GBK could not hold.
    var lostInGbk by remember { mutableStateOf<Pair<Int, List<String>>?>(null) }
    var leftOut by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<LayerInfo?>(null) }
    var styling by remember { mutableStateOf<LayerInfo?>(null) }
    var reusing by remember { mutableStateOf<LayerInfo?>(null) }
    var deleting by remember { mutableStateOf<LayerInfo?>(null) }
    var adding by remember { mutableStateOf<LayerInfo?>(null) }
    var renamingField by remember { mutableStateOf<Pair<LayerInfo, FormField>?>(null) }
    var deletingField by remember { mutableStateOf<Pair<LayerInfo, FormField>?>(null) }
    var rangingField by remember { mutableStateOf<Pair<LayerInfo, FormField>?>(null) }
    // The layer and field whose rule in the form is being set, by their names, for the page may be made anew meanwhile.
    var ruling by rememberSaveable { mutableStateOf<Pair<String, String>?>(null) }
    var optionsField by remember { mutableStateOf<Pair<LayerInfo, FormField>?>(null) }
    var saveFirst by remember { mutableStateOf<FieldChange?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var loads by remember { mutableIntStateOf(0) }
    val texts = FailureTexts(
        unsaved = stringResource(R.string.failure_unsaved),
        failed = failures(),
        start = stringResource(R.string.start_failed),
        sync = syncTexts(),
    )

    val unsentText = stringResource(R.string.unsent)

    // What the team has (a shared field, a shared layer) changes with it, online (protocol v1 7.3): the action here
    // refuses it as online_only, and the sync action does it.
    suspend fun withTeam(action: String, params: JsonObject): Outcome {
        val done = graph.invoke(action, params)
        if ((done as? Outcome.Failed)?.code != Workspace.ONLINE_ONLY) return done
        val online = TEAM_ACTIONS[action] ?: return done
        return graph.invoke(online, params)
    }

    // A row put in above the first (a new group, a layer moved up) shows: a list at the top stays there.
    val listState = rememberLazyListState()
    // While a row is dragged, the order the list shows (ADR 0017), saved in one move when it is dropped; a group folded
    // for its drag opens again then.
    var draft by remember { mutableStateOf<List<TopNode>?>(null) }
    var unfoldAfter by remember { mutableStateOf<String?>(null) }
    // The order last sent to be saved, until the project shows it: a drag before then starts from there.
    var saving by remember { mutableStateOf<List<TopNode>?>(null) }
    val reorder = rememberReorderState(listState)
    LaunchedEffect(loads) {
        val atTop = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0
        val opened = graph.open(project)
        if (opened !is Outcome.Done) {
            failure = texts.of(opened)
            return@LaunchedEffect
        }
        deleted = ((graph.invoke(SyncActions.DELETED_LAYERS) as? Outcome.Done)?.output as? JsonObject)?.get("layers")?.jsonArray.orEmpty()
            .mapNotNull { it as? JsonObject }.mapNotNull { o ->
                fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull
                text("id")?.let { id -> id to text("name").orEmpty() }
            }
        basemaps = listedBasemaps(opened.output.jsonObject)
        tree = listedTree(opened.output.jsonObject)
        draft = null
        saving = null
        if (atTop) listState.requestScrollToItem(0)
        rasters = listedRasters(opened.output.jsonObject)
        projectId = (opened.output.jsonObject["id"] as? JsonPrimitive)?.contentOrNull
        unsnapped = projectId?.let(graph.settings::unsnapped).orEmpty()
        layers = listedLayers(opened.output.jsonObject).mapNotNull { layer ->
            when (val info = graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", layer.name) })) {
                is Outcome.Done -> {
                    val described = info.output.jsonObject
                    layer.copy(
                        count = described["count"]?.jsonPrimitive?.intOrNull ?: 0,
                        filtered = described["filtered"]?.jsonPrimitive?.intOrNull,
                        fields = shownFields(described),
                        unsent = described["unsent"] == JsonPrimitive(true),
                        modified = described["modified"] == JsonPrimitive(true),
                        tooBig = described["too_big"] == JsonPrimitive(true),
                    )
                }
                else -> {
                    failure = texts.of(info)
                    null
                }
            }
        }
        read = true
    }

    // A new layer from a template, or [like] another one: its fields, geometry type and CRS.
    fun createLayer(name: String, srs: String?, template: String?, like: String? = null) = scope.launch {
        val params = buildJsonObject {
            put("name", name)
            put("language", AppLanguage.speaking(context))
            if (srs != null) put("srs", srs)
            if (template != null) put("template", template)
            if (like != null) put("like", like)
        }
        when (val made = graph.invoke(Workspace.LAYER_CREATE, params)) {
            is Outcome.Done -> loads++
            else -> failure = texts.of(made)
        }
    }

    // Display changes are saved in the project at once; the page shows them when they are.
    fun display(action: String, params: JsonObject) = scope.launch {
        when (val done = withTeam(action, params)) {
            is Outcome.Done -> loads++
            else -> {
                // Refused as stale, the layer came in as the team has it: shown so, for the change to be done again.
                if ((done as? Outcome.Failed)?.code == SyncActions.STALE) loads++
                failure = texts.of(done)
            }
        }
    }

    // Tries again to write what was changed in [layer] into its file; what came of it is said until it is tapped away.
    fun writeOriginal(layer: LayerInfo) = scope.launch {
        val done = graph.invoke(OriginalActions.WRITE, buildJsonObject { put("layer", layer.name); put("language", AppLanguage.speaking(context)) })
        loads++
        failure = if (done is Outcome.Done) writtenText(context.resources, done.output.jsonObject)?.first else texts.of(done)
    }

    // Rows drag among the rows beside them; a group's open layers go with it. The drop saves where the row ended up.
    reorder.canMove = { key, to -> besides(draft ?: tree, key, to) }
    reorder.onMove = { key, to -> draft = movedRow(draft ?: tree, key, to) }
    reorder.blockOf = { key ->
        val group = (draft ?: tree).firstNotNullOfOrNull { node -> (node as? TopNode.Group)?.group?.takeIf { groupKey(it.id) == key } }
        if (group == null || folded[group.id] == true) listOf(key) else listOf(key) + group.rows
    }
    reorder.onDrop = { key ->
        unfoldAfter?.let { folded.remove(it) }
        unfoldAfter = null
        val order = draft ?: tree
        val params = moveParams(saving ?: tree, order, key)
        if (params == null) {
            if (saving == null) draft = null
        } else {
            saving = order
            scope.launch {
                when (val done = graph.invoke(Workspace.LAYER_MOVE, params)) {
                    is Outcome.Done -> loads++
                    else -> {
                        draft = null
                        saving = null
                        failure = texts.of(done)
                    }
                }
            }
        }
    }

    // A layer's row, opening to its legend and opacity: [at] its place among the [siblings] beside it, at the top or in group
    // [into], set in by [indent]; faded when its group is hidden. One item, so that it drags as one.
    fun androidx.compose.foundation.lazy.LazyListScope.layerRows(layer: LayerInfo, siblings: Int, at: Int, into: String?, indent: Dp, groupShown: Boolean) {
        // A table has nothing of its own on the map: no switch, no legend, and a tap opens its rows.
        val table = layer.geometry == NO_SHAPES
        val expanded = open[layer.name] == true && !table
        val key = layerKey(layer.name)
        item(key = key) {
            Column(reorderable(reorder, key)) {
                LayerRow(
                    title = layer.name,
                    marked = layer.modified,
                    detailError = layer.tooBig,
                    detail = listOfNotNull(
                        stringResource(R.string.layer_too_big).takeIf { layer.tooBig },
                        countText(layer.geometry, layer.count, layer.filtered),
                        unsentText.takeIf { layer.unsent },
                        stringResource(R.string.layer_shown_closer).takeIf { layer.style.zoom > 0 },
                        layer.filter?.let { stringResource(R.string.layer_filter_shown, filterSummary(it)) },
                        layer.original?.let { if (it.waiting == 0) stringResource(R.string.original_of, it.name) else pluralStringResource(R.plurals.original_waiting, it.waiting, it.name, it.waiting) },
                    ).joinToString(" · "),
                    visible = layer.visible,
                    onToggle = if (table) null else ({ display(Workspace.LAYER_DISPLAY, buildJsonObject { put("layer", layer.name); put("visible", !layer.visible) }) }),
                    swatch = { if (table) Icon(Icons.Rounded.TableChart, null) else LegendSwatch(layer.geometry, legendColors(layer), layer.shown, layer.style.drawnFor(null)) },
                    onClick = { if (table) onTable(layer.name) else open[layer.name] = !expanded },
                    modifier = Modifier.alpha(if (groupShown) 1f else 0.6f),
                    indent = indent,
                    handle = { DragHandle(reorder, key) },
                    more = {
                        fun place(index: Int) = buildJsonObject {
                            put("layer", layer.name)
                            into?.let { put("into", it) }
                            put("index", index)
                        }
                        MoreMenu(
                            listOfNotNull(
                                MoreItem(R.string.zoom_to_layer, Icons.Rounded.ZoomIn, enabled = !layer.tooBig) { onZoom(layer.name) }.takeIf { !table },
                                MoreItem(R.string.attribute_table, Icons.Rounded.TableChart) { onTable(layer.name) },
                            ) + listOfNotNull(
                                // Points along a line with their heights, as the profile tool makes them.
                                MoreItem(R.string.profile_show, Icons.AutoMirrored.Rounded.ShowChart) { onProfile(layer.name) }
                                    .takeIf { layer.point && profileFields(layer.fields) != null },
                            ) + listOfNotNull(
                                MoreItem(R.string.style, Icons.Rounded.Palette) { styling = layer }.takeIf { !table },
                                MoreItem(R.string.style_use, Icons.Rounded.FormatPaint) { reusing = layer }.takeIf { !table },
                                MoreItem(R.string.layer_fields, Icons.AutoMirrored.Rounded.List) { fieldsOf = layer.name },
                                MoreItem(R.string.calculate, Icons.Rounded.Calculate, enabled = !layer.tooBig) { calculating = layer },
                                MoreItem(R.string.layer_filter, Icons.Rounded.FilterAlt) { filtering = layer },
                            ) + listOfNotNull(
                                MoreItem(R.string.layer_filter_clear, Icons.Rounded.FilterAltOff) {
                                    display(Workspace.LAYER_FILTER, buildJsonObject { put("layer", layer.name); put("filter", "") })
                                }.takeIf { layer.filter != null },
                                MoreItem(R.string.extract_filtered, Icons.Rounded.LibraryAdd) { extracting = layer }.takeIf { layer.filter != null },
                            ) + listOfNotNull(
                                MoreItem(R.string.move_up, Icons.Rounded.ArrowUpward, enabled = at > 0) { display(Workspace.LAYER_MOVE, place(at - 1)) },
                                MoreItem(R.string.move_down, Icons.Rounded.ArrowDownward, enabled = at < siblings - 1) { display(Workspace.LAYER_MOVE, place(at + 1)) },
                                MoreItem(R.string.layer_move_to_group, Icons.Rounded.DriveFileMove) { grouping = Grouping(key, layer.name, layer.group) },
                                MoreItem(R.string.layer_snap, Icons.Rounded.FilterCenterFocus, checked = layer.id !in unsnapped) {
                                    projectId?.let { id ->
                                        graph.settings.setSnapsTo(id, layer.id, layer.id in unsnapped)
                                        unsnapped = graph.settings.unsnapped(id)
                                    }
                                }.takeIf { !table },
                                // An online project's data does not leave the app (ADR 0018).
                                MoreItem(R.string.layer_export, Icons.Rounded.SaveAlt, enabled = graph.exportable(project)) { exporting = layer },
                            ) + listOfNotNull(
                                MoreItem(R.string.original_write, Icons.Rounded.Save) { writeOriginal(layer) }.takeIf { (layer.original?.waiting ?: 0) > 0 },
                                MoreItem(R.string.original_leave, Icons.Rounded.LinkOff) { display(OriginalActions.LEAVE, buildJsonObject { put("layer", layer.name) }) }.takeIf { layer.original != null },
                            ) + listOf(
                                MoreItem(R.string.layer_like, Icons.Rounded.ContentCopy) { liking = layer },
                                MoreItem(R.string.layer_copy, Icons.Rounded.FileCopy) { copying = layer },
                                MoreItem(R.string.layer_rename, Icons.Rounded.Edit) { renaming = layer },
                                MoreItem(R.string.layer_properties, Icons.Rounded.Info) { describing = layer },
                            ) + listOfNotNull(
                                // A shared layer the leader may make read-only for the team (ADR 0009).
                                MoreItem(R.string.layer_read_only, Icons.Rounded.Lock) { lockingOf = layer }.takeIf { leads && !layer.unsent },
                            ) + listOf(
                                null,
                                MoreItem(R.string.delete, Icons.Rounded.DeleteOutline, danger = true) { deleting = layer },
                            ),
                        )
                    },
                )
                AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column(Modifier.padding(start = ROW_TEXT + indent, end = 16.dp, bottom = 8.dp)) {
                        // The legend of a style by values, ranges or rules: each symbol and what it stands for, then the rest.
                        if (layer.style.mode != StyleMode.SINGLE) {
                            val names = layer.style.rules?.map { ruleText(it) } ?: layer.style.ranges?.map { rangeText(it) } ?: layer.style.classes.map { it.value }
                            val looks = layer.style.looks()
                            for ((text, look) in (names + stringResource(R.string.style_other)).zip(looks.drop(1) + looks.first())) {
                                Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                                    LegendSwatch(layer.geometry, listOf(look.color.ui), visible = true, look)
                                    Spacer(Modifier.width(12.dp))
                                    Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                        OpacitySlider(layer.opacity) { opacity ->
                            display(Workspace.LAYER_DISPLAY, buildJsonObject { put("layer", layer.name); put("opacity", opacity.toDouble()) })
                        }
                    }
                }
            }
        }
    }

    // A raster's row, among the layers as they are ([layerRows]), opening to how it is drawn.
    fun androidx.compose.foundation.lazy.LazyListScope.rasterRows(raster: RasterInfo, siblings: Int, at: Int, into: String?, indent: Dp, groupShown: Boolean) {
        val key = rasterKey(raster.name)
        val expanded = folds[key] == true
        item(key = key) {
            Column(reorderable(reorder, key)) {
                LayerRow(
                    title = raster.name,
                    detail = if (raster.missing) stringResource(R.string.raster_missing) else rasterDetail(raster, stringResource(R.string.pyramid_slow)),
                    detailError = raster.missing,
                    visible = raster.switched,
                    onToggle = { display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); put("visible", !raster.switched) }) },
                    swatch = { Icon(Icons.Rounded.Terrain, null, modifier = Modifier.alpha(if (raster.visible) 1f else 0.38f)) },
                    onClick = { folds[key] = !expanded },
                    modifier = Modifier.alpha(if (groupShown) 1f else 0.6f),
                    indent = indent,
                    handle = { DragHandle(reorder, key) },
                    more = {
                        // A single band (a DEM) can be drawn in grey, shaded, or coloured by height.
                        val renders = if (raster.single && !raster.missing) {
                            listOf(
                                Triple(RENDER_DEFAULT, R.string.raster_grey, Icons.Rounded.Contrast),
                                Triple(RENDER_HILLSHADE, R.string.raster_hillshade, Icons.Rounded.Landscape),
                                Triple(RENDER_RELIEF, R.string.raster_relief, Icons.Rounded.Palette),
                            )
                        } else {
                            emptyList()
                        }
                        MoreMenu(
                            listOf(
                                MoreItem(R.string.zoom_to_layer, Icons.Rounded.ZoomIn, enabled = raster.extent != null && !raster.missing) {
                                    raster.extent?.let(onZoomTo)
                                },
                            ) + renders.map { (render, label, icon) ->
                                MoreItem(label, icon, checked = raster.render == render) {
                                    display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); put("render", render) })
                                }
                            } + listOf(
                                // The raster on top is drawn over the others.
                                MoreItem(R.string.move_up, Icons.Rounded.ArrowUpward, enabled = at > 0) {
                                    display(Workspace.LAYER_MOVE, placeParams(key, into, at - 1))
                                },
                                MoreItem(R.string.move_down, Icons.Rounded.ArrowDownward, enabled = at < siblings - 1) {
                                    display(Workspace.LAYER_MOVE, placeParams(key, into, at + 1))
                                },
                                MoreItem(R.string.layer_move_to_group, Icons.Rounded.DriveFileMove) { grouping = Grouping(key, raster.name, into) },
                            ) + listOfNotNull(
                                // Big, with no smaller copies to draw from.
                                raster.pyramid?.let { MoreItem(R.string.pyramid_item, Icons.Rounded.Speed) { speeding = raster } },
                            ) + listOf(
                                null,
                                MoreItem(R.string.raster_remove, Icons.Rounded.DeleteOutline, danger = true) { removing = raster },
                            ),
                        )
                    },
                )
                AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column(Modifier.padding(start = ROW_TEXT + indent, end = 16.dp, bottom = 8.dp)) {
                        OpacitySlider(raster.opacity) { opacity ->
                            display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); put("opacity", opacity.toDouble()) })
                        }
                        // A hillshade (alone, or shading a relief) is lit from all sides, or from one, which brings out what runs
                        // across that light.
                        val lit = raster.render == RENDER_HILLSHADE || (raster.render == RENDER_RELIEF && raster.shade)
                        if (raster.single && lit && !raster.missing) {
                            Text(stringResource(R.string.raster_light), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for ((light, label) in LIGHT_LABELS) {
                                    FilterChip(
                                        selected = raster.light == light,
                                        onClick = { display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); put("light", light) }) },
                                        label = { Text(stringResource(label)) },
                                    )
                                }
                            }
                        }
                        // A relief runs through one of a few sets of colours, lowest to highest.
                        if (raster.single && raster.render == RENDER_RELIEF && !raster.missing) {
                            Text(stringResource(R.string.raster_ramp), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for ((ramp, label) in RAMP_LABELS) {
                                    FilterChip(
                                        selected = raster.ramp == ramp,
                                        onClick = { display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); put("ramp", ramp) }) },
                                        label = { Text(stringResource(label)) },
                                    )
                                }
                            }
                            // Or in bands, one colour each, broken at heights the user types.
                            Text(stringResource(R.string.raster_breaks), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (raster.breaks.isEmpty()) stringResource(R.string.raster_breaks_none) else raster.breaks.joinToString(", ", transform = ::breakText),
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { breaking = raster }) { Text(stringResource(R.string.raster_breaks_set)) }
                            }
                            // And shaded by its hillshade, so the slopes show through the colours.
                            FilterChip(
                                selected = raster.shade,
                                onClick = { display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); put("shade", !raster.shade) }) },
                                label = { Text(stringResource(R.string.raster_shade)) },
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    // A basemap's row.
    fun androidx.compose.foundation.lazy.LazyListScope.basemapRows(basemap: BasemapInfo, siblings: Int, at: Int) {
        val key = basemapKey(basemap.id)
        val expanded = folds[key] == true
        item(key = key) {
            Column(reorderable(reorder, key)) {
                LayerRow(
                    title = tiandituName(basemap.source)?.let { stringResource(it) } ?: graph.ownMaps.list.firstOrNull { it.kind == basemap.source }?.name ?: stringResource(R.string.basemap_not_here, basemap.name),
                    detail = stringResource(R.string.basemap_row),
                    visible = basemap.visible,
                    onToggle = { display(Workspace.BASEMAP_DISPLAY, buildJsonObject { put("basemap", basemap.id); put("visible", !basemap.visible) }) },
                    swatch = { Icon(Icons.Rounded.Public, null, modifier = Modifier.alpha(if (basemap.visible) 1f else 0.38f)) },
                    onClick = { folds[key] = !expanded },
                    handle = { DragHandle(reorder, key) },
                    more = {
                        MoreMenu(
                            listOf(
                                MoreItem(R.string.move_up, Icons.Rounded.ArrowUpward, enabled = at > 0) {
                                    display(Workspace.LAYER_MOVE, placeParams(key, null, at - 1))
                                },
                                MoreItem(R.string.move_down, Icons.Rounded.ArrowDownward, enabled = at < siblings - 1) {
                                    display(Workspace.LAYER_MOVE, placeParams(key, null, at + 1))
                                },
                                null,
                                MoreItem(R.string.raster_remove, Icons.Rounded.DeleteOutline, danger = true) {
                                    display(BasemapActions.REMOVE, buildJsonObject { put("basemap", basemap.id) })
                                },
                            ),
                        )
                    },
                )
                AnimatedVisibility(expanded, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column(Modifier.padding(start = ROW_TEXT, end = 16.dp, bottom = 8.dp)) {
                        OpacitySlider(basemap.opacity) { opacity ->
                            display(Workspace.BASEMAP_DISPLAY, buildJsonObject { put("basemap", basemap.id); put("opacity", opacity.toDouble()) })
                        }
                    }
                }
            }
        }
    }

    // A number field's range is set at once, with nothing to save first; values already there stay.
    fun setRange(layer: String, field: String, min: Double?, max: Double?) = scope.launch {
        val params = buildJsonObject {
            put("layer", layer)
            put("field", field)
            min?.let { put("min", it) }
            max?.let { put("max", it) }
        }
        when (val done = graph.invoke(Workspace.FIELD_RANGE, params)) {
            is Outcome.Done -> loads++
            else -> failure = texts.of(done)
        }
    }

    // A text field's options are set at once too, like a range; values already there stay.
    fun setOptions(layer: String, field: String, options: List<String>) = scope.launch {
        val params = buildJsonObject {
            put("layer", layer)
            put("field", field)
            putJsonArray("options") { options.forEach { add(it) } }
        }
        when (val done = withTeam(Workspace.FIELD_OPTIONS, params)) {
            is Outcome.Done -> loads++
            else -> failure = texts.of(done)
        }
    }

    // A layer's fields change in a project with nothing unsaved: its file is opened again. An attitude is two
    // whole-number fields, dip direction and dip, added one after the other.
    val attitudeNames = attitudeNames()
    val lineationNames = lineationNames()
    fun changeField(change: FieldChange) = scope.launch {
        val steps = when {
            change is FieldChange.Add && change.type == ATTITUDE -> attitudeNames.map { FieldChange.Add(change.layer, it, "integer") }
            // A lineation likewise: trend and plunge.
            change is FieldChange.Add && change.type == LINEATION -> lineationNames.map { FieldChange.Add(change.layer, it, "integer") }
            else -> listOf(change)
        }
        for (step in steps) {
            val params = buildJsonObject {
                put("layer", step.layer)
                when (step) {
                    is FieldChange.Add -> {
                        put("name", step.name)
                        put("type", step.type)
                    }
                    is FieldChange.Rename -> {
                        put("field", step.field)
                        put("to", step.to)
                    }
                    is FieldChange.Delete -> put("field", step.field)
                }
            }
            val action = when (step) {
                is FieldChange.Add -> Workspace.FIELD_ADD
                is FieldChange.Rename -> Workspace.FIELD_RENAME
                is FieldChange.Delete -> Workspace.FIELD_DELETE
            }
            when (val done = withTeam(action, params)) {
                is Outcome.Done -> {
                    loads++
                    // Deleting said beforehand that the filter goes.
                    if (step is FieldChange.Rename) failure = filtersTouched(context, done.output.jsonObject)
                    // What the new field takes, set as the field menu sets it; the field stays if this fails.
                    if (step is FieldChange.Add) {
                        val limits = step.limits
                        if (limits.min != null || limits.max != null) setRange(step.layer, step.name, limits.min, limits.max).join()
                        if (limits.options.isNotEmpty()) setOptions(step.layer, step.name, limits.options).join()
                    }
                }
                is Outcome.Failed -> {
                    if (done.code == SyncActions.STALE) loads++
                    if (done.code == "unsaved") saveFirst = change else failure = texts.of(done)
                    return@launch
                }
                else -> {
                    failure = texts.of(done)
                    return@launch
                }
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.map_layers)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
                },
                actions = { HelpButton(Help.LAYERS) },
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState) {
            if (layers.isEmpty() && !read) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else if (layers.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.layers_none),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            // One row a layer, folded (ADR 0017): shown or hidden, its look in small, its name and count, and the ⋮ with
            // everything else. Opened, the row shows the full legend and how opaque the layer is. A group's layers come
            // under it, set in, unless it is folded.
            val byName = layers.associateBy { it.name }
            fun row(key: String, siblings: Int, at: Int, group: GroupInfo?) {
                val indent = if (group == null) 0.dp else GROUP_INDENT
                layerOf(key)?.let(byName::get)?.let { layerRows(it, siblings, at, group?.id, indent, groupShown = group?.visible != false) }
                rasters.firstOrNull { rasterKey(it.name) == key }?.let { rasterRows(it, siblings, at, group?.id, indent, groupShown = group?.visible != false) }
                basemaps.firstOrNull { basemapKey(it.id) == key }?.let { basemapRows(it, siblings, at) }
            }
            for ((top, node) in (draft ?: tree).withIndex()) {
                when (node) {
                    is TopNode.Single -> row(node.row, siblings = tree.size, at = top, group = null)
                    is TopNode.Group -> {
                        val group = node.group
                        val open = folded[group.id] != true
                        val key = groupKey(group.id)
                        item(key = key) {
                            LayerRow(
                                title = group.name,
                                detail = pluralStringResource(R.plurals.layers_count, group.rows.size, group.rows.size),
                                visible = group.visible,
                                onToggle = { display(Workspace.GROUP_DISPLAY, buildJsonObject { put("group", group.id); put("visible", !group.visible) }) },
                                // A vector layer's group (its points, lines and areas) apart from a folder of layers.
                                swatch = { Icon(if (group.vector) Icons.Rounded.Layers else if (open) Icons.Rounded.FolderOpen else Icons.Rounded.Folder, null) },
                                onClick = { folded[group.id] = open },
                                modifier = reorderable(reorder, key),
                                // A group drags folded, its layers with it, and opens again where it is dropped.
                                handle = {
                                    DragHandle(reorder, key, onStart = {
                                        if (folded[group.id] != true) {
                                            folded[group.id] = true
                                            unfoldAfter = group.id
                                        }
                                    })
                                },
                                more = {
                                    MoreMenu(
                                        listOf(
                                            MoreItem(R.string.move_up, Icons.Rounded.ArrowUpward, enabled = top > 0) {
                                                display(Workspace.LAYER_MOVE, buildJsonObject { put("group", group.id); put("index", top - 1) })
                                            },
                                            MoreItem(R.string.move_down, Icons.Rounded.ArrowDownward, enabled = top < tree.size - 1) {
                                                display(Workspace.LAYER_MOVE, buildJsonObject { put("group", group.id); put("index", top + 1) })
                                            },
                                            MoreItem(R.string.layer_rename, Icons.Rounded.Edit) { renamingGroup = group },
                                            MoreItem(R.string.zoom_to_group, Icons.Rounded.ZoomIn, enabled = group.layers.isNotEmpty()) { onZoomLayers(group.layers) },
                                            null,
                                            MoreItem(R.string.group_ungroup, Icons.Rounded.FolderOff) {
                                                display(Workspace.GROUP_REMOVE, buildJsonObject { put("group", group.id) })
                                            },
                                        ),
                                    )
                                },
                            )
                        }
                        if (open) {
                            for ((i, key) in group.rows.withIndex()) row(key, siblings = group.rows.size, at = i, group = group)
                        }
                    }
                }
            }
            item(key = "new") {
                // A new layer, or data from a file (a raster for now).
                FlowRow(Modifier.animateItem().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { naming = true }) {
                        Icon(Icons.Rounded.Add, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.layer_new))
                    }
                    OutlinedButton(onClick = onAddFile) {
                        Icon(Icons.Rounded.FolderOpen, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.layer_from_file))
                    }
                    // The leader's to bring back (manage_layers); a member would only be refused.
                    if (leads && deleted.isNotEmpty()) {
                        TextButton(onClick = { showDeleted = true }) { Text(pluralStringResource(R.plurals.layer_deleted_by_team, deleted.size, deleted.size)) }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    breaking?.let { raster ->
        BreaksDialog(
            raster = raster,
            onDismiss = { breaking = null },
            onDone = { breaks ->
                breaking = null
                display(RasterActions.DISPLAY, buildJsonObject { put("name", raster.name); putJsonArray("breaks") { breaks.forEach { add(it) } } })
            },
        )
    }
    speeding?.let { raster ->
        PyramidDialog(graph, raster, bytes = raster.pyramid ?: 0, onDismiss = { speeding = null }, onMade = { speeding = null; loads++ })
    }
    removing?.let { raster ->
        AppDialog(
            onDismissRequest = { removing = null },
            title = { Text(stringResource(R.string.raster_remove_title, raster.name)) },
            text = { Text(stringResource(R.string.raster_remove_body)) },
            confirmButton = {
                TextButton(onClick = {
                    removing = null
                    display(RasterActions.REMOVE, buildJsonObject { put("name", raster.name) })
                }) { Text(stringResource(R.string.raster_remove), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (naming) {
        NewLayerDialog(
            existing = layers.map { it.name },
            suggested = stringResource(R.string.layer_default_name),
            onDismiss = { naming = false },
            onCreate = { name, srs, template ->
                naming = false
                createLayer(name, srs, template)
            },
            kinds = true,
            graph = graph,
            // The zones that apply follow where the map was last.
            near = graph.cameras[project]?.target?.let { it.longitude to it.latitude },
        )
    }
    fieldsOf?.let { name ->
        val layer = layers.firstOrNull { it.name == name }
        if (layer != null) {
            FieldsSheet(
                layer = layer.name,
                fields = layer.fields,
                detail = { field ->
                    val kind = field.range?.let { stringResource(R.string.field_type_range, typeName(field.type), rangeText(it)) } ?: typeName(field.type)
                    val options = field.options?.let { pluralStringResource(R.plurals.field_options_count, it.size, it.size) }
                    val rule = field.rule?.let { ruleSummary(it) }
                    listOfNotNull(kind, options, rule, stringResource(R.string.rule_summary_broken).takeIf { field.ruleBroken }, unsentText.takeIf { field.unsent }).joinToString(" · ")
                },
                icon = { fieldIcon(it.type) },
                menu = { field ->
                    FieldMenu(
                        onRename = { renamingField = layer to field },
                        onRange = if (field.type in NUMBER_TYPES) ({ rangingField = layer to field }) else null,
                        onOptions = if (field.type == "string") ({ optionsField = layer to field }) else null,
                        onRule = if (settable(field.type)) ({ ruling = layer.name to field.name }) else null,
                        onDelete = { deletingField = layer to field },
                    )
                },
                onAdd = { adding = layer },
                onDismiss = { fieldsOf = null },
            )
        }
    }
    grouping?.let { row ->
        // Into a group, a new one, or out of the one it is in, just under it. A vector layer takes only its own parts.
        val groups = tree.mapNotNull { (it as? TopNode.Group)?.group }.filter { layerOf(row.key) != null || !it.vector }
        GroupPicker(
            layer = row.name,
            groups = groups.filter { it.id != row.group }.map { it.id to it.name },
            inGroup = row.group != null,
            onPick = { id ->
                grouping = null
                display(Workspace.LAYER_MOVE, placeParams(row.key, id, Int.MAX_VALUE / 2))
            },
            onNew = {
                grouping = null
                newGroupFor = row
            },
            onOut = {
                grouping = null
                val at = tree.indexOfFirst { (it as? TopNode.Group)?.group?.id == row.group }
                display(Workspace.LAYER_MOVE, placeParams(row.key, null, at + 1))
            },
            onDismiss = { grouping = null },
        )
    }
    newGroupFor?.let { row ->
        GroupNameDialog(
            title = stringResource(R.string.layer_group_new),
            current = "",
            existing = tree.mapNotNull { (it as? TopNode.Group)?.group?.name },
            onDismiss = { newGroupFor = null },
            onDone = { name ->
                newGroupFor = null
                val layer = layerOf(row.key)
                if (layer != null) {
                    display(Workspace.GROUP_CREATE, buildJsonObject { put("name", name); putJsonArray("layers") { add(layer) } })
                } else {
                    // Made where the raster is, and the raster put in it.
                    val at = placeOf(tree, row.key)?.takeIf { it.first == "" }?.second ?: 0
                    scope.launch {
                        val made = graph.invoke(Workspace.GROUP_CREATE, buildJsonObject { put("name", name) })
                        val id = (made as? Outcome.Done)?.let { d -> listedTree(d.output.jsonObject).firstNotNullOfOrNull { (it as? TopNode.Group)?.group?.takeIf { g -> g.name == name.trim() }?.id } }
                        if (id == null) {
                            failure = texts.of(made)
                            return@launch
                        }
                        graph.invoke(Workspace.LAYER_MOVE, buildJsonObject { put("group", id); put("index", at) })
                        display(Workspace.LAYER_MOVE, placeParams(row.key, id, 0))
                    }
                }
            },
        )
    }
    renamingGroup?.let { group ->
        GroupNameDialog(
            title = stringResource(R.string.layer_rename),
            current = group.name,
            existing = tree.mapNotNull { (it as? TopNode.Group)?.group?.name },
            onDismiss = { renamingGroup = null },
            onDone = { name ->
                renamingGroup = null
                display(Workspace.GROUP_RENAME, buildJsonObject { put("group", group.id); put("to", name) })
            },
        )
    }
    exporting?.let { layer ->
        // A layer on its own, for another program, in a format chosen from the list.
        ExportSheet(
            title = stringResource(R.string.layer_export_title, layer.name),
            geometry = layer.geometry,
            wholeProject = false,
            viewable = graph.views[project] != null,
            filtered = layer.filter != null,
            onPick = { format, inView ->
                exporting = null
                scope.launch {
                    val params = buildJsonObject {
                        put("format", format.id)
                        put("layer", layer.name)
                        put("language", AppLanguage.speaking(context))
                        if (inView) graph.views[project]?.let { v -> putJsonArray("view") { v.forEach { add(it) } } }
                    }
                    val done = graph.invoke(Workspace.EXPORT, params)
                    if (done is Outcome.Done) {
                        lostInGbk = unencodableOf(done.output.jsonObject)
                        leftOut = leftOutOf(context, done.output.jsonObject)
                        exported = java.io.File(done.output.jsonObject.getValue("path").jsonPrimitive.content)
                    } else {
                        failure = texts.of(done)
                    }
                }
            },
            onDismiss = { exporting = null },
        )
    }
    exported?.let { file ->
        val title = stringResource(R.string.share_title)
        AppDialog(
            onDismissRequest = { exported = null },
            icon = { Icon(Icons.Rounded.SaveAlt, null) },
            text = { Text(listOfNotNull(exportedText(file.path, lostInGbk), leftOut).joinToString("\n\n")) },
            confirmButton = {
                TextButton(onClick = {
                    exported = null
                    share(context, file, title)
                }) { Text(stringResource(R.string.share)) }
            },
            dismissButton = { TextButton(onClick = { exported = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
    describing?.let { layer ->
        // The box around its features is read when the dialog opens: it reads every feature.
        var extent by remember(layer.name) { mutableStateOf<List<Double>?>(null) }
        var source by remember(layer.name) { mutableStateOf<String?>(null) }
        LaunchedEffect(layer.name) {
            val read = graph.invoke(Workspace.LAYER_INFO, buildJsonObject { put("layer", layer.name); put("extent", true) })
            val info = (read as? Outcome.Done)?.output as? JsonObject
            extent = info?.get("extent")?.let { it as? JsonArray }
                ?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 }
            source = layerSource(info)
        }
        LayerPropertiesDialog(layer.name, layer.geometry, ofAll(layer.filtered, layer.count.toString()), layer.fields.size, layer.srs, extent, source, onDismiss = { describing = null })
    }
    lockingOf?.let { layer -> ReadOnlyLayerDialog(graph, layer.name, onDismiss = { lockingOf = null }, onFailed = { failure = it }) }
    if (showDeleted) {
        DeletedLayersDialog(deleted, onDismiss = { showDeleted = false }, onRestore = { id ->
            showDeleted = false
            scope.launch {
                var done = graph.invoke(SyncActions.LAYER_RESTORE, buildJsonObject { put("id", id) })
                // Back in the team: the sync brings it back here.
                if (done is Outcome.Done) done = graph.sync()
                if (done is Outcome.Done || overtaken(done)) loads++ else failure = sync.of(done)
            }
        })
    }
    liking?.let { layer ->
        NewLayerDialog(
            existing = layers.map { it.name },
            suggested = layer.name,
            onDismiss = { liking = null },
            onCreate = { name, _, _ ->
                liking = null
                createLayer(name, null, null, like = layer.name)
            },
        )
    }
    filtering?.let { layer ->
        val wrong = FunctionNames.FAILURES.mapValues { (_, words) -> stringResource(words) }
        LayerFilterDialog(layer, onDismiss = { filtering = null }) { filter ->
            val done = graph.invoke(Workspace.LAYER_FILTER, buildJsonObject { put("layer", layer.name); put("filter", filter) })
            if (done is Outcome.Done) {
                filtering = null
                loads++
                null
            } else {
                (done as? Outcome.Failed)?.code?.let(wrong::get) ?: texts.of(done)
            }
        }
    }
    calculating?.let { layer ->
        CalculateDialog(graph, layer.name, layer.fields, filtered = layer.filter != null, onChanged = { loads++ }, onDismiss = { calculating = null })
    }
    extracting?.let { layer ->
        ExtractDialog(graph, layer.name, filter = layer.filter, onRan = { loads++ }, onDismiss = { extracting = null }, onTable = onTable, onZoom = onZoom)
    }
    reusing?.let { layer ->
        StyleShareDialog(graph, project, layer.name, layers.filter { it.name != layer.name }, onChanged = { loads++ }, onDismiss = { reusing = null })
    }
    styling?.let { layer ->
        val wrong = FunctionNames.FAILURES.mapValues { (_, words) -> stringResource(words) }
        // What [action] says of the layer; nothing, once said why, when it fails.
        suspend fun ask(action: String, field: String? = null): JsonObject {
            val answered = graph.invoke(action, buildJsonObject { put("layer", layer.name); if (field != null) put("field", field) })
            if (answered !is Outcome.Done) failure = texts.of(answered)
            return (answered as? Outcome.Done)?.output as? JsonObject ?: JsonObject(emptyMap())
        }
        StyleDialog(
            layer = layer.name,
            geometry = layer.geometry,
            style = layer.style,
            fields = layer.fields,
            valuesOf = { valuesFound(ask(Workspace.FIELD_VALUES, it)) },
            read = { ask(Workspace.FEATURES)["features"] as? JsonArray ?: JsonArray(emptyList()) },
            onDismiss = { styling = null },
            onSave = { style ->
                scope.launch {
                    val done = withTeam(Workspace.LAYER_STYLE, buildJsonObject { put("layer", layer.name); put("style", style.json()) })
                    val badCondition = (done as? Outcome.Failed)?.code?.let(wrong::get)
                    if (badCondition != null) {
                        // A rule written by hand that the layer cannot use: the dialog stays, for it to be put right.
                        failure = badCondition
                        return@launch
                    }
                    styling = null
                    if (done is Outcome.Done || (done as? Outcome.Failed)?.code == SyncActions.STALE) loads++
                    if (done !is Outcome.Done) failure = texts.of(done)
                }
            },
            onReset = {
                styling = null
                display(Workspace.LAYER_STYLE, buildJsonObject { put("layer", layer.name); put("style", JsonObject(emptyMap())) })
            },
        )
    }
    copying?.let { layer ->
        val copyName = stringResource(R.string.layer_copy_name, layer.name)
        RenameLayerDialog(
            current = freeCopyName(copyName, layers.map { it.name }),
            existing = layers.map { it.name },
            title = R.string.layer_copy,
            confirm = R.string.layer_copy_make,
            renaming = false,
            onDismiss = { copying = null },
            onRename = { to ->
                copying = null
                display(Workspace.LAYER_COPY, buildJsonObject { put("layer", layer.name); put("name", to) })
            },
        )
    }
    renaming?.let { layer ->
        RenameLayerDialog(
            current = layer.name,
            existing = layers.map { it.name },
            onDismiss = { renaming = null },
            onRename = { to ->
                renaming = null
                open.remove(layer.name)?.let { open[to] = it }
                display(Workspace.LAYER_RENAME, buildJsonObject { put("layer", layer.name); put("to", to) })
            },
        )
    }
    deleting?.let { layer ->
        AppDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(Icons.Rounded.DeleteOutline, null) },
            title = { Text(stringResource(R.string.layer_delete_title, layer.name)) },
            text = { Text(pluralStringResource(R.plurals.layer_delete_body, layer.count, layer.count)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    display(Workspace.LAYER_DELETE, buildJsonObject { put("layer", layer.name) })
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    adding?.let { layer ->
        AddFieldDialog(
            existing = layer.fields.map { it.name },
            onDismiss = { adding = null },
            rangeOnlyHere = linked && !layer.unsent,
            onAdd = { name, type, limits ->
                adding = null
                changeField(FieldChange.Add(layer.name, name, type, limits))
            },
        )
    }
    ruling?.let { (layer, name) ->
        val fields = layers.firstOrNull { it.name == layer }?.fields.orEmpty()
        fields.firstOrNull { it.name == name }?.let { field ->
            FieldRuleDialog(graph, layer, field, fields, linked = linked, onSaved = { ruling = null; loads++ }, onDismiss = { ruling = null })
        }
    }
    rangingField?.let { (layer, field) ->
        RangeDialog(field, onlyHere = linked, onDismiss = { rangingField = null }) { min, max ->
            rangingField = null
            setRange(layer.name, field.name, min, max)
        }
    }
    optionsField?.let { (layer, field) ->
        OptionsDialog(field, onDismiss = { optionsField = null }) { options ->
            optionsField = null
            setOptions(layer.name, field.name, options)
        }
    }
    renamingField?.let { (layer, field) ->
        RenameFieldDialog(
            current = field.name,
            existing = layer.fields.map { it.name },
            onDismiss = { renamingField = null },
            onRename = { to ->
                renamingField = null
                changeField(FieldChange.Rename(layer.name, field.name, to))
            },
        )
    }
    deletingField?.let { (layer, field) ->
        AppDialog(
            onDismissRequest = { deletingField = null },
            icon = { Icon(Icons.Rounded.DeleteOutline, null) },
            title = { Text(stringResource(R.string.field_delete_title, field.name)) },
            text = {
                val filtered = layer.filter?.let { Filters.uses(it, field.name) } == true
                val rules = layer.style.rules.orEmpty().count { Filters.uses(it.where, field.name) }
                Text(
                    stringResource(R.string.field_delete_body) + (if (filtered) "\n\n" + stringResource(R.string.field_delete_filter) else "") +
                        if (rules > 0) "\n\n" + pluralStringResource(R.plurals.field_delete_rules, rules, rules) else "",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deletingField = null
                    changeField(FieldChange.Delete(layer.name, field.name))
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deletingField = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    saveFirst?.let { change ->
        AppDialog(
            onDismissRequest = { saveFirst = null },
            icon = { Icon(Icons.Rounded.Save, null) },
            title = { Text(stringResource(R.string.save_first_title)) },
            text = {
                Text(
                    stringResource(
                        when (change) {
                            is FieldChange.Add -> R.string.save_first_body
                            is FieldChange.Rename -> R.string.save_first_rename_body
                            is FieldChange.Delete -> R.string.save_first_delete_body
                        },
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    saveFirst = null
                    scope.launch {
                        when (val saved = graph.invoke(Editing.SAVE_ALL)) {
                            is Outcome.Done -> changeField(change)
                            else -> failure = texts.of(saved)
                        }
                    }
                }) {
                    Text(
                        stringResource(
                            when (change) {
                                is FieldChange.Add -> R.string.save_and_add
                                is FieldChange.Rename -> R.string.save_and_rename
                                is FieldChange.Delete -> R.string.save_and_delete
                            },
                        ),
                    )
                }
            },
            dismissButton = { TextButton(onClick = { saveFirst = null }) { Text(stringResource(R.string.cancel)) } },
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

/**
 * What can be done to a field from its row: rename it, set the numbers it takes
 * ([onRange], for number fields) or the texts to pick from ([onOptions], for
 * text fields), what the form fills in and asks for ([onRule]), delete it.
 */
@Composable
private fun FieldMenu(onRename: () -> Unit, onRange: (() -> Unit)?, onOptions: (() -> Unit)?, onRule: (() -> Unit)?, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, stringResource(R.string.files_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.layer_rename)) },
                leadingIcon = { Icon(Icons.Rounded.Edit, null) },
                onClick = {
                    open = false
                    onRename()
                },
            )
            if (onRange != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.field_range)) },
                    leadingIcon = { Icon(Icons.Rounded.LinearScale, null) },
                    onClick = {
                        open = false
                        onRange()
                    },
                )
            }
            if (onOptions != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.field_options)) },
                    leadingIcon = { Icon(Icons.Rounded.ArrowDropDownCircle, null) },
                    onClick = {
                        open = false
                        onOptions()
                    },
                )
            }
            if (onRule != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.rule_item)) },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Rule, null) },
                    onClick = {
                        open = false
                        onRule()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                leadingIcon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                onClick = {
                    open = false
                    onDelete()
                },
            )
        }
    }
}

/** A range in short, as a field's row shows it: "0–90", "≥ 0", "> 0, ≤ 360". */
@Composable
private fun rangeText(range: ValueRange): String {
    val min = range.min
    val max = range.max
    if (min != null && max != null && range.minIncluded && range.maxIncluded) {
        return stringResource(R.string.range_closed, plainNumber(min), plainNumber(max))
    }
    val low = min?.let { stringResource(if (range.minIncluded) R.string.range_from else R.string.range_above, plainNumber(it)) }
    val high = max?.let { stringResource(if (range.maxIncluded) R.string.range_to else R.string.range_below, plainNumber(it)) }
    return if (low != null && high != null) stringResource(R.string.range_both, low, high) else low ?: high.orEmpty()
}

/**
 * The numbers [field] takes: from a minimum, to a maximum, or both, each end in the range; with neither, any number.
 * [onlyHere] on a team's shared layer: the protocol has no range for a field, so it is not sent, and says so.
 */
@Composable
private fun RangeDialog(field: FormField, onlyHere: Boolean, onDismiss: () -> Unit, onSave: (min: Double?, max: Double?) -> Unit) {
    val start = field.range
    var min by remember { mutableStateOf(start?.min?.let(::plainNumber).orEmpty()) }
    var max by remember { mutableStateOf(start?.max?.let(::plainNumber).orEmpty()) }
    val low = Numbers.double(min)
    val high = Numbers.double(max)
    val minProblem = if (min.isNotBlank() && low == null) R.string.field_not_a_number else null
    val maxProblem = when {
        max.isNotBlank() && high == null -> R.string.field_not_a_number
        low != null && high != null && high < low -> R.string.range_max_below_min
        else -> null
    }
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.field_range_title, field.name)) },
        text = {
            Column {
                RangeEnd(min, { min = it }, stringResource(R.string.range_min), minProblem)
                RangeEnd(max, { max = it }, stringResource(R.string.range_max), maxProblem)
                if (onlyHere) {
                    Text(
                        stringResource(R.string.field_range_only_here),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(low, high) },
                enabled = (low != start?.min || high != start?.max) && minProblem == null && maxProblem == null,
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The texts [field] takes, one per line, in that order; with none, any text. */
@Composable
private fun OptionsDialog(field: FormField, onDismiss: () -> Unit, onSave: (List<String>) -> Unit) {
    val start = field.options.orEmpty()
    var text by remember { mutableStateOf(start.joinToString("\n")) }
    val options = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.field_options_title, field.name)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.field_options_lines)) },
                minLines = 4,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(options) }, enabled = options != start) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

// One end of a range, a number or nothing.
@Composable
internal fun RangeEnd(value: String, onChange: (String) -> Unit, label: String, problem: Int?) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        isError = problem != null,
        supportingText = problem?.let { { Text(stringResource(it)) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A field's new name, checked like a new field's: its own in the layer, in any case. */
@Composable
private fun RenameFieldDialog(current: String, existing: List<String>, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    val trimmed = name.trim()
    val taken = (existing - current + Workspace.RESERVED).any { it.equals(trimmed, ignoreCase = true) }
    val valid = trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME && trimmed != current && !taken
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(R.string.field_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.field_name)) },
                singleLine = true,
                isError = taken,
                supportingText = { if (taken) Text(stringResource(R.string.field_name_taken)) },
            )
        },
        confirmButton = { TextButton(onClick = { onRename(trimmed) }, enabled = valid) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A layer's new name, checked like a new layer's. */
@Composable
private fun RenameLayerDialog(
    current: String,
    existing: List<String>,
    onDismiss: () -> Unit,
    title: Int = R.string.layer_rename,
    confirm: Int = R.string.save,
    // false for a new layer's name (a copy's): [current] is only where it starts, and may be kept.
    renaming: Boolean = true,
    onRename: (String) -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    val trimmed = name.trim()
    val taken = existing.any { it.equals(trimmed, ignoreCase = true) && !(renaming && it.equals(current, ignoreCase = true)) }
    val reserved = listOf("gpkg_", "rtree_", "sqlite_", "geocrew_").any { trimmed.startsWith(it, ignoreCase = true) }
    val symbol = trimmed != current && ProjectFormat.startsWithSymbol(trimmed)
    val valid = !symbol && trimmed.isNotEmpty() && trimmed.length <= ProjectFormat.MAX_NAME && (!renaming || trimmed != current) && !taken && !reserved
    AppDialog(
        onDismissRequest = onDismiss,
        twoPane = true,
        title = { Text(stringResource(title)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.layer_name)) },
                singleLine = true,
                isError = taken || reserved || symbol,
                supportingText = {
                    when {
                        taken -> Text(stringResource(R.string.layer_name_taken))
                        reserved -> Text(stringResource(R.string.layer_name_reserved))
                        symbol -> Text(stringResource(R.string.layer_name_symbol))
                    }
                },
            )
        },
        confirmButton = { TextButton(onClick = { onRename(trimmed) }, enabled = valid) { Text(stringResource(confirm)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** [wanted], or else it with the first free number after it ("野外点 副本 2"), as a layer copy's name: none of [taken], in any case. */
internal fun freeCopyName(wanted: String, taken: List<String>): String {
    fun free(name: String) = taken.none { it.equals(name, ignoreCase = true) }
    if (free(wanted)) return wanted
    var n = 2
    while (!free("$wanted $n")) n++
    return "$wanted $n"
}

/** How opaque a layer is, set when the finger lifts: each change is written to the project. */
// How far a group's layers are set in under it.
private val GROUP_INDENT = 24.dp

// A layer's colours for its swatch: its own, or the first of a style by values, ranges or rules.
private fun legendColors(layer: LayerInfo): List<Color> =
    if (layer.style.mode == StyleMode.SINGLE) {
        listOf(layer.color)
    } else {
        (layer.style.rules?.map { it.color.ui } ?: layer.style.ranges?.map { it.color.ui } ?: layer.style.classes.map { it.color.ui }).take(3).ifEmpty { listOf(layer.color) }
    }

@Composable
private fun OpacitySlider(opacity: Float, onSet: (Float) -> Unit) {
    var value by remember(opacity) { mutableFloatStateOf(opacity) }
    Text(stringResource(R.string.layer_opacity, Math.round(value * 100)), style = MaterialTheme.typography.bodyMedium)
    Slider(value = value, onValueChange = { value = it }, onValueChangeFinished = { onSet(value) }, valueRange = 0f..1f)
}

// A field's type at a glance.
private fun fieldIcon(type: String): ImageVector = when (type) {
    "real", "integer", "integer64" -> Icons.Rounded.Numbers
    "date", "datetime" -> Icons.Rounded.Event
    "boolean" -> Icons.Rounded.ToggleOn
    else -> Icons.Rounded.TextFields
}

// The sync action that does with the team what each action here refuses, as online_only, for what the team has.
private val TEAM_ACTIONS = mapOf(
    Workspace.FIELD_RENAME to SyncActions.FIELD_RENAME,
    Workspace.FIELD_DELETE to SyncActions.FIELD_DELETE,
    Workspace.FIELD_OPTIONS to SyncActions.FIELD_OPTIONS,
    Workspace.LAYER_DELETE to SyncActions.LAYER_DELETE,
)
