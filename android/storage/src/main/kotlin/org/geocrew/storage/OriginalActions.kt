package org.geocrew.storage

import java.io.File
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.edit.FieldType
import org.geocrew.core.files.InPlace
import org.geocrew.core.project.LongWork
import org.geocrew.nativelib.VectorDataset

/** Changing a GeoPackage or a Shapefile of the user's in its place (ADR 0005, [Originals]). [scratch] is a folder of the app's own to read copies in. */
class OriginalActions(private val workspace: Workspace, private val geocrew: File, private val scratch: File) {
    val actions: List<Action> = listOf(
        OriginalAction(
            ActionSpec(
                OPEN, "Edit a file in place",
                "Brings the layers of the GeoPackage or Shapefile at [path] into the open project as $IMPORT_ID does, those with shapes or those named in [layers], and ties each to the file: what is changed in the layer " +
                    "and saved is then written into that very file by $WRITE. Refused for any other format, a zip, another project's file, a Shapefile without its .shx or .dbf, a file another program has open or in a folder that cannot be written in, and a team's project. " +
                    "[srs] is for layers that do not say their CRS: ask the user",
                json("""{"type": "object", "additionalProperties": false, "required": ["path"], "properties": {"path": {"type": "string"}, "layers": {"type": "array", "items": {"type": "string"}}, "srs": {"type": "string"}}}"""),
                Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"path": "/storage/emulated/0/GeoCrew/导入/断层.shp"}""")),
            ),
        ) { caller, project, p -> open(caller, project, p) },
        OriginalAction(
            ActionSpec(
                WRITE, "Write into the original file",
                "Writes what was changed and saved in [layer], one tied to a file by $OPEN, into that file, or of all such layers without one: only the features changed, and of them only the values changed. " +
                    "Before the first time a copy of the file is kept beside it, called with $WORD after its name (in [language]). The file is changed all at once or not at all, and left alone when another program changed it or has it open. " +
                    "For each layer written: changed, added, deleted (features), short (values the file cut or could not hold), without (fields the file does not have), kept (the copy). One that was not says why (failed, a code), and its changes wait",
                json("""{"type": "object", "additionalProperties": false, "properties": {"layer": {"type": "string"}, "language": {"enum": ["zh", "en"], "default": "en"}}}"""),
                Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "断层", "language": "zh"}""")),
            ),
        ) { _, project, p -> write(project, p) },
        OriginalAction(
            ActionSpec(
                LEAVE, "Leave the original file alone",
                "[layer] is tied to its file no more: it stays in the project as it is, and what is changed in it is written nowhere else. The file stays as it is too",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}}}"""),
                Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "断层"}""")),
            ),
        ) { _, project, p ->
            val layer = p.text("layer")!!
            val id = project.layers.firstOrNull { it.name == layer }?.id ?: return@OriginalAction ActionResult.Failed(CalculateActions.NO_LAYER, "there is no layer $layer")
            project.data { ds -> ds.transaction { Originals.forget(ds, id) } }
            ActionResult.Done(workspace.about())
        },
    )

    private fun open(caller: Caller, project: Project, p: JsonObject): ActionResult {
        val file = File(p.text("path").orEmpty()).canonicalFile
        fun refuse(code: String, why: String) = ActionResult.Failed(code, why)
        if (caller != Caller.USER && !file.path.startsWith(geocrew.canonicalPath + File.separator)) return refuse(ImportActions.OUTSIDE, "${file.path} is outside ${geocrew.path}")
        if (!file.isFile) return refuse(ImportActions.NOT_FOUND, "${file.path} is not there")
        if (file.extension.lowercase() !in setOf("gpkg", "shp")) return refuse(FORMAT, "only a GeoPackage and a Shapefile are changed in place")
        if (project.data(Outbox::linked) || workspace.isOnline(project.name)) return refuse(TEAM, "a team's layers are written into no file")
        val srs = p.text("srs")?.takeIf { it.isNotBlank() }
        if (srs != null && !Crs.onEarth(srs)) return refuse(ImportActions.UNKNOWN_CRS, "$srs is no CRS on the earth")
        val tied = project.data(Originals::of).filter { it.file == file }
        tied.forEach { Originals.settle(project, it) }
        InPlace.missing(file).let { if (it.isNotEmpty()) return refuse(Originals.INCOMPLETE, "${file.name} has no ${it.joinToString(" and no ")}") }
        val made = ArrayList<String>()
        try {
            InPlace.recover(file)
            // Told now, and not after a day's work in it.
            if (!InPlace.writable(file)) return refuse(Originals.NO_PLACE, "nothing can be written in ${file.parent}")
            InPlace.busy(file)?.let { return refuse(Originals.IN_USE, "$it says another program has ${file.name} open") }
            val stamps = InPlace.stamp(file)
            Originals.reading(file, scratch) { ds ->
                if ("geocrew_project" in ds.layers) return@reading refuse(PROJECT, "${file.name} is a project, not a file of data")
                val shaped = ds.layers.filter { l -> !l.startsWith("geocrew_") && (json(ds.layerInfo(l))["geometryType"] as? JsonPrimitive)?.contentOrNull.orEmpty().uppercase() !in setOf("", "NONE") }
                val wanted = (p["layers"] as? JsonArray)?.map { it.jsonPrimitive.content } ?: shaped
                (wanted - shaped.toSet()).let { if (it.isNotEmpty() || wanted.isEmpty()) return@reading refuse(ImportActions.NOT_FOUND, "${file.name} has no layer ${it.joinToString()} with shapes") }
                wanted.firstOrNull { w -> tied.any { it.source == w } }?.let { w ->
                    val layer = project.layers.first { l -> l.id == tied.first { it.source == w }.layerId }.name
                    return@reading refuse(TWICE, "$layer is of ${file.name} already")
                }
                for (source in wanted) {
                    val name = project.freeLayerName(if (shaped.size == 1) file.nameWithoutExtension else source)
                    val fids = HashMap<Long, Long>()
                    val layer = project.importLayer(ds, source, name, from = file.name, added = { there, here -> fids[here] = there }, at = { i, of -> LongWork.at(i, of) }, place = srs?.let { it to false })
                    made += name
                    // As the import has them: those it leaves out are not written either.
                    val there = VectorLayerStore(ds, source).fields.filter { it.type != FieldType.OTHER && it.name.isNotBlank() }.distinctBy { it.name.lowercase() }.map { it.name }
                    val ids = project.fieldIds(name)
                    val here = project.target(name).store.fields.map { ids.getValue(it.name) }
                    kotlin.check(here.size == there.size) { "$name does not have the fields of $source" }
                    project.data { own -> Originals.tie(own, Originals.Original(layer.id, file, source, here.zip(there).toMap(), stamps, tied.firstOrNull()?.kept), fids) }
                }
                null
            }?.let { return it }
            // Saved by somebody while it was read: what came in may be neither.
            if (!InPlace.unchanged(file, stamps)) throw IOException("${file.name} was changed while it was read")
            LongWork.last()
        } catch (e: Throwable) {
            runCatching { project.takeBack(made) }.onFailure(e::addSuppressed)
            return when (e) {
                is NoCrs -> refuse(ImportActions.NO_CRS, e.message.orEmpty())
                is LongWork.Stopped, is Error -> throw e
                is IOException -> refuse(ImportActions.UNREADABLE, e.message ?: "the file cannot be read")
                else -> throw e
            }
        }
        return ActionResult.Done(JsonObject(workspace.about() + ("made" to JsonArray(made.map(::JsonPrimitive)))))
    }

    private fun write(project: Project, p: JsonObject): ActionResult {
        val layer = p.text("layer")
        val all = project.data(Originals::of).mapNotNull { o -> project.layers.firstOrNull { it.id == o.layerId }?.let { it.name to o } }.filter { layer == null || it.first == layer }
        if (layer != null && all.isEmpty()) return ActionResult.Failed(NOT_TIED, "$layer is of no file")
        val word = if (p.text("language") == "zh") "原件" else "original"
        return ActionResult.Done(
            buildJsonObject {
                putJsonArray("layers") {
                    for ((name, original) in all) {
                        // A layer shared with a team since: its changes are others' too.
                        val told = try {
                            if (project.data(Outbox::linked)) throw Originals.NotWritten(TEAM, "a team's layers are written into no file")
                            Originals.write(project, original, word)?.let { w ->
                                buildJsonObject {
                                    put("changed", w.changed); put("added", w.added); put("deleted", w.deleted); put("short", w.short); put("kept", w.kept)
                                    putJsonArray("without") { w.without.forEach { add(JsonPrimitive(it)) } }
                                }
                            } ?: continue
                        } catch (e: Originals.NotWritten) {
                            buildJsonObject { put("failed", e.code); put("why", e.message); e.name?.let { put("name", it) } }
                        }
                        addJsonObject { put("layer", name); put("file", original.file.name); told.forEach { (k, v) -> put(k, v) } }
                    }
                }
            },
        )
    }

    private inner class OriginalAction(override val spec: ActionSpec, private val work: (Caller, Project, JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(CalculateActions.NO_PROJECT, "no project is open")
            return work(caller, project, params)
        }
    }

    companion object {
        const val OPEN = "layer.original.open"
        const val WRITE = "layer.original.write"
        const val LEAVE = "layer.original.leave"
        private const val IMPORT_ID = ImportActions.IMPORT
        private const val WORD = "原件 or original"

        /** Failure codes: not a format that is changed in place, a project's own file, a team's project, a layer that is of the file already, and one of no file. */
        const val FORMAT = "original_format"
        const val PROJECT = "original_project"
        const val TEAM = "original_team"
        const val TWICE = "original_twice"
        const val NOT_TIED = "original_none"

        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
