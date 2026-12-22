package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Outcome
import org.junit.Test
import org.junit.runner.RunWith

/** Every analysis tool on layers as they come: across the 180th meridian, with no shapes, of one feature, of ten thousand. */
@RunWith(AndroidJUnit4::class)
class AnalysisUglyTest : AnalysisBench("analysis-ugly") {
    // What tool [spec] made: each feature's values and shape, longitudes counted from the layers' west side.
    private fun made(spec: ActionSpec, params: JsonObject = params(spec)): String {
        val o = run(spec.id, params)
        if (o is Outcome.Failed) return "failed: ${o.code} ${o.message}"
        return madeBy(o).joinToString("\n") { layer ->
            val srs = workspace.current!!.layers.single { it.name == layer }.srs!!
            val shapes = Crs.transform(features(layer).map { it["geometry"] as? JsonObject }, srs, "EPSG:4490")
            features(layer).zip(shapes).joinToString("\n") { (f, g) -> "${values(spec, f.getValue("properties").jsonObject)} ${g?.let(::fromWest)}" }
        } + said(o)
    }

    // Its own longitude is a value of a point measured.
    private fun values(spec: ActionSpec, properties: JsonObject): JsonObject =
        if (spec.id != AnalysisActions.MEASURE || (properties["x"] ?: JsonNull) == JsonNull) properties
        else JsonObject(properties + ("x" to (fromWest(JsonArray(listOf(properties.getValue("x"), JsonPrimitive(0)))) as JsonArray)[0]))

    private fun said(o: Outcome) = done(o).let { out -> listOf("figures", "common", "left_out", "why").map { "\n$it ${out[it]}" }.joinToString("") }

    private fun fromWest(e: JsonElement): JsonElement = when {
        e is JsonObject -> JsonObject(e.mapValues { (_, v) -> fromWest(v) })
        e is JsonArray && e.firstOrNull() is JsonPrimitive -> {
            val x = (e[0] as JsonPrimitive).doubleOrNull!! - west
            JsonArray(listOf(JsonPrimitive(if (x < -180) x + 360 else x)) + e.drop(1))
        }
        e is JsonArray -> JsonArray(e.map(::fromWest))
        else -> e
    }

    // The same but for the last digits of its numbers. Lengths and places come of a projection centred elsewhere, so they
    // differ in the rounding.
    private fun alike(a: String, b: String): Boolean {
        val (x, y) = NUMBER.findAll(a).toList() to NUMBER.findAll(b).toList()
        if (NUMBER.replace(a, "#") != NUMBER.replace(b, "#")) return false
        return x.zip(y).all { (p, q) -> (p.value.toDouble() to q.value.toDouble()).let { (m, n) -> abs(m - n) <= 1e-7 + 1e-6 * abs(m) } }
    }

    /**
     * Turned round the Earth's axis, a place is the same place: every tool comes to what it comes to elsewhere on the same
     * parallel, with the layers, and the DEM, lying across the 180th meridian.
     */
    @Test
    fun acrossThe180thMeridianEachToolComesToTheSame() {
        layers("别处")
        for (l in LAYERS) filter(l, FILTER)
        val expected = AnalysisActions.SPECS.associate { it.id to made(it) }
        west = 179.9975
        layers("跨180")
        for (l in LAYERS) filter(l, FILTER)
        val wrong = AnalysisActions.SPECS.filter { !alike(expected.getValue(it.id), made(it)) }
        assertEquals(emptyList(), wrong.map { "${it.id}\n  ${expected[it.id]?.take(700)}\n  ${made(it).take(700)}" })
        assertEquals(emptyList(), expected.filterValues { it.startsWith("failed") }.toList(), "every tool comes to something")
    }

    /**
     * A raster across the 180th meridian counts on past it, or from before it: up to 180.005, or from -180.0035. The layers lie
     * across it too, or all on one side of it, which the raster counts the other way.
     */
    @Test
    fun aRasterMayCountLongitudesPast180OrFromBeforeIt() {
        val tools = AnalysisActions.SPECS.filter { "raster" in it.params.getValue("properties").jsonObject && "layer" in it.params.getValue("properties").jsonObject }
        assertEquals(7, tools.size)
        for ((at, turns) in listOf(179.9975 to -1, 179.99 to -1, -179.999 to 1)) {
            west = at
            demTurns = 0
            layers("同边 $at")
            for (l in LAYERS) filter(l, FILTER)
            val expected = tools.associate { it.id to made(it) }
            assertEquals(emptyList(), expected.filterValues { it.startsWith("failed") }.toList(), "every tool comes to something")
            demTurns = turns
            layers("另一边 $at")
            for (l in LAYERS) filter(l, FILTER)
            val wrong = tools.filter { !alike(expected.getValue(it.id), made(it)) }
            assertEquals(emptyList(), wrong.map { "$at ${it.id}\n  ${expected[it.id]?.take(700)}\n  ${made(it).take(700)}" })
        }
    }

