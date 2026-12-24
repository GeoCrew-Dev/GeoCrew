package org.geocrew.storage

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.LayerStore
import org.geocrew.core.edit.Unsaved
import org.geocrew.core.project.BadFunction
import org.geocrew.core.project.Calls
import org.geocrew.core.project.Filters
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.ProjectFormat.identifier
import org.geocrew.core.project.ProjectFormat.quote
import org.geocrew.nativelib.VectorDataset

/** A failure: [layer]'s filter cannot be used (a field it names was renamed or deleted, say), so there is no telling which of its features are meant. */
class BadFilter(val layer: String) : Exception("the filter of $layer cannot be used: put it right or clear it")

/** A failure: a condition given for [layer]'s features cannot be used: it names a field the layer has not, or is not written as SQL writes one; [code] says what kind of mistake it is ([AnalysisActions.EXPRESSION_FAILURES]). */
class BadCondition(val layer: String, message: String, val code: String = AnalysisActions.BAD_CONDITION) : Exception(message)

/**
 * Each layer's filter (ADR 0007): one SQLite expression, true for the
 * features the map, the attribute table and an export show. It is how the
 * layer shows on this phone, like its display, and not sent to the team:
 * a sync sends every feature.
 */
object LayerFilters {
    /**
     * What a filter let through and how many it left out ([hidden]), and
     * whether it could not be used (a field it names has gone, say): then
     * everything shows.
     */
    data class Shown(val features: List<Feature>, val hidden: Int = 0, val broken: Boolean = false)

    /** The filters of [project]'s layers, by layer id. */
    fun of(project: Project): Map<String, String> = project.data { ds ->
        val made = rows(ds, "SELECT name FROM sqlite_master WHERE type = 'table' AND name = '${ProjectFormat.FILTER_TABLE}'").isNotEmpty()
        if (!made) return@data emptyMap()
        rows(ds, "SELECT layer_id, expression FROM ${ProjectFormat.FILTER_TABLE}").mapNotNull { row ->
            val id = row["layer_id"] ?: return@mapNotNull null
            row["expression"]?.takeIf { it.isNotBlank() }?.let { id to it }
        }.toMap()
    }

    /** The filter of layer [layer]; null when it has none. */
    fun of(project: Project, layer: String): String? = project.layers.firstOrNull { it.name == layer }?.let { of(project)[it.id] }

    /**
     * Sets the filter of layer [layer] to [expression], or takes it off when
     * it is null or blank; saved at once, not undone. It must be one
     * expression (no semicolon) that the layer's table takes, or it is refused ([BadCondition]).
     */
    fun set(project: Project, layer: String, expression: String?) {
        val found = project.layers.firstOrNull { it.name == layer } ?: throw IllegalArgumentException("there is no layer $layer")
        val text = expression?.trim().orEmpty()
        project.records { ds ->
            ds.sql(ProjectFormat.FILTER_SCHEMA)
            if (text.isEmpty()) {
                ds.sql("DELETE FROM ${ProjectFormat.FILTER_TABLE} WHERE layer_id = ${quote(found.id)}")
                return@records
            }
            check(project, ds, layer, text)
            ds.sql("INSERT OR REPLACE INTO ${ProjectFormat.FILTER_TABLE} (layer_id, expression) VALUES (${quote(found.id)}, ${quote(text)})")
        }
    }

