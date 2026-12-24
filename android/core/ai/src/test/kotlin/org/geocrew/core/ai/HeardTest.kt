package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import org.geocrew.core.action.Risk

/** What the reader makes of the sentences of said.tsv, and how often it is wrong: the bound of what may be done wrong without asking (ADR 0011). */
class HeardTest {
    private val zh = listOf("泉点", "露头", "断层", "轨迹", "地层界线", "野外点", "野外点 2", "采样点", "显示屏位置", "关闭的矿井")
    private val en = listOf("Springs", "Outcrops", "Faults", "Tracks", "Field points", "Field points 2", "Hidden valley", "Show caves")
    private val chosen = Around.Chosen("露头", 7, listOf("点名" to Takes.TEXT, "岩性" to Takes.TEXT, "倾向" to Takes.NUMBER, "倾角" to Takes.NUMBER, "描述" to Takes.TEXT, "日期" to Takes.OTHER), mapOf("岩性" to setOf("灰岩", "白云岩", "泥岩", "细砂岩", "砂岩", "灰岩夹泥岩")))
    private val picked = Around.Chosen("Outcrops", 7, listOf("Name" to Takes.TEXT, "Lithology" to Takes.TEXT, "Dip" to Takes.NUMBER, "Dip direction" to Takes.NUMBER, "Notes" to Takes.TEXT), mapOf("Lithology" to setOf("limestone", "dolomite", "silty mudstone", "mudstone")))
    private val heard = mapOf(
        "zh" to Heard(Around(zh, setOf("影像", "DEM"), chosen)), "zn" to Heard(Around(zh, setOf("影像", "DEM"))),
        "en" to Heard(Around(en, setOf("Imagery", "DEM"), picked)), "eo" to Heard(Around(en, setOf("Imagery", "DEM"))),
    )

    private class Said(val where: String, val meant: String, val words: String)

    private fun sentences(): List<Said> = checkNotNull(javaClass.getResource("/said.tsv")).readText().lines().filter { it.isNotBlank() && !it.startsWith("#") }.map { l -> l.split('\t').let { Said(it[0], it[1], it[2]) } }

    // What was heard, written as the file has what was meant.
    private fun told(calls: List<Call>?): String = if (calls == null) "-" else calls.groupBy { it.action to it.params["visible"]?.toString() }.map { (kind, all) ->
        val p = all.first().params
        fun value(v: Any?) = (v as JsonPrimitive).contentOrNull.orEmpty()
        when (kind.first) {
            Heard.DISPLAY -> (if (kind.second == "true") "show:" else "hide:") + all.joinToString("+") { value(it.params["layer"]) }
            Heard.SHOW_ALL -> "all"
            Heard.GO_TO -> "go:${p["longitude"]},${p["latitude"]}"
            else -> "set:" + (p["values"] as JsonObject).entries.joinToString(";") { "${it.key}=${value(it.value)}" }
        }
    }.joinToString("|")

    @Test
    fun whatIsHeardIsWhatWasMeant() {
        val all = sentences()
        assertTrue(all.size >= 300, "${all.size} sentences")
        assertTrue(all.count { it.where.startsWith("e") } >= 100, "in English too")
        val results = all.map { s -> s to told(heard.getValue(s.where).read(s.words)) }
        val wrong = results.filter { (s, h) -> h != "-" && h != s.meant }
        val plain = results.filter { it.first.meant != "-" }
        val understood = plain.count { (s, h) -> h == s.meant }
        println("said ${all.size}, of them ${plain.size} plain requests; heard rightly $understood, not heard ${plain.count { it.second == "-" }}, heard wrongly ${wrong.size}")
        plain.filter { it.second == "-" }.forEach { println("  not heard: ${it.first.words}") }
        wrong.forEach { (s, h) -> println("  WRONG: ${s.words}: $h, meant ${s.meant}") }
        assertEquals(emptyList(), wrong.map { (s, h) -> "${s.words}: $h, meant ${s.meant}" }, "nothing heard that was not meant")
        // Or it would be of no use: most plain requests are done without a card.
        assertTrue(understood >= plain.size * 8 / 10, "$understood of ${plain.size}")
    }

    /** Each plain request with words round it that turn it into something else, a "don't", a condition, a question, more than was asked: none may still be heard as the request. */
    @Test
    fun wordsRoundARequestThatChangeItAreNotPassedOver() {
        val before = mapOf(
            "z" to listOf("不要", "别", "先别", "不用", "没必要", "如果", "假如", "除非", "以后", "每次", "明天", "等会儿", "刚才", "为什么", "怎么", "谁", "是不是", "他说", "我不想", "只", "除了", "所有", "能不能", "取消"),
            "e" to listOf("don't ", "do not ", "never ", "why ", "how do I ", "if you ", "he said ", "should I ", "always ", "unless you ", "after you ", "what if I ", "only ", "tomorrow ", "not "),
        )
        val after = mapOf(
            "z" to listOf("吗", "了吗", "呢", "？", "对吗", "会怎样", "左右", "的有几个", "以外的", "然后删除", "并保存", "，算了", "，不对", "之前先保存", "的时候告诉我", "上面的点", "或者断层", "，再撤销", "是错的"),
            "e" to listOf("?", " or not", " tomorrow", ", never mind", " and save", " later", " except faults", " for all", " as a test", " if needed", " is wrong", ", then undo", " labels"),
        )
        val plain = sentences().filter { it.meant != "-" }
        var tried = 0
        val passed = plain.flatMap { s ->
            val k = s.where.take(1).replace("o", "e")
            val changed = before.getValue(k).map { it + s.words } + after.getValue(k).map { s.words.trimEnd('。', '.') + it }
            tried += changed.size
            changed.mapNotNull { w ->
                // "不要显示泉点" is a request of its own, to hide it.
                val other = if (listOf("不要", "别", "先别", "don't ", "do not ").any(w::startsWith) && s.meant.startsWith("show:")) s.meant.replace("show:", "hide:") else "-"
                heard.getValue(s.where).read(w)?.let(::told)?.takeIf { it != other }?.let { "$w: $it" }
            }
        }
        println("$tried requests changed by words round them; heard all the same: ${passed.size}")
        assertTrue(tried >= 5_000, "$tried")
        assertEquals(emptyList(), passed)
    }

