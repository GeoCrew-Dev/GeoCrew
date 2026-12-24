package org.geocrew.storage

import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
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
import org.geocrew.core.edit.ReadOnlyLayer
import org.geocrew.core.edit.Unsaved
import org.geocrew.core.edit.ValueRange
import org.geocrew.core.project.ChildOf
import org.geocrew.core.project.LayerForm
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.core.sync.Workspace as Rules
import org.geocrew.nativelib.VectorDataset

/**
 * Records under a feature, several of a kind (ADR 0026): a layer without
 * shapes whose rows each belong to a feature of another layer, the one whose
 * record number is what they have in a field of their own. Which layer is
 * whose is in the child's form ([ChildOf]). For other programs each such pair
 * is a relationship of the Related Tables Extension, through a view that is
 * made of the two fields.
 */
internal object Children {
    /** Layer [child]'s rows are of the features of [parent]: each of the one whose field [key] has what its field [link] has. */
    data class Relation(val parentId: String, val parent: String, val childId: String, val child: String, val link: String, val key: String)

    /** The relations in the file, those whose layers and fields are all there. */
    fun all(ds: VectorDataset): List<Relation> {
        if (!has(ds, "table", ProjectFormat.FORMS_TABLE)) return emptyList()
        val parents = rows(ds, "SELECT layer_id, form FROM ${ProjectFormat.FORMS_TABLE}").mapNotNull { r ->
            val form = runCatching { Json.parseToJsonElement(r["form"].orEmpty()).jsonObject }.getOrNull()
            LayerForm.childOf(form)?.let { r.getValue("layer_id")!! to it }
        }
        if (parents.isEmpty()) return emptyList()
        val tables = rows(ds, "SELECT table_name, id FROM ${ProjectFormat.LAYERS_TABLE}").associate { it["id"] to it["table_name"] }
        return parents.mapNotNull { (id, of) ->
            val child = tables[id] ?: return@mapNotNull null
            val parent = tables[of.layer] ?: return@mapNotNull null
            fun field(table: String, field: String) = Outbox.fieldIds(ds, table).entries.firstOrNull { it.value == field }?.key
            Relation(of.layer, parent, id, child, field(child, of.field) ?: return@mapNotNull null, field(parent, of.key) ?: return@mapNotNull null)
        }
    }

    /** The relation of layer [layer]'s rows to those they belong to; null for a layer of its own. */
    fun parentOf(project: Project, layer: String): Relation? = project.data(::all).firstOrNull { it.child == layer && project.shows(it) }

    /** What layers hang under [layer], in the project's order. */
    fun of(project: Project, layer: String): List<Relation> {
        val order = project.layers.map { it.name }
        return project.data(::all).filter { it.parent == layer && project.shows(it) }.sortedBy { order.indexOf(it.child) }
    }

    private fun Project.shows(r: Relation) = layers.any { it.name == r.child } && layers.any { it.name == r.parent }

    /** The rows of [relation]'s child that have the record number [key], as edited: the saved ones by fid, then the new ones in their order. */
    fun rows(project: Project, relation: Relation, key: String, unsaved: Unsaved?): List<Feature> {
        val touched = unsaved?.touched.orEmpty()
        val fids = project.data { ds -> rows(ds, "SELECT (fid + 0) AS f FROM ${identifier(relation.child)} WHERE ${identifier(relation.link)} = ${quote(key)} ORDER BY fid") }
            .mapNotNull { it["f"]?.toDoubleOrNull()?.toLong() }.filter { it !in touched }
        val store = project.target(relation.child).store
        val edited = unsaved?.features.orEmpty().filter { text(it, relation.link) == key }
        return (fids.mapNotNull(store::feature) + edited.filter { it.fid >= 0 }).sortedBy { it.fid } + edited.filter { it.fid < 0 }.sortedByDescending { it.fid }
    }

    fun text(f: Feature, field: String): String? = (f.properties[field] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }

