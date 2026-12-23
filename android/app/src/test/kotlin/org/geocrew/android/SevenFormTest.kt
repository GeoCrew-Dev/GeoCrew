package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.SevenParameters

class SevenFormTest {
    private val seven = listOf("-12.5", "108", "40.25", "0.35", "-1.2", "2", "-4.5")
    private val whole = SevenForm(SevenParameters.Datum.XIAN_1980, meridian = "117", seven = seven)

    /** Nothing is guessed: each thing left out keeps the button grey. */
    @Test
    fun nothingIsPickedUntilEverythingIsFilledIn() {
        assertNull(SevenForm(meridian = "117").wkt)
        assertNull(whole.copy(datum = null).wkt)
        for (i in seven.indices) assertNull(whole.copy(seven = seven.mapIndexed { j, t -> if (i == j) "" else t }).wkt, "without the one at $i")
        assertNull(whole.copy(meridian = "").wkt)
        assertNull(whole.copy(meridian = "517").wkt)
        assertNull(whole.copy(easting = "五十万").wkt)
        assertNotNull(whole.copy(meridian = "", projected = false).wkt, "longitude and latitude have no meridian")
    }

    @Test
    fun whatIsTypedIsWhatTheCrsHas() {
        assertEquals(SevenParameters(-12.5, 108.0, 40.25, 0.35, -1.2, 2.0, -4.5).wkt(SevenParameters.Datum.XIAN_1980, 117.0), whole.wkt)
        assertTrue("central_meridian\",114.5]" in whole.copy(meridian = "114°30′").wkt!!)
        assertTrue("false_easting\",39500000]" in whole.copy(easting = "39500000").wkt!!)
        assertTrue(whole.copy(projected = false).wkt!!.startsWith("GEOGCS["))
    }

    @Test
    fun aNumberInAnotherUnitIsTold() {
        fun with(i: Int, text: String) = whole.copy(seven = seven.mapIndexed { j, t -> if (i == j) text else t })
        assertTrue(with(0, "-2148744.6").tooBig(0))
        assertNull(with(0, "-2148744.6").wkt)
        assertTrue(with(6, "999995.5").tooBig(6), "a scale of 0.9999955 as millionths")
        assertTrue(!with(4, "").tooBig(4) && !with(4, "x").tooBig(4), "those have a word of their own")
        assertEquals(listOf(5000.0, 60.0, 100.0), listOf(0, 3, 6).map(whole::most))
    }
}
