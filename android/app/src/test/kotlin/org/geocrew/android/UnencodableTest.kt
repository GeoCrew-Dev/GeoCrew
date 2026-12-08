package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

// What an export in GBK could not hold, as the export dialog takes it from workspace.export.
class UnencodableTest {
    private fun of(json: String) = unencodableOf(Json.parseToJsonElement(json).jsonObject)

    @Test
    fun valuesGbkCannotHoldAreTakenWithTheirExamples() {
        assertEquals(2 to listOf("𠮷野家", "😀"), of("""{"path": "a.zip", "unencodable": 2, "unencodable_examples": ["𠮷野家", "😀"]}"""))
    }

    @Test
    fun noneLostOrAnotherFormatSaysNothing() {
        assertNull(of("""{"path": "a.zip", "unencodable": 0, "unencodable_examples": []}"""))
        assertNull(of("""{"path": "a.zip"}"""))
        assertNull(unencodableOf(null))
    }
}
