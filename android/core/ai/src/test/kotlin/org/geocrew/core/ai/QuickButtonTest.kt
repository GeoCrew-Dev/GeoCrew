package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.action.Risk

class QuickButtonTest {
    private fun step(risk: Risk) = Step("a.b", JsonObject(mapOf("layer" to JsonPrimitive("泉点"))), "Do", risk)

    @Test
    fun keptAndReadAgain() {
        val buttons = listOf(QuickButton("1", "今天几个", said = "今天采了几个点"), QuickButton("2", "清场", steps = listOf(step(Risk.EDIT), step(Risk.DELETE))))
        assertEquals(buttons, QuickButton.read(QuickButton.write(buttons)))
        assertEquals(emptyList(), QuickButton.read("""{"buttons": [{"id": "1", "name": "空的"}, {"name": "x", "said": "y"}, 3]}"""))
        assertEquals(emptyList(), QuickButton.read(""))
    }

    @Test
    fun onlyWhatCanBeUndoneIsDoneAtAPress() {
        fun atOnce(vararg risks: Risk) = QuickButton("1", "x", steps = risks.map(::step)).atOnce
        assertEquals(listOf(true, true, false, false, false, false), listOf(atOnce(Risk.VIEW, Risk.EDIT), atOnce(Risk.EDIT), atOnce(Risk.EDIT, Risk.DELETE), atOnce(Risk.SEND), atOnce(Risk.BULK), atOnce(Risk.SETTINGS)))
        assertEquals(false, QuickButton("1", "x", said = "y").atOnce)
        // One kept by a later version, of a risk this one does not know, is asked about.
        assertEquals(false, QuickButton.read("""{"buttons": [{"id": "1", "name": "n", "steps": [{"action": "a", "params": {}, "risk": "NEW"}]}]}""").single().atOnce)
    }
}
