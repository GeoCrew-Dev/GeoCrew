package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.geology.Bearing
import org.geocrew.core.geology.Bearings
import org.geocrew.core.geology.NetData
import org.geocrew.core.geology.NetOptions
import org.geocrew.core.geology.Reading
import org.geocrew.core.geology.Readings
import org.geocrew.core.geology.Rose
import org.geocrew.core.geology.Sample
import org.geocrew.core.geology.Stereonet
import org.geocrew.core.geology.Summary
import org.geocrew.core.project.Planes

/** What the figures' pages say, in both languages, from the strings themselves. */
class ChartTest {
    private fun words(values: String): (String) -> String {
        val text = File("src/main/res/$values/strings_geology.xml").readText()
        // As Android reads them: quotes keep the spaces, a backslash goes before an apostrophe.
        return { name -> Regex("""<string name="$name"[^>]*>([^<]*)</string>""").find(text)!!.groupValues[1].removeSurrounding("\"").replace("\\'", "'").replace("&lt;", "<") }
    }

    private fun net(values: String) = words(values).let { s ->
        NetTexts(
            mapOf(Stereonet.Net.EQUAL_AREA to s("geo_net_area_note"), Stereonet.Net.EQUAL_ANGLE to s("geo_net_angle_note")), s("geo_net_counts"), s("geo_plane"), s("geo_level"), s("geo_line"),
            s("geo_mean_plane"), s("geo_mean_line"), s("geo_spread"), s("geo_axis_is"), s("geo_no_axis_few"), s("geo_no_axis_limb"), s("geo_group"), s("geo_rest"), emptyMap(), s("geo_mean_scattered"), s("geo_density_few"),
        )
    }

    private fun data(vararg planes: Triple<Double?, Double, String?>, grouped: Boolean = false) =
        NetData(Readings(planes.mapIndexed { i, (d, a, g) -> Reading(i.toLong(), Planes.Plane(d, a), null, g) }, 0, 0), grouped)

    @Test
    fun aStereonetsNotesSayWhatIsDrawn() {
        val four = data(Triple(120.0, 35.0, null), Triple(132.0, 41.0, null), Triple(118.0, 28.0, null), Triple(141.0, 52.0, null))
        // The mean as core:geology's test has it from mplstereonet.
        assertEquals(listOf("等面积投影，下半球。面 4 条，线 0 条", "平均产状 129.4°∠38.6°，集中系数 44.0，95% 置信角 14.0°"), net("values-zh").notes(four, NetOptions(means = true)))
        assertEquals(listOf("Equal angle, lower half sphere. Planes: 4, lines: 0", "Mean plane 129.4°/38.6°, precision k 44.0, 95% cone 14.0°"), net("values").notes(four, NetOptions(net = Stereonet.Net.EQUAL_ANGLE, means = true)))
        val alike = data(Triple(120.0, 35.0, "甲"), Triple(121.0, 35.0, "甲"), Triple(null, 0.0, null), grouped = true)
        assertEquals(listOf("甲：这些产状都差不多，只有一翼，定不出褶皱轴", "其他：不到两条产状，定不出褶皱轴"), net("values-zh").notes(alike, NetOptions(axes = true)).drop(1))
        assertEquals("水平", net("values-zh").of(Planes.Plane(null, 0.0)))
        // Never 360 after rounding.
        assertEquals("0°∠10°", net("values-zh").of(Planes.Plane(359.97, 10.0)))
    }

    @Test
    fun aMeanOfTwoLimbsSaysItIsLikeNeither() {
        val limbs = data(Triple(90.0, 60.0, null), Triple(92.0, 58.0, null), Triple(270.0, 60.0, null), Triple(268.0, 62.0, null))
        assertEquals(words("values-zh")("geo_mean_scattered"), net("values-zh").notes(limbs, NetOptions(means = true)).last())
        assertEquals(words("values")("geo_density_few"), net("values").notes(limbs, NetOptions(density = Stereonet.Density.KAMB))[1])
    }

    @Test
    fun aRosesNotesSayWhetherAnythingStandsOut() {
        fun rose(values: String) = words(values).let { s -> RoseTexts(s("geo_rose_counted"), s("geo_rose_metres"), s("geo_rose_each"), s("geo_rose_mean_axis"), s("geo_rose_mean_way"), s("geo_rose_strength"), s("geo_rose_even"), s("geo_rose_petal")) }
        fun of(vararg degrees: Double, metres: Double = 500.0) = Bearings(degrees.mapIndexed { i, d -> Bearing(i.toLong(), d, metres) }, 0, 0)
        val even = of(0.0, 45.0, 90.0, 135.0, 20.0)
        val notes = rose("values-zh").notes(Rose(even.items, 10, axial = true, byLength = false), even, "面的走向")
        assertEquals("面的走向，5 条，每格 10°", notes[0])
        assertEquals("平均方向 20° — 200°，集中程度 0.20（0 是哪边都有，1 是全朝一个方向）".replace("20°", "20.0°").replace("200°", "200.0°"), notes[1])
        assertTrue(notes[2].startsWith("看不出集中的方向"), notes[2])
        val lines = of(30.0, 31.0)
        assertEquals(listOf("Lines as drawn: 2, 1.00 km in all, 5° to a petal", "Mean direction 30.5° — 210.5°, gathered 1.00 (0 is every way alike, 1 all the same way)"), rose("values").notes(Rose(lines.items, 5, axial = true, byLength = true), lines, "Lines as drawn"))
        assertEquals("30° 到 35°，占 100.0%", rose("values-zh").petal(Rose(lines.items, 5, axial = true, byLength = true), 6))
    }

