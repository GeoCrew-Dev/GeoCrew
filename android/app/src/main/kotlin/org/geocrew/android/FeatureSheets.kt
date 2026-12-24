package org.geocrew.android

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.storage.Crs
import org.geocrew.storage.NO_SHAPES

/**
 * What adding a feature to the map or working on one opens: the layer it goes
 * into, a new one, the form of a new feature or of the one tapped, the move to
 * another layer, sending it to the chat, the way there ([onGuide] leads the
 * user on the map of [project]). [formCrs] are the layers' own CRSs,
 * [near] where the map looks, in degrees.
 */
@Composable
internal fun FeatureSheets(
    graph: AppGraph,
    data: MapProject,
    team: TeamState,
    adding: PlacingState,
    draw: DrawingState,
    form: SelectedState,
    edits: MapEdits,
    adds: MapAdding,
    drawables: List<MapLayer>,
    snackbar: SnackbarHostState,
    formCrs: Map<String, FormCrs>,
    near: Pair<Double, Double>?,
    locate: suspend () -> Fix?,
    project: String,
    onGuide: (Guide) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val existing = data.layers.mapNotNull { it.text("name") }
    if (adding.picking) {
        LayerPicker(
            title = stringResource(R.string.pick_layer_title),
            layers = drawables.filter { it.visible },
            onPick = { layer, remember ->
                adding.picking = false
                if (remember) data.id?.let { graph.settings.setPlacingLayer(it, layer.id) }
                adds.startAdding(layer)
            },
            onNew = { remember ->
                adding.picking = false
                adding.rememberNew = remember
                adding.naming = true
            },
            onDismiss = { adding.picking = false },
            kind = graph.settings.addKind,
            onKind = graph.settings::changeAddKind,
            entries = adds.entries(graph.settings.addKind),
            onPickEntry = { entry, remember ->
                adding.picking = false
                adds.pickEntry(entry, graph.settings.addKind, remember)
            },
        )
    }
    form.moving?.let { (layer, fid) ->
        LayerPicker(
            title = stringResource(R.string.move_title),
            // Layers of the same kind (points, lines or areas) take the feature.
            layers = drawables.filter { other -> other.visible && other.name != layer && sameKind(other.geometry, drawables.firstOrNull { it.name == layer }?.geometry) },
            showRemember = false,
            onPick = { to, _ ->
                form.moving = null
                edits.requestMove(layer, fid, to.name)
            },
            onNew = { _ ->
                form.moving = null
                form.movingNew = layer to fid
            },
            onDismiss = { form.moving = null },
        )
    }
    form.movingNew?.let { (like, fid) ->
        NewLayerDialog(
            existing = existing,
            suggested = like,
            onDismiss = { form.movingNew = null },
            onCreate = { name, _, _ ->
                form.movingNew = null
                edits.moveToNewLayer(name, like, fid)
            },
        )
    }
    form.dropping?.let { m ->
        MoveDropsDialog(
            m.to, m.lost, m.staying,
            onMove = {
                form.dropping = null
                edits.move(m)
            },
            onDismiss = { form.dropping = null },
        )
    }
    if (adding.naming) {
        NewLayerDialog(
            existing = existing,
            suggested = stringResource(R.string.layer_default_name),
            onDismiss = { adding.naming = false },
            onCreate = { name, srs, template ->
                adding.naming = false
                adds.createLayer(name, srs, template)
            },
            graph = graph,
            near = near,
            kinds = true,
            startKind = graph.settings.addKind,
        )
    }
    FeatureForms(graph, data, team, adding, draw, form, edits, adds, formCrs, locate, project, onGuide)
    form.wayTo?.let { guide ->
        WayDialog(
            guide,
            onWalk = {
                form.wayTo = null
                onGuide(guide)
            },
            onDismiss = { form.wayTo = null },
        )
    }
    form.sendingToChat?.let { (layer, fid, title) ->
        // Read here, not from the context in the callback, so a change of language shows (lint).
        val sent = stringResource(R.string.chat_feature_sent)
        SendToChatDialog(graph, layer, fid, title, onDismiss = { form.sendingToChat = null }) { channel ->
            form.sendingToChat = null
            scope.launch { snackbar.showSnackbar(sent.format(channel)) }
        }
    }
}

