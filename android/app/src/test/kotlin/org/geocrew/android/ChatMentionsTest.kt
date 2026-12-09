package org.geocrew.android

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
}