    /** The same with the second layer in metres, by a projection centred on the place, and the first in longitude and latitude; and the other way round. */
    @Test
    fun acrossThe180thMeridianLayersInMetresGoWithThoseInDegrees() {
        val two = AnalysisActions.SPECS.filter { layerKeys(it).size == 2 }
        fun all(name: String): Map<String, String> {
            layers(name)
            for (l in LAYERS) filter(l, FILTER)
            for (l in LAYERS) done(run(AnalysisActions.REPROJECT, """{"layer": "$l", "srs": ${JsonPrimitive(localMetres(west, 30.6))}, "name": "${l}_米"}"""))
            return two.flatMap { spec ->
                val given = params(spec)
                (listOf("layer") to layerKeys(spec).keys - "layer").toList().map { keys ->
                    "${spec.id} $keys" to made(spec, JsonObject(given.mapValues { (k, v) -> if (k in keys) JsonPrimitive("${(v as JsonPrimitive).content}_米") else v }))
                }
            }.toMap()
        }
        val expected = all("别处")
        west = 179.9975
        val got = all("跨180")
        val wrong = expected.keys.filter { !alike(expected.getValue(it), got.getValue(it)) }
        assertEquals(emptyList(), expected.filterValues { it.startsWith("failed") }.toList(), "every tool comes to something")
        assertEquals(emptyList(), wrong.map { "$it\n  ${expected[it]?.take(700)}\n  ${got[it]?.take(700)}" })
    }

    // What tool [spec] fails with; "" when it comes to something.
    private fun failure(spec: ActionSpec): String = (run(spec.id, params(spec)) as? Outcome.Failed)?.code.orEmpty()

    /** The features are there and none has a shape: what is wrong is that, not that the layer is of another kind. Tools that only need values work. */
    @Test
    fun aLayerWithNoShapesIsSaidToHaveNone() {
        val seconds = listOf(POINTS_2, LINES_2, AREAS_2)
        val tools = AnalysisActions.SPECS.filter { it.id !in RESHAPING && "layer" in it.params.getValue("properties").jsonObject }
        for (shape in listOf(null, "[]")) {
            fun hollow(rows: List<Pair<String, String?>>) = rows.map { (values, g) -> values to if (shape == null || "Point" in g.orEmpty()) null else g?.replace(Regex(""""coordinates": .*"""), """"coordinates": []}""") }
            rowsOf = { name, rows -> if (name in seconds) rows else hollow(rows) }
            layers("第一个没有图形 $shape")
            val first = tools.filter { "area" !in layerKeys(it) || it.id == AnalysisActions.UNION }
            assertEquals(emptyList(), first.map { it.id to failure(it) }.filter { (id, code) -> code != if (id in BY_VALUES) "" else AnalysisActions.NOTHING }, "first: $shape")
            rowsOf = { name, rows -> if (name in seconds || name == AREAS) hollow(rows) else rows }
            layers("第二个没有图形 $shape")
            val second = tools.filter { layerKeys(it).size == 2 }
            assertEquals(emptyList(), second.map { it.id to failure(it) }.filter { (id, code) -> code != if (id in BY_VALUES) "" else AnalysisActions.NOTHING }, "second: $shape")
        }
    }

    /** One feature at a time comes to what all of them come to together, where each feature is worked on by itself. */
    @Test
    fun oneFeatureComesToWhatItComesToAmongOthers() {
        layers("一个一个")
        // Those with no shape are kept among others and refused alone: they are left out of both.
        val rows = { text: String -> text.substringBefore("\nfigures").lines().filter { it.isNotEmpty() && !it.endsWith("} null") } }
        for (id in EACH_BY_ITSELF) {
            val spec = AnalysisActions.SPECS.single { it.id == id }
            val layer = (params(spec).getValue("layer") as JsonPrimitive).content
            val all = rows(made(spec))
            val single = (1..8).flatMap { fid ->
                filter(layer, "fid = $fid")
                val text = made(spec)
                if (text.startsWith("failed")) emptyList<String>().also { assertEquals(true, text.substringAfter("failed: ").substringBefore(" ") in NOTHING_OF_IT, "$id $fid $text") } else rows(text)
            }
            done(run(Workspace.LAYER_FILTER, """{"layer": "$layer", "filter": ""}"""))
            assertEquals(all.size, single.size, id)
            assertEquals(emptyList(), all.zip(single).filter { (a, b) -> !alike(a, b) }.map { (a, b) -> "$id\n  $a\n  $b" })
        }
    }

    private companion object {
        // Those that make shapes of a layer's shapes are tested on such layers by themselves.
        val RESHAPING = with(AnalysisActions) {
            setOf(
                SIMPLIFY, SMOOTH, DENSIFY, CENTRES, AREA_TO_LINE, LINE_TO_AREA, POINTS_TO_LINE, VERTICES, SPLIT_LINES, BOUNDS, MOVE, THIESSEN, GRID,
                SINGLE_PARTS, SPLIT_BY_FIELD, EXTRACT, REPROJECT, PARALLEL, CHECK_GEOMETRY, REPAIR_GEOMETRY, FILL_HOLES, DROP_SMALL, DEDUPE,
            )
        }

        // Those that work with values alone, shape or no shape.
        val BY_VALUES = with(AnalysisActions) { setOf(MERGE, FIELD_JOIN, FIELD_STATS, MEASURE, APPARENT_DIP) }

        val EACH_BY_ITSELF = with(AnalysisActions) {
            listOf(
                BUFFER, CLIP, ERASE, INTERSECT, LOCATION_JOIN, FIELD_JOIN, NEAREST, POINTS_ALONG, CHAINAGE, SNAP, CROSSINGS, PUSH, MEASURE,
                SAMPLE, SLOPE, PROFILE, ZONAL, IDW, APPARENT_DIP, RELIEF, CLIMB,
            )
        }

        // Why nothing comes of a feature: it has no shape, there is no such row, no number to go by, or nothing of it is left.
        val NOTHING_OF_IT = with(AnalysisActions) { setOf(NOTHING, FILTERED_OUT, NO_VALUES, "nothing_inside", "nothing_outside") }

        val NUMBER = Regex("""-?\d+(\.\d+)?([eE]-?\d+)?""")
    }
}
