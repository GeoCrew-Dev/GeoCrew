package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.graphics.createBitmap
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.ceil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.project.Goals
import org.geocrew.core.sync.MAX_REVIEW_NOTE
import org.geocrew.core.sync.MAX_REVIEW_ROWS
import org.geocrew.storage.ChatActions
import org.geocrew.storage.ReviewActions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

// The team's reviews (protocol v1 15): a mark on the map by each feature returned, and where a feature stands in its form.
// A review is no field: it shows in no attribute table and goes into no export.

/** What did not work with reviews, in the user's words. */
@Composable
internal fun reviewTexts() = TaskTexts(
    sync = syncTexts(),
    own = mapOf(
        ReviewActions.CHANGED to stringResource(R.string.review_fail_changed),
        ReviewActions.UNKNOWN_ROW to stringResource(R.string.review_fail_gone),
        ReviewActions.UNSENT to stringResource(R.string.review_unsent),
        "not_reviewed" to stringResource(R.string.review_fail_off),
        ReviewActions.NO_REASON to stringResource(R.string.review_fail_reason),
        ReviewActions.OLD_SERVER to stringResource(R.string.review_fail_old_server),
        ChatActions.OFFLINE to stringResource(R.string.review_fail_offline),
        "forbidden" to stringResource(R.string.review_fail_forbidden),
    ),
    cannotSee = "",
)

/** The team's reviews as a screen has them, the map or their list: everything through the review actions (ADR 0010). */
internal class ReviewDesk(private val graph: AppGraph, private val scope: CoroutineScope, private val texts: () -> TaskTexts) {
    /** The reviews as review.list gives them; null before the first time. */
    var list by mutableStateOf<JsonObject?>(null)
        private set

    /** The features still to be reviewed, for the page that lists them ([pendingToo]). */
    var pending by mutableStateOf<List<JsonObject>>(emptyList())
        private set

    // How far this phone had synced when [pending] was read: what a review of several is about.
    private var pendingSeq = 0L
    var pendingToo = false
    var busy by mutableStateOf(false)
        private set
    var failure by mutableStateOf<String?>(null)

    /** One more each time the reviews were read or marked: a feature's form reads its own again. */
    var reads by mutableIntStateOf(0)
        private set

    val returned: List<JsonObject> get() = list.objects("returned")

    /** Reads the reviews: what this phone has ([cached]), what changed on the server, or all of it [again]. A failure is said unless [quiet]. */
    suspend fun load(cached: Boolean = false, again: Boolean = false, quiet: Boolean = false) {
        if (!cached && !quiet) busy = true
        val done = graph.invoke(ReviewActions.LIST, buildJsonObject { if (cached) put("cached", true); if (again) put("again", true); put("limit", LISTED) })
        if (done is Outcome.Done) {
            list = done.output.jsonObject
            if (pendingToo) {
                val more = graph.invoke(ReviewActions.LIST, buildJsonObject { put("cached", true); put("state", "pending"); put("limit", LISTED) })
                if (more is Outcome.Done) {
                    pending = more.output.jsonObject.objects("features")
                    pendingSeq = more.output.jsonObject.text("seq")?.toLongOrNull() ?: 0
                }
            }
        } else if (!quiet && !overtaken(done)) {
            failure = texts().of(done)
        }
        if (!cached && !quiet) busy = false
        reads++
    }

    /** Where feature [fid] of [layer] stands, as review.feature gives it. */
    suspend fun of(layer: String, fid: Long): JsonObject? =
        (graph.invoke(ReviewActions.FEATURE, buildJsonObject { put("layer", layer); put("fid", fid) }) as? Outcome.Done)?.output as? JsonObject

    private suspend fun send(state: String, note: String, features: List<Pair<String, Long>>, seen: Long?): Outcome = graph.invoke(
        ReviewActions.MARK,
        buildJsonObject {
            put("state", state)
            put("note", note.trim())
            seen?.let { put("seen", it) }
            putJsonArray("features") { for ((layer, fid) in features) addJsonObject { put("layer", layer); put("fid", fid) } }
        },
    )

    /**
     * Marks feature [fid] of [layer] as [state], as the phone had it at
     * [seen]; [after] runs once the server has it, [changed] when it is no
     * longer what was looked at: what it is now has been fetched then.
     */
    fun mark(layer: String, fid: Long, state: String, note: String = "", seen: Long? = null, changed: () -> Unit = {}, after: () -> Unit = {}) = scope.launch {
        busy = true
        failure = null
        val done = send(state, note, listOf(layer to fid), seen)
        val refused = ((done as? Outcome.Done)?.output as? JsonObject).objects("refused").firstOrNull()?.text("error")
        when {
            refused == ReviewActions.CHANGED -> {
                graph.sync()
                changed()
            }
            refused != null -> failure = texts().of(Outcome.Failed(refused, refused))
            done is Outcome.Done -> after()
            !overtaken(done) -> failure = texts().of(done)
        }
        busy = false
        load(cached = true, quiet = true)
    }

