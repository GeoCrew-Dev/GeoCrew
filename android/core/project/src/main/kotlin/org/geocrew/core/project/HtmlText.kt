package org.geocrew.core.project

/**
 * What a balloon of Google Earth, 奥维 or ArcGIS says, as text a form can
 * show: KMLs keep a placemark's description as a piece of a web page, most
 * often a table of its values. A table's row is a line, "name: value" where
 * it has two cells; what breaks a line in the page breaks one here; pictures
 * and styles go, but for the address of a picture or a link on the web, which
 * nothing else keeps. The page need not be a proper one: a tag cut off, or
 * never closed, loses none of the words.
 */
object HtmlText {
    /** [text] without its tags, or as it is, to the letter, when it has none: "品位 <0.5" has none. */
    fun plain(text: String): String {
        if ('<' !in text) return text
        val tags = tags(text)
        if (!isPage(tags)) return text
        // Without a tag that breaks a line, the line breaks there are were meant.
        val page = Page(folds = tags.any { it.name in BREAKS || it.name in CELLS })
        // The ends of what is left out whole, by name, each taken once.
        val ends = tags.filter { it.closes && it.name in HIDDEN }.groupBy { it.name }.mapValues { ArrayDeque(it.value) }
        var at = 0
        for (tag in tags) {
            if (tag.start < at) continue // in what was left out
            page.text(entities(text.substring(at, tag.start)))
            at = tag.end
            if (tag.name in HIDDEN && !tag.closes) {
                val left = ends[tag.name]
                while (left?.firstOrNull()?.let { it.start < at } == true) left.removeFirst()
                left?.removeFirstOrNull()?.let { at = it.end }
            } else {
                page.tag(tag, if (tag.closes || tag.name != "a" && tag.name != "img") null else address(text.substring(tag.start, tag.end)))
            }
        }
        page.text(entities(text.substring(at)))
        return page.done()
    }

    private class Tag(val name: String, val closes: Boolean, val start: Int, val end: Int)

    // A letter between < and > may be a sum's: "a<b>c" is no page until something else says so.
    private fun isPage(tags: List<Tag>): Boolean {
        if (tags.any { it.name.length > 1 || it.name == "p" }) return true
        val opened = HashSet<String>()
        return tags.any { if (it.closes) it.name in opened else { opened += it.name; false } }
    }

    private fun tags(text: String): List<Tag> {
        val found = ArrayList<Tag>()
        // From where on there is no more of a quote: a text of nothing but open ones is gone through once.
        val none = HashMap<Char, Int>()
        val lastComment = text.lastIndexOf("-->")
        var i = text.indexOf('<')
        while (i >= 0) {
            var next = i + 1
            if (text.startsWith("<!--", i)) {
                if (i + 4 <= lastComment) text.indexOf("-->", i + 4).takeIf { it >= 0 }?.let { next = it + 3; found += Tag("comment", false, i, next) }
            } else {
                val closes = next < text.length && text[next] == '/'
                val from = if (closes || next < text.length && text[next] in "!?") next + 1 else next
                var to = from
                while (to < text.length && to - from <= LONGEST && (text[to] in 'a'..'z' || text[to] in 'A'..'Z' || text[to] in '0'..'9')) to++
                val name = text.substring(from, to).lowercase()
                if (name in KNOWN && (to == text.length || text[to] in "> \t\r\n/")) {
                    end(text, to, none)?.takeIf { name.length > 1 || attributes(text.substring(to, it)) }?.let { next = it; found += Tag(name, closes, i, next) }
                }
            }
            i = text.indexOf('<', next)
        }
        return found
    }

    // Where the tag ends whose name ends at [from]: past its >, or where it is cut off, by the end or by the next one.
    private fun end(text: String, from: Int, none: HashMap<Char, Int>): Int? {
        var i = from
        while (i < text.length) {
            val c = text[i]
            if (c == '>') return i + 1
            if (c == '<') return i
            if ((c == '"' || c == '\'') && i > from && text.substring(maxOf(from, i - 3), i).trimEnd().endsWith('=') && i < (none[c] ?: Int.MAX_VALUE)) {
                val close = text.indexOf(c, i + 1)
                if (close < 0) none[c] = i else i = close
            }
            i++
        }
        return i
    }

    // Whether [rest], after the name of a tag of one letter, is what a tag has there: nothing, or name="value", rather than " and c>".
    private fun attributes(rest: String): Boolean = rest.trim(' ', '\t', '\r', '\n', '/', '>').let { it.isEmpty() || '=' in it } && (rest.endsWith('>'))

