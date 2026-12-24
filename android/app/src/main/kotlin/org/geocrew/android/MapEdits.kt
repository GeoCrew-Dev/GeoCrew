package org.geocrew.android

import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.Field
import org.geocrew.core.project.FieldRule
import org.geocrew.core.project.PointNumbers
import org.geocrew.storage.AttachmentActions
import org.geocrew.storage.ChildActions
import org.geocrew.storage.OriginalActions
import org.geocrew.storage.Crs
import org.geocrew.storage.FormActions
import org.geocrew.storage.SyncActions
import org.geocrew.storage.Workspace

/** What [MapEdits] says, in the user's language; %s in some stands for a layer. */
class MapEditTexts(
    val me: String,
    val outside: String,
    val added: String,
    val addedHidden: String,
    val changedHidden: String,
    val moved: String,
    val changeLayer: String,
    val saved: String,
    /** What layer.original.write did, in words, and whether all is well; null for nothing. */
    val written: (JsonObject) -> Pair<String, Boolean>? = { null },
    val language: String = "en",
)

@Composable
fun mapEditTexts(): MapEditTexts {
    val context = LocalContext.current
    return MapEditTexts(
        me = stringResource(R.string.conflict_me),
        outside = stringResource(R.string.position_outside),
        added = stringResource(R.string.place_added),
        addedHidden = stringResource(R.string.place_added_hidden),
        changedHidden = stringResource(R.string.changed_hidden),
        moved = stringResource(R.string.moved),
        changeLayer = stringResource(R.string.change_layer),
        saved = stringResource(R.string.saved),
        written = { output -> writtenText(context.resources, output) },
        language = AppLanguage.speaking(context),
    )
}

/**
 * What the map does to the project: each change goes through an action
 * ([invoke], ADR 0010), then the map's layers ([data]) are read again. A
 * failure is said in a dialog, what was done in the [snackbar]. [history] says
 * whether there is a step to undo and one to redo; [editorsShown] and
 * [sharingPosition] what the user chose for a project, by its id. [adopt] moves the basemap an earlier version kept in
 * the settings into the project, and answers the project as it then is; null when there was none.
 */
