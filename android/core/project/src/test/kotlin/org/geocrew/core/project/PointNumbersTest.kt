package org.geocrew.core.project

import kotlin.test.Test
import kotlin.test.assertEquals

class PointNumbersTest {
    @Test
    fun countsOnFromTheHighest() {
        assertEquals("D001", PointNumbers.next(emptyList()))
        assertEquals("D004", PointNumbers.next(listOf("D001", "D003", null, "D002")))
        assertEquals("D0013", PointNumbers.next(listOf("D0012", "D007")), "keeps the widest numbers' width")
        assertEquals("D1000", PointNumbers.next(listOf("D999")))
        assertEquals("D002", PointNumbers.next(listOf("D001", "d005", "D1a", "XD9", "补D7")), "only the prefix and digits count")
        assertEquals("P.002", PointNumbers.next(listOf("P.001", "PX003"), prefix = "P."))
    }

    @Test
    fun theNextNumberGoesOnTheLastOnesWay() {
        assertEquals("YP001", PointNumbers.following(emptyList(), "YP"))
        assertEquals("YP001", PointNumbers.following(listOf(null, "", "灰岩样"), "YP"), "none ends in digits")
        assertEquals("24TY-010", PointNumbers.following(listOf("YP001", "24TY-008", "24TY-009"), "YP"), "the last one's way, not the first's")
        assertEquals("24TY-012", PointNumbers.following(listOf("24TY-011", "24TY-002"), "YP"), "never one that is there")
        assertEquals("S1-10", PointNumbers.following(listOf("S1-9", null, "空"), "YP"), "as wide as the last one's")
        assertEquals("4", PointNumbers.following(listOf("3"), "YP"))
        assertEquals("泉 008", PointNumbers.following(listOf(" 泉 007 "), "YP"))
        // Longer than a number holds: the first digits are part of what stands before.
        assertEquals("20261224093015123457", PointNumbers.following(listOf("20261224093015123456"), "YP"))
    }
}
