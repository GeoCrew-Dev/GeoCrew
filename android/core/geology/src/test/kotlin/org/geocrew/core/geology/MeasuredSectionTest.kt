package org.geocrew.core.geology

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.geology.SectionProblem.Kind
import org.geocrew.core.project.Planes
import org.geocrew.core.project.Planes.Plane
import org.geocrew.core.project.Templates

class MeasuredSectionTest {
    /**
     * The table of Xu Bianyuan, 试用矢量表示岩层真厚度, 中国区域地质 17(1), 1998, p. 84: length, slope, dip, azimuth, dip direction, and the
     * thickness and its sum the paper gives, to a tenth. A traverse with folds, a cliff, level and upright beds in it. No textbook's example
     * that can be read freely was found; the paper checks the textbooks' formula, h = L (sinβ cosε sinγ ± sinε cosβ), against this one.
     */
    @Test
    fun thicknessesAreThoseOfAPublishedTable() {
        val table = listOf(
            listOf(40.0, 15.0, 32.0, 70.0, 65.0, 29.2, 29.2), listOf(42.0, -40.0, 31.0, 71.0, 64.0, -6.7, 22.5), listOf(35.0, 40.0, 30.0, 68.0, 63.0, 32.8, 55.3),
            listOf(35.0, 0.0, 32.0, 68.0, 63.0, 18.5, 73.8), listOf(40.0, -17.0, 32.0, 70.0, 64.0, 10.2, 84.0), listOf(38.0, -40.0, 42.0, 32.0, 67.0, -2.2, 81.8),
            listOf(46.0, 0.0, 35.0, 335.0, 65.0, 0.0, 81.8), listOf(45.0, -28.0, 90.0, 335.0, 65.0, 0.0, 81.8), listOf(48.0, 20.0, 36.0, 335.0, 65.0, 13.3, 95.1),
            listOf(48.0, -90.0, 36.0, 335.0, 65.0, -38.8, 56.3), listOf(50.0, 30.0, 38.0, 302.0, 65.0, 5.2, 61.5), listOf(50.0, 30.0, 38.0, 283.0, 65.0, -1.3, 60.2),
            listOf(50.0, 30.0, 0.0, 352.0, 0.0, 25.0, 85.2), listOf(50.0, -30.0, 0.0, 86.0, 0.0, -25.0, 60.2), listOf(50.0, 0.0, 0.0, 70.0, 0.0, 0.0, 60.2),
            listOf(39.0, -28.0, 90.0, 70.0, 65.0, 34.3, 94.5), listOf(39.0, -28.0, 90.0, 70.0, 245.0, -34.3, 60.2),
        )
        var sum = 0.0
        for ((l, slope, dip, azimuth, direction, thick, all) in table.map { Row(it) }) {
            val t = MeasuredSection.thickness(l, azimuth, slope, Planes.Plane(direction, dip))
            sum += t
            assertEquals(thick, t, 0.0501, "$l $azimuth")
            assertEquals(all, sum, 0.0501, "sum at $l $azimuth")
        }
        // The same as one section, a bed to a leg.
        val legs = table.mapIndexed { i, r -> SectionLeg(i.toLong(), "$i-${i + 1}", r[3], r[1], r[0]) }
        val beds = table.mapIndexed { i, r -> SectionBed(100L + i, "${i + 1}", "$i-${i + 1}", null, null, null, Planes.Plane(r[4], r[2])) }
        val section = assertNotNull(MeasuredSection.of(legs, beds).first)
        assertEquals(60.2, section.thickness, 0.0501)
        assertEquals(true, section.upward)
        assertEquals(true, section.doubles)
        assertEquals(listOf("2", "6", "10", "12", "14", "17"), section.problems.map { it.name })
        assertTrue(section.problems.all { it.kind == Kind.OTHER_WAY })
    }

    private class Row(val r: List<Double>) {
        operator fun component1() = r[0]
        operator fun component2() = r[1]
        operator fun component3() = r[2]
        operator fun component4() = r[3]
        operator fun component5() = r[4]
        operator fun component6() = r[5]
        operator fun component7() = r[6]
    }

