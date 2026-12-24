package org.geocrew.core.ai

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What is said at an outcrop, as speech recognisers write it: often with no commas, and figures in words. */
class DictationTest {
    private val zh = Dictation(
        listOf("点名" to Takes.TEXT, "岩性" to Takes.TEXT, "倾向" to Takes.NUMBER, "倾角" to Takes.NUMBER, "描述" to Takes.TEXT, "日期" to Takes.OTHER),
        mapOf("岩性" to setOf("灰岩", "白云质灰岩", "砂岩", "泥岩"), "点名" to setOf("D001"), "描述" to setOf("泥岩夹层")), notes = "描述",
    )
    private val en = Dictation(
        listOf("Name" to Takes.TEXT, "Lithology" to Takes.TEXT, "Dip direction" to Takes.NUMBER, "Dip" to Takes.NUMBER, "Notes" to Takes.TEXT),
        mapOf("Lithology" to setOf("limestone", "mudstone")), notes = "Notes",
    )

    private fun Dictation.told(said: String) = read(said).let { d -> d.values.mapValues { it.value.content } to d.unsure }
    private fun Dictation.values(said: String) = read(said).values.mapValues { it.value.content }

    @Test
    fun valuesGoWhereTheyBelongAndTheRestToTheNotes() {
        val all = mapOf("岩性" to "灰岩", "倾向" to "120", "倾角" to "35", "描述" to "节理发育")
        assertEquals(all to emptyList(), zh.told("灰岩，倾向120，倾角35，节理发育"))
        assertEquals(all, zh.values("灰岩倾向120倾角35节理发育"), "without a comma")
        assertEquals(all, zh.values("灰岩 倾向一百二十度 倾角三十五度 节理发育。"))
        assertEquals(all, zh.values("岩性是灰岩，倾向是120度，倾角是35度，节理发育"))
        assertEquals(mapOf("岩性" to "白云质灰岩", "倾角" to "5"), zh.values("白云质灰岩，倾角五度"), "the longer word, not 灰岩 in it")
        assertEquals(mapOf("描述" to "风化较强，有一条小断层"), zh.values("风化较强，有一条小断层"))
        assertEquals(mapOf("描述" to "上部，夹薄层，1米厚", "岩性" to "灰岩"), zh.values("上部灰岩，夹薄层，1米厚"), "nothing said is lost")
        assertEquals(mapOf("描述" to "节理发育，下面是砂岩", "岩性" to "灰岩"), zh.values("灰岩，描述节理发育，下面是砂岩"), "the second rock stays where it was said")
        assertEquals(mapOf("点名" to "D012", "岩性" to "砂岩"), zh.values("点名D012，砂岩"))
        assertEquals(mapOf("岩性" to "紫红色粉砂岩", "倾角" to "10"), zh.values("岩性紫红色粉砂岩倾角十度"), "a new word after the field's name")
        assertEquals(emptyMap(), zh.values(" ， "))
        val english = mapOf("Lithology" to "limestone", "Dip direction" to "120", "Dip" to "35", "Notes" to "many joints")
        assertEquals(english, en.values("limestone, dip direction 120, dip 35, many joints"))
        assertEquals(english, en.values("Limestone dip direction 120 degrees dip thirty-five many joints"))
        assertEquals(mapOf("Notes" to "slightly dipping limestones"), en.values("slightly dipping limestones"), "not in the middle of a word")
    }

    @Test
    fun whatIsPutRightWhileSpeakingCounts() {
        assertEquals(mapOf("倾角" to "45"), zh.values("倾角35，倾角45"))
    }

    @Test
    fun aFieldNamedWithoutAValueIsSaidNotGuessed() {
        assertEquals(mapOf("描述" to "倾向东南", "倾角" to "35") to listOf("倾向"), zh.told("倾向东南，倾角35"))
        assertEquals(mapOf("描述" to "倾角95") to listOf("倾角"), zh.told("倾角95"), "no such dip")
        assertEquals(mapOf("描述" to "倾角", "倾向" to "120") to listOf("倾角"), zh.told("倾角，倾向120度"))
        val bare = Dictation(listOf("倾角" to Takes.NUMBER))
        assertEquals(mapOf("倾角" to "35"), bare.values("倾角35，好看"), "with no field for the rest it is left out")
    }

    @Test
    fun ordersAreOnesOnlyWhenThatIsAllThatIsSaid() {
        assertEquals(listOf(Order.UNDO, Order.UNDO, Order.AGAIN, Order.STOP, Order.STOP, Order.UNDO), listOf("撤销。", "不对", "再说一遍", "记完了", "Stop.", "Delete that").map(Dictation::order))
        for (words in listOf("灰岩", "断层停在这里", "撤销原来的看法", "stop sign", "")) assertNull(Dictation.order(words), words)
    }

    @Test
    fun aSoundIsSentAsAFormAndItsWordsRead() {
        var url = ""
        var sent = ""
        var headers = emptyMap<String, String>()
        fun service(status: Int, answer: String) = Transcriber("https://ai.example.com/v1/", "k-1", "whisper-1") { u, h, b -> url = u; headers = h; sent = String(b, Charsets.ISO_8859_1); status to answer }
        assertEquals("灰岩，倾向120", service(200, """{"text": " 灰岩，倾向120 "}""").words(byteArrayOf(1, 2, 3), "a.m4a", "audio/mp4", "zh", listOf("灰岩", "倾向")))
        assertEquals("https://ai.example.com/v1/audio/transcriptions", url)
        val mark = headers.getValue("Content-Type").substringAfter("boundary=")
        assertEquals("Bearer k-1", headers["Authorization"])
        assertEquals(5, sent.split("--$mark\r\n").size - 1, "model, format, language, hint and the sound")
        assertTrue(sent.endsWith("\r\n--$mark--\r\n"))
        assertTrue("name=\"model\"\r\n\r\nwhisper-1\r\n" in sent && "filename=\"a.m4a\"\r\nContent-Type: audio/mp4\r\n\r\n\u0001\u0002\u0003\r\n" in sent)
        assertEquals("limestone", service(200, "limestone\n").words(byteArrayOf(1), "a.m4a", "audio/mp4"))
        assertEquals("", service(200, """{"text": ""}""").words(byteArrayOf(1), "a.m4a", "audio/mp4"))
        assertEquals(404, assertFailsWith<ModelError> { service(404, "no such model").words(byteArrayOf(1), "a.m4a", "audio/mp4") }.status)
        assertFailsWith<IOException> { service(200, "<html>sign in</html>").words(byteArrayOf(1), "a.m4a", "audio/mp4") }
        assertFailsWith<IOException> { service(200, """{"error": "x"}""").words(byteArrayOf(1), "a.m4a", "audio/mp4") }
    }
}
