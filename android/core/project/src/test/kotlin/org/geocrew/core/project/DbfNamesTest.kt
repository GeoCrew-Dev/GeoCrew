package org.geocrew.core.project

import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DbfNamesTest {
    private val gbk = Charset.forName("GBK")

    @Test
    fun namesAreCutBetweenCharacters() {
        // Three characters of three bytes are 9 of the 10; a fourth would be cut in its middle.
        assertEquals(listOf("开始时", "结束时", "名称", "A1样品"), DbfNames.of(listOf("开始时间", "结束时间", "名称", "A1样品号"), Charsets.UTF_8))
        // Five of two bytes are all 10; after a letter, the fifth would be cut.
        assertEquals(listOf("样品采集人", "A样品采集"), DbfNames.of(listOf("样品采集人员", "A样品采集人"), gbk))
        // 𠮷 is four bytes and two halves: none of it goes when it does not fit.
        assertEquals(listOf("abcdefg"), DbfNames.of(listOf("abcdefg𠮷x"), Charsets.UTF_8))
    }

    @Test
    fun onesThatComeOutAlikeAreNumbered() {
        // The one that fits keeps its name though it comes last; a number takes two bytes, so two characters are left before it.
        assertEquals(listOf("样品_1", "样品_2", "样品编"), DbfNames.of(listOf("样品编号", "样品编码", "样品编"), Charsets.UTF_8))
        // As GDAL does with Latin letters, whatever their case.
        assertEquals(listOf("sample_num", "SAMPLE_N_1"), DbfNames.of(listOf("sample_number", "SAMPLE_NUMBERS"), Charsets.UTF_8))
        val many = DbfNames.of((1..120).map { "样品分析结果$it" }, Charsets.UTF_8)
        assertEquals(120, many.toSet().size)
        assertTrue(DbfNames.fit(many, Charsets.UTF_8))
    }

    @Test
    fun namesThatFitAreLeftAlone() {
        val names = listOf("点名", "描述", "lith", "abcdefghij", "倾向")
        assertTrue(DbfNames.fit(names, Charsets.UTF_8))
        assertEquals(names, DbfNames.of(names, Charsets.UTF_8))
        assertFalse(DbfNames.fit(listOf("样品编号"), Charsets.UTF_8))
        assertTrue(DbfNames.fit(listOf("样品编号"), gbk))
    }
}
