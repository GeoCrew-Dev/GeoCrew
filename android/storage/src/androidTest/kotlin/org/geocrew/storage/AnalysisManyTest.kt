package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Field
import org.geocrew.core.edit.FieldType
import org.junit.Test
import org.junit.runner.RunWith

/** Every analysis tool on layers of ten thousand features. */
@RunWith(AndroidJUnit4::class)
class AnalysisManyTest : AnalysisBench("analysis-many") {
    /** Ten thousand features in each layer, those of a pair lying among each other: every tool comes to an end, or says it is too much, in a time one can wait. */
    @Test
    fun tenThousandFeaturesAreWorkedThrough() {
        done(run(Workspace.CREATE, """{"name": "一万个", "language": "zh"}"""))
        done(run(RasterActions.ADD, """{"path": ${JsonPrimitive(dem().path)}}"""))
        val fields = listOf(Field("点名", FieldType.STRING), Field("名称", FieldType.STRING), Field("类", FieldType.STRING)) +
            listOf("深度", "倾向", "倾角").map { Field(it, FieldType.REAL) }
        // A hundred by a hundred, each moved off its corner by some of a step that never comes to the same twice in a row.
        fun many(name: String, type: String, off: Double, shape: (x: Double, y: Double) -> String) {
            val rows = (0 until 10_000).map { i ->
                val x = 0.0002 + (i % 100 + (i * 37 % 101) / 250.0 + off) * 0.000048
                val y = 0.0002 + (i / 100 + (i * 53 % 103) / 250.0 + off) * 0.000048
                val values = """{"点名": "D$i", "名称": "N$i", "类": "${"甲乙丙丁"[i % 4]}", "深度": ${i * 7919 % 1009}, "倾向": ${if (i % 2 == 0) 80 + i % 20 else 260 + i % 20}, "倾角": ${30 + i % 30}}"""
                Json.parseToJsonElement(shape(x, y)).jsonObject to Json.parseToJsonElement(values).jsonObject
            }
            assertEquals(name, importRows(workspace.current!!, type, "EPSG:4490", fields, rows, name).name)
        }
        val s = 0.00003
        for ((k, name) in listOf(POINTS, POINTS_2).withIndex()) many(name, "POINT", k * 0.3) { x, y -> point(x, y) }
        for ((k, name) in listOf(LINES, LINES_2).withIndex()) many(name, "LINESTRING", k * 0.3) { x, y -> if (k == 0) line(x, y, x + 2 * s, y + s, x + 3 * s, y) else line(x, y + s, x + s, y - s) }
        for ((k, name) in listOf(AREAS, AREAS_2, UNTIDY).withIndex()) many(name, "POLYGON", k * 0.3) { x, y -> area(square(x, y, s), square(x + s / 4, y + s / 4, s / 3)) }
        // Each point is a corner of an area of its own and the areas hardly overlap, so what is worked on one by one stays ten
        // thousand; a merge has both layers, points every 70 m on lines of some 7 m are their two ends, a route goes between each
        // point and the next. What makes more than a layer may have, or calculates with more than it can in a while, says so.
        val whole = AnalysisActions.SPECS.map { it.id }.filter { it !in AnalysisUglyTest.RESHAPING && it != AnalysisActions.CONTOUR }.associateWith { "[10000]" }
        val expected = with(AnalysisActions) {
            whole + mapOf(
                ERASE to "nothing_outside", UNION to TOO_MANY, MERGE to "[20000]", FIELD_STATS to "[]", POINTS_ALONG to "[20000]", CHAINAGE to TOO_SHORT,
                CROSSINGS to TOO_MANY, ELLIPSE to "[1, 1]", PROFILE to TOO_MANY, CLIMB to TOO_MANY, IDW to TOO_MANY, ROUTE to "[9999]",
                ATTITUDE_MEAN to "[1]", FOLD_AXIS to "[1]", OUTCROP to TOO_MANY, PLANE_THROUGH to "[1]",
            )
        }
        val slow = ArrayList<String>()
        val got = expected.keys.associateWith { id ->
            val spec = AnalysisActions.SPECS.single { it.id == id }
            val from = System.nanoTime()
            val o = run(id, params(spec))
            val seconds = (System.nanoTime() - from) / 1_000_000_000
            // On a computer each takes seconds; clipping took minutes.
            if (seconds > 90) slow += "$id $seconds s"
            if (o is Outcome.Failed) o.code else madeBy(o).map { workspace.current!!.count(it) }.toString()
        }
        assertEquals(expected, got)
        assertEquals(emptyList(), slow)
    }

