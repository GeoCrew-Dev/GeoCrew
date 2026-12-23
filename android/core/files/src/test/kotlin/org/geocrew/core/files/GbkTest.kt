package org.geocrew.core.files

import java.nio.charset.Charset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Chinese in GBK told from UTF-8 by its bytes alone. */
class GbkTest {
    private fun likely(charset: Charset, vararg texts: String) = Gbk.likely(texts.asSequence().map { it.toByteArray(charset) })

    @Test
    fun chineseIsToldWhateverItSays() {
        // The common words of a field layer; the first three read as UTF-8 too (¶ͷ, ˮ, ʯ).
        for (word in listOf("露头", "水", "石", "图1", "水系.shp", "地质点", "产状", "花岗岩", "ZK-01 钻孔")) {
            assertTrue(likely(Gbk.CHARSET, word, "a", ""), word)
            assertFalse(likely(Charsets.UTF_8, word, "a", ""), word)
        }
        assertFalse(likely(Gbk.CHARSET, "P01", "", "granite"), "plain ASCII is the same in both")
        assertFalse(likely(Charsets.UTF_8))
    }

    @Test
    fun oneThatIsSureSpeaksForTheRest() {
        assertTrue(likely(Gbk.CHARSET, "水", "花岗岩"))
        // Chinese in UTF-8 beside a word that would be 茅 in GBK.
        assertFalse(likely(Charsets.UTF_8, "é", "花岗岩"))
        // Words of other languages, whose letters stand beside plain ones or are no Chinese in GBK.
        for (word in listOf("Zürich", "Genève", "Āda", "точка", "Ποταμός")) assertFalse(likely(Charsets.UTF_8, word), word)
    }

    @Test
    fun signsBesideNumbersAreNoChinese() {
        for (text in listOf("30°", "N 45° E", "°", "±5", "10²", "12³", "5µ")) assertFalse(likely(Charsets.UTF_8, "12", text), text)
        // 路 is a sign too, ·, and 1路 a name.
        assertTrue(likely(Gbk.CHARSET, "1路"))
        assertTrue(likely(Gbk.CHARSET, "30°", "水"))
    }

    @Test
    fun aCharacterCutAtTheEndSaysNothing() {
        val utf8 = "灰岩".toByteArray()
        for (n in 1..utf8.size) assertFalse(Gbk.likely(sequenceOf(utf8.copyOf(n))), "$n bytes")
        val gbk = "露头".toByteArray(Gbk.CHARSET)
        assertTrue(Gbk.likely(sequenceOf(gbk.copyOf(3))))
    }

    @Test
    fun bytesAreReadOnlyAsWhatTheyAre() {
        assertEquals("岩", Gbk.decoded("岩".toByteArray(), Charsets.UTF_8))
        assertNull(Gbk.decoded("岩".toByteArray(Gbk.CHARSET), Charsets.UTF_8))
        assertNull(Gbk.decoded(byteArrayOf(-1, -1), Gbk.CHARSET))
    }
}
