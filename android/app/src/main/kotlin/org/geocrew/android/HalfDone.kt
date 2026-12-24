package org.geocrew.android

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.FormDraft
import org.geocrew.storage.DraftActions
import org.maplibre.android.geometry.LatLng

/**
 * What is typed into the form that shows and not saved, and what was there
 * from before the phone closed the app ([again]), for the form to have again.
 */
class HalfDone {
    /** What the form that shows has that is not saved; null for nothing. */
    var typed by mutableStateOf<FormDraft.Typed?>(null)

    /** What the form of a feature (its layer and fid; no fid for a new one) is to have in it when it opens, from before. */
    var again by mutableStateOf<Triple<String, Long?, FormDraft.Typed>?>(null)

    /** What the form of a record under the feature that shows has that is not saved (ADR 0026): its table, its fid there, none for a new one, and what is in it. */
    var record by mutableStateOf<Triple<String, Long?, FormDraft.Typed>?>(null)

    /** The record to go on with, opened in the form of its feature once what is under that is read. */
    var recordAgain by mutableStateOf<Triple<String, Long?, FormDraft.Typed>?>(null)

    /** What the form of feature [fid] of [layer], or of a new one, goes on with. */
    fun againFor(layer: String, fid: Long?): FormDraft.Typed? = again?.takeIf { it.first == layer && it.second == fid }?.third

    /** The shape a feature had when it began to be reshaped: its layer, its fid and what stands for the shape. */
    var began by mutableStateOf<Triple<String, Long, String>?>(null)

    /** Its shape is another by now than when it began to be reshaped. */
    var shapeChanged by mutableStateOf(false)

    /** One kept from before, and whether the user was asked about it: until then nothing takes its place. */
    var found by mutableStateOf<FormDraft?>(null)
    var asked by mutableStateOf(false)

    /** Whether its layer, or its feature, is not there any more. */
    var layerGone by mutableStateOf(false)
    var featureGone by mutableStateOf(false)

    /** Its layer is there, and has grown too big to be read. */
    var tooBig by mutableStateOf(false)

    /** Another layer is being picked for it. */
    var picking by mutableStateOf(false)
}

/** What a form has in it now: the texts by field, the coordinates as shown, and its files; null files when it has none to have. */
internal data class FormNow(val texts: Map<String, String>, val longitude: String, val latitude: String, val easting: String, val northing: String, val byXY: Boolean, val files: List<JsonObject>?)

/** What [now] has that it did not when it [opened]; null when the user has changed nothing. */
internal fun unsavedIn(now: FormNow, opened: FormNow): FormDraft.Typed? {
    val xy = now.byXY && (now.easting != opened.easting || now.northing != opened.northing)
    val degrees = !now.byXY && (now.longitude != opened.longitude || now.latitude != opened.latitude)
    val texts = now.texts.filter { (field, text) -> text != opened.texts[field].orEmpty() }
    return FormDraft.Typed(
        texts = texts, was = texts.keys.associateWith { opened.texts[it].orEmpty() },
        longitude = now.longitude.takeIf { degrees }, latitude = now.latitude.takeIf { degrees },
        easting = now.easting.takeIf { xy }, northing = now.northing.takeIf { xy },
        files = now.files?.takeIf { it != opened.files.orEmpty() }, filesWere = if (now.files == null || now.files == opened.files.orEmpty()) emptyList() else opened.files.orEmpty().map(FormDraft::keyOf),
    ).takeUnless { it.empty }
}

/** What stands for the shape of [feature], to tell whether it is still the same. */
internal fun shapeMark(feature: JsonObject?): String? = (feature?.get("geometry") as? JsonObject)?.toString()?.let { java.util.UUID.nameUUIDFromBytes(it.toByteArray()).toString() }

/** What of the map is not saved yet: the form that shows, or the shape being drawn. A point placed and a shape drawn count before anything is typed. */
internal fun halfDone(data: MapProject, adding: PlacingState, draw: DrawingState, form: SelectedState): FormDraft? {
    fun id(layer: String) = data.layers.firstOrNull { (it["name"] as? JsonPrimitive)?.contentOrNull == layer }?.let { (it["id"] as? JsonPrimitive)?.contentOrNull }
    fun corners(d: Drawing) = d.vertices.map { it.longitude to it.latitude }
    val typed = form.half.typed
    draw.draft?.let { d -> return id(d.layer)?.let { FormDraft(FormDraft.Kind.SHAPE, it, d.layer, 0, null, d.area, corners(d), typed) } }
    adding.draft?.let { d -> return id(d.layer)?.let { FormDraft(FormDraft.Kind.POINT, it, d.layer, 0, vertices = listOf(d.longitude to d.latitude), typed = typed) } }
    form.selected?.let { (layer, fid) ->
        val record = form.half.record?.let { (table, row, words) -> id(table)?.let { FormDraft.Record(it, table, row, words) } }
        if (typed != null || record != null) return id(layer)?.let { FormDraft(FormDraft.Kind.FEATURE, it, layer, 0, fid, typed = typed, record = record) }
    }
    draw.drawing?.let { d ->
        val before = form.half.began?.takeIf { it.first == d.layer && it.second == d.fid }?.third
        if (draw.history.isNotEmpty() && d.vertices.isNotEmpty()) return id(d.layer)?.let { FormDraft(FormDraft.Kind.DRAWING, it, d.layer, 0, d.fid, d.area, corners(d), before = before) }
    }
    return null
}