    // The address on the web that a link or a picture is of; null for one in the KMZ, or none.
    private fun address(tag: String): String? = ADDRESS.find(tag)?.let { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() } }?.let(::entities)?.trim()?.takeIf { it.length <= 2000 }

    private fun entities(text: String): String = if ('&' !in text) text else ENTITY.replace(text) { m ->
        val name = m.groupValues[1]
        val code = when {
            name.startsWith("#x", ignoreCase = true) -> name.drop(2).toIntOrNull(16)
            name.startsWith("#") -> name.drop(1).toIntOrNull()
            else -> return@replace NAMED[name] ?: NAMED[name.lowercase()] ?: m.value
        }
        if (code == null || code == 0 || !Character.isValidCodePoint(code) || code in 0xD800..0xDFFF) m.value else if (code == 0xA0) " " else String(Character.toChars(code))
    }

    // Text as it comes out: [folds] when line breaks and runs of spaces in the page mean one space.
    private class Lines(private val folds: Boolean) {
        val out = StringBuilder()

        fun text(s: String) {
            if (!folds) {
                out.append(s)
                return
            }
            for (c in s) if (!c.isWhitespace()) out.append(c) else if (out.isNotEmpty() && !out.last().isWhitespace()) out.append(' ')
        }

        fun line() {
            while (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
            if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
        }

        fun done(): String = out.lines().joinToString("\n") { it.trim() }.trim().replace(BLANK, "\n\n")
    }

    // A table being read: the cells of its row so far, and the one that is open.
    private class Table(val rows: Lines) {
        val cells = ArrayList<Lines>()
        var cell: Lines? = null
    }

    private class Page(private val folds: Boolean) {
        private val body = Lines(folds)
        private val tables = ArrayList<Table>()
        private var link: Pair<String, Int>? = null

        private val to: Lines get() = tables.lastOrNull()?.let { it.cell ?: it.rows } ?: body

        fun text(s: String) = to.text(s)

        fun tag(tag: Tag, address: String?) {
            when (tag.name) {
                "table" -> if (!tag.closes) {
                    if (tables.size < DEEPEST) tables += Table(Lines(folds))
                } else {
                    endTable()
                }
                "tr" -> tables.lastOrNull()?.let(::endRow) ?: to.line()
                "td", "th" -> tables.lastOrNull()?.let { t ->
                    t.cell = if (tag.closes) null else Lines(folds).also { t.cells += it }
                } ?: text(" ")
                "br" -> if (folds) {
                    // Two of them leave a line empty.
                    to.out.let { while (it.isNotEmpty() && it.last() == ' ') it.setLength(it.length - 1); if (it.isNotEmpty()) it.append('\n') }
                }
                "li" -> {
                    to.line()
                    if (!tag.closes) to.text("· ")
                }
                "a" -> if (tag.closes) endLink() else address?.let { link = it to to.out.length }
                "img" -> address?.let {
                    to.line()
                    to.text(it)
                    to.line()
                }
                in BREAKS -> to.line()
            }
        }

        // A link's address after its words, unless they are the address.
        private fun endLink() {
            val (address, from) = link ?: return
            link = null
            val words = to.out.substring(minOf(from, to.out.length)).trim()
            if (address !in words) to.text(if (words.isEmpty()) address else " ($address)")
        }

        private fun endRow(table: Table) {
            val cells = table.cells.map { it.done() }.filterIndexed { i, s -> s.isNotEmpty() || i == 1 && table.cells.size == 2 }
            table.cells.clear()
            table.cell = null
            if (cells.all { it.isEmpty() }) return
            table.rows.line()
            table.rows.out.append(
                when {
                    cells.any { '\n' in it } -> cells.filter { it.isNotEmpty() }.joinToString("\n")
                    cells.size == 2 -> named(cells[0], cells[1])
                    else -> cells.joinToString(" | ")
                },
            )
            table.rows.line()
        }

        private fun named(name: String, value: String): String = when {
            name.isEmpty() -> value
            name.last() in ":：=" -> "$name $value".trimEnd()
            (name + value).any { it in '\u4e00'..'\u9fff' } -> "$name：$value"
            else -> "$name: $value".trimEnd()
        }

        private fun endTable() {
            val table = tables.lastOrNull() ?: return
            endRow(table)
            tables.removeAt(tables.lastIndex)
            to.line()
            to.out.append(table.rows.done())
            to.line()
        }

        fun done(): String {
            while (tables.isNotEmpty()) endTable()
            endLink()
            return body.done()
        }
    }

    private const val LONGEST = 12
    private const val DEEPEST = 20
    private val HIDDEN = setOf("style", "script", "title", "head")
    private val CELLS = setOf("table", "tr", "td", "th")
    private val BREAKS = setOf("br", "p", "div", "li", "ul", "ol", "hr", "h1", "h2", "h3", "h4", "h5", "h6", "dl", "dt", "dd", "pre", "blockquote", "center", "caption", "body")
    private val KNOWN = HIDDEN + CELLS + BREAKS + setOf(
        "html", "doctype", "xml", "meta", "link", "tbody", "thead", "tfoot", "col", "colgroup", "font", "span", "b", "i", "u", "s", "a", "img", "em", "strong", "small", "big", "sub", "sup", "code",
        "object", "embed", "iframe", "video", "audio", "source", "section", "article", "label", "input", "button", "form", "nobr", "marquee", "param",
    )
    private val BLANK = Regex("\n{3,}")
    private val ADDRESS = Regex("""\b(?:href|src)\s*=\s*(?:"\s*(https?://[^"]*)"|'\s*(https?://[^']*)'|(https?://[^\s"'>]+))""", RegexOption.IGNORE_CASE)
    private val ENTITY = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,9});")
    private val NAMED = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ensp" to " ", "emsp" to " ", "deg" to "°", "plusmn" to "±", "sup2" to "²", "sup3" to "³",
        "times" to "×", "divide" to "÷", "middot" to "·", "bull" to "•", "permil" to "‰", "micro" to "µ", "ndash" to "–", "mdash" to "—", "hellip" to "…", "le" to "≤", "ge" to "≥",
        "prime" to "′", "Prime" to "″", "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "copy" to "©", "reg" to "®", "laquo" to "«", "raquo" to "»",
    )
}
