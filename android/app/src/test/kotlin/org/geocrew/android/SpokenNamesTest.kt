package org.geocrew.android

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What a screen reader reads out: it says nothing of an icon without a
 * description. No test here draws a screen, so the sources are read instead.
 */
class SpokenNamesTest {
    private val sources = File("src/main/kotlin/org/geocrew/android").listFiles { f -> f.extension == "kt" }.orEmpty().associate { it.name to it.readText() }

    // The text from the bracket at [open] to the one that closes it.
    private fun enclosed(text: String, open: Int): String {
        val close = mapOf('(' to ')', '{' to '}').getValue(text[open])
        var depth = 0
        for (i in open until text.length) {
            if (text[i] == text[open]) depth++ else if (text[i] == close && --depth == 0) return text.substring(open, i + 1)
        }
        return text.substring(open)
    }

    /** The lines where a button of nothing but an icon does not say what it does. */
    private fun silentButtons(text: String): List<Int> = Regex("""\b\w*Icon(Toggle)?Button\(|\b(Small)?FloatingActionButton\(""").findAll(text).mapNotNull { m ->
        val brackets = enclosed(text, m.range.last)
        val after = m.range.last + brackets.length
        val body = text.drop(after).takeWhile { it == ' ' }.length.let { text.getOrNull(after + it)?.takeIf { c -> c == '{' }?.let { _ -> enclosed(text, after + it) } } ?: return@mapNotNull null
        if (Regex("""Icon\([^()]*,\s*null\b""").containsMatchIn(body) && "Text(" !in body) text.take(m.range.first).count { it == '\n' } + 1 else null
    }.toList()

    @Test
    fun buttonsOfAnIconSayWhatTheyDo() {
        assertTrue(sources.size > 50, "the app's sources, from ${File(".").absolutePath}")
        assertEquals(listOf(1), silentButtons("IconButton(onClick = { go() }) { Icon(Icons.Rounded.Add, null) }"), "found when it is there")
        assertEquals(emptyList(), silentButtons("IconButton({ go() }) { Icon(Icons.Rounded.Add, add) }"))
        assertEquals(emptyMap(), sources.mapValues { silentButtons(it.value) }.filterValues { it.isNotEmpty() })
    }

    /** A tick is all that tells the one chosen from a list's others: only beside words of its own may it say nothing. */
    @Test
    fun aTickSaysThatSomethingIsChosen() {
        val silent = Regex("""(\(\{ |if \([^\n]*\) )Icon\(Icons\.Rounded\.Check, null""")
        assertTrue(silent.containsMatchIn("trailingIcon = if (picked) ({ Icon(Icons.Rounded.Check, null) }) else null"))
        assertEquals(emptyList(), sources.filterValues { silent.containsMatchIn(it) }.keys.toList())
    }
}
