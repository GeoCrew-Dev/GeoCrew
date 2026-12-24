package org.geocrew.core.geology

import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Shapes.Xy

/** The means against numpy (the mean of exp(iθ), of exp(2iθ) for strikes) on 2026-12-24; Rayleigh's chance besides against 400 000 draws of even directions: 0.50628 and 0.0034075. */
class RoseTest {
    private val degrees = listOf(12, 25, 33, 41, 38, 29, 205, 215, 198, 222, 130, 95)
    private val metres = listOf(1, 2, 3, 4, 1, 1, 2, 2, 5, 1, 3, 1)
    private val bearings = degrees.zip(metres).mapIndexed { i, (d, m) -> Bearing(i.toLong(), d.toDouble(), m.toDouble()) }

    private fun features(vararg f: String): List<JsonObject> = f.mapIndexed { i, rest -> Json.parseToJsonElement("""{"type":"Feature","id":${i + 1},$rest}""").jsonObject }

    @Test
    fun meansAndHowStronglyTheyGatherAreWhatNumpyGives() {
        val way = Rose(bearings, 10, axial = false, byLength = false)
        assertEquals(69.98122231704079, way.mean!!, 1e-9)
        assertEquals(0.2412065823173348, way.strength, 1e-9)
        assertEquals(0.5068833412503597, way.chance!!, 1e-9)
        val strike = Rose(bearings, 10, axial = true, byLength = false)
        assertEquals(31.387534035819268, strike.mean!!, 1e-9)
        assertEquals(0.6583060968321397, strike.strength, 1e-9)
        assertEquals(0.0036056353838387527, strike.chance!!, 1e-9)
        val length = Rose(bearings, 10, axial = true, byLength = true)
        assertEquals(28.733523754770502, length.mean!!, 1e-9)
        assertEquals(0.6695089157290773, length.strength, 1e-9)
        assertNull(length.chance)
    }

    @Test
    fun classesHoldTheirFirstDegreeAndNotTheirLast() {
        val at = listOf(0.0, 9.999, 10.0, 180.0, 359.99999999999994, 360.0, 350.0).mapIndexed { i, d -> Bearing(i.toLong(), d) }
        val way = Rose(at, 10, axial = false, byLength = false)
        // 0, 9.999, 360 and what a calculation makes of due north in the first.
        assertEquals(listOf(4.0, 1.0), way.amounts.take(2))
        assertEquals(1.0, way.amounts[18])
        assertEquals(1.0, way.amounts[35])
        assertEquals(setOf<Long>(0, 1, 4, 5), way.ids[0])
        val strike = Rose(at, 15, axial = true, byLength = false)
        assertEquals(12, strike.amounts.size)
        assertEquals(6.0, strike.amounts[0])
        assertEquals(1.0, strike.amounts[11])
        assertEquals(100.0, (0 until 12).sumOf(strike::share), 1e-9)
    }

    @Test
    fun opposedDirectionsHaveNoMean() {
        assertNull(Rose(listOf(Bearing(1, 10.0), Bearing(2, 190.0)), 10, axial = false, byLength = false).mean)
        assertEquals(10.0, Rose(listOf(Bearing(1, 10.0), Bearing(2, 190.0)), 10, axial = true, byLength = false).mean!!, 1e-9)
        val none = Rose(emptyList(), 5, axial = true, byLength = false)
        assertNull(none.mean)
        assertEquals(0.0, none.highest)
    }

    @Test
    fun directionsAreReadFromFieldsAndWhatIsNoneIsCounted() {
        val rows = features(
            """"properties":{"倾向":120,"倾角":30}""", """"properties":{"倾向":300,"倾角":"0"}""", """"properties":{"倾向":null,"倾角":0}""", """"properties":{"倾向":"","倾角":30}""",
            """"properties":{"倾向":"NW","倾角":30}""", """"properties":{"倾向":-5,"倾角":30}""", """"properties":{"倾向":"３５０","倾角":30}""", """"properties":null""",
        )
        val strike = Bearings.ofField(rows, "倾向", turned = 90.0, dip = "倾角")
        assertEquals(listOf(210.0, 80.0), strike.items.map { it.degrees })
        assertEquals(listOf(2, 2, 2), listOf(strike.level, strike.blank, strike.wrong))
        // Without the dip a direction is a direction.
        assertEquals(3, Bearings.ofField(rows, "倾向").items.size)
    }

