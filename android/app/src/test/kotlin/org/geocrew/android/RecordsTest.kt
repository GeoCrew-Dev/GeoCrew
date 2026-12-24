package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/** What a feature's form reads of the records under it (ADR 0026), and how it writes one in a line. */
class RecordsTest {
    @Test
    fun tablesWithTheirRows() {
        val read = recordTables(json("""{"tables": [{"table": "产状", "rows": [{"fid": 3, "properties": {"倾向": 135}}]}, {"table": "样品", "rows": []}]}"""))
        assertEquals(listOf("产状" to listOf(3L), "样品" to emptyList()), read.map { t -> t.name to t.rows.map { it.first } })
        assertEquals(emptyList(), recordTables(json("{}")))
    }

    @Test
    fun aLineOfWhatIsFilledIn() {
        val fields = listOf("类型", "倾向", "倾角", "描述").map { FormField(it, "string") }
        assertEquals("135 · 40", recordLine(fields, json("""{"倾角": 40, "倾向": 135, "类型": null, "描述": " "}""")))
        assertNull(recordLine(fields, json("""{"类型": null}""")))
    }

    @Test
    fun aRecordNumberIsNotShown() {
        val fields = """{"fields": [{"name": "倾向", "type": "integer"}, {"name": "所属记录号", "type": "string", "number_of": "record"}]}"""
        assertEquals(listOf("倾向"), shownFields(json(fields)).map { it.name })
        assertEquals(2, formFields(json(fields)).size)
    }

    @Test
    fun whoseEachRecordIs() {
        val said = recordOwners(json("""{"of": "野外点", "rows": {"1": {"fid": 7, "name": "D7"}, "2": {"fid": 8}, "-3": {}}}"""))
        assertEquals("野外点" to mapOf(1L to "D7", 2L to "#8", -3L to null), said?.let { (of, rows) -> of to rows.mapValues { it.value.feature } })
        // A layer that holds none.
        assertNull(recordOwners(json("""{"of": null, "rows": {}}""")))
    }

    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject
}
