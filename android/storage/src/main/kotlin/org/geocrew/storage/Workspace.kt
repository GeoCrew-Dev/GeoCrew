package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.Editing
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldSummary
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.Capabilities
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.Templates
import org.geocrew.core.sync.Workspace as Rules

/**
 * The project the app has open, with the actions that list, create, open and
 * close projects and make their layers (ADR 0010). The open project's layers are edited through
 * [editing]; a project closes only when none of its layers is being edited.
 */
class Workspace(private val projects: Projects) {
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

    // One undo history for the whole project, as its save covers every layer.
    // Features move between layers of different CRSs through PROJ.
    val editing = Editing(sharedScope = PROJECT_SCOPE, reproject = { g, from, to -> Crs.transform(listOf(g), from, to).single() }) { layer ->
        val project = checkNotNull(current) { "no project is open" }
        val target = project.target(layer)
        val id = project.layers.firstOrNull { it.name == layer }?.id
        if (id == null) target else target.copy(store = AsTeamAllows(target.store) { permission -> denies(project, id, permission) })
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

    /** Whether project [name] is a team's online project (ADR 0018), whose data does not leave the app. */
    fun isOnline(name: String): Boolean = projects.isOnline(name)

    /** Whether the open project [name] may be exported: one kept on the phone, or a team's whose rules allow some of it out (4.9). */
    fun exportable(name: String): Boolean =
        !projects.isOnline(name) || current?.takeIf { it.name == name }?.data(Keeping::policy)?.export == true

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
                "geometries in the layer's CRS, or in srs when given (as the map wants EPSG:4490)",
            Risk.VIEW, FEATURES_PARAMS, """{"layer": "野外点", "srs": "EPSG:4490"}""",
        ) { p ->
            val layer = p.getValue("layer").jsonPrimitive.content
            val project = checkNotNull(current) { "no project is open" }
            val store = project.target(layer).store
            val features = editing.features(layer) ?: store.features()
            val own = project.layers.firstOrNull { it.name == layer }?.srs
            val wanted = (p["srs"] as? JsonPrimitive)?.contentOrNull
            val geometries = if (wanted == null || own == null) features.map { it.geometry } else Crs.transform(features.map { it.geometry }, own, wanted)
            ActionResult.Done(
                buildJsonObject {
                    put("type", "FeatureCollection")
                    put("srs", if (wanted != null && own != null) wanted else own)
                    putJsonArray("features") {
                        for ((f, geometry) in features.zip(geometries)) {
                            addJsonObject {
                                put("type", "Feature")
                                put("id", f.fid)
                                put("geometry", geometry ?: JsonNull)
                                put("properties", f.properties)
                            }
                        }
                    }
                    putJsonArray("fields") { for (f in store.fields) add(fieldJson(f)) }
                    put("editing", layer in editing.layersBeingEdited)
                    put("modified", editing.isModified(layer))
                    put("projectModified", editing.layersBeingEdited.any(editing::isModified))
                },
            )
        },
        WorkspaceAction(
            STATS, "Field statistics",
            "Sums up a field of a layer of the open project, as edited: how many features and how many without a value, " +
                "for a number field the count, min, max, sum, mean, median and sample standard deviation (sd) of its numbers, " +
                "and how many different values there are with the ${FieldSummary.COMMON} most common, each with its count",
            Risk.VIEW, STATS_PARAMS, """{"layer": "野外点", "field": "岩性"}""",
        ) { p ->
            val layer = p.getValue("layer").jsonPrimitive.content
            val name = p.getValue("field").jsonPrimitive.content
            val project = checkNotNull(current) { "no project is open" }
            val store = project.target(layer).store
            val field = store.fields.firstOrNull { it.name == name }
                ?: return@WorkspaceAction ActionResult.Failed(NO_FIELD, "the layer has no field $name")
            val features = editing.features(layer) ?: store.features()
            ActionResult.Done(FieldSummary.of(features.map { it.properties[name] }, field.type).toJson())
        },
        WorkspaceAction(
            BUFFER, "Buffer",
            "Adds a layer of areas to the open project: the saved features of a layer, each grown by metres all round " +
                "(a point a circle, a line a band, an area wider), keeping their values, named name (numbered when taken). " +
                "Metres from 0 to ${MAX_BUFFER_METRES.toInt()}; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, BUFFER_PARAMS, """{"layer": "野外点", "metres": 100, "name": "野外点_缓冲100米"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            if (!(metres > 0 && metres <= MAX_BUFFER_METRES)) {
                return@WorkspaceAction ActionResult.Failed(BUFFER_DISTANCE, "metres is more than 0 and at most ${MAX_BUFFER_METRES.toInt()}")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_buffer"
            try {
                bufferLayer(project, layer, metres, name)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_BUFFER, e.message ?: "nothing to buffer")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SIMPLIFY, "Simplify",
            "Adds a layer to the open project: the saved lines and areas of a layer with fewer vertices, none moved by more than metres " +
                "(as a GPS track that wandered where it stood still), keeping their values, named name (numbered when taken). " +
                "With together, a layer of areas meant to fit together (a geological map) is simplified as a whole so that no gap or overlap opens. " +
                "Metres from 0 to ${MAX_SIMPLIFY_METRES.toInt()}; not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, SIMPLIFY_PARAMS, """{"layer": "轨迹", "metres": 5, "name": "轨迹_简化5米"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            if (!(metres > 0 && metres <= MAX_SIMPLIFY_METRES)) {
                return@WorkspaceAction ActionResult.Failed(SIMPLIFY_DISTANCE, "metres is more than 0 and at most ${MAX_SIMPLIFY_METRES.toInt()}")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_simplified"
            val together = (p["together"] as? JsonPrimitive)?.booleanOrNull ?: false
            try {
                simplifyLayer(project, layer, metres, name, together)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to simplify")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            DENSIFY, "Densify",
            "Adds a layer to the open project: the saved lines and areas of a layer with vertices added so that no segment is longer " +
                "than metres, their shapes and values kept, named name (numbered when taken; the layer's name and _densified unless given). " +
                "Metres from 0 to ${MAX_SIMPLIFY_METRES.toInt()}; not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, BUFFER_PARAMS, """{"layer": "断层", "metres": 100, "name": "断层_加密100米"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            if (!(metres > 0 && metres <= MAX_SIMPLIFY_METRES)) {
                return@WorkspaceAction ActionResult.Failed(SIMPLIFY_DISTANCE, "metres is more than 0 and at most ${MAX_SIMPLIFY_METRES.toInt()}")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_densified"
            try {
                densifyLayer(project, layer, metres, name)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to densify")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CLIP, "Clip",
            "Adds a layer to the open project: the saved features of a layer that lie within the saved areas of another layer (area), " +
                "cut at their edges, keeping their values and the layer's CRS, named name (numbered when taken; the layer's name and _clipped unless given). " +
                "Neither layer may have unsaved edits; area holds areas. Saved at once, not undone; nothing is added when no feature lies within",
            Risk.EDIT, CLIP_PARAMS, """{"layer": "野外点", "area": "工作区", "name": "野外点_工作区内"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val area = p.getValue("area").jsonPrimitive.content
            for (l in listOf(layer, area)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_clipped"
            try {
                clipLayer(project, layer, area, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no area")
            } catch (e: NothingInside) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_INSIDE, e.message ?: "nothing inside")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            ERASE, "Erase",
            "Adds a layer to the open project: the saved features of a layer with what lies within the saved areas of another layer (area) " +
                "taken away (points within go, lines and areas are cut at the edges), keeping their values and the layer's CRS, named name " +
                "(numbered when taken; the layer's name and _erased unless given); the opposite of layer.clip. Neither layer may have unsaved " +
                "edits; area holds areas. Saved at once, not undone; nothing is added when nothing is left",
            Risk.EDIT, CLIP_PARAMS, """{"layer": "野外点", "area": "保护区", "name": "野外点_保护区外"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val area = p.getValue("area").jsonPrimitive.content
            for (l in listOf(layer, area)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_erased"
            try {
                eraseLayer(project, layer, area, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no area")
            } catch (e: NothingOutside) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_OUTSIDE, e.message ?: "nothing outside")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            INTERSECT, "Intersect",
            "Adds a layer to the open project: each saved feature of a layer cut by each saved area of another layer (area) it meets, " +
                "keeping its values and adding that area's (their fields named after the area layer and _), in the layer's CRS, named name " +
                "(numbered when taken; the layer's name and _intersected unless given). A feature across two areas becomes two. Neither layer " +
                "may have unsaved edits; area holds areas. Saved at once, not undone; nothing is added when no feature lies within",
            Risk.EDIT, CLIP_PARAMS, """{"layer": "野外点", "area": "地块", "name": "野外点_地块"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val area = p.getValue("area").jsonPrimitive.content
            for (l in listOf(layer, area)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_intersected"
            try {
                intersectLayer(project, layer, area, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no area")
            } catch (e: NothingInside) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_INSIDE, e.message ?: "nothing inside")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            IDENTITY, "Identity",
            "Adds a layer to the open project: the saved features of a layer cut by the saved areas of another layer (area), each piece " +
                "keeping its values and, where it lies within an area, adding that area's (their fields named after the area layer and _); " +
                "what lies outside every area stays, without them. In the layer's CRS, named name (numbered when taken; the layer's name and " +
                "_identity unless given). Neither layer may have unsaved edits; area holds areas. Saved at once, not undone",
            Risk.EDIT, CLIP_PARAMS, """{"layer": "断层", "area": "地层", "name": "断层_地层"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val area = p.getValue("area").jsonPrimitive.content
            for (l in listOf(layer, area)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_identity"
            try {
                identityLayer(project, layer, area, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no area")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_BUFFER, e.message ?: "nothing to cut")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            UNION, "Union",
            "Adds a layer to the open project: the saved areas of a layer and of another layer of areas (area) laid over each other and " +
                "cut where they meet, so each piece lies in one, the other or both and keeps the values of each it lies in (the second " +
                "layer's fields named after it and _), in the layer's CRS, named name (numbered when taken; the layer's name and _union " +
                "unless given). Neither layer may have unsaved edits; both hold areas. Saved at once, not undone",
            Risk.EDIT, CLIP_PARAMS, """{"layer": "地层", "area": "蚀变带", "name": "地层_蚀变带"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val area = p.getValue("area").jsonPrimitive.content
            for (l in listOf(layer, area)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_union"
            try {
                unionLayer(project, layer, area, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no area")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_BUFFER, e.message ?: "nothing to lay over")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SYM_DIFFERENCE, "Symmetric difference",
            "Adds a layer to the open project: what lies in the saved areas of a layer or of another layer of areas (area) but not in " +
                "both, each piece keeping the values of the layer it lies in (the second layer's fields named after it and _), in the " +
                "layer's CRS, named name (numbered when taken; the layer's name and _sym_difference unless given). Neither layer may have " +
                "unsaved edits; both hold areas. Saved at once, not undone; nothing is added when the two cover the same ground",
            Risk.EDIT, CLIP_PARAMS, """{"layer": "地层", "area": "蚀变带", "name": "地层_蚀变带"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val area = p.getValue("area").jsonPrimitive.content
            for (l in listOf(layer, area)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_sym_difference"
            try {
                symDifferenceLayer(project, layer, area, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no area")
            } catch (e: NothingOutside) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_OUTSIDE, e.message ?: "nothing outside")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            MERGE, "Merge layers",
            "Adds a layer to the open project: the saved features of a layer and of another (with), which hold the same kind of features " +
                "(points, lines or areas), with the fields of both, in the layer's CRS, named name (numbered when taken; the two names joined " +
                "by _ unless given); multi-part when either is. Neither layer may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, MERGE_PARAMS, """{"layer": "野外点", "with": "补充点", "name": "全部野外点"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val with = p.getValue("with").jsonPrimitive.content
            for (l in listOf(layer, with)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_$with"
            try {
                mergeLayers(project, layer, with, name)
            } catch (e: NotSameKind) {
                return@WorkspaceAction ActionResult.Failed(NOT_SAME_KIND, e.message ?: "not the same kind")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_BUFFER, e.message ?: "nothing to merge")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            COVERAGE, "Check gaps and overlaps",
            "Adds a layer of lines to the open project: where the saved areas of a layer, taken as areas meant to fit together (a geological map), " +
                "overlap, have edges that nearly but not exactly meet, or leave a gap narrower than gap metres (0 or left out: gaps are not looked for; " +
                "at most ${MAX_GAP_METRES.toInt()}), in the layer's CRS, named name (numbered when taken; the layer's name and _gaps unless given). " +
                "Fails with all_valid when the areas fit together. Only for a layer of areas; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COVERAGE_PARAMS, """{"layer": "地质图", "gap": 1, "name": "地质图_缝隙和重叠"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val gap = (p["gap"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            if (!(gap >= 0 && gap <= MAX_GAP_METRES)) {
                return@WorkspaceAction ActionResult.Failed(GAP_WIDTH, "gap is from 0 to ${MAX_GAP_METRES.toInt()} metres")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_gaps"
            try {
                checkCoverage(project, layer, gap, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to check")
            } catch (e: AllValid) {
                return@WorkspaceAction ActionResult.Failed(ALL_VALID, e.message ?: "the areas fit together")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CLEAN_COVERAGE, "Fix gaps and overlaps",
            "Adds a layer to the open project: the saved areas of a layer, meant to fit together (a geological map), made to: each overlap goes " +
                "to the area it shares the longest border with, a gap enclosed by the areas and narrower than gap metres (0 or left out: none; at most " +
                "${MAX_GAP_METRES.toInt()}) to a neighbour, and edges that nearly meet are made to; keeping their values and CRS, named name (numbered " +
                "when taken; the layer's name and _fitted unless given). Only for a layer of areas; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COVERAGE_PARAMS, """{"layer": "地质图", "gap": 1, "name": "地质图_拼好"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val gap = (p["gap"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            if (!(gap >= 0 && gap <= MAX_GAP_METRES)) {
                return@WorkspaceAction ActionResult.Failed(GAP_WIDTH, "gap is from 0 to ${MAX_GAP_METRES.toInt()} metres")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_fitted"
            try {
                cleanCoverage(project, layer, gap, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to fix")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CHECK, "Check geometries",
            "Adds a layer of points to the open project: one where each saved line or area of a layer is not valid (crossing itself, " +
                "a ring not closed, ...), with the feature's values and the reason in a field named in the language given (问题 for zh, " +
                "problem for en), in the layer's CRS, named name (numbered when taken; the layer's name and _problems unless given). " +
                "Fails with all_valid when nothing is wrong. Not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "地块", "name": "地块_问题", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_problems"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                checkLayer(project, layer, name, language)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to check")
            } catch (e: AllValid) {
                return@WorkspaceAction ActionResult.Failed(ALL_VALID, e.message ?: "all valid")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            MAKE_VALID, "Make valid",
            "Adds a layer to the open project: the saved lines and areas of a layer with their geometries made valid (an area that crosses " +
                "itself becomes the areas it bounds), keeping their values and CRS, named name (numbered when taken; the layer's name and _valid " +
                "unless given). Not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "地块", "name": "地块_修复"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_valid"
            try {
                makeValidLayer(project, layer, name)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to make valid")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            EXPLODE, "Split into single parts",
            "Adds a layer to the open project: the saved features of a layer with each part of a multi-part one (multipoint, multiline, " +
                "multipolygon) a feature of its own with the same values, in the layer's CRS, named name (numbered when taken; the layer's name " +
                "and _parts unless given). Only for a layer of multi-part geometries; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "地块", "name": "地块_单部分"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_parts"
            try {
                explodeLayer(project, layer, name)
            } catch (e: NotMultipart) {
                return@WorkspaceAction ActionResult.Failed(NOT_MULTIPART, e.message ?: "single parts")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to split")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SWAP_XY, "Swap X and Y",
            "Adds a layer to the open project: the saved features of a layer with the X and Y of every vertex swapped, for data written " +
                "with latitude and longitude the wrong way round, keeping their values and the layer's CRS, named name (numbered when taken; " +
                "the layer's name and _swapped unless given). The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "野外点", "name": "野外点_互换XY"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_swapped"
            try {
                swapLayer(project, layer, name)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to swap")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SPLIT, "Split by field",
            "Adds a layer to the open project for each value of a field (field) of a layer: each made like the layer (fields, geometry " +
                "type, CRS, style) with the saved features of that value, named after the layer, _ and the value (numbered when taken); the " +
                "features with no value go in one more, named with 空值 or, in language en, no value. At most 50 values; the layer may have " +
                "no unsaved edits. Gives the project and made, the new layers' names in the order of their values. Saved at once, not undone",
            Risk.EDIT, SPLIT_PARAMS, """{"layer": "野外点", "field": "岩性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "zh"
            val made = try {
                splitLayer(project, layer, field, language)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to split")
            } catch (e: TooManyValues) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_VALUES, e.message ?: "too many values")
            }
            ActionResult.Done(JsonObject(about(project) + ("made" to JsonArray(made.map { JsonPrimitive(it) }))))
        },
        WorkspaceAction(
            MEASURE, "Add geometry attributes",
            "Adds a layer to the open project: the saved features of a layer with their values and what can be measured of each, in " +
                "fields named in the language given: longitude and latitude (经度, 纬度) for points, length in metres (长度_米, length_m) for " +
                "lines, area in square metres and perimeter in metres (面积_平方米, 周长_米; area_m2, perimeter_m) for areas, all of them for " +
                "a layer of any type; measured in longitude and latitude, the layer's CRS kept. Named name (numbered when taken; the layer's " +
                "name and _measured unless given). The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "地块", "name": "地块_几何属性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_measured"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                measureLayer(project, layer, name, language)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to measure")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CENTROIDS, "Centres of lines and areas",
            "Adds a layer of points to the open project: the centre of each saved line or area of a layer (of an area, the centre of " +
                "its area; of a line, the middle of its length; it may lie outside a curved shape), with the feature's values, in the " +
                "layer's CRS, named name (numbered when taken; the layer's name and _centroids unless given). With inside true, a place " +
                "on each one near its centre instead: within an area, on a line. Not for a layer of points; " +
                "the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CENTROIDS_PARAMS, """{"layer": "地块", "name": "地块_中心点", "inside": true}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_centroids"
            try {
                centroidLayer(project, layer, name, (p["inside"] as? JsonPrimitive)?.booleanOrNull ?: false)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to take the centre of")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            ALONG, "Points along lines",
            "Adds a layer of points to the open project: along each line of each saved line or area of a layer (each part and each " +
                "ring on its own), a point at its start and one every metres (at least 1, at most 100000) on, the end only when it " +
                "falls on one or end is true, with the feature's values and the distance in metres from the start of its line in a field named in the " +
                "language given (距离_米 for zh, distance_m for en; numbered when taken), measured in a projection centred on the layer " +
                "and taken back into its CRS, named name (numbered when taken; the layer's name and _along unless given). Fails with " +
                "too_many_points past 10000 points. Not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, POINTS_ALONG_PARAMS, """{"layer": "路线", "metres": 50, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_along"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val withEnd = (p["end"] as? JsonPrimitive)?.booleanOrNull ?: false
            try {
                alongLayer(project, layer, metres, name, language, withEnd)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            NEAREST, "Distance to nearest",
            "Adds a layer of points to the open project: each saved point feature of a layer, with its values, the distance in metres " +
                "(to the centimetre) to the nearest saved feature of layer to (another feature when to is the layer itself; to a line, " +
                "its nearest place; within an area, 0), and when field is given that feature's value of field of to, in fields named in " +
                "the language given (最近距离_米 and 最近_ and the field for zh, nearest_m and nearest_ and the field for en; numbered when " +
                "taken), measured in a projection in metres centred on the two layers, in the layer's CRS, named name (numbered when " +
                "taken; the layer's name and _nearest unless given). With lines true, a layer of lines instead, each from the point to " +
                "the nearest place of that feature (none for a point within an area or right on it; the layer's name and _nearest_lines " +
                "unless given). With within (metres, more than 0, at most 100000), only the points at most that far away are kept, " +
                "such as the samples within 50 m of a fault, and left_out says how many were further (or measured to nothing); fails " +
                "with out_of_range for another within and none_within when no point is that near. Only for a layer of points; neither " +
                "layer may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, NEAREST_PARAMS, """{"layer": "野外点", "to": "断层", "field": "名称", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val to = p.getValue("to").jsonPrimitive.content
            for (l in listOf(layer, to).distinct()) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val field = (p["field"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val lines = (p["lines"] as? JsonPrimitive)?.booleanOrNull ?: false
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: if (lines) "${layer}_nearest_lines" else "${layer}_nearest"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val within = (p["within"] as? JsonPrimitive)?.doubleOrNull
            if (within != null && !(within > 0 && within <= MAX_BUFFER_METRES)) {
                return@WorkspaceAction ActionResult.Failed(OUT_OF_RANGE, "within must be more than 0 and at most $MAX_BUFFER_METRES")
            }
            val leftOut = try {
                nearestLayer(project, layer, to, field, name, language, lines, within).second
            } catch (e: NoneWithin) {
                return@WorkspaceAction ActionResult.Failed(NONE_WITHIN, e.message ?: "no point that near")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "nothing to measure to")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            GRID, "Grid",
            "Adds a layer to the open project: a grid of squares of metres (at least 1, at most 100000), or with points the points at " +
                "their centres, over the box around the saved features of a layer, lined up on whole multiples of metres in a projection " +
                "centred on the layer and taken back into the layer's CRS, with the row (from the north) and column (from the west) of " +
                "each in fields named in the language given (行 and 列 for zh, row and column for en), named name (numbered when taken; " +
                "the layer's name and _grid unless given). With touching, only the squares that touch a feature (a point or line in or " +
                "across it, or the square in an area; with points, their centres). Fails with too_many_cells past 10000 cells in the " +
                "box. The layer may have no unsaved " +
                "edits. Saved at once, not undone",
            Risk.EDIT, GRID_PARAMS, """{"layer": "工作区", "metres": 500, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val points = (p["points"] as? JsonPrimitive)?.booleanOrNull ?: false
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_grid"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val touching = (p["touching"] as? JsonPrimitive)?.booleanOrNull ?: false
            try {
                gridLayer(project, layer, metres, points, name, language, touching)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_BUFFER, e.message ?: "nothing to lay a grid over")
            } catch (e: TooManyCells) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_CELLS, e.message ?: "too many cells")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            HULL, "Convex hull",
            "Adds a layer of areas to the open project: the convex hull (the smallest area with no inward corner that holds them) of " +
                "the saved features of a layer, of all of them, or of those of each value of field by (those with no value one more), " +
                "with the value of by and the number of features in a field named in the language given (要素数 for zh, features for " +
                "en; numbered when by has that name), in the layer's CRS, taken in the layer's own coordinates, named name (numbered " +
                "when taken; the layer's name and _hull unless given). Features that span no area (fewer than three points, or all on " +
                "a line) are left out. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, HULL_PARAMS, """{"layer": "野外点", "by": "岩性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_hull"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                hullLayer(project, layer, by, name, language)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area spanned")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            COLLECT, "Collect into multipart",
            "Adds a layer of multipart features to the open project: the parts of the saved features of a layer put together, of " +
                "all of them in one, or of those of each value of field by (those with no value one more), in the order they were " +
                "added, such as all the outcrops of one rock unit as one feature, with the value of by and the number of features in " +
                "a field named in the language given (要素数 for zh, features for en; numbered when by has that name), in the layer's " +
                "CRS, named name (numbered when taken; the layer's name and _collected unless given). The parts are put together as " +
                "they are, not joined: areas that overlap stay overlapping. Features with no geometry are left out. Fails with " +
                "not_same_kind when the parts are not all points, all lines or all areas. The layer may have no unsaved edits. Saved " +
                "at once, not undone",
            Risk.EDIT, COLLECT_PARAMS, """{"layer": "地层", "by": "岩性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_collected"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                collectLayer(project, layer, by, name, language)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature with a position")
            } catch (e: NotSameKind) {
                return@WorkspaceAction ActionResult.Failed(NOT_SAME_KIND, e.message ?: "not the same kind")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            MEAN_CENTRE, "Mean centres",
            "Adds a layer of points to the open project: the mean centre of the saved features of a layer, each counted once at " +
                "its centre (of area, of length, or the mean of its points), of all of them, or of those of each value of field by " +
                "(those with no value one more), such as where the samples of each rock unit are on the whole, worked out in metres " +
                "in a projection centred on the layer, with the value of by, the number of features and the standard distance in " +
                "metres (how far the centres are from it, as the square root of the mean square) in fields named in the language " +
                "given (要素数 and 标准距离_米 for zh, features and std_distance_m for en; numbered when by has that name), in the " +
                "layer's CRS, named name (numbered when taken; the layer's name and _mean unless given). With weight, a field, each " +
                "feature counts as much as the number in it (a number or text that reads as one, 0 or more), such as samples by " +
                "their grade; features with no such number are left out and left_out says how many, and groups whose weights add " +
                "up to 0 are left out too. Features with no position are left out. Fails with no_field for a weight field the layer " +
                "does not have. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, MEAN_CENTRE_PARAMS, """{"layer": "采样点", "by": "岩性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_mean"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val weight = (p["weight"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val leftOut = try {
                meanCentreLayer(project, layer, by, name, language, weight).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature with a position")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            ELLIPSE, "Standard deviational ellipses",
            "Adds a layer of areas to the open project: the ellipse of one standard deviation of the saved features of a layer, " +
                "each counted once at its centre (of area, of length, or the mean of its points), of all of them, or of those of each " +
                "value of field by (those with no value one more), along the way they spread most and across it, such as which way " +
                "the samples of each rock unit trend, worked out in metres in a projection centred on the layer and drawn with 72 " +
                "sides, with the value of by, the number of features, the standard deviations along and across in metres and the " +
                "azimuth of the way along (from north, 0 up to 180) in fields named in the language given (要素数, 长半轴_米, 短半轴_米 " +
                "and 长轴方位角 for zh, features, major_m, minor_m and azimuth for en; numbered when by has that name), in the layer's " +
                "CRS, named name (numbered when taken; the layer's name and _ellipse unless given). Groups of fewer than three " +
                "features or all on one line are left out: left_out says how many. The layer may have no unsaved edits. Saved at " +
                "once, not undone",
            Risk.EDIT, HULL_PARAMS, """{"layer": "采样点", "by": "岩性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_ellipse"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                ellipseLayer(project, layer, by, name, language).second
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no ellipse")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            JOIN_LINES, "Join lines that meet",
            "Adds a layer of lines to the open project: the saved lines of a layer (each part of a multipart line on its own) joined " +
                "where they meet end to end two at a time (the ends at exactly the same place; turned round where needed), of all of " +
                "them or of those of each value of field by (those with no value one more), such as a fault drawn in several pieces " +
                "made one line. Where three lines or more meet, or a line ends alone, a joined line stops; a run that closes on itself " +
                "becomes a closed line. With the value of by and how many pieces each line is made of in a field named in the " +
                "language given (段数 for zh, pieces for en; numbered when by has that name), in the layer's CRS, named name " +
                "(numbered when taken; the layer's name and _joined unless given). Only for a layer of lines; the layer may have no " +
                "unsaved edits. Saved at once, not undone",
            Risk.EDIT, HULL_PARAMS, """{"layer": "断层", "by": "断层名", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_joined"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                joinLinesLayer(project, layer, by, name, language)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            VERTICES, "Vertices to points",
            "Adds a layer of points to the open project: each vertex of each saved line or area of a layer (part after part, ring " +
                "after ring; the point that closes a ring left out), with the feature's values and its place along the feature (1 for " +
                "the first) in a field named in the language given (折点序号 for zh, vertex for en; numbered when the layer has that " +
                "field), in the layer's CRS, named name (numbered when taken; the layer's name and _vertices unless given). Not for a " +
                "layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "路线", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_vertices"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                vertexLayer(project, layer, name, language)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no vertex")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CROSSINGS, "Line crossings",
            "Adds a layer of points to the open project: where the saved lines (or edges of areas) of layer cross or touch those of " +
                "with (the same layer when with is not given: two different features), each pair of features once, with the values of " +
                "the layer's feature and those of the other in fields named after with and an underscore before their own names " +
                "(numbered when taken), in the layer's CRS, named name (numbered when taken; the layer's name and _crossings unless " +
                "given). Fails with no_crossing when none crosses and too_many_points past 10000. Not for layers of points; neither " +
                "may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, CROSSINGS_PARAMS, """{"layer": "断层", "with": "地层界线", "name": "交点"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val with = (p["with"] as? JsonPrimitive)?.contentOrNull ?: layer
            for (l in listOf(layer, with)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_crossings"
            try {
                crossingLayer(project, layer, with, name)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            } catch (e: NoCrossing) {
                return@WorkspaceAction ActionResult.Failed(NO_CROSSING, e.message ?: "no crossing")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SEGMENTS, "Split into segments",
            "Adds a layer of lines to the open project: each segment of each saved line or edge of an area of a layer (from one " +
                "vertex to the next; one whose two ends are the same place left out), with the feature's values, its place along the " +
                "feature (1 for the first), the bearing from its first end to its second in degrees clockwise from true north (0 to " +
                "360) and its length in metres along the ellipsoid, in fields named in the language given (线段序号, 方位角_度, 长度_米 " +
                "for zh, segment, azimuth_deg, length_m for en; numbered when the layer has them), as x and y only, in the layer's CRS, " +
                "named name (numbered when taken; the layer's name and _segments unless given). Fails with too_many_points past 50000. " +
                "Not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "构造线", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_segments"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                segmentLayer(project, layer, name, language)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no segment")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many segments")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            ONTO_LINE, "Points onto a line",
            "Adds a layer of points to the open project: each saved point of layer moved to the nearest place on the nearest saved " +
                "line or edge of an area of to, such as samples onto a section line, with its values, how far it was from it and how " +
                "far along that line from its start, in metres, which side of the line it was on going the way the line runs, and the " +
                "values of that line's feature in fields named after to and an underscore before their own names (numbered when " +
                "taken). The added fields are named in the language given: 离线距离_米, 沿线距离_米, 在线的哪边 (左, 右) for zh, " +
                "offset_m, along_m, side (left, right) for en. Worked out in metres around the two layers, in layer's CRS, named name " +
                "(numbered when taken; the layer's name and _onto unless given). Fails with no_area when to has no line. Neither may " +
                "have unsaved edits. Saved at once, not undone",
            Risk.EDIT, ONTO_LINE_PARAMS, """{"layer": "化探样", "to": "剖面线", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val to = p.getValue("to").jsonPrimitive.content
            for (l in listOf(layer, to)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_onto"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                ontoLineLayer(project, layer, to, name, language)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            } catch (e: NoArea) {
                return@WorkspaceAction ActionResult.Failed(NO_AREA, e.message ?: "no line")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CUT_AT_POINTS, "Cut lines at points",
            "Adds a layer of lines to the open project: the saved lines of layer cut where a saved point of at lies within metres " +
                "(0 to 100; 1 unless given) of them, at the place on the line nearest the point, such as a route cut at its stations, " +
                "each piece a feature with the line's values and its place along the line (1 for the first) in a field named in the " +
                "language given (段序号 for zh, piece for en; numbered when taken); a line no point cuts is copied as it was, a piece " +
                "keeps x and y only. Worked out in metres around the two layers, in layer's CRS, named name (numbered when taken; the " +
                "layer's name and _cut unless given). Fails with not_lines for a layer of no lines, not_points for an at of no points " +
                "and no_cut when no point is near enough a line. Neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, CUT_AT_POINTS_PARAMS, """{"layer": "路线", "at": "野外点", "metres": 1, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val at = p.getValue("at").jsonPrimitive.content
            for (l in listOf(layer, at)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: 1.0
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_cut"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                cutLayer(project, layer, at, metres, name, language)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing")
            } catch (e: NoCut) {
                return@WorkspaceAction ActionResult.Failed(NO_CUT, e.message ?: "no cut")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            RANDOM_POINTS, "Random points",
            "Adds a layer of points to the open project: count (1 to 1000; 10 unless given) points taken at random, evenly by ground " +
                "area, in each saved area of a layer, such as for where to sample, with the area's values and the point's number within " +
                "its area (1 for the first) in a field named in the language given (随机点序号 for zh, random_point for en; numbered when " +
                "taken), in the layer's CRS, named name (numbered when taken; the layer's name and _random unless given). The same seed " +
                "gives the same points. An area too thin to place a point in after many tries gets fewer: left_out says how many points " +
                "were not placed. With min_distance (metres, over 0 and at most 100000; out_of_range otherwise) no two points, in one area " +
                "or two, are nearer, and the points that cannot be placed that far apart count in left_out too. Fails with not_areas " +
                "for a layer of no areas and too_many_points past 10000 in all. The layer may " +
                "have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, RANDOM_POINTS_PARAMS, """{"layer": "地块", "count": 5, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val count = (p["count"] as? JsonPrimitive)?.intOrNull ?: 10
            val seed = (p["seed"] as? JsonPrimitive)?.longOrNull
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_random"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val apart = (p["min_distance"] as? JsonPrimitive)?.doubleOrNull
            if (apart != null && !(apart > 0.0 && apart <= MAX_BUFFER_METRES)) {
                return@WorkspaceAction ActionResult.Failed(OUT_OF_RANGE, "min_distance must be over 0 and at most $MAX_BUFFER_METRES m")
            }
            val leftOut = try {
                randomPointsLayer(project, layer, count, seed, name, language, apart).second
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            RANDOM_SUBSET, "Random subset",
            "Adds a copy of some of a layer to the open project: count (1 to 10000) of its saved features taken at random, such as a " +
                "share of the samples to check again, all of them when it has no more, with their values, in the order they were added, " +
                "in the layer's CRS, named name (numbered when taken; the layer's name and _subset unless given). The same seed takes the " +
                "same ones. With by, count are taken from the features of each value of that field on their own (no value is one more; " +
                "no_field when the layer lacks it). taken says how many it took. Fails with nothing_to_simplify for a layer with no saved feature and " +
                "out_of_range for a count past those bounds. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, RANDOM_SUBSET_PARAMS, """{"layer": "采样点", "count": 10}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val count = p.getValue("count").jsonPrimitive.intOrNull ?: 0
            if (count !in 1..MAX_SUBSET) return@WorkspaceAction ActionResult.Failed(OUT_OF_RANGE, "count must be 1 to $MAX_SUBSET")
            val seed = (p["seed"] as? JsonPrimitive)?.longOrNull
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_subset"
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val taken = try {
                randomSubsetLayer(project, layer, count, seed, name, by).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature")
            }
            ActionResult.Done(JsonObject(about(project) + ("taken" to JsonPrimitive(taken))))
        },
        WorkspaceAction(
            THIN, "Thin points",
            "Adds a layer of points to the open project: the saved point features of a layer, in the order they were added, each " +
                "kept unless one kept before it lies closer than metres (more than 0, at most 10000; by the feature's first point, " +
                "measured in a projection in metres centred on the layer), such as to keep one of the points taken again and again at " +
                "one place, with their values, in the layer's CRS, named name (numbered when taken; the layer's name and _thinned unless " +
                "given). With by, the points of each value of that field (no value is one more) are thinned on their own, so that points " +
                "of two values never thin each other (no_field when the layer lacks it). left_out says how many were left out for lying " +
                "too close; those with no position are left out too. Fails with not_points for a layer of no points. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, THIN_PARAMS, """{"layer": "野外点", "metres": 5}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_thinned"
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull
            val leftOut = try {
                thinLayer(project, layer, metres, name, by).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            DEDUPE, "Leave out repeated features",
            "Adds a layer to the open project: the saved features of a layer, in the order they were added, less each one with " +
                "the same geometry and the same values as one before it (with shape_only true, the same geometry whatever the " +
                "values), such as a point recorded twice or a layer imported twice into one; features with no geometry are all kept. " +
                "With their values, in the layer's CRS, named name (numbered when taken; the layer's name and _deduped unless given). " +
                "left_out says how many were left out. Fails with no_duplicates when none repeats. The layer may have no unsaved " +
                "edits. Saved at once, not undone",
            Risk.EDIT, DEDUPE_PARAMS, """{"layer": "野外点", "shape_only": true}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val shapeOnly = (p["shape_only"] as? JsonPrimitive)?.booleanOrNull ?: false
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_deduped"
            val leftOut = try {
                dedupeLayer(project, layer, shapeOnly, name).second
            } catch (e: NoDuplicates) {
                return@WorkspaceAction ActionResult.Failed(NO_DUPLICATES, e.message ?: "none repeats")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            REPROJECT, "Reproject layer",
            "Adds a layer to the open project: the saved features of a layer with their coordinates moved into srs (as GDAL " +
                "reads it: EPSG:4549, WKT, a PROJ string), such as field points in longitude and latitude made into a Gauss-Krüger " +
                "zone to hand on; a third coordinate stays as it was. With their values and the layer's kind of geometry, named name " +
                "(numbered when taken; the layer's name and _reprojected unless given). A feature with a position that cannot be " +
                "moved is left out, and left_out says how many; features with no geometry are kept. Fails with same_crs when the " +
                "layer is already in srs, and unknown_crs for a CRS GDAL does not read. The layer may have no unsaved edits. Saved " +
                "at once, not undone",
            Risk.EDIT, REPROJECT_PARAMS, """{"layer": "野外点", "srs": "EPSG:4549"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val srs = p.getValue("srs").jsonPrimitive.content.trim()
            if (srs.isEmpty() || runCatching { Crs.describe(srs) }.isFailure) {
                return@WorkspaceAction ActionResult.Failed(UNKNOWN_CRS, "GDAL does not read the CRS $srs")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_reprojected"
            val leftOut = try {
                reprojectLayer(project, layer, srs, name).second
            } catch (e: SameCrs) {
                return@WorkspaceAction ActionResult.Failed(SAME_CRS, e.message ?: "already in that CRS")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            FILL_HOLES, "Fill holes",
            "Adds a layer of areas to the open project: the saved areas of a layer with their holes filled, or with below " +
                "(square metres, more than 0, at most 100000000) only the holes smaller than that, measured on the sphere whatever " +
                "the layer's CRS, such as the slivers left inside a digitised outcrop; areas with no hole are copied as they are. " +
                "With their values, in the layer's CRS, named name (numbered when taken; the layer's name and _filled unless given). " +
                "filled says how many holes were filled. Fails with not_areas for a layer of no areas and no_holes when no hole is " +
                "filled. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, FILL_HOLES_PARAMS, """{"layer": "地层", "below": 500}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val below = (p["below"] as? JsonPrimitive)?.doubleOrNull
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_filled"
            val filled = try {
                fillHolesLayer(project, layer, below, name).second
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoHoles) {
                return@WorkspaceAction ActionResult.Failed(NO_HOLES, e.message ?: "no hole")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature")
            }
            ActionResult.Done(JsonObject(about(project) + ("filled" to JsonPrimitive(filled))))
        },
        WorkspaceAction(
            DROP_SMALL, "Leave out small areas",
            "Adds a layer of areas to the open project: the saved areas of a layer less each area (a polygon, or a part of a " +
                "multipolygon) under below square metres (more than 0, at most 100000000), its holes taken off, measured on the " +
                "sphere whatever the layer's CRS, such as the specks left by tracing a map or by an overlay; a feature with no part " +
                "left is left out, one with no geometry kept. With their values, in the layer's CRS, named name (numbered when taken; " +
                "the layer's name and _large unless given). left_out says how many areas were left out. Fails with not_areas for a " +
                "layer of no areas and no_small_areas when none is under below. The layer may have no unsaved edits. Saved at once, " +
                "not undone",
            Risk.EDIT, DROP_SMALL_PARAMS, """{"layer": "地层", "below": 100}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val below = p.getValue("below").jsonPrimitive.double
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_large"
            val leftOut = try {
                dropSmallAreasLayer(project, layer, below, name).second
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NoSmallAreas) {
                return@WorkspaceAction ActionResult.Failed(NO_SMALL_AREAS, e.message ?: "none small")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            CLUSTER, "Cluster points",
            "Adds a layer of points to the open project: the saved point features of a layer, with their values and the number of " +
                "their cluster by DBSCAN (a point with at least least points, itself among them, within metres starts or grows a " +
                "cluster, and so do those near it in turn; numbered from 1 in the order of their first point; empty for a point in none), " +
                "such as where samples bunch, by the feature's first point, measured in a projection in metres centred on the layer, in " +
                "a field named in the language given (聚类号 for zh, cluster for en; numbered when taken), in the layer's CRS, named name " +
                "(numbered when taken; the layer's name and _clusters unless given). metres is more than 0, at most 10000; least is 1 to " +
                "1000, 3 unless given. clusters says how many clusters there are. Fails with not_points for a layer of no points. The " +
                "layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CLUSTER_PARAMS, """{"layer": "化探样", "metres": 200, "least": 3, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.double
            val least = (p["least"] as? JsonPrimitive)?.intOrNull ?: 3
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_clusters"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val clusters = try {
                clusterLayer(project, layer, metres, least, name, language).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            }
            ActionResult.Done(JsonObject(about(project) + ("clusters" to JsonPrimitive(clusters))))
        },
        WorkspaceAction(
            SMOOTH, "Smooth",
            "Adds a layer to the open project: the saved lines or areas of a layer with their corners cut times times (1 to 5; each " +
                "time a segment gives the points a quarter and three quarters along it), so they bend smoothly; open lines keep their " +
                "two ends and rings stay closed. With the feature's values, as x and y only (a height is left out), in the layer's CRS, " +
                "named name (numbered when taken; the layer's name and _smooth unless given). Not for a layer of points; the layer may " +
                "have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, SMOOTH_PARAMS, """{"layer": "地质界线", "times": 3}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val times = (p["times"] as? JsonPrimitive)?.intOrNull ?: 3
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_smooth"
            try {
                smoothLayer(project, layer, times, name)
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to smooth")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            VORONOI, "Thiessen polygons",
            "Adds a layer of areas to the open project: the Thiessen (Voronoi) polygon of each saved point of a layer, the place " +
                "nearer to it than to any other point, with the point's values, worked out in metres in a projection centred on the " +
                "layer within the box around the points with a margin of a tenth of its larger side (at least 100 metres), in the " +
                "layer's CRS, named name (numbered when taken; the layer's name and _voronoi unless given). A point feature of several " +
                "points goes by its first; a point at the very place of an earlier one is left out: left_out says how many. Fails with " +
                "too_many_points past 2000 points. Only for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "采样点", "name": "采样点_泰森多边形"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_voronoi"
            val leftOut = try {
                voronoiLayer(project, layer, name).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            DELAUNAY, "Delaunay triangles",
            "Adds a layer of areas to the open project: the Delaunay triangles between the saved points of a layer, those no point " +
                "lies inside the circle through the corners of, worked out in metres in a projection centred on the layer, each with " +
                "its number from 1 in a field named in the language given (序号 for zh, number for en), in the layer's CRS, named name " +
                "(numbered when taken; the layer's name and _delaunay unless given). A point feature of several points goes by its " +
                "first; a point at the very place of an earlier one is left out: left_out says how many. Fails with too_many_points " +
                "past 2000 points and nothing_to_simplify when the points span no area (fewer than three, or all on a line). Only for " +
                "a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "采样点", "name": "采样点_三角网", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_delaunay"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                delaunayLayer(project, layer, name, language).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            MIN_CIRCLE, "Smallest circles",
            "Adds a layer of areas to the open project: the smallest circle around each saved line or area of a layer, worked out " +
                "in metres in a projection centred on the layer and drawn with 72 sides, with the feature's values and the radius in " +
                "metres in a field named in the language given (半径_米 for zh, radius_m for en; numbered when taken), in the layer's " +
                "CRS, named name (numbered when taken; the layer's name and _circle unless given). Features whose vertices are all at " +
                "one place are left out: left_out says how many. With whole, one circle around all of them is made instead, with the " +
                "radius and no other values (left_out 0). Not for a layer of points; the layer may have no unsaved edits. Saved " +
                "at once, not undone",
            Risk.EDIT, WHOLE_LAYER_PARAMS, """{"layer": "地块", "name": "地块_外接圆", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_circle"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                circleLayer(project, layer, name, language, (p["whole"] as? JsonPrimitive)?.booleanOrNull == true).second
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line or area")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            ORIENTED_BOX, "Smallest turned rectangles",
            "Adds a layer of areas to the open project: the rectangle of least area around each saved line or area of a layer, " +
                "turned as it fits best (one side along a side of the convex hull), such as for the length, width and trend of an " +
                "outcrop or an orebody, worked out in metres in a projection centred on the layer, with the feature's values, the " +
                "length and width in metres and the azimuth of the long sides (from north, 0 up to 180) in fields named in the " +
                "language given (长_米, 宽_米 and 长轴方位角 for zh, length_m, width_m and azimuth for en; numbered when taken), in the " +
                "layer's CRS, named name (numbered when taken; the layer's name and _oriented unless given). Features that span no " +
                "area (a straight line) are left out: left_out says how many. With whole, one rectangle around all of them is made " +
                "instead, with its length, width and azimuth and no other values (left_out 0). Not for a layer of points; the layer " +
                "may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, WHOLE_LAYER_PARAMS, """{"layer": "矿体", "name": "矿体_最小矩形", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_oriented"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                orientedBoxLayer(project, layer, name, language, (p["whole"] as? JsonPrimitive)?.booleanOrNull == true).second
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            SHAPE, "Shape of areas",
            "Adds a layer of areas to the open project: a copy of the saved areas of a layer with their values and how each is " +
                "shaped: how round it is (4πA over the perimeter squared: 1 for a circle, about 0.785 for a square, near 0 for a long " +
                "thin strip), how many times longer than wide its smallest turned rectangle is, worked out in metres in a projection " +
                "centred on the layer, and which way that rectangle's long side runs (0 up to 180 clockwise from north), in fields " +
                "named in the language given (紧凑度, 长宽比 and 长轴方位角 for zh, compactness, elongation and azimuth for en; " +
                "numbered when taken; empty for an area with no width), such as to tell long lenses from round stocks, in the layer's " +
                "CRS, named name (numbered when taken; the layer's name and _shape unless given). Only for a layer of areas; the " +
                "layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "岩体", "name": "岩体_形状", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_shape"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                shapeLayer(project, layer, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SHIFT, "Shift",
            "Adds a layer to the open project: a copy of the saved features of a layer, with their values, each moved east metres " +
                "east and north metres north on the ground (below 0 west and south; each at most ${MAX_SHIFT_METRES.toInt()}; not " +
                "both 0), such as a layer drawn a little off, measured in a projection in metres centred on the layer and taken back " +
                "into its CRS, named name (numbered when taken; the layer's name and _shifted unless given). Features with no position " +
                "stay as they are. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, SHIFT_PARAMS, """{"layer": "路线", "east": 12.5, "north": -3, "name": "路线_平移"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val east = p.getValue("east").jsonPrimitive.content.toDouble()
            val north = p.getValue("north").jsonPrimitive.content.toDouble()
            if (east == 0.0 && north == 0.0) return@WorkspaceAction ActionResult.Failed(NO_SHIFT, "east and north are both 0")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_shifted"
            try {
                shiftLayer(project, layer, east, north, name)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing with a position")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            ROTATE, "Rotate",
            "Adds a layer to the open project: a copy of the saved features of a layer, with their values, turned degrees clockwise " +
                "(below 0 anticlockwise; at most 360 either way; not 0 or a whole turn) about the middle of the layer's extent, such " +
                "as a sketch map drawn with north the wrong way, turned in a projection in metres centred on that middle and taken " +
                "back into its CRS, named name (numbered when taken; the layer's name and _rotated unless given). Features with no " +
                "position stay as they are. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, ROTATE_PARAMS, """{"layer": "草图", "degrees": 15, "name": "草图_旋转"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val degrees = p.getValue("degrees").jsonPrimitive.content.toDouble()
            if (degrees % 360.0 == 0.0) return@WorkspaceAction ActionResult.Failed(NO_ROTATION, "a turn of 0 or a whole turn changes nothing")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_rotated"
            try {
                rotateLayer(project, layer, degrees, name)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing with a position")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            OFFSET, "Parallel lines",
            "Adds a layer of lines to the open project: each line of each saved line of a layer (each part on its own) moved metres " +
                "to its left as drawn (below 0 to its right; at most ${MAX_SHIFT_METRES.toInt()} either way; not 0), each segment moved " +
                "square to itself and the moved segments joined where they meet (cut across at a bend sharper than they meet within " +
                "four times metres), such as a line parallel to a traverse or a fault, with the feature's values, measured in a " +
                "projection centred on the layer and taken back into its CRS, named name (numbered when taken; the layer's name and " +
                "_offset unless given). Bends tighter than metres may make a line cross itself. Only for a layer of lines; the layer may " +
                "have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, OFFSET_PARAMS, """{"layer": "路线", "metres": -20, "name": "路线_平行线"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val metres = p.getValue("metres").jsonPrimitive.content.toDouble()
            if (metres == 0.0) return@WorkspaceAction ActionResult.Failed(NO_SHIFT, "a line moved 0 m is the line")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_offset"
            try {
                offsetLayer(project, layer, metres, name)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SCALE, "Scale",
            "Adds a layer to the open project: a copy of the saved features of a layer, with their values, made factor times as large " +
                "(below 1 smaller; from 0.01 to 100; not 1) about the middle of the layer's extent, such as a sketch drawn to the wrong " +
                "scale, scaled in a projection in metres centred on that middle and taken back into its CRS, named name (numbered when " +
                "taken; the layer's name and _scaled unless given). Features with no position stay as they are. The layer may have no " +
                "unsaved edits. Saved at once, not undone",
            Risk.EDIT, SCALE_PARAMS, """{"layer": "草图", "factor": 0.5, "name": "草图_缩放"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val factor = p.getValue("factor").jsonPrimitive.content.toDouble()
            if (factor == 1.0) return@WorkspaceAction ActionResult.Failed(NO_SCALE, "a scale of 1 changes nothing")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_scaled"
            try {
                scaleLayer(project, layer, factor, name)
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing with a position")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            BEARING_LINES, "Bearing lines",
            "Adds a layer of lines to the open project: from each saved point feature of a layer (a multipoint's first point), a line " +
                "metres long (above 0, at most 100000) towards the bearing in its field (degrees clockwise from north; a number, or text " +
                "that reads as one), or centred on the point when both is true, such as the strike or dip direction of attitudes drawn " +
                "on the map, with the feature's values, laid out in a projection in metres centred on the layer and taken back into its " +
                "CRS, named name (numbered when taken; the layer's name and _bearings unless given). Points with no position or no " +
                "number in the field are left out: left_out says how many. Only for a layer of points without unsaved edits. Saved " +
                "at once, not undone",
            Risk.EDIT, BEARING_PARAMS, """{"layer": "产状", "field": "走向", "metres": 50, "both": true, "name": "产状_走向线"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val field = p.getValue("field").jsonPrimitive.content
            val metres = p.getValue("metres").jsonPrimitive.content.toDouble()
            val both = (p["both"] as? JsonPrimitive)?.booleanOrNull ?: false
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_bearings"
            val leftOut = try {
                bearingLayer(project, layer, field, metres, both, name).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            BEARING_POINTS, "Points by bearing and distance",
            "Adds a layer of points to the open project: from each saved point feature of layer (a multipoint's first point), the " +
                "point the distance in its distance field (metres, 0 to 100000) away towards the bearing in its bearing field " +
                "(degrees clockwise from north), each a number or text that reads as one, such as an outcrop seen 50 m north-east " +
                "of a station, with the feature's values, laid out in a projection in metres centred on the layer, in the layer's CRS, " +
                "named name (numbered when taken; the layer's name and _moved unless given). Features with no position or no such " +
                "number in either field are left out; left_out says how many. The layer holds points and may have no unsaved edits. " +
                "Saved at once, not undone",
            Risk.EDIT, BEARING_POINTS_PARAMS, """{"layer": "观察点", "bearing": "方位", "distance": "距离"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val bearing = p.getValue("bearing").jsonPrimitive.content
            val distance = p.getValue("distance").jsonPrimitive.content
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_moved"
            val leftOut = try {
                bearingPointLayer(project, layer, bearing, distance, name).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            LOCATE_ALONG, "Place by distance along lines",
            "Adds a layer of points to the open project: for each saved feature of layer (its geometry not used, so it may be a " +
                "table), a point the distance in its distance field (metres, a number or text that reads as one) along the first " +
                "saved line of lines (in its order) whose lines_field matches its field (matched as layer.join_fields does), from the " +
                "line's start, its parts walked one after the other, such as the beds measured along a section line, with the " +
                "feature's values, measured in a projection in metres centred on lines, in lines' CRS, named name (numbered when " +
                "taken; the layer's name and _placed unless given). A feature with no matching line, no distance, or a distance " +
                "below 0 or past the line's end gets no point; left_out says how many. lines holds lines; neither may have unsaved " +
                "edits. Saved at once, not undone",
            Risk.EDIT, LOCATE_ALONG_PARAMS,
            """{"layer": "分层", "field": "剖面号", "distance": "斜距", "lines": "剖面线", "lines_field": "剖面号"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val lines = p.getValue("lines").jsonPrimitive.content
            for (l in listOf(layer, lines)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val field = p.getValue("field").jsonPrimitive.content
            val distance = p.getValue("distance").jsonPrimitive.content
            val linesField = p.getValue("lines_field").jsonPrimitive.content
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_placed"
            val leftOut = try {
                locateAlongLayer(project, layer, field, distance, lines, linesField, name).second
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            COORDINATE_FIELDS, "Add coordinate fields",
            "Adds a copy of a point layer to the open project: each saved feature of layer with its values and the position of " +
                "its point (a multipoint's first point) in srs (as GDAL reads it: EPSG:4549, WKT, a PROJ string) in two more " +
                "number fields, such as Gauss-Krüger coordinates for field points kept in longitude and latitude: 东坐标 and 北坐标 " +
                "(easting and northing when language is en) to the millimetre for a projected srs, 经度 and 纬度 (longitude and " +
                "latitude) to 1e-8 degree otherwise, numbered when taken. The geometry stays in the layer's CRS. A point with no " +
                "position or one that cannot be moved into srs keeps them empty, and left_out says how many. Named name (numbered " +
                "when taken; the layer's name and _xy unless given). Fails with not_points for a layer of lines or areas, " +
                "unknown_crs for a CRS GDAL does not read and nothing_to_simplify for a layer with no saved feature. The layer may " +
                "have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COORDINATE_FIELDS_PARAMS, """{"layer": "野外点", "srs": "EPSG:4549"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val srs = p.getValue("srs").jsonPrimitive.content.trim()
            if (srs.isEmpty() || runCatching { Crs.describe(srs) }.isFailure) {
                return@WorkspaceAction ActionResult.Failed(UNKNOWN_CRS, "GDAL does not read the CRS $srs")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_xy"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "zh"
            val leftOut = try {
                coordinateFieldLayer(project, layer, srs, name, language).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no feature")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            JOIN_FIELDS, "Join fields by value",
            "Adds a copy of a layer to the open project: each saved feature of layer, with its values and those of the first saved " +
                "feature of other (in its order) whose other_field matches its field (text and text when the same once trimmed; a " +
                "number and a number or text when they read as the same number, so 1 matches \"1.0\" but text \"001\" does not match " +
                "text \"1\"; empty matches nothing), each field of other but other_field named with other's name and _ " +
                "in front (numbered when taken), empty for a feature with no match, in the layer's CRS, named name (numbered when " +
                "taken; the layer's name and _joined unless given). With matched_only a feature with no match is left out instead " +
                "(no_match when that leaves none). other's geometry is not used. left_out says how many features found no match. " +
                "Neither layer may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, JOIN_FIELDS_PARAMS, """{"layer": "采样点", "field": "样号", "other": "化验结果", "other_field": "样品编号"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val other = p.getValue("other").jsonPrimitive.content
            for (l in listOf(layer, other)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val field = p.getValue("field").jsonPrimitive.content
            val otherField = p.getValue("other_field").jsonPrimitive.content
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_joined"
            val leftOut = try {
                val matchedOnly = (p["matched_only"] as? JsonPrimitive)?.booleanOrNull ?: false
                fieldJoinLayer(project, layer, field, other, otherField, name, matchedOnly).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NoMatch) {
                return@WorkspaceAction ActionResult.Failed(NO_MATCH, e.message ?: "no match")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            HUB_LINES, "Hub lines",
            "Adds a layer of lines to the open project: from each saved point of layer (a multipoint by its first point) to the first " +
                "saved point of other (in its order) whose other_field matches its field, matched as layer.join_fields does, such as " +
                "from each sample to the station it was taken at. Each line has the point's values and those of the point it goes to, " +
                "each field of other but other_field named with other's name and _ in front (numbered when taken), and its length in " +
                "metres along the WGS84 ellipsoid to the centimetre (长度_米, or length_m when language is en). In the layer's CRS, " +
                "named name (numbered when taken; the layer's name and _hub_lines unless given). left_out says how many points got " +
                "no line. Both layers hold points and neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, HUB_LINES_PARAMS, """{"layer": "样品", "field": "点号", "other": "观察点", "other_field": "点号"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val other = p.getValue("other").jsonPrimitive.content
            for (l in listOf(layer, other)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val field = p.getValue("field").jsonPrimitive.content
            val otherField = p.getValue("other_field").jsonPrimitive.content
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_hub_lines"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "zh"
            val leftOut = try {
                hubLineLayer(project, layer, field, other, otherField, name, language).second
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            JOIN_LOCATION, "Join fields by location",
            "Adds a copy of a layer of points to the open project: each saved point feature of layer, with its values and those of the " +
                "first saved area of areas (in its order) that its first point lies within (a point right on an edge may fall either way), " +
                "each field of areas named with areas' name and _ in front (numbered when taken), empty for a point in no area, such as " +
                "the map unit each sample lies in, in the layer's CRS, named name (numbered when taken; the layer's name and _located unless " +
                "given). With matched_only a point in no area is left out instead (no_match when that leaves none). left_out says how " +
                "many points lie in no area. layer holds points and areas holds areas; neither may have unsaved " +
                "edits. Saved at once, not undone",
            Risk.EDIT, JOIN_LOCATION_PARAMS, """{"layer": "采样点", "areas": "地质图"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val areas = p.getValue("areas").jsonPrimitive.content
            for (l in listOf(layer, areas)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_located"
            val matchedOnly = (p["matched_only"] as? JsonPrimitive)?.booleanOrNull ?: false
            val leftOut = try {
                locationJoinLayer(project, layer, areas, name, matchedOnly).second
            } catch (e: NoMatch) {
                return@WorkspaceAction ActionResult.Failed(NO_MATCH, e.message ?: "no match")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            APPARENT_DIP, "Apparent dip in a section",
            "Adds a copy of a layer to the open project: each saved feature of layer with its values and the apparent dip, to a " +
                "tenth of a degree, in a section running towards azimuth (degrees clockwise from north, 0 to 360) of the plane of its " +
                "fields dip_direction and dip (numbers, or text that reads as one; tan apparent = tan dip × |cos of the angle between " +
                "the dip direction and the section|), with the way it dips along the section (azimuth, or azimuth plus 180 below 360), " +
                "in fields named in the language given (视倾角, 视倾向 for zh; apparent_dip, apparent_dip_direction for en; numbered " +
                "when taken), both empty where a value is missing, the dip is outside 0 to 90 or the dip direction outside 0 to 360, " +
                "in the layer's CRS, named name (numbered when taken; the layer's name and _apparent unless given). left_out says how " +
                "many features got none. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, APPARENT_DIP_PARAMS, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "azimuth": 45, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val dipDirection = p.getValue("dip_direction").jsonPrimitive.content
            val dip = p.getValue("dip").jsonPrimitive.content
            val azimuth = p.getValue("azimuth").jsonPrimitive.content.toDouble()
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_apparent"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                apparentDipLayer(project, layer, dipDirection, dip, azimuth, name, language).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            ATTITUDE_MEAN, "Mean attitudes",
            "Adds a layer of points to the open project: the Fisher mean of the planes of fields dip_direction and dip (numbers, " +
                "or text that reads as one) of the saved features of layer, each counted by its pole in the lower hemisphere, of all " +
                "of them, or of those of each value of field by (those with no value one more), such as the mean bedding of each " +
                "rock unit, placed at the mean of their centres, with the value of by, the number of planes, the mean dip direction " +
                "and dip, Fisher's precision k (empty when every plane is the same) and alpha95, the half-angle in degrees of the " +
                "cone the true mean lies in at 95% (empty for one plane or planes too scattered), to a tenth, in fields named in the " +
                "language given (产状数, 平均倾向, 平均倾角, 集中度_k and α95 for zh; attitudes, mean_dip_direction, mean_dip, fisher_k and " +
                "alpha95 for en; numbered when by has that name), in the layer's CRS, named name (numbered when taken; the layer's " +
                "name and _attitudes unless given). Features with no position, no value, a dip outside 0 to 90 or a dip direction " +
                "outside 0 to 360 are left out: left_out says how many. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, ATTITUDE_MEAN_PARAMS, """{"layer": "产状", "dip_direction": "倾向", "dip": "倾角", "by": "地层", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val dipDirection = p.getValue("dip_direction").jsonPrimitive.content
            val dip = p.getValue("dip").jsonPrimitive.content
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_attitudes"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                attitudeMeanLayer(project, layer, dipDirection, dip, by, name, language).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no usable attitude")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            FOLD_AXIS, "Fold axes (π-axis)",
            "Adds a layer of points to the open project: the π-axis of the planes of fields dip_direction and dip (numbers, or " +
                "text that reads as one) of the saved features of layer, the line they most nearly all contain, as a fold's hinge " +
                "is contained by the beds folded round it (the eigenvector of the least eigenvalue of the orientation matrix of " +
                "their poles), of all of them, or of those of each value of field by (those with no value one more), such as the " +
                "hinge of each fold from the bedding on its limbs, placed at the mean of their centres, with the value of by, the " +
                "number of planes, and the axis's trend and plunge in degrees (plunging down; a level axis trends less than 180), to " +
                "a tenth, in fields named in the language given (产状数, 枢纽倾伏向 and 枢纽倾伏角 for zh; attitudes, axis_trend and " +
                "axis_plunge for en; numbered when by has that name), both empty for fewer than two planes or planes all about " +
                "parallel, in the layer's CRS, named name (numbered when taken; the layer's name and _axis unless given). Features " +
                "with no position, no value, a dip outside 0 to 90 or a dip direction outside 0 to 360 are left out: left_out says " +
                "how many. The layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, ATTITUDE_MEAN_PARAMS, """{"layer": "层理", "dip_direction": "倾向", "dip": "倾角", "by": "褶皱", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val dipDirection = p.getValue("dip_direction").jsonPrimitive.content
            val dip = p.getValue("dip").jsonPrimitive.content
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_axis"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                foldAxisLayer(project, layer, dipDirection, dip, by, name, language).second
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no usable attitude")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            NUMBER, "Number features by a field",
            "Adds a copy of a layer to the open project: each saved feature of layer with its values and a number counting up by 1 " +
                "from start (1 unless given; at most 1000000000 either way) in a field named in the language given (序号 for zh, " +
                "number for en; numbered when taken), in the order of field (as numbers when every value is one, else as text; from " +
                "the largest when descending; features with the same value, and those with no value last, in the order they were " +
                "added), or in the order they were added with no field, in the layer's CRS, named name (numbered when taken; the " +
                "layer's name and _numbered unless given). With prefix (1 to 20 characters), each gets a label instead, as text in a " +
                "field 编号 (label for en): the prefix and the number with zeros in front to three digits or as many as the largest has, " +
                "such as D001 to D120 for field points; start must then be 0 or more, and fails with out_of_range otherwise. The layer may " +
                "have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, NUMBER_PARAMS, """{"layer": "采样点", "field": "高程", "descending": true, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val field = (p["field"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
            val descending = (p["descending"] as? JsonPrimitive)?.booleanOrNull ?: false
            val start = (p["start"] as? JsonPrimitive)?.contentOrNull?.toDouble()?.toLong() ?: 1L
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_numbered"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val prefix = (p["prefix"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
            if (prefix != null && (prefix.length > MAX_NUMBER_PREFIX || start < 0)) {
                return@WorkspaceAction ActionResult.Failed(OUT_OF_RANGE, "a prefix has at most $MAX_NUMBER_PREFIX characters and numbers from 0 up")
            }
            try {
                numberedLayer(project, layer, field, descending, start, name, language, prefix)
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CUT_LENGTHS, "Cut lines into lengths",
            "Adds a layer of lines to the open project: each line of each saved line of a layer (each part on its own) cut into " +
                "pieces metres long (at least 1, at most 100000) from its start, the last piece what is left, with the feature's values, " +
                "the piece's number along its line (1 for the first) and its length in metres in fields named in the language given " +
                "(段号 and 长度_米 for zh, piece and length_m for en; numbered when taken), measured in a projection centred on the layer " +
                "and taken back into its CRS, named name (numbered when taken; the layer's name and _pieces unless given). Fails with " +
                "too_many_pieces past 10000 pieces. With parts (2 to 1000) each line is cut into that many pieces of the same length " +
                "instead, and metres is not needed; out_of_range for parts or metres outside their range, or neither given. Only for a " +
                "layer of lines; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CUT_LENGTHS_PARAMS, """{"layer": "路线", "metres": 100, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val parts = (p["parts"] as? JsonPrimitive)?.intOrNull
            val metres = (p["metres"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
            if (if (parts != null) parts !in 2..MAX_CUT_PARTS else !(metres >= 1 && metres <= MAX_BUFFER_METRES)) {
                return@WorkspaceAction ActionResult.Failed(OUT_OF_RANGE, "give metres from 1 to 100000, or parts from 2 to $MAX_CUT_PARTS")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_pieces"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                cutLengthLayer(project, layer, metres, name, language, parts)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            } catch (e: TooManyPieces) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_PIECES, e.message ?: "too many pieces")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            CHORDS, "Start to end lines",
            "Adds a layer of lines to the open project: a straight line from the start to the end of each saved line of a layer (of " +
                "each part of a multipart line), such as for the overall trend of a fault or a vein, with the line's values, the " +
                "straight distance and the length along the line in metres, how many times longer the line is (its sinuosity) and the " +
                "bearing from start to end in degrees clockwise from north (0 up to 360), worked out in metres in a projection centred " +
                "on the layer, in fields named in the language given (首尾距离_米, 线长_米, 曲折度 and 方位角 for zh, chord_m, " +
                "length_m, sinuosity and azimuth for en; numbered when taken), in the layer's CRS, named name (numbered when taken; " +
                "the layer's name and _chords unless given). Lines that end where they start are left out: left_out says how many. " +
                "Only for a layer of lines; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "断层", "name": "断层_首尾连线", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_chords"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                chordLayer(project, layer, name, language).second
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            INSCRIBED, "Largest circles inside areas",
            "Adds a layer of areas to the open project: the largest circle inside each saved area of a layer (in the widest of its " +
                "parts, keeping out of holes; found to within a thousandth of the area's longer side), such as how wide a dyke or a " +
                "lens is at its widest, worked out in metres in a projection centred on the layer and drawn with 72 sides, with the " +
                "feature's values and the radius in metres in a field named in the language given (半径_米 for zh, radius_m for en; " +
                "numbered when taken), in the layer's CRS, named name (numbered when taken; the layer's name and _inscribed unless " +
                "given). Areas with no width are left out: left_out says how many. Only for a layer of areas; the layer may have no " +
                "unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "岩脉", "name": "岩脉_内切圆", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_inscribed"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            val leftOut = try {
                inscribedLayer(project, layer, name, language).second
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            ENDPOINTS, "Line ends to points",
            "Adds a layer of points to the open project: the start and the end of each saved line of a layer (of each part of a " +
                "multipart line), such as the two ends of each trench or traverse, with the line's values and which end it is in a " +
                "field named in the language given (端点 holding 起点 or 终点 for zh, end holding start or end for en; numbered when " +
                "taken), in the layer's CRS, named name (numbered when taken; the layer's name and _ends unless given). Only for a " +
                "layer of lines; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, CHECK_PARAMS, """{"layer": "探槽", "name": "探槽_端点", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_ends"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                endpointsLayer(project, layer, name, language)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            ENVELOPE, "Bounding boxes",
            "Adds a layer of areas to the open project: the box around each saved line or area of a layer, lined up on the layer's " +
                "own x and y, with the feature's values, in the layer's CRS, named name (numbered when taken; the layer's name and " +
                "_box unless given). Features whose box has no width or height (a line straight along x or y) are left out: left_out " +
                "says how many. With whole, one box around all of them is made instead, with no values, such as the extent of a survey " +
                "(left_out 0). Not for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, ENVELOPE_PARAMS, """{"layer": "地块", "name": "地块_外接矩形"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_box"
            val leftOut = try {
                envelopeLayer(project, layer, name, (p["whole"] as? JsonPrimitive)?.booleanOrNull == true).second
            } catch (e: OnlyPoints) {
                return@WorkspaceAction ActionResult.Failed(ONLY_POINTS, e.message ?: "points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no box")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            REVERSE, "Reverse lines",
            "Adds a layer of lines to the open project: the saved lines of a layer, each running the other way (from its end to its " +
                "start; a multi-part line's parts last first), with the feature's values, in the layer's CRS, named name (numbered when " +
                "taken; the layer's name and _reversed unless given). Only for a layer of lines; the layer may have no unsaved edits. " +
                "Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "剖面线", "name": "剖面线_反向"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_reversed"
            try {
                reverseLayer(project, layer, name)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            BOUNDARIES, "Areas to lines",
            "Adds a layer of lines to the open project: the edges of each saved area of a layer (every ring, the holes' too, as one " +
                "multi-part line), with the feature's values, in the layer's CRS, named name (numbered when taken; the layer's name and " +
                "_boundaries unless given). Only for a layer of areas; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "地层", "name": "地层_边界线"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_boundaries"
            try {
                boundaryLayer(project, layer, name)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to turn into lines")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            POINT_LINES, "Points to lines",
            "Adds a layer of lines to the open project: the saved points of a layer joined in the order of the values of field order " +
                "(as numbers when every value is one, else as text, the empty ones last; the order they were added when not given), one " +
                "line for each value of field by (one for all when not given; the points with no value make one more), with the value of " +
                "by and the number of points in a field named in the language given (点数 for zh, points for en), in the layer's CRS, " +
                "named name (numbered when taken; the layer's name and _line unless given). A value with fewer than two points makes no " +
                "line. Only for a layer of points; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, POINT_LINES_PARAMS, """{"layer": "野外点", "order": "点名", "by": "路线", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val order = (p["order"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_line"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                pointLineLayer(project, layer, order, by, name, language)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no two points to join")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            POINT_STEPS, "Distance and azimuth from point to point",
            "Adds a layer of points to the open project: the saved points of a layer with a place (a multipoint by its first point) in " +
                "the order of the values of field order (as numbers when every value is one, else as text, the empty ones last; the order " +
                "they were added when not given), counted afresh for each value of field by (one run for all when not given), each with " +
                "its values, its number in the run from 1, the distance from the point before in metres to the centimetre, the azimuth " +
                "from it in degrees clockwise from north to a tenth, and the distance along the run so far, in fields named in the " +
                "language given (序号, 距上一点_米, 方位角 and 累计_米 for zh; step, from_previous_m, azimuth and along_m for en; numbered " +
                "when taken); the first of a run has no distance or azimuth and 0 along. Worked out in metres in a projection centred on " +
                "the layer (azimuths from grid north there), in the layer's CRS, named name (numbered when taken; the layer's name and " +
                "_steps unless given). Fails with nothing_to_simplify for fewer than two points. Only for a layer of points; the layer may " +
                "have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, POINT_LINES_PARAMS, """{"layer": "野外点", "order": "点名", "by": "路线", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val order = (p["order"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val by = (p["by"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_steps"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                pointStepLayer(project, layer, order, by, name, language)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "fewer than two points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LINES_TO_AREAS, "Closed lines to areas",
            "Adds a layer of areas to the open project: the area inside each saved line of a layer that ends where it starts (four " +
                "points or more, the last where the first is; each closed part of a multi-part line an area of its own), with the " +
                "feature's values, in the layer's CRS, named name (numbered when taken; the layer's name and _areas unless given). Lines " +
                "that do not close are left out: left_out says how many. Fails with no_closed_line when none closes. Only for a layer of " +
                "lines; the layer may have no unsaved edits. Saved at once, not undone",
            Risk.EDIT, COPY_PARAMS, """{"layer": "等高线", "name": "等高线_面"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_areas"
            val (_, leftOut) = try {
                areaLayer(project, layer, name)
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no line")
            } catch (e: NoClosedLine) {
                return@WorkspaceAction ActionResult.Failed(NO_CLOSED_LINE, e.message ?: "no closed line")
            }
            ActionResult.Done(JsonObject(about(project) + ("left_out" to JsonPrimitive(leftOut))))
        },
        WorkspaceAction(
            COUNT_POINTS, "Count points in areas",
            "Adds a layer of areas to the open project: each saved area of a layer, with its values and a field of how many saved " +
                "point features of another layer (points) lie within it (a feature of several points counts once when any of them does; " +
                "a point right on an edge may fall either way), named in the language given (点数 for zh, points for en; numbered when " +
                "the layer has that field), in the layer's CRS, named name (numbered when taken; the layer's name and _counted unless " +
                "given). layer holds areas, points holds points; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, COUNT_POINTS_PARAMS, """{"layer": "地块", "points": "野外点", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val points = p.getValue("points").jsonPrimitive.content
            for (l in listOf(layer, points)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_counted"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                countPointsLayer(project, layer, points, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            COUNT_BY, "Count points in areas by a field",
            "Adds a layer of areas to the open project: each saved area of a layer, with its values and, for each value of field " +
                "field of the saved point features of another layer (points; those with no value one more), a field of how many of " +
                "them with that value lie within it (a feature of several points counts once when any of them does; a point right on " +
                "an edge may fall either way), such as how many samples of each rock type each block holds, named field, _ and the " +
                "value (空值 or, in language en, no value, for none; numbered when taken), in the order of the values, in the layer's " +
                "CRS, named name (numbered when taken; the layer's name and _by_ and field unless given). At most 50 values. layer holds " +
                "areas, points holds points; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, COUNT_BY_PARAMS, """{"layer": "地块", "points": "采样点", "field": "岩性", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val points = p.getValue("points").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            for (l in listOf(layer, points)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_by_$field"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                countByLayer(project, layer, points, field, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: TooManyValues) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_VALUES, e.message ?: "too many values")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to count")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            DENSITY, "Point density in areas",
            "Adds a layer of areas to the open project: each saved area of a layer, with its values, how many saved point features " +
                "of another layer (points) lie within it (a feature of several points counts once when any of them does; a point right " +
                "on an edge may fall either way), its area in square kilometres (on a sphere of the Earth's mean radius, holes taken " +
                "away, to a millionth) and how many points that makes per square kilometre (to a hundredth; empty for no area), such " +
                "as how densely each block was sampled, in fields named in the language given (点数, 面积_平方公里 and 点密度_每平方公里 " +
                "for zh; points, area_km2 and points_per_km2 for en; numbered when taken), in the layer's CRS, named name (numbered " +
                "when taken; the layer's name and _density unless given). layer holds areas, points holds points; neither may have " +
                "unsaved edits. Saved at once, not undone",
            Risk.EDIT, COUNT_POINTS_PARAMS, """{"layer": "地块", "points": "采样点", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val points = p.getValue("points").jsonPrimitive.content
            for (l in listOf(layer, points)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_density"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                densityLayer(project, layer, points, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            IDW, "Interpolate to points (IDW)",
            "Adds a layer of points to the open project: each saved point feature of a layer (a multipoint by its first point), with " +
                "its values and the value of the numeric field field of the saved point features of another layer (samples; those with " +
                "no number left out) there, weighed by inverse distance to the power given (from 0.5 to 5; 2 unless given), a place " +
                "within a millimetre of samples taking their mean, to six decimals, such as grades between samples or on the centres of " +
                "a grid, in a field named 插值_ and the field (zh) or idw_ and the field (en; numbered when taken; empty for a point with " +
                "no place), measured in a projection in metres centred on the two layers, in the layer's CRS, named name (numbered when " +
                "taken; the layer's name and _idw unless given). Fails with too_many_points past 10000000 samples times points. Both " +
                "hold points; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, IDW_PARAMS, """{"layer": "格子中心点", "samples": "采样点", "field": "品位", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val samples = p.getValue("samples").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            for (l in listOf(layer, samples).distinct()) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val power = (p["power"] as? JsonPrimitive)?.doubleOrNull ?: 2.0
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_idw"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                idwLayer(project, layer, samples, field, power, name, language)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to weigh")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            THIESSEN_MEAN, "Area-weighted mean by Thiessen polygons",
            "Adds a layer of areas to the open project: each saved area of a layer, with its values, how many of the saved point " +
                "features of another layer (samples) with a number in field field (each by its first point; several at one place as " +
                "one, with their mean) have a Thiessen polygon reaching into it, and the mean of their numbers weighed by how much of " +
                "the area each polygon covers (the polygon method), to six decimals, both empty when none does, such as the mean grade " +
                "of each block, in fields named in the language given (样品数 and field_加权平均 for zh; samples and field_weighted_mean " +
                "for en; numbered when taken), worked out in metres in a projection centred on the two layers, in the layer's CRS, named " +
                "name (numbered when taken; the layer's name and _thiessen unless given). Fails with too_many_points past 2000 places of " +
                "samples. layer holds areas, samples holds points; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, THIESSEN_MEAN_PARAMS, """{"layer": "矿块", "samples": "采样点", "field": "品位", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val samples = p.getValue("samples").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            for (l in listOf(layer, samples).distinct()) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_thiessen"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                thiessenMeanLayer(project, layer, samples, field, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: MissingField) {
                return@WorkspaceAction ActionResult.Failed(NO_FIELD, e.message ?: "no field")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to weigh")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            NEAREST_NEIGHBOURS, "Average nearest neighbour",
            "Says whether the saved point features of a layer (each by its first point) cluster, keep apart or could lie at random: " +
                "count, the mean distance from each to its nearest other point (mean_distance_m), the mean distance points spread at " +
                "random would have (expected_m) over the area of the smallest rectangle round them (area_m2), their ratio (ratio, the " +
                "nearest neighbour index: below 1 clustered, above 1 apart), its z score (z) and pattern: clustered below z -1.96, " +
                "dispersed above 1.96, random in between (95% confidence), worked out in metres in a projection centred on the layer. " +
                "Fails with too_many_points past $MAX_NEIGHBOUR_POINTS points and nothing_to_simplify for fewer than three or points on " +
                "one line. The layer holds points and may have no unsaved edits; only read",
            Risk.VIEW, NEAREST_NEIGHBOURS_PARAMS, """{"layer": "野外点"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            require(project.layers.any { it.name == layer }) { "there is no layer $layer" }
            if (editing.isModified(layer)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $layer first")
            val index = try {
                nearestNeighbours(project, layer)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "too few points")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(index.toJson())
        },
        WorkspaceAction(
            KERNEL_DENSITY, "Kernel density at points",
            "Adds a layer of points to the open project: each saved point feature of a layer (a multipoint by its first point), with " +
                "its values and how many saved point features of another layer (points; each by its first point) there are per square " +
                "kilometre round it by a quartic kernel of radius metres (at least 1, at most 100000): each within the radius counts " +
                "3 / (π r²) × (1 − (d / r)²)², the nearer the more, to a thousandth, such as how thickly outcrops or samples lie round " +
                "the centres of a grid, in a field named in the language given (核密度_每平方公里 for zh, kde_per_km2 for en; numbered " +
                "when taken; empty for a point with no place), measured in a projection in metres centred on the two layers, in the " +
                "layer's CRS, named name (numbered when taken; the layer's name and _kde unless given). Fails with too_many_points past " +
                "10000000 points times points. Both hold points; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, KERNEL_DENSITY_PARAMS, """{"layer": "格子中心点", "points": "露头点", "metres": 500, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val points = p.getValue("points").jsonPrimitive.content
            val metres = p.getValue("metres").jsonPrimitive.double
            for (l in listOf(layer, points).distinct()) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_kde"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                kernelLayer(project, layer, points, metres, name, language)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no point")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LINE_DENSITY, "Line density at points",
            "Adds a layer of points to the open project: each saved point feature of a layer (a multipoint by its first point), with " +
                "its values and how many kilometres of the saved lines of another layer (lines) lie within metres of it (at least 1, at " +
                "most 100000) per square kilometre of that circle, to a thousandth, such as how thickly faults cut the ground round each " +
                "sample, in a field named in the language given (线密度_公里每平方公里 for zh, line_km_per_km2 for en; numbered when " +
                "taken; empty for a point with no place), measured in a projection in metres centred on the two layers, in the layer's " +
                "CRS, named name (numbered when taken; the layer's name and _line_density unless given). Fails with too_many_points past " +
                "10000000 segments times points. layer holds points, lines holds lines; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, LINE_DENSITY_PARAMS, """{"layer": "采样点", "lines": "断层", "metres": 1000, "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val lines = p.getValue("lines").jsonPrimitive.content
            val metres = p.getValue("metres").jsonPrimitive.double
            if (!(metres >= 1 && metres <= MAX_BUFFER_METRES)) {
                return@WorkspaceAction ActionResult.Failed(BUFFER_DISTANCE, "metres is at least 1 and at most ${MAX_BUFFER_METRES.toInt()}")
            }
            for (l in listOf(layer, lines).distinct()) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_line_density"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                lineDensityLayer(project, layer, lines, metres, name, language)
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "nothing to measure")
            } catch (e: TooManyPoints) {
                return@WorkspaceAction ActionResult.Failed(TOO_MANY_POINTS, e.message ?: "too many points")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            LINE_LENGTH, "Length of lines in areas",
            "Adds a layer of areas to the open project: each saved area of a layer, with its values and a field of how many metres (to " +
                "the centimetre) of the saved lines of another layer (lines; with a layer of areas, their edges) lie within it, such as " +
                "the length of faults in each block, named in the language given (线长_米 for zh, line_m for en; numbered when taken), " +
                "measured in a projection in metres centred on the two layers, in the layer's CRS, named name (numbered when taken; the " +
                "layer's name and _line_length unless given). layer holds areas, lines does not hold points; neither may have unsaved " +
                "edits. Saved at once, not undone",
            Risk.EDIT, LINE_LENGTH_PARAMS, """{"layer": "地块", "lines": "断层", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val lines = p.getValue("lines").jsonPrimitive.content
            for (l in listOf(layer, lines)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_line_length"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                lineLengthLayer(project, layer, lines, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotLines) {
                return@WorkspaceAction ActionResult.Failed(NOT_LINES, e.message ?: "not lines")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            SUMMARIZE, "Summarize points in areas",
            "Adds a layer of areas to the open project: each saved area of a layer, with its values, how many saved point features of " +
                "another layer (points) lie within it (a feature of several points once, when any of them does; a point right on an edge " +
                "may fall either way), and the mean, least, greatest and sum of their field (a field of points) over those whose value of it " +
                "is a number or text that reads as one, empty where none has, in fields named in the language given (点数, field_平均, " +
                "field_最小, field_最大, field_合计 for zh; points, field_mean, field_min, field_max, field_sum for en; numbered when taken), " +
                "in the layer's CRS, named name (numbered when taken; the layer's name and _summary unless given). layer holds areas, " +
                "points holds points; neither may have unsaved edits. Saved at once, not undone",
            Risk.EDIT, SUMMARIZE_PARAMS, """{"layer": "地块", "points": "野外点", "field": "品位", "language": "zh"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val points = p.getValue("points").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            for (l in listOf(layer, points)) {
                require(project.layers.any { it.name == l }) { "there is no layer $l" }
                if (editing.isModified(l)) return@WorkspaceAction ActionResult.Failed("unsaved", "save or discard the edits of $l first")
            }
            val name = (p["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: "${layer}_summary"
            val language = (p["language"] as? JsonPrimitive)?.contentOrNull ?: "en"
            try {
                summaryLayer(project, layer, points, field, name, language)
            } catch (e: NotAreas) {
                return@WorkspaceAction ActionResult.Failed(NOT_AREAS, e.message ?: "not areas")
            } catch (e: NotPoints) {
                return@WorkspaceAction ActionResult.Failed(NOT_POINTS, e.message ?: "not points")
            } catch (e: NothingToBuffer) {
                return@WorkspaceAction ActionResult.Failed(NOTHING_TO_SIMPLIFY, e.message ?: "no area")
            }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            EXPORT, "Export project",
            "Writes the open project's saved data, or one layer of it, to a new file in the export folder: GeoPackage, Shapefile (zip; shp-gbk has its text in GBK, " +
                "and says how many text values GBK cannot hold, which lose those characters: unencodable, with up to 3 unencodable_examples), " +
                "KML, KMZ with the photos, GeoJSON, CSV, Excel, GPX (points and lines) or DXF; a project's layers in a format of one layer go in a zip. " +
                "language (zh or en) names the coordinate columns of CSV and Excel",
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
            // GDAL makes nothing of a GeoPackage without layers, as a new project is.
            if (format != ExportFormat.GPKG && project.layers.isEmpty()) return@WorkspaceAction ActionResult.Failed("empty", "the project has no layers")
            if (format == ExportFormat.GPX && layers.none(Gpx(project)::holds)) {
                return@WorkspaceAction ActionResult.Failed(GPX_SHAPES, "GPX holds points and lines only")
            }
            val exports = Exports(projects.exports)
            // In GBK, the text it cannot hold is left out of the file: said, so the user knows.
            var lost: Exports.Unencodable? = null
            val write = { p: Project ->
                if (format == ExportFormat.SHP_GBK) lost = exports.unencodable(p, layer)
                exports.export(p, format, layer, language)
            }
            val file = if (projects.isOnline(project.name)) projects.exportable(project, write) else write(project)
            ActionResult.Done(
                buildJsonObject {
                    put("path", file.path)
                    lost?.let { l ->
                        put("unencodable", l.count)
                        putJsonArray("unencodable_examples") { l.examples.forEach { add(it) } }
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
            "Renames a field of a layer of the open project; its values stay, and the layer's style and label follow it. No layer may have unsaved edits",
            Risk.EDIT, FIELD_RENAME_PARAMS, """{"layer": "野外点", "field": "描述", "to": "备注"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            val to = p.getValue("to").jsonPrimitive.content.trim()
            unsaved()?.let { return@WorkspaceAction it }
            shared(project, layer, field)?.let { return@WorkspaceAction it }
            project.checkFieldRename(layer, field, to)
            val ended = changeFields(project, layer) { project.renameField(layer, field, to) }
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", to) }, endsUndo = ended)
        },
        WorkspaceAction(
            FIELD_DELETE, "Delete field",
            "Deletes a field of a layer of the open project with every value in it; it cannot be undone. No layer may have unsaved edits",
            Risk.DELETE, FIELD_DELETE_PARAMS, """{"layer": "野外点", "field": "备注"}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            val field = p.getValue("field").jsonPrimitive.content
            unsaved()?.let { return@WorkspaceAction it }
            shared(project, layer, field)?.let { return@WorkspaceAction it }
            project.checkFieldDelete(layer, field)
            val ended = changeFields(project, layer) { project.deleteField(layer, field) }
            ActionResult.Done(buildJsonObject { put("layer", layer); put("field", field) }, endsUndo = ended)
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
            "A layer of the open project: its fields with their types, ranges and options, how many features it has, as edited, and " +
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
                        for (f in store.fields) add(fieldJson(f).let { o -> if (ids[f.name] in waiting) JsonObject(o + ("unsent" to JsonPrimitive(true))) else o })
                    }
                    put("count", editing.features(layer)?.size?.toLong() ?: project.count(layer))
                    put("modified", editing.isModified(layer))
                    project.source(layer)?.let { put("source", it) }
                    // Only when asked: it reads every feature.
                    if (p.flag("extent") == true) {
                        val box = boxOf((editing.features(layer) ?: store.features()).map { it.geometry })
                        if (box == null) put("extent", JsonNull) else putJsonArray("extent") { box.forEach { add(it) } }
                    }
                },
            )
        },
        WorkspaceAction(
            LAYER_CREATE, "Create layer",
            "Adds a layer to the open project: like another layer (its fields, geometry type and CRS) or from a template " +
                "(field-point, field-line, field-polygon: a name and a description; track: those and when it started and ended, " +
                "its length in metres), its fields named in the language given",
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
                "on top. The layer may have no unsaved edits. Saved at once, not undone",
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
            unsaved()?.let { return@WorkspaceAction it }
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
            LAYER_STYLE, "Layer style",
            "Sets how a layer of the open project is drawn (ADR 0006): one colour (#rrggbb, or #rrggbbaa with its opacity), a point's size and a line's width in dp " +
                "(size 1 to 30, width 0.5 to 20), an area's fill opacity (0 to 1); attitude true draws each point's attitude as a symbol, for a point " +
                "layer with dip direction and dip fields; field with classes ([{value, color, scale}], scale 0.25 to 4 times the size or width) " +
                "colours by value, or with ranges by number; label names the labelling field, drawn label_size dp (8 to 32) in label_color from map zoom label_zoom (0 to 22) on; what is left out takes its default, an empty style " +
                "goes back to the default. Saved in the project at once, not undone",
            Risk.EDIT, STYLE_PARAMS, """{"layer": "野外点", "style": {"color": "#1e88e5", "size": 8}}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val layer = p.getValue("layer").jsonPrimitive.content
            project.setStyle(layer, p.getValue("style").jsonObject)
            // To the team as well, for a linked project (protocol v1 7.1).
            project.layers.firstOrNull { it.name == layer }?.id?.let { id -> project.data { Outbox.recordLayer(it, id, Outbox.STYLE, project.styles[id] ?: JsonNull) } }
            ActionResult.Done(about(project))
        },
        WorkspaceAction(
            BASEMAP_DISPLAY, "Basemap display", "Shows or hides a basemap under the layers (img: imagery, cia: its annotation) and sets its opacity",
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
            "Moves a layer or a group of the open project's layer list to a place (0 first, drawn on top) at the top or in a group " +
                "(into: the group's id; groups always go at the top); saved at once",
            Risk.EDIT, MOVE_PARAMS, """{"layer": "泉点", "into": "…", "index": 0}""",
        ) { p ->
            val project = checkNotNull(current) { "no project is open" }
            val before = project.layers.map { it.id }
            project.move(
                layer = (p["layer"] as? JsonPrimitive)?.contentOrNull,
                group = (p["group"] as? JsonPrimitive)?.contentOrNull,
                into = (p["into"] as? JsonPrimitive)?.contentOrNull,
                index = p.getValue("index").jsonPrimitive.content.toInt(),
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

    // A field as actions give it: its name, its type, and its range or options when it has them.
    private fun fieldJson(f: Field): JsonObject = buildJsonObject {
        put("name", f.name)
        put("type", f.type.name.lowercase())
        f.range?.let { put("range", it.toJson()) }
        f.options?.let { put("options", JsonArray(it.map(::JsonPrimitive))) }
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

    // Unsaved edits are saved or discarded before the project's file closes, as QGIS asks.
    private fun unsaved(): ActionResult.Failed? {
        val layers = editing.layersBeingEdited.filter(editing::isModified)
        return if (layers.isEmpty()) null else ActionResult.Failed("unsaved", "save or discard the edits of ${layers.joinToString()} first")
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
            for ((group, layers) in project.tree) {
                addJsonObject {
                    if (group == null) {
                        put("layer", layers.single().name)
                    } else {
                        put("group", group.id)
                        putJsonArray("layers") { layers.forEach { add(it.name) } }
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
                    put("visible", raster.display.visible)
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
            for ((id, display) in project.basemaps) {
                addJsonObject {
                    put("id", id)
                    put("visible", display.visible)
                    put("opacity", display.opacity)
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
        const val LIST = "project.list"
        const val CREATE = "project.create"
        const val OPEN = "project.open"
        const val CLOSE = "project.close"
        const val CURRENT = "project.current"
        const val FEATURES = "layer.features"
        const val STATS = "layer.stats"
        const val BUFFER = "layer.buffer"
        const val SIMPLIFY = "layer.simplify"

        /** A failure: a buffer's distance out of range. */
        const val BUFFER_DISTANCE = "buffer_distance"

        /** A failure: the layer has no feature with a position to buffer. */
        const val NOTHING_TO_BUFFER = "nothing_to_buffer"

        /** Simplify failures (making valid shares the last two): a tolerance out of range, a layer of points, a layer with no position. */
        const val SIMPLIFY_DISTANCE = "simplify_distance"
        const val ONLY_POINTS = "only_points"
        const val NOTHING_TO_SIMPLIFY = "nothing_to_simplify"

        const val CLIP = "layer.clip"
        const val MAKE_VALID = "layer.make_valid"
        const val CHECK = "layer.check"
        const val COVERAGE = "layer.check_coverage"
        const val CLEAN_COVERAGE = "layer.clean_coverage"
        const val EXPLODE = "layer.explode"
        const val SWAP_XY = "layer.swap_xy"
        const val SPLIT = "layer.split"
        const val MEASURE = "layer.measure"
        const val CENTROIDS = "layer.centroids"
        const val BOUNDARIES = "layer.boundaries"
        const val POINT_LINES = "layer.point_lines"

        /** The distance and azimuth from each point of a layer to the next, in order. */
        const val POINT_STEPS = "layer.point_steps"
        const val LINES_TO_AREAS = "layer.lines_to_areas"

        /** The points where the lines of two layers, or of one, cross. */
        const val CROSSINGS = "layer.crossings"
        const val SEGMENTS = "layer.segments"
        const val ONTO_LINE = "layer.onto_line"
        const val CUT_AT_POINTS = "layer.cut_at_points"
        const val RANDOM_POINTS = "layer.random_points"
        const val RANDOM_SUBSET = "layer.random_subset"
        const val THIN = "layer.thin"
        const val CLUSTER = "layer.cluster"
        const val LINE_LENGTH = "layer.line_length"
        const val DEDUPE = "layer.dedupe"

        /** layer.dedupe found no feature that repeats another. */
        const val NO_DUPLICATES = "no_duplicates"

        /** Reprojects a layer's saved features into a new layer. */
        const val REPROJECT = "layer.reproject"

        /** A layer is already in the CRS asked for. */
        const val SAME_CRS = "same_crs"

        /** A CRS that GDAL does not read. */
        const val UNKNOWN_CRS = "unknown_crs"

        /** Fills the holes of a layer's saved areas in a new layer. */
        const val FILL_HOLES = "layer.fill_holes"

        /** layer.fill_holes found no hole to fill. */
        const val NO_HOLES = "no_holes"

        /** Puts the parts of a layer's saved features together into multipart features in a new layer. */
        const val COLLECT = "layer.collect"

        /** Adds a layer of the lines of a layer joined where they meet end to end, of all or of each value of a field. */
        const val JOIN_LINES = "layer.join_lines"

        /** Adds a copy of a layer of areas with how round and how long each is and which way it runs. */
        const val SHAPE = "layer.shape"

        /** Adds a copy of a layer moved a number of metres east and north. */
        const val SHIFT = "layer.shift"

        /** layer.shift was asked to move a layer neither east nor north, or layer.offset to move lines by 0. */
        const val NO_SHIFT = "no_shift"

        /** Adds a layer of each line of a layer moved a number of metres to its left or right. */
        const val OFFSET = "layer.offset"

        /** Adds a copy of a layer made larger or smaller about its middle. */
        const val SCALE = "layer.scale"

        /** Adds a layer of lines from the points of a layer towards the bearing in a field. */
        const val BEARING_LINES = "layer.bearing_lines"
        const val BEARING_POINTS = "layer.bearing_points"
        const val LOCATE_ALONG = "layer.locate_along"
        const val COORDINATE_FIELDS = "layer.coordinate_fields"

        /** Adds a copy of a layer with the values of another layer's features that share a field's value. */
        const val JOIN_FIELDS = "layer.join_fields"
        const val HUB_LINES = "layer.hub_lines"

        /** Adds a copy of a layer with its features numbered in the order of a field. */
        const val NUMBER = "layer.number"

        /** Adds a copy of a layer of points with the values of the area each lies in. */
        const val JOIN_LOCATION = "layer.join_location"

        /** Adds a copy of a layer with the apparent dip of its planes in a section. */
        const val APPARENT_DIP = "layer.apparent_dip"

        /** Adds a layer of the Fisher mean of the attitudes of a layer, of all or by a field. */
        const val ATTITUDE_MEAN = "layer.attitude_mean"

        /** Adds a layer of the π-axis (fold hinge) of the attitudes of a layer, of all or by a field. */
        const val FOLD_AXIS = "layer.fold_axis"

        /** layer.scale was asked to scale a layer by 1. */
        const val NO_SCALE = "no_scale"

        /** Adds a copy of a layer turned a number of degrees about its middle. */
        const val ROTATE = "layer.rotate"

        /** layer.rotate was asked to turn a layer by nothing or a whole turn. */
        const val NO_ROTATION = "no_rotation"

        /** Adds a layer of each line of a layer cut into pieces a number of metres long. */
        const val CUT_LENGTHS = "layer.cut_lengths"

        /** layer.cut_lengths would make more than 10000 pieces. */
        const val TOO_MANY_PIECES = "too_many_pieces"

        /** Adds a layer of a straight line from the start to the end of each line of a layer. */
        const val CHORDS = "layer.chords"

        /** Adds a layer of the largest circle inside each area of a layer. */
        const val INSCRIBED = "layer.inscribed"

        /** Adds a layer of the start and end of each line of a layer. */
        const val ENDPOINTS = "layer.endpoints"

        /** Adds a layer of the standard deviational ellipse of the features of a layer, of all or of each value of a field. */
        const val ELLIPSE = "layer.ellipse"

        /** Adds a layer of the smallest turned rectangle around each line or area of a layer. */
        const val ORIENTED_BOX = "layer.oriented_box"

        /** Adds a layer of the mean centre of the features of a layer, of all or of each value of a field. */
        const val MEAN_CENTRE = "layer.mean_centre"

        /** Adds a layer of the smallest circle around each line or area of a layer. */
        const val MIN_CIRCLE = "layer.min_circle"

        /** Adds a layer of the Delaunay triangles between the points of a layer. */
        const val DELAUNAY = "layer.delaunay"

        /** Leaves the small areas of a layer out of a new layer. */
        const val DROP_SMALL = "layer.drop_small"

        /** layer.drop_small found no area small enough. */
        const val NO_SMALL_AREAS = "no_small_areas"

        /** A failure: no line crosses another. */
        const val NO_CROSSING = "no_crossing"

        /** Failure code: no point lies near enough a line to cut it. */
        const val NO_CUT = "no_cut"

        /** A copy of a layer's lines or areas with their corners cut, so they bend smoothly. */
        const val SMOOTH = "layer.smooth"

        /** The Thiessen (Voronoi) polygon of each point of a layer. */
        const val VORONOI = "layer.voronoi"

        /** The box around each feature of a layer, as an area. */
        const val ENVELOPE = "layer.envelope"

        /** A copy of a layer's lines, each running the other way. */
        const val REVERSE = "layer.reverse"

        /** Points every so many metres along the lines and edges of a layer. */
        const val ALONG = "layer.along"

        /** A failure: there would be too many points, or there are too many to work from. */
        const val TOO_MANY_POINTS = "too_many_points"

        /** The distance from each point of a layer to the nearest feature of another. */
        const val NEAREST = "layer.nearest"

        /** A grid of squares, or their centres, over a layer. */
        const val GRID = "layer.grid"

        /** A failure: the grid would have more than 10000 cells. */
        const val TOO_MANY_CELLS = "too_many_cells"

        /** The convex hull of a layer's features, of all or of each value of a field. */
        const val HULL = "layer.hull"

        /** Each vertex of the lines and areas of a layer as a point. */
        const val VERTICES = "layer.vertices"

        /** Counts the points of one layer within each area of another. */
        const val COUNT_POINTS = "layer.count_points"

        /** Counts the points of one layer within each area of another, for each value of a field. */
        const val COUNT_BY = "layer.count_by"

        /** Counts the points of one layer within each area of another, with the area and the points per square kilometre. */
        const val DENSITY = "layer.density"

        /** Weighs the numbers of a field of sample points by inverse distance onto the points of another layer. */
        const val IDW = "layer.idw"

        /** How thickly the points of one layer lie round each point of another, by a quartic kernel. */
        const val KERNEL_DENSITY = "layer.kernel_density"

        /** How many kilometres of lines lie round each point of a layer, per square kilometre. */
        const val LINE_DENSITY = "layer.line_density"

        /** The mean of a field of sample points in each area, weighed by the share of the area each one's Thiessen polygon covers. */
        const val THIESSEN_MEAN = "layer.thiessen_mean"

        /** Whether the points of a layer cluster, keep apart or lie at random, by the average nearest neighbour. */
        const val NEAREST_NEIGHBOURS = "layer.nearest_neighbours"
        const val SUMMARIZE = "layer.summarize"

        /** A failure: the layer holds no lines. */
        const val NOT_LINES = "not_lines"

        /** A failure: no line of the layer ends where it starts. */
        const val NO_CLOSED_LINE = "no_closed_line"

        /** A failure: the layer holds no points. */
        const val NOT_POINTS = "not_points"
        const val OUT_OF_RANGE = "out_of_range"

        /** layer.nearest kept no point: none is within the distance asked for. */
        const val NONE_WITHIN = "none_within"
        const val NO_MATCH = "no_match"

        /** A split finds more values than it makes layers for. */
        const val TOO_MANY_VALUES = "too_many_values"

        /** Splitting into single parts fails for a layer whose features are of one part each. */
        const val NOT_MULTIPART = "not_multipart"
        const val ALL_VALID = "all_valid"
        const val GAP_WIDTH = "gap_width"

        /** Clip failures: the layer to clip by holds no areas, has none with a position, no feature lies within. */
        const val NOT_AREAS = "not_areas"
        const val NO_AREA = "no_area"

        const val ERASE = "layer.erase"
        const val INTERSECT = "layer.intersect"
        const val IDENTITY = "layer.identity"
        const val UNION = "layer.union"
        const val SYM_DIFFERENCE = "layer.sym_difference"
        const val MERGE = "layer.merge"
        const val DENSIFY = "layer.densify"

        /** Merging fails when the two layers hold different kinds of features. */
        const val NOT_SAME_KIND = "not_same_kind"

        /** Erasing fails, besides as clipping does, when every feature lies within the areas. */
        const val NOTHING_OUTSIDE = "nothing_outside"
        const val NOTHING_INSIDE = "nothing_inside"

        /** A failure: the layer has no field of that name. */
        const val NO_FIELD = "no_field"
        const val EXPORT = "project.export"
        /** A failure: what the team's workspace has changes with the team only. */
        const val ONLINE_ONLY = "online_only"
        const val DAMAGED = "damaged"

        /** A failure: GPX holds points and lines only. */
        const val GPX_SHAPES = "gpx_shapes"

        /** A failure: an online project's data does not leave the app (ADR 0018). */
        const val ONLINE_PROJECT = "online_project"

        const val FIELD_ADD = "layer.field.add"
        const val FIELD_RENAME = "layer.field.rename"
        const val FIELD_DELETE = "layer.field.delete"
        const val FIELD_RANGE = "layer.field.range"
        const val FIELD_OPTIONS = "layer.field.options"
        const val LAYER_INFO = "layer.info"
        const val LAYER_CREATE = "layer.create"
        const val CRS_DESCRIBE = "crs.describe"
        const val CRS_SEARCH = "crs.search"
        const val LAYER_DISPLAY = "layer.display"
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
                """"layer": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val LAYER_CREATE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"],
                "properties": {"name": {"type": "string"}, "like": {"type": "string"}, "template": {"enum": ["field-point", "field-line", "field-polygon", "track"]},
                               "language": {"enum": ["zh", "en"]}, "srs": {"type": "string"}}}""",
        )
        private val LAYER_INFO_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "extent": {"type": "boolean"}}}""",
        )
        private val COPY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val WHOLE_LAYER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]},
                "whole": {"type": "boolean"}}}""",
        )
        private val ENVELOPE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "name": {"type": "string"}, "whole": {"type": "boolean"}}}""",
        )
        private val CENTROIDS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "name": {"type": "string"}, "inside": {"type": "boolean"}}}""",
        )
        private val SIMPLIFY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number"}, "name": {"type": "string"}, "together": {"type": "boolean"}}}""",
        )
        private val COVERAGE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "gap": {"type": "number"}, "name": {"type": "string"}}}""",
        )
        private val SPLIT_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val CROSSINGS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "with": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val SMOOTH_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "times": {"type": "integer", "minimum": 1, "maximum": 5},
                "name": {"type": "string"}}}""",
        )
        private val POINTS_ALONG_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number", "minimum": 1, "maximum": 100000},
                "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}, "end": {"type": "boolean"}}}""",
        )
        private val CUT_LENGTHS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number"}, "parts": {"type": "integer"},
                "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val CUT_AT_POINTS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "at"],
                "properties": {"layer": {"type": "string"}, "at": {"type": "string"}, "metres": {"type": "number", "minimum": 0, "maximum": 100},
                "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val CLUSTER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number", "exclusiveMinimum": 0, "maximum": 10000},
                "least": {"type": "integer", "minimum": 1, "maximum": 1000}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val SHIFT_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "east", "north"],
                "properties": {"layer": {"type": "string"}, "east": {"type": "number", "minimum": -100000, "maximum": 100000},
                "north": {"type": "number", "minimum": -100000, "maximum": 100000}, "name": {"type": "string"}}}""",
        )
        private val ROTATE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "degrees"],
                "properties": {"layer": {"type": "string"}, "degrees": {"type": "number", "minimum": -360, "maximum": 360},
                "name": {"type": "string"}}}""",
        )
        private val OFFSET_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number", "minimum": -100000, "maximum": 100000},
                "name": {"type": "string"}}}""",
        )
        private val JOIN_FIELDS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "other", "other_field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "other": {"type": "string"},
                "other_field": {"type": "string"}, "name": {"type": "string"}, "matched_only": {"type": "boolean"}}}""",
        )
        private val HUB_LINES_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "other", "other_field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "other": {"type": "string"},
                "other_field": {"type": "string"}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val JOIN_LOCATION_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "areas"],
                "properties": {"layer": {"type": "string"}, "areas": {"type": "string"}, "name": {"type": "string"},
                "matched_only": {"type": "boolean"}}}""",
        )
        private val APPARENT_DIP_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "dip_direction", "dip", "azimuth"],
                "properties": {"layer": {"type": "string"}, "dip_direction": {"type": "string"}, "dip": {"type": "string"},
                "azimuth": {"type": "number", "minimum": 0, "maximum": 360}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val ATTITUDE_MEAN_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "dip_direction", "dip"],
                "properties": {"layer": {"type": "string"}, "dip_direction": {"type": "string"}, "dip": {"type": "string"},
                "by": {"type": "string"}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val NEAREST_NEIGHBOURS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}}}""",
        )
        private val THIESSEN_MEAN_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "samples", "field"],
                "properties": {"layer": {"type": "string"}, "samples": {"type": "string"}, "field": {"type": "string"},
                "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val LINE_DENSITY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "lines", "metres"],
                "properties": {"layer": {"type": "string"}, "lines": {"type": "string"},
                "metres": {"type": "number", "minimum": 1, "maximum": 100000}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val KERNEL_DENSITY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "points", "metres"],
                "properties": {"layer": {"type": "string"}, "points": {"type": "string"},
                "metres": {"type": "number", "minimum": 1, "maximum": 100000}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val IDW_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "samples", "field"],
                "properties": {"layer": {"type": "string"}, "samples": {"type": "string"}, "field": {"type": "string"},
                "power": {"type": "number", "minimum": 0.5, "maximum": 5}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val COUNT_BY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "points", "field"],
                "properties": {"layer": {"type": "string"}, "points": {"type": "string"}, "field": {"type": "string"},
                "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val NUMBER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "descending": {"type": "boolean"},
                "start": {"type": "integer", "minimum": -1000000000, "maximum": 1000000000}, "name": {"type": "string"},
                "prefix": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val BEARING_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "metres"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "metres": {"type": "number", "minimum": 0.01, "maximum": 100000},
                "both": {"type": "boolean"}, "name": {"type": "string"}}}""",
        )
        private val BEARING_POINTS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "bearing", "distance"],
                "properties": {"layer": {"type": "string"}, "bearing": {"type": "string"}, "distance": {"type": "string"},
                "name": {"type": "string"}}}""",
        )
        private val LOCATE_ALONG_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field", "distance", "lines", "lines_field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}, "distance": {"type": "string"},
                "lines": {"type": "string"}, "lines_field": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val SCALE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "factor"],
                "properties": {"layer": {"type": "string"}, "factor": {"type": "number", "minimum": 0.01, "maximum": 100},
                "name": {"type": "string"}}}""",
        )
        private val THIN_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number", "exclusiveMinimum": 0, "maximum": 10000},
                "name": {"type": "string"}, "by": {"type": "string"}}}""",
        )
        private val RANDOM_POINTS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "count": {"type": "integer", "minimum": 1, "maximum": 1000},
                "seed": {"type": "integer"}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]},
                "min_distance": {"type": "number"}}}""",
        )
        private val RANDOM_SUBSET_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "count"],
                "properties": {"layer": {"type": "string"}, "count": {"type": "integer", "minimum": 1, "maximum": 10000},
                "seed": {"type": "integer"}, "name": {"type": "string"}, "by": {"type": "string"}}}""",
        )
        private val ONTO_LINE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "to"],
                "properties": {"layer": {"type": "string"}, "to": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val NEAREST_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "to"],
                "properties": {"layer": {"type": "string"}, "to": {"type": "string"}, "field": {"type": "string"}, "name": {"type": "string"},
                "lines": {"type": "boolean"}, "within": {"type": "number"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val GRID_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number", "minimum": 1, "maximum": 100000},
                "points": {"type": "boolean"}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]},
                "touching": {"type": "boolean"}}}""",
        )
        private val HULL_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "by": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val COUNT_POINTS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "points"],
                "properties": {"layer": {"type": "string"}, "points": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val DROP_SMALL_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "below"],
                "properties": {"layer": {"type": "string"}, "below": {"type": "number"}, "name": {"type": "string"}}}""",
        )
        private val COLLECT_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "by": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val FILL_HOLES_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "below": {"type": "number"}, "name": {"type": "string"}}}""",
        )
        private val MEAN_CENTRE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "by": {"type": "string"}, "name": {"type": "string"},
                "weight": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val COORDINATE_FIELDS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "srs"],
                "properties": {"layer": {"type": "string"}, "srs": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val REPROJECT_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "srs"],
                "properties": {"layer": {"type": "string"}, "srs": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val DEDUPE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "name": {"type": "string"}, "shape_only": {"type": "boolean"}}}""",
        )
        private val LINE_LENGTH_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "lines"],
                "properties": {"layer": {"type": "string"}, "lines": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val SUMMARIZE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "points", "field"],
                "properties": {"layer": {"type": "string"}, "points": {"type": "string"}, "field": {"type": "string"},
                "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val POINT_LINES_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "order": {"type": "string"}, "by": {"type": "string"}, "name": {"type": "string"},
                "language": {"enum": ["zh", "en"]}}}""",
        )
        private val CHECK_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {"layer": {"type": "string"}, "name": {"type": "string"}, "language": {"enum": ["zh", "en"]}}}""",
        )
        private val MERGE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "with"],
                "properties": {"layer": {"type": "string"}, "with": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val CLIP_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "area"],
                "properties": {"layer": {"type": "string"}, "area": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val BUFFER_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "metres"],
                "properties": {"layer": {"type": "string"}, "metres": {"type": "number"}, "name": {"type": "string"}}}""",
        )
        private val STATS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "field"],
                "properties": {"layer": {"type": "string"}, "field": {"type": "string"}}}""",
        )
        private val FEATURES_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "srs": {"type": "string"}}}""",
        )
        private val BOOKMARK_ADD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "longitude", "latitude", "zoom"],
                "properties": {"name": {"type": "string"}, "longitude": {"type": "number"}, "latitude": {"type": "number"},
                "zoom": {"type": "number"}, "bearing": {"type": "number"}}}""",
        )
        private val BOOKMARK_DELETE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["id"], "properties": {"id": {"type": "integer"}}}""",
        )
        private val STYLE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "style"], "properties": {"layer": {"type": "string"},
                "style": {"type": "object", "additionalProperties": false, "properties": {"color": {"type": "string"}, "size": {"type": "number"},
                "width": {"type": "number"}, "fill": {"type": "number"}, "field": {"type": "string"}, "label": {"type": "string"},
                "method": {"type": "string"}, "attitude": {"type": "boolean"}, "label_size": {"type": "number"}, "label_color": {"type": "string"}, "label_zoom": {"type": "number"},
                "classes": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["value", "color"],
                "properties": {"value": {"type": "string"}, "color": {"type": "string"}, "scale": {"type": "number"}}}},
                "ranges": {"type": "array", "items": {"type": "object", "additionalProperties": false, "required": ["from", "to", "color"],
                "properties": {"from": {"type": "number"}, "to": {"type": "number"}, "color": {"type": "string"}}}}}}}}""",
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
                "properties": {"basemap": {"enum": ["img", "cia"]}, "visible": {"type": "boolean"}, "opacity": {"type": "number", "minimum": 0, "maximum": 1}}}""",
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
                "properties": {"layer": {"type": "string"}, "group": {"type": "string"}, "into": {"type": "string"}, "index": {"type": "integer", "minimum": 0}}}""",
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
