package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.charset.Charset
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.geology.WordLists
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Word lists kept on the phone, and words out of the CSVs people have. */
@RunWith(AndroidJUnit4::class)
class WordActionsTest {
    private val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "words-test")
    private val kept = File(folder, "own/words.json")
    private lateinit var store: WordStore
    private lateinit var registry: ActionRegistry

    @Before
    fun setUp() {
        folder.deleteRecursively()
        folder.mkdirs()
        begin()
    }

    private fun begin() {
        store = WordStore(kept)
        registry = ActionRegistry().apply { WordActions(store, File(folder, "GeoCrew")).actions.forEach(::register) }
    }

    private fun run(action: String, params: String, caller: Caller = Caller.USER): Outcome = runBlocking { registry.invoke(caller, action, Json.parseToJsonElement(params).jsonObject) }
    private fun done(o: Outcome): JsonObject = assertIs<Outcome.Done>(o, o.toString()).output.jsonObject
    private fun failure(o: Outcome): String = assertIs<Outcome.Failed>(o, o.toString()).code
    private fun file(name: String, text: String, charset: String = "UTF-8") = JsonPrimitive(File(folder, name).apply { writeBytes(text.toByteArray(Charset.forName(charset))) }.path)
    private fun words(list: String) = store.now.value.list(list, true)!!.words

    @Test
    fun wordsAreThereAgainWhenTheAppIs() {
        assertEquals(1, done(run(WordActions.ADD, """{"list": "岩性", "words": ["钙质砂岩", "灰岩"]}""")).getValue("added").jsonPrimitive.int)
        done(run(WordActions.REMOVE, """{"list": "rocks", "words": ["煤"]}"""))
        val made = done(run(WordActions.ADD, """{"list": "风化程度", "words": ["强风化", "弱风化"]}""")).getValue("list").jsonPrimitive.content
        done(run(WordActions.OFFER, """{"list": "风化程度", "fields": ["风化"]}"""))
        done(run(WordActions.PAINT, """{"age": "J", "color": "#102030"}"""))
        begin()
        assertEquals("钙质砂岩", words(WordLists.ROCKS).first())
        assertTrue("煤" !in words(WordLists.ROCKS))
        assertEquals(made, store.now.value.forField("风化", true)?.id)
        assertEquals(0xff102030.toInt(), store.now.value.colors["J"])
        // A file cut short, or gone wrong, leaves the app's own lists.
        done(run(WordActions.REMOVE, """{"list": "风化程度"}"""))
        assertEquals(WordActions.NO_LIST, failure(run(WordActions.REMOVE, """{"list": "风化程度"}""")))
        kept.writeText("""{"lists": [{"id""")
        begin()
        assertEquals(WordLists().all(true), store.now.value.all(true))
        assertEquals(WordActions.NO_AGE, failure(run(WordActions.PAINT, """{"age": "X"}""")))
    }

    @Test
    fun wordsComeOutOfTheCsvsPeopleHave() {
        // Excel in Chinese saves GBK, with a comma in quotes; the first row is what the column is called.
        assertEquals(2, done(run(WordActions.IMPORT, """{"list": "岩性", "path": ${file("一列.csv", "岩性\r\n\"含砾, 钙质砂岩\"\r\n\r\n灰岩\r\n鲕状灰岩\r\n", "GBK")}}""")).getValue("added").jsonPrimitive.int)
        assertEquals(listOf("含砾, 钙质砂岩", "鲕状灰岩"), words(WordLists.ROCKS).take(2))
        // One column without a head: all of it words. With a byte order mark.
        assertEquals(2, done(run(WordActions.IMPORT, """{"list": "地貌", "path": ${file("无头.csv", "\uFEFF阶地\n洪积扇\n")}}""")).getValue("added").jsonPrimitive.int)
        // One column under a name such as people give it: a heading, and said; a plain word is told as one.
        fun first(o: JsonObject) = listOf("added", "first", "first_is").map { o.getValue(it).jsonPrimitive.content }
        assertEquals(listOf("1", "岩性名称", "heading"), first(done(run(WordActions.IMPORT, """{"list": "地貌", "path": ${file("有头.csv", "岩性名称\n冲积扇\n")}}"""))))
        assertEquals(listOf("2", "漫滩", "word"), first(done(run(WordActions.IMPORT, """{"list": "地貌", "path": ${file("没头.csv", "漫滩\n牛轭湖\n")}}"""))))
        assertEquals(setOf("牛轭湖", "漫滩", "冲积扇", "阶地", "洪积扇"), store.now.value.all(true).single { it.name == "地貌" }.words.toSet())
        // Several columns: which one is asked, not guessed.
        val several = file("几列.csv", "代号;名称;备注\nD1;灰绿色砂岩;常见\nD2;;\n")
        assertEquals(WordActions.WHICH_COLUMN, failure(run(WordActions.IMPORT, """{"list": "岩性", "path": $several}""")))
        assertEquals(WordActions.WHICH_COLUMN, failure(run(WordActions.IMPORT, """{"list": "岩性", "path": $several, "column": "岩性"}""")))
        assertEquals(1, done(run(WordActions.IMPORT, """{"list": "岩性", "path": $several, "column": "名称"}""")).getValue("added").jsonPrimitive.int)
        assertEquals(WordActions.NO_WORDS, failure(run(WordActions.IMPORT, """{"list": "岩性", "path": ${file("空.csv", "\n\n")}}""")))
        // The assistant reads only the app's own folder.
        assertEquals("outside", failure(run(WordActions.IMPORT, """{"list": "岩性", "path": $several, "column": "名称"}""", Caller.AI)))
    }
}