/**
 * Keeps what is half done on the map as the user goes ([halfDone]), and when
 * the project opens with something from before, asks whether to go on with it.
 * [onAgain] opens the new point's form in a layer at a place; [onShow] brings
 * places into view.
 */
@Composable
internal fun HalfDoneKeeper(
    graph: AppGraph, data: MapProject, adding: PlacingState, draw: DrawingState, form: SelectedState, edits: MapEdits, drawables: List<MapLayer>,
    onAgain: suspend (layer: String, longitude: Double, latitude: Double) -> Unit,
    onShow: suspend (List<Pair<Double, Double>>) -> Unit,
) {
    val half = form.half
    val scope = rememberCoroutineScope()
    fun nameOf(id: String) = data.layers.firstOrNull { (it["id"] as? JsonPrimitive)?.contentOrNull == id }?.let { (it["name"] as? JsonPrimitive)?.contentOrNull }
    LaunchedEffect(data.id) {
        if (data.id == null || half.asked) return@LaunchedEffect
        val kept = ((graph.invoke(DraftActions.READ) as? Outcome.Done)?.output as? JsonObject)?.get("draft") as? JsonObject
        val draft = kept?.let(FormDraft::of)
        if (draft == null) {
            half.asked = true
            return@LaunchedEffect
        }
        val layer = nameOf(draft.layerId)
        val table = draft.record?.let { nameOf(it.tableId) }
        half.layerGone = layer == null || draft.record != null && table == null
        // The project's id is known before its layers are read, all of them together: until then no feature is there, and no field.
        if (layer != null) snapshotFlow { data.collections.isNotEmpty() || data.tooBig.isNotEmpty() }.first { it }
        half.tooBig = layer != null && layer !in data.collections || table != null && table !in data.collections
        val fid = draft.fid
        val there = if (layer != null && fid != null && !half.tooBig) edits.find(layer, fid) else null
        half.featureGone = layer != null && !half.tooBig && fid != null && (there == null || table != null && draft.record?.fid?.let { edits.find(table, it) == null } == true)
        half.shapeChanged = draft.before != null && there != null && shapeMark(there) != draft.before
        half.found = draft
    }

    suspend fun keep(d: FormDraft?) = withContext(NonCancellable) {
        if (d == null) graph.invoke(DraftActions.DROP) else graph.invoke(DraftActions.KEEP, buildJsonObject { put("draft", d.copy(at = System.currentTimeMillis()).json()) })
    }
    LaunchedEffect(half.asked) {
        if (!half.asked) return@LaunchedEffect
        var kept = true
        var keptAt = 0L
        snapshotFlow { halfDone(data, adding, draw, form) }.collectLatest { now ->
            // A form that closed has nothing to have again.
            if (draw.draft == null && adding.draft == null && form.selected == null) {
                half.typed = null
                half.again = null
                half.record = null
                half.recordAgain = null
            }
            if (now == null) {
                if (kept) keep(null)
                kept = false
            } else {
                // Once the typing pauses, or while it goes on every few seconds.
                delay(if (SystemClock.elapsedRealtime() - keptAt >= MOST_MS) 0 else TYPING_MS)
                keep(now)
                keptAt = SystemClock.elapsedRealtime()
                kept = true
            }
        }
    }
    // The app is left: what was typed in the last moment too, for the phone may close it from here on.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && half.asked) halfDone(data, adding, draw, form)?.let { d ->
                // Begun at once: the page may be gone the next moment, for the language to change say.
                scope.launch(start = CoroutineStart.UNDISPATCHED) { keep(d) }
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    fun goOn(draft: FormDraft, layer: String) = scope.launch {
        half.again = draft.typed?.let { Triple(layer, draft.fid, it) }
        half.typed = draft.typed
        half.recordAgain = draft.record?.let { r -> nameOf(r.tableId)?.let { Triple(it, r.fid, r.typed) } }
        half.record = half.recordAgain
        half.began = draft.fid?.let { fid -> draft.before?.let { Triple(layer, fid, it) } }
        val corners = draft.vertices.map { LatLng(it.second, it.first) }
        when (draft.kind) {
            FormDraft.Kind.POINT -> draft.vertices.firstOrNull()?.let { (x, y) -> onAgain(layer, x, y) }
            FormDraft.Kind.SHAPE -> draw.draft = Drawing(layer, draft.area, corners)
            FormDraft.Kind.DRAWING -> draw.goOn(Drawing(layer, draft.area, corners, draft.fid))
            FormDraft.Kind.FEATURE -> draft.fid?.let { form.selected = layer to it }
        }
        if (draft.vertices.isNotEmpty()) onShow(draft.vertices)
        half.found = null
        half.asked = true
    }

    half.found?.let { draft ->
        if (half.picking) {
            LayerPicker(
                title = stringResource(R.string.half_pick_layer),
                layers = drawables.filter { l -> sameKind(l.geometry, if (draft.kind == FormDraft.Kind.POINT) "POINT" else if (draft.area) "POLYGON" else "LINESTRING") },
                showRemember = false,
                onPick = { layer, _ ->
                    half.picking = false
                    goOn(draft, layer.name)
                },
                onNew = { half.picking = false },
                onDismiss = { half.picking = false },
            )
        } else {
            HalfDoneDialog(
                draft, nameOf(draft.layerId) ?: draft.layer, half.layerGone, half.featureGone, half.tooBig, half.shapeChanged,
                onGoOn = { nameOf(draft.layerId)?.let { goOn(draft, it) } },
                // A feature that is there is changed where it is; what is new can go anywhere.
                onOther = if (half.layerGone && draft.fid == null) ({ half.picking = true }) else null,
                onDrop = {
                    half.found = null
                    half.asked = true
                },
            )
        }
    }
}