internal class MapEdits(
    private val invoke: suspend (String, JsonObject) -> Outcome,
    private val history: () -> Pair<Boolean, Boolean>,
    private val editorsShown: (String) -> Boolean,
    private val sharingPosition: (String) -> Boolean,
    private val data: MapProject,
    private val team: TeamState,
    private val form: SelectedState,
    private val scope: CoroutineScope,
    private val snackbar: SnackbarHostState,
    private val texts: FailureTexts,
    private val words: MapEditTexts,
    private val adopt: suspend (String) -> JsonObject? = { null },
) {
    /** Runs [block] unless another operation runs ([MapProject.busy]): then it does not. */
    fun once(block: suspend () -> Unit) = scope.launch {
        if (!data.busy.tryLock()) return@launch
        try {
            block()
        } finally {
            data.busy.unlock()
        }
    }

    /** ([x], [y]) in CRS [from] as CRS [to] has it; null when it cannot be brought there. */
    suspend fun convert(from: String, to: String, x: Double, y: Double): Pair<Double, Double>? {
        val moved = invoke(Workspace.CRS_TRANSFORM, buildJsonObject { put("from", from); put("to", to); putJsonArray("xy") { add(x); add(y) } })
        val xy = ((moved as? Outcome.Done)?.output?.jsonObject?.get("xy") as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }
        return if (xy != null && xy.size == 2 && xy[0] != null && xy[1] != null) xy[0]!! to xy[1]!! else null
    }

    /** Who last edited each feature of layers [names] (protocol v1 6.1): their nicknames, "me" for this phone's own. */
    suspend fun loadEditors(names: Collection<String>): Map<String, Map<Long, String>> = names.associateWith { name ->
        val done = invoke(SyncActions.EDITORS, buildJsonObject { put("layer", name) }) as? Outcome.Done ?: return@associateWith emptyMap()
        done.output.jsonObject["editors"]?.jsonArray.orEmpty().mapNotNull { e ->
            val o = e.jsonObject
            val fid = (o["fid"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
            val who = if (o["mine"] == JsonPrimitive(true)) words.me else (o["nickname"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            fid to who
        }.toMap()
    }

    /**
     * The features of each layer with a conflict to settle, as the conflict list has them, each with the other place of a
     * conflict of its geometry (the one that lost, which the list offers to put back), in longitude and latitude.
     */
    private suspend fun loadConflicts(): Map<String, Map<Long, List<JsonObject>>> {
        val done = invoke(SyncActions.CONFLICTS, buildJsonObject { put("srs", Crs.LONGITUDE_LATITUDE) }) as? Outcome.Done ?: return emptyMap()
        val found = LinkedHashMap<String, MutableMap<Long, MutableList<JsonObject>>>()
        for (c in done.output.jsonObject["conflicts"]?.jsonArray.orEmpty()) {
            val o = c as? JsonObject ?: continue
            val layer = (o["layer"] as? JsonPrimitive)?.contentOrNull ?: continue
            val fid = (o["fid"] as? JsonPrimitive)?.longOrNull ?: continue
            val places = found.getOrPut(layer) { LinkedHashMap() }.getOrPut(fid) { ArrayList() }
            if (o["geometry"] == JsonPrimitive(true)) ((o["lost"] as? JsonObject)?.get("value") as? JsonObject)?.let(places::add)
        }
        return found
    }

    /** Feature [fid] of [layer], also one the layer's filter leaves off the map; null when it has gone. */
    suspend fun find(layer: String, fid: Long): JsonObject? {
        val collection = data.collections[layer]
        featureOf(collection, fid)?.let { return it }
        if (hiddenIn(collection) == 0) return null
        val params = buildJsonObject {
            put("layer", layer)
            put("srs", Crs.LONGITUDE_LATITUDE)
            putJsonArray("fids") { add(fid) }
        }
        val read = invoke(Workspace.FEATURES, params) as? Outcome.Done ?: return null
        return featureOf(read.output as? JsonObject, fid)?.also { data.apart = layer to fid to it }
    }

    /** The name after the last of [layer]'s in [field], D001 and on: also after those its filter leaves out, or the new point would take one of theirs. */
    suspend fun nextName(layer: String, field: String): String {
        val collection = data.collections[layer]
        if (hiddenIn(collection) > 0) {
            val named = invoke(Workspace.NEXT_NAME, buildJsonObject { put("layer", layer); put("field", field) })
            ((named as? Outcome.Done)?.output as? JsonObject)?.text("name")?.let { return it }
        }
        val features = (collection?.get("features") as? JsonArray).orEmpty()
        return PointNumbers.next(features.map { f -> (((f as? JsonObject)?.get("properties") as? JsonObject)?.get(field) as? JsonPrimitive)?.contentOrNull })
    }

    /**
     * The layers read again after a step: one that did not change since it was read (its revision) only says so, and what
     * is held of it stays.
     */
    suspend fun reload() {
        val before = data.collections
        val loaded = LinkedHashMap<String, JsonObject>()
        val big = HashSet<String>()
        for (name in data.layers.mapNotNull { it.name() }) {
            // In longitude and latitude, as the map wants, whatever CRS the layer is in.
            val params = buildJsonObject {
                put("layer", name)
                put("srs", Crs.LONGITUDE_LATITUDE)
                put("filtered", true)
                before[name]?.text("revision")?.let { put("revision", it) }
            }
            when (val read = invoke(Workspace.FEATURES, params)) {
                is Outcome.Done -> loaded[name] = Workspace.current(before[name], read.output.jsonObject)
                // Said on its row in the layer list, not at every step.
                is Outcome.Failed -> {
                    if (read.code == Workspace.TOO_BIG) big.add(name) else data.failure = texts.of(read)
                }
                else -> data.failure = texts.of(read)
            }
        }
        team.editors = if (team.editorsShown && team.linked) loadEditors(loaded.keys) else emptyMap()
        team.conflicts = if (team.linked) loadConflicts() else emptyMap()
        data.collections = heldNow(data.collections, loaded)
        data.tooBig = big
        // The one whose form is open may be one the filter leaves out now, or changed since it was read.
        data.apart = null
        form.selected?.let { (layer, fid) -> find(layer, fid) }
        data.history = history()
    }

    /** The project as project.current describes it: its id, layers and basemaps, and which layers are in a projected CRS. */
    suspend fun show(about: JsonObject) {
        data.id = (about["id"] as? JsonPrimitive)?.contentOrNull
        team.linked = about["linked"] == JsonPrimitive(true)
        team.online = about["online"] == JsonPrimitive(true)
        team.exportable = !team.online || about["exportable"] == JsonPrimitive(true)
        team.editorsShown = data.id?.let(editorsShown) ?: false
        team.sharing = team.linked && data.id?.let(sharingPosition) == true
        data.layers = about["layers"]?.jsonArray.orEmpty().map { it.jsonObject }
        data.groups = about["groups"]?.jsonArray.orEmpty().map { it.jsonObject }
        // What an earlier version kept in the settings goes into the project first, so that no other map flashes up.
        val id = about.text("id")
        val latest = id?.let { adopt(it) } ?: about
        data.basemaps = listedBasemaps(latest)
        data.tree = listedTree(latest)
        data.rasters = listedRasters(about)
        val kinds = HashMap<String, String>()
        for (l in data.layers) {
            val name = l.name() ?: continue
            val srs = l.text("srs") ?: continue
            if (Crs.same(srs, Crs.LONGITUDE_LATITUDE)) continue
            val described = invoke(Workspace.CRS_DESCRIBE, buildJsonObject { put("srs", srs) }) as? Outcome.Done
            if (described?.output?.jsonObject?.text("projected") == "true") kinds[name] = srs
        }
        data.projected = kinds
        reload()
    }

    /** Changes the project's basemaps by [action]; only they are read again. */
    suspend fun basemaps(action: String, params: JsonObject) {
        when (val done = invoke(action, params)) {
            is Outcome.Done -> {
                data.basemaps = listedBasemaps(done.output.jsonObject)
                data.tree = listedTree(done.output.jsonObject)
            }
            else -> data.failure = texts.of(done)
        }
    }

    /** Makes a layer by [action], then shows the project with it: the project as it is now, or null, said why. */
    suspend fun make(action: String, params: JsonObject): JsonObject? = when (val made = invoke(action, params)) {
        is Outcome.Done -> made.output.jsonObject.also { show(it) }
        else -> null.also { data.failure = texts.of(made) }
    }

    /** A position as a point in [layer]'s own CRS, converted when it is in another; null with the failure said. */
    private suspend fun inLayer(layer: String, position: Position): JsonObject? {
        val own = data.layers.firstOrNull { it.name() == layer }?.text("srs")
        if (own == null || Crs.same(own, position.srs)) return point(position.x to position.y)
        val moved = convert(position.srs, own, position.x, position.y)
        if (moved == null) data.failure = words.outside
        return moved?.let(::point)
    }

    /** Runs an action, then shows what it did; a failure is said in a dialog. */
    suspend fun act(action: String, params: JsonObject): Boolean {
        val outcome = invoke(action, params)
        if (outcome !is Outcome.Done) data.failure = texts.of(outcome)
        reload()
        return outcome is Outcome.Done
    }

    /** A change starts editing its layer first, the QGIS way. */
    suspend fun startEditing(name: String): Boolean =
        data.collections[name].flag("editing") || act(Editing.START, buildJsonObject { put("layer", name) })

    /** What feature.add takes: the layer, the geometry in its CRS, the values and, if any, the attachments. */
    private fun featureParams(layer: String, geometry: JsonObject, values: JsonObject, attachments: List<JsonObject>?) = buildJsonObject {
        put("layer", layer)
        put("geometry", geometry)
        put("properties", values)
        if (!attachments.isNullOrEmpty()) put("attachments", JsonArray(attachments))
    }

    /** After adding, the snackbar names the layer and offers to change it: the quick way back from the wrong one. */
    fun add(layer: String, values: JsonObject, at: Position, attachments: List<JsonObject>? = null) = once {
        if (!startEditing(layer)) return@once
        val geometry = inLayer(layer, at) ?: return@once
        val added = invoke(Editing.ADD, featureParams(layer, geometry, values, attachments))
        reload()
        if (added !is Outcome.Done) {
            data.failure = texts.of(added)
            return@once
        }
        val fid = (added.output.jsonObject["fid"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return@once
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            // One the layer's filter leaves out does not show: said, or it would seem lost.
            val said = if (isFilteredOut(data.collections[layer], fid)) words.addedHidden else words.added
            val answer = snackbar.showSnackbar(said.format(layer), actionLabel = words.changeLayer, duration = SnackbarDuration.Long)
            if (answer == SnackbarResult.ActionPerformed) form.moving = layer to fid
        }
    }

    /** [given] and what the form fills in besides for a new feature of [layer] ([FieldRule]) that is to be at [geometry], in degrees. */
    suspend fun startValues(layer: String, geometry: JsonObject?, given: JsonObject): JsonObject {
        if (formFields(data.collections[layer]).none { it.rule?.default != null }) return given
        val made = invoke(
            FormActions.DEFAULTS,
            buildJsonObject {
                put("layer", layer)
                put("values", given)
                geometry?.let { put("geometry", it) }
                put("srs", Crs.LONGITUDE_LATITUDE)
            },
        )
        return JsonObject(((made as? Outcome.Done)?.output?.jsonObject?.get("values") as? JsonObject).orEmpty() + given)
    }

    /** What of a feature of [layer] with [values] is not as its fields ask: feature [fid], or a new one, at [geometry] in CRS [srs], or where it is. */
    suspend fun breaks(layer: String, fid: Long?, values: JsonObject, geometry: JsonObject?, srs: String): List<RuleBreak> {
        val looked = invoke(
            FormActions.CHECK,
            buildJsonObject {
                put("layer", layer)
                fid?.let { put("fid", it) }
                put("values", values)
                geometry?.let { put("geometry", it) }
                put("srs", srs)
            },
        )
        return (looked as? Outcome.Done)?.output?.jsonObject?.let(::ruleBreaks).orEmpty()
    }

    /** The drawn vertices in the layer's CRS, as GeoJSON; null (and said) when they don't convert. */
    private suspend fun shapeInLayer(d: Drawing): JsonObject? {
        val own = data.layers.firstOrNull { it.name() == d.layer }?.text("srs") ?: Crs.LONGITUDE_LATITUDE
        // Degrees are kept to the seventh decimal; converted ones keep full precision, so a projected layer's vertices come back as they were.
        if (Crs.same(own, Crs.LONGITUDE_LATITUDE)) return shapeGeoJson(d.vertices.map { round7(it.longitude) to round7(it.latitude) }, d.area)
        val degrees = d.vertices.map { it.longitude to it.latitude }
        val moved = invoke(
            Workspace.CRS_TRANSFORM,
            buildJsonObject {
                put("from", Crs.LONGITUDE_LATITUDE)
                put("to", own)
                putJsonArray("xy") { for ((x, y) in degrees) { add(x); add(y) } }
            },
        )
        val xy = ((moved as? Outcome.Done)?.output?.jsonObject?.get("xy") as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }
        if (xy == null || xy.size != degrees.size * 2 || xy.any { it == null || !it.isFinite() }) {
            data.failure = words.outside
            return null
        }
        return shapeGeoJson(xy.chunked(2).map { it[0]!! to it[1]!! }, d.area)
    }

    fun reshape(d: Drawing) = once {
        val fid = d.fid ?: return@once
        // The feature may have gone while it was reshaped (an undone addition, say): then there is nothing to change.
        if (find(d.layer, fid) == null) return@once
        if (!startEditing(d.layer)) return@once
        val geometry = shapeInLayer(d) ?: return@once
        act(Editing.GEOMETRY, buildJsonObject { put("layer", d.layer); put("fid", fid); put("geometry", geometry) })
    }

    fun addShape(d: Drawing, values: JsonObject, attachments: List<JsonObject>? = null, onAdded: () -> Unit = {}) = once {
        if (!startEditing(d.layer)) return@once
        val geometry = shapeInLayer(d) ?: return@once
        val added = invoke(Editing.ADD, featureParams(d.layer, geometry, values, attachments))
        reload()
        if (added !is Outcome.Done) {
            data.failure = texts.of(added)
            return@once
        }
        onAdded()
        val fid = (added.output.jsonObject["fid"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        val hidden = fid != null && isFilteredOut(data.collections[d.layer], fid)
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar((if (hidden) words.addedHidden else words.added).format(d.layer), duration = if (hidden) SnackbarDuration.Long else SnackbarDuration.Short)
        }
    }

    fun move(m: Move) = once {
        if (!startEditing(m.layer) || !startEditing(m.to)) return@once
        if (act(Editing.MOVE, buildJsonObject { put("layer", m.layer); put("fid", m.fid); put("to", m.to) })) {
            scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(words.moved.format(m.to)) }
        }
    }

    /** A move that would drop values asks first; one that keeps them all goes ahead. */
    fun requestMove(layer: String, fid: Long, to: String) = scope.launch {
        val feature = find(layer, fid) ?: return@launch
        // A value goes along when the other layer has a field of that name that takes it (its type, its range, its options), as the move itself decides.
        val takes = formFields(data.collections[to]).associate { it.name to it.field() }
        val lost = lostTo(takes, layer, feature)
        val m = Move(layer, fid, to, lost, staying(layer, fid))
        if (lost.isEmpty() && m.staying == 0) move(m) else form.dropping = m
    }

    // The fields of [feature] of [layer] whose values layer fields [takes] do not have a place for; a record number is no value of the user's.
    private fun lostTo(takes: Map<String, Field>, layer: String, feature: JsonObject?): List<String> {
        val numbers = formFields(data.collections[layer]).filter { it.number }.map { it.name }.toSet()
        return (feature?.get("properties") as? JsonObject).orEmpty().filter { (name, value) -> value !is JsonNull && name !in numbers && takes[name]?.accepts(value) != true }.keys.toList()
    }

    // The records under a feature stay where they are when it goes to another layer (ADR 0026).
    private suspend fun staying(layer: String, fid: Long): Int = records(layer, fid).sumOf { it.rows.size }

    /** A new layer like the point's own, so the point keeps every value, then the move into it. */
    fun moveToNewLayer(name: String, like: String, fid: Long) = once {
        if (make(Workspace.LAYER_CREATE, buildJsonObject { put("name", name); put("like", like) }) == null) return@once
        // Its fields are the point's own, but a value from before that is not in a field's options does not go: ask first.
        val feature = find(like, fid)
        val takes = formFields(data.collections[like]).associate { it.name to it.field() }
        val lost = lostTo(takes, like, feature)
        val staying = staying(like, fid)
        if (lost.isNotEmpty() || staying > 0) {
            form.dropping = Move(like, fid, name, lost, staying)
            return@once
        }
        if (!startEditing(like) || !startEditing(name)) return@once
        if (act(Editing.MOVE, buildJsonObject { put("layer", like); put("fid", fid); put("to", name) })) {
            scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(words.moved.format(name)) }
        }
    }

    fun change(layer: String, fid: Long, values: JsonObject, at: Position?, attachments: List<JsonObject>?) = once {
        if (!startEditing(layer)) return@once
        val shownBefore = !isFilteredOut(data.collections[layer], fid)
        if (at != null) {
            val geometry = inLayer(layer, at) ?: return@once
            if (!act(Editing.GEOMETRY, buildJsonObject { put("layer", layer); put("fid", fid); put("geometry", geometry) })) return@once
        }
        if (values.isNotEmpty() && !act(Editing.VALUES, buildJsonObject { put("layer", layer); put("fid", fid); put("values", values) })) return@once
        if (shownBefore && isFilteredOut(data.collections[layer], fid)) {
            scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(words.changedHidden.format(layer), duration = SnackbarDuration.Long) }
        }
        if (attachments != null) act(Editing.ATTACHMENTS, buildJsonObject { put("layer", layer); put("fid", fid); put("attachments", JsonArray(attachments)) })
    }

    /** Feature [fid] goes, and the records under it with it: one step to undo. */
    fun delete(layer: String, fid: Long) = once {
        val under = records(layer, fid).filter { it.rows.isNotEmpty() }
        if (!startEditing(layer) || under.any { !startEditing(it.name) }) return@once
        if (under.isEmpty()) {
            act(Editing.DELETE, buildJsonObject { put("layer", layer); put("fid", fid) })
        } else {
            act(ChildActions.DELETE, buildJsonObject { put("layer", layer); putJsonArray("fids") { add(fid) } })
        }
    }

    /** The records under feature [fid] of [layer] (ADR 0026), a table each; none for a layer that has no such tables. */
    suspend fun records(layer: String, fid: Long): List<RecordTable> {
        val listed = invoke(ChildActions.LIST, buildJsonObject { put("layer", layer); put("fid", fid) })
        return (listed as? Outcome.Done)?.output?.jsonObject?.let(::recordTables).orEmpty()
    }

    /** Whose record [fid] of [layer] is; null where [layer] holds none, or it says of none. */
    suspend fun owner(layer: String, fid: Long): RecordOwner? =
        ((invoke(ChildActions.OWNERS, buildJsonObject { put("layer", layer) }) as? Outcome.Done)?.output as? JsonObject)?.let(::recordOwners)?.second?.get(fid)

    /** What feature [fid] of [layer] has attached. */
    suspend fun files(layer: String, fid: Long): List<JsonObject>? =
        (((invoke(AttachmentActions.LIST, buildJsonObject { put("layer", layer); put("fid", fid) }) as? Outcome.Done)?.output as? JsonObject)?.get("attachments") as? JsonArray)?.mapNotNull { it as? JsonObject }

    /** A record with [values] and [attachments] in [table], for feature [fid] of [layer]. */
    fun addRecord(layer: String, fid: Long, table: String, values: JsonObject, attachments: List<JsonObject>) = once {
        if (!startEditing(layer) || !startEditing(table)) return@once
        act(ChildActions.ADD, buildJsonObject { put("layer", layer); put("fid", fid); put("table", table); put("values", values); if (attachments.isNotEmpty()) put("attachments", JsonArray(attachments)) })
    }

    /** A table [name] of records of a [kind] under [layer]. */
    fun makeRecords(layer: String, name: String, kind: String, language: String) = once {
        make(ChildActions.CREATE, buildJsonObject { put("layer", layer); put("name", name); put("kind", kind); put("language", language) })
    }

    /**
     * Writes what was just saved into the files of the user's that layers are of (ADR 0005): what came of it, in words,
     * and whether all is well; null when no layer is of a file, or nothing in one changed.
     */
    suspend fun writeOriginals(): Pair<String, Boolean>? {
        if (data.layers.none { OriginalInfo.of(it) != null }) return null
        val done = invoke(OriginalActions.WRITE, buildJsonObject { put("language", words.language) })
        reload()
        return if (done is Outcome.Done) words.written(done.output.jsonObject) else texts.of(done) to false
    }

    fun save() = once {
        if (!act(Editing.SAVE_ALL, NONE)) return@once
        writeOriginals()?.let { (said, all) ->
            snackbar.currentSnackbarData?.dismiss()
            scope.launch { if (all) snackbar.showSnackbar(said, duration = SnackbarDuration.Long) else data.failure = said }
            return@once
        }
        // An online project's edits go to the team at once (ADR 0018): what reaches it no longer stays on the phone.
        if (team.online) {
            team.afterSave = true
            team.comingIn = true
        } else {
            scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(words.saved) }
        }
    }
}

private val NONE = JsonObject(emptyMap())

private fun JsonObject?.flag(name: String): Boolean = (this?.get(name) as? JsonPrimitive)?.booleanOrNull == true

private fun JsonObject.name(): String? = text("name")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

// GNSS and the map are WGS84, taken as CGCS2000 (ADR 0015).
internal fun point(at: Pair<Double, Double>): JsonObject = buildJsonObject {
    put("type", "Point")
    putJsonArray("coordinates") { add(at.first); add(at.second) }
}
