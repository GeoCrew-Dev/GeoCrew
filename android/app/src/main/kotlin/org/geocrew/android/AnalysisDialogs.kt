package org.geocrew.android

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.RectF
import android.hardware.GeomagneticField
import android.location.LocationManager
import android.os.Build
import android.os.SystemClock
import android.view.Gravity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddLocationAlt
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DashboardCustomize
import androidx.compose.material.icons.rounded.EditLocationAlt
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material.icons.rounded.ShareLocation
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.math.hypot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.FieldType
import org.geocrew.core.project.PointNumbers
import org.geocrew.core.project.Templates
import org.geocrew.storage.AttachmentActions
import org.geocrew.storage.Crs
import org.geocrew.storage.Projects
import org.geocrew.storage.RasterActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace
import org.geocrew.storage.fileVersion
import org.geocrew.storage.holdsParts
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Which of the tools under 分析 that make a new layer has its dialog open.
 * Kept apart from MapScreen, whose one method grew past what the JVM allows.
 */
class AnalysisDialogs {
    var splitting by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var simplifying by mutableStateOf(false)
    var densifying by mutableStateOf(false)
    var clipping by mutableStateOf(false)
    var erasing by mutableStateOf(false)
    var intersecting by mutableStateOf(false)
    var identifying by mutableStateOf(false)
    var uniting by mutableStateOf(false)
    var differing by mutableStateOf(false)
    var merging by mutableStateOf(false)
    var covering by mutableStateOf(false)
    var cleaning by mutableStateOf(false)
    var checking by mutableStateOf(false)
    var validating by mutableStateOf(false)
    var exploding by mutableStateOf(false)
    var swapping by mutableStateOf(false)
    var measuringFields by mutableStateOf(false)
    var centring by mutableStateOf(false)
    var outlining by mutableStateOf(false)
    var joining by mutableStateOf(false)
    var alonging by mutableStateOf(false)
    var nearing by mutableStateOf(false)
    var gridding by mutableStateOf(false)
    var hulling by mutableStateOf(false)
    var crossing by mutableStateOf(false)
    var segmenting by mutableStateOf(false)
    var projecting by mutableStateOf(false)
    var cutting by mutableStateOf(false)
    var scattering by mutableStateOf(false)
    var smoothing by mutableStateOf(false)
    var tiling by mutableStateOf(false)
    var boxing by mutableStateOf(false)
    var reversing by mutableStateOf(false)
    var filling by mutableStateOf(false)
    var vertexing by mutableStateOf(false)
    var measuringLines by mutableStateOf(false)
    var clustering by mutableStateOf(false)
    var deduping by mutableStateOf(false)
    var reprojecting by mutableStateOf(false)
    var fillingHoles by mutableStateOf(false)
    var collecting by mutableStateOf(false)
    var droppingSmall by mutableStateOf(false)

    /** Whether the Delaunay triangles dialog (the tool Delaunay 三角网) is open. */
    var triangulating by mutableStateOf(false)

    /** Whether the smallest circles dialog (the tool 最小外接圆) is open. */
    var circling by mutableStateOf(false)

    /** Whether the mean centre dialog (the tool 平均中心) is open. */
    var averaging by mutableStateOf(false)

    /** Whether the smallest turned rectangles dialog (the tool 最小外接矩形) is open. */
    var turningBoxes by mutableStateOf(false)

    /** Whether the standard deviational ellipse dialog (the tool 标准差椭圆) is open. */
    var ellipsing by mutableStateOf(false)

    /** Whether the line ends to points dialog (the tool 线端点转点) is open. */
    var ending by mutableStateOf(false)

    /** Whether the largest circles inside dialog (the tool 最大内切圆) is open. */
    var inscribing by mutableStateOf(false)

    /** Whether the join lines dialog (the tool 合并相连的线) is open. */
    var joiningLines by mutableStateOf(false)

    /** Whether the start to end lines dialog (the tool 首尾连线) is open. */
    var chording by mutableStateOf(false)

    /** Whether the shape of areas dialog (the tool 形状指标) is open. */
    var shaping by mutableStateOf(false)

    /** Whether the shift dialog (the tool 平移) is open. */
    var shifting by mutableStateOf(false)