    /** What marking several came to: how many are marked, why others are not and how many of each, and those left to look at again. */
    class Several(val marked: Int, val refused: Map<String, Int>, val left: Set<Pair<String, Long>>)

    /** Marks [features] of the list as [state], with one [note] for all. */
    fun markSeveral(state: String, note: String, features: Set<Pair<String, Long>>, after: (Several) -> Unit) = scope.launch {
        busy = true
        failure = null
        val seen = pendingSeq
        val left = LinkedHashSet<Pair<String, Long>>()
        val why = ArrayList<String>()
        var marked = 0
        var stopped: Outcome? = null
        for (some in features.chunked(MAX_REVIEW_ROWS)) {
            val done = if (stopped == null) send(state, note, some, seen) else stopped
            val out = (done as? Outcome.Done)?.output as? JsonObject
            if (out == null) {
                // Out of signal half way: what went before stands, the rest is still to do.
                stopped = done
                left += some
                some.forEach { _ -> why += texts().of(done) }
                continue
            }
            marked += out.text("marked")?.toIntOrNull() ?: 0
            for (r in out.objects("refused")) {
                val code = r.text("error").orEmpty()
                why += texts().of(Outcome.Failed(code, code))
                // One that is deleted is not there to look at again.
                if (code != ReviewActions.UNKNOWN_ROW) left += r.text("layer").orEmpty() to (r.text("fid")?.toLongOrNull() ?: continue)
            }
        }
        if (left.isNotEmpty() && stopped == null) graph.sync()
        busy = false
        load(cached = true, quiet = true)
        after(Several(marked, why.groupingBy { it }.eachCount(), left))
    }

    companion object {
        /** The most features a list shows at once. */
        const val LISTED = 300
    }
}

@Composable
internal fun rememberReviewDesk(graph: AppGraph): ReviewDesk {
    val scope = rememberCoroutineScope()
    val texts = rememberUpdatedState(reviewTexts())
    return remember { ReviewDesk(graph, scope) { texts.value } }
}

/** The team's reviews on the map: kept up as the channel says they changed ([reminders], true to read them all again), and the returned features marked. */
@Composable
internal fun ReviewsOnMap(
    mapView: MapView,
    desk: ReviewDesk,
    linked: Boolean,
    reminders: Channel<Boolean>,
    layers: List<JsonObject>,
    collections: Map<String, JsonObject>,
    styleLoads: Int,
    pictures: StylePictures,
) {
    val density = LocalDensity.current.density
    LaunchedEffect(linked) {
        if (!linked) return@LaunchedEffect
        // What the phone has at once, signal or not; the channel's hello brings the rest. A server without reviews says nothing here.
        desk.load(cached = true, quiet = true)
        for (again in reminders) desk.load(again = again, quiet = true)
    }
    // Rows that came in or were changed here change what is pending.
    LaunchedEffect(collections) { if (linked && desk.list != null) desk.load(cached = true, quiet = true) }
    LaunchedEffect(styleLoads, desk.returned, collections, layers, linked) {
        val style = mapView.awaitMap().style ?: return@LaunchedEffect
        val shown = layers.filter { it.text("visible") != "false" }.mapNotNull { it.text("name") }.toSet()
        val marks = if (linked) reviewGeoJson(desk.returned.filter { it.text("layer") in shown }, collections, pictures.on(style), density) else reviewGeoJson(emptyList(), collections, pictures, density)
        style.getSourceAs<GeoJsonSource>(REVIEW_SOURCE)?.setGeoJson(marks.toString())
    }
}

internal const val REVIEW_SOURCE = "geocrew-reviews"
private const val MARK = "_mark"
private const val MARK_OPACITY = "_opacity"

// The user's own to complete, and others'.
private const val MINE = "#d32f2f"
private const val OTHERS = "#ef6c00"

internal fun addReviewLayer(style: Style) {
    style.addSource(GeoJsonSource(REVIEW_SOURCE))
    // Below and beside the feature, clear of its label and of a conflict's mark above. The picture and its opacity come
    // from the feature: with constant ones MapLibre draws no icon (see CONFLICT_MARKS).
    style.addLayer(
        SymbolLayer(REVIEW_SOURCE, REVIEW_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(MARK)),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_TOP_LEFT),
            PropertyFactory.iconOffset(arrayOf(3f, 3f)),
            PropertyFactory.iconOpacity(Expression.get(MARK_OPACITY)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ),
    )
}

