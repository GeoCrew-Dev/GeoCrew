package org.geocrew.android

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.scale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlin.coroutines.resume
import kotlin.math.roundToLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.storage.Workspace
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.project.FieldRule
import org.geocrew.core.project.Templates
import org.geocrew.storage.SyncActions
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.module.http.HttpRequestUtil
import org.maplibre.android.offline.OfflineManager
import org.maplibre.android.storage.FileSource
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory

// Names of our own: the basemap's style has layers of its own (Tianditu's "labels", say).
internal const val POINT_SOURCE = "geocrew-points"
internal const val POINT_LABELS = "geocrew-point-labels"

/**
 * Failures in the user's own words (the owner, 2026-11-29: no English reasons
 * on screen): what the codes any action may give mean, and a plain "that did
 * not work" for the rest. The reason itself goes to the log, for whoever
 * looks into it.
 */
internal class Failures(private val words: Map<String, String>, private val plain: String) {
    fun of(outcome: Outcome): String {
        Log.w("GeoCrew", "action failed: $outcome")
        return (outcome as? Outcome.Failed)?.code?.let(words::get) ?: plain
    }
}

@Composable
internal fun failures() = Failures(
    mapOf(
        "no_project" to stringResource(R.string.failure_no_project),
        "unsaved" to stringResource(R.string.failure_unsaved),
        "empty" to stringResource(R.string.failure_empty),
        "crs" to stringResource(R.string.failure_crs),
        "editing" to stringResource(R.string.failure_editing),
        "bad_name" to stringResource(R.string.failure_bad_name),
        "invalid" to stringResource(R.string.failure_invalid),
        "not_found" to stringResource(R.string.failure_not_found),
        "outside" to stringResource(R.string.failure_outside),
        Workspace.GPX_SHAPES to stringResource(R.string.failure_gpx),
        Workspace.NOTHING_TO_EXPORT to stringResource(R.string.failure_nothing_to_export),
        ActionRegistry.OUT_OF_MEMORY to stringResource(R.string.failure_out_of_memory),
        Workspace.BAD_FILTER to stringResource(R.string.failure_bad_filter),
        Workspace.TOO_BIG to stringResource(R.string.failure_too_big),
        Workspace.SEVERAL_CRS to stringResource(R.string.failure_several_crs),
        Workspace.NO_POSITION to stringResource(R.string.failure_no_position),
        Workspace.NONE_IN_CRS to stringResource(R.string.failure_none_in_crs),
        Editing.MOVE_APART to stringResource(R.string.failure_move_apart),
        Editing.NOT_COPIED to stringResource(R.string.failure_not_copied),
        Workspace.ONLINE_PROJECT to stringResource(R.string.failure_online_project),
        Workspace.ONLINE_ONLY to stringResource(R.string.failure_online_only),
        Workspace.DAMAGED to stringResource(R.string.failure_damaged),
        SyncActions.LINKED to stringResource(R.string.failure_linked),
        SyncActions.BROKEN to stringResource(R.string.failure_broken),
        "rate_limited" to stringResource(R.string.failure_rate_limited),
        "too_large" to stringResource(R.string.failure_too_large),
        "batch_too_large" to stringResource(R.string.failure_too_large),
        "read-only" to stringResource(R.string.failure_read_only),
        "same-layer" to stringResource(R.string.failure_same_layer),
        "not-editing" to stringResource(R.string.failure_not_editing),
        "nothing" to stringResource(R.string.failure_nothing),
        NO_ROOM to stringResource(R.string.first_no_space),
    ),
    stringResource(R.string.action_failed),
)

/** Failures said in the user's language: those of sync actions too with [sync], the shared [failed] words for the rest. */
internal class FailureTexts(
    val unsaved: String,
    val failed: Failures,
    val start: String,
    val empty: String? = null,
    val crs: String? = null,
    val sync: SyncTexts? = null,
) {
    fun of(outcome: Outcome): String = when (outcome) {
        is Outcome.Failed -> when (outcome.code) {
            "unsaved" -> unsaved
            "crs" -> crs ?: failed.of(outcome)
            "empty" -> empty ?: failed.of(outcome)
            AppGraph.START_FAILED -> start.also { Log.w("GeoCrew", "start failed: ${outcome.message}") }
            else -> sync?.of(outcome) ?: failed.of(outcome)
        }
        else -> failed.of(outcome)
    }
}

/**
 * Whether a sync gave way: the project was closed or left its team while it
 * waited on the server. Nothing to tell the user.
 */
internal fun overtaken(sync: Outcome): Boolean = sync is Outcome.Failed && sync.code == SyncActions.CLOSED

