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
        assertEquals(listOf(GroupTool.MEAN_CENTRE), GroupTool.entries.filter { it.weighted }, "only the mean centre can be weighed")
        assertEquals(Workspace.HULL, GroupTool.HULL.action)
        assertTrue(GroupTool.POINT_LINES.ordered)
        assertTrue(GroupTool.POINT_STEPS.ordered)
        assertEquals(Workspace.POINT_STEPS, GroupTool.POINT_STEPS.action)
        assertEquals(R.string.point_steps_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY, GroupTool.POINT_STEPS))
        assertEquals(R.string.point_steps_failed, pointLinesProblem(Workspace.NOT_POINTS, GroupTool.POINT_STEPS))
        assertFalse(GroupTool.HULL.ordered)
    }

    @Test
    fun collectingSaysWhenALayerMixesKinds() {
        assertEquals(Workspace.COLLECT, GroupTool.COLLECT.action)
        assertEquals(R.string.collect_mixed, pointLinesProblem(Workspace.NOT_SAME_KIND, GroupTool.COLLECT))
        assertEquals(R.string.collect_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY, GroupTool.COLLECT))
        assertEquals(R.string.collect_failed, pointLinesProblem(null, GroupTool.COLLECT))
        assertFalse(GroupTool.COLLECT.ordered)
    }

    @Test
    fun theMeanCentreIsFoundAllOrByAFieldInAnyOrder() {
        assertEquals(Workspace.MEAN_CENTRE, GroupTool.MEAN_CENTRE.action)
        assertEquals(R.string.collect_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY, GroupTool.MEAN_CENTRE))
        assertEquals(R.string.mean_centre_failed, pointLinesProblem(null, GroupTool.MEAN_CENTRE))
        assertEquals(R.string.mean_centre_by, GroupTool.MEAN_CENTRE.by)
        assertFalse(GroupTool.MEAN_CENTRE.ordered)
    }

    @Test
    fun anEllipseNeedsThreeFeaturesOffOneLine() {
        assertEquals(Workspace.ELLIPSE, GroupTool.ELLIPSE.action)
        assertEquals(R.string.ellipse_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY, GroupTool.ELLIPSE))
        assertEquals(R.string.ellipse_failed, pointLinesProblem(null, GroupTool.ELLIPSE))
        assertFalse(GroupTool.ELLIPSE.ordered)
    }

    @Test
    fun linesThatMeetAreJoinedAllOrByAField() {
        assertEquals(Workspace.JOIN_LINES, GroupTool.JOIN_LINES.action)
        assertEquals(R.string.join_lines_nothing, pointLinesProblem(Workspace.NOTHING_TO_SIMPLIFY, GroupTool.JOIN_LINES))
        assertEquals(R.string.join_lines_failed, pointLinesProblem(null, GroupTool.JOIN_LINES))
        assertEquals(R.string.lines_to_areas_no_layers, GroupTool.JOIN_LINES.noLayers)
        assertFalse(GroupTool.JOIN_LINES.ordered)
    }

    @Test
    fun theLinesLeftOutWhenTurningLinesIntoAreasAreCountedFromWhatTheActionGave() {
        assertEquals(2, leftOut(JsonObject(mapOf("left_out" to JsonPrimitive(2)))))
        assertEquals(0, leftOut(JsonObject(emptyMap())))
    }
}