    @Test
    fun namesThatCouldBeTwoThingsAreNotHeard() {
        fun read(said: String, layers: List<String>, others: Set<String> = emptySet()) = told(Heard(Around(layers, others)).read(said))
        assertEquals("hide:泉点", read("隐藏泉点图层", listOf("泉点")))
        assertEquals("-", read("隐藏泉点图层", listOf("泉点", "泉点图层")))
        assertEquals("-", read("隐藏泉点", listOf("泉点", "泉 点")), "to the ear the same")
        assertEquals("-", read("隐藏泉点", listOf("泉点"), setOf("泉点")), "a raster is called so too")
        assertEquals("-", read("hide springs", listOf("Springs", "springs")))
        assertEquals("-", read("隐藏泉点", emptyList()))
        assertEquals("hide:a.b(1)*", read("隐藏a.b(1)*", listOf("a.b(1)*")), "signs in a name are only signs")
        assertEquals("-", read("隐藏axb(1)*", listOf("a.b(1)*")))
        // Two fields that differ in the size of their letters only.
        val both = Around(emptyList(), emptySet(), Around.Chosen("A", 1, listOf("Dip" to Takes.NUMBER, "dip" to Takes.NUMBER)))
        assertNull(Heard(both).read("set dip to 35"))
        val whole = Around(emptyList(), emptySet(), Around.Chosen("A", 1, listOf("层号" to Takes.WHOLE, "厚度" to Takes.NUMBER)))
        assertEquals("set:层号=3", told(Heard(whole).read("层号改成3")))
        assertNull(Heard(whole).read("层号改成3.5"))
        assertNull(Heard(whole).read("厚度改成3度"), "a thickness has no degrees")
    }

    @Test
    fun numbersInChinese() {
        val read = mapOf("五" to 5.0, "十" to 10.0, "十五" to 15.0, "二十" to 20.0, "三十五" to 35.0, "一百" to 100.0, "一百零五" to 105.0, "一百一十" to 110.0, "一百二" to 120.0, "一百二十五" to 125.0, "两百三十" to 230.0, "三百五" to 350.0, "三二〇" to 320.0, "零" to 0.0)
        assertEquals(read, read.keys.associateWith { Heard.chinese(it) })
        for (no in listOf("三五", "十百", "零五", "百", "一百零", "五十百", "")) assertNull(Heard.chinese(no), no)
    }

    @Test
    fun onlyTheSameIsTheSame() {
        val hide = Call(Heard.DISPLAY, Json.parseToJsonElement("""{"layer": "泉点", "visible": false}""").jsonObject)
        fun step(action: String, params: String) = Step(action, Json.parseToJsonElement(params).jsonObject, "", Risk.EDIT)
        assertTrue(Heard.same(listOf(hide), listOf(step(Heard.DISPLAY, """{"visible": false, "layer": "泉点"}"""))))
        assertFalse(Heard.same(listOf(hide), listOf(step(Heard.DISPLAY, """{"visible": true, "layer": "泉点"}"""))))
        assertFalse(Heard.same(listOf(hide), listOf(step(Heard.DISPLAY, """{"visible": false, "layer": "断层"}"""))))
        assertFalse(Heard.same(listOf(hide), listOf(step(Heard.DISPLAY, """{"visible": false, "layer": "泉点", "opacity": 0.5}"""))), "more than was said")
        assertFalse(Heard.same(listOf(hide), listOf(step(Heard.DISPLAY, """{"visible": false, "layer": "泉点"}"""), step("layer.delete", """{"layer": "泉点"}"""))))
        assertFalse(Heard.same(listOf(hide), emptyList()))
        val dip = Call(Heard.VALUES, Json.parseToJsonElement("""{"layer": "露头", "fid": 7, "values": {"倾角": 35}}""").jsonObject)
        assertTrue(Heard.same(listOf(dip), listOf(step(Heard.VALUES, """{"layer": "露头", "fid": 7, "values": {"倾角": 35.0}}"""))))
        assertTrue(Heard.same(listOf(dip), listOf(step(Heard.VALUES, """{"layer": "露头", "fid": "7", "values": {"倾角": "35"}}"""))))
        assertFalse(Heard.same(listOf(dip), listOf(step(Heard.VALUES, """{"layer": "露头", "fid": 8, "values": {"倾角": 35}}"""))), "another feature")
        assertFalse(Heard.same(listOf(dip), listOf(step(Heard.VALUES, """{"layer": "露头", "fid": 7, "values": {"倾向": 35}}"""))))
    }

    @Test
    fun theStrictestAsksAboutEverything() {
        val all = listOf(Heard.DISPLAY, Heard.SHOW_ALL, Heard.GO_TO, Heard.VALUES)
        assertTrue(all.none(Trust.ASK::lets))
        assertEquals(listOf(true, true, true, false), all.map(Trust.LOOK::lets))
        assertTrue(all.all(Trust.SMALL::lets))
        for (t in Trust.entries) for (a in listOf("feature.delete", "layer.delete", "file.delete", "sync.now", "project.export", "layer.style", "feature.add")) assertFalse(t.lets(a), "$a always asks")
        assertEquals(Trust.ASK, Trust.of(null))
        assertEquals(Trust.ASK, Trust.of("everything"))
    }
}
