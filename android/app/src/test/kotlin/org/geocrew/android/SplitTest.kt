package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.storage.Workspace

class SplitTest {
    @Test
    fun aFieldWithTooManyValuesIsSaidSoNotTakenForAFailure() {
        assertEquals(R.string.split_too_many, splitProblem(Workspace.TOO_MANY_VALUES))
        assertEquals(R.string.split_nothing, splitProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, splitProblem("unsaved"))
        assertEquals(R.string.split_failed, splitProblem("failed"))
        assertEquals(R.string.split_failed, splitProblem(null))
    }

    @Test
    fun theLayersMadeAreCountedFromWhatTheActionGave() {
        assertEquals(3, splitCount(JsonObject(mapOf("made" to JsonArray(listOf("甲", "乙", "丙").map { JsonPrimitive(it) })))))
        assertEquals(0, splitCount(JsonObject(emptyMap())))
    }
}
