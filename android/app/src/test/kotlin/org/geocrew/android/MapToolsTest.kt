package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

class MapToolsTest {
    @Test
    fun lineationsAreMeasuredForTheMomentFromTheMeasuringTools() {
        assertEquals(R.string.menu_measure, MapTool.LINEATION.group)
        assertEquals(R.string.clino_line_title, MapTool.LINEATION.label)
        assertEquals(MapTool.CLINOMETER.ordinal + 1, MapTool.LINEATION.ordinal, "next to the attitude, in the menu")
    }

    @Test
    fun fieldStatisticsAreAnAnalysis() {
        assertEquals(R.string.menu_analysis, MapTool.STATISTICS.group)
        assertEquals("statistics", MapTool.STATISTICS.id)
        assertEquals(R.string.menu_analysis, MapTool.BUFFER.group)
        assertEquals(R.string.menu_analysis, MapTool.CONTOUR.group)
        assertEquals(R.string.menu_analysis, MapTool.SIMPLIFY.group)
        assertEquals(R.string.menu_analysis, MapTool.CLIP.group)
        assertEquals(R.string.menu_analysis, MapTool.MAKE_VALID.group)
        assertEquals(R.string.menu_analysis, MapTool.EXPLODE.group)
        assertEquals(R.string.menu_analysis, MapTool.SWAP_XY.group)
        assertEquals("swap-xy", MapTool.SWAP_XY.id)
        assertEquals(R.string.menu_analysis, MapTool.SPLIT.group)
        assertEquals(R.string.menu_analysis, MapTool.MEASURE_FIELDS.group)
        assertEquals("measure-fields", MapTool.MEASURE_FIELDS.id)
        assertEquals(MapTool.SPLIT.ordinal + 1, MapTool.MEASURE_FIELDS.ordinal, "with the tools that make a layer from one layer")
        assertEquals(R.string.menu_analysis, MapTool.CENTROIDS.group)
        assertEquals(MapTool.MEASURE_FIELDS.ordinal + 1, MapTool.CENTROIDS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.BOUNDARIES.group)
        assertEquals(MapTool.CENTROIDS.ordinal + 1, MapTool.BOUNDARIES.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.POINT_LINES.group)
        assertEquals("point-lines", MapTool.POINT_LINES.id)
        assertEquals(R.string.menu_analysis, MapTool.LINES_TO_AREAS.group)
        assertEquals(MapTool.POINT_LINES.ordinal + 1, MapTool.LINES_TO_AREAS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.COUNT_POINTS.group)
        assertEquals("count-points", MapTool.COUNT_POINTS.id)
        assertEquals(MapTool.LINES_TO_AREAS.ordinal + 1, MapTool.COUNT_POINTS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.VERTICES.group)
        assertEquals("vertices", MapTool.VERTICES.id)
        assertEquals(MapTool.COUNT_POINTS.ordinal + 1, MapTool.VERTICES.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.HULL.group)
        assertEquals("hull", MapTool.HULL.id)
        assertEquals(MapTool.VERTICES.ordinal + 1, MapTool.HULL.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.GRID.group)
        assertEquals("grid", MapTool.GRID.id)
        assertEquals(MapTool.HULL.ordinal + 1, MapTool.GRID.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.NEAREST.group)
        assertEquals("nearest", MapTool.NEAREST.id)
        assertEquals(MapTool.GRID.ordinal + 1, MapTool.NEAREST.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.ALONG.group)
        assertEquals("along", MapTool.ALONG.id)
        assertEquals(MapTool.NEAREST.ordinal + 1, MapTool.ALONG.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.REVERSE.group)
        assertEquals("reverse", MapTool.REVERSE.id)
        assertEquals(MapTool.ALONG.ordinal + 1, MapTool.REVERSE.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.ENVELOPE.group)
        assertEquals("envelope", MapTool.ENVELOPE.id)
        assertEquals(MapTool.REVERSE.ordinal + 1, MapTool.ENVELOPE.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.VORONOI.group)
        assertEquals("voronoi", MapTool.VORONOI.id)
        assertEquals(MapTool.ENVELOPE.ordinal + 1, MapTool.VORONOI.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.SMOOTH.group)
        assertEquals("smooth", MapTool.SMOOTH.id)
        assertEquals(MapTool.VORONOI.ordinal + 1, MapTool.SMOOTH.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.CROSSINGS.group)
        assertEquals("crossings", MapTool.CROSSINGS.id)
        assertEquals(MapTool.SMOOTH.ordinal + 1, MapTool.CROSSINGS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.SEGMENTS.group)
        assertEquals("segments", MapTool.SEGMENTS.id)
        assertEquals(MapTool.CROSSINGS.ordinal + 1, MapTool.SEGMENTS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.ONTO_LINE.group)
        assertEquals("onto_line", MapTool.ONTO_LINE.id)
        assertEquals(MapTool.SEGMENTS.ordinal + 1, MapTool.ONTO_LINE.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.CUT_AT_POINTS.group)
        assertEquals("cut_at_points", MapTool.CUT_AT_POINTS.id)
        assertEquals(MapTool.ONTO_LINE.ordinal + 1, MapTool.CUT_AT_POINTS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.RANDOM_POINTS.group)
        assertEquals("random_points", MapTool.RANDOM_POINTS.id)
        assertEquals(MapTool.CUT_AT_POINTS.ordinal + 1, MapTool.RANDOM_POINTS.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.SUMMARIZE.group)
        assertEquals("summarize", MapTool.SUMMARIZE.id)
        assertEquals(MapTool.RANDOM_POINTS.ordinal + 1, MapTool.SUMMARIZE.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.THIN.group)
        assertEquals("thin", MapTool.THIN.id)
        assertEquals(MapTool.SUMMARIZE.ordinal + 1, MapTool.THIN.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.CLUSTER.group)
        assertEquals("cluster", MapTool.CLUSTER.id)
        assertEquals(MapTool.THIN.ordinal + 1, MapTool.CLUSTER.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.LINE_LENGTH.group)
        assertEquals("line_length", MapTool.LINE_LENGTH.id)
        assertEquals(MapTool.CLUSTER.ordinal + 1, MapTool.LINE_LENGTH.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.DEDUPE.group)
        assertEquals("dedupe", MapTool.DEDUPE.id)
        assertEquals(MapTool.LINE_LENGTH.ordinal + 1, MapTool.DEDUPE.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.ERASE.group)
        assertEquals(R.string.menu_analysis, MapTool.INTERSECT.group)
        assertEquals(R.string.menu_analysis, MapTool.IDENTITY.group)
        assertEquals(R.string.menu_analysis, MapTool.UNION.group)
        assertEquals(MapTool.IDENTITY.ordinal + 1, MapTool.UNION.ordinal, "with the other tools that lay areas over a layer")
        assertEquals(MapTool.UNION.ordinal + 1, MapTool.SYM_DIFFERENCE.ordinal)
        assertEquals(R.string.menu_analysis, MapTool.MERGE.group)
        assertEquals(R.string.menu_analysis, MapTool.DENSIFY.group)
        assertEquals(R.string.menu_analysis, MapTool.CHECK.group)
        assertEquals(R.string.menu_analysis, MapTool.COVERAGE.group)
        assertEquals(R.string.menu_analysis, MapTool.CLEAN_COVERAGE.group)
        assertEquals(MapTool.COVERAGE.ordinal + 1, MapTool.CLEAN_COVERAGE.ordinal, "checked, then fixed, in the menu")
    }

    @Test
    fun aLayerWithNothingWrongIsSaidSoNotTakenForAFault() {
        assertEquals(MapTool.MAKE_VALID.ordinal - 1, MapTool.CHECK.ordinal, "checked, then fixed, in the menu")
        assertEquals(R.string.check_all_valid, checkProblems[org.geocrew.storage.Workspace.ALL_VALID])
    }

    @Test
    fun aGapWidthIsFromNoneToAKilometre() {
        assertEquals(0.0, gapMetres("0"), "0 looks for no gaps")
        assertEquals(0.5, gapMetres("0.5"))
        assertEquals(1000.0, gapMetres("1000"))
        assertEquals(null, gapMetres("-1"))
        assertEquals(null, gapMetres("1001"))
        assertEquals(null, gapMetres("宽"))
    }

    @Test
    fun everyToolKeepsAnIdOfItsOwn() {
        assertEquals(MapTool.entries.size, MapTool.entries.map { it.id }.toSet().size)
    }
}
