package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Outcome
import org.junit.Test
import org.junit.runner.RunWith

/** What the analysis tools call the layers and fields they add: in the phone's language (ADR 0017). */
@RunWith(AndroidJUnit4::class)
class AnalysisNamesTest : AnalysisBench("analysis-names") {
    private fun <T> speaking(locale: Locale, block: () -> T): T {
        val before = Locale.getDefault()
        Locale.setDefault(locale)
        try {
            return block()
        } finally {
            Locale.setDefault(before)
        }
    }

    private fun fieldsOf(layer: String): List<String> =
        done(run(Workspace.LAYER_INFO, """{"layer": "$layer"}""")).getValue("fields").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }

    // What the form of [spec] holds as it opens where a name goes: it sends that as if the user had typed it.
    private fun typed(spec: ActionSpec): Map<String, JsonElement> = spec.params.getValue("properties").jsonObject.mapNotNull { (key, p) ->
        p.jsonObject.takeIf { it["type"] == JsonPrimitive("string") && "enum" !in it && "x-crs" !in it }?.get("default")?.let { key to it }
    }.toMap()

    // The new layers of every tool run with no name given, by the tool's id, each with the fields no layer it was given had.
    private fun made(): Map<String, Map<String, List<String>>> {
        layers("名字")
        for (l in LAYERS) filter(l, FILTER) // with a filter on every one of the tools has something to make
        val given = LAYERS.flatMap(::fieldsOf).toSet()
        return AnalysisActions.SPECS.associate { spec ->
            val o = run(spec.id, JsonObject(typed(spec) + params(spec) - "name"))
            assertTrue(o is Outcome.Done, "${spec.id}: $o")
            // One joined from another layer goes by that layer's name and its own.
            spec.id to madeBy(o).associateWith { layer -> fieldsOf(layer).filter { f -> f !in given && LAYERS.none { f.startsWith("${it}_") } } }
        }
    }

    /** In Chinese no new name holds a Latin letter, but for the X and Y that people write so. */
    @Test
    fun inChineseEveryNameAToolAddsIsChinese() = speaking(Locale.SIMPLIFIED_CHINESE) {
        val made = made()
        for ((tool, layers) in made) for ((layer, fields) in layers) {
            for (name in fields - setOf("X", "Y") + layer) assertTrue(name.none { it in 'a'..'z' || it in 'A'..'Z' }, "$tool: $name")
        }
        fun fields(tool: String) = made.getValue(tool).values.flatten()
        assertEquals(listOf("编号", "高程"), fields(AnalysisActions.CONTOUR), "GDAL's own number too")
        assertEquals(listOf("行", "列"), fields(AnalysisActions.GRID))
        assertEquals(listOf("X", "Y"), fields(AnalysisActions.MEASURE))
        assertEquals(listOf("点, 一_缓冲区"), made.getValue(AnalysisActions.BUFFER).keys.toList())
        assertEquals(listOf("点, 一_标准差椭圆", "点, 一_标准差椭圆_中心"), made.getValue(AnalysisActions.ELLIPSE).keys.toList())
        // One layer for each value goes by the layer and the value.
        assertEquals(listOf("点, 一_甲", "点, 一_乙"), made.getValue(AnalysisActions.SPLIT_BY_FIELD).keys.toList())
        // The sides are said in words too.
        val beside = made.getValue(AnalysisActions.PARALLEL).entries.single()
        assertEquals(setOf<String?>("左", "右"), features(beside.key).map { it.getValue("properties").jsonObject[beside.value.single()]?.jsonPrimitive?.contentOrNull }.toSet())
    }

    /** In any other language they are English. */
    @Test
    fun inAnyOtherLanguageTheyAreEnglish() = speaking(Locale.FRANCE) {
        val made = made()
        for ((tool, layers) in made) for (name in layers.values.flatten()) {
            // The values' field a tool names by the field it works on keeps that name in it.
            assertTrue(name.replace("深度", "").replace(DEM, "").all { it.code < 128 }, "$tool: $name")
        }
        assertEquals(listOf("ID", "elevation"), made.getValue(AnalysisActions.CONTOUR).values.single())
        assertEquals(listOf("点, 一_buffer"), made.getValue(AnalysisActions.BUFFER).keys.toList())
    }
}