    /** By hand: a leg of 100 m up 30° going east, then 50 m on the level north; beds dipping 60° east, then level. */
    @Test
    fun stopsAndBedsLieWhereTheTraverseGoes() {
        val legs = listOf(SectionLeg(1, "0-1", 90.0, 30.0, 100.0, 812.0), SectionLeg(2, "1-2", 0.0, 0.0, 50.0))
        val east = Planes.Plane(90.0, 60.0)
        val beds = listOf(SectionBed(11, "1", "0-1", 40.0, "灰岩", null, east), SectionBed(12, "2", "1-2", 10.0, null, null, null), SectionBed(13, "3", "1-2", 45.0, "页岩", null, Planes.Plane(null, 0.0)))
        val s = assertNotNull(MeasuredSection.of(legs, beds).first)
        val end = s.stations.last()
        assertEquals(listOf(86.603, 50.0, 50.0, 136.603), listOf(end.east, end.north, end.up, end.along).map { Math.round(it * 1000) / 1000.0 })
        assertEquals(listOf("0", "1", "2"), s.stations.map { it.name })
        assertEquals(60.0, s.direction, 0.01) // atan2(86.6, 50)
        assertEquals(false, s.doubles)
        // Across: the slope's 30° and the beds' 60° against it make 90°, so the whole 40 m are thickness.
        assertEquals(40.0, s.layers[0].thickness!!, 1e-9)
        // Bed 2 was not measured. Its middle lies 75 m along; that of 3, at 127.5, is a little nearer than that of 1, at 20: 60 m of it on leg 1, 10 on leg 2.
        assertEquals("3", s.layers[1].borrowed)
        assertEquals(2, s.layers[1].pieces.size)
        assertEquals(60 * 0.5, s.layers[1].thickness!!, 1e-9) // level beds, 60 m up a slope of 30°
        assertEquals(0.0, s.layers[2].thickness!!, 1e-9)
        assertEquals(listOf(Kind.REST), s.problems.map { it.kind })
        assertEquals(5.0, s.problems.single().value)
        // Drawn on the line from start to end, and unfolded.
        assertEquals(86.603 * Math.sin(Math.toRadians(60.0)), s.drawn(0, 100.0, false).x, 0.001)
        assertEquals(86.603 + 10, s.drawn(1, 10.0, true).x, 0.001)
        assertEquals(50.0, s.drawn(1, 10.0, true).y, 1e-9)
    }

    private val legNames = Templates.SECTION_LEG.fields.map { it.name("zh") }
    private val bedNames = Templates.SECTION_BED.fields.map { it.name("zh") }
    private val fields = sectionFields(legNames, bedNames)!!

