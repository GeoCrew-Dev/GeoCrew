package org.geocrew.core.project.maps

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GlyphsTest {
    /** An L of 4 by 5, against distances by scipy's distance_transform_edt, outside less inside, made 255 - 255 (d / 8 + 1/4). */
    @Test
    fun everyPixelSaysHowFarTheOutlineIs() {
        val l = ByteArray(20) { if (it % 4 == 0 || it >= 16) -1 else 0 }
        assertEquals(
            listOf(56,76,90,96,90,76,56,32,5,0,76,101,120,128,120,101,76,49,20,0,90,120,146,159,146,120,90,60,29,5,96,128,159,223,159,128,96,64,49,32,96,128,159,223,159,128,96,90,76,56,96,128,159,223,159,128,128,120,101,76,96,128,159,223,159,159,159,146,120,90,96,128,159,223,223,223,223,159,128,96,90,120,146,159,159,159,159,146,120,90,76,101,120,128,128,128,128,120,101,76,56,76,90,96,96,96,96,90,76,56),
            Glyphs.distances(l, 4, 5).map { it.toInt() and 255 },
        )
        // Half covered is on the outline: three quarters of 255.
        assertEquals(191, Glyphs.distances(byteArrayOf(-128), 1, 1)[3 * 7 + 3].toInt() and 255)
    }

    @Test
    fun aSetIsWrittenAsTheFormatHasIt() {
        val set = Glyphs.encode("F", 0, listOf(Glyphs.Letter(32, ByteArray(0), 0, 0, 0, 0, 6), Glyphs.Letter(65, byteArrayOf(-1), 1, 1, -2, 17, 300)))
        // Worked out by hand from the proto: glyphs { stacks = 1 { name = 1, range = 2, glyphs = 3 { id 1, bitmap 2, width 3, height 4, left 5 and top 6 (zigzag), advance 7 } } }.
        val space = listOf(0x08, 32, 0x18, 0, 0x20, 0, 0x28, 0, 0x30, 53, 0x38, 6)
        val a = listOf(0x08, 65, 0x12, 49) + Glyphs.distances(byteArrayOf(-1), 1, 1).map { it.toInt() and 255 } + listOf(0x18, 1, 0x20, 1, 0x28, 3, 0x30, 19, 0x38, 0xac, 2)
        val stack = listOf(0x0a, 1, 'F'.code, 0x12, 5) + "0-255".map { it.code } + listOf(0x1a, space.size) + space + listOf(0x1a, a.size) + a
        assertEquals(listOf(0x0a, stack.size) + stack, set.map { it.toInt() and 255 })
        assertTrue(Glyphs.encode("F", 0x4e00, emptyList()).isNotEmpty())
    }
}
