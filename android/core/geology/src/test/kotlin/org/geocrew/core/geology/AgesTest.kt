package org.geocrew.core.geology

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class AgesTest {
    private fun said(text: String) = Ages.of(text)?.let { it.age.code + (it.part ?: "") }

    @Test
    fun codesAndNamesSayTheirAge() {
        val expected = mapOf(
            "J2s" to "J2", "J₂s" to "J2", " K1 " to "K1", "T3x" to "T3", "Q" to "Q", "Qh" to "Q4", "Qhal" to "Q4", "Qp3" to "Q3", "Q4al" to "Q4", "Qal" to "Q", "∈1" to "∈1", "Є" to "∈", "Pt2-3" to "Pt2", "Nh" to "Nh", "Ch" to "Ch",
            "C2b" to "C2", "P" to "P", "J-K" to "J", "Pz2" to "Pz2", "ZnD" to null,
            "侏罗系" to "J", "中侏罗统沙溪庙组" to "J2", "晚侏罗世" to "J3", "侏罗系上统" to "J3", "第四系全新统" to "Q4", "第四系上更新统" to "Q3", "新近系上新统" to "N2", "古近系始新统" to "E2", "早白垩世" to "K1", "全新统" to "Q4", "上更新统" to "Q3", "更新统" to "Q1", "上白垩统" to "K2", "Upper Cretaceous" to "K2", "上石炭统" to "C2", "中新统" to "N1", "上新世" to "N2", "渐新统" to "E3",
            "上第三系" to "N", "下第三系" to "E", "第三系" to "R", "前寒武系" to "An∈", "寒武系" to "∈", "震旦系灯影组" to "Z", "二叠系-三叠系" to "P",
            "Upper Permian" to "P3", "Early Cretaceous" to "K1", "Jurassic sandstone" to "J", "Middle Triassic" to "T2", "Miocene" to "N1", "Precambrian" to "An∈", "Cambrian" to "∈", "Eocene" to "E2", "Paleocene" to "E1", "Archean" to "Ar",
        )
        for ((text, code) in expected) assertEquals(code, said(text), text)
    }

    @Test
    fun whatSaysNoAgeIsNotGuessedAt() {
        for (text in listOf("", " ", "沙溪庙组", "γ52", "Topsoil", "Shale", "Sandstone", "Clay", "灰岩", "PD12", "C12", "K123")) assertNull(Ages.of(text), text)
        assertNull(Ages.of(null))
    }

    @Test
    fun partsAreShadesOfTheirAgeAndTheUsersColourComesFirst() {
        val (lower, middle, upper) = listOf("J1", "J2", "J3").map { Ages.colorOf(it)!! }
        assertEquals(0xff5DAFD6.toInt(), middle)
        assertEquals(middle, Ages.colorOf("侏罗系"))
        fun light(c: Int) = (c shr 16 and 0xff) + (c shr 8 and 0xff) + (c and 0xff)
        assertTrue(light(lower) < light(middle) && light(middle) < light(upper))
        assertEquals(0xff102030.toInt(), Ages.colorOf("J2", mapOf("J" to 0xff102030.toInt())))
        // 0x64 = 100: 18 % less is 82, 0x52.
        assertEquals(0xff525252.toInt(), Ages.colorOf("K1", mapOf("K" to 0xff646464.toInt())))
        assertNull(Ages.colorOf("沙溪庙组"))
    }

    @Test
    fun theLegendRunsFromTheYoungestDown() {
        assertEquals(listOf("Qh", "Qp", "N", "K2", "K1", "J", "P", "Ar", "沙溪庙组"), listOf("沙溪庙组", "J", "K1", "Ar", "Qp", "K2", "P", "Qh", "N").sortedWith(Ages.YOUNGEST_FIRST))
        // Every one is older than those before it, and no two are painted alike.
        assertEquals(Ages.PICKED.map { it.begins }.sorted(), Ages.PICKED.map { it.begins })
        assertEquals(Ages.ALL.size, Ages.ALL.map { it.color }.distinct().size)
        for (a in Ages.ALL) for (t in listOf(a.code, a.zh, a.en)) assertEquals(a.code, Ages.of(t)?.age?.code, t)
    }
}
