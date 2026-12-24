package org.geocrew.core.edit

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.action.Undo

/**
 * A layer to edit: where its features are kept, where its unsaved edits go,
 * and its CRS (such as EPSG:4490) when known, as moving features between
 * layers needs it. [mayCopy] says whether features of these fids may be copied
 * out of it: a team may want its members' kept where they are.
 */
data class EditTarget(val store: LayerStore, val journal: Journal, val srs: String? = null, val mayCopy: (fids: List<Long>) -> Boolean = { true })

/**
 * Layer editing as actions, the QGIS way (ADR 0005, 0010): start editing a
 * layer, change its features, then save or discard. Undo and redo work in the
 * registry scope [scopeOf] gives: one per layer, or with [sharedScope] one for
 * all of them, as a project wants. A shared history ends as a whole: saving,
 * discarding or stopping any one layer ends it for all, so a project saves and
 * discards all its layers together. [open] finds a layer by its id.
 * [reproject] puts a geometry from one CRS into another (null when it cannot),
 * so a feature can move between layers of different CRSs; without it such a
 * move is refused.
 */
class Editing(
    private val sharedScope: String? = null,
    private val reproject: ((geometry: JsonObject, from: String, to: String) -> JsonObject?)? = null,
    private val open: (String) -> EditTarget,
) {
    private val buffers = HashMap<String, EditBuffer>()
    private val targets = HashMap<String, EditTarget>()

    /**
     * The edit buffer of [layer] while it is being edited. Not thread-safe:
     * outside this module, read layers through actions, which run one at a time.
     */
    internal fun buffer(layer: String): EditBuffer? = buffers[layer]

    /** The registry scope of [layer]'s undo history. */
    fun scopeOf(layer: String): String = sharedScope ?: scope(layer)

    /** The layers being edited. Read it inside an action, while no other runs. */
    val layersBeingEdited: Set<String> get() = buffers.keys.toSet()

    /** [layer]'s features as edited, or null when it is not being edited. Inside an action only. */
    fun features(layer: String): List<Feature>? = buffers[layer]?.features()

    /** What [layer]'s unsaved edits make of it ([EditBuffer.unsaved]), or null when there are none. Inside an action only. */
    fun unsaved(layer: String): Unsaved? = buffers[layer]?.takeIf { it.isModified }?.unsaved()

    /** Feature [fid] of [layer] as edited; null when [layer] is not being edited, or has no such feature now. Inside an action only. */
    fun feature(layer: String, fid: Long): Feature? = buffers[layer]?.feature(fid)

    /** Whether [layer] has edits to save. Inside an action only. */
    fun isModified(layer: String): Boolean = buffers[layer]?.isModified == true

    /** What stands for [layer]'s unsaved edits as they are now ([EditBuffer.revision]); null with none. Inside an action only. */
    fun revision(layer: String): Long? = buffers[layer]?.revision

    /** Feature [fid]'s attachments as edited, or null when [layer] is not being edited. Inside an action only. */
    fun attachments(layer: String, fid: Long): List<Attachment>? = buffers[layer]?.attachments(fid)

    /**
     * Sets fields of several features of [layer], which is being edited, by
     * their fids, and gives the step that takes all of it back: for an action
     * outside this module, inside which alone it is called, having just read
     * them. A value a field does not take is refused, with nothing changed.
     */
    fun setValues(layer: String, values: Map<Long, JsonObject>): Undo {
        val buffer = buffers[layer] ?: throw IllegalStateException("layer $layer is not being edited")
        val edits = buffer.changeValues(values, there = true)
        return Undo(scopeOf(layer), redo = { live(layer, buffer).reapply(edits) }) { live(layer, buffer).revert(edits) }
    }

    /** One change of several made together ([together]): of [layer], which is being edited. */
    sealed interface Step {
        val layer: String

        class Add(override val layer: String, val geometry: JsonObject?, val properties: JsonObject, val attachments: List<Attachment> = emptyList()) : Step

        class Change(override val layer: String, val fid: Long, val values: JsonObject) : Step

        class Delete(override val layer: String, val fid: Long) : Step
    }

    /**
     * Makes [steps], in their order and in whichever layers they are, all of
     * them or, when one cannot be made, none: the fid of each and the undo of
     * them all in one step, for an action to return. Inside an action only; the
     * layers share an undo history.
     */
    fun together(steps: List<Step>): Pair<List<Long>, Undo> {
        val done = ArrayList<Triple<String, EditBuffer, Edit>>()
        try {
            for (s in steps) {
                val buffer = buffers[s.layer] ?: throw IllegalStateException("layer ${s.layer} is not being edited")
                check(scopeOf(s.layer) == scopeOf(steps.first().layer)) { "changes made together need one undo history" }
                val edit = when (s) {
                    is Step.Add -> buffer.add(s.geometry, s.properties, s.attachments)
                    is Step.Change -> buffer.changeValues(s.fid, s.values)
                    is Step.Delete -> buffer.delete(s.fid)
                }
                done += Triple(s.layer, buffer, edit)
            }
        } catch (e: Throwable) {
            runCatching { done.asReversed().forEach { (_, buffer, edit) -> buffer.revert(edit) } }.exceptionOrNull()?.let(e::addSuppressed)
            throw e
        }
        // All of the layers still being edited, or none of it goes back.
        fun whole() = done.forEach { (layer, buffer, _) -> live(layer, buffer) }
        return done.map { it.third.fid } to Undo(
            scopeOf(steps.first().layer),
            redo = { whole(); done.forEach { (_, buffer, edit) -> buffer.reapply(edit) } },
        ) { whole(); done.asReversed().forEach { (_, buffer, edit) -> buffer.revert(edit) } }
    }

    /**
     * Stops editing [layer] when it has nothing to save, as when its file must be
     * opened again; says whether it is no longer being edited. Inside an action
     * only; the action ends the layer's undo scope.
     */
    fun release(layer: String): Boolean {
        if (buffers[layer]?.isModified == true) return false
        buffers.remove(layer)
        targets.remove(layer)
        return true
    }

    // A buffer that was let go (its layer stopped, or its file opened again) takes no
    // more edits: an undo left over from it fails and drops out of the history.
    private fun live(layer: String, buffer: EditBuffer): EditBuffer =
        buffer.takeIf { buffers[layer] === it } ?: throw IllegalStateException("layer $layer is no longer being edited")

    /** The actions, for the registry. */
    val actions: List<Action> = listOf(
        LayerAction(START, "Start editing", "Starts editing a layer; unsaved edits from before a crash come back", Risk.EDIT, editing = false) { layer, _ ->
            val target = open(layer)
            val buffer = EditBuffer(target.store, target.journal)
            val recovered = buffer.recover()
            buffers[layer] = buffer
            targets[layer] = target
            // A layer's own history starts afresh; a shared one carries on with the other layers'.
            ActionResult.Done(buildJsonObject { put("recovered", recovered.name.lowercase()) }, endsUndo = if (sharedScope == null) listOf(scope(layer)) else emptyList())
        },
        FeatureAction(
            ADD, "Add feature", "Adds a feature to a layer being edited", Risk.EDIT, ADD_PARAMS,
            """{"layer": "野外点", "geometry": {"type": "Point", "coordinates": [114.305, 30.5928]}, "properties": {"点名": "D001", "描述": "泉水出露"}}""",
        ) { buffer, p ->
            buffer.add(p["geometry"].geometry(), (p["properties"] as? JsonObject) ?: JsonObject(emptyMap()), attachments(p["attachments"], emptySet()))
        },
        FeatureAction(
            GEOMETRY, "Change geometry", "Gives a feature a new geometry, or none", Risk.EDIT, GEOMETRY_PARAMS,
            """{"layer": "野外点", "fid": 12, "geometry": {"type": "Point", "coordinates": [114.3051, 30.5929]}}""",
        ) { buffer, p ->
            buffer.changeGeometry(p.fid(), p["geometry"].geometry())
        },
        FeatureAction(
            VALUES, "Change values", "Sets fields of a feature", Risk.EDIT, VALUES_PARAMS,
            """{"layer": "野外点", "fid": 12, "values": {"点名": "S1", "描述": "泉水出露，流量约 2 L/s"}}""",
        ) { buffer, p ->
            buffer.changeValues(p.fid(), p.getValue("values").jsonObject)
        },
        FeatureAction(
            ATTACHMENTS, "Set attachments",
            "Gives a feature these attachments and no others, in this order: ones it has keep their id, new ones come from attachment.import",
            Risk.EDIT, ATTACHMENTS_PARAMS,
            """{"layer": "野外点", "fid": 12, "attachments": [{"file": "$EXAMPLE_HASH", "type": "image/jpeg", "size": 2841203, "name": "露头.jpg"}]}""",
        ) { buffer, p ->
            buffer.changeAttachments(p.fid(), attachments(p["attachments"], buffer.attachments(p.fid()).map { it.id }.toSet()))
        },
        Delete(),
        LayerAction(SAVE, "Save edits", "Writes a layer's edits to its file", Risk.EDIT) { layer, _ ->
            val ids = buffers.getValue(layer).save()
            ActionResult.Done(buildJsonObject { put("fids", fids(ids)) }, endsUndo = listOf(scopeOf(layer)))
        },
        LayerAction(DISCARD, "Discard edits", "Drops a layer's unsaved edits", Risk.DELETE) { layer, _ ->
            buffers.getValue(layer).discard()
            ActionResult.Done(endsUndo = listOf(scopeOf(layer)))
        },
        LayerAction(STOP, "Stop editing", "Stops editing a layer that has nothing unsaved", Risk.VIEW) { layer, _ ->
            if (buffers.getValue(layer).isModified) {
                ActionResult.Failed("unsaved", "save or discard the edits first")
            } else {
                buffers.remove(layer)
                targets.remove(layer)
                ActionResult.Done(endsUndo = listOf(scopeOf(layer)))
            }
        },
        Move(copy = false),
        Move(copy = true),
        AllAction(SAVE_ALL, "Save all edits", "Writes the edits of every layer being edited to its file", Risk.EDIT) {
            val saved = buffers.filterValues { it.isModified }.mapValues { (_, buffer) -> buffer.save() }
            ActionResult.Done(
                buildJsonObject { for ((layer, ids) in saved) put(layer, buildJsonObject { put("fids", fids(ids)) }) },
                endsUndo = buffers.keys.map(::scopeOf).distinct(),
            )
        },
        AllAction(DISCARD_ALL, "Discard all edits", "Drops the unsaved edits of every layer being edited", Risk.DELETE) {
            buffers.values.forEach { it.discard() }
            ActionResult.Done(endsUndo = buffers.keys.map(::scopeOf).distinct())
        },
    )

    // A feature moved to another layer, as QGIS cuts and pastes: the values that
    // fields of the other layer take go along (same name, its type, within its
    // range), the rest are dropped and named in the result. Both layers change in one step of the shared undo history.
    // With [copy] it stays in its layer as well, as QGIS copies and pastes.
    private inner class Move(private val copy: Boolean) : Action {
        override val spec = if (copy) ActionSpec(
            COPY, "Copy feature",
            "Copies a feature, or with fids several in one step, to another layer being edited, attachments too, leaving it where it is; values that layer's fields do not take are left out",
            MOVE_PARAMS, Risk.EDIT, Stability.PREVIEW, inputs = listOf("vector"), outputs = listOf("vector"),
            examples = listOf(schema("""{"layer": "野外点", "fids": [12, 13], "to": "采样点"}""")),
        ) else ActionSpec(
            MOVE, "Move feature",
            "Moves a feature, or with fids several in one step, to another layer being edited, attachments too; values that layer's fields do not take are dropped",
            MOVE_PARAMS, Risk.EDIT, Stability.PREVIEW, inputs = listOf("vector"), outputs = listOf("vector"),
            examples = listOf(schema("""{"layer": "野外点", "fid": 12, "to": "泉点"}"""), schema("""{"layer": "野外点", "fids": [12, 13], "to": "泉点"}""")),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val layer = params.getValue("layer").jsonPrimitive.content
            val to = params.getValue("to").jsonPrimitive.content
            val fids = params.fids() ?: return ActionResult.Failed(FIDS, "give fid or fids, not both or neither")
            if (layer == to) return ActionResult.Failed("same-layer", "the feature is in $to already")
            val source = buffers[layer] ?: return ActionResult.Failed("not-editing", "layer $layer is not being edited")
            val target = buffers[to] ?: return ActionResult.Failed("not-editing", "layer $to is not being edited")
            if (scopeOf(layer) != scopeOf(to)) return ActionResult.Failed(MOVE_APART, "moving needs one undo history for both layers")
            val from = targets.getValue(layer)
            val into = targets.getValue(to)
            if (copy && !from.mayCopy(fids)) return ActionResult.Failed(NOT_COPIED, "the team does not let these features of $layer be copied")
            if (!into.store.capabilities.add) return ActionResult.Failed("read-only", "layer $to does not take new features")
            if (!copy && fids.any { it >= 0 } && !from.store.capabilities.delete) return ActionResult.Failed("read-only", "layer $layer does not allow deleting its features")
            // Several features move as one step: one that cannot takes back the ones before it, so none moves.
            val done = ArrayList<Pair<Edit, Edit?>>()
            fun takeBack() = done.asReversed().forEach { (added, deleted) ->
                deleted?.let(source::revert)
                target.revert(added)
            }
            val dropped = LinkedHashSet<String>()
            try {
                for (fid in fids) {
                    moveOne(fid, layer, to, source, target, from, into, dropped, done)?.let { refused ->
                        takeBack()
                        return refused
                    }
                }
            } catch (e: Throwable) {
                // A journal that cannot be written (no space left) ends it half way too, and so does running out of memory.
                runCatching { takeBack() }.exceptionOrNull()?.let(e::addSuppressed)
                throw e
            }
            val undo = Undo(
                scopeOf(layer),
                redo = {
                    val t = live(to, target)
                    val s = live(layer, source)
                    done.forEach { (added, deleted) ->
                        t.reapply(added)
                        deleted?.let(s::reapply)
                    }
                },
            ) {
                val s = live(layer, source)
                val t = live(to, target)
                done.asReversed().forEach { (added, deleted) ->
                    deleted?.let(s::revert)
                    t.revert(added)
                }
            }
            val output = buildJsonObject {
                if (params.containsKey("fids")) {
                    putJsonArray("fids") { done.forEach { add(it.first.fid) } }
                } else {
                    put("fid", done.single().first.fid)
                }
                putJsonArray("dropped") { dropped.forEach { add(it) } }
            }
            return ActionResult.Done(output, undo)
        }

        // One feature into the other layer: the copy and the deletion go into [done], or it says why the feature cannot move.
        private fun moveOne(
            fid: Long, layer: String, to: String, source: EditBuffer, target: EditBuffer,
            from: EditTarget, into: EditTarget, dropped: MutableSet<String>, done: MutableList<Pair<Edit, Edit?>>,
        ): ActionResult.Failed? {
            val feature = requireNotNull(source.feature(fid)) { "there is no feature $fid" }
            // In another CRS the position is put into it; one that cannot be stays where it is.
            val geometry = when {
                from.srs == into.srs || feature.geometry == null -> feature.geometry
                from.srs == null || into.srs == null || reproject == null ->
                    return ActionResult.Failed("crs", "$layer and $to have different coordinate systems")
                else -> reproject.invoke(feature.geometry, from.srs, into.srs)
                    ?: return ActionResult.Failed("crs", "the feature's position cannot be put in the coordinate system of $to")
            }
            val fields = into.store.fields.associateBy { it.name }
            val kept = LinkedHashMap<String, JsonElement>()
            for ((name, value) in feature.properties) {
                if (value is JsonNull) continue
                if (fields[name]?.accepts(value) == true) kept[name] = value else dropped += name
            }
            // The copy goes in first: a crash between the two leaves the feature in both layers, never in neither.
            // Its attachments go along as new ones (protocol v1 9.1: an attachment never changes the row it is on).
            val attachments = source.attachments(fid).map { it.copy(id = UUID.randomUUID().toString()) }
            val added = target.add(geometry, JsonObject(kept), attachments)
            val deleted = if (copy) null else try {
                source.delete(fid)
            } catch (e: IllegalArgumentException) {
                target.revert(added)
                throw e
            }
            done += added to deleted
            return null
        }
    }

    // Features deleted, one or several (as the attribute table deletes the rows picked): several are one step of undo,
    // and when one cannot go, none goes.
    private inner class Delete : Action {
        override val spec = ActionSpec(
            DELETE, "Delete feature", "Deletes a feature, or with fids several in one step", DELETE_PARAMS, Risk.DELETE, Stability.PREVIEW,
            inputs = listOf("vector"), outputs = listOf("vector"),
            examples = listOf(schema("""{"layer": "野外点", "fid": 12}"""), schema("""{"layer": "野外点", "fids": [12, 13]}""")),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val layer = params.getValue("layer").jsonPrimitive.content
            val fids = params.fids() ?: return ActionResult.Failed(FIDS, "give fid or fids, not both or neither")
            val buffer = buffers[layer] ?: return ActionResult.Failed("not-editing", "layer $layer is not being edited")
            val edits = ArrayList<Edit>()
            try {
                for (fid in fids) edits += buffer.delete(fid)
            } catch (e: Throwable) {
                runCatching { edits.asReversed().forEach(buffer::revert) }.exceptionOrNull()?.let(e::addSuppressed)
                if (e is ReadOnlyLayer) return ActionResult.Failed("read-only", e.message.orEmpty())
                throw e
            }
            val undo = Undo(
                scopeOf(layer),
                redo = { live(layer, buffer).let { b -> edits.forEach(b::reapply) } },
            ) { live(layer, buffer).let { b -> edits.asReversed().forEach(b::revert) } }
            val output = buildJsonObject {
                if (params.containsKey("fids")) putJsonArray("fids") { edits.forEach { add(it.fid) } } else put("fid", edits.single().fid)
            }
            return ActionResult.Done(output, undo)
        }
    }

    // Every layer being edited at once, as a project's save button does.
    private inner class AllAction(id: String, name: String, description: String, risk: Risk, private val body: () -> ActionResult) : Action {
        override val spec = ActionSpec(id, name, description, NO_PARAMS, risk, Stability.PREVIEW, inputs = listOf("vector"), examples = listOf(schema("{}")))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body()
    }

    private inner class LayerAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        private val editing: Boolean = true,
        private val body: (String, JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(
            id, name, description, LAYER_PARAMS, risk, Stability.PREVIEW,
            inputs = listOf("vector"), examples = listOf(schema("""{"layer": "野外点"}""")),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val layer = params.getValue("layer").jsonPrimitive.content
            if (editing && layer !in buffers) return ActionResult.Failed("not-editing", "layer $layer is not being edited")
            if (!editing && layer in buffers) return ActionResult.Failed("editing", "layer $layer is already being edited")
            return body(layer, params)
        }
    }

    // A change to a feature: it goes into the layer's undo history.
    private inner class FeatureAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        example: String,
        private val change: (EditBuffer, JsonObject) -> Edit,
    ) : Action {
        override val spec = ActionSpec(
            id, name, description, params, risk, Stability.PREVIEW,
            inputs = listOf("vector"), outputs = listOf("vector"), examples = listOf(schema(example)),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val layer = params.getValue("layer").jsonPrimitive.content
            val buffer = buffers[layer] ?: return ActionResult.Failed("not-editing", "layer $layer is not being edited")
            val edit = try {
                change(buffer, params)
            } catch (e: ReadOnlyLayer) {
                return ActionResult.Failed("read-only", e.message.orEmpty())
            }
            val undo = Undo(scopeOf(layer), redo = { live(layer, buffer).reapply(edit) }) { live(layer, buffer).revert(edit) }
            return ActionResult.Done(buildJsonObject { put("fid", edit.fid) }, undo)
        }
    }

    companion object {
        /** A failure: the two layers keep separate undo histories, so a feature cannot move between them. */
        const val MOVE_APART = "move_apart"

        /** A failure: the team keeps the features to be copied where they are ([EditTarget.mayCopy]). */
        const val NOT_COPIED = "not_copied"

        /** A failure: a delete, a move or a copy was given both fid and fids, neither, or an empty list. */
        const val FIDS = "fids"

        const val START = "layer.edit.start"
        const val SAVE = "layer.edit.save"
        const val DISCARD = "layer.edit.discard"
        const val STOP = "layer.edit.stop"
        const val ADD = "feature.add"
        const val GEOMETRY = "feature.geometry"
        const val VALUES = "feature.values"
        const val DELETE = "feature.delete"
        const val ATTACHMENTS = "feature.attachments.set"
        const val MOVE = "feature.move"
        const val COPY = "feature.copy"
        const val SAVE_ALL = "edits.save"
        const val DISCARD_ALL = "edits.discard"

        /** The registry's undo scope for a layer being edited. */
        fun scope(layer: String) = "layer:$layer"

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private const val LAYER = """"layer": {"type": "string"}"""
        // Said to whoever plans the call, the assistant included: a fid is never to be guessed from a feature's name.
        private const val FID = """"fid": {"type": "integer", "description": "the feature's id in its layer, as a listing of the layer or the selection on the map gave it; not a number read from a name such as D012, and when none was given, ask"}"""
        private const val GEOMETRY_ARG = """"geometry": {"description": "a GeoJSON geometry in the layer's CRS, or null"}"""
        private val NO_PARAMS = schema("""{"type": "object", "additionalProperties": false}""")
        private val LAYER_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER}}""")
        // The features of a step on several at once, such as the rows picked in the attribute table; fid or fids, not both.
        private const val FIDS_ARG = """"fids": {"type": "array", "items": {"type": "integer"}, "description": "several features' ids, as fid gives one; they go in one step"}"""
        private val DELETE_PARAMS = schema("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER, $FID, $FIDS_ARG}}""")
        private const val ATTACHMENT_LIST = """"attachments": {"type": "array", "items": {"type": "object", "required": ["file", "type", "size"],
            "properties": {"id": {"type": "string"}, "file": {"type": "string"}, "thumb": {"type": "string"}, "type": {"type": "string"},
                           "size": {"type": "integer"}, "name": {"type": "string"}, "meta": {"type": "object"}}}}"""
        private const val EXAMPLE_HASH = "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08"
        private val ADD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer"],
                "properties": {$LAYER, $GEOMETRY_ARG, "properties": {"type": "object"}, $ATTACHMENT_LIST}}""",
        )
        private val ATTACHMENTS_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "fid", "attachments"],
                "properties": {$LAYER, $FID, $ATTACHMENT_LIST}}""",
        )
        private val GEOMETRY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "fid", "geometry"], "properties": {$LAYER, $FID, $GEOMETRY_ARG}}""",
        )
        private val MOVE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "to"],
                "properties": {$LAYER, $FID, $FIDS_ARG, "to": {"type": "string"}}}""",
        )
        private val VALUES_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["layer", "fid", "values"],
                "properties": {$LAYER, $FID, "values": {"type": "object"}}}""",
        )

        private fun JsonObject.fid(): Long = getValue("fid").jsonPrimitive.long

        // The features a delete or a move is for: fid alone or fids alone (none twice), else null.
        private fun JsonObject.fids(): List<Long>? {
            val list = this["fids"] as? JsonArray
            return when {
                list != null && containsKey("fid") -> null
                list != null -> list.map { it.jsonPrimitive.long }.distinct().takeIf { it.isNotEmpty() }
                containsKey("fid") -> listOf(fid())
                else -> null
            }
        }

        // New features' temporary fids and the fids the store gave them.
        private fun fids(ids: Map<Long, Long>) = JsonObject(ids.entries.associate { (k, v) -> k.toString() to JsonPrimitive(v) })

        /**
         * Attachments as actions give them for a feature that has those of [own]: one without an id, or with one it does
         * not have (another feature's, listed there), is new and gets an id of its own, as an attachment never changes
         * the row it is on (protocol v1 9.1). An id given twice stays one id, so it is still refused as twice.
         */
        fun attachments(json: JsonElement?, own: Set<String>): List<Attachment> {
            val fresh = HashMap<String, String>()
            return (json as? JsonArray).orEmpty().map { a -> attachment(a.jsonObject, own, fresh) }
        }

        private fun attachment(o: JsonObject, own: Set<String>, fresh: MutableMap<String, String>): Attachment {
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull
            val given = text("id")
            return Attachment(
                id = given?.takeIf { it in own } ?: given?.let { fresh.getOrPut(it) { UUID.randomUUID().toString() } } ?: UUID.randomUUID().toString(),
                file = text("file").orEmpty(),
                type = text("type").orEmpty(),
                size = (o["size"] as? JsonPrimitive)?.longOrNull ?: -1,
                name = text("name").orEmpty(),
                thumb = text("thumb"),
                meta = o["meta"] as? JsonObject,
            )
        }

        private fun JsonElement?.geometry(): JsonObject? = when (this) {
            null, JsonNull -> null
            is JsonObject -> this
            else -> throw IllegalArgumentException("geometry must be a GeoJSON object or null")
        }
    }
}
