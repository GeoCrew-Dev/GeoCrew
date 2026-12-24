package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

// What a form shows when a teammate changes the same feature while it is open.
class FormTextsTest {
    @Test
    fun whatIsTypedStaysAndTheRestIsAsStored() {
        val was = mapOf("岩性" to "灰岩", "倾角" to "30", "描述" to "", "产状" to "")
        val now = mapOf("岩性" to "灰岩", "倾角" to "45", "描述" to "节理两组", "产状" to "120")
        // The dip is as it was read, so the teammate's shows; the note is typed here, and the rock cleared.
        val typed = mapOf("岩性" to "", "倾角" to "30", "描述" to "风化")
        assertEquals(mapOf("岩性" to "", "倾角" to "45", "描述" to "风化", "产状" to "120"), afterChange(typed, was, now))
        // A field typed to the very same as the teammate's is no change of the user's either way.
        assertEquals("45", afterChange(mapOf("倾角" to "45"), mapOf("倾角" to "30"), mapOf("倾角" to "45"))["倾角"])
    }
}
