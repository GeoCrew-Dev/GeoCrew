package org.geocrew.android

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import kotlin.test.assertEquals
import org.junit.Test

class ChatMentionsTest {
    @Test
    fun onlyThePickedNamesStillInTheTextAreMentioned() {
        val picked = mapOf("张" to "m2", "张三" to "m3", "李四" to "m4")
        // "@张三" is not "@张"; a rubbed-out pick mentions no one.
        assertEquals(listOf("m3"), mentionsIn("@张三 来看这个露头", picked))
        assertEquals(listOf("m2", "m3"), mentionsIn("@张 @张三", picked))
        assertEquals(emptyList<String>(), mentionsIn("没有人", picked))
        // Typed by hand, not picked: no one.
        assertEquals(emptyList<String>(), mentionsIn("@王五 你好", picked))
        // One member picked under two names counts once.
        assertEquals(listOf("m2"), mentionsIn("@甲 @乙", mapOf("甲" to "m2", "乙" to "m2")))
    }

    @Test
    fun aMentionGoesWhereTheWritingGoesOn() {
        assertEquals("@张三 ", withMention("", "张三"))
        assertEquals("看这里 @张三 ", withMention("看这里", "张三"))
        assertEquals("看这里 @张三 ", withMention("看这里 ", "张三"))
    }

    @Test
    fun afterAMentionTheCursorIsAtTheEndWhereverItWas() {
        // Cursor after "看" (1), and a word picked out: the name goes after the last letter, the cursor after the name.
        // "看这里 @张三 " counted by hand: 3 + space + @ + 2 + space = 8.
        assertEquals(TextFieldValue("看这里 @张三 ", TextRange(8)), withMentionAtEnd(TextFieldValue("看这里", TextRange(1)), "张三"))
        assertEquals(TextFieldValue("看这里 @张三 ", TextRange(8)), withMentionAtEnd(TextFieldValue("看这里", TextRange(0, 2)), "张三"))
        // An empty box, and a name with a space and a symbol in it.
        assertEquals(TextFieldValue("@A b.c ", TextRange(7)), withMentionAtEnd(TextFieldValue(""), "A b.c"))
        // Near the limit: cut to 2000 letters, the cursor at 2000, not past the end.
        val long = "x".repeat(1999)
        val cut = withMentionAtEnd(TextFieldValue(long, TextRange(5)), "张三")
        assertEquals("$long ", cut.text)
        assertEquals(TextRange(2000), cut.selection)
        // Already full: nothing fits, the text is as it was, the cursor at its end.
        val full = "y".repeat(2000)
        assertEquals(TextFieldValue(full, TextRange(2000)), withMentionAtEnd(TextFieldValue(full, TextRange(3)), "李四"))
        assertEquals(TextFieldValue("你好", TextRange(2)), typedToEnd("你好"))
    }
}
