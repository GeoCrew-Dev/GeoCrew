package org.geocrew.core.project

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.geocrew.core.project.Shapes.Xy
import org.junit.Test

class DxfTest {
    @Test
    fun layerNamesLoseWhatDxfRefusesAndStayApart() {
        assertEquals(
            listOf("一队A1", "一队A1 2", "layer", "0 2", "a", "A 2", "layer 2", "断层 (推测)"),
            Dxf.layerNames(listOf("一队/A1", "一队:A1", "?*|", "0", "a", "A", "\n", " 断层 (推测) ")),
        )
        val long = Dxf.layerNames(listOf("长".repeat(300), "长".repeat(299)))
        assertTrue(long.all { it.length <= 255 } && long.toSet().size == 2)
    }

    @Test
    fun theNamesHaveALayerOfTheirOwnBesideEach() {
        assertEquals(
            listOf("一队A1", "0 2", "一队A1_名称") to listOf("一队A1_名称 2", "0_名称", "一队A1_名称_名称"),
            Dxf.namesWithTexts(listOf("一队/A1", "0", "一队A1_名称"), "_名称"),
            "one called so already keeps its name",
        )
        val (own, texts) = Dxf.namesWithTexts(listOf("长".repeat(300)), "_名称")
        assertTrue(texts.single().endsWith("_名称") && texts.single().length <= 255 && own.single() != texts.single())
        assertEquals("_名称", Dxf.namesWithTexts(listOf("?*"), "_名称").second.single())
    }

    @Test
    fun theTextIsAsHighAsSuitsTheDrawingWhateverOnePointDoes() {
        // Points every 100 m over 3 km by 1 km: 3000 / 150 = 20 m.
        val grid = (0..30).flatMap { i -> (0..10).map { j -> Xy(500_000 + 100.0 * i, 3_300_000 + 100.0 * j) } }
        assertEquals(20.0, Dxf.textHeight(grid))
        assertEquals(20.0, Dxf.textHeight(grid + Xy(0.0, 0.0)), "one gone astray, 3000 km off, changes nothing")
        // In degrees: 0.03 / 150 = 0.0002.
        assertEquals(0.0002, Dxf.textHeight(grid.map { Xy(114 + (it.x - 500_000) / 1e5, 30 + (it.y - 3_300_000) / 1e5) }), 1e-12)
        assertEquals(1.0, Dxf.textHeight(listOf(Xy(0.0, 0.0), Xy(0.0, 150.0))), "two points: both count")
        assertEquals(2.5, Dxf.textHeight(listOf(Xy(5.0, 5.0))))
        assertEquals(2.5, Dxf.textHeight(List(9) { Xy(5.0, 5.0) }), "all in one place")
        assertEquals(2.5, Dxf.textHeight(emptyList()))
        assertEquals(2.5, Dxf.textHeight(listOf(Xy(Double.NaN, 1.0), Xy(Double.NaN, 1.0))))
        // 9.9 / 150 = 0.066, nearest to 0.05; 1200 / 150 = 8, to 10.
        assertEquals(0.05, Dxf.textHeight(listOf(Xy(0.0, 0.0), Xy(9.9, 0.0))), 1e-12)
        assertEquals(10.0, Dxf.textHeight(listOf(Xy(0.0, 0.0), Xy(1200.0, 0.0))), 1e-12)
    }

    @Test
    fun aNameIsOneLineAndItsBracesAndSlashesShow() {
        assertEquals("ZK1\\\\2 \\{a\\}", Dxf.text(" ZK1\\2\n\t{a} "))
        assertEquals("J3^ 2 a^ ", Dxf.text("J3^2 a^"), "a caret makes another character of the next, unless a space follows it")
        assertEquals("", Dxf.text(" \n"))
        assertEquals(100, Dxf.text("长".repeat(400)).length)
    }