@Composable
internal fun SheetItem(icon: ImageVector, label: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        leadingContent = { Icon(icon, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    )
}

internal fun fieldNames(collection: JsonObject?): List<String> =
    collection?.get("fields")?.jsonArray.orEmpty().mapNotNull { (it.jsonObject["name"] as? JsonPrimitive)?.contentOrNull }

/**
 * The field that names a layer's features (points D001 and on), under the name
 * a template gave it in the project's language: 点名 for points, 名称 for lines,
 * areas and tracks, Name in English.
 */
internal fun nameField(collection: JsonObject?): String? = nameField(fieldNames(collection))

/** The field of [names] that names a layer's features. */
internal fun nameField(names: List<String>): String? {
    return Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, names) } ?: names.firstOrNull { it in EARLIER_NAME_FIELDS }
}

/**
 * What a feature with [properties] is called: by its layer's name field, else
 * by the field that labels it on the map ([label]); null when neither says.
 */
internal fun featureName(properties: JsonObject?, collection: JsonObject?, label: String?): String? =
    listOfNotNull(nameField(collection), label).firstNotNullOfOrNull { f -> (properties?.get(f) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }

// The number field of the first point template, in projects made before it became the name field.
private val EARLIER_NAME_FIELDS = setOf("点号", "Number")

internal fun formFields(collection: JsonObject?): List<FormField> = collection?.get("fields")?.jsonArray.orEmpty().map {
    val f = it.jsonObject
    FormField(
        (f["name"] as JsonPrimitive).content,
        (f["type"] as JsonPrimitive).content,
        ValueRange.of(f["range"]),
        f["unsent"] == JsonPrimitive(true),
        (f["options"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        FieldRule.of(f["rule"]),
        f["rule_broken"] == JsonPrimitive(true),
        f["number_of"] != null,
    )
}

/** [formFields] without the record numbers, which nobody types. */
internal fun shownFields(collection: JsonObject?): List<FormField> = formFields(collection).filterNot { it.number }

/** A point feature's longitude and latitude, or null when it is not a point (a line, an area, no geometry). */
internal fun coordinatesOf(feature: JsonObject): Pair<Double, Double>? {
    val geometry = feature["geometry"] as? JsonObject ?: return null
    if ((geometry["type"] as? JsonPrimitive)?.contentOrNull != "Point") return null
    val xy = geometry["coordinates"] as? JsonArray ?: return null
    val x = (xy.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return null
    val y = (xy.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
    return x to y
}

/** Every position of a feature's geometry (a point's one, a line's vertices, an area's rings), as longitude and latitude; not one past a pole, which MapLibre takes for a fault. */
internal fun positionsOf(feature: JsonObject): List<LatLng> = buildList {
    fun walk(e: JsonElement?) {
        val array = e as? JsonArray ?: return
        val x = (array.getOrNull(0) as? JsonPrimitive)?.doubleOrNull
        val y = (array.getOrNull(1) as? JsonPrimitive)?.doubleOrNull
        if (x != null && y != null) { if (y in -90.0..90.0 && x.isFinite()) add(LatLng(y, x)) } else array.forEach(::walk)
    }
    walk((feature["geometry"] as? JsonObject)?.get("coordinates"))
}

/** Moves the camera to show [box] (west, south, east, north), as a raster's extent. */
internal fun showBox(map: MapLibreMap, box: List<Double>, density: Float) {
    val (west, south, east, north) = box
    if (north - south + east - west < 1e-6) map.cameraPosition = CameraPosition.Builder().target(LatLng(south, west)).zoom(15.0).build()
    else map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), (48 * density).toInt()))
}

/** Moves the camera to show the features: one point close up, several (or a line, an area) all at once. */
internal fun fit(map: MapLibreMap, features: List<JsonElement>, density: Float) {
    // A feature at a time: a layer of contours has hundreds of thousands of positions, too many to list.
    var first: LatLng? = null
    var north = Double.NEGATIVE_INFINITY
    var south = Double.POSITIVE_INFINITY
    var east = Double.NEGATIVE_INFINITY
    var west = Double.POSITIVE_INFINITY
    for (feature in features) for (p in (feature as? JsonObject)?.let(::positionsOf).orEmpty()) {
        if (first == null) first = p
        north = maxOf(north, p.latitude)
        south = minOf(south, p.latitude)
        east = maxOf(east, p.longitude)
        west = minOf(west, p.longitude)
    }
    if (first == null) return
    // Points that span no distance (all in one place) are shown like a single one:
    // a box of no size would zoom in past the basemap's last level.
    if (north - south + east - west < 1e-6) {
        map.cameraPosition = CameraPosition.Builder().target(first).zoom(15.0).build()
    } else {
        map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.from(north, east, south, west), (64 * density).toInt()))
    }
}

/** Hands a file to another app through the system's share sheet. */
internal fun share(context: Context, file: File, title: String) = shareAll(context, listOf(file), title)

