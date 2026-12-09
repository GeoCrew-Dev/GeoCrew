package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.geocrew.storage.RasterActions
import org.geocrew.storage.Workspace

class MinCircleTest {
    @Test
    fun linesAndAreasWithNoLengthAreSaidSoNotTakenForAFailure() {
        assertEquals(R.string.min_circle_none, minCircleProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(minCircleProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun anEmptyLayerOfAreasIsSaidSoForShapes() {
        assertEquals(R.string.shape_none, shapeProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertEquals(R.string.boundaries_no_layers, shapeProblems[Workspace.NOT_AREAS])
        assertNull(shapeProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun closedLinesAloneAreSaidSoForStartToEndLines() {
        assertEquals(R.string.chords_none, chordsProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertEquals(R.string.lines_to_areas_no_layers, chordsProblems[Workspace.NOT_LINES])
        assertNull(chordsProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun areasWithNoWidthAreSaidSoForCirclesInside() {
        assertEquals(R.string.inscribed_none, inscribedProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertEquals(R.string.boundaries_no_layers, inscribedProblems[Workspace.NOT_AREAS])
        assertNull(inscribedProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun aLayerOfNoLongLinesIsSaidSoForLineEnds() {
        assertEquals(R.string.endpoints_none, endpointsProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(endpointsProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun straightLinesAloneAreSaidSoForTurnedRectangles() {
        assertEquals(R.string.oriented_box_none, orientedBoxProblems[Workspace.NOTHING_TO_SIMPLIFY])
        assertNull(orientedBoxProblems["unsaved"], "said as for any new layer")
    }

    @Test
    fun whyARastersValuesWereNotTakenIsSaid() {
        assertEquals(R.string.sample_unsaved, sampleProblem(RasterActions.UNSAVED))
        assertEquals(R.string.contour_not_heights, sampleProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.sample_missing, sampleProblem(RasterActions.NOT_FOUND))
        assertEquals(R.string.sample_no_crs, sampleProblem(RasterActions.NO_CRS))
        assertEquals(R.string.sample_failed, sampleProblem(null))
    }

    @Test
    fun aShiftIsTypedInMetresEitherWay() {
        assertEquals(-12.5, shiftMetres("-12.5"))
        assertEquals(100000.0, shiftMetres("100000"))
        assertNull(shiftMetres("100001"))
        assertNull(shiftMetres("东"))
        assertEquals(R.string.shift_zero, shiftProblem(Workspace.NO_SHIFT))
        assertEquals(R.string.shift_nothing, shiftProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, shiftProblem("unsaved"))
        assertEquals(R.string.shift_failed, shiftProblem(null))
    }

    @Test
    fun whyLinesWereNotCutIntoLengthsIsSaid() {
        assertEquals(R.string.cut_lengths_too_many, cutLengthsProblem(Workspace.TOO_MANY_PIECES))
        assertEquals(R.string.cut_lengths_no_layers, cutLengthsProblem(Workspace.NOT_LINES))
        assertEquals(R.string.simplify_nothing, cutLengthsProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, cutLengthsProblem("unsaved"))
        assertEquals(R.string.cut_lengths_out_of_range, cutLengthsProblem(Workspace.OUT_OF_RANGE))
        assertEquals(2, cutParts("2"))
        assertEquals(1_000, cutParts(" 1000 "))
        assertNull(cutParts("1"))
        assertNull(cutParts("1001"))
        assertNull(cutParts("2.5"))
        assertEquals(R.string.cut_lengths_failed, cutLengthsProblem(null))
    }

    @Test
    fun aTurnIsTypedInDegreesEitherWay() {
        assertEquals(-12.5, rotateDegrees("-12.5"))
        assertEquals(360.0, rotateDegrees("360"))
        assertNull(rotateDegrees("361"))
        assertNull(rotateDegrees("北"))
        assertEquals(R.string.rotate_zero, rotateProblem(Workspace.NO_ROTATION))
        assertEquals(R.string.shift_nothing, rotateProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, rotateProblem("unsaved"))
        assertEquals(R.string.rotate_failed, rotateProblem(null))
    }

    @Test
    fun parallelLinesAreTypedInMetresToEitherSide() {
        assertEquals(-20.0, offsetMetres("-20"))
        assertNull(offsetMetres("0"))
        assertNull(offsetMetres("100001"))
        assertEquals(R.string.cut_lengths_no_layers, offsetProblem(Workspace.NOT_LINES))
        assertEquals(R.string.simplify_nothing, offsetProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, offsetProblem("unsaved"))
        assertEquals(R.string.offset_failed, offsetProblem(null))
    }

    @Test
    fun aScaleIsTypedAsHowManyTimesAsLarge() {
        assertEquals(0.5, scaleFactor("0.5"))
        assertEquals(100.0, scaleFactor("100"))
        assertNull(scaleFactor("0.001"))
        assertNull(scaleFactor("-2"))
        assertEquals(R.string.scale_one, scaleProblem(Workspace.NO_SCALE))
        assertEquals(R.string.shift_nothing, scaleProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.clip_unsaved, scaleProblem("unsaved"))
        assertEquals(R.string.scale_failed, scaleProblem(null))
    }

    @Test
    fun whyAProfileWasNotMadeIsSaid() {
        assertEquals(R.string.sample_unsaved, profileProblem(RasterActions.UNSAVED))
        assertEquals(R.string.contour_not_heights, profileProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.cut_lengths_no_layers, profileProblem(RasterActions.NOT_LINES))
        assertEquals(R.string.simplify_nothing, profileProblem(RasterActions.NO_LINE))
        assertEquals(R.string.along_too_many, profileProblem(RasterActions.TOO_MANY_POINTS))
        assertEquals(R.string.profile_failed, profileProblem(null))
    }

    @Test
    fun whyRasterStatisticsWereNotMadeIsSaid() {
        assertEquals(R.string.sample_unsaved, zonalProblem(RasterActions.UNSAVED))
        assertEquals(R.string.contour_not_heights, zonalProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.boundaries_no_layers, zonalProblem(RasterActions.NOT_AREAS))
        assertEquals(R.string.zonal_too_many, zonalProblem(RasterActions.TOO_MANY_PIXELS))
        assertEquals(R.string.zonal_failed, zonalProblem(null))
    }

    @Test
    fun whyASlopeWasNotTakenIsSaid() {
        assertEquals(R.string.sample_unsaved, slopeProblem(RasterActions.UNSAVED))
        assertEquals(R.string.sample_no_points, slopeProblem(RasterActions.NOT_POINTS))
        assertEquals(R.string.slope_too_many, slopeProblem(RasterActions.TOO_MANY_POINTS))
        assertEquals(R.string.slope_failed, slopeProblem(null))
    }

    @Test
    fun aFailedGradientOfLinesSaysWhy() {
        assertEquals(R.string.sample_unsaved, gradientProblem(RasterActions.UNSAVED))
        assertEquals(R.string.cut_lengths_no_layers, gradientProblem(RasterActions.NOT_LINES))
        assertEquals(R.string.simplify_nothing, gradientProblem(RasterActions.NO_LINE))
        assertEquals(R.string.contour_not_heights, gradientProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.gradient_failed, gradientProblem(null))
    }

    @Test
    fun theRadiusOfAReliefIsCheckedAndAFailureSaysWhy() {
        assertEquals(100.0, reliefMetres("100"))
        assertEquals(null, reliefMetres("0"))
        assertEquals(null, reliefMetres("200000"))
        assertEquals(R.string.sample_no_points, reliefProblem(RasterActions.NOT_POINTS))
        assertEquals(R.string.relief_too_many, reliefProblem(RasterActions.TOO_MANY_PIXELS))
        assertEquals(R.string.relief_failed, reliefProblem(null))
    }

    @Test
    fun theStartOfANumberingIsCheckedAndAFailureSaysWhy() {
        assertEquals(1L, numberStart(" 1 "))
        assertEquals(-5L, numberStart("-5"))
        assertEquals(null, numberStart("1.5"))
        assertEquals(null, numberPrefixProblem("", -5L), "no prefix, any start")
        assertEquals(null, numberPrefixProblem("D", 1L))
        assertEquals(R.string.number_prefix_negative, numberPrefixProblem("D", -1L))
        assertEquals(R.string.number_long_prefix, numberPrefixProblem("D".repeat(21), 1L))
        assertEquals(R.string.number_prefix_negative, numberingProblem(org.geocrew.storage.Workspace.OUT_OF_RANGE))
        assertEquals(null, numberStart("2000000000"))
        assertEquals(R.string.buffer_unsaved, numberingProblem("unsaved"))
        assertEquals(R.string.number_no_field, numberingProblem(Workspace.NO_FIELD))
        assertEquals(R.string.number_failed, numberingProblem("x"))
    }

    @Test
    fun aFailedJoinByLocationSaysWhy() {
        assertEquals(R.string.clip_unsaved, locationJoinProblem("unsaved"))
        assertEquals(R.string.count_points_no_layers, locationJoinProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.count_points_no_layers, locationJoinProblem(Workspace.NOT_AREAS))
        assertEquals(R.string.join_location_none_inside, locationJoinProblem(Workspace.NO_MATCH))
        assertEquals(R.string.join_location_failed, locationJoinProblem("x"))
    }

    @Test
    fun theSectionAndTheAttitudeFieldsOfAnApparentDipAreCheckedAndAFailureSaysWhy() {
        assertEquals(135.0, sectionAzimuth(" 135 "))
        assertEquals(0.0, sectionAzimuth("0"))
        assertEquals(360.0, sectionAzimuth("360"))
        assertNull(sectionAzimuth("361"))
        assertNull(sectionAzimuth("-1"))
        assertNull(sectionAzimuth("东"))
        val fields = listOf("编号", " Dip Direction ", "倾角")
        assertEquals(" Dip Direction ", attitudeField(fields, org.geocrew.core.project.Attitudes.DIP_DIRECTION_NAMES))
        assertEquals("倾角", attitudeField(fields, org.geocrew.core.project.Attitudes.DIP_NAMES))
        assertNull(attitudeField(listOf("编号"), org.geocrew.core.project.Attitudes.DIP_NAMES))
        assertEquals(R.string.buffer_unsaved, apparentDipProblem("unsaved"))
        assertEquals(R.string.number_no_field, apparentDipProblem(Workspace.NO_FIELD))
        assertEquals(R.string.apparent_dip_failed, apparentDipProblem(null))
    }

    @Test
    fun aFailedCountByCategorySaysWhy() {
        assertEquals(R.string.clip_unsaved, countByProblem("unsaved"))
        assertEquals(R.string.number_no_field, countByProblem(Workspace.NO_FIELD))
        assertEquals(R.string.count_by_too_many, countByProblem(Workspace.TOO_MANY_VALUES))
        assertEquals(R.string.count_by_nothing, countByProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.count_by_failed, countByProblem(null))
    }

    @Test
    fun aFailedMeanAttitudeSaysWhy() {
        assertEquals(R.string.buffer_unsaved, attitudeMeanProblem("unsaved"))
        assertEquals(R.string.number_no_field, attitudeMeanProblem(Workspace.NO_FIELD))
        assertEquals(R.string.attitude_mean_nothing, attitudeMeanProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.attitude_mean_failed, attitudeMeanProblem(null))
        assertEquals(R.string.attitude_mean_nothing, foldAxisProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.buffer_unsaved, foldAxisProblem("unsaved"))
        assertEquals(R.string.fold_axis_failed, foldAxisProblem(null))
    }

    @Test
    fun aFailedWalkingTimeSaysWhy() {
        assertEquals(R.string.cut_lengths_no_layers, hikeProblem(RasterActions.NOT_LINES))
        assertEquals(R.string.along_too_many, hikeProblem(RasterActions.TOO_MANY_POINTS))
        assertEquals(R.string.contour_not_heights, hikeProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.hike_failed, hikeProblem(null))
    }

    @Test
    fun aFailedClimbAlongLinesSaysWhy() {
        assertEquals(R.string.cut_lengths_no_layers, climbProblem(RasterActions.NOT_LINES))
        assertEquals(R.string.along_too_many, climbProblem(RasterActions.TOO_MANY_POINTS))
        assertEquals(R.string.contour_not_heights, climbProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.climb_failed, climbProblem(null))
    }

    @Test
    fun theFieldToJoinOnIsGuessedAndAFailureSaysWhy() {
        assertEquals("样号", joinFieldFor("样号", StatLayer("化验", listOf("批次", "样号", "品位"))))
        assertEquals("批次", joinFieldFor("点名", StatLayer("化验", listOf("批次", "样号"))))
        assertEquals(null, joinFieldFor("点名", null))
        assertEquals(R.string.clip_unsaved, fieldJoinProblem("unsaved"))
        assertEquals(R.string.join_fields_no_field, fieldJoinProblem(org.geocrew.storage.Workspace.NO_FIELD))
        assertEquals(R.string.join_fields_no_match, fieldJoinProblem(org.geocrew.storage.Workspace.NO_MATCH))
        assertEquals(R.string.join_fields_failed, fieldJoinProblem("other"))
        assertEquals(R.string.clip_unsaved, hubLineProblem("unsaved"))
        assertEquals(R.string.join_fields_no_field, hubLineProblem(org.geocrew.storage.Workspace.NO_FIELD))
        assertEquals(R.string.hub_lines_not_points, hubLineProblem(org.geocrew.storage.Workspace.NOT_POINTS))
        assertEquals(R.string.hub_lines_nothing, hubLineProblem(org.geocrew.storage.Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.hub_lines_failed, hubLineProblem("other"))
        assertEquals(R.string.buffer_unsaved, subsetProblem("unsaved"))
        assertEquals(R.string.subset_nothing, subsetProblem(org.geocrew.storage.Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.subset_failed, subsetProblem(org.geocrew.storage.Workspace.OUT_OF_RANGE))
        assertEquals(R.string.join_fields_no_field, subsetProblem(org.geocrew.storage.Workspace.NO_FIELD))
        assertEquals(10, subsetCount(" 10 "))
        assertEquals(null, subsetCount("0"))
        assertEquals(null, subsetCount("10001"))
        assertEquals(null, subsetCount("一些"))
        assertEquals("方位角", movedBearingField(listOf("点名", "倾向", "方位角", "距离_米")))
        assertEquals("倾向", movedBearingField(listOf("点名", "倾向")), "a dip direction when nothing is called a bearing")
        assertEquals("Bearing", movedBearingField(listOf("name", "Bearing")))
        assertEquals("距离_米", movedDistanceField(listOf("点名", "方位角", "距离_米")))
        assertEquals("distance_m", movedDistanceField(listOf("name", "distance_m")))
        assertEquals(null, movedDistanceField(listOf("点名", "描述")))
        assertEquals(R.string.moved_nothing, bearingPointProblem(org.geocrew.storage.Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.nearest_no_points, bearingPointProblem(org.geocrew.storage.Workspace.NOT_POINTS))
        assertEquals(R.string.bearing_no_field, bearingPointProblem(org.geocrew.storage.Workspace.NO_FIELD))
        assertEquals(R.string.moved_failed, bearingPointProblem("other"))
        assertEquals("斜距", alongDistanceField(listOf("剖面号", "斜距", "岩性")))
        assertEquals("里程_米", alongDistanceField(listOf("剖面号", "里程_米")))
        assertEquals("Chainage", alongDistanceField(listOf("line", "Chainage")))
        assertEquals(null, alongDistanceField(listOf("剖面号", "岩性")))
        assertEquals(R.string.locate_not_lines, locateAlongProblem(org.geocrew.storage.Workspace.NOT_LINES))
        assertEquals(R.string.locate_nothing, locateAlongProblem(org.geocrew.storage.Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.join_fields_no_field, locateAlongProblem(org.geocrew.storage.Workspace.NO_FIELD))
        assertEquals(R.string.locate_failed, locateAlongProblem(null))
        assertEquals(R.string.coordinate_fields_not_points, coordinateFieldsProblems[org.geocrew.storage.Workspace.NOT_POINTS])
        assertEquals(R.string.reproject_unknown, coordinateFieldsProblems[org.geocrew.storage.Workspace.UNKNOWN_CRS])
    }

    @Test
    fun theBearingOfAnAttitudeIsFoundAndItsLengthChecked() {
        assertEquals("走向", bearingField(listOf("点名", "倾向", "走向")))
        assertEquals("Dip Direction", bearingField(listOf("name", "Dip Direction", "dip")))
        assertEquals(null, bearingField(listOf("点名", "描述")))
        assertEquals(50.0, bearingMetres("50"))
        assertEquals(null, bearingMetres("0"))
        assertEquals(null, bearingMetres("200000"))
        assertEquals(R.string.bearing_no_field, bearingProblem(org.geocrew.storage.Workspace.NO_FIELD))
        assertEquals(R.string.clip_unsaved, bearingProblem("unsaved"))
        assertEquals(R.string.bearing_failed, bearingProblem(null))
    }

    @Test
    fun theRasterLayerAndPointsOfAQuickestRouteAreCheckedAndAFailureSaysWhy() {
        assertEquals(R.string.sample_unsaved, routeProblem(RasterActions.UNSAVED))
        assertEquals(R.string.sample_no_points, routeProblem(RasterActions.NOT_POINTS))
        assertEquals(R.string.route_too_few, routeProblem(RasterActions.TOO_FEW_POINTS))
        assertEquals(R.string.route_off_raster, routeProblem(RasterActions.OFF_RASTER))
        assertEquals(R.string.route_too_many, routeProblem(RasterActions.TOO_MANY_PIXELS))
        assertEquals(R.string.route_none, routeProblem(RasterActions.NO_ROUTE))
        assertEquals(R.string.contour_not_heights, routeProblem(RasterActions.NOT_HEIGHTS))
        assertEquals(R.string.route_failed, routeProblem(null))
    }

    @Test
    fun thePowerAndTheLayersOfAnInterpolationAreCheckedAndAFailureSaysWhy() {
        assertEquals(2.0, idwPower("2"))
        assertEquals(0.5, idwPower(" 0.5 "))
        assertNull(idwPower("0.4"))
        assertNull(idwPower("6"))
        assertNull(idwPower("二"))
        assertEquals(R.string.clip_unsaved, idwProblem("unsaved"))
        assertEquals(R.string.number_no_field, idwProblem(Workspace.NO_FIELD))
        assertEquals(R.string.sample_no_points, idwProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.idw_nothing, idwProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.idw_too_many, idwProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.idw_failed, idwProblem(null))
    }

    @Test
    fun theRadiusAndTheLayersOfAKernelDensityAreCheckedAndAFailureSaysWhy() {
        assertEquals(500.0, kernelMetres("500"))
        assertNull(kernelMetres("0.5"))
        assertNull(kernelMetres("100001"))
        assertEquals(R.string.clip_unsaved, kernelProblem("unsaved"))
        assertEquals(R.string.sample_no_points, kernelProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.kernel_nothing, kernelProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.idw_too_many, kernelProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.kernel_failed, kernelProblem(null))
    }

    @Test
    fun theLayersOfAThiessenMeanAreCheckedAndAFailureSaysWhy() {
        assertEquals(R.string.clip_unsaved, thiessenMeanProblem("unsaved"))
        assertEquals(R.string.number_no_field, thiessenMeanProblem(Workspace.NO_FIELD))
        assertEquals(R.string.idw_nothing, thiessenMeanProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.thiessen_mean_too_many, thiessenMeanProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.thiessen_mean_failed, thiessenMeanProblem(null))
    }

    @Test
    fun anAverageNearestNeighbourIsToldInWords() {
        assertEquals(R.string.clip_unsaved, nearestNeighbourProblem("unsaved"))
        assertEquals(R.string.sample_no_points, nearestNeighbourProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.neighbour_too_few, nearestNeighbourProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.neighbour_too_many, nearestNeighbourProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.neighbour_failed, nearestNeighbourProblem(null))
        assertEquals(R.string.neighbour_clustered, neighbourPattern("clustered"))
        assertEquals(R.string.neighbour_dispersed, neighbourPattern("dispersed"))
        assertEquals(R.string.neighbour_random, neighbourPattern("random"))
        val rows = neighbourRows(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"count": 9, "mean_distance_m": 10.0, "expected_m": 3.3333333, "area_m2": 2500000, "ratio": 3.0, "z": 11.48}""",
            ) as kotlinx.serialization.json.JsonObject,
        ).toMap()
        assertEquals("9", rows[R.string.neighbour_count])
        assertEquals("2.5", rows[R.string.neighbour_area], "square kilometres")
        assertEquals("3", rows[R.string.neighbour_ratio])
    }

    @Test
    fun aLineDensityProblemIsToldInWords() {
        assertEquals(R.string.clip_unsaved, lineDensityProblem("unsaved"))
        assertEquals(R.string.sample_no_points, lineDensityProblem(Workspace.NOT_POINTS))
        assertEquals(R.string.line_density_no_lines, lineDensityProblem(Workspace.NOT_LINES))
        assertEquals(R.string.line_density_nothing, lineDensityProblem(Workspace.NOTHING_TO_SIMPLIFY))
        assertEquals(R.string.idw_too_many, lineDensityProblem(Workspace.TOO_MANY_POINTS))
        assertEquals(R.string.line_density_failed, lineDensityProblem(null))
    }
}