/** A mark by each of the [returned] features (as review.list gives them) that [collections] has a place for; the pictures put in [pictures]. */
internal fun reviewGeoJson(returned: List<JsonObject>, collections: Map<String, JsonObject>, pictures: Pictures, density: Float): JsonObject = buildJsonObject {
    put("type", "FeatureCollection")
    putJsonArray("features") {
        for ((layer, marked) in returned.groupBy { it.text("layer").orEmpty() }) {
            val wanted = marked.associateBy { it.text("fid")?.toLongOrNull() }
            // One the layer's filter hides has no mark either.
            for (f in (collections[layer]?.get("features") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }) {
                val review = wanted[(f["id"] as? JsonPrimitive)?.longOrNull ?: continue] ?: continue
                val at = Goals.of(f["geometry"] as? JsonObject) ?: continue
                val color = if (review.text("mine") == "true") MINE else OTHERS
                val picture = "geocrew-review-$color"
                pictures.add(picture) { returnedMark(Color.parseColor(color), density) }
                addJsonObject {
                    put("type", "Feature")
                    putJsonObject("geometry") {
                        put("type", "Point")
                        putJsonArray("coordinates") { add(JsonPrimitive(at.x)); add(JsonPrimitive(at.y)) }
                    }
                    putJsonObject("properties") { put(MARK, picture); put(MARK_OPACITY, 1.0) }
                }
            }
        }
    }
}

// An arrow turning back, white on a disc rimmed in white.
private fun returnedMark(color: Int, density: Float): Bitmap {
    val size = ceil(20f * density).toInt()
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val d = size / 20f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = Color.WHITE
    canvas.drawCircle(10f * d, 10f * d, 10f * d, paint)
    paint.color = color
    canvas.drawCircle(10f * d, 10f * d, 8.5f * d, paint)
    paint.color = Color.WHITE
    paint.style = Paint.Style.STROKE
    paint.strokeWidth = 1.8f * d
    paint.strokeCap = Paint.Cap.ROUND
    paint.strokeJoin = Paint.Join.ROUND
    canvas.drawPath(
        Path().apply {
            moveTo(8.5f * d, 5f * d)
            lineTo(5.5f * d, 8f * d)
            lineTo(8.5f * d, 11f * d)
            moveTo(5.5f * d, 8f * d)
            lineTo(11.5f * d, 8f * d)
            cubicTo(15.5f * d, 8f * d, 15.5f * d, 14f * d, 11.5f * d, 14f * d)
            lineTo(8f * d, 14f * d)
        },
        paint,
    )
    return bitmap
}

/** Who said what is kept of the last review of feature [f], and when. */
@Composable
internal fun reviewWho(f: JsonObject): String {
    val who = f.text("by_name").orEmpty().ifEmpty { stringResource(R.string.task_someone_left) }
    val at = f.text("at")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return who
    return stringResource(R.string.review_by, who, DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault()).format(at))
}

/**
 * Where feature [fid] of [layer] stands, above its form: nothing for a layer
 * not under review. Who may review passes or returns it here, as it is
 * [shown] (null for a part not read yet): when a teammate changes it
 * meanwhile, only once they say that they looked again. Not while they have
 * [edited] it in the form themselves: they would pass it as it was.
 */
