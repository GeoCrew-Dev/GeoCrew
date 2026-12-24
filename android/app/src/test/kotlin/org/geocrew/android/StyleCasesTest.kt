package org.geocrew.android

import androidx.compose.ui.graphics.Color
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// How layers are drawn, against the cases protocol/testdata/styles shares with the web console (ADR 0006).
class StyleCasesTest {
    // protocol/testdata, found from wherever the tests run in the repository.
    private val testdata: File = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .map { File(it, "protocol/testdata") }.first { it.isDirectory }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    // #rrggbb, or #rrggbbaa when it is not opaque.
    private fun hex(color: Color) = colorHex(color)

    @Test
    fun layersAreDrawnAsTheSharedCasesSay() {
        val cases = Json.parseToJsonElement(File(testdata, "styles/looks.json").readText()).jsonObject.getValue("cases").jsonArray
        for (case in cases.map { it.jsonObject }) {
            val name = case.text("name")
            val style = styleOf(JsonObject(mapOf("style" to case.getValue("style"))), layerColor(case.getValue("made").jsonPrimitive.int))
            val fields = case.getValue("fields").jsonArray.map { f -> FormField(f.jsonObject.text("name")!!, f.jsonObject.text("type")!!) }
            val layer = case.getValue("layer").jsonObject
            assertEquals(layer.getValue("fill").jsonPrimitive.float, style.fill, name)
            assertEquals(layer.text("shape"), style.shape.key, name)
            assertEquals(layer.getValue("zoom").jsonPrimitive.int, style.zoom, name)
            assertEquals(layer.getValue("label_size").jsonPrimitive.float, style.labelSize, name)
            assertEquals(layer.text("label_color"), hex(style.labelColor), name)
            assertEquals(layer.getValue("label_zoom").jsonPrimitive.int, MapLabels.zoomClass(style.labelZoom), name)
            val label = labelField(style, fields.map { it.name })
            val attitude = if (style.attitude) attitudeFields(fields) else null
            for (row in case.getValue("rows").jsonArray.map { it.jsonObject }) {
                val properties = row.getValue("properties").jsonObject
                val rule = (row["rule"] as? JsonPrimitive)?.intOrNull
                val about = "$name: $properties"
                assertEquals(row.text("color"), hex(style.colorFor(properties, rule)), about)
                assertEquals(style.colorFor(properties, rule).let(::mapColor), style.mapColorFor(properties, rule), about)
                assertEquals(row.getValue("size").jsonPrimitive.float, style.sizeFor(properties, rule), about)
                assertEquals(row.getValue("width").jsonPrimitive.float, style.widthFor(properties, rule), about)
                assertEquals(row.text("label"), label?.let { properties.text(it) }?.let(MapLabels::shown), about)
                val shown = attitude?.let { MapLabels.attitudeOf(properties, it.dipDirection.name, it.dip.name) }
                assertEquals((row["attitude"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> p !is JsonNull }?.int }, shown?.toList(), about)
            }
        }
    }
}
