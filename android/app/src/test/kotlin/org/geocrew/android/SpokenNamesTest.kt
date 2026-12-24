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

    // What is called [name] in [text]: each call with all in its brackets, and the lines round it, [before] and [after].
    private fun calls(text: String, name: String, before: Int = 0, after: Int = 0): List<Triple<Int, String, String>> = Regex("""(?<![\w.])(?:androidx\.compose\.material3\.)?$name\(""").findAll(text).map { m ->
        val line = text.take(m.range.first).count { it == '\n' }
        Triple(line + 1, enclosed(text, m.range.last), text.lines().subList(maxOf(0, line - before), minOf(text.lines().size, line + after + 1)).joinToString("\n"))
    }.toList()

    /** The lines where a choice, a tick or a switch does not say whether it is on, or a switch or a slider not what it is of. */
    private fun silentStates(text: String): List<Int> {
        val state = Regex("""\.(choice|switched|selectable|toggleable)\(|semantics \{[^}]*(selected|toggleableState) =""")
        // One that does nothing itself has no words of its own: the row it is in says how it stands.
        val shown = listOf("RadioButton" to "onClick = null", "Checkbox" to "onCheckedChange = null", "Switch" to "onCheckedChange = null").flatMap { (name, still) ->
            calls(text, name, before = 16, after = 8).filter { (_, call, near) -> still in call && !state.containsMatchIn(near) }
        }
        val named = Regex("""named\(|contentDescription =""")
        val nameless = listOf("Switch", "Checkbox", "Slider").flatMap { name -> calls(text, name).filter { (_, call, _) -> "onCheckedChange = null" !in call && !named.containsMatchIn(call) } }
        return (shown + nameless).map { it.first }.sorted()
    }

    /** Whether something is on is read out with what it is, and a slider says what it is of, not only "forty per cent". */
    @Test
    fun whatIsChosenAndTurnedOnIsSaid() {
        assertEquals(listOf(2), silentStates("Row(Modifier.clickable { pick(a) }) {\n    RadioButton(selected = a == b, onClick = null)\n}"))
        assertEquals(emptyList(), silentStates("Row(Modifier.choice(a == b) { pick(a) }) {\n    RadioButton(selected = a == b, onClick = null)\n}"))
        assertEquals(listOf(1), silentStates("Switch(checked = on, onCheckedChange = { on = it })"))
        assertEquals(emptyList(), silentStates("Switch(checked = on, onCheckedChange = { on = it }, modifier = Modifier.named(words))"))
        assertEquals(listOf(1), silentStates("Slider(value, { value = it })"))
        assertEquals(emptyMap(), sources.mapValues { silentStates(it.value) }.filterValues { it.isNotEmpty() })
    }

    /** A dot of a colour that can be tapped says which. */
    @Test
    fun coloursThatCanBeTappedHaveAName() {
        val silent = sources.mapValues { (_, text) -> calls(text, "ColorDot").filter { (_, call, _) -> ".clickable" in call && "contentDescription" !in call && ".named(" !in call }.map { it.first } }
        assertEquals(emptyMap(), silent.filterValues { it.isNotEmpty() })
    }
}