/** The form of a feature just drawn or placed, and of the one tapped. */
@Composable
private fun FeatureForms(
    graph: AppGraph,
    data: MapProject,
    team: TeamState,
    adding: PlacingState,
    draw: DrawingState,
    form: SelectedState,
    edits: MapEdits,
    adds: MapAdding,
    formCrs: Map<String, FormCrs>,
    locate: suspend () -> Fix?,
    project: String,
    onGuide: (Guide) -> Unit,
) {
    val context = LocalContext.current
    val syncFailures = syncTexts()
    val missingFileText = stringResource(R.string.attachment_missing)
    // What was gone on with is the form's now: the next one that opens has nothing of it.
    val open = draw.draft?.layer ?: adding.draft?.layer ?: form.selected
    if (open != null) DisposableEffect(open) { onDispose { form.half.again = null } }
    draw.draft?.let { d ->
        val shape = remember(d) { shapeGeoJson(d.vertices.map { it.longitude to it.latitude }, d.area) }
        // What the form fills in for a new one is worked out first: the form opens with it.
        val given by produceState<JsonObject?>(null, d) { value = edits.startValues(d.layer, shape, JsonObject(emptyMap())) }
        FeatureForm(
            handOut = !team.online,
            title = stringResource(if (d.area) R.string.draw_new_area_in else R.string.draw_new_line_in, d.layer),
            fields = shownFields(data.collections[d.layer]),
            properties = given ?: return@let,
            coordinates = null,
            check = { values, _ -> edits.breaks(d.layer, null, values, shape, Crs.LONGITUDE_LATITUDE) },
            isNew = true,
            onDismiss = {
                draw.draft = null
                // One gone on with from before is still not saved: leaving it asks.
                if (draw.history.isEmpty()) draw.goOn(d) else draw.drawing = d
            },
            onSave = { values, _, files ->
                draw.draft = null
                edits.addShape(d, values, files)
            },
            onDelete = null,
            attachments = emptyList(),
            importFile = { importAttachment(context, graph, it) },
            typed = form.half.againFor(d.layer, null),
            onTyped = { form.half.typed = it },
        )
    }
    adding.draft?.let { d ->
        FeatureForm(
            handOut = !team.online,
            title = stringResource(R.string.place_new_point_in, d.layer),
            fields = shownFields(data.collections[d.layer]),
            properties = d.values,
            check = { values, at -> edits.breaks(d.layer, null, values, point(at?.let { it.x to it.y } ?: (d.longitude to d.latitude)), at?.srs ?: Crs.LONGITUDE_LATITUDE) },
            coordinates = d.longitude to d.latitude,
            isNew = true,
            onDismiss = { adding.draft = null },
            onSave = { values, at, files ->
                adding.draft = null
                edits.add(d.layer, values, at ?: Position(d.longitude, d.latitude, Crs.LONGITUDE_LATITUDE), files)
            },
            onDelete = null,
            crs = formCrs[d.layer],
            locate = locate,
            attachments = emptyList(),
            importFile = { importAttachment(context, graph, it) },
            typed = form.half.againFor(d.layer, null),
            onTyped = { form.half.typed = it },
        )
    }
    form.selected?.let { (layer, fid) ->
        // A feature that has gone (an undone addition, say) shows no form.
        val collection = data.collections[layer]
        val feature = featureOf(collection, fid) ?: data.apart?.takeIf { it.first == layer to fid }?.second
        if (feature != null) {
            val properties = feature["properties"] as? JsonObject ?: JsonObject(emptyMap())
            val look = data.layers.firstOrNull { it.text("name") == layer }?.let { styleOf(it, layerColor(madeIndex(it))) }
            val name = featureName(properties, collection, look?.let { labelField(it, collection) })
            // Without a name, what it is and its number: point, line or area.
            val title = name ?: stringResource(
                when (((feature["geometry"] as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull.orEmpty()) {
                    "LineString", "MultiLineString" -> R.string.line_untitled
                    "Polygon", "MultiPolygon" -> R.string.area_untitled
                    else -> R.string.feature_untitled
                },
                fid,
            )
            // A table's own rows have none under them. Read again as the layers change, by what they say of that.
            val table = data.layers.firstOrNull { it.text("name") == layer }?.text("geometry") == NO_SHAPES
            val under by produceState(emptyList<RecordTable>(), layer, fid, data.collections.values.map { it.text("revision") }) { value = if (table) emptyList() else edits.records(layer, fid) }
            val owner by produceState<RecordOwner?>(null, layer, fid) { value = if (table) edits.owner(layer, fid) else null }
            FeatureForm(
                handOut = !team.online,
                title = title,
                fields = shownFields(collection),
                // Without the record number: the first record gives the feature one, and what is typed here must stay.
                properties = JsonObject(properties - formFields(collection).filter { it.number }.map { it.name }.toSet()),
                record = table,
                records = if (table) {
                    owner?.let { { OwnerLine(it) } }
                } else {
                    {
                        Records(
                            layer, fid, under, data, edits, form.half, handOut = !team.online,
                            importFile = { importAttachment(context, graph, it) }, fetchFile = { fetchAttachment(graph, syncFailures, missingFileText, it) },
                        )
                    }
                },
                recordCount = under.sumOf { it.rows.size },
                check = { values, at -> edits.breaks(layer, fid, values, at?.let { point(it.x to it.y) }, at?.srs ?: Crs.LONGITUDE_LATITUDE) },
                coordinates = coordinatesOf(feature),
                isNew = false,
                onDismiss = { form.selected = null },
                onSave = { values, at, files ->
                    form.selected = null
                    if (values.isNotEmpty() || at != null || files != null) edits.change(layer, fid, values, at, files)
                },
                onDelete = {
                    form.selected = null
                    edits.delete(layer, fid)
                },
                onMove = {
                    form.selected = null
                    form.moving = layer to fid
                },
                onShare = if (team.linked) {
                    {
                        form.selected = null
                        // Without a name its layer's: the number is this phone's own, and another's on a teammate's.
                        form.sendingToChat = Triple(layer, fid, name ?: layer)
                    }
                } else {
                    null
                },
                onWay = coordinatesOf(feature)?.let { (longitude, latitude) ->
                    {
                        form.selected = null
                        val guide = Guide(project, name ?: title, longitude, latitude)
                        // Where an online project's points are stays in the app (ADR 0018): no other map app is offered.
                        if (team.online) onGuide(guide) else form.wayTo = guide
                    }
                },
                onReshape = reshapeVertices(feature)?.let { (area, vertices) ->
                    {
                        form.selected = null
                        shapeMark(feature)?.let { form.half.began = Triple(layer, fid, it) }
                        adds.startDrawing(layer, area)
                        draw.drawing = Drawing(layer, area, vertices, fid)
                    }
                },
                crs = formCrs[layer],
                locate = locate,
                // A line or an area says so when deleted.
                area = (feature["geometry"] as? JsonObject)?.let { g -> (g["type"] as? JsonPrimitive)?.contentOrNull }
                    ?.takeUnless { it.endsWith("Point") }?.contains("Polygon"),
                attachments = form.files,
                importFile = { importAttachment(context, graph, it) },
                fetchFile = { fetchAttachment(graph, syncFailures, missingFileText, it) },
                typed = form.half.againFor(layer, fid),
                onTyped = { form.half.typed = it },
            )
        }
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
