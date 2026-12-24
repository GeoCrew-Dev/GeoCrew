package org.geocrew.storage

import java.io.File
import java.nio.charset.Charset
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.files.Gbk
import org.geocrew.core.geology.Ages
import org.geocrew.core.geology.WordList
import org.geocrew.core.geology.WordLists

/** The phone's word lists in [file]: [now] is what they are, for the screens to follow. */
class WordStore(private val file: File) {
    private val state = MutableStateFlow(WordLists.of(file.takeIf { it.exists() }?.runCatching { readText() }?.getOrNull()))
    val now: StateFlow<WordLists> get() = state

    /** Writes [lists] beside the file first, so that one cut short leaves those before. */
    @Synchronized
    fun keep(lists: WordLists) {
        val part = File(file.path + ".part")
        file.parentFile?.mkdirs()
        part.writeText(lists.text())
        check(part.renameTo(file)) { "cannot write $file" }
        state.value = lists
    }
}

/** Words to pick instead of typing them, rocks and ages and the user's own, and the colours of ages: kept on this phone, for every project. */
class WordActions(private val store: WordStore, private val folder: File) {
    private class Tool(override val spec: ActionSpec, private val body: (Caller, JsonObject) -> ActionResult) : Action {
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(caller, params)
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    // The list called so, by its id or its name in either language.
    private fun find(name: String): WordList? = store.now.value.let { l -> (l.all(true) + l.all(false)).firstOrNull { it.id == name } ?: (l.all(true) + l.all(false)).firstOrNull { it.name.equals(name.trim(), ignoreCase = true) } }

    private fun noList(name: String) = ActionResult.Failed(NO_LIST, "there is no list $name; there are ${store.now.value.all(true).joinToString { it.name }}")

    private fun kept(lists: WordLists, more: Map<String, JsonPrimitive> = emptyMap()): ActionResult {
        store.keep(lists)
        return ActionResult.Done(JsonObject(more))
    }

    // With [words] in the list called [name], made when there is none.
    private fun added(name: String, words: List<String>, more: Map<String, JsonPrimitive> = emptyMap()): ActionResult {
        if (words.none { it.isNotBlank() }) return ActionResult.Failed(NO_WORDS, "there are no words to add")
        val before = store.now.value
        val found = find(name)
        val (lists, id) = if (found != null) before to found.id else before.make(name)
        val had = lists.list(id, true)?.words.orEmpty().size
        val now = lists.add(id, words)
        return kept(now, more + mapOf("list" to JsonPrimitive(id), "added" to JsonPrimitive(now.list(id, true)!!.words.size - had)))
    }

    private fun import(caller: Caller, p: JsonObject): ActionResult {
        val file = File(p.text("path")!!)
        // The assistant reads nothing but what is in the app's folder.
        if (caller != Caller.USER && !file.canonicalPath.startsWith(folder.canonicalPath + File.separator)) return ActionResult.Failed("outside", "$file is not in the GeoCrew folder")
        if (!file.isFile) return ActionResult.Failed("not_found", "there is no file $file")
        if (file.length() > BIGGEST) return ActionResult.Failed(TOO_BIG, "$file is larger than ${BIGGEST / 1024} KB")
        val rows = csv(textOf(file.readBytes()))
        val wide = rows.maxOfOrNull { it.size } ?: return ActionResult.Failed(NO_WORDS, "the file is empty")
        val head = rows.first().map { it.trim() }
        // Of several columns the user says which; of one its first row is a word like the others, unless it is what the column is called.
        val column = p.text("column")
        val at = when {
            column != null -> head.indexOf(column).takeIf { it >= 0 } ?: return ActionResult.Failed(WHICH_COLUMN, "there is no column $column; there are ${head.joinToString()}")
            wide > 1 -> return ActionResult.Failed(WHICH_COLUMN, "say which column holds the words: ${head.joinToString()}")
            else -> 0
        }
        val name = p.text("list")!!
        val called = wide > 1 || (listOf(find(name)?.name ?: name) + find(name)?.fields.orEmpty() + HEADINGS).any { it.equals(head[0], ignoreCase = true) }
        // Of a single column: what its first row was taken for, as it may have been the other.
        val first = if (wide > 1) emptyMap() else mapOf("first" to JsonPrimitive(head[0]), "first_is" to JsonPrimitive(if (called) "heading" else "word"))
        return added(name, rows.drop(if (called) 1 else 0).mapNotNull { it.getOrNull(at) }, first)
    }

