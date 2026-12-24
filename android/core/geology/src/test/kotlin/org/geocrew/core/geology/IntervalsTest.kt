package org.geocrew.core.geology

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.geology.IntervalProblem.Kind

class IntervalsTest {
    private val names = listOf("孔号", "层号", "起始深度（米）", "终止深度（米）", "岩性", "描述")
    private val fields = assertNotNull(IntervalFields.of(names))

    private fun row(id: Long, vararg values: Any?) = JsonObject(
        mapOf("id" to JsonPrimitive(id), "properties" to JsonObject(names.zip(values.map { v -> if (v == null) JsonNull else if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) }).toMap())),
    )

    @Test
    fun fieldsAreKnownByTheirNamesAndNothingIsGuessed() {
        assertEquals(listOf("孔号", "层号", "起始深度（米）", "终止深度（米）", "岩性", "描述"), listOf(fields.hole, fields.name, fields.from, fields.to, fields.rock, fields.text))
        val english = assertNotNull(IntervalFields.of(listOf("HOLE_ID", "Depth to (m)", "Lithology")))
        assertEquals(listOf("HOLE_ID", null, "Depth to (m)", "Lithology"), listOf(english.hole, english.from, english.to, english.rock))
        assertNull(IntervalFields.of(listOf("深度", "品位", "岩性")), "one depth of neither end")
    }

    @Test
    fun aHolesBedsComeFromTheTopDown() {
        val rows = listOf(row(3, "ZK2", "2", 3.2, 8, "砂岩"), row(1, "ZK10", "1", 0, 5, "灰岩"), row(2, "ZK2", "1", "0", "3.2", "粉质黏土", "可塑"), row(4, "ZK2", "3", 8.001, 9, "没见过的岩石"))
        assertEquals(listOf("ZK2", "ZK10"), Intervals.holes(rows, fields))
        val (beds, problems) = Intervals.of("ZK2", rows, fields)
        assertEquals(listOf("1 0.0 3.2", "2 3.2 8.0", "3 8.0 9.0"), beds.map { "${it.name} ${it.top} ${it.bottom}" })
        assertEquals("可塑", beds[0].text)
        assertEquals(listOf(Kind.NO_PATTERN to 4L), problems.map { it.kind to it.id })
    }

    @Test
    fun oneDepthIsEnough() {
        val rows = listOf(row(1, "A", null, 0, 2, "灰岩"), row(2, "A", null, 2, 7, "页岩"), row(3, "A", null, 7, 9.5, "煤"))
        val bottoms = Intervals.of("A", rows, IntervalFields(null, "终止深度（米）", "孔号")).first
        assertEquals(listOf(0.0 to 2.0, 2.0 to 7.0, 7.0 to 9.5), bottoms.map { it.top to it.bottom })
        assertEquals(listOf("1", "2", "3"), bottoms.map { it.name })
        // By their tops alone the last one's foot is not known: it is said, not made up.
        val (tops, problems) = Intervals.of("A", rows, IntervalFields("起始深度（米）", null, "孔号"))
        assertEquals(listOf(0.0 to 2.0, 2.0 to 7.0), tops.map { it.top to it.bottom })
        assertEquals(listOf(Kind.OPEN to 3L), problems.map { it.kind to it.id })
    }

    @Test
    fun whatIsOddIsSaidAndNothingIsDrawnTwice() {
        val rows = listOf(
            row(1, "", "1", 0, 4, "灰岩"), row(2, "", "2", 3, 6, "灰岩"), row(3, "", "3", 4.5, 5.5, "灰岩"), row(4, "", "4", 8, 10, "灰岩"), row(5, "", "5", 12, 11, "灰岩"),
            row(6, "", "6", null, 13, "灰岩"), row(7, "", "7", "十三", 14, "灰岩"), row(8, "", "8", -1, 0.5, "灰岩"), row(9, "", "9", 14, 14, "灰岩"),
        )
        val (beds, problems) = Intervals.of("", rows, fields)
        assertEquals(listOf("1 0.0 4.0", "2 4.0 6.0", "4 8.0 10.0"), beds.map { "${it.name} ${it.top} ${it.bottom}" })
        assertEquals(
            listOf("6 NO_DEPTH 0.0", "7 NO_DEPTH 0.0", "8 NO_DEPTH 0.0", "2 OVERLAP 1.0", "3 OVERLAP 1.0", "4 GAP 2.0", "5 UPSIDE_DOWN 0.0", "9 UPSIDE_DOWN 0.0"),
            problems.map { "${it.name} ${it.kind} ${it.value}" },
        )
        assertEquals(0, Intervals.of("别的", rows, fields).first.size)
    }

    @Test
    fun aNewBedGoesOnWhereItsHoleEnds() {
        assertEquals(mapOf("孔号" to "ZK1", "层号" to "1", "起始深度（米）" to "0"), Intervals.next(names, emptyList()))
        val rows = listOf(row(1, "ZK2", "1", 0, 3.25, "灰岩"), row(2, "ZK2", "2", 3.25, "十", "灰岩"), row(3, "ZK1", "1", 0, 40, "灰岩"), row(4, "ZK2", "甲", 1, 2, "灰岩"))
        assertEquals(mapOf("孔号" to "ZK2", "层号" to "3", "起始深度（米）" to "3.25"), Intervals.next(names, rows))
        assertEquals(mapOf("孔号" to "ZK1", "层号" to "2", "起始深度（米）" to "40"), Intervals.next(rows, fields, "ZK1"))
        assertEquals("0", Intervals.next(rows, fields, "ZK9")["起始深度（米）"])
        assertNull(Intervals.next(listOf("孔号", "from", "to", "层号"), rows), "someone else's table is not filled in")
        assertEquals(listOf("ZK1", "ZK2"), Intervals.byHole(rows, fields).keys.toList())
    }

    @Test
    fun theColumnsOfSurveyTablesAreKnownWithTheirUnits() {
        for (to in listOf("层底埋深(m)", "层底埋深（米）", "层底埋深", "终止深度/m", "终止深度m", "终止深度（米）", "TO_M", "Depth_To", "底板埋深")) assertEquals(to, IntervalFields.of(listOf("孔号", to, "岩性"))?.to, to)
        for (from in listOf("起始深度/m", "from_m", "FROM_DEPTH", "深度从", "层顶埋深(m)")) assertEquals(from, IntervalFields.of(listOf(from))?.from, from)
        assertNull(IntervalFields.of(listOf("长度m", "atom", "埋深")))
    }
}
