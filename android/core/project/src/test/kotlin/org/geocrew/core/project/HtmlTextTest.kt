package org.geocrew.core.project

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test

class HtmlTextTest {
    private fun same(text: String) = assertEquals(text, HtmlText.plain(text))

    /** What is no page stays to the letter: signs, entities, spaces and line breaks. */
    @Test
    fun textWithoutTagsIsLeftAlone() {
        for (s in listOf("", "灰岩，块状\n  产状 135∠45", "品位 <0.5", "Au<0.05 且 Ag>3", "a<b>c", "若 x<b and c>d 则", "A &amp; B", "<0.5 g/t>", "<断层> 见照片", "<unknown>x</unknown>")) same(s)
    }

    @Test
    fun aTableIsALineForEachRow() {
        // As ArcGIS writes it: a page with a style, a table in a table.
        val arc = """<html xmlns:fo="http://www.w3.org/1999/XSL/Format"><head><META http-equiv="Content-Type" content="text/html"><style>td {color: red}</style></head>
            <body style="margin:0px"><table border="1"><tr style="font-weight:bold"><td>D012</td></tr><tr><td>
            <table><tr><td>岩性</td><td>灰岩 &amp; 页岩</td></tr><tr bgcolor="#D4E4F3"><td>品位</td><td>&lt;0.5</td></tr><tr><td>备注</td><td></td></tr></table></td></tr></table></body></html>"""
        assertEquals("D012\n岩性：灰岩 & 页岩\n品位：<0.5\n备注：", HtmlText.plain(arc))
        // As 奥维 does: cells and rows never closed, a colon already there.
        assertEquals("经度： 114.5\n纬度： 30.5", HtmlText.plain("<table><tr><td>经度：<td>114.5<tr><td>纬度：<td>30.5"))
        assertEquals("Rock: limestone\nNo | Dip | Strike", HtmlText.plain("<TABLE><TR><TH>Rock</TH><TD>limestone</TD></TR><tr><td>No</td><td>Dip</td><td>Strike</td></tr></TABLE>"))
    }

    @Test
    fun linesAndPicturesAndLinks() {
        assertEquals("第一行\n第二行\n\n第三段", HtmlText.plain("<p>第一行<br/>第二行</p><br><p>第三段</p>".replace("</p><br>", "<br><br></p>")))
        // As Google Earth puts a photo in: the file's comes along by itself, one on the web keeps its address.
        assertEquals("露头照片", HtmlText.plain("""<img style="max-width:500px;" src="files/a b.jpg">露头照片"""))
        assertEquals("露头\nhttps://example.org/1.jpg?a=1&b=2", HtmlText.plain("露头<img src='https://example.org/1.jpg?a=1&amp;b=2'/>"))
        assertEquals("见 报告 (https://example.org/r)，https://example.org/x", HtmlText.plain("""见 <a href="https://example.org/r">报告</a>，<a href="https://example.org/x">https://example.org/x</a>"""))
        assertEquals("· 灰岩\n· 页岩", HtmlText.plain("<ul><li>灰岩</li><li>页岩</li></ul>"))
        // A picture alone among lines typed as lines: they stay lines.
        assertEquals("岩性：灰岩\n产状：135∠45", HtmlText.plain("岩性：灰岩\n产状：135∠45\n<img src=\"files/1.jpg\"/>"))
        assertEquals("宽 ≈ 3 m²，10°", HtmlText.plain("<b>宽</b>&nbsp;≈ 3 m&sup2;，10&#176;"))
    }

    /** Tags cut off, never closed, closed twice, or with a quote missing lose none of the words. */
    @Test
    fun brokenPagesKeepTheirWords() {
        assertEquals("灰岩\n品位 <0.5", HtmlText.plain("<div>灰岩<br>品位 <0.5</div></div></table>"))
        assertEquals("灰岩", HtmlText.plain("灰岩<br><img src=\"files/abc"))
        assertEquals("灰岩\n页岩", HtmlText.plain("<p class=\"x>灰岩</p><p>页岩"))
        assertEquals("a < b", HtmlText.plain("<p>a &lt; b &bogus;".removeSuffix(" &bogus;")))
        assertEquals("&bogus; &#xD800;", HtmlText.plain("<p>&bogus; &#xD800;</p>"))
        // Made to be slow: gone through once.
        val start = System.nanoTime()
        for (s in listOf("<p x=\"", "<table><td>", "<b ", "<style>", "<!--", "<", "&")) HtmlText.plain("<br>" + s.repeat(100_000))
        assertTrue(System.nanoTime() - start < 10_000_000_000, "slow")
    }
}