/**
 * The map as it is now, at full size, as a PNG in [dir] named after [project]
 * and the time, like the exports, with [attribution] (the basemap's credit) in
 * its corner; null when MapLibre gives no picture or it cannot be written.
 * Without the user's maps [without] (their ids), of which no picture is to be kept.
 */
internal suspend fun saveScreenshot(map: MapLibreMap, dir: File, project: String, attribution: String?, density: Float, without: List<String> = emptyList()): File? {
    val shot = pictureOf(map, without) ?: return null
    return withContext(Dispatchers.IO) { runCatching { writeScreenshot(shot, dir, project, attribution, density) }.getOrNull() }
}

/** The map as it is now, without the user's maps [without]: their providers let no picture of them be kept. */
private suspend fun pictureOf(map: MapLibreMap, without: List<String>): Bitmap? {
    val hidden = map.style?.layers.orEmpty().filter { l -> without.any { l.id.startsWith("$OWN_MAP-$it-") } && l.visibility.value == Property.VISIBLE }
    try {
        for (layer in hidden) layer.setProperties(PropertyFactory.visibility(Property.NONE))
        if (hidden.isNotEmpty()) delay(HIDE_MS)
        return suspendCancellableCoroutine { continuation -> map.snapshot { if (continuation.isActive) continuation.resume(it) } }
    } finally {
        for (layer in hidden) layer.setProperties(PropertyFactory.visibility(Property.VISIBLE))
    }
}

// How long a hidden basemap takes to be off the picture: a few frames.
private const val HIDE_MS = 200L

private fun writeScreenshot(snapshot: Bitmap, dir: File, project: String, attribution: String?, density: Float): File? {
    val shot = if (attribution == null) snapshot else snapshot.copy(Bitmap.Config.ARGB_8888, true).also { picture ->
        // The credit as the map shows it: small, at the bottom right, readable on imagery.
        val canvas = android.graphics.Canvas(picture)
        val fill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * density; color = android.graphics.Color.WHITE }
        val halo = android.graphics.Paint(fill).apply { style = android.graphics.Paint.Style.STROKE; strokeWidth = 3 * density; color = android.graphics.Color.BLACK }
        val x = picture.width - fill.measureText(attribution) - 8 * density
        val y = picture.height - 8 * density
        canvas.drawText(attribution, x, y, halo)
        canvas.drawText(attribution, x, y, fill)
    }
    return writePicture(shot, dir, project)
}

/** Writes [picture] into [dir] as a PNG named after [name] and the time ([writeExport]). */
internal fun writePicture(picture: Bitmap, dir: File, name: String): File? = writeExport(dir, name, "png") { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }

/** A file in [dir] named after [name] and the time, numbered when taken, with what [write] puts in it; null when it cannot be renamed into place. */
internal fun writeExport(dir: File, name: String, extension: String, write: (java.io.OutputStream) -> Unit): File? {
    dir.mkdirs()
    // A layer's name can hold what a file's cannot, and be longer.
    val base = name.replace(Regex("""[\\/:*?"<>|]"""), "_").take(60)
    val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
    var out = File(dir, "$base-$stamp.$extension")
    var n = 2
    while (out.exists()) out = File(dir, "$base-$stamp-${n++}.$extension")
    // Written under another name first: a file cut short never looks finished.
    val part = File(out.path + ".part")
    try {
        part.outputStream().use(write)
        return if (part.renameTo(out)) out else null
    } finally {
        part.delete()
    }
}

/** Keeps a small picture of the map as it is, for the project's card on the home screen. */
internal suspend fun saveThumbnail(map: MapLibreMap, file: File, without: List<String> = emptyList()) {
    val shot = pictureOf(map, without) ?: return
    withContext(Dispatchers.IO) {
        val width = 640
        val small = shot.scale(width, (width.toFloat() * shot.height / shot.width).toInt())
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }
        part.renameTo(file)
    }
}

/** Where a new point goes: the middle of the map. A white edge keeps it plain on dark imagery. */
@Composable
internal fun Crosshair(modifier: Modifier) {
    Canvas(modifier.size(56.dp)) {
        val red = Color(0xFFE53935)
        val gap = 7.dp.toPx() // the spot itself stays clear
        val arms = listOf(
            Offset(0f, center.y) to Offset(center.x - gap, center.y),
            Offset(center.x + gap, center.y) to Offset(size.width, center.y),
            Offset(center.x, 0f) to Offset(center.x, center.y - gap),
            Offset(center.x, center.y + gap) to Offset(center.x, size.height),
        )
        for ((from, to) in arms) drawLine(Color.White, from, to, 5.dp.toPx(), StrokeCap.Round)
        for ((from, to) in arms) drawLine(red, from, to, 2.5.dp.toPx(), StrokeCap.Round)
        drawCircle(Color.White, 3.5.dp.toPx(), center)
        drawCircle(red, 2.dp.toPx(), center)
    }
}

