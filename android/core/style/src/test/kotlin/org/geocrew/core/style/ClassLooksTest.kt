package org.geocrew.core.style

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// What each class is drawn in, against protocol/testdata/styles/class-looks.json, shared with the web console (ADR 0006).
class ClassLooksTest {
    // protocol/testdata, found from wherever the tests run in the repository.
    private val cases: JsonArray = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }.map { File(it, "protocol/testdata/styles/class-looks.json") }.first { it.isFile }
        .let { Json.parseToJsonElement(it.readText()).jsonObject.getValue("cases").jsonArray }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    @Test
    fun eachIsDrawnAsTheSharedCasesSay() {
        for (case in cases.map { it.jsonObject }) {
            val name = case.text("name")!!
            val style = styleOf(JsonObject(mapOf("style" to case.getValue("style"))), StyleColor(0xFF000000.toInt()))
            val label = case.getValue("label").jsonObject
            assertEquals(label.text("halo"), style.labelHalo?.let(::colorHex), name)
            assertEquals(label.getValue("offset").jsonArray.map { it.jsonPrimitive.float }, style.labelOffset.toList(), name)
            assertEquals(label.text("expr"), style.labelExpr, name)
            for (row in case.getValue("rows").jsonArray.map { it.jsonObject }) {
                val d = style.drawnFor(row.getValue("properties").jsonObject, (row["rule"] as? JsonPrimitive)?.intOrNull)
                val about = "$name: ${row["properties"]}"
                assertEquals(row.text("color"), colorHex(d.color), about)
                assertEquals(row.getValue("size").jsonPrimitive.float to row.getValue("width").jsonPrimitive.float, d.size to d.width, about)
                assertEquals(listOf(row.text("shape"), row.text("line"), row.text("stroke"), row.text("pattern")), listOf(d.shape.key, d.line.key, d.stroke?.let(::colorHex), d.pattern), about)
            }
            // Written and read again, it is drawn the same.
            assertEquals(style, styleOf(JsonObject(mapOf("style" to style.json())), StyleColor(0xFF000000.toInt())), name)
        }
    }
}