    private fun feature(id: Long, names: List<String>, vararg values: Any?) = JsonObject(
        mapOf("id" to JsonPrimitive(id), "properties" to JsonObject(names.zip(values.map { v -> if (v == null) JsonNull else if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString()) }).toMap())),
    )

    @Test
    fun aSectionIsReadFromTwoLayersInOrder() {
        // Given out of order, the dashes typed in every way, numbers as text, another section among them.
        val legs = listOf(
            feature(3, legNames, "10—11", "P1", 90, 0, 10), feature(2, legNames, "9－10", "P1", "90", "-5.5", "20.5"), feature(1, legNames, "2-3", "P1", 90, 0, 30, 640.5),
            feature(9, legNames, "0-1", "P2", 10, 0, 5),
        )
        val beds = listOf(
            feature(21, bedNames, "2", "P1", "9-10", 20.5, "砂岩", "C1", 90, 40), feature(20, bedNames, "1", "P1", "2 - 3", null, "页岩"), feature(22, bedNames, "3", "P1", "10-11", "9"),
            feature(29, bedNames, "1", "P2", "0-1", 5, "灰岩"),
        )
        assertEquals(listOf("P1", "P2"), Sections.numbers(legs, beds, fields))
        val (s, problems) = Sections.of("P1", legs, beds, fields)
        assertEquals(listOf("2-3", "9-10", "10-11"), s!!.legs.map { it.name })
        assertEquals(640.5, s.legs.first().height)
        assertEquals(listOf("1", "2", "3"), s.layers.map { it.bed.name })
        assertEquals(listOf(30.0, 20.5, 9.0), s.layers.map { it.length })
        assertEquals(listOf("2", null, "2"), s.layers.map { it.borrowed })
        assertEquals(listOf(Kind.LEG_GAP, Kind.REST), problems.map { it.kind })
        assertEquals("3" to "9", problems[0].name to problems[0].next, "legs 3-4 to 8-9 are not there")
        // One with no bed at all still has its traverse.
        assertEquals(0, Sections.of("P2", legs, emptyList(), fields).first!!.layers.size)
        // One with beds alone has none.
        assertNull(Sections.of("P3", legs, listOf(feature(30, bedNames, "1", "P3", "0-1", 3)), fields).first)
    }

    @Test
    fun whatIsWrongIsSaidOfTheRowItIsIn() {
        fun legs(vararg rows: JsonObject) = rows.toList()
        val good = feature(1, legNames, "0-1", "P1", 90, 0, 30)
        // Nothing is worked out with a leg that has no slope (0 is written on the level), a direction past 360, a length of words, or none.
        for (bad in listOf(feature(2, legNames, "1-2", "P1", 90, null, 30), feature(2, legNames, "1-2", "P1", 400, 0, 30), feature(2, legNames, "1-2", "P1", 90, 0, "三十"), feature(2, legNames, null, "P1", 90, 0, 30), feature(2, legNames, "1-2", "P1", 90, 0, 0))) {
            val (s, problems) = Sections.of("P1", legs(good, bad), emptyList(), fields)
            assertNull(s)
            assertEquals(listOf(Kind.LEG_VALUES to 2L), problems.map { it.kind to it.id })
        }
        assertEquals(listOf(Kind.LEG_TWICE), Sections.of("P1", legs(good, feature(2, legNames, "0–1", "P1", 80, 0, 3)), emptyList(), fields).second.map { it.kind })
        // A bed that cannot be placed is left out, and the others stand.
        val beds = listOf(
            feature(11, bedNames, "1", "P1", "0-1", 5, null, null, 90, 30), feature(12, bedNames, "2", "P1", "1-2", 9), feature(13, bedNames, "3", "P1", "0-1", 31), feature(14, bedNames, "4", "P1", "0-1", 5),
            feature(15, bedNames, "5", "P1", "0-1", "约8"), feature(16, bedNames, "6", "P1", "0-1", 30.04, null, null, 95, 120), feature(17, bedNames, "7", "P1", "0-1", 3),
        )
        val (s, problems) = Sections.of("P1", legs(good), beds, fields)
        assertEquals(listOf("7", "1", "6"), s!!.layers.map { it.bed.name })
        assertEquals(30.0, s.layers.sumOf { it.length }, 1e-9)
        val by = problems.groupBy({ it.kind }, { it.name })
        assertEquals(listOf("2"), by[Kind.BED_NO_LEG])
        assertEquals(listOf("3"), by[Kind.BED_PAST_END])
        assertEquals(listOf("4"), by[Kind.BED_NOTHING])
        assertEquals(listOf("5"), by[Kind.BED_NOT_NUMBER])
        assertEquals(listOf("6"), by[Kind.BED_ATTITUDE])
        assertTrue("1" in by.getValue(Kind.BED_OUT_OF_TURN), "$by")
        // No attitude anywhere: lengths and heights still, no thickness.
        val (flat, said) = Sections.of("P1", legs(good), listOf(feature(11, bedNames, "1", "P1", "0-1", null)), fields)
        assertNull(flat!!.layers.single().thickness)
        assertNull(flat.upward)
        assertEquals(listOf(Kind.NO_ATTITUDE), said.map { it.kind })
    }

    @Test
    fun whatMakesTheNumbersWrongSaysWhichOnes() {
        val east = Plane(90.0, 90.0)
        fun bed(n: Int, at: Double) = SectionBed(n.toLong(), "$n", "0-1", at, null, null, east)
        // Bed 2 with a nought too many: its ground from 10 to 20 m is counted as bed 3.
        val (s, problems) = MeasuredSection.of(listOf(SectionLeg(1, "0-1", 90.0, 0.0, 60.0)), listOf(bed(1, 10.0), bed(3, 30.0), bed(4, 60.0), bed(2, 200.0)))
        assertEquals(listOf(10.0, 20.0, 30.0), s!!.layers.map { it.thickness!! }.map { Math.round(it).toDouble() })
        assertEquals(listOf(Triple(Kind.BED_PAST_END, "2", "3")), problems.map { Triple(it.kind, it.name, it.next) })
        assertTrue(problems.single().spoils && !problems.single().stops)
        // Names that are not from stop to stop say nothing of a gap; nor does 02 after 2.
        assertEquals(emptyList(), MeasuredSection.of(listOf(SectionLeg(1, "甲", 90.0, 0.0, 6.0), SectionLeg(2, "乙", 90.0, 0.0, 6.0)), emptyList()).second.map { it.kind })
    }

    @Test
    fun aBedWalkedThroughThreeTimesIsInTheColumnOnce() {
        // Upright beds walked across east, back west over the fold's hinge, and east again: 1 2 3, back through 3 2, then 2 3 4, each 10 m.
        val names = listOf("1", "2", "3", "3", "2", "2", "3", "4")
        val legs = names.indices.map { SectionLeg(it.toLong(), "$it-${it + 1}", if (it == 3 || it == 4) 270.0 else 90.0, 0.0, 10.0) }
        val beds = names.mapIndexed { i, n -> SectionBed(100L + i, n, "$i-${i + 1}", null, null, null, Plane(90.0, 90.0)) }
        val s = MeasuredSection.of(legs, beds).first!!
        val (column, left) = s.column(lastOnTop = false)
        assertEquals(listOf("1", "2", "3", "4"), column.map { it.name })
        assertEquals(40.0, column.last().bottom, 1e-6)
        assertEquals(s.thickness, column.last().bottom, 1e-6)
        assertEquals(4, left)
        assertEquals(listOf("4", "3", "2", "1"), s.column(lastOnTop = true).first.map { it.name })
        // Begun going back: what lies below the start is new as well.
        val other = MeasuredSection.of(legs.drop(3).mapIndexed { i, l -> SectionLeg(l.id, "$i-${i + 1}", l.azimuth, 0.0, 10.0) }, beds.drop(3).mapIndexed { i, b -> SectionBed(b.id, b.name, "$i-${i + 1}", null, null, null, b.attitude) }).first!!
        assertEquals(listOf("2", "3", "4"), other.column(lastOnTop = false).first.map { it.name })
        assertEquals(0.0 to 30.0, other.column(lastOnTop = false).first.let { Math.abs(Math.round(it.first().top)).toDouble() to it.last().bottom })
    }

    @Test
    fun aNewRowGoesOnWhereTheLastLeftOff() {
        assertEquals(listOf("0-1", "3-4", "10-11", "0-1", ""), listOf(emptyList(), listOf("0-1", "2—3", "1-2"), listOf("9-10", "2-3"), listOf("甲"), listOf("0-1", "甲")).map { Sections.nextLeg(it) })
        assertEquals(listOf("1", "13", "1"), listOf(emptyList(), listOf("2", "12", "3a"), listOf("a")).map { Sections.nextBed(it) })
        val legs = listOf(feature(1, legNames, "0-1", "P1"), feature(2, legNames, "1-2", "P1"), feature(3, legNames, "0-1", "P2"))
        assertEquals(mapOf("导线号" to "1-2", "剖面号" to "P2"), Sections.next(legNames, legs))
        assertEquals(mapOf("导线号" to "0-1", "剖面号" to "P1"), Sections.next(legNames, emptyList()))
        assertEquals(mapOf("层号" to "8", "剖面号" to "P1", "到哪条导线" to "2-3"), Sections.next(bedNames, listOf(feature(1, bedNames, "7", "P1", "2-3"))))
        assertNull(Sections.next(listOf("点名", "描述"), emptyList()))
        assertNull(Sections.next(listOf("层号", "名称"), emptyList()), "a layer of beds of another kind")
    }
}
