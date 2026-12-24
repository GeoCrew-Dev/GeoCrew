package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayersToldTest {
    @Test
    fun tellsNamesAndFieldsAsFarAsTheyFit() {
        assertEquals("", LayersTold.of(emptyList()))
        assertEquals("Layers:\n- 露头 (POINT): 岩性 string, 倾角 real\n- 表", LayersTold.of(listOf(LayerTold("露头", "POINT", listOf("岩性 string", "倾角 real")), LayerTold("表", null, emptyList()))))
        val many = List(300) { LayerTold("layer $it", "POINT", List(it % 7) { f -> "field $f string" }) }
        val told = LayersTold.of(many)
        assertTrue(told.length <= LayersTold.MOST, "${told.length}")
        // Every layer is told or counted among the rest.
        assertEquals(300, told.lines().count { it.startsWith("- ") } + told.lines().last().removePrefix("and ").removeSuffix(" more").toInt())
    }
}
