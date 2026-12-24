package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Risk
import org.geocrew.core.edit.Editing
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** What the figures come to as actions say it (ADR 0027), on the untidy layers of [AnalysisBench]. The sums themselves are tested in core:geology. */
@RunWith(AndroidJUnit4::class)
class FigureActionsTest : AnalysisBench("figures") {
    @Before
    fun more() {
        FigureActions(workspace).actions.forEach(registry::register)
        layers("图")
    }

    private fun JsonObject.number(key: String): Double = getValue(key).jsonPrimitive.double

    @Test
    fun aLayersPlanesGiveTheirMeansAndTheirAxis() {
        // 90∠40, 272∠35, 1∠80, 88∠62, 268∠55, 5∠70; two with none.
        val all = done(run(FigureActions.ORIENTATIONS, """{"layer": "$POINTS"}"""))
        assertEquals(2, all.number("empty").toInt())
        assertEquals(6, all.getValue("groups").jsonArray.single().jsonObject.getValue("planes").jsonPrimitive.int)
        // The filter leaves those round a hinge that runs north: their axis is nearly level, north or south.
        filter(POINTS, "\"${KEEP.replace("\"", "\"\"")}\" = '是'")
        val kept = done(run(FigureActions.ORIENTATIONS, """{"layer": "$POINTS"}""")).getValue("groups").jsonArray.single().jsonObject
        assertEquals(4, kept.getValue("planes").jsonPrimitive.int)
        val axis = kept.getValue("fold_axis").jsonObject
        assertTrue(axis.number("plunge") < 3, "$axis")
        assertEquals(0.0, Math.IEEEremainder(axis.number("trend"), 180.0), 3.0)
        val by = done(run(FigureActions.ORIENTATIONS, """{"layer": "$POINTS", "by": "类"}""")).getValue("groups").jsonArray.map { it.jsonObject }
        assertEquals(listOf("乙", "甲"), by.map { it.getValue("value").jsonPrimitive.content }.sorted())
        assertEquals(listOf(2, 2), by.map { it.getValue("planes").jsonPrimitive.int })
    }

    @Test
    fun editsNotSavedCountAndRowsPickedAloneDo() {
        done(run(Editing.START, """{"layer": "$POINTS"}"""))
        done(run(Editing.VALUES, """{"layer": "$POINTS", "fid": 1, "values": {"深度": 1000}}"""))
        val all = done(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "深度"}""")).getValue("field").jsonObject
        assertEquals(1000.0, all.number("max"))
        val two = done(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "深度", "fids": [4, 5]}""")).getValue("field").jsonObject
        assertEquals(9.75, two.number("mean"))
        assertEquals(2, two.getValue("numbers").jsonPrimitive.int)
    }

    @Test
    fun linesAndFieldsGiveTheirDirections() {
        val drawn = done(run(FigureActions.DIRECTIONS, """{"layer": "$LINES", "of": "lines", "by_length": false, "classes": 15}"""))
        assertEquals(1, drawn.getValue("empty").jsonPrimitive.int)
        assertEquals(100.0, drawn.getValue("shares").jsonArray.sumOf { it.jsonObject.number("percent") }, 0.1)
        assertTrue(drawn.number("strength") in 0.0..1.0)
        // Strikes: a dip to 90 strikes 0 (and 180).
        filter(POINTS, "\"倾向\" = 90")
        val strike = done(run(FigureActions.DIRECTIONS, """{"layer": "$POINTS"}"""))
        assertEquals(0.0, strike.number("mean"))
        assertEquals(1.0, strike.number("strength"))
        assertEquals(90.0, done(run(FigureActions.DIRECTIONS, """{"layer": "$POINTS", "of": "dip"}""")).number("mean"))
    }

    @Test
    fun aFieldOfStrikesIsNotTurned() {
        done(run(Workspace.FIELD_ADD, """{"layer": "$POINTS", "name": "节理走向", "type": "real"}"""))
        val fid = features(POINTS).first().getValue("id")
        run(Editing.START, """{"layer": "$POINTS"}""")
        done(run(Editing.VALUES, """{"layer": "$POINTS", "fid": $fid, "values": {"节理走向": 30}}"""))
        fun mean(more: String) = done(run(FigureActions.DIRECTIONS, """{"layer": "$POINTS", "field": "节理走向"$more}""")).number("mean")
        assertEquals(30.0, mean(""))
        assertEquals(120.0, mean(""", "of": "dip""""), "to the right of the strike")
        assertEquals(120.0, mean(""", "strike": false"""), "taken for a dip direction when told so")
    }

    @Test
    fun whatStandsOutIsNamedByItsFeature() {
        val s = done(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "深度"}"""))
        // 5, 0.0001, 900, 12.5, 7, -40, 3: the 900 lies above the mean and two standard deviations (numpy: 126.7857 and 341.3983, 809.58 together).
        assertEquals(809.6, s.getValue("field").jsonObject.number("high_above"), 1e-9)
        assertEquals(1, s.getValue("high").jsonPrimitive.int)
        assertEquals("[3]", s.getValue("high_fids").toString())
        // No logarithm of -40.
        assertEquals(1, done(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "深度", "log": true}""")).getValue("not_positive").jsonPrimitive.int)
        val two = done(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "倾向", "other": "倾角"}"""))
        assertTrue(two.number("correlation") in -1.0..1.0)
    }

    @Test
    fun whatCannotBeDoneIsRefusedForItsReason() {
        assertEquals(AnalysisActions.NO_FIELD, failure(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "没有"}""")))
        assertEquals(AnalysisActions.NO_VALUES, failure(run(FigureActions.NUMBERS, """{"layer": "$POINTS", "field": "类"}""")))
        assertEquals(AnalysisActions.NOT_PICKED, failure(run(FigureActions.ORIENTATIONS, """{"layer": "$LINES"}""")))
        assertEquals(AnalysisActions.NOT_LINES, failure(run(FigureActions.DIRECTIONS, """{"layer": "$POINTS", "of": "lines"}""")))
        assertEquals(AnalysisActions.OUT_OF_RANGE, failure(run(FigureActions.DIRECTIONS, """{"layer": "$POINTS", "classes": 7}""")))
    }

    @Test
    fun theyOnlyLook() {
        assertTrue(FigureActions.SPECS.all { it.risk == Risk.VIEW && it.examples.isNotEmpty() })
        assertEquals(3, FigureActions.SPECS.map { it.id }.distinct().size)
    }
}
