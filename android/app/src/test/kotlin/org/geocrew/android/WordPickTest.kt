package org.geocrew.android

import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.storage.Wrong
import org.junit.Test

/** What a field comes to with a word picked for it; and a check before handing over as the page reads it. */
class WordPickTest {
    private val rocks = listOf("灰岩", "砂岩", "Granite")

    @Test
    fun aWordTakesThePlaceOfAnotherAndGoesAfterWhatWasTyped() {
        assertEquals("灰岩", withWord("", "灰岩", rocks))
        assertEquals("灰岩", withWord(" 砂岩 ", "灰岩", rocks))
        assertEquals("灰色中层状灰岩", withWord("灰色中层状", "灰岩", rocks))
        assertEquals("Grey Granite", withWord("Grey", "Granite", rocks))
        // One age for another, whichever way it is written.
        assertEquals("K", withWord("J2s", "K", emptyList()))
        assertEquals("白垩系", withWord("J", "白垩系", emptyList()))
    }

    @Test
    fun aCheckIsReadByKindWithWhatItCouldNotLookAt() {
        val c = checkedOf(
            Json.parseToJsonElement(
                """{"counts": {"no_photo": 700, "gap": 1, "of_later": 3}, "features": {"露头": 700},
                    "problems": [{"what": "no_photo", "layer": "露头", "fid": 4, "name": "D004"}, {"what": "gap", "layer": "地层", "size": 12.5, "bounds": [114.1, 30.1, 114.2, 30.2]}, {"what": "of_later", "layer": "地层"}],
                    "not_looked": [{"what": "no_description", "layer": "地层", "why": "no_field"}]}""",
            ).jsonObject,
        )
        assertEquals(mapOf(Wrong.NO_PHOTO to 700, Wrong.GAP to 1), c.counts)
        assertEquals(4L to "D004", c.found.getValue(Wrong.NO_PHOTO).single().let { it.fid to it.name })
        assertEquals(listOf(114.1, 30.1, 114.2, 30.2), c.found.getValue(Wrong.GAP).single().box)
        assertEquals(listOf("地层"), c.notLooked.map { it.layer })
    }

    @Test
    fun paperShowsWhatTheScreenDoesAtTheSameScale() {
        // On the equator at zoom 14 a dp is 40 075 017 / (512 · 2^14) = 4.777 m, and on paper a dp is 0.15875 mm.
        assertTrue(abs(zoomFor(30_093, 0.0) - 14.0) < 0.001)
        assertTrue(abs(zoomFor(30_093, 60.0) - 13.0) < 0.001)
    }
}
