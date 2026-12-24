package org.geocrew.core.geology

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.project.LayerTemplate
import org.geocrew.core.project.Templates

class RowNumbersTest {
    private fun names(t: LayerTemplate) = t.fields.map { it.name("zh") }
    private fun row(id: Long, vararg values: Pair<String, String>) = JsonObject(mapOf("id" to JsonPrimitive(id), "properties" to JsonObject(values.associate { it.first to JsonPrimitive(it.second) })))
    private fun first(t: LayerTemplate, rows: List<JsonObject>, last: Pair<String, String?>?, shared: Boolean) = RowNumbers.first(names(t), rows, last, shared) { Instant.parse("2026-12-24T01:02:03.9Z") }?.mapValues { it.value.content }

    @Test
    fun aSampleGoesOnFromTheLastOneOfThisPhoneNotOfATeammates() {
        val rows = listOf(row(1, "样品编号" to "LI-001"), row(2, "样品编号" to "LI-002"), row(3, "样品编号" to "ZHANG-015"))
        assertEquals("LI-003", first(Templates.SAMPLE, rows, "LI-002" to null, shared = true)!!["样品编号"])
        // Not saved yet, or taken back since: still not given twice.
        assertEquals("LI-008", first(Templates.SAMPLE, rows, "LI-007" to null, shared = true)!!["样品编号"])
        // Nothing of one's own to go on from: in a team it is for the user to say, alone it is the layer's.
        assertEquals(mapOf("采样时间" to "2026-12-24T01:02:03Z"), first(Templates.SAMPLE, rows, null, shared = true))
        assertEquals("ZHANG-016", first(Templates.SAMPLE, rows, null, shared = false)!!["样品编号"])
        assertEquals("YP001", first(Templates.SAMPLE, emptyList(), null, shared = false)!!["样品编号"])
        assertNull(first(Templates.FIELD_POINT, emptyList(), null, shared = false))
    }

    @Test
    fun aLegOrABedStaysWithTheSectionOrHoleOneIsAt() {
        val legs = listOf(row(1, "剖面号" to "P1", "导线号" to "0-1"), row(2, "剖面号" to "P2", "导线号" to "4-5"))
        assertEquals(mapOf("导线号" to "1-2", "剖面号" to "P1"), first(Templates.SECTION_LEG, legs, "0-1" to "P1", shared = true))
        assertEquals(mapOf("导线号" to "5-6", "剖面号" to "P2"), first(Templates.SECTION_LEG, legs, null, shared = true))
        val beds = listOf(row(1, "孔号" to "ZK1", "层号" to "1", "终止深度（米）" to "3.5"), row(2, "孔号" to "ZK7", "层号" to "9", "终止深度（米）" to "80"))
        assertEquals(mapOf("孔号" to "ZK1", "层号" to "2", "起始深度（米）" to "3.5"), first(Templates.BORE_BED, beds, "1" to "ZK1", shared = true))
    }

    @Test
    fun whatWasGivenIsReadBack() {
        fun values(vararg v: Pair<String, String>) = JsonObject(v.associate { it.first to JsonPrimitive(it.second) })
        assertEquals("24TY-001" to null, RowNumbers.given(names(Templates.SAMPLE), values("样品编号" to "24TY-001", "描述" to "x")))
        assertEquals("3" to "P1", RowNumbers.given(names(Templates.SECTION_BED), values("层号" to "3", "剖面号" to "P1")))
        assertEquals("3" to "ZK1", RowNumbers.given(names(Templates.BORE_BED), values("层号" to "3", "孔号" to "ZK1")))
        assertNull(RowNumbers.given(names(Templates.SAMPLE), values("样品编号" to " ")))
        assertNull(RowNumbers.given(names(Templates.FIELD_POINT), values("点名" to "D001")))
    }
}
