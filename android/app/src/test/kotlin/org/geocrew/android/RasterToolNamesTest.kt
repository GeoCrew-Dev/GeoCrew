package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.storage.RasterTools

/** Every raster tool, each of its parameters, choices and failures has a name in both languages, as [ToolNamesTest] has it for the analysis tools. */
class RasterToolNamesTest {
    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun strings(values: String): Map<String, String> = File("src/main/res/$values").listFiles { f -> f.name.startsWith("strings") }!!
        .flatMap { f -> Regex("""<string name="([^"]+)">([^<]*)</string>""").findAll(f.readText()).map { it.groupValues[1] to it.groupValues[2] } }.toMap()

    private val english = strings("values")
    private val chinese = strings("values-zh")

    private fun assertNamed(id: Int?, what: String) {
        val name = assertNotNull(id?.let(names::get), "$what has no name")
        assertTrue(name in english && name in chinese, "$what: $name")
    }

    @Test
    fun everyToolItsParametersAndTheirChoicesAreNamed() {
        assertEquals(RasterTools.SPECS.map { it.id }.toSet(), RasterToolNames.TOOLS.keys)
        assertEquals(RasterToolNames.TOOLS.keys, RasterToolNames.ICONS.keys)
        for (spec in RasterTools.SPECS) {
            assertNamed(RasterToolNames.TOOLS[spec.id], spec.id)
            for ((param, schema) in spec.params["properties"] as JsonObject) {
                assertNamed(RasterToolNames.param(spec.id, param), "${spec.id}/$param")
                RasterToolNames.hint(spec.id, param)?.let { assertNamed(it, "${spec.id}/$param's hint") }
                for (option in (schema as JsonObject)["enum"] as? JsonArray ?: JsonArray(emptyList())) {
                    val value = (option as JsonPrimitive).content
                    assertNamed(RasterToolNames.option(param, value), "${spec.id}/$param/$value")
                }
            }
        }
    }

    /** No icon twice, nor one an analysis tool has: a tool is known by it. */
    @Test
    fun eachHasAnIconOfItsOwn() {
        val all = (RasterToolNames.ICONS + TOOL_ICONS).entries.groupBy({ it.value.name }, { it.key }).filterValues { it.size > 1 }
        assertEquals(emptyMap<String, List<String>>(), all)
    }

    /** DEM_坡度图: the raster made goes by the tool's name in the menu, written once more where no strings are. */
    @Test
    fun aNewRasterGoesByTheToolsNameInTheMenu() {
        for ((tool, name) in RasterTools.CHINESE) assertEquals(chinese[names[RasterToolNames.TOOLS.getValue(tool)]], name, tool)
        assertEquals(RasterToolNames.TOOLS.keys, RasterTools.CHINESE.keys)
    }

    @Test
    fun everyWayItCanFailIsSaidInWords() {
        assertEquals(RasterTools.FAILURES.toSet(), RasterToolNames.FAILURES.keys)
        for ((code, id) in RasterToolNames.FAILURES) assertNamed(id, code)
    }
}
