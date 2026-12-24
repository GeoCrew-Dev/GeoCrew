package org.geocrew.core.project.ask

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy
import org.geocrew.core.project.ask.Condition.Op

class TallyTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject
    private fun point(x: Double, y: Double) = """{"type": "Point", "coordinates": [$x, $y]}"""

    private class F(val properties: String, val geometry: String? = null, val made: String? = null)

    private fun ask(q: Question, features: List<F>, numeric: Set<String> = setOf("倾角")) = Tally(q, zone).apply {
        layer("露头", { it in numeric }, "点名")
        features.forEachIndexed { i, f -> take(i + 1L, json(f.properties), f.made?.let(Instant::parse)) { f.geometry?.let(::json) } }
    }

    private val dips = listOf("""60""", """60.5""", """"75"""", """null""", """"约70"""", """"<80"""", """90""").map { F("""{"点名": "D", "倾角": $it}""") }

    // Counted by hand: over 60 are 60.5, 75 and 90; 约70 and <80 are no numbers.
    @Test
    fun comparesNumbersAsNumbers() {
        fun count(op: Op, v: String, any: Boolean = false) = ask(Question(listOf(Condition("倾角", op, v)), any), dips).all.count
        assertEquals(listOf(3L, 4L, 0L, 1L), listOf(count(Op.GREATER, "60"), count(Op.AT_LEAST, "60"), count(Op.LESS, "60"), count(Op.AT_MOST, "60")))
        assertEquals(listOf(1L, 6L, 1L, 6L), listOf(count(Op.EQUALS, "60.0"), count(Op.NOT_EQUALS, "60"), count(Op.EMPTY, ""), count(Op.FILLED, "")))
        assertEquals(1L, count(Op.CONTAINS, "约"))
        // 007 is a number by its field, a name in a field of words.
        val named = listOf(F("""{"点名": "007"}"""), F("""{"点名": "7"}"""))
        assertEquals(1L, ask(Question(listOf(Condition("点名", Op.EQUALS, "7"))), named).all.count)
        assertEquals(2L, ask(Question(listOf(Condition("点名", Op.EQUALS, "7"))), named, numeric = setOf("点名")).all.count)
        val both = listOf(Condition("倾角", Op.GREATER, "80"), Condition("倾角", Op.EMPTY))
        assertEquals(listOf(0L, 2L), listOf(ask(Question(both), dips).all.count, ask(Question(both, any = true), dips).all.count))
    }

    @Test
    fun saysWhatItCouldNotRead() {
        val f = listOf("65°", "65度", "约70", "30-75", "62", "").map { F("""{"倾角": "$it", "岩性": ${if (it.isEmpty()) "null" else "\"砂岩\""}}""") }
        ask(Question(listOf(Condition("倾角", Op.GREATER, "60°"))), f).run { assertEquals(3L to 2L, all.count to unread) }
        ask(Question(listOf(Condition("岩性", Op.NOT_EQUALS, "灰岩"))), f).run { assertEquals(6L to 1L, all.count to blank) }
        // Another condition is not met either: that one is not left out for what it says.
        ask(Question(listOf(Condition("倾角", Op.GREATER, "60"), Condition("岩性", Op.EQUALS, "灰岩"))), f).run { assertEquals(0L to 0L, all.count to unread) }
        val days = listOf("2026/12/23", "2026年3月5日", "2026-12-24", "2026-12-23T08:00:00", "去年").map { F("""{"日期": "$it"}""") }
        ask(Question(listOf(Condition("日期", Op.LESS, "2026-12-24"))), days).run { assertEquals(3L to 1L, all.count to unread) }
        assertEquals(listOf(false, true, true), listOf("陡", "60°", "2026-12").map { Condition("x", Op.GREATER, it).orders })
    }

    // 350 and 10 are north on average, and a strike of 170 is one of 350.
    @Test
    fun directionsGoRound() {
        fun mean(field: String, vararg v: Int) = ask(Question(figure = Figure(Figure.What.MEAN, field)), v.map { F("""{"$field": $it}""") }).all
        fun near(expected: Double, got: Double?, round: Double) = assertTrue(got != null && got in 0.0..<round && abs((got - expected + round / 2).mod(round) - round / 2) < 1e-9, "$got")
        near(0.0, mean("倾向", 350, 10, 355, 5).of(Figure.What.MEAN), 360.0)
        near(100.0, mean("Dip_Direction", 80, 120).of(Figure.What.MEAN), 360.0)
        near(0.0, mean("走向", 170, 10).of(Figure.What.MEAN), 180.0)
        assertNull(mean("方位角", 0, 180).of(Figure.What.MEAN))
        assertEquals(180.0, mean("倾角", 350, 10).of(Figure.What.MEAN))
        assertNull(mean("倾角", 1).agree)
    }

    @Test
    fun countsByDayWhereThePhoneIs() {
        val made = listOf("2026-12-23T15:59:59Z", "2026-12-23T16:00:00Z", "2026-12-24T15:59:00Z", null).map { F("{}", made = it) }
        val today = LocalDate.parse("2026-12-24")
        // In China the 24th begins at 16:00 UTC the day before.
        ask(Question(days = today..today), made).run { assertEquals(2L to 1L, all.count to undated) }
        ask(Question(by = Question.DAY), made).run { assertEquals(mapOf("2026-12-23" to 1L, "2026-12-24" to 2L, null to 1L), groups.mapValues { it.value.count }) }
    }

    @Test
    fun groupsAndSums() {
        val f = listOf("灰岩" to "10", "灰岩 " to "20", "砂岩" to "\"未检出\"", null to "5").map { (r, v) -> F("""{"岩性": ${r?.let { "\"$it\"" }}, "品位": $v}""") }
        val t = ask(Question(by = "岩性", figure = Figure(Figure.What.MEAN, "品位")), f)
        assertEquals(mapOf("灰岩" to 15.0, "砂岩" to null, null to 5.0), t.groups.mapValues { it.value.of(Figure.What.MEAN) })
        assertEquals(35.0, t.all.of(Figure.What.SUM))
        assertEquals(3L, t.all.numbers)
        // One degree of the equator is 111 319.49 m, by its radius of 6 378 137 m.
        val line = listOf(F("{}", """{"type": "LineString", "coordinates": [[0, 0], [1, 0]]}"""), F("{}", point(1.0, 1.0)), F("{}"))
        val length = ask(Question(figure = Figure(Figure.What.SUM, Figure.LENGTH)), line).all
        assertTrue(abs(length.sum - 111319.49) < 0.01 && length.count == 3L && length.numbers == 1L)
    }

    @Test
    fun namesTheNearest() {
        val here = Xy(108.75, 34.0)
        val f = listOf(
            F("""{"点名": "远"}""", point(108.85, 34.0)),
            F("""{"点名": "近"}""", point(108.76, 34.0)),
            F("""{"点名": "没位置"}"""),
            F("""{"点名": "断层"}""", """{"type": "LineString", "coordinates": [[108.7, 33.99], [108.8, 33.99]]}"""),
            F("""{"点名": "带洞的面"}""", """{"type": "Polygon", "coordinates": [[[108.7, 33.95], [108.8, 33.95], [108.8, 34.05], [108.7, 34.05], [108.7, 33.95]], [[108.745, 33.999], [108.755, 33.999], [108.755, 34.001], [108.745, 34.001], [108.745, 33.999]]]}"""),
        )
        val named = ask(Question(near = here, take = 3), f).named()
        // By pyproj's Geod: 110.922 m to the hole's edge due south, 923.848 m to the point due east, 1109.223 m to the line due south.
        assertEquals(listOf("带洞的面", "近", "断层"), named.map { it.name })
        for ((n, metres) in named.zip(listOf(110.922, 923.848, 1109.223))) assertTrue(abs(n.metres!! - metres) < 0.01, "${n.name}: ${n.metres}")
        assertTrue(abs(named[2].azimuth!! - 180) < 0.01)
        // Within an area it is no way at all.
        assertEquals(0.0, ask(Question(near = Xy(108.72, 34.02)), f.takeLast(1)).named().single().metres)
    }

    @Test
    fun putsInOrder() {
        val f = listOf("3", "\"10\"", "null", "\"无\"", "7").map { F("""{"点名": $it, "深度": $it}""") }
        assertEquals(listOf("10", "7"), ask(Question(order = "深度", down = true, take = 2), f.filterIndexed { i, _ -> i != 3 }).named().map { it.name })
        assertEquals(listOf("3", "7", "10", "无"), ask(Question(order = "深度", take = 9), f).named().map { it.name })
        assertEquals(listOf(1L, 2L), ask(Question(take = 2), f).named().map { it.fid })
        assertEquals(emptyList(), ask(Question(take = 0), f).named())
    }

    @Test
    fun keepsFewOfMany() {
        val t = Tally(Question(near = Xy(0.0, 0.0), take = 3), zone).apply { layer("a", { false }, null) }
        for (i in 100_000 downTo 1) t.take(i.toLong(), JsonObject(emptyMap()), null) { json(point(i / 1e5, 0.0)) }
        assertEquals(listOf(1L, 2L, 3L), t.named().map { it.fid })
        assertEquals(100_000L to Tally.MOST_FIDS, t.all.count to t.fids.getValue("a").size)
        assertNull(t.named()[0].name)
    }

    @Test
    fun comparesDatesAndYesNo() {
        fun met(op: Op, v: String, had: JsonPrimitive) = Condition("f", op, v).met(had, false)
        assertTrue(met(Op.AT_LEAST, "2026-12-01", JsonPrimitive("2026-12-01T08:00:00")) && met(Op.LESS, "2026-12", JsonPrimitive("2026-11-30")) && !met(Op.GREATER, "2026-12-01", JsonPrimitive("无")))
        assertTrue(met(Op.EQUALS, "是", JsonPrimitive(true)) && !met(Op.EQUALS, "否", JsonPrimitive(true)) && met(Op.EQUALS, " limestone", JsonPrimitive("Limestone")))
    }
}
