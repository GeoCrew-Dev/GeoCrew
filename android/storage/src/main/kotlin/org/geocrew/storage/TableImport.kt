package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.geocrew.core.files.Table
import org.geocrew.core.files.Tables
import org.geocrew.core.project.Columns

// Tables of a file as layers with no shapes (ADR 0004): Excel, CSV and DBF.

/** The most of a table that is taken in: it is held in memory, and the attribute table shows no more. */
const val MOST_ROWS = 100_000

/** The tables of [file] that have rows; throws [Tables.Unreadable] as for a file that has none. */
internal fun tablesIn(file: File): List<Table> {
    val tables = Tables.of(file).filter { it.rows.isNotEmpty() }.ifEmpty { throw Tables.Unreadable(Tables.Problem.NOT_TABLE) }
    if (tables.any { it.rows.size > MOST_ROWS }) throw Tables.Unreadable(Tables.Problem.TOO_BIG)
    return tables
}

/** The type of each column of [table]: text where the file says so; numbers, or days, where every value is one. */
internal fun typesOf(table: Table): List<FieldType> = table.columns.indices.map { i ->
    val values = table.rows.asSequence().mapNotNull { it[i] }
    when {
        i in table.words -> FieldType.STRING
        values.any() && values.all(DAY::matches) -> FieldType.DATE
        else -> Columns.typeOf(values.asIterable())
    }
}

/** Puts [table] into the project as layer [name], which has no shapes; [from] is noted as where it came from. */
internal fun Project.importTable(table: Table, name: String, from: String): Project.Layer {
    val types = typesOf(table)
    val fields = table.columns.mapIndexed { i, column -> Field(column, types[i]) }
    return addTable(name, from, fields, table.rows) { row ->
        val values = HashMap<Int, JsonElement>()
        for ((i, cell) in row.withIndex()) if (cell != null) values[i] = valueOf(cell, types[i])
        values
    }
}

private fun valueOf(cell: String, type: FieldType): JsonElement = when (type) {
    FieldType.INTEGER, FieldType.INTEGER64 -> JsonPrimitive(cell.trim().toLong())
    FieldType.REAL -> JsonPrimitive(cell.trim().toDouble())
    else -> JsonPrimitive(cell)
}

private val DAY = Regex("""\d{4}-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])""")

/** [table] as layer.import's caller picks from: as file.probe gives a layer. */
internal fun aboutTable(table: Table): JsonObject = JsonObject(
    mapOf("name" to JsonPrimitive(table.name), "geometry" to JsonPrimitive("None"), "features" to JsonPrimitive(table.rows.size), "columns" to JsonPrimitive(table.columns.size)),
)
