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
import kotlinx.serialization.json.putJsonObject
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
import org.geocrew.core.project.Templates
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

    /**
     * Why field [field] of [layer] is not to be deleted: it is what tells whose records are whose, and without it none of them
     * would be found again. Null for any other field.
     */
    fun held(project: Project, layer: String, field: String): ActionResult.Failed? {
        val r = project.data(::all).firstOrNull { project.shows(it) && (it.parent == layer && it.key == field || it.child == layer && it.link == field) } ?: return null
        return ActionResult.Failed(ChildActions.HELD, "$field tells which records of ${r.child} are of which feature of ${r.parent}: delete ${r.child} first")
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
        val wanted = all(ds)
        views(ds).forEach { drop(ds, it) }
        tell(ds, wanted)
    }

    /** Has [relations], whose layers are in file [ds] with their fields, known to other programs: in an export too, which has nothing else of GeoCrew's. */
    fun tell(ds: VectorDataset, relations: List<Relation>) {
        for (r in relations) {
            val view = view(r.childId)
            ds.sql(
                "CREATE VIEW ${identifier(view)} AS SELECT p.fid AS base_id, c.fid AS related_id FROM ${identifier(r.child)} c " +
                    "JOIN ${identifier(r.parent)} p ON p.${identifier(r.key)} = c.${identifier(r.link)}",
            )
            AttachmentTables.relate(ds, r.parent, r.child, view)
        }
    }

    /** Whose a record is: the feature's [fid] and what it is called ([name], null for one with no name); no fid when there is none with its number. */
    data class Owner(val fid: Long?, val name: String?)

    /** The rows of [relation]'s child that say whose they are, by fid, as edited: a number no feature has any more is of a feature that was deleted. */
    fun owners(project: Project, relation: Relation, parents: Unsaved?, records: Unsaved?): Map<Long, Owner> {
        val named = nameField(project, relation.parent)
        val owners = HashMap<String, Owner>()
        val changed = parents?.touched.orEmpty()
        val name = named?.let(::identifier) ?: "NULL"
        for (r in project.data { ds -> rows(ds, "SELECT (fid + 0) AS f, ${identifier(relation.key)} AS k, $name AS n FROM ${identifier(relation.parent)} WHERE ${identifier(relation.key)} IS NOT NULL ORDER BY fid") }) {
            val fid = r["f"]?.toDoubleOrNull()?.toLong() ?: continue
            if (fid !in changed) owners.putIfAbsent(r["k"].orEmpty(), Owner(fid, r["n"]?.takeIf(String::isNotBlank)))
        }
        for (f in parents?.features.orEmpty()) text(f, relation.key)?.let { owners.putIfAbsent(it, Owner(f.fid, named?.let { n -> text(f, n) })) }
        val touched = records?.touched.orEmpty()
        val links = links(project, relation).filterKeys { it !in touched } + records?.features.orEmpty().mapNotNull { f -> text(f, relation.link)?.let { f.fid to it } }
        return links.mapValues { (_, key) -> owners[key] ?: Owner(null, null) }
    }

    /** The record number each saved row of [relation]'s child has, by fid; those with none left out. */
    fun links(project: Project, relation: Relation): Map<Long, String> = numbers(project, relation.child, relation.link)

    /** The record number each saved feature of [relation]'s parent has, by fid; those with none left out. */
    fun keys(project: Project, relation: Relation): Map<Long, String> = numbers(project, relation.parent, relation.key)

    private fun numbers(project: Project, layer: String, field: String): Map<Long, String> =
        project.data { ds -> rows(ds, "SELECT (fid + 0) AS f, ${identifier(field)} AS k FROM ${identifier(layer)} WHERE ${identifier(field)} IS NOT NULL") }
            .mapNotNull { r -> r["f"]?.toDoubleOrNull()?.toLong()?.let { fid -> r["k"]?.takeIf(String::isNotBlank)?.let { fid to it } } }.toMap()

    /**
     * Writes beside each record whose it is, for whoever reads an export
     * without GeoCrew: a column called as the layer it is under, with the
     * feature's name, or # and its number where it has none. Only ever in an
     * export's own copy, for [relations] as they were in the project.
     */
    fun nameOwners(copy: Project, relations: List<Relation>) {
        for (r in relations) {
            val fields = copy.target(r.child).store.fields.map { it.name } + "fid" + "geom"
            val column = generateSequence(1) { it + 1 }.map { if (it == 1) r.parent else "${r.parent} $it" }.first { n -> fields.none { it.equals(n, ignoreCase = true) } }
            val name = nameField(copy, r.parent)?.let { "NULLIF(TRIM(p.${identifier(it)}), '')" }
            copy.addField(r.child, column, FieldType.STRING)
            copy.data { ds ->
                // By an index: looked through whole for each record, ten thousand points under ten thousand records would never end.
                ds.sql("CREATE INDEX geocrew_owner ON ${identifier(r.parent)} (${identifier(r.key)})")
                ds.sql(
                    "UPDATE ${identifier(r.child)} SET ${identifier(column)} = (SELECT ${if (name == null) "'#' || p.fid" else "COALESCE($name, '#' || p.fid)"} " +
                        "FROM ${identifier(r.parent)} p WHERE p.${identifier(r.key)} = ${identifier(r.child)}.${identifier(r.link)} ORDER BY p.fid LIMIT 1)",
                )
                ds.sql("DROP INDEX geocrew_owner")
            }
        }
        if (relations.isNotEmpty()) copy.relearn()
    }

    private fun nameField(project: Project, layer: String): String? {
        val names = project.target(layer).store.fields.map { it.name }
        return Templates.all.firstNotNullOfOrNull { it.column(Templates.NAME, names) } ?: Kml.nameField(project.layers.first { it.name == layer }, names)
    }

    private fun view(childId: String) = PREFIX + childId.replace("-", "")

    private fun views(ds: VectorDataset): List<String> =
        rows(ds, "SELECT name FROM sqlite_master WHERE type = 'view'").mapNotNull { it["name"] }.filter { it.startsWith(PREFIX) }

    private fun drop(ds: VectorDataset, view: String) {
        ds.sql("DROP VIEW ${identifier(view)}")
        AttachmentTables.unrelate(ds, view)
    }

    private fun has(ds: VectorDataset, type: String, name: String) = rows(ds, "SELECT name FROM sqlite_master WHERE type = '$type' AND name = ${quote(name)}").isNotEmpty()

    /** What the views that say whose the records are are called by. */
    const val PREFIX = "geocrew_children_"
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
                "The records under a feature of a layer of the open project, as edited: for each table under the layer its name (table) and its rows, each with fid and properties. " +
                    "With fids instead of fid, of several features, only how many rows each table has under them (count)",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER, "fid": {"type": "integer"}, "fids": {"type": "array", "items": {"type": "integer"}, "minItems": 1}}}"""),
                Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "野外点", "fid": 12}""")),
            ),
        ) { project, p ->
            val layer = p.text("layer")!!
            p["fids"]?.let { several ->
                val under = under(project, layer, several.jsonArray.map { it.jsonPrimitive.content.toDouble().toLong() }.toSet())
                return@ChildAction ActionResult.Done(buildJsonObject { putJsonArray("tables") { for ((r, fids) in under) addJsonObject { put("table", r.child); put("count", fids.size) } } })
            }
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
                OWNERS, "Whose records these are",
                "For a table of records (layer) of the open project, as edited: the layer they are under (of, null for a layer that holds no records) and by each record's fid the feature it belongs to (rows): its fid, and its name when it has one. " +
                    "One whose feature is not there any more has neither; a record that says of none is left out",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {$LAYER}}"""),
                Risk.VIEW, Stability.PREVIEW, examples = listOf(json("""{"layer": "产状"}""")),
            ),
        ) { project, p ->
            val relation = Children.parentOf(project, p.text("layer")!!)
            val owners = relation?.let { Children.owners(project, it, workspace.editing.unsaved(it.parent), workspace.editing.unsaved(it.child)) }.orEmpty()
            ActionResult.Done(
                buildJsonObject {
                    put("of", relation?.parent)
                    putJsonObject("rows") {
                        for ((fid, owner) in owners) put(fid.toString(), buildJsonObject { owner.fid?.let { put("fid", it) }; owner.name?.let { put("name", it) } })
                    }
                },
            )
        },
        ChildAction(
            ActionSpec(
                ADD, "Add record",
                "Adds a record with values to table, one of those under the layer ($LIST), for the feature with fid; both layers are being edited. Its attachments are given as to feature.add. One step of undo, with the feature's record number when it had none yet",
                json("""{"type": "object", "additionalProperties": false, "required": ["layer", "fid", "table"], "properties": {$LAYER, "fid": {"type": "integer"}, "table": {"type": "string"}, "values": {"type": "object"}, "attachments": {"type": "array", "items": {"type": "object"}}}}"""),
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
                workspace.editing.together(numbered + Editing.Step.Add(table, null, values, Editing.attachments(p["attachments"], emptySet())))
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
            fids.firstOrNull { found(project, layer, it) == null }?.let { return@ChildAction ActionResult.Failed(NOT_FOUND, "$layer has no feature $it") }
            val records = under(project, layer, fids.toSet()).flatMap { (r, under) -> under.map { r.child to it } }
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
        if (layer in workspace.editing.layersBeingEdited) workspace.editing.feature(layer, fid) else project.target(layer).store.feature(fid)

    // The records, by fid, that each table under [layer] has of features [fids], as edited. All of a table's numbers are read at once: features may be many.
    private fun under(project: Project, layer: String, fids: Set<Long>): List<Pair<Children.Relation, List<Long>>> = Children.of(project, layer).map { r ->
        val parents = workspace.editing.unsaved(layer)
        val records = workspace.editing.unsaved(r.child)
        val keys = Children.keys(project, r).filterKeys { it in fids && it !in parents?.touched.orEmpty() }.values.toMutableSet()
        parents?.features.orEmpty().filter { it.fid in fids }.mapNotNullTo(keys) { Children.text(it, r.key) }
        r to Children.links(project, r).filter { (fid, key) -> key in keys && fid !in records?.touched.orEmpty() }.keys.sorted() +
            records?.features.orEmpty().filter { Children.text(it, r.link) in keys }.map { it.fid }
    }

    private fun create(project: Project, p: JsonObject): ActionResult {
        val layer = p.text("layer")!!
        if (Children.parentOf(project, layer) != null) return ActionResult.Failed(NESTED, "$layer holds records itself")
        val chinese = p.text("language") == "zh"
        val kind = ChildKind.valueOf(p.text("kind")!!.uppercase())
        // One the team deleted is hidden here and still has its name, which nobody sees is taken: the new one takes a number.
        val wanted = p.text("name")!!.trim()
        val name = if (project.layers.none { it.name.equals(wanted, ignoreCase = true) }) project.freeLayerName(wanted) else wanted
        return workspace.changingLayers(project, layer) {
            val parent = project.layers.single { it.name == layer }
            val fields = kind.fields.map { it.field(chinese) }
            val link = free(if (chinese) "所属记录号" else "Belongs to", fields.map { it.name })
            // The table first: when it cannot be made, the layer is left as it was, with no field nobody asked for.
            val made = project.createTable(name, fields + Field(link, FieldType.STRING))
            val key = Children.of(project, layer).firstOrNull()?.key ?: keyField(project, layer, if (chinese) "记录号" else "Record ID")
            val of = ChildOf(parent.id, project.fieldIds(name).getValue(link), project.fieldIds(layer).getValue(key))
            project.setForm(made.id, LayerForm.withParent(null, of))
        }
    }

    // The field for the record numbers of [layer]'s features: a new one, or one an attempt cut short left there with nothing in it.
    private fun keyField(project: Project, layer: String, wanted: String): String {
        val there = project.target(layer).store.fields
        val left = there.firstOrNull { it.name == wanted && it.type == FieldType.STRING }
        if (left != null && project.data { ds -> rows(ds, "SELECT 1 AS n FROM ${identifier(layer)} WHERE ${identifier(wanted)} IS NOT NULL LIMIT 1") }.isEmpty()) return wanted
        return free(wanted, there.map { it.name }).also { project.addField(layer, it, FieldType.STRING) }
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
        const val OWNERS = "child.owners"
        const val DELETE = "feature.delete.whole"

        /** Records of records are not kept. */
        const val NESTED = "nested"
        const val NO_TABLE = "no_table"

        /** The field tells whose the records are, and stays while there are any. */
        const val HELD = "record_number"
        const val NOT_FOUND = "not_found"

        /** The feature has no record number yet, and is one this member may not change. */
        const val PARENT_READ_ONLY = "parent_read_only"

        private const val LAYER = """"layer": {"type": "string"}"""

        private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
        private fun JsonObject.fid(): Long? = text("fid")?.toDoubleOrNull()?.toLong()
    }
}
