package org.geocrew.core.geology

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class WordListsTest {
    @Test
    fun theUsersWordsComeFirstAndWhatTheyTookOutStaysOut() {
        val lists = WordLists().add(WordLists.ROCKS, listOf(" 钙质砂岩 ", "灰岩", "", "钙质砂岩", "x".repeat(61))).remove(WordLists.ROCKS, setOf("煤"))
        // Kept and read again.
        val again = WordLists.of(lists.text())
        for (l in listOf(lists, again)) {
            val rocks = l.list(WordLists.ROCKS, zh = true)!!.words
            assertEquals(listOf("钙质砂岩", "灰岩", "白云岩"), rocks.take(3))
            assertTrue("煤" !in rocks)
            assertEquals(1, rocks.count { it == "灰岩" })
        }
        // Put in again, it is back; and the list as it came is one step away.
        assertTrue("煤" in again.add(WordLists.ROCKS, listOf("煤")).list(WordLists.ROCKS, true)!!.words)
        assertEquals(WordLists().all(true), again.drop(WordLists.ROCKS).all(true))
    }

    @Test
    fun aFieldIsOfferedItsList() {
        val (made, id) = WordLists().make("风化程度")
        val lists = made.add(id, listOf("全风化", "强风化", "弱风化"))
        assertEquals(listOf("全风化", "强风化", "弱风化"), lists.forField("风化程度", zh = true)?.words)
        assertEquals(WordLists.ROCKS, lists.forField(" 岩性", zh = true)?.id)
        // An English project on a phone in Chinese.
        assertEquals("Limestone", lists.forField("lithology", zh = true)?.words?.first())
        assertNull(lists.forField("描述", zh = true))
        // The user's own for a field goes before the app's.
        assertEquals(id, lists.offer(id, listOf("岩性")).forField("岩性", zh = true)?.id)
        assertNull(lists.offer(id, listOf("岩性")).forField("风化程度", zh = true))
        // A list with nothing in it is not offered.
        assertNull(made.forField("风化程度", zh = true))
    }

    @Test
    fun coloursAreKeptAndGarbageIsTheAppsOwn() {
        val lists = WordLists.of(WordLists().paint("J", 0xff102030.toInt()).text())
        assertEquals(mapOf("J" to 0xff102030.toInt()), lists.colors)
        assertEquals(emptyMap(), lists.paint("J", null).colors)
        for (bad in listOf(null, "", "{", "[]", """{"lists": 3, "colors": [1]}""", """{"lists": [{"name": "x"}, 4]}""")) assertEquals(WordLists().all(false), WordLists.of(bad).all(false), "$bad")
        // Every word of the app's lists says what it is: a rock its pattern where there is one, an age its colour.
        assertTrue(WordLists().list(WordLists.AGES, true)!!.words.all { Ages.colorOf(it) != null })
        assertTrue(WordLists().list(WordLists.AGES, false)!!.words.all { Ages.colorOf(it) != null })
    }
}
