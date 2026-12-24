package org.geocrew.core.files.manual

/** Words that look alike: [bold], set as [code], or leading somewhere ([link], as written). */
data class Span(val text: String, val bold: Boolean = false, val code: Boolean = false, val link: String? = null)

/** A block of a page, as the user manual (manual/) is written. */
sealed interface Block {
    val spans: List<Span>

    data class Heading(val level: Int, override val spans: List<Span>) : Block

    data class Paragraph(override val spans: List<Span>) : Block

    /** An item of a list, [depth] from 0; [number] is what stands before it, null for a dot. */
    data class Item(val depth: Int, val number: String?, override val spans: List<Span>) : Block

    data class Quote(override val spans: List<Span>) : Block

    /** A table: its first row names the columns. Every row has as many cells as [header]. */
    data class Table(val header: List<List<Span>>, val rows: List<List<List<Span>>>) : Block {
        override val spans get() = (listOf(header) + rows).flatten().flatMap { it + Span(" ") }
    }

    /** A picture at [path], beside the page; [spans] says what it shows. */
    data class Picture(val path: String, override val spans: List<Span>) : Block
}

/** What [spans] say, without how they look. */
fun List<Span>.plain(): String = joinToString("") { it.text }

/**
 * The Markdown the user manual is written in: headings, paragraphs, lists in lists, tables, quotes, pictures, bold, code
 * and links. Comments (`<!-- … -->`) are left out. What it does not know it keeps as text: nothing written is lost.
 */
object Markdown {
    private val HEADING = Regex("""(#{1,6})\s+(.*?)\s*#*""")
    private val ITEM = Regex("""(\s*)(?:[-*+]|(\d+)[.)])\s+(.*)""")
    private val RULE = Regex("""\s*([-*_])(\s*\1){2,}\s*""")
    private val COLUMNS = Regex("""\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*""")
    private val PICTURE = Regex("""\s*!\[([^]]*)]\(([^)\s]+)\)\s*""")

    fun blocks(text: String): List<Block> {
        val lines = COMMENT.replace(text.replace("\r\n", "\n"), "").split('\n')
        val blocks = ArrayList<Block>()
        // The lines of the block being read, and what makes a block of them.
        var open: Pair<StringBuilder, (List<Span>) -> Block>? = null
        fun close() {
            open?.let { (words, make) -> blocks += make(spans(words.toString())) }
            open = null
        }
        fun begin(words: String, make: (List<Span>) -> Block) {
            close()
            open = StringBuilder(words.trim()) to make
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val heading = HEADING.matchEntire(line)
            val item = ITEM.matchEntire(line)
            val picture = PICTURE.matchEntire(line)
            when {
                line.isBlank() -> close()
                heading != null -> begin(heading.groupValues[2]) { Block.Heading(heading.groupValues[1].length, it) }.also { close() }
                RULE.matches(line) -> close()
                picture != null -> {
                    close()
                    blocks += Block.Picture(picture.groupValues[2], spans(picture.groupValues[1]))
                }
                line.trimStart().startsWith("|") && i + 1 < lines.size && COLUMNS.matches(lines[i + 1]) && '-' in lines[i + 1] -> {
                    close()
                    val header = cells(line)
                    i += 2
                    val rows = ArrayList<List<List<Span>>>()
                    while (i < lines.size && lines[i].trimStart().startsWith("|")) {
                        val row = cells(lines[i])
                        rows += List(header.size) { c -> row.getOrNull(c).orEmpty() }
                        i++
                    }
                    blocks += Block.Table(header, rows)
                    continue
                }
                item != null -> {
                    val (space, number, words) = item.destructured
                    begin(words) { Block.Item(space.replace("\t", "    ").length / 2, number.ifEmpty { null }, it) }
                }
                line.trimStart().startsWith(">") -> {
                    val words = line.trimStart().removePrefix(">").trim()
                    if (open != null && i > 0 && lines[i - 1].trimStart().startsWith(">")) open!!.first.join(words) else begin(words) { Block.Quote(it) }
                }
                open != null -> open!!.first.join(line.trim())
                else -> begin(line) { Block.Paragraph(it) }
            }
            i++
        }
        close()
        return blocks
    }

    // A line break inside a paragraph is a space between words, and nothing between Chinese characters.
    private fun StringBuilder.join(words: String) {
        if (isNotEmpty() && words.isNotEmpty() && !(last().code > 0x2E80 && words.first().code > 0x2E80)) append(' ')
        append(words)
    }

    private fun cells(line: String): List<List<Span>> {
        val row = line.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
        val cells = ArrayList<String>()
        val cell = StringBuilder()
        var code = false
        var i = 0
        while (i < row.length) {
            val c = row[i]
            when {
                c == '\\' && row.getOrNull(i + 1) == '|' -> { cell.append('|'); i++ }
                c == '|' && !code -> { cells += cell.toString(); cell.clear() }
                else -> { if (c == '`') code = !code; cell.append(c) }
            }
            i++
        }
        cells += cell.toString()
        return cells.map { spans(it.trim()) }
    }

    /** The spans of one block's words. A mark with no partner stands for itself. */
    internal fun spans(words: String): List<Span> {
        val out = ArrayList<Span>()
        val plain = StringBuilder()
        var bold = false
        fun flush() {
            if (plain.isNotEmpty()) out += Span(plain.toString(), bold)
            plain.clear()
        }
        var i = 0
        while (i < words.length) {
            val c = words[i]
            if (c == '\\' && i + 1 < words.length && words[i + 1] in ESCAPED) {
                plain.append(words[i + 1])
                i += 2
                continue
            }
            if (c == '`') {
                val end = words.indexOf('`', i + 1)
                if (end > 0) {
                    flush()
                    out += Span(words.substring(i + 1, end), bold, code = true)
                    i = end + 1
                    continue
                }
            }
            if (words.startsWith("**", i) && (bold || words.indexOf("**", i + 2) > 0)) {
                flush()
                bold = !bold
                i += 2
                continue
            }
            if (c == '[') {
                val close = words.indexOf("](", i)
                val end = if (close > 0) words.indexOf(')', close) else -1
                if (end > 0 && words.indexOf('[', i + 1).let { it < 0 || it > close }) {
                    flush()
                    out += Span(words.substring(i + 1, close), bold, link = words.substring(close + 2, end))
                    i = end + 1
                    continue
                }
            }
            plain.append(c)
            i++
        }
        flush()
        return out
    }

    private val COMMENT = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    private const val ESCAPED = "\\`*_{}[]()#+-.!|<>"
}
