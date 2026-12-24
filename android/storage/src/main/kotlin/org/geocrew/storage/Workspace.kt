package org.geocrew.storage

import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.Capabilities
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.geology.RockPatterns
import org.geocrew.core.project.FieldRule
import org.geocrew.core.project.Filters
import org.geocrew.core.project.Functions
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.Templates
import org.geocrew.core.sync.Workspace as Rules

/**
 * The project the app has open, with the actions that list, create, open and
 * close projects and make their layers (ADR 0010). The open project's layers are edited through
 * [editing]; a project closes only when none of its layers is being edited.
 * A layer that would take more than [room] bytes of memory to read is not
 * read ([TOO_BIG]): a third of what the app may use, for the map takes as
 * much again to draw it.
 */
class Workspace(private val projects: Projects, private val room: Long = Runtime.getRuntime().maxMemory() / 3) {
    /** The picture of online project [name]'s map for its card, as JPEG bytes; null when it keeps none (ADR 0018). */
    fun cardPicture(name: String): ByteArray? = projects.cardPicture(name)

    /** [jpeg], a picture of online project [name]'s map as it was left, kept sealed for its card; the file goes. */
    fun keepCardPicture(name: String, jpeg: File) = projects.keepCardPicture(name, jpeg)

    /** The open project, if any. Read it inside an action, while no other runs. */
    var current: Project? = null
        private set

    /**
     * Whether the team lets this member do [permission] (edit_rows or delete_rows) on none of the rows of [project]'s
     * layer [layer] (its id): set by the sync actions from what the last sync found the team allows (protocol v1 4.2),
     * so an edit is refused here before the server refuses it. Asked at each edit: what the team allows can change
     * while a layer is being edited.
     */
    var denies: (project: Project, layer: String, permission: String) -> Boolean = { _, _, _ -> false }

    /**
     * The fids of the rows of [project]'s layer [layer] (its id) that the team lets this member not edit, being others'
     * (edit_rows own, protocol v1 4.2): set by the sync actions too, for a change of many at once to leave them out,
     * where one by one the server would send each back.
     */
    var notMine: (project: Project, layer: String) -> Set<Long> = { _, _ -> emptySet() }

    // One undo history for the whole project, as its save covers every layer.
    // Features move between layers of different CRSs through PROJ.
    val editing = Editing(sharedScope = PROJECT_SCOPE, reproject = { g, from, to -> Crs.transform(listOf(g), from, to).single() }) { layer ->
        val project = checkNotNull(current) { "no project is open" }
        val target = project.target(layer)
        val id = project.layers.firstOrNull { it.name == layer }?.id
        if (id == null) target else target.copy(
            store = AsTeamAllows(target.store) { permission -> denies(project, id, permission) },
            // A copy would be this member's own, to keep: of an online project's features, only those that may be kept (ADR 0018).
            mayCopy = { fids -> !isOnline(project.name) || project.notKept(layer)?.let { kept -> fids.none { it in kept } } == true },
        )
    }

    // A layer's store that takes only the edits the team allows, as it allows them when each is made: adding and changing
    // by edit_rows, deleting by delete_rows.
    private class AsTeamAllows(private val store: LayerStore, private val denied: (String) -> Boolean) : LayerStore by store {
        override val capabilities: Capabilities
            get() = store.capabilities.let { c ->
                val edits = !denied(Rules.EDIT_ROWS)
                c.copy(add = c.add && edits, update = c.update && edits, delete = c.delete && !denied(Rules.DELETE_ROWS))
            }
    }

    /** Each project's name with the id it was made with; the open one's from the open project. */
    internal fun projectIds(): Map<String, String> = projects.list().mapNotNull { name ->
        (current?.takeIf { it.name == name }?.id ?: projects.idOf(name))?.let { name to it }
    }.toMap()

    /** Does [block] with what of [project] may be handed out: all of it, or of a team's online project a copy without what may not leave the app (ADR 0018, 0019). */
    internal fun <T> handedOut(project: Project, block: (Project) -> T): T = if (isOnline(project.name)) projects.copied(project, {}, files = false, block = block) else block(project)

    /** As [handedOut], of [layers] alone (their names): of the others nothing goes, not even that there are any. */
    internal fun <T> handedOut(project: Project, layers: Set<String>, block: (Project) -> T): T =
        if (project.layers.all { it.name in layers }) handedOut(project, block) else projects.copied(project, { it.onlyLayers(layers) }, files = false, block = block)

    /** A new folder to put together in what goes out of [project], out of sight and swept when the app starts, should this be cut short ([Projects.putAwayLeftovers]). */
    internal fun workplace(project: Project): File = projects.workplace(project)

    /** Draws layer [layer] of [project] in [style], as [Project.setStyle] takes it, here and, for a linked project, with the team (protocol v1 7.1). */
    internal fun style(project: Project, layer: String, style: JsonObject) {
        project.setStyle(layer, style)
        project.layers.firstOrNull { it.name == layer }?.id?.let { id -> project.records { Outbox.recordLayer(it, id, Outbox.STYLE, project.styles[id] ?: JsonNull) } }
    }

    /** The id project [name] was given when made, which stays when it is renamed or moved; null when there is no such project, or it cannot be read. */
    fun projectId(name: String): String? = current?.takeIf { it.name == name }?.id ?: projects.idOf(name)

    /** Whether project [name] is a team's online project (ADR 0018), whose data does not leave the app. */
    fun isOnline(name: String): Boolean = projects.isOnline(name)

    /** Whether the open project [name] may be exported: one kept on the phone, or a team's whose rules allow some of it out (4.9). */
    fun exportable(name: String): Boolean =
        !projects.isOnline(name) || current?.takeIf { it.name == name }?.data(Keeping::policy)?.export == true

    /** Of the open project [name]'s layer [layer], the rows an export leaves out as this member may not take them (4.9): none of a project kept on the phone; null when nothing of the layer may be taken. */
    fun notTaken(name: String, layer: String): Set<Long>? {
        if (!projects.isOnline(name)) return emptySet()
        return current?.takeIf { it.name == name && exportable(name) }?.notKept(layer)
    }

    /**
     * The open project moved [online] into the app's own files or out of them
     * (ADR 0018), and opened again: the undo histories that ended, or null
     * while edits are unsaved, for the next time.
     */
    internal fun moveCurrent(online: Boolean): List<String>? {
        val project = current ?: return null
        if (unsaved() != null) return null
        val ended = stopEditing()
        current = null
        current = projects.move(project, online)
        return ended
    }

    /** The open online project deleted with all it kept (ADR 0018); the undo histories that ended. */
    internal fun deleteCurrent(): List<String> {
        val project = checkNotNull(current) { "no project is open" }
        val ended = stopEditing()
        current = null
        projects.delete(project)
        return ended
    }