@Composable
internal fun ReviewOfFeature(desk: ReviewDesk, layer: String, fid: Long, shown: List<Any?>, edited: Boolean) {
    var stands by remember(layer, fid) { mutableStateOf<JsonObject?>(null) }
    // What was looked at, and how far this phone had synced then.
    var looked by remember(layer, fid) { mutableStateOf(shown) }
    var seen by remember(layer, fid) { mutableStateOf<Long?>(null) }
    var refused by remember(layer, fid) { mutableStateOf(false) }
    LaunchedEffect(layer, fid, desk.reads) {
        stands = desk.of(layer, fid)
        if (seen == null) seen = stands?.text("seq")?.toLongOrNull()
    }
    val changed = refused || looked.zip(shown).any { (was, now) -> was != null && was != now }
    LaunchedEffect(shown) { if (!changed) looked = shown }
    val f = stands?.get("feature") as? JsonObject ?: return
    var returning by rememberSaveable(layer, fid) { mutableStateOf(false) }
    // Kept when it is refused because the feature changed: it is said again after a second look.
    var why by rememberSaveable(layer, fid) { mutableStateOf("") }
    val state = f.text("state")
    val note = f.text("note").orEmpty()
    OutlinedCard(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(
                    when {
                        state == "passed" -> R.string.review_state_passed
                        state == "returned" -> R.string.review_state_returned
                        f.text("before") != null -> R.string.review_state_again
                        else -> R.string.review_state_pending
                    },
                ),
                style = MaterialTheme.typography.titleSmall,
                color = when (state) { "returned" -> MaterialTheme.colorScheme.error; "passed" -> MaterialTheme.colorScheme.primary; else -> MaterialTheme.colorScheme.onSurface },
            )
            if (note.isNotEmpty()) Text(if (f.text("before") == "returned") stringResource(R.string.review_before, note) else note)
            if (f.text("at") != null) Text(reviewWho(f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (stands?.text("can_review") == "true") {
                if (edited || f.text("unsent") == "true") {
                    Text(stringResource(if (edited) R.string.review_form_unsaved else R.string.review_unsent), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else if (changed) {
                    Text(stringResource(R.string.review_changed_here), color = MaterialTheme.colorScheme.error)
                    OutlinedButton(enabled = !desk.busy, onClick = {
                        looked = shown
                        seen = stands?.text("seq")?.toLongOrNull()
                        refused = false
                    }) { Text(stringResource(R.string.review_looked)) }
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                        if (state != "passed") Button(enabled = !desk.busy, onClick = { desk.mark(layer, fid, "passed", seen = seen, changed = { refused = true }) }) { Text(stringResource(R.string.review_pass)) }
                        if (state != "returned") OutlinedButton(enabled = !desk.busy, onClick = { returning = true }) { Text(stringResource(R.string.review_return)) }
                        if (state != "pending") TextButton(enabled = !desk.busy, onClick = { desk.mark(layer, fid, "pending") }) { Text(stringResource(R.string.review_undo)) }
                    }
                }
            }
            // Said here too: the form covers what the screen under it says.
            desk.failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
    if (returning) {
        ReturnDialog(why, { why = it }, busy = desk.busy, failure = desk.failure, onDismiss = { returning = false; desk.failure = null }) { desk.mark(layer, fid, "returned", why, seen, changed = { refused = true; returning = false }) { returning = false } }
    }
}

/** Asks why something is returned; [busy] while it goes, [failure] when it did not. */
@Composable
internal fun ReturnDialog(why: String, onWhy: (String) -> Unit, busy: Boolean, failure: String?, onDismiss: () -> Unit, onReturn: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.review_return_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(why, { onWhy(it.take(MAX_REVIEW_NOTE)) }, modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.review_return_hint)) }, minLines = 2)
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(enabled = why.isNotBlank() && !busy, onClick = onReturn) { Text(stringResource(R.string.review_return)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Whether shared layer [layer] is under review (protocol v1 15), the leader's to set: read from the server, then a switch to save. */
@Composable
internal fun ReviewLayerDialog(graph: AppGraph, layer: String, onDismiss: () -> Unit, onFailed: (String) -> Unit) {
    var was by remember { mutableStateOf<Boolean?>(null) }
    var on by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val texts = reviewTexts()
    LaunchedEffect(layer) {
        when (val done = graph.invoke(ReviewActions.LIST, buildJsonObject { put("limit", 1) })) {
            is Outcome.Done -> {
                was = (done.output as? JsonObject).objects("layers").any { it.text("layer") == layer }
                on = was == true
            }
            else -> {
                onDismiss()
                onFailed(texts.of(done))
            }
        }
    }
    AppDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Verified, null) },
        title = { Text(stringResource(R.string.review_layer_title, layer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (was == null) {
                    CircularProgressIndicator()
                } else {
                    Row(Modifier.toggleable(on, enabled = !busy, role = Role.Switch) { on = it }, verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.review_layer_switch), modifier = Modifier.weight(1f))
                        Switch(on, onCheckedChange = null, enabled = !busy)
                    }
                    Text(stringResource(R.string.review_layer_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = was != null && !busy, onClick = {
                if (on == was) {
                    onDismiss()
                    return@TextButton
                }
                scope.launch {
                    busy = true
                    val done = graph.invoke(ReviewActions.LAYER, buildJsonObject { put("layer", layer); put("on", on) })
                    busy = false
                    onDismiss()
                    if (done !is Outcome.Done) onFailed(texts.of(done))
                }
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

internal fun JsonObject?.objects(key: String): List<JsonObject> = (this?.get(key) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