    @Test
    fun aFieldsNumbersAreSaidPlainlyAndWithLogarithmsAsSuch() {
        fun stats(values: String) = words(values).let { s ->
            StatsTexts(
                s("geo_stat_and"), s("geo_stat_named"), s("geo_stat_mean"), s("geo_stat_geometric"), s("geo_stat_sd"), s("geo_stat_middle"), s("geo_stat_range"), s("geo_stat_high"), s("geo_stat_alike"),
                s("geo_stat_r"), s("geo_stat_no_r"), s("geo_stat_logged"),
            )
        }
        val plain = Summary(listOf(1.0, 2.0, 3.0))
        assertEquals("As：平均值 2，中位数 2，1 到 3，标准差 1", stats("values-zh").of("As", plain, false))
        assertEquals("As: geometric mean 100, median 100, 10 to 1000, standard deviation 1 (of the logarithms)", stats("values").of("As", plain, true))
        assertEquals("平均值加 2 倍标准差是 4，高过它的标成红色", stats("values-zh").high(plain, false))
        assertEquals("数都一样，没有高出来的", stats("values-zh").high(Summary(listOf(2.0, 2.0)), false))
        assertEquals("相关系数 1.000", stats("values-zh").correlation(listOf(1.0, 2.0, 3.0).map { Sample(1, it, 2 * it, null) }, false))
    }

    @Test
    fun onlyTheFeaturesAskedForAreMarked() {
        val collection = Json.parseToJsonElement(
            """{"features": [{"id": 1, "geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {"密": "x"}}, {"id": 2, "geometry": null, "properties": {}},
                {"id": 3, "geometry": {"type": "Point", "coordinates": [3, 4]}, "properties": {}}, {"id": 4, "geometry": {"type": "Point", "coordinates": [5, 6]}, "properties": {}}]}""",
        ).jsonObject
        val marked = Json.parseToJsonElement(markedGeoJson(PickedRows("p", "a", setOf(1, 2, 3)), mapOf("a" to collection))).jsonObject.getValue("features").jsonArray
        // One with no place has no mark, one not asked for neither; and no value goes to the map.
        assertEquals(2, marked.size)
        assertTrue("密" !in marked.toString())
        assertEquals(0, Json.parseToJsonElement(markedGeoJson(null, mapOf("a" to collection))).jsonObject.getValue("features").jsonArray.size)
    }

    @Test
    fun everyStringIsInBothLanguages() {
        fun names(values: String) = Regex("""<(?:string|plurals) name="([^"]+)"""").findAll(File("src/main/res/$values/strings_geology.xml").readText()).map { it.groupValues[1] }.toList()
        assertEquals(names("values"), names("values-zh"))
        assertEquals(names("values").size, names("values").distinct().size)
        // The same numbers go into both.
        fun holes(values: String, name: String) = Regex("""%\d\$[ds]""").findAll(words(values)(name)).map { it.value }.toSortedSet()
        for (name in Regex("""<string name="([^"]+)"""").findAll(File("src/main/res/values/strings_geology.xml").readText()).map { it.groupValues[1] }) assertEquals(holes("values", name), holes("values-zh", name), name)
    }

    @Test
    fun aNotebookAsksOnlyForWhatWasChosen() {
        val today = java.time.LocalDate.of(2026, 12, 24)
        fun params(days: NotebookDays, fields: List<String>? = null, title: String = "") =
            notebookParams(listOf("野外点"), days, today.minusDays(3), null, today, "", "", fields, 0, false, "dms", "docx", title, "zh")
        val all = params(NotebookDays.ALL)
        // Days picked before, then All: they do not count any more. Nothing left empty is sent as if it were a field's name.
        assertEquals(setOf("layers", "across", "maps", "coordinates", "format", "language"), all.keys)
        assertEquals("2026-12-24" to "2026-12-24", params(NotebookDays.TODAY).let { it.getValue("from").toString().trim('"') to it.getValue("to").toString().trim('"') })
        val picked = params(NotebookDays.PICKED, fields = emptyList(), title = " 记录 ")
        assertEquals("\"2026-12-21\"", picked.getValue("from").toString())
        assertTrue("to" !in picked)
        // Every field taken out is not the same as none chosen.
        assertEquals("[]", picked.getValue("fields").toString())
        assertEquals("\"记录\"", picked.getValue("title").toString())
    }

    @Test
    fun placesUsedOnASheetAreFewerThanItHas() {
        assertEquals(listOf(0, 5, 23, null, null, null), listOf("", " 5 ", "23", "24", "-1", "几个").map { usedPlaces(it, 24) })
    }
}