/**
 * The map's tile cache: MapLibre keeps the tiles it has fetched as their
 * servers' cache headers allow, so maps seen before show again without the
 * network, as in a browser. Only the size is GeoCrew's: [DEFAULT_MB] unless
 * the user picks another in the settings. Nothing is fetched ahead of time
 * and nothing is kept against what a server says (ADR 0015).
 */
object MapCache {
    const val DEFAULT_MB = 500

    /** The sizes the settings offer, in MB. */
    val CHOICES = listOf(100, 500, 1024, 2048)

    /** Sets how much the cache may hold; MapLibre lets older tiles go when it is full. */
    fun limit(context: Context, mb: Int) {
        MapLibre.getInstance(context)
        OfflineManager.getInstance(context).setMaximumAmbientCacheSize(mb * 1024L * 1024L, quietly)
    }

    /** How much the cache holds now, in bytes. */
    fun used(context: Context): Long {
        val dir = File(FileSource.getResourcesCachePath(context))
        // SQLite may hold recent tiles in its write-ahead log or journal for a while.
        return listOf("mbgl-offline.db", "mbgl-offline.db-wal", "mbgl-offline.db-journal").sumOf { File(dir, it).length() }
    }

    /** Empties the cache; false when MapLibre could not. */
    suspend fun clear(context: Context): Boolean = suspendCancellableCoroutine { done ->
        MapLibre.getInstance(context)
        OfflineManager.getInstance(context).clearAmbientCache(
            object : OfflineManager.FileSourceCallback {
                override fun onSuccess() {
                    if (done.isActive) done.resume(true)
                }

                override fun onError(message: String) {
                    if (done.isActive) done.resume(false)
                }
            },
        )
    }

    private val quietly = object : OfflineManager.FileSourceCallback {
        override fun onSuccess() = Unit

        override fun onError(message: String) = Unit
    }
}

/** A MapView that follows the screen's lifecycle, its tile cache as big as [cacheMb]. */
@Composable
internal fun rememberMapView(cacheMb: Int = MapCache.DEFAULT_MB): MapView {
    val context = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapCache.limit(context, cacheMb)
        HttpRequestUtil.setLogEnabled(false) // MapLibre logs the URLs of failed requests, and Tianditu's carry the key
        // The project's rasters are drawn by GDAL as MapLibre asks for their tiles; other requests go out as before.
        HttpRequestUtil.setOkHttpClient(RasterTiles.client)
        MapView(context).apply {
            onCreate(null)
            BaseNames.serve(this, context.resources.displayMetrics.density)
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }
    return mapView
}

internal suspend fun MapView.awaitMap(): MapLibreMap =
    suspendCancellableCoroutine { continuation -> getMapAsync { if (continuation.isActive) continuation.resume(it) } }

/** 1e-7 degrees is about a centimetre. */
internal fun round7(degrees: Double): Double = (degrees * 1e7).roundToLong() / 1e7

/**
 * The part of the map [map] shows on a screen [width] by [height] pixels: west,
 * south, east, north in degrees, round its four corners (a turned map shows a
 * little more); null before the map has a size.
 */
internal fun viewOf(map: org.maplibre.android.maps.MapLibreMap, width: Int, height: Int): List<Double>? {
    if (width <= 0 || height <= 0) return null
    val corners = listOf(0f to 0f, width.toFloat() to 0f, 0f to height.toFloat(), width.toFloat() to height.toFloat())
        .map { (x, y) -> map.projection.fromScreenLocation(android.graphics.PointF(x, y)) }
        .filter { it.longitude.isFinite() && it.latitude.isFinite() }
    if (corners.size < 4) return null
    return listOf(corners.minOf { it.longitude }, corners.minOf { it.latitude }, corners.maxOf { it.longitude }, corners.maxOf { it.latitude })
}

/**
 * What an export in GBK could not hold, from workspace.export's [output]: how
 * many text values lose characters, and up to three of them; null when none do.
 */
internal fun unencodableOf(output: JsonObject?): Pair<Int, List<String>>? {
    val count = (output?.get("unencodable") as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return null
    if (count <= 0) return null
    val examples = (output["unencodable_examples"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    return count to examples
}

/** Where an export went, and what of its text GBK could not hold ([lost], as [unencodableOf] gives it). */
@Composable
internal fun exportedText(path: String, lost: Pair<Int, List<String>>?): String {
    val done = stringResource(R.string.exported, path)
    if (lost == null) return done
    val (count, examples) = lost
    return done + "\n\n" + androidx.compose.ui.res.pluralStringResource(R.plurals.export_gbk_lost, count, count, examples.joinToString(stringResource(R.string.list_separator)))
}