    /** The record number feature [f] of [relation]'s parent has or is to get: the id the team knows it by, which any other member would give it too, or a new one. */
    fun keyFor(project: Project, relation: Relation, f: Feature): String = text(f, relation.key)
        ?: project.data { ds ->
            if (f.fid < 0 || !has(ds, "table", ProjectFormat.ROWS_TABLE)) null
            else rows(ds, "SELECT uuid FROM ${ProjectFormat.ROWS_TABLE} WHERE layer_id = ${quote(relation.parentId)} AND fid = ${f.fid} AND seq > 0").firstOrNull()?.get("uuid")
        } ?: UUID.randomUUID().toString()

    /**
     * Makes [change] of the file's layers or fields with the views of the
     * relations out of the way, which SQLite would not let be changed under
     * them, and makes them again after, of what is there then. [relearn] opens
     * the [file] again.
     */
    fun <T> apart(file: () -> VectorDataset, relearn: () -> Unit, change: () -> T): T {
        val had = views(file())
        had.forEach { drop(file(), it) }
        // GDAL keeps the relationships it read as it opened the file, and would look for their views.
        if (had.isNotEmpty()) relearn()
        try {
            return change()
        } finally {
            if (had.isNotEmpty()) register(file())
        }
    }

    /** Has the relations there are, and no others, known to other programs. */
    fun register(ds: VectorDataset) {
        val wanted = all(ds).associateBy { view(it.childId) }
        views(ds).forEach { drop(ds, it) }
        for ((view, r) in wanted) {
            ds.sql(
                "CREATE VIEW ${identifier(view)} AS SELECT p.fid AS base_id, c.fid AS related_id FROM ${identifier(r.child)} c " +
                    "JOIN ${identifier(r.parent)} p ON p.${identifier(r.key)} = c.${identifier(r.link)}",
            )
            AttachmentTables.relate(ds, r.parent, r.child, view)
        }
    }

    private fun view(childId: String) = PREFIX + childId.replace("-", "")

    private fun views(ds: VectorDataset): List<String> =
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'view'").mapNotNull { it["name"] }.filter { it.startsWith(PREFIX) }

    private fun drop(ds: VectorDataset, view: String) {
        ds.sql("DROP VIEW ${identifier(view)}")
        AttachmentTables.unrelate(ds, view)
    }

    private fun has(ds: VectorDataset, type: String, name: String) = rows(ds, "SELECT name FROM sqlite_master WHERE type = '$type' AND name = ${quote(name)}").isNotEmpty()

    private const val PREFIX = "geocrew_children_"
}

/** The kinds of records a feature can have several of that come with fields of their own, each field with its name in Chinese and in English. */
private enum class ChildKind(val fields: List<Kept>) {
    ATTITUDE(
        listOf(
            Kept("类型", "Kind", FieldType.STRING, options = listOf("层理", "片理", "节理", "断层面", "其他") to listOf("Bedding", "Foliation", "Joint", "Fault plane", "Other")),
            Kept("倾向", "Dip direction", FieldType.INTEGER, ValueRange(0.0, 360.0)), Kept("倾角", "Dip", FieldType.INTEGER, ValueRange(0.0, 90.0)), Kept("描述", "Description", FieldType.STRING),
        ),
    ),
    SAMPLE(listOf(Kept("样品编号", "Sample no.", FieldType.STRING), Kept("岩性", "Rock", FieldType.STRING), Kept("取样深度", "Depth", FieldType.REAL), Kept("描述", "Description", FieldType.STRING))),
    BED(listOf(Kept("顶深", "From", FieldType.REAL), Kept("底深", "To", FieldType.REAL), Kept("岩性", "Rock", FieldType.STRING), Kept("描述", "Description", FieldType.STRING))),
    NOTE(listOf(Kept("描述", "Description", FieldType.STRING)));

    class Kept(private val zh: String, private val en: String, private val type: FieldType, private val range: ValueRange? = null, private val options: Pair<List<String>, List<String>>? = null) {
        fun field(chinese: Boolean) = Field(if (chinese) zh else en, type, range, options?.let { if (chinese) it.first else it.second })
    }
}