    /** Whether the cut lines into lengths dialog (the tool 按长度切分线) is open. */
    var cuttingLengths by mutableStateOf(false)

    /** Whether the rotate dialog (the tool 旋转) is open. */
    var rotating by mutableStateOf(false)

    /** Whether the parallel lines dialog (the tool 平行线) is open. */
    var offsetting by mutableStateOf(false)

    /** Whether the scale dialog (the tool 缩放) is open. */
    var scaling by mutableStateOf(false)
    var bearingLines by mutableStateOf(false)
    var joiningFields by mutableStateOf(false)
    var numbering by mutableStateOf(false)
    var joiningLocation by mutableStateOf(false)
    var apparentDip by mutableStateOf(false)
    var attitudeMean by mutableStateOf(false)
    var foldAxis by mutableStateOf(false)
    var countingBy by mutableStateOf(false)
    var density by mutableStateOf(false)
    var interpolating by mutableStateOf(false)
    var kernel by mutableStateOf(false)
    var thiessenMean by mutableStateOf(false)
    var neighbours by mutableStateOf(false)
    var lineDensity by mutableStateOf(false)
    var stepping by mutableStateOf(false)
    var hubLines by mutableStateOf(false)
    var subsetting by mutableStateOf(false)
    var bearingPoints by mutableStateOf(false)
    var locating by mutableStateOf(false)
    var coordinateFields by mutableStateOf(false)
    var thinning by mutableStateOf(false)
    var summarizing by mutableStateOf(false)
    var counting by mutableStateOf(false)
}

/**
 * The dialog of the tool under 分析 that [state] says is open, if any: each
 * makes a new layer of the project's [layers] ([collections] holds each
 * layer's fields), then [show]s the project as it is then and says so in
 * [snackbar], launched in [scope].
 */
