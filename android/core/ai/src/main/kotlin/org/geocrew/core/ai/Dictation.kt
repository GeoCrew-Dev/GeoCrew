package org.geocrew.core.ai

import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive

/** What was said at a point: [values] of its fields, by name; [unsure] fields that were named, but with nothing that could be taken for their value. */
data class Dictated(val values: Map<String, JsonPrimitive>, val unsure: List<String>)

/** What is said to the app itself while points are dictated one after another. */
enum class Order { UNDO, AGAIN, STOP }

/**
 * Turns what is said at an outcrop, "灰岩，倾向120，倾角35，节理发育", into the values of a point, without a model: the
 * [fields] that are named with a number or a word, the words a field has already ([known]) without its name, and all that
 * is left into the field [notes], as it was said, so that nothing is lost. It is read back aloud at once: that, and not
 * a card, is where a mistake is noticed by someone in gloves.
 */
class Dictation(fields: List<Pair<String, Takes>>, private val known: Map<String, Set<String>> = emptyMap(), private val notes: String? = null) {
    private val byLength = fields.filter { it.second != Takes.OTHER }.sortedByDescending { it.first.length }

    // The words of all fields that have a list or values, the longest first; one that two fields have says for neither.
    private val words: List<Pair<String, String>> = known.flatMap { (field, all) -> all.filter { it.trim().length >= 2 && field != notes }.map { it to field } }
        .groupBy { it.first.lowercase(Locale.ROOT) }.mapNotNull { (_, same) -> same.singleOrNull() }.sortedByDescending { it.first.length }

    fun read(said: String): Dictated {
        val text = Normalizer.normalize(said, Normalizer.Form.NFKC).replace('。', ',').replace('、', ',').replace(';', ',').replace(Regex("\\s+"), " ").trim()
        val values = LinkedHashMap<String, JsonPrimitive>()
        val unsure = LinkedHashSet<String>()
        val left = StringBuilder()
        var at = 0
        while (at < text.length) {
            val rest = text.substring(at)
            val named = byLength.firstOrNull { (n, _) -> begins(rest, n, text.getOrNull(at - 1)) }
            if (named != null) {
                val (field, takes) = named
                val after = rest.substring(field.length)
                val found = if (takes == Takes.TEXT) worded(field, after) else Heard.numberAt(field, takes, after)
                if (found != null) {
                    // Said twice, the later counts: "倾角35，倾角45" is somebody putting it right.
                    values[field] = found.first
                    unsure -= field
                    at = text.length - found.second.length
                    continue
                }
                if (field !in values) unsure += field
                left.append(rest, 0, field.length)
                at += field.length
                continue
            }
            val word = words.firstOrNull { (w, f) -> f !in values && begins(rest, w, text.getOrNull(at - 1)) }
            if (word != null) {
                values[word.second] = JsonPrimitive(word.first)
                at += word.first.length
                continue
            }
            left.append(text[at++])
        }
        val more = left.toString().split(',').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(if (left.any { it.code > 0x2E80 }) "，" else ", ")
        if (more.isNotEmpty() && notes != null) values[notes] = JsonPrimitive(listOfNotNull(values[notes]?.content, more).joinToString("，"))
        return Dictated(values, unsure.toList())
    }

    // Whether [rest] begins with [word], and not in the middle of a longer one of letters.
    private fun begins(rest: String, word: String, before: Char?): Boolean {
        if (!rest.startsWith(word, ignoreCase = true)) return false
        fun letter(c: Char?) = c != null && c.code < 0x250 && c.isLetterOrDigit()
        return !(letter(before) && letter(word.first())) && !(letter(word.last()) && letter(rest.getOrNull(word.length)))
    }

    // What a text field is given: a word it has, else what is said up to the next comma or field.
    private fun worded(field: String, after: String): Pair<JsonPrimitive, String>? {
        val said = LINK.find(after)?.let { after.substring(it.value.length) } ?: after
        known[field].orEmpty().filter { it.isNotBlank() && said.startsWith(it, ignoreCase = true) }.maxByOrNull { it.length }?.let { return JsonPrimitive(it) to said.substring(it.length) }
        val end = (0..said.length).first { i -> i == said.length || said[i] == ',' || byLength.any { (n, _) -> begins(said.substring(i), n, said.getOrNull(i - 1)) } }
        return said.substring(0, end).trim().takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it) to said.substring(end) }
    }

    companion object {
        private val LINK = Regex("^\\s*(?:是|为|:|= ?| is )?\\s*", RegexOption.IGNORE_CASE)

        private val ORDERS = mapOf(
            Order.UNDO to setOf("撤销", "删掉", "不对", "错了", "重来", "删掉这个", "删掉刚才那个", "删掉上一个", "撤销上一个", "undo", "delete that", "delete it", "wrong", "scratch that"),
            Order.AGAIN to setOf("再说一遍", "重复", "没听清", "repeat", "say again", "say that again"),
            Order.STOP to setOf("结束", "停", "停止", "完了", "记完了", "不记了", "退出", "stop", "done", "finish", "that's all"),
        )

        /** What [said] tells the app to do, when that is all it says; null for the words of a point. */
        fun order(said: String): Order? {
            val words = Normalizer.normalize(said, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim().trimEnd('。', '.', '!', ',', ' ').replace('’', '\'')
            return ORDERS.entries.firstOrNull { words in it.value }?.key
        }
    }
}
