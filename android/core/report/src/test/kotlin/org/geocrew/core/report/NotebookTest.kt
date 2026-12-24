package org.geocrew.core.report

import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.geology.SvgPaper
import org.geocrew.core.project.Shapes.Xy

class NotebookTest {
    private val day = LocalDate.of(2026, 12, 24)
    private val picture = Picture(4, 3) { ByteArray(0) }

    private fun texts(records: List<NotebookRecord>, options: NotebookOptions = NotebookOptions(), zh: Boolean = true): List<String> =
        Notebook(records, options, zh) { picture }.blocks("记录簿", "工程甲").map { b ->
            when (b) {
                is Block.Heading -> "#".repeat(b.level) + b.text
                is Block.Paragraph -> b.name + b.text
                is Block.Pictures -> b.pictures.joinToString("|") { it.second }
                is Block.Drawing -> "[图]"
                else -> b.toString()
            }
        }.toList()

    @Test
    fun recordsGoByDayThenRouteThenTime() {
        val records = listOf(
            NotebookRecord("D5", null, values = listOf("描述" to "无日期")),
            NotebookRecord("D3", day, LocalTime.of(14, 5), "L2"),
            NotebookRecord("D2", day, LocalTime.of(10, 30), "L1", at = Xy(111.4, 27.6), where = "111.40000, 27.60000", values = listOf("描述" to " 灰岩 ", "产状" to "120°∠35°", "空的" to " ")),
            NotebookRecord("D1", day, LocalTime.of(9, 2), "L1"),
            NotebookRecord("D4", day, null, "L1"),
            NotebookRecord("D0", day.minusDays(1), LocalTime.of(8, 0)),
            NotebookRecord("D9", day, LocalTime.of(7, 0), null),
        )
        assertEquals(
            listOf(
                "#记录簿", "工程甲 · 2026-12-23 到 2026-12-24 · 7 条记录", "##2026-12-23 星期三", "####D0", "08:00",
                "##2026-12-24 星期四", "[图]", "###路线 L1", "####D1", "09:02", "####D2", "10:30  111.40000, 27.60000", "描述：灰岩", "产状：120°∠35°", "####D4",
                "###路线 L2", "####D3", "14:05", "###不在路线上的", "####D9", "07:00", "##没有日期的", "####D5", "描述：无日期",
            ),
            texts(records),
        )
        assertTrue("[图]" !in texts(records, NotebookOptions(maps = false)))
        assertEquals("##2026-12-23 Wednesday", texts(records, zh = false)[2])
    }

    @Test
    fun photosSayWhereTheyLookAndMissingOnesAreCounted() {
        val photos = listOf(NotebookPhoto(picture, LocalTime.of(9, 5), 359.7), NotebookPhoto(null, null, 10.0), NotebookPhoto(picture, null, 12.4, magnetic = true), NotebookPhoto(picture, null, null))
        val r = listOf(NotebookRecord("D1", day, others = 2, photoCount = 4) { photos })
        assertEquals(listOf("照片 1，朝向 0°，09:05|照片 3，朝向 12°（磁北）|照片 4", "还有 1 张照片不在这台手机上，或者打不开", "另有录音、录像或文件 2 个"), texts(r).takeLast(3))
        // Without photos not a word of them.
        assertEquals("####D1", texts(r, NotebookOptions(across = 0)).dropLast(1).last())
    }

    /** Against GeographicLib (pyproj, WGS84): 2264.082 m from one to the other. */
    @Test
    fun aDaysMapIsTrueToScale() {
        val a = Xy(111.40, 27.60)
        val b = Xy(111.42, 27.61)
        val middle = Xy(111.41, 27.605)
        val pa = DayMap.metres(a, middle)
        val pb = DayMap.metres(b, middle)
        assertEquals(2264.0821592102643, hypot(pa.x - pb.x, pa.y - pb.y), 0.05)
        // Across the 180th meridian the short way.
        assertEquals(DayMap.metres(Xy(0.001, 10.0), Xy(0.0, 10.0)).x, DayMap.metres(Xy(-179.9995, 10.0), Xy(179.9995, 10.0)).x, 1e-6)
    }

    @Test
    fun aDaysMapDrawsOnePlaceManyAndLinesAndNoneForNothing() {
        assertNull(DayMap.of(listOf(DayMap.Place("D1", null, emptyList())), "北"))
        val width = { t: String, s: Double, _: Boolean -> t.length * s }
        for (places in listOf(
            listOf(DayMap.Place("D1", Xy(111.4, 27.6), emptyList())),
            List(300) { DayMap.Place("D$it", Xy(111.4 + (it % 17) * 0.0003, 27.6 + it * 0.0001), emptyList()) } + DayMap.Place("轨迹", null, listOf(listOf(Xy(111.4, 27.6), Xy(111.41, 27.62)))),
            listOf(DayMap.Place("a", Xy(179.999, 0.0), emptyList()), DayMap.Place("b", Xy(-179.999, 0.0), emptyList())),
        )) {
            val figure = assertNotNull(DayMap.of(places, "北"))
            val svg = SvgPaper.of(figure, width)
            assertTrue("NaN" !in svg)
            for (m in Regex("""<circle cx="([\d.-]+)" cy="([\d.-]+)"""").findAll(svg)) {
                assertTrue(m.groupValues[1].toDouble() in 0.0..DayMap.WIDTH && m.groupValues[2].toDouble() in 0.0..DayMap.HEIGHT, m.value)
            }
        }
        // Two places either side of 180 are some 220 m apart, not round the world: the bar says so.
        val close = SvgPaper.of(DayMap.of(listOf(DayMap.Place("a", Xy(179.999, 0.0), emptyList()), DayMap.Place("b", Xy(-179.999, 0.0), emptyList())), "北")!!, width)
        assertTrue(Regex(">50 m<").containsMatchIn(close), Regex(">[^<]*m<").find(close)?.value.orEmpty())
    }

    @Test
    fun aPlaceTypedWrongDoesNotSpoilTheDaysMap() {
        val ten = List(10) { DayMap.Place("D$it", Xy(111.4 + it * 0.001, 27.6), emptyList()) }
        val zero = DayMap.Place("D77", Xy(0.0, 0.0), emptyList())
        assertEquals(listOf(zero), DayMap.far(ten + zero))
        assertEquals(emptyList(), DayMap.far(ten))
        // Two places visited in a day 60 km apart are both real; of two or none there is no telling.
        assertEquals(emptyList(), DayMap.far(ten + DayMap.Place("B", Xy(112.0, 27.6), emptyList())))
        assertEquals(emptyList(), DayMap.far(listOf(ten[0], zero)))
        assertEquals(emptyList(), DayMap.far(emptyList()))
        // Half of them far off: none is thrown out.
        assertEquals(emptyList(), DayMap.far(ten.take(5) + List(5) { DayMap.Place("E$it", Xy(10.0, 1.0 + it * 0.001), emptyList()) }))
        val records = (ten + zero).map { NotebookRecord(it.name, day, at = it.at) }
        assertTrue("离别的点太远，没画在小地图上，看看坐标有没有写错：D77" in texts(records))
    }
}
