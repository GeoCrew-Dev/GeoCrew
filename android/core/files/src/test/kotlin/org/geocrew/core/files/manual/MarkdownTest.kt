package org.geocrew.core.files.manual

import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownTest {
    private fun blocks(text: String) = Markdown.blocks(text.trimIndent())

    @Test
    fun readsTheBlocksOfAPage() {
        val page = blocks(
            """
            # 2. 工程

            > 状态：实验，还没
            > 核对。

            第一行，
            第二行。

            - 点
              - 里面的点
            1. 先做这个，
               再接着
            12. 最后

            ---
            ![主页](pic/home.png)
            """,
        )
        assertEquals(
            listOf(
                Block.Heading(1, listOf(Span("2. 工程"))),
                Block.Quote(listOf(Span("状态：实验，还没核对。"))),
                Block.Paragraph(listOf(Span("第一行，第二行。"))),
                Block.Item(0, null, listOf(Span("点"))),
                Block.Item(1, null, listOf(Span("里面的点"))),
                Block.Item(0, "1", listOf(Span("先做这个，再接着"))),
                Block.Item(0, "12", listOf(Span("最后"))),
                Block.Picture("pic/home.png", listOf(Span("主页"))),
            ),
            page,
        )
    }

    @Test
    fun joinsLinesOfEnglishWithASpace() {
        assertEquals(listOf(Block.Paragraph(listOf(Span("one two")))), blocks("one\ntwo"))
    }

    @Test
    fun readsWordsThatLookDifferent() {
        assertEquals(
            listOf(Span("点"), Span("「定点」", bold = true), Span("，存成 "), Span("a**b.gpkg", code = true), Span("，见"), Span("第 1 章", link = "01-安装.md"), Span("。")),
            Markdown.spans("点**「定点」**，存成 `a**b.gpkg`，见[第 1 章](01-安装.md)。"),
        )
    }

    @Test
    fun keepsMarksThatHaveNoPartner() {
        for (words in listOf("2 ** 3", "一个 ` 号", "[没有地址]", "a [b", "3 * 4 * 5")) assertEquals(words, Markdown.spans(words).plain())
        assertEquals("*a|b", Markdown.spans("""\*a\|b""").plain())
    }

    @Test
    fun readsATable() {
        val table = blocks(
            """
            | 名字 | 是什么 |
            |---|:---:|
            | `工程名.gpkg` | 数据 |
            | 只有一格 |
            | `a|b` | 多一格 | 多的 |
            后面的话
            """,
        )
        val t = table.first() as Block.Table
        assertEquals(listOf("名字", "是什么"), t.header.map { it.plain() })
        assertEquals(listOf(listOf("工程名.gpkg", "数据"), listOf("只有一格", ""), listOf("a|b", "多一格")), t.rows.map { r -> r.map { it.plain() } })
        assertEquals("后面的话", table[1].spans.plain())
    }

    @Test
    fun leavesCommentsOut() {
        assertEquals(listOf(Block.Paragraph(listOf(Span("前"))), Block.Paragraph(listOf(Span("后")))), blocks("前\n\n<!-- 截图：\n两行 -->\n\n后"))
    }
}
