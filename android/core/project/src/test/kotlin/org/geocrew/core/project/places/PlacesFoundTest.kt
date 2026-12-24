package org.geocrew.core.project.places

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlacesFoundTest {
    private val said = mapOf('华' to "huá", '山' to "shān", '重' to "zhòng", '庆' to "qìng", '绿' to "lǜ", '水' to "shuǐ", '村' to "cūn", '市' to "shì", '西' to "xī", '安' to "ān", '国' to "guó", '道' to "dào", '小' to "xiǎo")
    private val pinyin = Pinyin(said::get)

    private fun read(bytes: ByteArray) = ArrayList<PlaceName>().also { all -> assertEquals(PlaceFiles.read(ByteArrayInputStream(bytes), all::add), all.size) }

    private fun index(vararg places: PlaceName) = ByteArrayOutputStream().also { out -> places.forEach { PlaceIndex.write(out, it, pinyin) } }.toByteArray()

    private fun find(index: ByteArray, text: String, near: Pair<Double, Double>? = null, most: Int = 10) = PlaceIndex.find(listOf(ByteArrayInputStream(index)), text, near, most)

    @Test
    fun `a table says in its first line what is where, and may be Excel's`() {
        val text = "序号,标准名称,地名类别,经度(°),纬度(°),别名\r\n1,\"华山, 西峰\",山峰,110.08,34.48,太华山、西岳\r\n2,,村,110,34,\n3,无处,村,,34,\n4,天外,村,1100,34,\n5,\"带\"\"引号\"\"的\n两行\",村,109.5,34.5"
        val wanted = listOf(PlaceName("华山, 西峰", 110.08, 34.48, "山峰", listOf("太华山", "西岳")), PlaceName("带\"引号\"的\n两行", 109.5, 34.5, "村"))
        assertEquals(wanted, read(text.toByteArray()))
        assertEquals(wanted, read(("\uFEFF" + text).toByteArray()))
        assertEquals(wanted, read(text.toByteArray(Charset.forName("GB18030"))))
        assertEquals(listOf(PlaceName("A", 1.5, 2.5)), read("Name;Lat;Lon\nA;2.5;1.5".toByteArray()))
    }

    @Test
    fun `a file without places says what it lacks`() {
        fun wrong(text: String) = assertFailsWith<PlaceFiles.Unusable> { read(text.toByteArray()) }.wrong
        assertEquals(PlaceFiles.Wrong.NO_NAME, wrong("a,b\n1,2"))
        assertEquals(PlaceFiles.Wrong.NO_NAME, wrong(""))
        assertEquals(PlaceFiles.Wrong.NO_PLACE, wrong("名称,X坐标\n华山,1"))
        assertEquals(PlaceFiles.Wrong.NOTHING, wrong("名称,x,y\n华山,36543210.5,3801234.2"))
    }

    @Test
    fun `GeoNames' table is known by its columns, and gives the Chinese name first`() {
        fun row(id: Int, name: String, others: String, lat: Double, lon: Double) = listOf(id, name, name, others, lat, lon, "T", "MT", "CN", "", "26", "", "", "", 0, "", 2154, "Asia/Shanghai", "2016-01-01").joinToString("\t")
        val found = read((row(1, "Hua Shan", "Hua \"Shan,ホワシャン,华山,西岳", 34.4833, 110.0833) + "\n" + row(2, "Ankang", "", 32.68, 109.02)).toByteArray())
        assertEquals(PlaceName("华山", 110.0833, 34.4833, "MT", listOf("Hua Shan", "Hua \"Shan", "ホワシャン", "西岳")), found[0])
        assertEquals(PlaceName("Ankang", 109.02, 32.68, "MT"), found[1])
    }

    @Test
    fun `names are typed by their first letters or whole, with either reading of those that have two`() {
        assertEquals(listOf("hs", "huashan"), pinyin.of("华山"))
        assertEquals(listOf("zqs", "cqs", "zhongqingshi"), pinyin.of("重庆市"))
        assertEquals(listOf("lsc", "lvshuicun"), pinyin.of("绿水村"))
        assertEquals(listOf("g108gd", "g108guodao"), pinyin.of("G108 国道"))
        assertEquals(emptyList(), pinyin.of("Ankang"))
        // One the phone cannot read is left out, and many with two readings do not grow without end.
        assertEquals(listOf("s", "shan"), pinyin.of("㐀山"))
        assertTrue(pinyin.of("重".repeat(30)).size <= 9)
    }

    @Test
    fun `the name itself comes first, then those that begin so, the nearest first`() {
        val index = index(
            PlaceName("小华山", 110.0, 34.0), PlaceName("华山村", 120.0, 30.0), PlaceName("华山", 110.08, 34.48, "山峰", listOf("Hua Shan", "西岳")),
            PlaceName("华山村", 109.0, 34.0, "村"), PlaceName("西安", 108.9, 34.2), PlaceName("a|b\tc", 1.0, 2.0),
        )
        val here = 108.0 to 34.0
        assertEquals(listOf("华山" to 110.08, "华山村" to 109.0, "华山村" to 120.0, "小华山" to 110.0), find(index, "华山", here).map { it.place.name to it.place.longitude })
        assertEquals(listOf(0, 1, 1, 2), find(index, "HS", here).map { it.fit })
        assertEquals(listOf("华山"), find(index, "hua shan").filter { it.fit == 1 }.map { it.place.name }.take(1))
        assertEquals("华山", find(index, "西岳").single().place.name)
        assertEquals(PlaceName("a b c", 1.0, 2.0), find(index, "B").single().place)
        assertEquals(listOf("华山"), find(index, "huashan", here, most = 1).map { it.place.name })
        assertEquals(emptyList(), find(index, "泰山"))
        assertEquals(emptyList(), find(index, " , "))
        // What is after the names is not looked through.
        assertEquals(emptyList(), find(index, "110.08"))
    }

    @Test
    fun `coordinates are known however they are pasted`() {
        val here = listOf(110.08 to 34.48)
        for (text in listOf("110.08, 34.48", "34.48,110.08", " 110.08 34.48 ", "34.48N 110.08E", "(110.08，34.48)", "东经110.08° 北纬34.48°", "北纬34.48°东经110.08°", "E110.08 N34.48")) assertEquals(here, PlaceTyped.read(text), text)
        val (x, y) = PlaceTyped.read("110°4′48″E, 34°28′48″N").single()
        assertEquals(110.08, x, 1e-9)
        assertEquals(34.48, y, 1e-9)
        // Nothing tells: both.
        assertEquals(listOf(10.0 to 20.0, 20.0 to 10.0), PlaceTyped.read("10,20"))
        for (text in listOf("", "华山", "110.08", "1,2,3", "200,100", "K12+300")) assertEquals(emptyList(), PlaceTyped.read(text), text)
        for (text in listOf("36500123, 3378123", "500123.4 3378123.5", "X=3378123，Y=36500123")) assertTrue(PlaceTyped.plane(text), text)
        for (text in listOf("110.08, 34.48", "华山", "13800138000", "1,2,3", "ZK12000 12000")) assertFalse(PlaceTyped.plane(text), text)
    }

    @Test
    fun `half a million places are looked through at once`() {
        val out = ByteArrayOutputStream()
        repeat(500_000) { PlaceIndex.write(out, PlaceName(if (it == 499_999) "绿水" else "西安村$it", 108.0 + it * 1e-6, 34.0), pinyin) }
        val index = out.toByteArray()
        val began = System.nanoTime()
        assertEquals(listOf("绿水"), find(index, "ls").map { it.place.name })
        assertEquals(20, find(index, "村", 108.0 to 34.0, most = 20).size)
        assertTrue(System.nanoTime() - began < 10_000_000_000L)
        // Another letter typed: the search for the one before ends.
        assertEquals(emptyList(), PlaceIndex.find(listOf(ByteArrayInputStream(index)), "ls", null, 5) { false })
    }
}
