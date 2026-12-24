package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.project.Fitting

/** What the field calculator asks for, and when what it showed still stands. */
class CalculateFormTest {
    private fun json(s: String) = Json.parseToJsonElement(s).jsonObject

    @Test
    fun nothingIsAskedUntilAllIsSaid() {
        val form = CalculateForm("样", filtered = true, picked = emptyList())
        // A filter hides some: whether those are meant too is the user's to say.
        assertNull(form.of)
        assertEquals(listOf(CalculateOf.ALL, CalculateOf.FILTERED), form.choices)
        assertEquals("", form.field)
        form.field = "深度"
        form.expression = " 1 + 1 "
        assertNull(form.asked)
        form.of = CalculateOf.FILTERED
        assertEquals("""{"layer":"样","field":"深度","expression":"1 + 1","of":"filtered"}""", form.asked.toString())
        form.expression = "  "
        assertNull(form.asked)
        // One choice is no question; rows picked are what is meant, unless said otherwise.
        assertEquals(CalculateOf.ALL, CalculateForm("样", filtered = false, picked = emptyList()).of)
        val picked = CalculateForm("样", filtered = false, picked = listOf(3, 7)).apply { field = "a"; expression = "2" }
        assertEquals("""{"layer":"样","field":"a","expression":"2","fids":[3,7]}""", picked.asked.toString())
    }

    /** What was looked at stands only for what was asked then: change a letter, and it is to be looked at again. */
    @Test
    fun aLookIsForWhatWasAsked() {
        val form = CalculateForm("样", filtered = false, picked = emptyList()).apply { field = "a"; expression = "b * 2" }
        form.looked(form.asked!!, json("""{"asked": 9, "set": 5, "left": {"not_yours": 3, "empty": 1}, "first": [{"fid": 4, "name": "D004", "value": 2.5, "old": null}, {"fid": 5, "value": null, "why": "empty", "old": 7}]}"""))
        val look = assertNotNull(form.look)
        assertEquals(listOf(9, 5, 1), listOf(look.asked, look.set, look.clearable))
        assertEquals(listOf(CalculateLook.Row("D004", 4, "", "2.5", null), CalculateLook.Row(null, 5, "7", "", "empty")), look.first)
        form.expression = "b * 20"
        assertNull(form.look)
        form.expression = "b * 2"
        assertNotNull(form.look)
        form.field = "c"
        assertNull(form.look)
    }

    @Test
    fun everyReasonHasItsWords() = assertEquals(Fitting.REASONS.toSet(), CALCULATE_WHY.keys)
}