    /**
     * Layer [from] is being renamed to [to]: the filters and the styles' rules
     * of [project] that look into it by its name (in_area('工作区')) go along.
     */
    internal fun layerRenamed(project: Project, from: String, to: String) = project.data { ds ->
        for ((id, filter) in of(project)) {
            val now = Calls.layerRenamed(filter, from, to)
            if (now != filter) ds.sql("UPDATE ${ProjectFormat.FILTER_TABLE} SET expression = ${quote(now)} WHERE layer_id = ${quote(id)}")
        }
        for ((id, style) in project.styles) {
            val rules = (style["rules"] as? JsonArray)?.map { r ->
                val where = ((r as? JsonObject)?.get("where") as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@map r
                JsonObject(r + ("where" to JsonPrimitive(Calls.layerRenamed(where, from, to))))
            }
            val words = labelExprOf(style)?.let { Calls.layerRenamed(it, from, to) }
            val now = JsonObject(style + listOfNotNull(rules?.let { "rules" to JsonArray(it) }, words?.let { "label_expr" to JsonPrimitive(it) }))
            if (now != style) ds.sql("UPDATE ${ProjectFormat.STYLE_TABLE} SET style = ${quote(now.toString())} WHERE layer_id = ${quote(id)}")
        }
    }

    // Refuses [text] unless it is one expression that [layer]'s table takes.
    private fun check(project: Project, ds: VectorDataset, layer: String, text: String) {
        require(';' !in text) { "a filter is one expression, with no semicolon" }
        // SQLite reads a quoted name that is no column as text, which would compare a word and match quietly.
        missing(project, layer, text)?.let { throw BadCondition(layer, "the layer has no field $it", AnalysisActions.EXPRESSION_FIELD) }
        try {
            rows(ds, "SELECT fid AS $FID FROM ${identifier(layer)} WHERE (${project.expressions.ready(layer, text)}) LIMIT 1")
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: Exception) {
            throw cannot(layer, e, text)
        }
    }

    // What [e], met while running expression [text] on [layer], says of it.
    private fun cannot(layer: String, e: Exception, text: String) =
        if (Calls.wide(text)) BadCondition(layer, "a bracket, a comma, a quotation mark or a sign is a full-width one, which SQL does not know", BadFunction.WIDE)
        else BadCondition(layer, if (e is BadFunction) e.message!! else "$layer cannot use this condition: ${e.message}", (e as? BadFunction)?.code ?: AnalysisActions.BAD_CONDITION)

    /** Refuses ([BadCondition]) condition [where] of a rule of layer [layer]'s style, where [set] would a filter. */
    fun checkRule(project: Project, layer: String, where: String) = try {
        project.data { ds -> check(project, ds, layer, where) }
    } catch (e: IllegalArgumentException) {
        throw cannot(layer, e, where)
    }

    /**
     * Which of a style's rules each feature is drawn by: by its fid, the place
     * in the list of the first whose condition it meets, none for one that
     * meets none. [broken] are the places of those the layer cannot use (a
     * field one names has gone, say), which no feature meets.
     */
    data class Ruled(val rules: Map<Long, Int>, val broken: List<Int> = emptyList())

    /**
     * Which of [wheres], the conditions of layer [layer]'s style, its features
     * meet first: the saved ones, with [filtered] only those its filter lets
     * through, and in place of those they change what the edits not saved yet
     * make of the layer ([unsaved]); with [fids], of the saved ones only those.
     */
    fun ruled(project: Project, layer: String, wheres: List<String>, unsaved: Unsaved?, filtered: Boolean = false, fids: Collection<Long>? = null): Ruled = project.data { ds ->
        val fields = project.target(layer).store.fields
        val only = only(project, layer, filtered, fids)
        fun run(places: Collection<Int>): Map<Long, Int> {
            val found = HashMap<Long, Int>()
            if (places.isEmpty()) return found
            fun which(ready: List<String>) = "CASE " + places.withIndex().joinToString(" ") { (i, place) -> "WHEN (${ready[i]}) THEN $place" } + " END"
            fun take(which: String, from: String, skip: Set<Long>) = rows(ds, "SELECT (fid + 0) AS $FID, $which AS $RULE FROM $from").forEach { row ->
                val rule = row[RULE]?.toDoubleOrNull()?.toInt() ?: return@forEach
                row[FID]?.toDoubleOrNull()?.toLong()?.takeIf { it !in skip }?.let { found[it] = rule }
            }
            take(which(places.map { project.expressions.ready(layer, wheres[it]) }), identifier(layer) + if (only == null) "" else " WHERE ($only)", unsaved?.touched.orEmpty())
            if (unsaved != null) {
                val batches = batches(fields, unsaved.features)
                project.expressions.on(layer, unsaved.features, batches, places.map { wheres[it] }) { ready -> batches.forEach { take(which(ready), "($it)", emptySet()) } }
            }
            return found
        }
        val (whole, wrong) = wheres.indices.partition { ';' !in wheres[it] && missing(project, layer, wheres[it]) == null }
        try {
            Ruled(run(whole), wrong)
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: Exception) {
            // One that fails must not take the others with it: each is tried by itself, on the table, which tells it as well.
            val fine = whole.filter { runCatching { check(project, ds, layer, wheres[it]) }.isSuccess }
            runCatching { Ruled(run(fine), (wheres.indices - fine.toSet()).toList()) }.getOrElse { Ruled(emptyMap(), wheres.indices.toList()) }
        }
    }

    /**
     * What [expression], the words of layer [layer]'s labels, comes to for
     * each feature, by its fid: the saved ones, with [filtered] only those the
     * layer's filter lets through, and in place of those they change what the
     * edits not saved yet make of the layer ([unsaved]). Nothing for one it
     * gives nothing. Null when the layer cannot use it (a field it names has gone, say).
     */
    fun worded(project: Project, layer: String, expression: String, unsaved: Unsaved?, filtered: Boolean = false, fids: Collection<Long>? = null): Map<Long, String>? {
        if (';' in expression || missing(project, layer, expression) != null) return null
        return try {
            project.data { ds ->
                val only = only(project, layer, filtered, fids)
                val found = HashMap<Long, String>()
                fun take(ready: String, from: String, skip: Set<Long>) = rows(ds, "SELECT (fid + 0) AS $FID, CAST(($ready) AS TEXT) AS $WORDS FROM $from").forEach { row ->
                    val words = row[WORDS]?.takeIf { it.isNotBlank() } ?: return@forEach
                    row[FID]?.toDoubleOrNull()?.toLong()?.takeIf { it !in skip }?.let { found[it] = words }
                }
                take(project.expressions.ready(layer, expression), identifier(layer) + if (only == null) "" else " WHERE ($only)", unsaved?.touched.orEmpty())
                if (unsaved != null) {
                    val batches = batches(project.target(layer).store.fields, unsaved.features)
                    project.expressions.on(layer, unsaved.features, batches, listOf(expression)) { (ready) -> batches.forEach { take(ready, "($it)", emptySet()) } }
                }
                found
            }
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    // Which saved rows are meant: those the layer's filter lets through when [filtered], those of [fids] when there are some; null for all.
    private fun only(project: Project, layer: String, filtered: Boolean, fids: Collection<Long>?): String? =
        listOfNotNull(if (filtered) usable(project, layer) else null, fids?.let { "fid IN (${it.joinToString()})" }).joinToString(" AND ") { "($it)" }.ifEmpty { null }

    // The first name in double quotes in [expression] that is no field of [layer]; null when each is one.
    internal fun missing(project: Project, layer: String, expression: String): String? {
        val fields = project.target(layer).store.fields.map { it.name } + "fid"
        return Filters.quotedNames(expression).firstOrNull { name -> fields.none { it.equals(name, ignoreCase = true) } }
    }

    /**
     * The saved features of layer [layer] that its filter lets through, all of
     * them when it has none: what an analysis works on and an export holds, as
     * the map shows it. Those it leaves out are not read. Refused ([BadFilter])
     * when the filter cannot be used, where the map shows everything and says so.
     */
    fun saved(project: Project, layer: String): List<Feature> {
        val shown = shown(project, layer, null, packed = false)
        if (shown.broken) throw BadFilter(layer)
        return shown.features
    }

    /**
     * The filter of layer [layer] as SQLite can run it on the layer's table
     * ([Expressions.ready]); null when the layer cannot use it, or has none,
     * and all its features show.
     */
    fun usable(project: Project, layer: String): String? {
        val expression = of(project, layer) ?: return null
        if (missing(project, layer, expression) != null) return null
        return try {
            project.expressions.ready(layer, expression).also { ready -> project.data { ds -> rows(ds, "SELECT (fid + 0) AS $FID FROM ${identifier(layer)} WHERE ($ready) LIMIT 1") } }
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    /**
     * The fids of the saved features of layer [layer] that its filter lets
     * through, all of them when it has none: as [saved], with no feature read,
     * so that a layer too big to read gives them too.
     */
    fun savedFids(project: Project, layer: String): Set<Long> {
        val expression = of(project, layer)
        if (expression != null && missing(project, layer, expression) != null) throw BadFilter(layer)
        return try {
            project.data { ds -> fids(ds, layer, expression?.let { project.expressions.ready(layer, it) }) }
        } catch (e: Exception) {
            if (expression == null || e is LongWork.Stopped) throw e
            throw BadFilter(layer)
        }
    }

    /**
     * The fids of the saved features of layer [layer] that meet [condition],
     * an expression as a filter is one, whatever the layer's own filter.
     * Refused ([BadCondition]) when the layer cannot use it.
     */
    fun meeting(project: Project, layer: String, condition: String): Set<Long> {
        if (';' in condition) throw BadCondition(layer, "a condition is one expression, with no semicolon")
        missing(project, layer, condition)?.let { throw BadCondition(layer, "$layer has no field $it", AnalysisActions.EXPRESSION_FIELD) }
        return try {
            project.data { ds -> fids(ds, layer, project.expressions.ready(layer, condition)) }
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: Exception) {
            throw cannot(layer, e, condition)
        }
    }

    // The fids of [layer]'s rows that [expression] lets through. As (fid + 0): GDAL takes a column that is the table's fid
    // for the feature id, under any name.
    private fun fids(ds: VectorDataset, layer: String, expression: String?): Set<Long> =
        rows(ds, "SELECT (fid + 0) AS $FID FROM ${identifier(layer)}" + if (expression == null) "" else " WHERE ($expression)")
            .mapNotNullTo(HashSet()) { it[FID]?.toDoubleOrNull()?.toLong() }

    /**
     * How many features of layer [layer] its filter lets through, with the
     * edits not saved yet ([unsaved]) when there are any; null when it has
     * none. Counted by the query, with no feature read. Refused ([BadFilter])
     * when the filter cannot be used.
     */
    fun count(project: Project, layer: String, unsaved: Unsaved? = null): Long? {
        val expression = of(project, layer) ?: return null
        if (missing(project, layer, expression) != null) throw BadFilter(layer)
        return try {
            val ready = project.expressions.ready(layer, expression)
            project.data { ds ->
                if (unsaved != null) {
                    (fids(ds, layer, ready) - unsaved.touched).size.toLong() + picked(project, layer, unsaved.features, expression).size
                } else {
                    rows(ds, "SELECT COUNT(*) AS n FROM ${identifier(layer)} WHERE ($ready)").firstOrNull()?.get("n")?.toDoubleOrNull()?.toLong() ?: 0L
                }
            }
        } catch (e: Exception) {
            throw BadFilter(layer)
        }
    }

    /**
     * The features of layer [layer] that its filter lets through, with the
     * edits not saved yet ([unsaved]) when there are any: the saved ones by
     * the filter itself, which reads no others, so that a few of a layer too
     * big to read can be shown; the edited ones are put in a table made of
     * their values, and the same expression picks from that, so both show
     * alike. [packed] as [LayerStore.packed] gives them.
     */
    fun shown(project: Project, layer: String, unsaved: Unsaved?, packed: Boolean = true): Shown {
        val store = project.target(layer).store
        fun whole() = with(if (packed) store.packed() else store.features()) { if (unsaved == null) this else edited(this, unsaved) }
        val expression = of(project, layer) ?: return Shown(whole())
        // A field renamed since would be read as a piece of text, and the filter quietly hide everything, or nothing.
        if (missing(project, layer, expression) != null) return Shown(whole(), broken = true)
        return try {
            val ready = project.expressions.ready(layer, expression)
            val read = (store as? VectorLayerStore)?.meeting(ready, packed)
            val saved = read ?: project.data { ds -> fids(ds, layer, ready) }.let { kept -> (if (packed) store.packed() else store.features()).filter { it.fid in kept } }
            if (unsaved == null) return Shown(saved, (project.count(layer) - saved.size).toInt().coerceAtLeast(0))
            val kept = picked(project, layer, unsaved.features, expression)
            val features = edited(saved, unsaved.copy(features = unsaved.features.filter { it.fid in kept }))
            Shown(features, (project.count(layer) - unsaved.touched.size + unsaved.features.size - features.size).toInt().coerceAtLeast(0))
        } catch (e: LongWork.Stopped) {
            throw e
        } catch (e: Exception) {
            Shown(whole(), broken = true)
        }
    }

    // [saved], in the order of their fids, with [unsaved] in place of those it changes: the changed ones where they were, the new ones last.
    private fun edited(saved: List<Feature>, unsaved: Unsaved): List<Feature> {
        val (new, changed) = unsaved.features.partition { it.fid < 0 }
        val rest = saved.filter { it.fid !in unsaved.touched }
        return (if (changed.isEmpty()) rest else (rest + changed).sortedBy { it.fid }) + new
    }

    // The fids of [features] of layer [layer], as edited, that [expression] picks.
    private fun picked(project: Project, layer: String, features: List<Feature>, expression: String): Set<Long> {
        val batches = batches(project.target(layer).store.fields, features)
        val kept = HashSet<Long>()
        project.expressions.on(layer, features, batches, listOf(expression)) { (ready) ->
            for (batch in batches) project.data { ds -> rows(ds, "SELECT fid AS $FID FROM ($batch) WHERE ($ready)") }.mapNotNullTo(kept) { it[FID]?.toDoubleOrNull()?.toLong() }
        }
        return kept
    }

    /** [features] as tables of literal rows, a column a field and one the fid, so many at a time: a SELECT each. */
    internal fun batches(fields: List<Field>, features: List<Feature>): List<String> {
        val made = ArrayList<String>()
        val batch = StringBuilder()
        var rows = 0
        for (f in features) {
            if (rows > 0) batch.append(" UNION ALL ")
            batch.append("SELECT ").append(f.fid).append(" AS fid")
            for (field in fields) batch.append(", ").append(typed(literal(f.properties[field.name]), field.type)).append(" AS ").append(identifier(field.name))
            rows++
            if (rows >= BATCH_ROWS || batch.length >= BATCH_CHARS) {
                made += batch.toString()
                batch.setLength(0)
                rows = 0
            }
        }
        if (rows > 0) made += batch.toString()
        return made
    }

    // A value as SQLite would hold it: a number as a number, text in quotes, nothing as NULL.
    private fun literal(v: JsonElement?): String {
        val p = v as? JsonPrimitive ?: return if (v == null || v is JsonNull) "NULL" else quote(v.toString())
        if (p is JsonNull) return "NULL"
        if (p.isString) return quote(p.content)
        p.booleanOrNull?.let { return if (it) "1" else "0" }
        return p.doubleOrNull?.takeIf { it.isFinite() }?.let { p.content } ?: quote(p.content)
    }

    // [literal] as the layer's own column of [type] would give it to a comparison: SQLite compares a value read from a
    // text column with a number as text, and one written in the query as it is, so "样号" > 5 picked otherwise from edits
    // than from the saved layer. Dates stay as they are, text either way.
    private fun typed(literal: String, type: FieldType): String = when (type) {
        FieldType.INTEGER, FieldType.INTEGER64, FieldType.BOOLEAN -> "CAST($literal AS INTEGER)"
        FieldType.REAL -> "CAST($literal AS REAL)"
        FieldType.STRING -> "CAST($literal AS TEXT)"
        FieldType.DATE, FieldType.DATETIME, FieldType.OTHER -> literal
    }

    // The column a query's fids come back in: named so that GDAL keeps it a value, not the result's own feature id.
    private const val FID = "geocrew_fid"

    // The column the place of the rule a feature meets comes back in.
    private const val RULE = "geocrew_rule"

    // The column what a label says comes back in.
    private const val WORDS = "geocrew_words"

    // SQLite takes at most 500 terms in a compound SELECT, and a statement of at most a million bytes.
    private const val BATCH_ROWS = 400
    private const val BATCH_CHARS = 400_000
}

/**
 * What a change of fields did to filters, in an action's result: the layers
 * whose filter may use a renamed field without double quotes ([unsure], left
 * as it was) and those whose filter used a deleted one ([cleared]).
 */
internal fun JsonObjectBuilder.filters(unsure: Collection<String>, cleared: Collection<String>) {
    if (unsure.isNotEmpty()) putJsonArray("filters_unsure") { unsure.forEach { add(it) } }
    if (cleared.isNotEmpty()) putJsonArray("filters_cleared") { cleared.forEach { add(it) } }
}
