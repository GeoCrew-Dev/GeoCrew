package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.storage.Workspace

class PointLinesTest {
    @Test
    fun tooFewPointsAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.point_lines_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, pointLinesProblem("unsaved"))
        assertEquals(R.string.point_lines_failed, pointLinesProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.point_lines_failed, pointLinesProblem(null))
    }

    @Test
    fun theHullHasItsOwnWordsAndNoOrder() {
        assertEquals(R.string.hull_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY, GroupTool.HULL))
        assertEquals(R.string.buffer_unsaved, pointLinesProblem("unsaved", GroupTool.HULL))
        assertEquals(R.string.hull_failed, pointLinesProblem(Workspace.NOT_POINTS, GroupTool.HULL))
        assertEquals(Workspace.HULL, GroupTool.HULL.action)
        assertTrue(GroupTool.POINT_LINES.ordered)
        assertFalse(GroupTool.HULL.ordered)
    }

    @Test
    fun theLinesLeftOutWhenTurningLinesIntoAreasAreCountedFromWhatTheActionGave() {
        assertEquals(2, leftOut(JsonObject(mapOf("left_out" to JsonPrimitive(2)))))
        assertEquals(0, leftOut(JsonObject(emptyMap())))
    }
}
