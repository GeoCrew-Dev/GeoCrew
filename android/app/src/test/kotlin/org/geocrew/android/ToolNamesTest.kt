package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.geocrew.core.project.Functions
import org.geocrew.storage.AnalysisActions

// Every analysis tool, each of its parameters and each of their choices has a name in both languages (ADR 0017).
class ToolNamesTest {
    // The names of the app's strings by their resource ids, as R gives them.
    private val names: Map<Int, String> = R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun defined(values: String): Set<String> =
        File("src/main/res/$values").listFiles { f -> f.name.startsWith("strings") }!!
            .flatMap { f -> Regex("""<string name="([^"]+)">""").findAll(f.readText()).map { it.groupValues[1] } }.toSet()

    private val english = defined("values")
    private val chinese = defined("values-zh")

    private fun assertNamed(id: Int?, what: String) {
        val name = assertNotNull(id?.let(names::get), "$what has no name")
        assertTrue(name in english, "$what: $name is not in values/strings.xml")
        assertTrue(name in chinese, "$what: $name is not in values-zh/strings.xml")
    }

    @Test
    fun everyToolItsParametersAndTheirChoicesAreNamed() {
        assertTrue(AnalysisActions.SPECS.isNotEmpty())
        for (spec in AnalysisActions.SPECS) {
            assertNamed(ToolNames.TOOLS[spec.id], spec.id)
            val group = assertNotNull(AnalysisActions.GROUPS[spec.id], "${spec.id} is in no menu group")
            assertTrue(group in AnalysisActions.GROUP_ORDER, "${spec.id}: $group")
            val properties = spec.params["properties"] as JsonObject
            for ((param, schema) in properties) {
                assertNamed(ToolNames.param(spec.id, param), "${spec.id}/$param")
                for (option in (schema as JsonObject)["enum"] as? JsonArray ?: JsonArray(emptyList())) {
                    val value = (option as JsonPrimitive).content
                    assertNamed(ToolNames.option(spec.id, param, value), "${spec.id}/$param/$value")
                }
            }
        }
    }

    /** What a parameter's "x-when" names is there: another parameter of the same tool, and choices it offers. */
    @Test
    fun aParameterThatCountsOnlyAtTimesHangsOnAChoiceThatIsThere() {
        var found = 0
        for (spec in AnalysisActions.SPECS) {
            val properties = spec.params["properties"] as JsonObject
            for ((param, schema) in properties) for ((other, wanted) in (schema as JsonObject)["x-when"] as? JsonObject ?: JsonObject(emptyMap())) {
                val choice = assertNotNull(properties[other] as? JsonObject, "${spec.id}/$param hangs on $other")
                assertTrue((choice["enum"] as JsonArray).containsAll(wanted as JsonArray), "${spec.id}/$param: $wanted of $other")
                assertTrue("default" in choice, "${spec.id}/$other: left out by a model, it counts as its default")
                found++
            }
        }
        assertTrue(found >= 11, "split lines, summarize and point by bearing: $found")
    }

    /** A tool's layer goes by the tool's name in the menu (分析 → 缓冲区 makes 采样点_缓冲区), written once more where no strings are. */
    @Test
    fun aNewLayerGoesByTheToolsNameInTheMenu() {
        val text = listOf("strings", "strings_geology").joinToString("") { File("src/main/res/values-zh/$it.xml").readText() }
        for ((tool, name) in AnalysisActions.CHINESE) {
            val id = names.getValue(ToolNames.TOOLS.getValue(tool))
            assertEquals(Regex("""<string name="$id">([^<]*)</string>""").find(text)!!.groupValues[1], name, tool)
        }
        // All but the one that makes none and the one whose layers go by their values.
        assertEquals(ToolNames.TOOLS.keys - AnalysisActions.FIELD_STATS - AnalysisActions.SPLIT_BY_FIELD, AnalysisActions.CHINESE.keys)
    }

    @Test
    fun everyFigureAToolGivesIsNamed() {
        assertEquals(AnalysisActions.FIGURES.toSet(), ToolNames.FIGURES.keys)
        for (figure in AnalysisActions.FIGURES) assertNamed(ToolNames.FIGURES[figure], figure)
    }

    @Test
    fun everyWayAToolCanFailIsSaidInWords() {
        assertEquals(AnalysisActions.FAILURES.toSet(), ToolNames.FAILURES.keys, "words for each code, and for no code that is not there")
        for (code in AnalysisActions.FAILURES) assertNamed(ToolNames.FAILURES[code], code)
        // The one that names the layer, in both languages.
        val tooWide = names.getValue(ToolNames.FAILURES.getValue(AnalysisActions.TOO_WIDE))
        for (values in listOf("values", "values-zh")) {
            val text = Regex("""<string name="$tooWide">([^<]*)</string>""").find(File("src/main/res/$values/strings.xml").readText())!!.groupValues[1]
            assertTrue("%1\$s" in text, "$values: $text")
        }
    }

    /** The functions of expressions, their groups, and each thing that can be wrong with one. */
    @Test
    fun everyFunctionIsExplained() {
        assertEquals(Functions.ALL.map { it.name }.toSet(), FunctionNames.SAYS.keys)
        for ((name, id) in FunctionNames.SAYS) assertNamed(id, name)
        for (group in Functions.Group.entries) assertNamed(FunctionNames.GROUPS[group], group.name)
        assertEquals(AnalysisActions.EXPRESSION_FAILURES.toSet(), FunctionNames.FAILURES.keys)
    }

    @Test
    fun everyGroupIsNamedAndNoNameIsForAToolThatIsNotThere() {
        for (group in AnalysisActions.GROUP_ORDER) assertNamed(ToolNames.GROUPS[group], group)
        assertEquals(AnalysisActions.SPECS.map { it.id }.toSet(), ToolNames.TOOLS.keys)
    }
}