    // As GDAL writes it, cut down: two layers, the first with two features and a text, the second with one of a colour that is none of CAD's.
    private fun written(layers: Int): String = buildString {
        fun pairs(vararg p: Any) = p.toList().chunked(2).forEach { (code, value) -> append("%3d\n".format(code)).append(value).append('\n') }
        pairs(0, "SECTION", 2, "HEADER", 9, "\$ACADVER", 1, "AC1018", 9, "\$DWGCODEPAGE", 3, "ANSI_1252", 9, "\$MENU", 1, ".", 0, "ENDSEC")
        pairs(0, "SECTION", 2, "TABLES", 0, "TABLE", 2, "LAYER", 5, "2", 70, "1", 0, "LAYER", 5, "10", 2, "0", 70, "0", 62, "7", 6, "Continuous")
        for (i in 0 until layers) pairs(0, "LAYER", 5, "2000$i", 2, Dxf.layerMark(i), 70, "0", 62, "7", 6, "Continuous")
        pairs(0, "ENDTAB", 0, "ENDSEC", 0, "SECTION", 2, "ENTITIES")
        pairs(0, "POINT", 5, "30000", 8, Dxf.layerMark(0), 62, "30", 420, "16746496", 100, "AcDbPoint", 10, "1", 20, "2.5")
        pairs(0, "MTEXT", 5, "30001", 8, Dxf.layerMark(0), 100, "AcDbMText", 40, "3", 1, Dxf.textMark(0), 7, "AutoTextStyle-1")
        pairs(0, "MTEXT", 5, "30002", 8, Dxf.layerMark(0), 100, "AcDbMText", 40, "3", 1, Dxf.textMark(1))
        // A hatch has a 2 of its own, and may have a colour in its pattern's place: only the entity's is dropped.
        pairs(0, "HATCH", 5, "30003", 8, Dxf.layerMark(1), 62, "142", 440, "33554534", 100, "AcDbHatch", 2, "SOLID")
        pairs(0, "ENDSEC", 0, "EOF")
    }

    private fun finished(source: String, layers: List<Dxf.Layer>, texts: List<String>): ByteArray =
        ByteArrayOutputStream().also { Dxf.finish({ source.reader().buffered() }, it, layers, texts) }.toByteArray()

    @Test
    fun theRealNamesTextsAndColoursGoInInGbk() {
        // é is not in GBK, nor 𠮷 in a DXF at all.
        val layers = listOf(Dxf.Layer("野外点", "#ff8800"), Dxf.Layer("Édouard 面", "#1177aa80"))
        val bytes = finished(written(2), layers, listOf("露头A1", "𠮷Ω"))
        val lines = String(bytes, Charset.forName("GBK")).lines()
        val pairs = lines.dropLast(1).chunked(2).map { (code, value) -> code.trim().toInt() to value }
        assertEquals("ANSI_936", pairs[pairs.indexOf(9 to "\$DWGCODEPAGE") + 1].second)
        assertEquals("AC1018", pairs[pairs.indexOf(9 to "\$ACADVER") + 1].second)
        fun record(from: Int) = pairs.drop(from + 1).takeWhile { it.first != 0 }
        val table = pairs.indices.filter { pairs[it] == 0 to "LAYER" }.map(::record)
        assertEquals(listOf("0", "野外点", "\\U+00C9douard 面"), table.map { r -> r.first { it.first == 2 }.second })
        assertEquals(listOf("7", "30", "142"), table.map { r -> r.single { it.first == 62 }.second }, "the nearest of CAD's own")
        assertEquals(listOf(null, "${0xff8800}", "${0x1177aa}"), table.map { r -> r.firstOrNull { it.first == 420 }?.second }, "and the colour itself")
        val entities = pairs.drop(pairs.indexOf(2 to "ENTITIES"))
        assertFalse(entities.any { it.first == 62 || it.first == 420 }, "a feature takes its layer's")
        assertEquals(listOf("野外点", "野外点", "野外点", "\\U+00C9douard 面"), entities.filter { it.first == 8 }.map { it.second })
        assertEquals(listOf("露头A1", "?Ω"), entities.filter { it.first == 1 }.map { it.second })
        assertTrue((2 to "SOLID") in entities && (440 to "33554534") in entities && (20 to "2.5") in entities)
        assertEquals(0 to "EOF", pairs.last())
    }

    @Test
    fun aLayerWithNothingInItKeepsWhite() {
        val text = String(finished(written(3), List(3) { Dxf.Layer("L$it", "#00ff00") }, listOf("a", "b")), Charsets.US_ASCII)
        assertTrue("  2\nL2\n 70\n0\n 62\n7\n420\n65280\n" in text, text)
        // An alignment stand-in that is no layer's is left as it is.
        assertTrue(Dxf.layerMark(9) in String(finished(written(0) + "  8\n${Dxf.layerMark(9)}\n", emptyList(), emptyList()), Charsets.US_ASCII))
    }
}