/** Records under a feature (ADR 0026) as actions: for the form that lists them, and the AI. */
class ChildActions(private val workspace: Workspace) {
    val actions: List<Action> = listOf(
        ChildAction(
            ActionSpec(
                CREATE, "New kind of records",
                "Makes a table of records under layer [layer] of the open project, called name, of which each feature of the layer can have several: kind attitude (kind, dip direction, dip), sample, bed (from, to, rock) or note (a description), " +
                    "field names in language. It is a layer without shapes like any other: fields are added to it with layer.field.add. No layer may have unsaved edits. A table's records have none of their own",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer", "name", "kind"], "properties": {$LAYER, "name": {"type": "string"}, "kind": {"enum": ["attitude", "sample", "bed", "note"]}, "language": {"enum": ["zh", "en"], "default": "en"}}}"""),
                Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "name": "产状", "kind": "attitude", "language": "zh"}""")),
            ),
        ) { project, p -> create(project, p) },
        ChildAction(
            ActionSpec(
                LIST, "Records of a feature",
                "The records under a feature of a layer of the open project, as edited: for each table under the layer its name (table) and its rows, each with fid and properties",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER, "fid": {"type": "integer"}}}"""),
                Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "fid": 12}""")),
            ),
        ) { project, p ->
            val layer = p.text("layer")!!
            val fid = p.fid()
            val feature = fid?.let { found(project, layer, it) ?: return@ChildAction ActionResult.Failed(NOT_FOUND, "$layer has no feature $it") }
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("tables") {
                        for (r in Children.of(project, layer)) addJsonObject {
                            put("table", r.child)
                            putJsonArray("rows") {
                                val key = feature?.let { Children.text(it, r.key) } ?: return@putJsonArray
                                for (f in Children.rows(project, r, key, workspace.editing.unsaved(r.child))) addJsonObject {
                                    put("fid", f.fid)
                                    put("properties", JsonObject(f.properties - r.link))
                                }
                            }
                        }
                    }
                },
            )
        },
        ChildAction(
            ActionSpec(
                ADD, "Add record",
                "Adds a record with values to table, one of those under the layer ($LIST), for the feature with fid; both layers are being edited. One step of undo, with the feature's record number when it had none yet",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer", "fid", "table"], "properties": {$LAYER, "fid": {"type": "integer"}, "table": {"type": "string"}, "values": {"type": "object"}}}"""),
                Risk.EDIT, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "fid": 12, "table": "产状", "values": {"倾向": 135, "倾角": 40}}""")),
            ),
        ) { project, p ->
            val layer = p.text("layer")!!
            val table = p.text("table")!!
            val relation = Children.of(project, layer).firstOrNull { it.child == table } ?: return@ChildAction ActionResult.Failed(NO_TABLE, "$layer has no records in $table")
            for (l in listOf(layer, table)) if (l !in workspace.editing.layersBeingEdited) return@ChildAction ActionResult.Failed("not-editing", "layer $l is not being edited")
            val feature = found(project, layer, p.fid()!!) ?: return@ChildAction ActionResult.Failed(NOT_FOUND, "$layer has no feature ${p.fid()}")
            val key = Children.keyFor(project, relation, feature)
            val numbered = if (Children.text(feature, relation.key) != null) emptyList() else listOf(Editing.Step.Change(layer, feature.fid, JsonObject(mapOf(relation.key to JsonPrimitive(key)))))
            // A teammate's feature this member may not change can have no number written on it.
            if (numbered.isNotEmpty() && (workspace.denies(project, relation.parentId, Rules.EDIT_ROWS) || feature.fid in workspace.notMine(project, relation.parentId))) {
                return@ChildAction ActionResult.Failed(PARENT_READ_ONLY, "feature ${feature.fid} of $layer has no record number yet, and the team lets this member not change it")
            }
            val values = JsonObject((p["values"] as? JsonObject).orEmpty() + (relation.link to JsonPrimitive(key)))
            val (fids, undo) = try {
                workspace.editing.together(numbered + Editing.Step.Add(table, null, values))
            } catch (e: ReadOnlyLayer) {
                return@ChildAction ActionResult.Failed("read-only", e.message.orEmpty())
            }
            ActionResult.Done(buildJsonObject { put("fid", fids.last()) }, undo)
        },
        ChildAction(
            ActionSpec(
                DELETE, "Delete with records",
                "Deletes the features of a layer being edited with fids, and with them all records under them, in one step of undo; says how many records went (records). The tables with any are being edited too",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer", "fids"], "properties": {$LAYER, "fids": {"type": "array", "items": {"type": "integer"}, "minItems": 1}}}"""),
                Risk.DELETE, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "fids": [12]}""")),
            ),
        ) { project, p ->
            val layer = p.text("layer")!!
            val fids = p.getValue("fids").jsonArray.map { it.jsonPrimitive.content.toDouble().toLong() }.distinct()
            val features = fids.map { found(project, layer, it) ?: return@ChildAction ActionResult.Failed(NOT_FOUND, "$layer has no feature $it") }
            val records = Children.of(project, layer).flatMap { r ->
                val unsaved = workspace.editing.unsaved(r.child)
                features.mapNotNull { Children.text(it, r.key) }.distinct().flatMap { Children.rows(project, r, it, unsaved) }.map { r.child to it.fid }
            }
            for (l in setOf(layer) + records.map { it.first }) if (l !in workspace.editing.layersBeingEdited) return@ChildAction ActionResult.Failed("not-editing", "layer $l is not being edited")
            val (_, undo) = try {
                workspace.editing.together(records.map { (table, fid) -> Editing.Step.Delete(table, fid) } + fids.map { Editing.Step.Delete(layer, it) })
            } catch (e: ReadOnlyLayer) {
                return@ChildAction ActionResult.Failed("read-only", e.message.orEmpty())
            }
            ActionResult.Done(buildJsonObject { putJsonArray("fids") { fids.forEach { add(JsonPrimitive(it)) } }; put("records", records.size) }, undo)
        },
    )

    private fun found(project: Project, layer: String, fid: Long): Feature? =
        if (workspace.editing.features(layer) != null) workspace.editing.feature(layer, fid) else project.target(layer).store.feature(fid)

    private fun create(project: Project, p: JsonObject): ActionResult {
        val layer = p.text("layer")!!
        if (Children.parentOf(project, layer) != null) return ActionResult.Failed(NESTED, "$layer holds records itself")
        val chinese = p.text("language") == "zh"
        val kind = ChildKind.valueOf(p.text("kind")!!.uppercase())
        return workspace.changingLayers(project, layer) {
            val name = p.text("name")!!.trim()
            val parent = project.layers.single { it.name == layer }
            val key = Children.of(project, layer).firstOrNull()?.key ?: free(if (chinese) "记录号" else "Record ID", project.target(layer).store.fields.map { it.name }).also { project.addField(layer, it, FieldType.STRING) }
            val fields = kind.fields.map { it.field(chinese) }
            val link = free(if (chinese) "所属记录号" else "Belongs to", fields.map { it.name })
            val made = project.createTable(name, fields + Field(link, FieldType.STRING))
            val of = ChildOf(parent.id, project.fieldIds(name).getValue(link), project.fieldIds(layer).getValue(key))
            project.setForm(made.id, LayerForm.withParent(null, of))
        }
    }

    private fun free(wanted: String, taken: List<String>) = generateSequence(1) { it + 1 }.map { if (it == 1) wanted else "$wanted $it" }.first { n -> taken.none { it.equals(n, ignoreCase = true) } }

    private inner class ChildAction(override val spec: ActionSpec, private val work: (Project, JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
            val project = workspace.current ?: return ActionResult.Failed(CalculateActions.NO_PROJECT, "no project is open")
            val layer = params.text("layer")!!
            if (project.layers.none { it.name == layer }) return ActionResult.Failed(CalculateActions.NO_LAYER, "there is no layer $layer")
            return work(project, params)
        }
    }

    companion object {
        const val CREATE = "child.create"
        const val LIST = "child.list"
        const val ADD = "child.add"
        const val DELETE = "feature.delete.whole"

        /** Records of records are not kept. */
        const val NESTED = "nested"
        const val NO_TABLE = "no_table"
        const val NOT_FOUND = "not_found"

        /** The feature has no record number yet, and is one this member may not change. */
        const val PARENT_READ_ONLY = "parent_read_only"

        private const val LAYER = """"layer": {"type": "string"}"""

        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.fid(): Long? = text("fid")?.toDoubleOrNull()?.toLong()
    }
}