    val actions: List<Action> = listOf(
        Tool(
            spec(
                LIST, "Word lists", "Lists the words to pick for text fields, such as rocks and geological ages, with the names of the fields each list is offered for, and the colours of ages the user changed",
                """{"language": {"type": "string", "enum": ["zh", "en"]}}""", "[]", """{"language": "zh"}""", Risk.VIEW,
            ),
        ) { _, p ->
            val lists = store.now.value
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("lists") {
                        for (l in lists.all(p.text("language") != "en")) addJsonObject {
                            put("id", l.id)
                            put("name", l.name)
                            putJsonArray("fields") { l.fields.forEach { add(it) } }
                            putJsonArray("words") { l.words.forEach { add(it) } }
                        }
                    }
                    putJsonArray("colors") { for ((code, c) in lists.colors) addJsonObject { put("age", code); put("color", "#%06x".format(c and 0xffffff)) } }
                },
            )
        },
        Tool(
            spec(
                ADD, "Add words", "Adds words to a word list, by its id or name; a list of a name there is none of yet is made, for the field of that name. Words it has already are left as they are",
                """{"list": {"type": "string"}, "words": {"type": "array", "items": {"type": "string"}}}""", """["list", "words"]""", """{"list": "岩性", "words": ["钙质砂岩"]}""",
            ),
        ) { _, p -> added(p.text("list") ?: return@Tool noList(""), p.strings("words")) },
        Tool(
            spec(
                REMOVE, "Remove words", "Takes words out of a word list, or without words the whole list; one of the app's own is then as it came. Values already in features stay",
                """{"list": {"type": "string"}, "words": {"type": "array", "items": {"type": "string"}}}""", """["list"]""", """{"list": "岩性", "words": ["煤"]}""",
            ),
        ) { _, p ->
            val list = find(p.text("list").orEmpty()) ?: return@Tool noList(p.text("list").orEmpty())
            kept(if ("words" in p) store.now.value.remove(list.id, p.strings("words").toSet()) else store.now.value.drop(list.id))
        },
        Tool(
            spec(
                IMPORT, "Words from a CSV", "Adds the words of a column of a CSV file (UTF-8 or GBK) to a word list, made when there is none of that name. column names the column by its first row; needed when there are several",
                """{"list": {"type": "string"}, "path": {"type": "string"}, "column": {"type": "string"}}""", """["list", "path"]""", """{"list": "岩性", "path": "/sdcard/GeoCrew/岩性.csv", "column": "名称"}""",
            ),
            ::import,
        ),
        Tool(
            spec(
                OFFER, "Fields of a word list", "Says for which fields a word list is offered, by the fields' names; none takes it from all of them",
                """{"list": {"type": "string"}, "fields": {"type": "array", "items": {"type": "string"}}}""", """["list", "fields"]""", """{"list": "岩性", "fields": ["岩性", "定名"]}""",
            ),
        ) { _, p ->
            val list = find(p.text("list").orEmpty()) ?: return@Tool noList(p.text("list").orEmpty())
            kept(store.now.value.offer(list.id, p.strings("fields")))
        },
        Tool(
            spec(
                PAINT, "Colour of an age", "Changes the colour units of a geological age are painted in when a layer is coloured by age, by the age's code (J, K, Q); without color it is the app's own again. Layers coloured before stay as they are",
                """{"age": {"type": "string"}, "color": {"type": "string", "pattern": "^#[0-9a-fA-F]{6}$"}}""", """["age"]""", """{"age": "J", "color": "#5dafd6"}""",
            ),
        ) { _, p ->
            val age = Ages.ALL.firstOrNull { it.code == p.text("age") } ?: return@Tool ActionResult.Failed(NO_AGE, "there is no age ${p.text("age")}; there are ${Ages.ALL.joinToString { it.code }}")
            kept(store.now.value.paint(age.code, p.text("color")?.let { c -> c.removePrefix("#").toLongOrNull(16)?.let { (0xff000000 or it).toInt() } ?: return@Tool ActionResult.Failed(NO_AGE, "$c is no colour") }))
        },
    )

    companion object {
        const val LIST = "words.list"
        const val ADD = "words.add"
        const val REMOVE = "words.remove"
        const val IMPORT = "words.import"
        const val OFFER = "words.offer"
        const val PAINT = "words.paint"

        /** Failure codes: no such list, nothing to add, a file with several columns or without the one named, a file too large, no such age. */
        const val NO_LIST = "no_such_list"
        const val NO_WORDS = "no_words"
        const val WHICH_COLUMN = "which_column"
        const val TOO_BIG = "file_too_big"
        const val NO_AGE = "no_such_age"

        /** The first row of a CSV [file], what its columns are called; none for one that is empty or too large. */
        fun columns(file: File): List<String> = if (file.length() > BIGGEST) emptyList() else csv(textOf(file.readBytes())).firstOrNull().orEmpty()

        // What a column of words is often called, whatever the list is.
        private val HEADINGS = listOf("名称", "岩性名称", "地层名称", "岩石名称", "词", "词条", "name", "names", "word", "words", "term")

        private const val BIGGEST = 2L * 1024 * 1024

        private fun spec(id: String, name: String, description: String, properties: String, required: String, example: String, risk: Risk = Risk.EDIT) = ActionSpec(
            id, name, description, Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": $required, "properties": $properties}""").jsonObject,
            risk, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        /** A text file's [bytes] as text: with a byte order mark as it says, else GBK where only that fits, else UTF-8. */
        internal fun textOf(bytes: ByteArray): String = when {
            bytes.size >= 2 && bytes[0] == 0xff.toByte() && bytes[1] == 0xfe.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 3 && bytes[0] == 0xef.toByte() && bytes[1] == 0xbb.toByte() && bytes[2] == 0xbf.toByte() -> String(bytes, 3, bytes.size - 3)
            Gbk.likely(sequenceOf(bytes)) -> String(bytes, Charset.forName("GBK"))
            else -> String(bytes)
        }

        /** The rows of a CSV's [text], blank ones left out: parted by commas, semicolons or tabs, whichever its first row has, with "a ""quoted"" word, comma and all". */
        internal fun csv(text: String): List<List<String>> {
            val first = text.lineSequence().firstOrNull { it.isNotBlank() } ?: return emptyList()
            val mark = listOf('\t', ';', ',').firstOrNull { it in first } ?: ','
            val rows = ArrayList<List<String>>()
            var row = ArrayList<String>()
            val cell = StringBuilder()
            var quoted = false
            fun endCell() { row += cell.toString().trim(); cell.clear() }
            fun endRow() { endCell(); if (row.any { it.isNotEmpty() }) rows += row; row = ArrayList() }
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
                    c == '"' && (quoted || cell.isBlank()) -> quoted = !quoted
                    quoted -> cell.append(c)
                    c == mark -> endCell()
                    c == '\n' -> endRow()
                    c != '\r' -> cell.append(c)
                }
                i++
            }
            endRow()
            return rows
        }
    }
}
