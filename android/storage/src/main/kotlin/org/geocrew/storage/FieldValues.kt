package org.geocrew.storage

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.edit.Feature
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.edit.Unsaved
import org.geocrew.core.project.PointNumbers
import org.geocrew.core.project.ProjectFormat.identifier

/** The most values of a field [fieldValuesOf] lists: one past the most a categorized style colours, so that more show. */
const val MOST_VALUES = 101

/**
 * The values of a field, each once, as a feature's properties write them, and
 * how many features have each ([counted]): the commonest first, [MOST_VALUES]
 * at most; and how many values there are in all ([distinct]). Blank ones are
 * left out.
 */
data class FieldValues(val counted: List<Pair<String, Long>>, val distinct: Long)

/**
 * The values of field [field] in the saved features of layer [layer], all of
 * them, whatever its filter. SQLite counts them, with no feature read but one
 * for each value listed, so that a layer too big for the memory gives them too.
 */
internal fun fieldValuesOf(project: Project, layer: String, field: String): FieldValues {
    val store = project.target(layer).store
    require(store.fields.any { it.name == field }) { "$layer has no field $field" }
    val name = identifier(field)
    val from = "FROM ${identifier(layer)} WHERE trim($name, $BLANKS) <> ''"
    val (found, distinct) = project.data { ds ->
        // As (fid + 0): GDAL takes a column that is the table's fid for the feature id, under any name.
        rows(ds, "SELECT MIN(fid + 0) AS first_one, COUNT(*) AS n $from GROUP BY $name ORDER BY n DESC, $name LIMIT $MOST_VALUES")
            .map { it.getValue("first_one")!!.toDouble().toLong() to it.getValue("n")!!.toDouble().toLong() } to
            (rows(ds, "SELECT COUNT(DISTINCT $name) AS n $from").first()["n"]?.toDouble()?.toLong() ?: 0L)
    }
    // Written as a feature has it, not as SQLite writes a number or a date: a style's class is found by that.
    return FieldValues(found.mapNotNull { (fid, n) -> store.feature(fid)?.let { valueOf(it, field) }?.let { it to n } }, distinct)
}

/** The values of [field] in [features], a layer as edited: as [fieldValuesOf] gives them. */
internal fun fieldValuesOf(features: List<Feature>, field: Field): FieldValues {
    val counts = LinkedHashMap<String, Long>()
    for (f in features) valueOf(f, field.name)?.let { counts[it] = (counts[it] ?: 0L) + 1 }
    val number = field.type == FieldType.INTEGER || field.type == FieldType.INTEGER64 || field.type == FieldType.REAL
    val byValue = if (number) compareBy<Map.Entry<String, Long>> { it.key.toDoubleOrNull() } else compareBy { it.key }
    val listed = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.then(byValue)).take(MOST_VALUES)
    return FieldValues(listed.map { it.key to it.value }, counts.size.toLong())
}

private fun valueOf(f: Feature, field: String): String? =
    (f.properties[field] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.takeIf { v -> v.any { it.code !in BLANK_CODES } }

// The characters a value of nothing else counts as blank: spaces, tabs, line ends, and the full-width space Chinese keyboards type.
private val BLANK_CODES = setOf(9, 10, 11, 12, 13, 32, 160, 0x3000)
private val BLANKS = BLANK_CODES.joinToString(" || ", "(", ")") { "char($it)" }

/**
 * The name after the highest of layer [layer]'s in [field], D001 and on
 * ([PointNumbers]), whatever its filter, with its edits not saved yet
 * ([unsaved]). SQLite finds it, with no feature read.
 */
internal fun nextNameOf(project: Project, layer: String, field: String, unsaved: Unsaved?): String {
    require(project.target(layer).store.fields.any { it.name == field }) { "$layer has no field $field" }
    val name = identifier(field)
    val digits = "substr($name, 2)"
    val highest = project.data { ds ->
        // As many digits as a number holds; the edited ones are looked at as they are now.
        val row = rows(
            ds,
            "SELECT MAX(CAST($digits AS INTEGER)) AS n, MAX(LENGTH($digits)) AS width FROM ${identifier(layer)} " +
                "WHERE $name GLOB 'D[0-9]*' AND $digits NOT GLOB '*[^0-9]*' AND LENGTH($digits) <= 18" +
                (if (unsaved == null || unsaved.touched.isEmpty()) "" else " AND fid NOT IN (${unsaved.touched.joinToString()})"),
        ).firstOrNull().orEmpty()
        val n = row["n"]?.toDoubleOrNull()?.toLong() ?: return@data null
        "D" + n.toString().padStart(row["width"]?.toDoubleOrNull()?.toInt() ?: 0, '0')
    }
    return PointNumbers.next(listOf(highest) + unsaved?.features.orEmpty().map { valueOf(it, field) })
}