@Composable
fun ShowAnalysisDialogs(
    state: AnalysisDialogs,
    graph: AppGraph,
    layers: List<JsonObject>,
    collections: Map<String, JsonObject>,
    scope: CoroutineScope,
    snackbar: SnackbarHostState,
    show: suspend (JsonObject) -> Unit,
) {
    val context = LocalContext.current
    val bufferedText = stringResource(R.string.buffer_done)
    val checkedText = stringResource(R.string.check_done)
    val coveredText = stringResource(R.string.coverage_done)
    with(state) {
        if (splitting) {
            // As for the statistics: the layers on the map that have fields.
            val splittable = layers.mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.name() }
                StatLayer(name, fields).takeIf { fields.isNotEmpty() }
            }
            SplitDialog(
                graph = graph,
                layers = splittable,
                onDismiss = { splitting = false },
                onDone = { about, made ->
                    splitting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.split_done, made, made))
                    }
                },
            )
        }
        if (buffering) {
            BufferDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                onDismiss = { buffering = false },
                onDone = { about, name ->
                    buffering = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (simplifying) {
            SimplifyDialog(
                graph = graph,
                // Only lines and areas have vertices to drop.
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true }.mapNotNull { it.name() },
                areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() }.toSet(),
                onDismiss = { simplifying = false },
                onDone = { about, name ->
                    simplifying = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (densifying) {
            SimplifyDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true }.mapNotNull { it.name() },
                onDismiss = { densifying = false },
                densify = true,
                onDone = { about, name ->
                    densifying = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (clipping) {
            ClipDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { clipping = false },
                onDone = { about, name ->
                    clipping = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (erasing) {
            ClipDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { erasing = false },
                tool = AreaTool.ERASE,
                onDone = { about, name ->
                    erasing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (intersecting) {
            ClipDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { intersecting = false },
                tool = AreaTool.INTERSECT,
                onDone = { about, name ->
                    intersecting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (identifying) {
            ClipDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { identifying = false },
                tool = AreaTool.IDENTITY,
                onDone = { about, name ->
                    identifying = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (uniting) {
            val areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() }
            ClipDialog(
                graph = graph,
                layers = areas,
                areas = areas,
                onDismiss = { uniting = false },
                tool = AreaTool.UNION,
                onDone = { about, name ->
                    uniting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (differing) {
            val areas = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() }
            ClipDialog(
                graph = graph,
                layers = areas,
                areas = areas,
                onDismiss = { differing = false },
                tool = AreaTool.SYM_DIFFERENCE,
                onDone = { about, name ->
                    differing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (merging) {
            MergeDialog(
                graph = graph,
                kinds = layers.mapNotNull { l -> l.name()?.let { it to (l["geometry"] as? JsonPrimitive)?.contentOrNull } }.toMap(),
                onDismiss = { merging = false },
                onDone = { about, name ->
                    merging = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (covering) {
            CoverageDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { covering = false },
                onDone = { about, name ->
                    covering = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(coveredText.format(name))
                    }
                },
            )
        }
        if (cleaning) {
            CleanCoverageDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { cleaning = false },
                onDone = { about, name ->
                    cleaning = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (checking) {
            CheckDialog(
                graph = graph,
                // Points are always valid.
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true }.mapNotNull { it.name() },
                onDismiss = { checking = false },
                onDone = { about, name ->
                    checking = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(checkedText.format(name))
                    }
                },
            )
        }
        if (validating) {
            MakeValidDialog(
                graph = graph,
                // Points are always valid.
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true }.mapNotNull { it.name() },
                onDismiss = { validating = false },
                onDone = { about, name ->
                    validating = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (exploding) {
            ExplodeDialog(
                graph = graph,
                // Only layers that can hold features of more than one part.
                layers = layers.filter { holdsParts((it["geometry"] as? JsonPrimitive)?.contentOrNull) }.mapNotNull { it.name() },
                onDismiss = { exploding = false },
                onDone = { about, name ->
                    exploding = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (swapping) {
            SwapDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                onDismiss = { swapping = false },
                onDone = { about, name ->
                    swapping = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (measuringFields) {
            MeasureFieldsDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                onDismiss = { measuringFields = false },
                onDone = { about, name ->
                    measuringFields = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (centring) {
            CentroidsDialog(
                graph = graph,
                // A point's centre is itself.
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true }.mapNotNull { it.name() },
                onDismiss = { centring = false },
                onDone = { about, name ->
                    centring = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (outlining) {
            BoundariesDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { outlining = false },
                onDone = { about, name ->
                    outlining = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (joining) {
            // The layers of points on the map, with their fields as they read now (none is fine: the points go in the order added).
            val joinable = layers.mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                if ((l["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true) return@mapNotNull null
                val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                StatLayer(name, fields)
            }
            PointLinesDialog(
                graph = graph,
                layers = joinable,
                onDismiss = { joining = false },
                onDone = { about, name ->
                    joining = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (alonging) {
            AlongDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { alonging = false },
                onDone = { about, name ->
                    alonging = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (nearing) {
            fun geometryOf(l: JsonObject) = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            NearestDialog(
                graph = graph,
                points = layers.filter { "POINT" in geometryOf(it) }.mapNotNull { it.name() },
                targets = layers.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    if (geometryOf(l).isEmpty()) return@mapNotNull null
                    StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
                },
                onDismiss = { nearing = false },
                onDone = { about, name ->
                    nearing = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.nearest_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (gridding) {
            GridDialog(
                graph = graph,
                layers = layers.filter { !(it["geometry"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty() }.mapNotNull { it.name() },
                onDismiss = { gridding = false },
                onDone = { about, name ->
                    gridding = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (hulling || collecting || averaging || ellipsing || joiningLines) {
            // Every layer with a geometry on the map (of lines, to join them), with its fields as they read now (none is fine: one hull for all).
            val hullable = layers.mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull
                if (geometry.isNullOrEmpty() || joiningLines && "LINE" !in geometry) return@mapNotNull null
                val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                StatLayer(name, fields)
            }
            val tool = when {
                hulling -> GroupTool.HULL
                collecting -> GroupTool.COLLECT
                averaging -> GroupTool.MEAN_CENTRE
                joiningLines -> GroupTool.JOIN_LINES
                else -> GroupTool.ELLIPSE
            }
            PointLinesDialog(
                graph = graph,
                layers = hullable,
                tool = tool,
                onDismiss = { hulling = false; collecting = false; averaging = false; ellipsing = false; joiningLines = false },
                onDone = { about, name ->
                    hulling = false
                    collecting = false
                    averaging = false
                    ellipsing = false
                    joiningLines = false
                    // layer.ellipse leaves groups out; layer.mean_centre, features with no weight.
                    val left = leftOut(about)
                    val leftText = if (tool == GroupTool.MEAN_CENTRE) R.plurals.mean_centre_left_out else R.plurals.ellipse_left_out
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(leftText, left, name, left),
                        )
                    }
                },
            )
        }
        if (crossing) {
            CrossingsDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { crossing = false },
                onDone = { about, name ->
                    crossing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (segmenting) {
            SegmentsDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { segmenting = false },
                onDone = { about, name ->
                    segmenting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (projecting) {
            fun kind(point: Boolean) = layers.filter { l ->
                val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                geometry.isNotEmpty() && ("POINT" in geometry) == point
            }.mapNotNull { it.name() }
            OntoLineDialog(
                graph = graph,
                points = kind(true),
                lines = kind(false),
                onDismiss = { projecting = false },
                onDone = { about, name ->
                    projecting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (cutting) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            CutDialog(
                graph = graph,
                lines = kind("LINE"),
                points = kind("POINT"),
                onDismiss = { cutting = false },
                onDone = { about, name ->
                    cutting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (scattering) {
            RandomPointsDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { scattering = false },
                onDone = { about, name ->
                    scattering = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.random_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (smoothing) {
            SmoothDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { smoothing = false },
                onDone = { about, name ->
                    smoothing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (tiling) {
            VoronoiDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() },
                onDismiss = { tiling = false },
                onDone = { about, name ->
                    tiling = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.voronoi_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (boxing) {
            EnvelopeDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { boxing = false },
                onDone = { about, name ->
                    boxing = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.envelope_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (ending) {
            EndpointsDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() },
                onDismiss = { ending = false },
                onDone = { about, name ->
                    ending = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (reversing) {
            ReverseDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() },
                onDismiss = { reversing = false },
                onDone = { about, name ->
                    reversing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (filling) {
            LinesToAreasDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() },
                onDismiss = { filling = false },
                onDone = { about, name ->
                    filling = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.lines_to_areas_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (vertexing) {
            VerticesDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true }.mapNotNull { it.name() },
                onDismiss = { vertexing = false },
                onDone = { about, name ->
                    vertexing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (measuringLines) {
            fun geometry(l: JsonObject) = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            LineLengthDialog(
                graph = graph,
                areas = layers.filter { "POLYGON" in geometry(it) }.mapNotNull { it.name() },
                lines = layers.filter { geometry(it).isNotEmpty() && "POINT" !in geometry(it) }.mapNotNull { it.name() },
                onDismiss = { measuringLines = false },
                onDone = { about, name ->
                    measuringLines = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (clustering) {
            ClusterDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() },
                onDismiss = { clustering = false },
                onDone = { about, name, clusters ->
                    clustering = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.cluster_done, clusters, name, clusters))
                    }
                },
            )
        }
        if (turningBoxes) {
            OrientedBoxDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { turningBoxes = false },
                onDone = { about, name ->
                    turningBoxes = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.oriented_box_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (shaping) {
            ShapeDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { shaping = false },
                onDone = { about, name ->
                    shaping = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (chording) {
            ChordsDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() },
                onDismiss = { chording = false },
                onDone = { about, name ->
                    chording = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.chords_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (inscribing) {
            InscribedDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { inscribing = false },
                onDone = { about, name ->
                    inscribing = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.inscribed_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (circling) {
            MinCircleDialog(
                graph = graph,
                layers = layers.filter { l ->
                    val geometry = (l["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    geometry.isNotEmpty() && "POINT" !in geometry
                }.mapNotNull { it.name() },
                onDismiss = { circling = false },
                onDone = { about, name ->
                    circling = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.min_circle_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (triangulating) {
            DelaunayDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() },
                onDismiss = { triangulating = false },
                onDone = { about, name ->
                    triangulating = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.delaunay_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (droppingSmall) {
            DropSmallDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { droppingSmall = false },
                onDone = { about, name ->
                    droppingSmall = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.drop_small_left_out, left, name, left))
                    }
                },
            )
        }
        if (fillingHoles) {
            FillHolesDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POLYGON") == true }.mapNotNull { it.name() },
                onDismiss = { fillingHoles = false },
                onDone = { about, name ->
                    fillingHoles = false
                    val filled = (about["filled"] as? JsonPrimitive)?.intOrNull ?: 0
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.fill_holes_done, filled, name, filled))
                    }
                },
            )
        }
        if (reprojecting) {
            ReprojectDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                onDismiss = { reprojecting = false },
                onDone = { about, name ->
                    reprojecting = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name)
                            else context.resources.getQuantityString(R.plurals.reproject_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (deduping) {
            DedupeDialog(
                graph = graph,
                layers = layers.mapNotNull { it.name() },
                onDismiss = { deduping = false },
                onDone = { about, name ->
                    deduping = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.dedupe_left_out, left, name, left))
                    }
                },
            )
        }
        if (shifting) {
            ShiftDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty().isNotEmpty() }.mapNotNull { it.name() },
                onDismiss = { shifting = false },
                onDone = { about, name ->
                    shifting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (cuttingLengths) {
            CutLengthsDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() },
                onDismiss = { cuttingLengths = false },
                onDone = { about, name ->
                    cuttingLengths = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (rotating) {
            RotateDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty().isNotEmpty() }.mapNotNull { it.name() },
                onDismiss = { rotating = false },
                onDone = { about, name ->
                    rotating = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (offsetting) {
            OffsetDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() },
                onDismiss = { offsetting = false },
                onDone = { about, name ->
                    offsetting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (scaling) {
            ScaleDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull.orEmpty().isNotEmpty() }.mapNotNull { it.name() },
                onDismiss = { scaling = false },
                onDone = { about, name ->
                    scaling = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (bearingLines) {
            BearingDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
                },
                onDismiss = { bearingLines = false },
                onDone = { about, name ->
                    bearingLines = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.bearing_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (joiningFields) {
            FieldJoinDialog(
                graph = graph,
                layers = layers.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { joiningFields = false },
                onDone = { about, name ->
                    joiningFields = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.join_fields_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (density) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            CountPointsDialog(
                graph = graph,
                areas = kind("POLYGON"),
                points = kind("POINT"),
                onDismiss = { density = false },
                onDone = { about, name ->
                    density = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
                action = Workspace.DENSITY,
                icon = Icons.Rounded.BlurOn,
                title = R.string.tool_density,
                defaultName = R.string.density_name,
                body = R.string.density_body,
                failed = R.string.density_failed,
            )
        }
        if (thiessenMean) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            ThiessenMeanDialog(
                graph = graph,
                areas = kind("POLYGON"),
                samples = kind("POINT").mapNotNull { name ->
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { thiessenMean = false },
                onDone = { about, name ->
                    thiessenMean = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (coordinateFields) {
            CoordinateFieldsDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() },
                onDismiss = { coordinateFields = false },
                onDone = { about, name ->
                    coordinateFields = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.coordinate_fields_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (locating) {
            val withFields = layers.mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                StatLayer(name, fields).takeIf { fields.isNotEmpty() }
            }
            val lineNames = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("LINE") == true }.mapNotNull { it.name() }.toSet()
            LocateAlongDialog(
                graph = graph,
                layers = withFields,
                lines = withFields.filter { it.name in lineNames },
                onDismiss = { locating = false },
                onDone = { about, name ->
                    locating = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.locate_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (bearingPoints) {
            BearingPointsDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
                },
                onDismiss = { bearingPoints = false },
                onDone = { about, name ->
                    bearingPoints = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.moved_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (subsetting) {
            RandomSubsetDialog(
                graph = graph,
                layers = layers.filter { !(it["geometry"] as? JsonPrimitive)?.contentOrNull.isNullOrEmpty() }.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
                },
                onDismiss = { subsetting = false },
                onDone = { about, name ->
                    subsetting = false
                    val taken = (about["taken"] as? JsonPrimitive)?.intOrNull ?: 0
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(context.resources.getQuantityString(R.plurals.subset_taken, taken, name, taken))
                    }
                },
            )
        }
        if (hubLines) {
            val points = layers.mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                if ((l["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true) return@mapNotNull null
                val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                StatLayer(name, fields).takeIf { fields.isNotEmpty() }
            }
            FieldJoinDialog(
                graph = graph,
                layers = points,
                hub = true,
                onDismiss = { hubLines = false },
                onDone = { about, name ->
                    hubLines = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.hub_lines_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (stepping) {
            val steppable = layers.mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                if ((l["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") != true) return@mapNotNull null
                StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
            }
            PointLinesDialog(
                graph = graph,
                layers = steppable,
                tool = GroupTool.POINT_STEPS,
                onDismiss = { stepping = false },
                onDone = { about, name ->
                    stepping = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (lineDensity) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            LineDensityDialog(
                graph = graph,
                points = kind("POINT"),
                lines = kind("LINE"),
                onDismiss = { lineDensity = false },
                onDone = { about, name ->
                    lineDensity = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (neighbours) {
            NearestNeighbourDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() },
                onDismiss = { neighbours = false },
            )
        }
        if (kernel) {
            KernelDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() },
                onDismiss = { kernel = false },
                onDone = { about, name ->
                    kernel = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (interpolating) {
            val points = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { it.name() }
            IdwDialog(
                graph = graph,
                layers = points,
                samples = points.mapNotNull { name ->
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { interpolating = false },
                onDone = { about, name ->
                    interpolating = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (countingBy) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            CountByDialog(
                graph = graph,
                areas = kind("POLYGON"),
                points = kind("POINT").mapNotNull { name ->
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { countingBy = false },
                onDone = { about, name ->
                    countingBy = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (foldAxis) {
            FoldAxisDialog(
                graph = graph,
                layers = layers.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { foldAxis = false },
                onDone = { about, name ->
                    foldAxis = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.attitude_mean_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (attitudeMean) {
            AttitudeMeanDialog(
                graph = graph,
                layers = layers.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { attitudeMean = false },
                onDone = { about, name ->
                    attitudeMean = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.attitude_mean_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (apparentDip) {
            ApparentDipDialog(
                graph = graph,
                layers = layers.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() }
                    StatLayer(name, fields).takeIf { fields.isNotEmpty() }
                },
                onDismiss = { apparentDip = false },
                onDone = { about, name ->
                    apparentDip = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.apparent_dip_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (joiningLocation) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            LocationJoinDialog(
                graph = graph,
                points = kind("POINT"),
                areas = kind("POLYGON"),
                onDismiss = { joiningLocation = false },
                onDone = { about, name ->
                    joiningLocation = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.join_location_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (numbering) {
            NumberDialog(
                graph = graph,
                layers = layers.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
                },
                onDismiss = { numbering = false },
                onDone = { about, name ->
                    numbering = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (thinning) {
            ThinDialog(
                graph = graph,
                layers = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains("POINT") == true }.mapNotNull { l ->
                    val name = l.name() ?: return@mapNotNull null
                    StatLayer(name, (collections[name]?.get("fields") as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.name() })
                },
                onDismiss = { thinning = false },
                onDone = { about, name ->
                    thinning = false
                    val left = leftOut(about)
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(
                            if (left == 0) bufferedText.format(name) else context.resources.getQuantityString(R.plurals.thin_left_out, left, name, left),
                        )
                    }
                },
            )
        }
        if (summarizing) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }
            // As for the statistics: the point layers on the map that have fields.
            val summable = kind("POINT").mapNotNull { l ->
                val name = l.name() ?: return@mapNotNull null
                val fields = (collections[name]?.get("fields") as? JsonArray).orEmpty()
                    .mapNotNull { (it as? JsonObject)?.name() }
                StatLayer(name, fields).takeIf { fields.isNotEmpty() }
            }
            SummaryDialog(
                graph = graph,
                areas = kind("POLYGON").mapNotNull { it.name() },
                points = summable,
                onDismiss = { summarizing = false },
                onDone = { about, name ->
                    summarizing = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
        if (counting) {
            fun kind(k: String) = layers.filter { (it["geometry"] as? JsonPrimitive)?.contentOrNull?.contains(k) == true }.mapNotNull { it.name() }
            CountPointsDialog(
                graph = graph,
                areas = kind("POLYGON"),
                points = kind("POINT"),
                onDismiss = { counting = false },
                onDone = { about, name ->
                    counting = false
                    scope.launch {
                        show(about)
                        snackbar.currentSnackbarData?.dismiss()
                        snackbar.showSnackbar(bufferedText.format(name))
                    }
                },
            )
        }
    }
}

private fun JsonObject.name(): String? = (this["name"] as? JsonPrimitive)?.contentOrNull
