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
        assertEquals(mapOf("描述" to "上部灰岩，夹薄层，1米厚"), zh.values("上部灰岩，夹薄层，1米厚"), "nothing said is lost")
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
    fun aRockIsOneOnlyWhenItIsAllThatIsSaid() {
        for (words in listOf("泥质灰岩", "不是灰岩", "没有见到灰岩", "灰岩和砂岩的界线", "像灰岩", "灰岩夹页岩", "limestone with chert")) assertEquals(mapOf("描述" to words), zh.values(words), words)
        assertEquals(mapOf("描述" to "不是灰岩，是砂岩"), zh.values("不是灰岩，是砂岩"))
        assertEquals(mapOf("岩性" to "灰岩夹页岩"), zh.values("岩性灰岩夹页岩"), "all that is said for a field, not the word it begins with")
        assertEquals(mapOf("岩性" to "泥质灰岩", "倾角" to "35"), zh.values("岩性是泥质灰岩倾角35"))
        assertEquals(mapOf("Notes" to "limestone with chert"), en.values("limestone with chert"))
        assertEquals(mapOf("Lithology" to "limestone", "Dip" to "35"), en.values("dip 35 limestone"))
    }

    @Test
    fun aNumberIsAllOfItOrNone() {
        val d = Dictation(listOf("高程" to Takes.NUMBER, "厚度(米)" to Takes.NUMBER, "倾角" to Takes.NUMBER, "组数" to Takes.WHOLE, "描述" to Takes.TEXT), notes = "描述")
        for ((said, field, value) in listOf(
            Triple("高程一千二百三十五", "高程", "1235"), Triple("高程一千二", "高程", "1200"), Triple("高程一千零五十米", "高程", "1050"), Triple("高程三万二", "高程", "32000"), Triple("高程1235.5米", "高程", "1235.5"),
            Triple("厚度零点五米", "厚度(米)", "0.5"), Triple("厚度三点二五", "厚度(米)", "3.25"), Triple("厚度(米)3", "厚度(米)", "3"), Triple("组数两", "组数", "2"),
        )) assertEquals(mapOf(field to value) to emptyList(), d.told(said), said)
        for (said in listOf("厚度三米五", "厚度一米二", "厚度30公分", "厚度3厘米", "厚度三到五米", "倾角35到40", "倾角35-40", "倾角三十五六度", "倾角三十几度", "倾角35度多", "高程一千二百多米", "倾角一百二十", "厚度三五米", "组数一百二十一组")) {
            val (values, unsure) = d.told(said)
            assertEquals(mapOf("描述" to said) to 1, values to unsure.size, said)
        }
        assertEquals(mapOf("倾角" to "35", "描述" to "左右"), d.values("倾角35度左右"))
        assertEquals(mapOf("Notes" to "dip 35 to 40") to listOf("Dip"), en.told("dip 35 to 40"))
        assertEquals(mapOf("Dip" to "35", "Notes" to "to the south"), en.values("dip 35, to the south"))
    }

    @Test
    fun anAttitudeIsADirectionAndADip() {
        for (said in listOf("产状120，35", "产状120度35度", "产状120∠35", "产状是一百二十度三十五度", "产状 120 35", "产状：倾向120，倾角35")) {
            val (values, unsure) = zh.told(said)
            assertEquals(mapOf("倾向" to "120", "倾角" to "35"), values - "描述", said)
            assertEquals(emptyList(), unsure, said)
        }
        assertEquals(mapOf("Dip direction" to "120", "Dip" to "35", "Notes" to "many joints"), en.values("attitude 120 35, many joints"))
        assertEquals(mapOf("描述" to "产状12035") to listOf("产状"), zh.told("产状12035"))
        assertEquals(mapOf("描述" to "产状120") to listOf("产状"), zh.told("产状120"))
        assertEquals(mapOf("描述" to "产状不清") to emptyList(), zh.told("产状不清"))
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
        for (words in listOf("撤销吧", "撤回", "取消", "删除", "不要了", "刚才那个不要了", "刚才那个点删掉", "把刚才那个删了", "删掉上一个点", "错了", "说错了", "Scratch that")) assertEquals(Order.UNDO, Dictation.order(words), words)
        for (words in listOf("好了", "行了", "结束了", "结束吧。", "可以了", "That's all.")) assertEquals(Order.STOP, Dictation.order(words), words)
        for (words in listOf("不对，倾角45", "错了，是砂岩", "改成砂岩", "不是，是砂岩", "Wrong, dip 45", "Change it to mudstone")) assertEquals(Order.CHANGE, Dictation.order(words), words)
        for (words in listOf("灰岩", "断层停在这里", "撤销原来的看法", "stop sign", "", "不对称褶皱", "不是灰岩", "取消断层的说法", "好大一条断层", "行人很多", "no fossils", "点", "刚才那个")) assertNull(Dictation.order(words), words)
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