    /** The project actions and the editing actions, for the registry. */
    val actions: List<Action> = listOf(
        WorkspaceAction(
            LIST, "List projects",
            "The projects in the GeoCrew folder, latest change first, with their layers, features, size and age; online ones " +
                "(a team's whose members keep nothing on the phone, ADR 0018) say so and tell nothing more",
            Risk.VIEW, NO_PARAMS, "{}",
        ) {
            // Online projects the app left open when it last stopped are put away first.
            projects.putAwayLeftovers(except = current?.name)
            val listed = projects.list().map { it to projects.modified(it) }.sortedByDescending { it.second }
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("projects") {
                        for ((name, modified) in listed) {
                            // An online project closed tells what its card kept, if it keeps rows (ADR 0018, 2026-11-29).
                            val card = if (projects.isOnline(name)) projects.card(name) else null
                            val summary = card ?: projects.summary(name)
                            addJsonObject {
                                put("name", name)
                                put("modified", modified)
                                if (projects.isOnline(name)) put("online", true)
                                if (card != null) put("kept", true)
                                if (summary != null) {
                                    put("layers", summary.layers)
                                    put("features", summary.features)
                                    put("points", summary.points)
                                    put("lines", summary.lines)
                                    put("areas", summary.areas)
                                    put("bytes", summary.bytes)
                                    summary.created?.let { put("created", it) }
                                }
                            }
                        }
                    }
                },
            )
        },
        WorkspaceAction(
            CREATE, "Create project", "Makes a project with the built-in layers, named in the language given (zh or en), and opens it",
            Risk.EDIT, CREATE_PARAMS, """{"name": "测区一号", "language": "zh"}""",
        ) { p ->
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            switchTo { projects.create(p.name(), language = language) }
        },
        WorkspaceAction(OPEN, "Open project", "Opens a project, closing the one that is open", Risk.VIEW, NAME_PARAMS, """{"name": "测区一号"}""") { p ->
            try {
                switchTo { projects.open(p.name()) }
            } catch (e: DamagedProject) {
                ActionResult.Failed(DAMAGED, e.message ?: "the project file is damaged")
            }
        },
        WorkspaceAction(CURRENT, "Current project", "The open project and its layers; an empty object when none is open", Risk.VIEW, NO_PARAMS, "{}") {
            ActionResult.Done(current?.let(::about) ?: JsonObject(emptyMap()))
        },
        WorkspaceAction(
            FEATURES, "Layer features",
            "A layer of the open project as GeoJSON, as edited, with its fields and whether it is being edited; " +
                "geometries in the layer's CRS, or in srs when given (as the map wants EPSG:4490); filtered true gives only what the layer's filter " +
                "lets through, with filter, how many it leaves out as hidden, and filter_broken when the layer cannot use it and everything is given; " +
                "for a layer drawn by rules (layer.style) each feature has rule, the place (from 0) of the first it meets, and rules_broken lists those the layer cannot use; " +
                "for one labelled by an expression each has label, what it comes to, and label_broken is true when the layer cannot use it; " +
                "a layer too big for this phone's memory is not read (too_big), unless filtered gives few enough of it; with fids only those features, whatever the filter; with leaving true, " +
                "of a team's online project only what this member may take out of the app, stays saying how many are left out (online_project when that is the whole layer). revision stands for the features given: given back as revision with the " +
                "same srs and filtered, the answer is unchanged and has no features while they would be the same",
            Risk.VIEW, FEATURES_PARAMS, """{"layer": "野外点", "srs": "EPSG:4490"}""",
        ) { p ->
            val layer = p.getValue("layer").jsonPrimitive.content
            val project = checkNotNull(current) { "no project is open" }
            val store = project.target(layer).store
            val wanted = (p["srs"] as? JsonPrimitive)?.contentOrNull
            val filtered = p.flag("filtered") == true
            // For a file that leaves the app: teammates' features stay, as they do from an export (ADR 0018, 0019).
            val stay = if (p.flag("leaving") == true && isOnline(project.name)) {
                project.notKept(layer) ?: return@WorkspaceAction ActionResult.Failed(ONLINE_PROJECT, "$layer does not leave the app")
            } else {
                emptySet()
            }
            val revision = revision(project, layer, wanted, filtered)
            // What is asked of a layer however its features stand.
            fun JsonObjectBuilder.state() {
                put("revision", revision)
                putJsonArray("fields") { fieldsJson(project, layer, store.fields).forEach(::add) }
                put("editing", layer in editing.layersBeingEdited)
                put("modified", editing.isModified(layer))
                put("projectModified", editing.layersBeingEdited.any(editing::isModified))
            }
            if ((p["revision"] as? JsonPrimitive)?.contentOrNull == revision) {
                return@WorkspaceAction ActionResult.Done(
                    buildJsonObject {
                        put("unchanged", true)
                        state()
                    },
                )
            }
            // Some by their fids: each read by itself, whatever the filter and however big the layer.
            val asked = (p["fids"] as? JsonArray)?.map { it.jsonPrimitive.content.toDouble().toLong() }?.distinct()
            // An import has no limit: a layer the phone cannot hold would end the app each time its project opens.
            if (asked == null && tooBig(project, layer, filtered)) return@WorkspaceAction ActionResult.Failed(TOO_BIG, "$layer is too big for this phone's memory")
            // With nothing unsaved, an edited layer is as it is saved.
            val edited = editing.isModified(layer)
            // What the map and the attribute table show: the filter picks from the saved table, and from the edits as they stand.
            val shown = if (filtered && asked == null) LayerFilters.shown(project, layer, editing.unsaved(layer)) else null
            val features = shown?.features
                ?: asked?.mapNotNull { fid -> if (edited) editing.feature(layer, fid) else store.feature(fid) }
                ?: (if (edited) editing.features(layer) else null) ?: store.packed()
            val wheres = rulesOf(project.styles[project.layers.first { it.name == layer }.id])
            val ruled = if (wheres.isEmpty()) null else LayerFilters.ruled(project, layer, wheres, editing.unsaved(layer), filtered && asked == null, asked)
            val words = labelExprOf(project.styles[project.layers.first { it.name == layer }.id])
            val worded = words?.let { LayerFilters.worded(project, layer, it, editing.unsaved(layer), filtered && asked == null, asked) }
            val own = project.layers.firstOrNull { it.name == layer }?.srs
            fun listed(features: List<Feature>) = buildJsonArray {
                val moved = if (wanted == null || own == null) features.map { it.geometry } else Crs.transform(features.map { it.geometry }, own, wanted)
                // For the map, one that is nowhere on the earth has no place, as one PROJ cannot bring there.
                val geometries = if (wanted == Crs.LONGITUDE_LATITUDE) moved.map { g -> g?.takeIf(Crs::onEarth) } else moved
                for ((f, geometry) in features.zip(geometries)) {
                    addJsonObject {
                        put("type", "Feature")
                        put("id", f.fid)
                        put("geometry", geometry ?: JsonNull)
                        put("properties", f.properties)
                        ruled?.rules?.get(f.fid)?.let { put("rule", it) }
                        worded?.get(f.fid)?.let { put("label", it) }
                    }
                }
            }
            ActionResult.Done(
                buildJsonObject {
                    put("type", "FeatureCollection")
                    put("srs", if (wanted != null && own != null) wanted else own)
                    if (shown != null) LayerFilters.of(project, layer)?.let { put("filter", it) }
                    if (shown?.broken == true) put("filter_broken", true)
                    if (ruled != null && ruled.broken.isNotEmpty()) putJsonArray("rules_broken") { ruled.broken.forEach { add(it) } }
                    if (words != null && worded == null) put("label_broken", true)
                    put("features", listed(if (stay.isEmpty()) features else features.filter { it.fid !in stay }))
                    if (stay.isNotEmpty()) put("stays", features.count { it.fid in stay })
                    if (shown != null && shown.hidden > 0) put("hidden", shown.hidden)
                    state()
                },
            )
        },
        WorkspaceAction(
            IN_VIEW, "Features in a view",
            "The fids of the features of a layer, as edited, that its filter lets through and that show in view (west, south, east, north in EPSG:4490), in their order, " +
                "to be read a few at a time with layer.features and fids: for a map on paper of a layer too big to read whole",
            Risk.VIEW, IN_VIEW_PARAMS, """{"layer": "野外点", "view": [114.3, 30.6, 114.4, 30.7]}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val own = requireNotNull(project.layers.firstOrNull { it.name == layer }) { "the project has no layer $layer" }
            val view = viewOf(p.getValue("view") as JsonArray)
            fun shown(features: List<Feature>): List<Long> {
                val moved = features.map { it.geometry }.let { if (own.srs == null) it else Crs.transform(it, own.srs, Crs.LONGITUDE_LATITUDE) }
                return features.indices.filter { org.geocrew.core.project.Views.shows(moved[it], view) }.map { features[it].fid }
            }
            val unsaved = editing.unsaved(layer)
            // A filter that cannot be used hides nothing, as on the screen: then, and with edits not saved, the features themselves are looked at.
            val fids = if (unsaved != null || (LayerFilters.of(project, layer) != null && LayerFilters.usable(project, layer) == null)) shown(LayerFilters.shown(project, layer, unsaved).features) else fidsInView(project, own, view).sorted()
            ActionResult.Done(buildJsonObject { putJsonArray("fids") { fids.forEach { add(it) } } })
        },
        WorkspaceAction(
            EXPORT, "Export project",
            "Writes the open project's saved data, or one layer of it, to a new file in the export folder: GeoPackage (gpkg-photos has the photos and other files in it, and says how many the phone has not got, files_missing, or are too big, files_too_big), Shapefile (zip; shp-gbk has its text in GBK, " +
                "and says how many text values GBK cannot hold, which lose those characters: unencodable, with up to 3 unencodable_examples; both say how many are longer than the 254 bytes a Shapefile takes and lose their end: cut_short), " +
                "KML, KMZ with the photos, GeoJSON, CSV, Excel, GPX (points and lines) or DXF; a project's layers in a format of one layer go in a zip. " +
                "With one_file, a project's DXF is one drawing instead, a layer in it for each of the project's, in the CRS srs: that is needed when " +
                "the layers' differ (several_crs), and CAD wants a projected one; it says how many features cannot be brought into it (not_in_crs). A DXF has the edges of areas as lines too, and one_file the points' names in layers of their own (_名称 or _names after the layer's); it leaves out features that have no position, and says how many (no_position). " +
                "language (zh or en) names the coordinate columns of CSV and Excel. Only what each layer's filter lets through goes; " +
                "with view (west, south, east, north in EPSG:4490) only what shows in that part of the map, with fids (of layer) only those; " +
                "nothing left fails with nothing_to_export, and a filter that cannot be used with bad_filter",
            Risk.SEND, EXPORT_PARAMS, """{"format": "kml"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            unsaved()?.let { return@WorkspaceAction it }
            val format = ExportFormat.of(p.getValue("format").jsonPrimitive.content)
            val layer = (p["layer"] as? JsonPrimitive)?.contentOrNull
            // A team's project kept in the app gives out only what may stay after the team (protocol v1 4.9, ADR 0019); one with
            // no such rules, or without export_data, nothing: not to the user, nor the AI or a plugin (ADR 0018).
            if (projects.isOnline(project.name)) {
                val rules = project.data(Keeping::policy)
                val kept = layer?.let { name -> project.layers.firstOrNull { it.name == name }?.let { rules?.level(it.id, System.currentTimeMillis(), leaving = true) } }
                if (rules == null || !rules.export || kept == org.geocrew.core.sync.Level.NONE) {
                    return@WorkspaceAction ActionResult.Failed(ONLINE_PROJECT, "this team's data does not leave the app")
                }
            }
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val layers = if (layer == null) project.layers else listOf(requireNotNull(project.layers.firstOrNull { it.name == layer }) { "the project has no layer $layer" })
            val view = (p["view"] as? JsonArray)?.let(::viewOf)
            val picked = (p["fids"] as? JsonArray)?.let { f ->
                require(layer != null) { "fids are of one layer: give layer" }
                f.mapTo(HashSet()) { it.jsonPrimitive.content.toDouble().toLong() }
            }
            // Cut down to what goes: through a copy, so every format gets the same; null when all of it goes.
            val wanted = try {
                ExportParts.of(project, layers, view, picked)
            } catch (e: BadFilter) {
                return@WorkspaceAction ActionResult.Failed(BAD_FILTER, e.message ?: "bad filter")
            }
            if (wanted != null && wanted.values.all(Set<Long>::isEmpty)) return@WorkspaceAction ActionResult.Failed(NOTHING_TO_EXPORT, "no feature is left to export")
            // GDAL makes nothing of a GeoPackage without layers, as a new project is.
            if (format != ExportFormat.GPKG && project.layers.isEmpty()) return@WorkspaceAction ActionResult.Failed("empty", "the project has no layers")
            if (format == ExportFormat.GPX && layers.none(Gpx(project)::holds)) {
                return@WorkspaceAction ActionResult.Failed(GPX_SHAPES, "GPX holds points and lines only")
            }
            val oneFile = (p["one_file"] as? JsonPrimitive)?.booleanOrNull == true
            require(!oneFile || format == ExportFormat.DXF && layer == null) { "one_file is for a whole project as DXF" }
            val srs = (p["srs"] as? JsonPrimitive)?.contentOrNull ?: layers.mapNotNull { it.srs }.distinctBy { it.lowercase() }.let { all ->
                if (oneFile && all.size > 1) return@WorkspaceAction ActionResult.Failed(SEVERAL_CRS, "the layers are in ${all.joinToString()}: give srs")
                all.firstOrNull() ?: Crs.LONGITUDE_LATITUDE
            }
            // One drawing counts what it leaves out itself; one a layer goes without the features that have no position.
            val (keep, placeless) = if (format == ExportFormat.DXF && !oneFile) ExportParts.placed(project, layers, wanted) else ExportParts.Placed(wanted, 0)
            if (placeless > 0 && keep.orEmpty().values.all(Set<Long>::isEmpty)) return@WorkspaceAction ActionResult.Failed(NO_POSITION, "no feature has a position to draw")
            val exports = Exports(projects.exports)
            var drawing: Exports.OneDxf? = null
            // In GBK, the text it cannot hold is left out of the file: said, so the user knows.
            var lost: Exports.Unencodable? = null
            var cutShort: Int? = null
            val write = { p: Project ->
                if (format == ExportFormat.SHP || format == ExportFormat.SHP_GBK) cutShort = exports.cutShort(p, layer, gbk = format == ExportFormat.SHP_GBK)
                if (format == ExportFormat.SHP_GBK) lost = exports.unencodable(p, layer)
                if (oneFile) exports.oneDxf(p, srs, language).also { drawing = it }.file else exports.export(p, format, layer, language)
            }
            val cut = { c: Project -> if (keep != null) c.keepOnly(keep) }
            val file = try {
                if (keep == null && !projects.isOnline(project.name)) write(project) else projects.copied(project, cut, files = format == ExportFormat.KMZ || format == ExportFormat.GPKG_PHOTOS, block = write)
            } catch (e: Exports.NothingDrawn) {
                return@WorkspaceAction ActionResult.Failed(if (e.lost > 0) NONE_IN_CRS else NO_POSITION, e.message ?: "nothing to draw")
            }
            ActionResult.Done(
                buildJsonObject {
                    put("path", file.path)
                    drawing?.let { d ->
                        put("not_in_crs", d.lost)
                        put("no_position", d.placeless)
                    }
                    if (placeless > 0) put("no_position", placeless)
                    lost?.let { l ->
                        put("unencodable", l.count)
                        putJsonArray("unencodable_examples") { l.examples.forEach { add(it) } }
                    }
                    cutShort?.let { put("cut_short", it) }
                    exports.unpacked?.let { u ->
                        put("files_missing", u.missing)
                        put("files_too_big", u.tooBig)
                    }
                },
            )
        },
        WorkspaceAction(
            FIELD_ADD, "Add field", "Adds a field to a layer of the open project; no layer may have unsaved edits",
            Risk.EDIT, FIELD_PARAMS, """{"layer": "野外点", "name": "水位埋深", "type": "real"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val name = p.getValue("name").jsonPrimitive.content.trim()
            val type = FieldType.of(p.getValue("type").jsonPrimitive.content)
            unsaved()?.let { return@WorkspaceAction it }
            val existing = project.target(layer).store.fields.map { it.name }
            require(name.isNotEmpty() && name.length <= ProjectFormat.MAX_NAME) { "a field name has 1 to ${ProjectFormat.MAX_NAME} characters" }
            require(existing.none { it.equals(name, ignoreCase = true) } && RESERVED.none { it.equals(name, ignoreCase = true) }) {
                "the layer already has a field $name"
            }
            val ended = changeFields(project, layer) { project.addField(layer, name, type) }
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", name) }, endsUndo = ended)
        },
        WorkspaceAction(
            FIELD_RENAME, "Rename field",
            "Renames a field of a layer of the open project; its values stay, and the layer's style, label and filter follow it; " +
                "filters_unsure names the layer when its filter may use the field without double quotes, left as it was. No layer may have unsaved edits",
            Risk.EDIT, FIELD_RENAME_PARAMS, """{"layer": "野外点", "field": "描述", "to": "备注"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            val to = p.getValue("to").jsonPrimitive.content.trim()
            (unsaved() ?: left(project, layer))?.let { return@WorkspaceAction it }
            shared(project, layer, field)?.let { return@WorkspaceAction it }
            project.checkFieldRename(layer, field, to)
            var unsure = false
            val ended = restyling(project, layer) { changeFields(project, layer) { unsure = project.renameField(layer, field, to) } }
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", to); filters(if (unsure) listOf(layer) else emptyList(), emptyList()) }, endsUndo = ended)
        },
        WorkspaceAction(
            FIELD_DELETE, "Delete field",
            "Deletes a field of a layer of the open project with every value in it; it cannot be undone. A filter of the layer that uses " +
                "the field is cleared, and filters_cleared then names the layer. No layer may have unsaved edits",
            Risk.DELETE, FIELD_DELETE_PARAMS, """{"layer": "野外点", "field": "备注"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            (unsaved() ?: left(project, layer))?.let { return@WorkspaceAction it }
            shared(project, layer, field)?.let { return@WorkspaceAction it }
            project.checkFieldDelete(layer, field)
            var cleared = false
            val ended = restyling(project, layer) { changeFields(project, layer) { cleared = project.deleteField(layer, field) } }
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", field); filters(emptyList(), if (cleared) listOf(layer) else emptyList()) }, endsUndo = ended)
        },
        WorkspaceAction(
            FIELD_VALUES, "Field values",
            "The values a field of a layer of the open project has, each once with how many features have it (count), as edited, whatever " +
                "the layer's filter: the commonest first, at most $MOST_VALUES; distinct is how many there are in all. Blank ones are left out",
            Risk.VIEW, FIELD_DELETE_PARAMS, """{"layer": "野外点", "field": "岩性"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val name = p.getValue("field").jsonPrimitive.content
            val field = project.target(layer).store.fields.firstOrNull { it.name == name } ?: throw IllegalArgumentException("$layer has no field $name")
            // Only edits not saved take reading the layer, and one too big for that is counted as it is saved.
            val edited = if (editing.isModified(layer) && project.size(layer).memory <= room) editing.features(layer) else null
            val found = if (edited != null) fieldValuesOf(edited, field) else fieldValuesOf(project, layer, name)
            ActionResult.Done(
                buildJsonObject {
                    put("layer", layer)
                    put("field", name)
                    putJsonArray("values") { for ((value, n) in found.counted) add(buildJsonObject { put("value", value); put("count", n) }) }
                    put("distinct", found.distinct)
                },
            )
        },
        WorkspaceAction(
            NEXT_NAME, "Next name",
            "The name a new feature of a layer of the open project takes after the last in a text field: D and the number after the highest " +
                "there (D001 when there is none), as edited, whatever the layer's filter",
            Risk.VIEW, FIELD_DELETE_PARAMS, """{"layer": "野外点", "field": "点名"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            ActionResult.Done(buildJsonObject { put("name", nextNameOf(project, layer, p.getValue("field").jsonPrimitive.content, editing.unsaved(layer))) })
        },
        WorkspaceAction(
            FIELD_RANGE, "Set field range",
            "Lets a number field of a layer of the open project take only the numbers from min to max, both included; " +
                "with neither, any number. Kept as a GeoPackage range constraint; values already there stay",
            Risk.EDIT, FIELD_RANGE_PARAMS, """{"layer": "野外点", "field": "倾角", "min": 0, "max": 90}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            val min = (p["min"] as? JsonPrimitive)?.doubleOrNull
            val max = (p["max"] as? JsonPrimitive)?.doubleOrNull
            val range = if (min == null && max == null) null else ValueRange(min, max)
            project.setFieldRange(layer, field, range)
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", field); put("range", range?.toJson() ?: JsonNull) })
        },
        WorkspaceAction(
            FIELD_OPTIONS, "Set field options",
            "Lets a text field of a layer of the open project take only one of options, in that order, or nothing; with none, " +
                "any text. Kept as a GeoPackage enum constraint; values already there stay. A field the team has changes with it",
            Risk.EDIT, FIELD_OPTIONS_PARAMS, """{"layer": "野外点", "field": "岩性", "options": ["花岗岩", "灰岩", "砂岩"]}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            val options = p["options"]?.jsonArray?.map { it.jsonPrimitive.content }
            shared(project, layer, field, by = SyncActions.FIELD_OPTIONS)?.let { return@WorkspaceAction it }
            val kept = project.setFieldOptions(layer, field, options)
            ActionResult.Done(
                buildJsonObject {
                    put("layer", layer)
                    put("field", field)
                    put("options", kept?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull)
                },
            )
        },
        WorkspaceAction(
            LAYER_INFO, "Layer info",
            "A layer of the open project: its fields with their types, ranges, options and rules in the form ($FIELD_RULE), how many features it has, as edited (count), and " +
                "with a filter on how many of them it lets through (filtered; filter_broken when it cannot be used); " +
                "too_big when it is too big for this phone's memory, and so not on the map (count and filtered are then of the saved features); " +
                "whether it has edits not saved yet (modified); with extent true also the box around its features as edited " +
                "(west, south, east, north in the layer's CRS; null with no position); source, the file it was imported from, when known. In a " +
                "project shared with a team, unsent marks a layer or field the team's workspace has not taken yet (protocol v1 7.4)",
            Risk.VIEW, LAYER_INFO_PARAMS, """{"layer": "野外点"}""",
        ) { p ->
            val layer = p.getValue("layer").jsonPrimitive.content
            val project = checkNotNull(current) { "no project is open" }
            val store = project.target(layer).store
            val id = project.layers.firstOrNull { it.name == layer }?.id
            val unsent = project.data { ds -> if (Outbox.linked(ds)) SharedSchema.unsent(ds, project) else null }
            val waiting = unsent?.fields?.get(id).orEmpty()
            val ids = if (waiting.isEmpty()) emptyMap() else project.fieldIds(layer)
            ActionResult.Done(
                buildJsonObject {
                    put("name", layer)
                    put("template", project.layers.firstOrNull { it.name == layer }?.template)
                    if (unsent != null && id in unsent.layers) put("unsent", true)
                    putJsonArray("fields") {
                        val fields = store.fields
                        fieldsJson(project, layer, fields).forEachIndexed { i, o -> add(if (ids[fields[i].name] in waiting) JsonObject(o + ("unsent" to JsonPrimitive(true))) else o) }
                    }
                    // Counted by the query: no feature is read but those with edits not saved yet.
                    val big = tooBig(project, layer, filtered = false)
                    if (big && tooBig(project, layer, filtered = true)) put("too_big", true)
                    val unsaved = editing.unsaved(layer)
                    put("count", project.count(layer) + if (unsaved == null) 0 else unsaved.features.size - unsaved.touched.size)
                    try {
                        LayerFilters.count(project, layer, unsaved)?.let { put("filtered", it) }
                    } catch (e: BadFilter) {
                        put("filter_broken", true)
                    }
                    put("modified", editing.isModified(layer))
                    project.source(layer)?.let { put("source", it) }
                    // Only when asked: it reads every feature.
                    if (p.flag("extent") == true && !big) {
                        val box = boxOf((editing.features(layer) ?: store.packed()).map { it.geometry })
                        if (box == null) put("extent", JsonNull) else putJsonArray("extent") { box.forEach { add(it) } }
                    }
                },
            )
        },
        WorkspaceAction(
            LAYER_CREATE, "Create layer",
            "Adds a layer to the open project: like another layer (its fields, geometry type and CRS) or from a template " +
                "(field-point, field-line, field-polygon: a name and a description; track: those and when it started and ended, " +
                "its length in metres; sample: a number, what kind it is, when and how deep it was taken, the tests it is for), its fields named in the language given",
            Risk.EDIT, LAYER_CREATE_PARAMS, """{"name": "野外点", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val like = (p["like"] as? JsonPrimitive)?.contentOrNull
            if (like != null) {
                project.createLayerLike(p.name(), like)
            } else {
                val id = (p["template"] as? JsonPrimitive)?.contentOrNull ?: Templates.FIELD_POINT.id
                val template = requireNotNull(Templates.all.firstOrNull { it.id == id }) { "there is no template $id" }
                val srs = (p["srs"] as? JsonPrimitive)?.contentOrNull
                project.createLayer(p.name(), template, (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en", srs)
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LAYER_COPY, "Copy layer",
            "Adds a copy of a layer to the open project: its fields with their ranges and options, geometry type, CRS and style, " +
                "and every feature with its values but not its attachments, named name (numbered when taken; the layer's name and _copy unless given), " +
                "placed as a new layer is. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "野外点", "name": "野外点 副本"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_copy"
            project.copyLayer(layer, project.freeLayerName(name))
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LAYER_RENAME, "Rename layer", "Renames a layer of the open project; no layer may have unsaved edits",
            Risk.EDIT, RENAME_PARAMS, """{"layer": "野外点", "to": "泉点"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            unsaved()?.let { return@WorkspaceAction it }
            // The file is opened again: every layer stops being edited, with nothing unsaved.
            val ended = stopEditing() + editing.scopeOf(p.getValue("layer").jsonPrimitive.content)
            val to = p.getValue("to").jsonPrimitive.content
            val id = project.layers.firstOrNull { it.name == p.getValue("layer").jsonPrimitive.content }?.id
            project.renameLayer(p.getValue("layer").jsonPrimitive.content, to)
            // A shared layer's name goes to the team as well (protocol v1 7.1).
            id?.let { i -> project.data { Outbox.recordLayer(it, i, Outbox.NAME, JsonPrimitive(to)) } }
            current = reopen(project)
            ActionResult.Done(about(current!!), endsUndo = ended.distinct())
        },
        WorkspaceAction(
            LAYER_DELETE, "Delete layer", "Deletes a layer of the open project with all its features; it cannot be undone. No layer may have unsaved edits",
            Risk.DELETE, LAYER_PARAMS, """{"layer": "泉点"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            (unsaved() ?: left(project, p.getValue("layer").jsonPrimitive.content))?.let { return@WorkspaceAction it }
            shared(project, p.getValue("layer").jsonPrimitive.content, null)?.let { return@WorkspaceAction it }
            deleteLayer(project, p.getValue("layer").jsonPrimitive.content)
        },
        WorkspaceAction(
            LAYER_DISPLAY, "Layer display", "Shows or hides a layer of the open project and sets its opacity (0 to 1); saved in the project at once, not undone",
            Risk.EDIT, DISPLAY_PARAMS, """{"layer": "野外点", "visible": false}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            project.setDisplay(layer = p.getValue("layer").jsonPrimitive.content, visible = p.flag("visible"), opacity = p.number("opacity"))
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LAYER_FILTER, "Layer filter",
            "Sets the filter of a layer of the open project (ADR 0007): one SQLite expression on its fields, true for the features the map, " +
                "the attribute table and an export show, such as \"岩性\" = '灰岩' AND \"深度\" > 10; it may use the functions expression.functions lists (area() > 1000, in_area('工作区')); empty takes it off. It is only how the layer " +
                "shows here: syncing still sends every feature. Saved in the project at once, not undone",
            Risk.EDIT, FILTER_PARAMS, """{"layer": "野外点", "filter": "\"岩性\" = '灰岩'"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            try {
                LayerFilters.set(project, p.getValue("layer").jsonPrimitive.content, p.getValue("filter").jsonPrimitive.content)
            } catch (e: BadCondition) {
                return@WorkspaceAction ActionResult.Failed(e.code, e.message ?: "bad condition")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            FUNCTIONS, "Functions for expressions",
            "The functions an SQL expression (a filter, a rule's where, an extract's condition) may use besides SQLite's operators: each with its group, " +
                "what it gives and an example. Field names go in double quotes, texts in single ones; an empty value gives an empty one",
            Risk.VIEW, NO_PARAMS, "{}",
        ) {
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("functions") {
                        for (f in Functions.ALL) add(buildJsonObject { put("name", f.name); put("group", f.group.name.lowercase()); put("says", f.says); put("example", f.example) })
                    }
                },
            )
        },
        WorkspaceAction(
            LAYER_STYLE, "Layer style",
            "Sets how a layer of the open project is drawn (ADR 0006): one colour (#rrggbb, or #rrggbbaa with its opacity), a point's size and a line's width in dp " +
                "(size 1 to 30, width 0.5 to 20), an area's fill opacity (0 to 1); attitude true draws each point's attitude as a symbol, for a point " +
                "layer with dip direction and dip fields; field with classes ([{value, color, scale}], scale 0.25 to 4 times the size or width) " +
                "colours by value, or with ranges by number; rules ([{where, color, scale, name}], where an SQLite expression on the fields as a filter is, 1 to 50) " +
                "colours each feature by the first rule it meets, the rest in color, refused (bad_condition) when the layer cannot use one; label names the labelling field, drawn label_size dp (8 to 32) in label_color from map zoom label_zoom (0 to 22) on; shape (circle, square, triangle, diamond or cross) is what points are drawn as; line (solid, dash, dot or dash_dot) how lines and the edges of areas run; stroke (a colour, #00000000 for none) goes round points and areas; " +
                "a class, a range or a rule can have its own size, width, shape, line, stroke, pattern and mark in place of the layer's, none for no pattern or mark; pattern fills areas as a rock is drawn (${RockPatterns.ALL.joinToString { it.id }}); " +
                "mark stands along lines: thrust (teeth), normal (ticks), left_slip and right_slip (arrows), unconformity (dots), on their right as drawn or with mark_left on their left; label_expr, an expression as a filter is, words the labels in place of a field (\"点号\" || ' ' || \"岩性\"), " +
                "label_halo is the colour round their letters (#00000000 for none), label_offset [right, down] moves them, in dp (-60 to 60); zoom is the map zoom (0 to 22) the layer shows from, for one too crowded to see zoomed out; what is left out takes its default, an empty style " +
                "goes back to the default. Saved in the project at once, not undone",
            Risk.EDIT, STYLE_PARAMS, """{"layer": "野外点", "style": {"color": "#1e88e5", "size": 8}}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            try {
                style(project, layer, p.getValue("style").jsonObject)
            } catch (e: BadCondition) {
                return@WorkspaceAction ActionResult.Failed(e.code, e.message ?: "bad condition")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            BASEMAP_DISPLAY, "Basemap display", "Shows or hides a basemap under the layers, by its id as project.current lists it (img: Tianditu's imagery, cia: its labels, until they are changed), and sets its opacity",
            Risk.EDIT, BASEMAP_PARAMS, """{"basemap": "img", "opacity": 0.6}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            project.setDisplay(basemap = p.getValue("basemap").jsonPrimitive.content, visible = p.flag("visible"), opacity = p.number("opacity"))
            ActionResult.Done(about(project))
        },
        WorkspaceAction(BOOKMARKS, "Bookmarks", "The open project's saved map views, oldest first", Risk.VIEW, NO_PARAMS, "{}") {
            ActionResult.Done(bookmarksOf(checkNotNull(current) { "no project is open" }))
        },
        WorkspaceAction(
            BOOKMARK_ADD, "Add bookmark", "Saves a map view of the open project by name: its centre in degrees, zoom and bearing; saved at once, not undone",
            Risk.EDIT, BOOKMARK_ADD_PARAMS, """{"name": "一号剖面", "longitude": 114.3, "latitude": 30.6, "zoom": 15}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            project.addBookmark(
                p.getValue("name").jsonPrimitive.content, p.number("longitude")!!, p.number("latitude")!!, p.number("zoom")!!, p.number("bearing") ?: 0.0,
            )
            ActionResult.Done(bookmarksOf(project))
        },
        WorkspaceAction(
            BOOKMARK_DELETE, "Delete bookmark", "Deletes a saved map view of the open project; it cannot be undone",
            Risk.DELETE, BOOKMARK_DELETE_PARAMS, """{"id": 1}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            project.deleteBookmark(p.getValue("id").jsonPrimitive.content.toLong())
            ActionResult.Done(bookmarksOf(project))
        },
        WorkspaceAction(
            LAYER_ORDER, "Layer order", "Puts the open project's layers in the order given, every layer once, the first drawn on top",
            Risk.EDIT, ORDER_PARAMS, """{"layers": ["泉点", "野外点"]}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val before = project.layers.map { it.id }
            project.setOrder(p.getValue("layers").jsonArray.map { it.jsonPrimitive.content })
            sendOrder(project, before)
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            GROUP_CREATE, "Create layer group",
            "Makes a group in the open project's layer list (ADR 0017), on top, with the layers given in it in that order; vector: a vector " +
                "layer, whose points, lines and areas are tables of their own. Groups stay on this phone; saved at once, not undone",
            Risk.EDIT, GROUP_CREATE_PARAMS, """{"name": "水文", "layers": ["泉点", "水井"]}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val before = project.layers.map { it.id }
            project.createGroup(p.name(), p.flag("vector") ?: false, (p["layers"] as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty())
            sendOrder(project, before)
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LAYER_PART, "Add vector layer part",
            "Adds a part to the vector layer of a layer of the open project (ADR 0017): a table for its points, lines or areas with the layer's fields, " +
                "CRS and look (color: #rrggbb, when the layer has no style of its own), named after the vector layer and the kind in the language given. " +
                "A layer in no vector layer yet becomes one: a group named after it. Saved at once, not undone; gives the part's name as part",
            Risk.EDIT, PART_PARAMS, """{"layer": "断层", "geometry": "POINT", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val part = project.createPart(
                p.getValue("layer").jsonPrimitive.content,
                p.getValue("geometry").jsonPrimitive.content,
                (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en",
                (p["color"] as? JsonPrimitive)?.contentOrNull,
            )
            ActionResult.Done(JsonObject(about(project) + ("part" to JsonPrimitive(part.name))))
        },
        WorkspaceAction(
            GROUP_RENAME, "Rename layer group", "Renames a group of the open project's layer list; saved at once",
            Risk.EDIT, GROUP_RENAME_PARAMS, """{"group": "…", "to": "水文地质"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            project.renameGroup(p.getValue("group").jsonPrimitive.content, p.getValue("to").jsonPrimitive.content)
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            GROUP_REMOVE, "Remove layer group", "Takes a group out of the open project's layer list; its layers stay, where it was",
            Risk.EDIT, GROUP_PARAMS, """{"group": "…"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val before = project.layers.map { it.id }
            project.removeGroup(p.getValue("group").jsonPrimitive.content)
            sendOrder(project, before)
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            GROUP_DISPLAY, "Layer group display", "Shows or hides a group of the open project's layer list, and with it its layers; saved at once",
            Risk.EDIT, GROUP_DISPLAY_PARAMS, """{"group": "…", "visible": false}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            project.setGroupDisplay(p.getValue("group").jsonPrimitive.content, p.flag("visible")!!)
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LAYER_MOVE, "Move in layer list",
            "Moves a layer, a raster, a basemap (by its id) or a group (by its id) of the open project's layer list to a place (0 first, drawn on top) at the top or in a group " +
                "(into: the group's id; groups and basemaps always go at the top, and a raster in no vector layer). They are all in one list, tree in project.current, and index counts them all: " +
                "a raster can go over layers, and a layer under one. Saved at once, on this phone only but for the order of the layers",
            Risk.EDIT, MOVE_PARAMS, """{"layer": "泉点", "into": "…", "index": 0}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val before = project.layers.map { it.id }
            project.move(
                layer = (p["layer"] as? JsonPrimitive)?.contentOrNull,
                group = (p["group"] as? JsonPrimitive)?.contentOrNull,
                into = (p["into"] as? JsonPrimitive)?.contentOrNull,
                index = p.getValue("index").jsonPrimitive.content.toInt(),
                raster = (p["raster"] as? JsonPrimitive)?.contentOrNull,
                basemap = (p["basemap"] as? JsonPrimitive)?.contentOrNull,
            )
            sendOrder(project, before)
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CRS_DESCRIBE, "Describe CRS", "What a CRS (EPSG:4549, WKT, a PROJ string) is: its name, id, whether geographic or projected, and unit",
            Risk.VIEW, CRS_PARAMS, """{"srs": "EPSG:4547"}""",
        ) { p ->
            ActionResult.Done(Crs.describe(p.getValue("srs").jsonPrimitive.content))
        },
        WorkspaceAction(
            CRS_SEARCH, "Search CRSs",
            "CRSs PROJ knows whose name or code has every word of text (Chinese words for China's CRSs work: 西安80, 高斯 3 度带, 38带), " +
                "of the kinds asked for (geographic and projected by default), applying at near [longitude, latitude] when given; " +
                "or, with srs, those CRSs by AUTH:CODE",
            Risk.VIEW, CRS_SEARCH_PARAMS, """{"text": "2000 3度带", "near": [114.3, 30.6]}""",
        ) { p ->
            val found = (p["srs"] as? JsonArray)?.let { list -> CrsCatalog.find(list.map { it.jsonPrimitive.content }) } ?: run {
                val near = (p["near"] as? JsonArray)?.map { it.jsonPrimitive.double }?.let { require(it.size == 2) { "near is [longitude, latitude]" }; it[0] to it[1] }
                val kinds = (p["kinds"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet() ?: CrsCatalog.HORIZONTAL
                CrsCatalog.search((p["text"] as? JsonPrimitive)?.contentOrNull.orEmpty(), kinds, near, (p.number("limit") ?: 200.0).toInt())
            }
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("crs") {
                        for (e in found) addJsonObject {
                            put("srs", e.srs)
                            put("name", e.name)
                            put("type", e.type)
                            e.area?.let { put("area", it) }
                            if (e.deprecated) put("deprecated", true)
                        }
                    }
                },
            )
        },
        WorkspaceAction(
            CRS_TRANSFORM, "Transform coordinates",
            "x, y pairs (longitude or easting first) from one CRS to another; a pair that cannot be transformed comes back as null",
            Risk.VIEW, TRANSFORM_PARAMS, """{"from": "EPSG:4490", "to": "EPSG:4547", "xy": [114.0, 30.0]}""",
        ) { p ->
            val xy = p.getValue("xy").jsonArray.map { it.jsonPrimitive.double }.toDoubleArray()
            require(xy.size % 2 == 0) { "coordinates come in x, y pairs" }
            val moved = Crs.transform(p.getValue("from").jsonPrimitive.content, p.getValue("to").jsonPrimitive.content, xy)
            ActionResult.Done(buildJsonObject { putJsonArray("xy") { for (v in moved) if (v.isFinite()) add(v) else add(JsonNull) } })
        },
        WorkspaceAction(
            SNAPSHOTS, "Project snapshots", "The days the open project has a daily snapshot of (ADR 0004), newest first",
            Risk.VIEW, NO_PARAMS, "{}",
        ) {
            val project = checkNotNull(current) { "no project is open" }
            ActionResult.Done(buildJsonObject { putJsonArray("days") { project.snapshotDays.forEach { add(it) } } })
        },
        WorkspaceAction(
            RESTORE, "Restore snapshot",
            "Puts the open project back as it was in a daily snapshot (ADR 0004), once no layer has unsaved edits; the project as it was " +
                "goes first into the snapshot folder (kept: its path). Undo cannot take it back; the kept copy can",
            Risk.DELETE, RESTORE_PARAMS, """{"day": "2026-11-27"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            unsaved()?.let { return@WorkspaceAction it }
            val day = p.getValue("day").jsonPrimitive.content
            require(day in project.snapshotDays) { "there is no snapshot $day" }
            // A team's project is not put back in place: its snapshot opens as a project of its own (ADR 0008).
            if (project.data(Outbox::linked)) return@WorkspaceAction ActionResult.Failed(TEAM_PROJECT, "a team's project is not restored in place: copy the snapshot instead")
            val ended = stopEditing()
            val (restored, kept) = runCatching { projects.restore(project, day) }.getOrElse { e ->
                // Closed on the way: the project as it is, opened again.
                if (project.closed) current = runCatching { projects.open(project.name, snapshot = false) }.getOrNull()
                throw e
            }
            current = restored
            ActionResult.Done(JsonObject(about(restored) + ("kept" to JsonPrimitive(kept.path))), endsUndo = ended)
        },
        WorkspaceAction(
            SNAPSHOT_COPY, "Snapshot as a new project",
            "Makes a new project, not linked to any team, of the open project's daily snapshot of [day] (ADR 0004, 0008), and " +
                "opens it; the open project stays as it is. For a team's project, which is not restored in place",
            Risk.EDIT, RESTORE_PARAMS, """{"day": "2026-11-27"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val day = p.getValue("day").jsonPrimitive.content
            require(day in project.snapshotDays) { "there is no snapshot $day" }
            val taken = projects.list().map { it.lowercase() }.toSet()
            val name = generateSequence(1) { it + 1 }.take(100).map { if (it == 1) "${project.name} $day" else "${project.name} $day $it" }
                .firstOrNull { it.lowercase() !in taken && ProjectFormat.nameProblem(it) == null }
                ?: return@WorkspaceAction ActionResult.Failed("bad_name", "no project name can be made of ${project.name} $day")
            switchTo { projects.fromSnapshot(project, day, name) }
        },
        WorkspaceAction(CLOSE, "Close project", "Closes the open project, once no layer has unsaved edits", Risk.VIEW, NO_PARAMS, "{}") {
            unsaved() ?: run {
                val ended = stopEditing()
                current?.let(projects::close)
                current = null
                ActionResult.Done(endsUndo = ended)
            }
        },
    ) + editing.actions

    // For a project linked to a team: the layers it shares whose place among them in the draw order ([before]: ids, the
    // top first) changed go to it with their new place (the merged property order, protocol v1 7.1). Layers it has not
    // got are left out, and count for nothing.
    private fun sendOrder(project: Project, before: List<String>) {
        project.data { ds ->
            val shared = Outbox.systemRows(ds)
            val was = before.filter { it in shared }
            val now = project.layers.map { it.id }.filter { it in shared }
            for ((i, id) in now.withIndex()) if (was.indexOf(id) != i) Outbox.recordLayer(ds, id, Outbox.ORDER, JsonPrimitive(i))
        }
    }

    private fun bookmarksOf(project: Project) = buildJsonObject {
        putJsonArray("bookmarks") {
            for (b in project.bookmarks) addJsonObject {
                put("id", b.id)
                put("name", b.name)
                put("longitude", b.longitude)
                put("latitude", b.latitude)
                put("zoom", b.zoom)
                put("bearing", b.bearing)
            }
        }
    }

    /**
     * Makes a new project named after [wanted] (characters no name takes as
     * "_", numbered when taken) and opens it, closing the open one: for joining
     * a team's workspace (SyncActions), an [online] one for a team whose
     * members keep nothing on the phone (ADR 0018). Fails, leaving the open
     * project as it is, while that has unsaved edits.
     */
    internal fun createAndOpen(wanted: String, language: String, online: Boolean = false): ActionResult {
        val taken = projects.list().map { it.lowercase() }.toSet()
        val base = wanted.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().take(ProjectFormat.MAX_NAME - 4).trim().ifEmpty { "workspace" }
        val name = generateSequence(1) { it + 1 }.take(1000).map { if (it == 1) base else "$base $it" }
            .firstOrNull { it.lowercase() !in taken && ProjectFormat.nameProblem(it) == null }
            ?: return ActionResult.Failed("bad_name", "no project name can be made of $wanted")
        return switchTo { projects.create(name, language = language, online = online) }
    }

    // The project's file opened again, as GDAL learns of changed tables when it opens the file; closed if that fails.
    private fun reopen(project: Project): Project = runCatching { projects.reopen(project) }.getOrElse {
        current = null
        throw it
    }

    /** Run on each project opened, before it is the open one: what sync makes of a copy of a team's project (ADR 0008). */
    var afterOpen: (Project) -> Project = { it }

    /** [project] made a project of its own, with a new id and no team's sync state (ADR 0008). */
    internal fun detach(project: Project): Project = projects.detach(project)

    // The open project stays open until the next one is: a failure leaves it as it was.
    private fun switchTo(open: () -> Project): ActionResult {
        unsaved()?.let { return it }
        val opened = open()
        val next = runCatching { afterOpen(opened) }.getOrElse { if (opened.closed) throw it else opened }
        val ended = stopEditing()
        current?.let(projects::close)
        current = next
        return ActionResult.Done(about(next), endsUndo = ended)
    }

    // Fields as actions give them: each its name, its type, its range or options when it has them, and its rule in the
    // form ([FieldRule]), with rule_broken when an expression in that names a field the layer has not; a record number says so.
    private fun fieldsJson(project: Project, layer: String, fields: List<Field>): List<JsonObject> {
        val rules = Forms.rules(project, layer)
        // The record numbers that tell which rows of a table are whose (ADR 0026) are not for people to write.
        val numbers = project.data(Children::all).flatMap { listOf(it.child to it.link, it.parent to it.key) }.filter { it.first == layer }.map { it.second }.toSet()
        return fields.map { f ->
            if (f.name in numbers) return@map JsonObject(fieldJson(f) + ("number_of" to JsonPrimitive("record")))
            val rule = rules[f.name] ?: return@map fieldJson(f)
            val broken = rule.expressions.any { LayerFilters.missing(project, layer, it) != null }
            JsonObject(fieldJson(f) + ("rule" to rule.json()) + if (broken) mapOf("rule_broken" to JsonPrimitive(true)) else emptyMap())
        }
    }

    private fun fieldJson(f: Field): JsonObject = buildJsonObject {
        put("name", f.name)
        put("type", f.type.name.lowercase())
        f.range?.let { put("range", it.toJson()) }
        f.options?.let { put("options", JsonArray(it.map(::JsonPrimitive))) }
    }

    /** [change] of the project's layers and of [layer]'s fields, with nothing unsaved: the project as it is then, or why not. */
    internal fun changingLayers(project: Project, layer: String, change: () -> Unit): ActionResult {
        unsaved()?.let { return it }
        val ended = changeFields(project, layer, change)
        return ActionResult.Done(about(), endsUndo = ended)
    }

    // A change to [layer]'s fields: every layer stops being edited, with nothing unsaved, and the project's file is
    // opened again afterwards, failed or not, as GDAL reads a layer's fields when it opens the file. The undo histories that end.
    private fun changeFields(project: Project, layer: String, change: () -> Unit): List<String> {
        val ended = (stopEditing() + editing.scopeOf(layer)).distinct()
        try {
            change()
        } finally {
            current = reopen(project)
        }
        return ended
    }

    // A field (or with none, the layer) the team's workspace has, in a linked project: changed with the team only,
    // online (protocol v1 7.3), [by] the sync actions. One added here and not sent yet is its own.
    private fun shared(
        project: Project,
        layer: String,
        field: String?,
        by: String = if (field == null) SyncActions.LAYER_DELETE else "${SyncActions.FIELD_RENAME} or ${SyncActions.FIELD_DELETE}",
    ): ActionResult.Failed? {
        val id = project.layers.firstOrNull { it.name == layer }?.id ?: return null
        val unsent = project.data { ds -> if (Outbox.linked(ds)) SharedSchema.unsent(ds, project) else null } ?: return null
        if (id in unsent.layers || (field != null && project.fieldIds(layer)[field] in unsent.fields[id].orEmpty())) return null
        return ActionResult.Failed(ONLINE_ONLY, "the team has ${if (field == null) "layer $layer" else "field $field of $layer"}: it changes with the team, by $by")
    }

    /**
     * Layer [layer] of the open [project] deleted, as layer.delete deletes
     * one: every layer stops being edited, its undo history ends, and the
     * project opens again. For a shared one, once the team deleted it too.
     */
    internal fun deleteLayer(project: Project, layer: String): ActionResult.Done {
        val ended = stopEditing() + editing.scopeOf(layer)
        project.deleteLayer(layer)
        current = reopen(project)
        return ActionResult.Done(about(current!!), endsUndo = ended.distinct())
    }

    /**
     * Fields of the open [project] changed for sync (protocol v1 7.4) as the
     * field actions change them: every layer stops being edited, then the
     * project's file opens again. The project then, and the undo histories
     * that end; null, nothing changed, while edits are unsaved.
     */
    internal fun changeFieldsForSync(project: Project, change: () -> Unit): Pair<Project, List<String>>? {
        if (unsaved() != null) return null
        val before = project.layers.map { it.name }
        val ended = stopEditing()
        try {
            change()
        } finally {
            current = reopen(project)
        }
        // A layer gone with it (one the team deleted, hidden here) takes its undo history along.
        val gone = before - current!!.layers.map { it.name }.toSet()
        return current!! to (ended + gone.map(editing::scopeOf)).distinct()
    }

    // Whether layer [layer] of [project], or with [filtered] what its filter lets through of it, takes more memory to read than there is room for.
    private fun tooBig(project: Project, layer: String, filtered: Boolean): Boolean =
        project.size(layer).memory > room && (!filtered || (LayerFilters.usable(project, layer) ?: return true).let { project.size(layer, it).memory > room })

    // What stands for the features layer.features gives of [layer] of [project] in [srs], [filtered] or not: the same text
    // only while they are the same. Its saved features, its unsaved edits, and all that goes into how they are given.
    private fun revision(project: Project, layer: String, srs: String?, filtered: Boolean): String {
        val own = project.layers.first { it.name == layer }
        val filter = if (filtered) LayerFilters.of(project, layer) else null
        return buildJsonArray {
            add(own.id)
            add(project.changes.of(own.id))
            add(editing.revision(layer))
            add(own.srs)
            add(srs)
            // A filter that asks what day it is, or for chance, may let others through each time.
            if (filter != null) add(if (Filters.changing(filter)) "${CALLS.incrementAndGet()}" else "=$filter ${project.expressions.stampOf(filter)}")
            for (f in project.target(layer).store.fields) add("${f.name}:${f.type}")
            // By which rule each feature is drawn, and what its label says, is given with it.
            fun stamp(mark: String, expression: String) = add(if (Filters.changing(expression)) "${CALLS.incrementAndGet()}" else "$mark$expression ${project.expressions.stampOf(expression)}")
            val style = project.styles[own.id]
            for (where in rulesOf(style)) stamp("?", where)
            labelExprOf(style)?.let { stamp("\"", it) }
        }.toString()
    }

    // [change] of the fields of [layer] of [project], open again when it is done: a style that followed it goes to the team
    // too, or the team's would name a field that is no more.
    private fun <T> restyling(project: Project, layer: String, change: () -> T): T {
        val id = project.layers.first { it.name == layer }.id
        val had = project.styles[id]
        val form = project.forms[id]
        return change().also {
            val asks = current!!.forms[id]
            if (asks != form) current!!.records { Outbox.recordLayer(it, id, Outbox.FORM, asks ?: JsonNull) }
            val now = current!!.styles[id]
            if (now != had) current!!.records { Outbox.recordLayer(it, id, Outbox.STYLE, now ?: JsonNull) }
        }
    }

    // Unsaved edits are saved or discarded before the project's file closes, as QGIS asks.
    private fun unsaved(): ActionResult.Failed? {
        val layers = editing.layersBeingEdited.filter(editing::isModified)
        return if (layers.isEmpty()) null else ActionResult.Failed("unsaved", "save or discard the edits of ${layers.joinToString()} first")
    }

    // Edits of [layer] a crash left in its journal are unsaved too, though it is not edited yet (ADR 0005): they name its
    // fields, and with one of them renamed or gone they could never be saved.
    private fun left(project: Project, layer: String): ActionResult.Failed? {
        val id = project.layers.firstOrNull { it.name == layer }?.id ?: return null
        if (layer in editing.layersBeingEdited || !project.journaled(id)) return null
        return ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
    }

    // Every layer stops being edited, none having anything unsaved; the undo histories that end with it.
    private fun stopEditing(): List<String> {
        val layers = editing.layersBeingEdited
        layers.forEach(editing::release)
        return layers.map(editing::scopeOf).distinct()
    }

    /** The open project as project.current gives it; an empty object when none is open. */
    fun about(): JsonObject = current?.let(::about) ?: JsonObject(emptyMap())

    private fun about(project: Project): JsonObject = buildJsonObject {
        val styles = project.styles
        val filters = LayerFilters.of(project)
        put("name", project.name)
        put("id", project.id)
        // Shared with a team (protocol v1): what only a team's project has, such as who edited a feature, shows.
        put("linked", project.data(Outbox::linked))
        // A team's online project (ADR 0018): what it has comes from the server each time it opens.
        if (projects.isOnline(project.name)) {
            put("online", true)
            // What may stay after the team may leave the app (protocol v1 4.9): export, then, gives that.
            if (project.data(Keeping::policy)?.export == true) put("exportable", true)
        }
        put("folder", project.folder.path)
        // Said once, by whatever first describes the project after it opened.
        project.takeSnapshotFailure()?.let { put("snapshotFailure", it) }
        putJsonArray("layers") {
            for (layer in project.layers) {
                addJsonObject {
                    put("name", layer.name)
                    put("id", layer.id)
                    put("template", layer.template)
                    put("geometry", layer.geometry)
                    put("srs", layer.srs)
                    put("made", layer.made)
                    // Whether it shows on the map (its group shown too), and its own switch.
                    put("visible", project.shows(layer))
                    put("ownVisible", layer.display.visible)
                    put("opacity", layer.display.opacity)
                    layer.display.parent?.let { key -> project.groups.firstOrNull { Project.groupKey(it.id) == key }?.let { put("group", it.id) } }
                    styles[layer.id]?.let { put("style", it) }
                    filters[layer.id]?.let { put("filter", it) }
                }
            }
        }
        // The layer list as a tree (ADR 0017): at the top in order, a layer by its name or a group by its id with its layers.
        putJsonArray("groups") {
            for (group in project.groups) {
                addJsonObject {
                    put("id", group.id)
                    put("name", group.name)
                    put("vector", group.vector)
                    put("visible", group.display.visible)
                }
            }
        }
        putJsonArray("tree") {
            fun kotlinx.serialization.json.JsonObjectBuilder.name(entry: Project.Entry) {
                when (entry) {
                    is Project.Entry.OfLayer -> put("layer", entry.layer.name)
                    is Project.Entry.OfRaster -> put("raster", entry.raster.name)
                    is Project.Entry.OfBasemap -> put("basemap", entry.basemap.id)
                }
            }
            for ((group, entries) in project.list) {
                addJsonObject {
                    if (group == null) {
                        name(entries.single())
                    } else {
                        put("group", group.id)
                        putJsonArray("layers") { entries.forEach { e -> if (e is Project.Entry.OfLayer) add(e.layer.name) } }
                        // All that is in it, in order, when there is more than layers.
                        if (entries.any { it !is Project.Entry.OfLayer }) putJsonArray("nodes") { entries.forEach { e -> addJsonObject { name(e) } } }
                    }
                }
            }
        }
        putJsonArray("rasters") {
            for (raster in project.rasters) {
                addJsonObject {
                    put("name", raster.name)
                    put("id", raster.id)
                    put("path", raster.file.path)
                    // A raster whose file has gone (moved, deleted) stays listed, to be found again or taken out.
                    if (!raster.file.exists()) put("missing", true)
                    // Big, with no smaller copies to draw it from: slow on the map zoomed out ([Pyramids]).
                    if (Pyramids.wanted(raster.info, raster.file)) put("wants_pyramid", Pyramids.bytes(raster.info))
                    put("visible", project.shows(raster))
                    put("ownVisible", raster.display.visible)
                    put("opacity", raster.display.opacity)
                    put("render", raster.render)
                    put("light", raster.light)
                    put("ramp", raster.ramp)
                    putJsonArray("breaks") { raster.breaks.forEach { add(it) } }
                    put("shade", raster.shade)
                    put("info", raster.info)
                }
            }
        }
        putJsonArray("basemaps") {
            // The one at the bottom first, as they are drawn.
            for (basemap in project.basemaps.list.reversed()) {
                addJsonObject {
                    put("id", basemap.id)
                    put("source", basemap.source)
                    put("name", basemap.name)
                    put("visible", basemap.visible)
                    put("opacity", basemap.opacity)
                }
            }
        }
    }

    private class WorkspaceAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        example: String,
        private val body: (JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW, examples = listOf(schema(example)))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        /**
         * A layer as layer.features gave it now ([given]), to one who held it as
         * [held] and said so by its revision: whole again when it is unchanged,
         * and [held] itself when nothing else about it changed either.
         */
        fun current(held: JsonObject?, given: JsonObject): JsonObject {
            if (held == null || given["unchanged"] != JsonPrimitive(true)) return given
            val state = given - "unchanged"
            return if (state.all { (key, value) -> held[key] == value }) held else JsonObject(held + state)
        }

        private val CALLS = AtomicLong()

        const val LIST = "project.list"
        const val CREATE = "project.create"
        const val OPEN = "project.open"
        const val CLOSE = "project.close"
        const val CURRENT = "project.current"
        const val FEATURES = "layer.features"

        /** Which features of a layer show in a part of the map. */
        const val IN_VIEW = "layer.in_view"
        const val EXPORT = "project.export"
        /** A failure: what the team's workspace has changes with the team only. */
        const val ONLINE_ONLY = "online_only"
        const val DAMAGED = "damaged"

        /** A failure: GPX holds points and lines only. */
        const val GPX_SHAPES = "gpx_shapes"

        /** A failure: one drawing of layers in different CRSs, with none given for it. */
        const val SEVERAL_CRS = "several_crs"

        /** A failure: no feature can be brought into the CRS the drawing is to be in. */
        const val NONE_IN_CRS = "none_in_crs"

        /** A failure: a drawing (DXF) of features of which none has a position, or of none at all. */
        const val NO_POSITION = "no_position"

        /** A failure: the filter, the view or the fids picked leave no feature to export. */
        const val NOTHING_TO_EXPORT = "nothing_to_export"

        /** A layer's filter cannot be used, so there is no telling which of its features are meant ([BadFilter]). */
        const val BAD_FILTER = "bad_filter"

        /** A failure: the layer is too big for this phone's memory, so it is not read; it can still be exported, renamed and deleted. */
        const val TOO_BIG = "too_big"

        /** A failure: an online project's data does not leave the app (ADR 0018). */
        const val ONLINE_PROJECT = "online_project"

        const val FIELD_ADD = "layer.field.add"
        const val FIELD_RENAME = "layer.field.rename"
        const val FIELD_DELETE = "layer.field.delete"
        const val FIELD_RANGE = "layer.field.range"
        const val FIELD_RULE = "layer.field.rule"
        const val FIELD_OPTIONS = "layer.field.options"
        const val FUNCTIONS = "expression.functions"
        const val NEXT_NAME = "layer.next_name"
        const val FIELD_VALUES = "layer.field.values"
        const val LAYER_INFO = "layer.info"
        const val LAYER_CREATE = "layer.create"
        const val CRS_DESCRIBE = "crs.describe"
        const val CRS_SEARCH = "crs.search"
        const val LAYER_DISPLAY = "layer.display"
        const val LAYER_FILTER = "layer.filter"
        const val LAYER_RENAME = "layer.rename"
        const val LAYER_COPY = "layer.copy"
        const val LAYER_DELETE = "layer.delete"
        const val BASEMAP_DISPLAY = "basemap.display"
        const val LAYER_ORDER = "layer.order"
        const val LAYER_MOVE = "layer.move"
        const val SNAPSHOTS = "project.snapshots"
        const val RESTORE = "project.restore"
        const val SNAPSHOT_COPY = "project.snapshot_copy"

        /** A team's project is not restored in place (ADR 0008): its snapshot is copied instead. */
        const val TEAM_PROJECT = "team_project"
        const val LAYER_PART = "layer.part.create"
        const val GROUP_CREATE = "layer.group.create"
        const val GROUP_RENAME = "layer.group.rename"
        const val GROUP_REMOVE = "layer.group.remove"
        const val GROUP_DISPLAY = "layer.group.display"
        const val LAYER_STYLE = "layer.style"
        const val BOOKMARKS = "bookmark.list"
        const val BOOKMARK_ADD = "bookmark.add"
        const val BOOKMARK_DELETE = "bookmark.delete"
        const val CRS_TRANSFORM = "crs.transform"

        /** The registry scope of a project's undo history: one for all its layers. */
        const val PROJECT_SCOPE = "project"

        /** Columns every GeoPackage layer has: its feature id and its geometry. */
        val RESERVED = setOf("fid", "geom")

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private val NO_PARAMS = schema("""{"type": "object", "additionalProperties": false}""")
        private val LAYER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}}}""",
        )
        private val CREATE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"],
                "properties": {"name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val FIELD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "name", "type"],
                "properties": {"layer": {"type": "string"}, "name": {"type": "string"},
                               "type": {"enum": ["string", "real", "integer", "date", "datetime", "boolean"]}}}""",
        )
        private val FIELD_RENAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "to"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "to": {"type": "string"}}}""",
        )
        private val FIELD_DELETE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}}}""",
        )
        private val FIELD_RANGE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "min": {"type": "number"}, "max": {"type": "number"}}}""",
        )
        private val FIELD_OPTIONS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "options": {"type": "array", "items": {"type": "string"}}}}""",
        )
        private val EXPORT_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["format"], "properties": {"format": {"enum": ${ExportFormat.entries.joinToString(prefix = "[", postfix = "]") { "\"${it.id}\"" }}}, """ +
                """"layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}, "view": {"type": "array", "items": {"type": "number"}}, """ +
                """"fids": {"type": "array", "items": {"type": "integer"}}, "one_file": {"type": "boolean"}, "srs": {"type": "string"}}}""",
        )
        private val LAYER_CREATE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"],
                "properties": {"name": {"type": "string"}, "like": {"type": "string"}, "template": {"enum": ["field-point", "field-line", "field-polygon", "track", "sample", "section-leg", "section-bed", "bore-bed"]},
                               "language": {"enum": ["zh", "en"]}, "srs": {"type": "string"}}}""",
        )
        private val LAYER_INFO_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "extent": {"type": "boolean"}}}""",
        )
        private val COPY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val IN_VIEW_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "view"], "properties": {"layer": {"type": "string"}, "view": {"type": "array", "items": {"type": "number"}, "minItems": 4, "maxItems": 4}}}""",
        )

        private fun viewOf(v: JsonArray): org.geocrew.core.project.Shapes.Box {
            val n = v.map { (it as? JsonPrimitive)?.doubleOrNull ?: Double.NaN }
            require(n.size == 4 && n.all(Double::isFinite) && n[0] <= n[2] && n[1] <= n[3]) { "view is west, south, east, north" }
            return org.geocrew.core.project.Shapes.Box(n[0], n[1], n[2], n[3])
        }

        private val FEATURES_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "srs": {"type": "string"}, "filtered": {"type": "boolean"},
                "fids": {"type": "array", "items": {"type": "integer"}, "minItems": 1, "maxItems": 1000}, "leaving": {"type": "boolean"}, "revision": {"type": "string"}}}""",
        )
        private val FILTER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "filter"],
                "properties": {"layer": {"type": "string"}, "filter": {"type": "string", "maxLength": 2000}}}""",
        )
        private val BOOKMARK_ADD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "longitude", "latitude", "zoom"],
                "properties": {"name": {"type": "string"}, "longitude": {"type": "number"}, "latitude": {"type": "number"},
                "zoom": {"type": "number"}, "bearing": {"type": "number"}}}""",
        )
        private val BOOKMARK_DELETE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "integer"}}}""",
        )
        // What a class, a range or a rule of a style may have of its own besides its colour.
        private const val LOOK_PARAMS = """"size": {"type": "number"}, "width": {"type": "number"}, "shape": {"enum": ["circle", "square", "triangle", "diamond", "cross"]}, "line": {"enum": ["solid", "dash", "dot", "dash_dot"]}, "stroke": {"type": "string"},
            "pattern": {"type": "string"}, "mark": {"enum": ["thrust", "normal", "left_slip", "right_slip", "unconformity", "none"]}, "mark_left": {"type": "boolean"}"""
        private val STYLE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "style"], "properties": {"layer": {"type": "string"},
                "style": {"type": "object", "additionalProperties": false, "properties": {"color": {"type": "string"}, "size": {"type": "number"},
                "width": {"type": "number"}, "fill": {"type": "number"}, "field": {"type": "string"}, "label": {"type": "string"},
                "method": {"type": "string"}, "attitude": {"type": "boolean"}, "label_size": {"type": "number"}, "label_color": {"type": "string"}, "label_zoom": {"type": "number"}, "zoom": {"type": "number"},
                "shape": {"enum": ["circle", "square", "triangle", "diamond", "cross"]}, "line": {"enum": ["solid", "dash", "dot", "dash_dot"]}, "stroke": {"type": "string"},
                "pattern": {"type": "string"}, "mark": {"enum": ["thrust", "normal", "left_slip", "right_slip", "unconformity"]}, "mark_left": {"type": "boolean"},
                "label_expr": {"type": "string", "maxLength": 2000}, "label_halo": {"type": "string"},
                "label_offset": {"type": "array", "items": {"type": "number"}, "minItems": 2, "maxItems": 2},
                "classes": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["value", "color"],
                "properties": {"value": {"type": "string"}, "color": {"type": "string"}, "scale": {"type": "number"}, $LOOK_PARAMS}}},
                "rules": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["where", "color"],
                "properties": {"where": {"type": "string"}, "color": {"type": "string"}, "scale": {"type": "number"}, "name": {"type": "string"}, $LOOK_PARAMS}}},
                "ranges": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["from", "to", "color"],
                "properties": {"from": {"type": "number"}, "to": {"type": "number"}, "color": {"type": "string"}, $LOOK_PARAMS}}}}}}}""",
        )
        private val RENAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "to"], "properties": {"layer": {"type": "string"}, "to": {"type": "string"}}}""",
        )
        private val DISPLAY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "visible": {"type": "boolean"}, "opacity": {"type": "number", "minimum": 0, "maximum": 1}}}""",
        )
        private val BASEMAP_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["basemap"],
                "properties": {"basemap": {"type": "string"}, "visible": {"type": "boolean"}, "opacity": {"type": "number", "minimum": 0, "maximum": 1}}}""",
        )
        private val GROUP_CREATE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"],
                "properties": {"name": {"type": "string"}, "vector": {"type": "boolean"}, "layers": {"type": "array", "items": {"type": "string"}}}}""",
        )
        private val GROUP_RENAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["group", "to"], "properties": {"group": {"type": "string"}, "to": {"type": "string"}}}""",
        )
        private val GROUP_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["group"], "properties": {"group": {"type": "string"}}}""",
        )
        private val GROUP_DISPLAY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["group", "visible"],
                "properties": {"group": {"type": "string"}, "visible": {"type": "boolean"}}}""",
        )
        private val PART_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "geometry"],
                "properties": {"layer": {"type": "string"}, "geometry": {"enum": ["POINT", "LINESTRING", "POLYGON"]}, "language": {"type": "string"},
                "color": {"type": "string", "pattern": "^#[0-9a-fA-F]{6}$"}}}""",
        )
        private val RESTORE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["day"], "properties": {"day": {"type": "string", "pattern": "^\\d{4}-\\d{2}-\\d{2}$"}}}""",
        )
        private val MOVE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["index"],
                "properties": {"layer": {"type": "string"}, "raster": {"type": "string"}, "basemap": {"type": "string"}, "group": {"type": "string"}, "into": {"type": "string"}, "index": {"type": "integer", "minimum": 0}}}""",
        )
        private val ORDER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layers"], "properties": {"layers": {"type": "array", "items": {"type": "string"}}}}""",
        )
        private val CRS_SEARCH_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "properties": {
                "text": {"type": "string"},
                "kinds": {"type": "array", "items": {"enum": ["geographic", "projected", "geographic3d", "geocentric", "vertical", "compound"]}},
                "near": {"type": "array", "items": {"type": "number"}, "minItems": 2, "maxItems": 2},
                "srs": {"type": "array", "items": {"type": "string"}},
                "limit": {"type": "integer"}}}""",
        )
        private val CRS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["srs"], "properties": {"srs": {"type": "string"}}}""",
        )
        private val TRANSFORM_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["from", "to", "xy"],
                "properties": {"from": {"type": "string"}, "to": {"type": "string"}, "xy": {"type": "array", "items": {"type": "number"}}}}""",
        )
        private val NAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"name": {"type": "string"}}}""",
        )

        private fun JsonObject.name(): String = getValue("name").jsonPrimitive.content

        private fun JsonObject.flag(key: String): Boolean? = (this[key] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

        private fun JsonObject.number(key: String): Double? = (this[key] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
    }
}
