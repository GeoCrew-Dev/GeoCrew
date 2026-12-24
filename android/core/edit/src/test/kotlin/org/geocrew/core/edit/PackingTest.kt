package org.geocrew.core.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

class PackingTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun plain(fid: Long, geometry: String?, properties: String) = Feature(fid, geometry?.let(::json), json(properties))

    // As the map it stands for, whichever is asked about the other, with values that are awkward to keep once.
    @Test
    fun packedFeaturesReadAsTheyWere() {
        val all = listOf(
            plain(1, """{"type":"Point","coordinates":[108.76,34.01]}""", """{"点名":"D001","倾角":12,"编号":"12","铜":null,"备注":"\"雨后\"\n再看"}"""),
            plain(2, """{"type":"Point","coordinates":[108.77,34.02,812.5]}""", """{"点名":"D002","倾角":12.0,"编号":"12","铜":0.5,"备注":null}"""),
            plain(3, null, """{"点名":"D003","倾角":12,"编号":"012","铜":0.5,"备注":"${"长".repeat(100)}"}"""),
            // Other fields, none, and the same ones in another order.
            plain(4, """{"type":"MultiPoint","coordinates":[[1.5,2.5],[3.5,4.5]]}""", """{"倾角":12,"点名":"D004"}"""),
            plain(5, """{"type":"GeometryCollection","geometries":[{"type":"Point","coordinates":[1.5,2.5]}]}""", "{}"),
            plain(6, """{"type":"Point","coordinates":[]}""", """{"倾角":true,"点名":"true"}"""),
        )
        val packer = Packer()
        val packed = all.map(packer::pack)
        assertEquals(all, packed)
        assertEquals(packed, all)
        assertEquals(all.map { it.hashCode() }, packed.map { it.hashCode() })
        assertEquals(all.map { "${it.geometry} ${it.properties}" }, packed.map { "${it.geometry} ${it.properties}" })
        assertEquals(JsonNull, packed[0].properties["铜"])
        assertNull(packed[0].properties["没有"])
        assertEquals(setOf("点名", "倾角", "编号", "铜", "备注"), packed[2].properties.keys)
        assertNotEquals(packed[0].properties, packed[1].properties)
        // A change makes it a map again, with the rest as it was.
        val changed = JsonObject(packed[0].properties + ("铜" to JsonPrimitive(1)))
        assertEquals("""{"点名":"D001","倾角":12,"编号":"12","铜":1,"备注":"\"雨后\"\n再看"}""", changed.toString())
    }

    @Test
    fun whatComesAgainIsKeptOnce() {
        val packer = Packer()
        val (a, b) = List(2) { packer.pack(plain(it.toLong(), null, """{"岩性":"灰岩","倾角":35,"编号":"35"}""")).properties }
        assertSame(a["岩性"], b["岩性"])
        assertSame(a["倾角"], b["倾角"])
        // The text 35 is not the number, though both are written so.
        assertEquals(JsonPrimitive("35"), b["编号"])
        assertEquals(JsonPrimitive(35), b["倾角"])
    }

    // 12 would come back as 12.0, and be taken for a change.
    @Test
    fun aPositionIsPackedOnlyWhenItReadsTheVerySame() {
        for (text in listOf("[108.76,34.01]", "[500000,3765000.5]", "[1e-7,0.1]", "[1.0E-7,0.1]", "[108.760,34.01]", "[1,null]", "[\"1.5\",2.5]", "[1.5]", "[1.5,2.5,3.5,4.5,5.5]")) {
            val point = json("""{"type":"Point","coordinates":$text}""")
            assertEquals(point.toString(), shape(point).toString())
            assertEquals(point, shape(point))
        }
        assertEquals("""{"type":"Point","coordinates":[12.0,-3.5]}""", pointOf(doubleArrayOf(12.0, -3.5)).toString())
        assertEquals(json("""{"type":"Point","coordinates":[12.0,-3.5]}""").getValue("coordinates").jsonArray, pointOf(doubleArrayOf(12.0, -3.5)).getValue("coordinates"))
    }
}
