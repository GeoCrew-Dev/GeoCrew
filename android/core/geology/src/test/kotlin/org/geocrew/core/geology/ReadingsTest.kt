package org.geocrew.core.geology

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class ReadingsTest {
    private fun feature(id: Int, properties: String): JsonObject = Json.parseToJsonElement("""{"type":"Feature","id":$id,"geometry":null,"properties":$properties}""").jsonObject

    @Test
    fun whatIsNoDirectionIsLeftOutAndCounted() {
        val read = Readings.of(
            listOf(
                feature(1, """{"倾向":120,"倾角":35,"地层":"D3x"}"""),
                feature(2, """{"倾向":"１３５","倾角":"45。5","地层":" D3x "}"""),
                feature(3, """{"倾向":null,"倾角":0,"地层":null}"""),
                feature(4, """{"倾向":null,"倾角":30}"""),
                feature(5, """{"倾向":400,"倾角":30}"""),
                feature(6, """{"倾向":120,"倾角":95}"""),
                feature(7, """{"倾向":"北东","倾角":"陡"}"""),
                feature(8, """{"倾向":null,"倾角":null}"""),
                feature(9, """{"倾向":" ","倾角":""}"""),
                feature(10, """{"倾向":360,"倾角":10}"""),
            ),
            AngleFields("倾向", "倾角"), null, "地层",
        )
        assertEquals(listOf<Long>(1, 2, 3, 10), read.items.map { it.id })
        assertEquals(listOf("D3x", "D3x", null, null), read.items.map { it.group })
        assertEquals(listOf(120.0, 135.0, null, 0.0), read.items.map { it.plane!!.dipDirection })
        assertEquals(45.5, read.items[1].plane!!.dip)
        assertEquals(4, read.wrong)
        assertEquals(2, read.blank)
    }

    @Test
    fun aStrikeHasItsDipToTheRight() {
        val read = Readings.of(listOf(feature(1, """{"s":300,"d":20}"""), feature(2, """{"s":30,"d":20}"""), feature(3, """{"s":361,"d":20}""")), AngleFields("s", "d", strike = true), null)
        assertEquals(listOf(30.0, 120.0), read.items.map { it.plane!!.dipDirection })
        assertEquals(1, read.wrong)
    }

    @Test
    fun aFeatureMayHaveAPlaneAndALine() {
        val both = """{"dd":120,"dip":35,"t":80,"p":20}"""
        val read = Readings.of(listOf(feature(1, both), feature(2, """{"dd":null,"dip":null,"t":null,"p":90}"""), feature(3, """{"dd":null,"dip":null,"t":null,"p":20}""")), AngleFields("dd", "dip"), AngleFields("t", "p"))
        assertEquals(listOf<Long>(1, 1, 2), read.items.map { it.id })
        assertEquals(1, read.wrong)
        assertEquals(0, read.blank)
        assertNull(read.items[1].plane)
        assertEquals(90.0, read.items[2].line!!.plunge)
    }

    @Test
    fun groupsAreSortedAndTheRarestAreTheRest() {
        assertEquals(listOf("2", "10", "30"), Groups.of(listOf("10", "2", null, "30", "2")))
        assertEquals(listOf("D", "P1", "灰岩"), Groups.of(listOf("灰岩", "P1", "D")))
        val many = (1..10).flatMap { n -> List(n) { "g$n" } }
        assertEquals((3..10).map { "g$it" }.sorted(), Groups.of(many))
        val data = NetData(Readings(many.mapIndexed { i, g -> Reading(i.toLong(), org.geocrew.core.project.Planes.Plane(10.0, 10.0), null, g) }, 0, 0), grouped = true)
        assertEquals(9, data.groups.size)
        assertEquals(-1, data.groups.last().series)
        assertEquals(3, data.groups.last().readings.size)
    }
}