    /** Lines and areas of thousands of corners, as contours and geological maps have them, with points all over them. */
    @Test
    fun linesAndAreasOfManyCornersAreWorkedThrough() {
        done(run(Workspace.CREATE, """{"name": "折点多", "language": "zh"}"""))
        val fields = listOf(Field("名称", FieldType.STRING))
        fun many(name: String, type: String, n: Int, shape: (Int) -> String) {
            val rows = (0 until n).map { i -> Json.parseToJsonElement(shape(i)).jsonObject to mapOf("名称" to JsonPrimitive("N$i")) }
            assertEquals(name, importRows(workspace.current!!, type, "EPSG:4490", fields, rows, name).name)
        }
        // A ring that wavers in and out, off the grid.
        fun wavy(x: Double, y: Double, r: Double, n: Int): String = ring(
            *DoubleArray(2 * (n + 1)) { k ->
                val a = 2 * Math.PI * (k / 2 % n) / n
                val reach = r * (1 + 0.1 * Math.sin(37 * a) + 0.01 * Math.sin(900 * a))
                if (k % 2 == 0) x + reach * Math.cos(a) else y + reach * Math.sin(a)
            },
        )
        many(POINTS, "POINT", 3000) { i -> point(0.0002 + (i * 37 % 1009) / 1009.0 * 0.0046, 0.0002 + (i * 53 % 1013) / 1013.0 * 0.0046) }
        // Contours round one top, and others round one a little to the side: each crosses its neighbours only.
        many(LINES, "LINESTRING", 60) { i -> """{"type": "LineString", "coordinates": ${wavy(0.0025, 0.0025, 0.0003 + i * 0.00003, 1000)}}""" }
        many(LINES_2, "LINESTRING", 60) { i -> """{"type": "LineString", "coordinates": ${wavy(0.00251, 0.0025, 0.0003 + i * 0.00003, 1000)}}""" }
        many(AREAS, "POLYGON", 3) { i -> area(wavy(0.0014 + i * 0.0011, 0.0025, 0.0009, 10_000), wavy(0.0014 + i * 0.0011, 0.0025, 0.0003, 3000)) }
        fun made(id: String, params: String): List<kotlinx.serialization.json.JsonObject> {
            val from = System.nanoTime()
            val o = run(id, """{$params}""")
            val seconds = (System.nanoTime() - from) / 1_000_000_000
            assertTrue(seconds < 60, "$id took $seconds s; every segment against every other, it is minutes")
            return features(madeBy(o).single())
        }
        val byAreas = """"layer": "$POINTS", "area": "$AREAS""""
        // Four tools that each look which points lie in the areas say the same.
        val inside = made(AnalysisActions.CLIP, byAreas).size
        val outside = made(AnalysisActions.ERASE, byAreas).size
        assertTrue(inside > 500 && outside > 500, "$inside in, $outside out")
        assertEquals(3000, inside + outside)
        assertEquals(inside, made(AnalysisActions.LOCATION_JOIN, "$byAreas, \"matched_only\": true").size)
        val both = made(AnalysisActions.INTERSECT, byAreas).size
        assertTrue(both > inside, "the areas overlap: $both")
        assertEquals(both, made(AnalysisActions.SUMMARIZE, "$byAreas, \"how\": \"area\"").sumOf { value(it, "count")!!.toInt() })

        assertEquals(3000, made(AnalysisActions.SNAP, """"layer": "$POINTS", "other": "$LINES"""").size)
        val meet = made(AnalysisActions.CROSSINGS, """"layer": "$LINES", "other": "$LINES_2"""")
        assertTrue(meet.size > 100, "${meet.size}")
        assertTrue(made(AnalysisActions.LINE_LENGTH, """"layer": "$LINES", "area": "$AREAS"""").all { value(it, "line_m")!!.toDouble() > 1000 })
    }
}