    @Test
    fun everyPieceOfALineHasItsBearing() {
        val rows = features(
            // North-east then due north, against GeographicLib by pyproj: 60.69162212943476°, 2264.082 m; 0°, 4432.540 m.
            """"geometry":{"type":"LineString","coordinates":[[111.40,27.60],[111.42,27.61],[111.42,27.61],[111.42,27.65]]},"properties":{}""",
            """"geometry":{"type":"MultiLineString","coordinates":[[[111.4,27.6],[111.4,27.5]],[[111.4,27.6]]]},"properties":{}""",
            """"geometry":null,"properties":{}""", """"geometry":{"type":"Point","coordinates":[111.4,27.6]},"properties":{}""",
        )
        val read = Bearings.ofLines(rows)
        assertEquals(listOf<Long>(1, 1, 2), read.items.map { it.id })
        assertEquals(60.69162212943476, read.items[0].degrees, 1e-5)
        assertEquals(2264.0821592102643, read.items[0].metres, 1e-2)
        assertEquals(0.0, Math.IEEEremainder(read.items[1].degrees, 360.0), 1e-9)
        assertEquals(180.0, read.items[2].degrees, 1e-9)
        assertEquals(2, read.blank)
        // Due north and due south lie in the first class of a rose of strikes.
        assertEquals(2.0, Rose(read.items, 10, axial = true, byLength = false).amounts[0])
    }

    @Test
    fun aPetalReachesItsShareAndATapOnItFindsItsFeatures() {
        val width: TextWidth = { text, size, _ -> text.length * size * 0.6 }
        val rose = Rose(bearings, 10, axial = true, byLength = false)
        val figure = RoseFigure.of(rose, RoseWords("N", "E", "S", "W"), width, notes = listOf("n = 12"))
        // Twice the classes that hold any.
        assertEquals(2 * rose.amounts.count { it > 0 }, figure.patches.size)
        val centre = Xy(50.0, 48.0)
        // 25 of 100 in 20°-30°: 25, 29 and 205 degrees; the outer ring is 25%, 41 mm out. Found by both petals.
        for (d in listOf(25.0, 205.0)) {
            val at = Math.toRadians(d).let { Xy(centre.x + 40 * Math.sin(it), centre.y - 40 * Math.cos(it)) }
            assertEquals(listOf<Long>(1, 5, 6), figure.patchAt(at)!!.ids)
        }
        assertNull(figure.patchAt(Xy(centre.x + 30, centre.y - 1)))
        val svg = SvgPaper.of(figure, width)
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(svg.byteInputStream())
        assertTrue("25%" in svg)
    }

    @Test
    fun aFieldOfStrikesIsKnownByItsNameAndDegreeSignsAreRead() {
        for (name in listOf("走向", "节理走向（°）", "Strike", "strike (deg)")) assertTrue(org.geocrew.core.project.Attitudes.isStrike(name), name)
        for (name in listOf("倾向", "走向或倾向", "dip direction", "strike-slip", "restrike", "")) assertTrue(!org.geocrew.core.project.Attitudes.isStrike(name), name)
        val rows = features(""""properties":{"走向":"120°"}""", """"properties":{"走向":"３０度"}""", """"properties":{"走向":"120°E"}""", """"properties":{"走向":"°"}""")
        val read = Bearings.ofField(rows, "走向")
        assertEquals(listOf(120.0, 30.0), read.items.map { it.degrees })
        assertEquals(2, read.wrong)
    }
}
