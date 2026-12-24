package org.geocrew.core.files.manual

/** A part of a chapter: from its heading to the next one of any level; [at] is that heading among the chapter's blocks. */
data class Section(val title: String, val level: Int, val at: Int)

/** A chapter of the manual, [number] from 1; 0 is the page about the manual itself. */
class Chapter(val number: Int, val blocks: List<Block>) {
    /** In the order they stand; the first is the chapter itself. */
    val sections: List<Section> = blocks.withIndex().mapNotNull { (i, b) -> (b as? Block.Heading)?.let { Section(it.spans.plain(), it.level, i) } }
    val title: String get() = sections.firstOrNull()?.title.orEmpty()

    // What section [index] says, its heading left out, a block to a line.
    internal fun words(index: Int): String {
        val from = sections[index].at + 1
        val to = sections.getOrNull(index + 1)?.at ?: blocks.size
        return blocks.subList(from, to).joinToString("\n") { it.spans.plain().trim() }
    }
}

/** A section found: which, and some of what it says ([passage]) with where in it the words looked for are ([marks]). */
data class Found(val chapter: Chapter, val section: Int, val passage: String, val marks: List<IntRange>)

/** The user manual in one language, as the app carries it. */
class Manual(val chapters: List<Chapter>) {
    // Every section with its words, as they are compared ([folded]).
    private class Entry(val chapter: Chapter, val section: Int) {
        val words = chapter.words(section)
        val title = folded(chapter.sections[section].title)
        val body = folded(words)
        val whole = folded(chapter.title) + "\n" + title + "\n" + body
    }

    private val entries by lazy { chapters.flatMap { c -> c.sections.indices.map { Entry(c, it) } } }

    fun chapter(number: Int): Chapter? = chapters.firstOrNull { it.number == number }

    /**
     * The sections that have every word of [query] (parted by spaces), those that have one in their title first, then in
     * the manual's order. When none has them all, as when a question is typed ("怎么测产状"), those that have most of its
     * words, or for Chinese, which does not part them, most of its pairs of characters.
     */
    fun find(query: String, limit: Int = 50): List<Found> {
        val wanted = folded(query).split(SEPARATORS).filter { it.isNotEmpty() }.distinct()
        if (wanted.isEmpty()) return emptyList()
        val all = entries.filter { e -> wanted.all { it in e.whole } }.sortedByDescending { e -> wanted.count { it in e.title } }
        if (all.isNotEmpty()) return all.take(limit).map { found(it, wanted) }
        val pieces = wanted.flatMap(::pieces).distinct()
        if (pieces.isEmpty()) return emptyList()
        // A piece found in few sections says more than one that is everywhere.
        val weight = pieces.associateWith { p -> entries.count { p in it.whole }.let { if (it == 0) 0.0 else kotlin.math.ln(1.0 + entries.size / it.toDouble()) } }
        val scored = entries.map { e -> e to pieces.sumOf { p -> if (p in e.title) 2 * weight.getValue(p) else if (p in e.body) weight.getValue(p) else 0.0 } }
        val best = scored.maxOf { it.second }
        if (best == 0.0) return emptyList()
        return scored.filter { it.second >= best / 2 }.sortedByDescending { it.second }.take(limit.coerceAtMost(12)).map { found(it.first, pieces) }
    }

    private fun found(e: Entry, wanted: List<String>): Found {
        val first = wanted.map { e.body.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: 0
        // From a little before the first of them, not from the middle of a word, to about two lines of a phone.
        var from = (first - BEFORE).coerceAtLeast(0)
        e.body.lastIndexOf('\n', first).let { if (it >= from) from = it + 1 }
        while (from > 0 && from < first && e.body[from].isLetterOrDigit() && e.body[from].code < 0x2E80 && e.body[from - 1] != ' ' && e.body[from - 1] != '\n') from++
        val to = (from + LENGTH).coerceAtMost(e.words.length)
        val passage = e.words.substring(from, to).replace('\n', ' ')
        val text = folded(passage)
        val marks = wanted.flatMap { w -> generateSequence(text.indexOf(w)) { text.indexOf(w, it + w.length) }.takeWhile { it >= 0 }.map { it until it + w.length } }
        val (before, after) = (if (from > 0 && e.body[from - 1] != '\n') "…" else "") to (if (to < e.words.length) "…" else "")
        return Found(e.chapter, e.section, before + passage + after, merged(marks).map { it.first + before.length..it.last + before.length })
    }

    companion object {
        private const val BEFORE = 24
        private const val LENGTH = 110
        private val SEPARATORS = Regex("""[\s,，、。；;？?！!「」“”"：:]+""")

        // Asked with, not asked for: in a question, but not in the section that answers it.
        private val ASKING = listOf("为什么", "怎么样", "怎样", "怎么", "如何", "什么", "哪里", "哪儿", "可以", "能不能", "是不是", "多少", "吗", "呢", "的", "了", "我", "要", "在")
        private val ASKING_EN = setOf("how", "do", "does", "can", "i", "to", "the", "a", "an", "is", "are", "what", "where", "why", "of", "in", "on", "my", "it")

        /** [files]: the manual's pages by name, `01.md` to the last, and README.md for the page about it. */
        fun of(files: Map<String, String>): Manual = Manual(
            files.map { (name, text) -> Chapter(name.takeWhile { it.isDigit() }.toIntOrNull() ?: 0, Markdown.blocks(text)) }.sortedBy { it.number },
        )

        /** [text] as words are compared: small letters, full-width ones as the usual ones. As long as it was. */
        internal fun folded(text: String): String = buildString(text.length) {
            for (c in text) append(if (c in '！'..'～') (c.code - 0xFEE0).toChar().lowercaseChar() else if (c == '\u3000') ' ' else c.lowercaseChar())
        }

        // The words of a question: each English word, and of a run of Chinese every pair of characters next to each other.
        private fun pieces(words: String): List<String> {
            var chinese = words
            for (a in ASKING) chinese = chinese.replace(a, " ")
            return Regex("""[a-z0-9.+/-]+|[\u2E80-\u9FFF\uF900-\uFAFF]+""").findAll(chinese).flatMap { m ->
                val run = m.value
                when {
                    run[0].code < 0x2E80 -> if (run in ASKING_EN) emptyList() else listOf(run)
                    run.length < 3 -> listOf(run)
                    else -> run.windowed(2)
                }
            }.toList()
        }

        private fun merged(ranges: List<IntRange>): List<IntRange> {
            val out = ArrayList<IntRange>()
            for (r in ranges.sortedBy { it.first }) {
                val last = out.lastOrNull()
                if (last != null && r.first <= last.last + 1) out[out.size - 1] = last.first..maxOf(last.last, r.last) else out += r
            }
            return out
        }
    }
}