/** Says what was left half done, and asks: go on with it, or not. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HalfDoneDialog(draft: FormDraft, layer: String, layerGone: Boolean, featureGone: Boolean, tooBig: Boolean, shapeChanged: Boolean, onGoOn: () -> Unit, onOther: (() -> Unit)?, onDrop: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val gone = layerGone || featureGone || tooBig
    val texts = (draft.record?.typed?.texts.orEmpty() + draft.typed?.texts.orEmpty()).filterValues { it.isNotBlank() }
    val locale = LocalConfiguration.current.locales[0]
    val time = remember(draft, locale) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).format(Instant.ofEpochMilli(draft.at).atZone(ZoneId.systemDefault())) }
    AppDialog(
        // Not by a touch beside it: it would be gone.
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.half_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val what = when (draft.kind) {
                    FormDraft.Kind.POINT -> R.string.half_point
                    FormDraft.Kind.FEATURE -> R.string.half_feature
                    FormDraft.Kind.DRAWING -> if (draft.area) R.string.half_drawing_area else R.string.half_drawing_line
                    FormDraft.Kind.SHAPE -> if (draft.area) R.string.half_area else R.string.half_line
                }
                Text(if (draft.record == null) stringResource(what, layer, time) else stringResource(R.string.half_record, draft.record!!.table, time))
                if (gone) Text(stringResource(if (layerGone) R.string.half_layer_gone else if (tooBig) R.string.half_layer_big else R.string.half_feature_gone), color = MaterialTheme.colorScheme.error)
                if (shapeChanged) Text(stringResource(R.string.half_shape_changed), color = MaterialTheme.colorScheme.error)
                for ((field, text) in texts.entries.take(if (gone) texts.size else SHOWN)) Text("$field：$text", style = MaterialTheme.typography.bodySmall, maxLines = if (gone) Int.MAX_VALUE else 2)
            }
        },
        confirmButton = {
            if (!gone) TextButton(onClick = onGoOn) { Text(stringResource(R.string.half_go_on)) }
            else if (onOther != null) TextButton(onClick = onOther) { Text(stringResource(R.string.half_other_layer)) }
        },
        dismissButton = {
            FlowRow {
                if (gone && texts.isNotEmpty()) TextButton(onClick = { clipboard.setText(AnnotatedString(texts.entries.joinToString("\n") { "${it.key}：${it.value}" })) }) { Text(stringResource(R.string.half_copy)) }
                TextButton(onClick = onDrop) { Text(stringResource(R.string.half_drop), color = MaterialTheme.colorScheme.error) }
            }
        },
    )
}

/** Leaving a form with something in it that is not saved asks first. */
@Composable
internal fun LeaveFormDialog(onLeave: () -> Unit, onDismiss: () -> Unit) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.form_leave_title)) },
        text = { Text(stringResource(R.string.form_leave)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.half_go_on)) } },
        dismissButton = { TextButton(onClick = onLeave) { Text(stringResource(R.string.form_leave_do), color = MaterialTheme.colorScheme.error) } },
    )
}

/** What was typed into fields that are not there any more, to be put into others by hand. */
@Composable
internal fun HomelessTexts(texts: Map<String, String>) {
    val said = texts.filterValues { it.isNotBlank() }
    if (said.isEmpty()) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val clipboard = LocalClipboardManager.current
        val all = said.entries.joinToString("\n") { "${it.key}：${it.value}" }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.half_homeless), style = MaterialTheme.typography.bodySmall)
            Text(all)
            TextButton(onClick = { clipboard.setText(AnnotatedString(all)) }) { Text(stringResource(R.string.half_copy)) }
        }
    }
}

// The draft is written once the typing pauses for so long.
private const val TYPING_MS = 600L

// Nor is what was typed for longer than this ever not written.
private const val MOST_MS = 3_000L

// So many of the texts show which form it was.
private const val SHOWN = 4
