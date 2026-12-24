package org.geocrew.core.ai

import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive

/** What was said at a point: [values] of its fields, by name; [unsure] fields that were named, but with nothing that could be taken for their value. */
data class Dictated(val values: Map<String, JsonPrimitive>, val unsure: List<String>)

/** What is said to the app itself while points are dictated one after another; [CHANGE] is something put right in the last point, which has to be said anew. */
enum class Order { UNDO, AGAIN, STOP, CHANGE }

/**
 * Turns what is said at an outcrop, "灰岩，倾向120，倾角35，节理发育", into the values of a point, without a model: the
 * [fields] that are named with a number or a word, the words a field has already ([known]) without its name, and all that
 * is left into the field [notes], as it was said, so that nothing is lost. It is read back aloud at once: that, and not
 * a card, is where a mistake is noticed by someone in gloves, in the wind; so what is only half understood is no value,
 * but told ([Dictated.unsure]) and left in the notes: 泥质灰岩 is no 灰岩, "35到40" no 35, "三米五" no 3.
 */
class Dictation(fields: List<Pair<String, Takes>>, private val known: Map<String, Set<String>> = emptyMap(), private val notes: String? = null) {
    /** A field as it is [said]: 厚度 for one called 厚度(米), whose [unit] is 米. */
    private class Named(val field: String, val said: String, val unit: String?, val takes: Takes)

    private val byLength = fields.filter { it.second != Takes.OTHER }.flatMap { (field, takes) ->
        val inside = UNIT_OF.find(Normalizer.normalize(field, Normalizer.Form.NFKC))
        val unit = inside?.groupValues?.get(2)?.trim()
        listOfNotNull(Named(field, Normalizer.normalize(field, Normalizer.Form.NFKC), unit, takes), inside?.let { Named(field, it.groupValues[1].trim(), unit, takes) })
    }.let { all -> all.filter { n -> n.said.isNotEmpty() && all.count { it.said.equals(n.said, ignoreCase = true) } == 1 } }.sortedByDescending { it.said.length }

    // Where a bed dips to and how much, for "产状120，35", which names neither.
    private val attitude = Pair(
        fields.firstOrNull { (n, t) -> t in NUMBERS && ("倾向" in n || n.contains("dip direction", ignoreCase = true)) && "倾伏" !in n }?.first,
        fields.firstOrNull { (n, t) -> t in NUMBERS && ("倾角" in n || Regex("\\bdip\\b(?! dir)", RegexOption.IGNORE_CASE).containsMatchIn(n)) }?.first,
    ).takeIf { it.first != null && it.second != null }

    // The words of all fields that have a list or values, the longest first; one that two fields have says for neither.
    private val words: List<Pair<String, String>> = known.flatMap { (field, all) -> all.filter { it.trim().length >= 2 && field != notes }.map { it to field } }
        .groupBy { it.first.lowercase(Locale.ROOT) }.mapNotNull { (_, same) -> same.singleOrNull() }.sortedByDescending { it.first.length }

    fun read(said: String): Dictated {
        val text = Normalizer.normalize(said, Normalizer.Form.NFKC).replace('。', ',').replace('、', ',').replace(';', ',').replace(Regex("\\s+"), " ").trim()
        val values = LinkedHashMap<String, JsonPrimitive>()
        val unsure = LinkedHashSet<String>()
        val left = StringBuilder()
        var at = 0
        // Whether what comes now begins something: after a comma, at the start, after a value that was understood.
        var fresh = true
        while (at < text.length) {
            val rest = text.substring(at)
            val before = text.getOrNull(at - 1)
            val both = attitude?.takeIf { ATTITUDE.containsMatchIn(rest) }
            if (both != null) {
                val word = ATTITUDE.find(rest)!!.value
                val found = attitudeAt(rest.substring(word.length))
                if (found != null) {
                    values[both.first!!] = found.first
                    values[both.second!!] = found.second
                    unsure -= setOf(word.trim(), both.first!!, both.second!!)
                    at = text.length - found.third.length
                    fresh = true
                    continue
                }
                // "产状：倾向120，倾角35" names them next, and is no question.
                if (NUMERAL.containsMatchIn(rest.substring(word.length).trimStart(' ', ':', ',', '是', '为'))) unsure += word.trim()
                left.append(word)
                at += word.length
                fresh = false
                continue
            }
            val named = byLength.firstOrNull { begins(rest, it.said, before) }
            if (named != null) {
                val after = rest.substring(named.said.length)
                val found = if (named.takes == Takes.TEXT) worded(named.field, after) else measured(named, after)
                if (found != null) {
                    // Said twice, the later counts: "倾角35，倾角45" is somebody putting it right.
                    values[named.field] = found.first
                    unsure -= named.field
                    at = text.length - found.second.length
                    fresh = true
                    continue
                }
                if (named.field !in values) unsure += named.field
                left.append(rest, 0, named.said.length)
                at += named.said.length
                fresh = false
                continue
            }
            // Without its field's name only a word that stands by itself: "不是灰岩" and "泥质灰岩" say something else.
            val word = if (!fresh) null else words.firstOrNull { (w, f) -> f !in values && begins(rest, w, before) && ends(rest.substring(w.length)) }
            if (word != null) {
                values[word.second] = JsonPrimitive(word.first)
                at += word.first.length
                fresh = true
                continue
            }
            val c = text[at++]
            left.append(c)
            fresh = c == ',' || (fresh && c == ' ')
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

    // Whether a word is over where [rest] goes on: at the end, at a comma, before a field's name; between Chinese words at a gap.
    private fun ends(rest: String): Boolean {
        val next = rest.trimStart(' ')
        return next.isEmpty() || next.startsWith(',') || byLength.any { begins(next, it.said, ' ') } || (attitude != null && ATTITUDE.containsMatchIn(next)) || (rest.startsWith(' ') && next.first().code > 0x2E80)
    }

    // What a text field is given: a word it has, else what is said up to the next comma or field.
    private fun worded(field: String, after: String): Pair<JsonPrimitive, String>? {
        val said = LINK.find(after)?.let { after.substring(it.value.length) } ?: after
        known[field].orEmpty().filter { it.isNotBlank() && said.startsWith(it, ignoreCase = true) && ends(said.substring(it.length)) }.maxByOrNull { it.length }?.let { return JsonPrimitive(it) to said.substring(it.length) }
        val end = (0..said.length).first { i -> i == said.length || said[i] == ',' || byLength.any { n -> begins(said.substring(i), n.said, said.getOrNull(i - 1)) } }
        return said.substring(0, end).trim().takeIf { it.isNotEmpty() }?.let { JsonPrimitive(it) to said.substring(end) }
    }

    // The number said for a field, all of it, in the field's own unit; null when more of a number, or another unit, comes after.
    private fun measured(named: Named, after: String): Pair<JsonPrimitive, String>? {
        val whole = CHINESE.find(after)?.let { m ->
            val figures = m.groupValues[1].trimEnd('点')
            val n = big(figures) ?: return null
            val left = after.substring(m.value.length - (m.groupValues[1].length - figures.length))
            // "一百二十一组节理": 121, or 120 and one set?
            if (figures.last() in "一二两三四五六七八九" && figures.length > 1 && left.isNotEmpty() && left[0] in MEASURES) return null
            Heard.fits(named.field, named.takes, n)?.let { it to left }
        }
        val (value, left) = whole ?: Heard.numberAt(named.field, named.takes, after) ?: return null
        val angle = Heard.most(named.field) != null
        val rest = DEGREES.find(left)?.let { if (angle) left.substring(it.value.length) else return null } ?: left
        val unit = LENGTH.find(rest)
        val over = if (unit == null || angle) rest else {
            if (unitOf(unit.value) != unitOf(named.unit ?: "米")) return null
            rest.substring(unit.value.length)
        }
        return if (MORE.containsMatchIn(over)) null else value to over
    }

    // "120，35", "120度35度", "120∠35" and "一百二十度 三十五度": the direction and the dip, and what comes after.
    private fun attitudeAt(after: String): Triple<JsonPrimitive, JsonPrimitive, String>? {
        val (direction, dip) = attitude!!
        val one = numeral(after.trimStart(' ', ':', ',', '是', '为')) ?: return null
        val gap = GAP.find(one.second)?.value?.takeIf { it.isNotEmpty() } ?: return null
        val two = numeral(one.second.substring(gap.length)) ?: return null
        val rest = DEGREES.find(two.second)?.let { two.second.substring(it.value.length) } ?: two.second
        if (MORE.containsMatchIn(rest)) return null
        return Triple(Heard.fits(direction!!, Takes.NUMBER, one.first) ?: return null, Heard.fits(dip!!, Takes.NUMBER, two.first) ?: return null, rest)
    }

    private fun numeral(text: String): Pair<Double, String>? {
        val m = NUMERAL.find(text) ?: return null
        return (m.value.toDoubleOrNull() ?: big(m.value) ?: return null) to text.substring(m.value.length)
    }

    companion object {
        private val NUMBERS = setOf(Takes.NUMBER, Takes.WHOLE)
        private val LINK = Regex("^\\s*(?:是|为|:|= ?| is )?\\s*", RegexOption.IGNORE_CASE)
        private val UNIT_OF = Regex("^(.*?)\\s*\\(([^()]*)\\)$")
        private val ATTITUDE = Regex("^(?:产状|attitude )", RegexOption.IGNORE_CASE)
        private const val FIGURES = "零〇一二两三四五六七八九十百千万"
        private val NUMERAL = Regex("^(?:\\d+(?:\\.\\d+)?|[$FIGURES]+(?:点[零〇一二三四五六七八九]+)?)")
        private val CHINESE = Regex("^\\s*(?:是|为|:|=)?\\s*([$FIGURES][${FIGURES}点]*)")
        private val DEGREES = Regex("^\\s*(?:度|°|degrees?(?![a-z]))", RegexOption.IGNORE_CASE)
        private val GAP = Regex("^\\s*(?:度|°)?\\s*[,/∠-]?\\s*")
        private val LENGTH = Regex("^\\s*(?:公里|千米|厘米|公分|毫米|分米|米|kilomet(?:er|re)s?|centimet(?:er|re)s?|millimet(?:er|re)s?|met(?:er|re)s?|km|cm|mm|m)(?![a-z])", RegexOption.IGNORE_CASE)
        private const val MEASURES = "组条个层块段处遍次"

        // What makes the number before it another one, or a guess.
        private val MORE = Regex("^\\s*(?:[\\d$FIGURES]|点[零〇一二三四五六七八九\\d]|\\.\\d|到|至|或|多|几|来|-\\s*\\d|~|/\\s*\\d|(?:to|or|point|hundred|thousand|and a half|something)(?![a-z]))", RegexOption.IGNORE_CASE)

        private fun unitOf(said: String): String = when (said.trim().lowercase(Locale.ROOT)) {
            "米", "m", "meter", "meters", "metre", "metres" -> "m"
            "厘米", "公分", "cm", "centimeter", "centimeters", "centimetre", "centimetres" -> "cm"
            "毫米", "mm", "millimeter", "millimeters", "millimetre", "millimetres" -> "mm"
            "公里", "千米", "km", "kilometer", "kilometers", "kilometre", "kilometres" -> "km"
            else -> said.trim()
        }

        /** 一千二百三十五, 一千二 (1200), 零点五, 三万二千: up to a hundred million; null for what is no number, or could be two. */
        internal fun big(said: String): Double? {
            val (whole, part) = said.replace('〇', '零').replace('两', '二').split('点').let { if (it.size > 2) return null else it[0] to it.getOrNull(1) }
            val n = thousands(whole) ?: return null
            if (part == null) return n
            if (part.isEmpty() || part.any { it !in DIGITS }) return null
            return "${n.toLong()}.${part.map { DIGITS.indexOf(it) }.joinToString("")}".toDouble()
        }

        private const val DIGITS = "零一二三四五六七八九"

        private fun thousands(s: String): Double? {
            val at = s.indexOf('万')
            if (at >= 0) {
                val high = thousands(s.substring(0, at)) ?: return null
                val low = s.substring(at + 1)
                if (low.isEmpty()) return high * 10_000
                // 三万二 is 32 000, 三万零二 30 002.
                if (low.length == 1 && low[0] in DIGITS && low != "零") return high * 10_000 + DIGITS.indexOf(low[0]) * 1_000
                return high * 10_000 + (thousands(low.removePrefix("零")) ?: return null)
            }
            val k = s.indexOf('千')
            if (k < 0) return Heard.chinese(s)
            val high = s.substring(0, k).takeIf { it.length == 1 }?.let { DIGITS.indexOf(it[0]) }?.takeIf { it > 0 } ?: return null
            val low = s.substring(k + 1)
            if (low.isEmpty()) return high * 1_000.0
            if (low.length == 1 && low != "零") return DIGITS.indexOf(low[0]).takeIf { it > 0 }?.let { high * 1_000.0 + it * 100 }
            // 一千零五十 and 一千零五; without the 零 what follows is in hundreds.
            if (low.startsWith("零")) return Heard.chinese(low.drop(1))?.takeIf { it < 100 }?.let { high * 1_000 + it }
            return Heard.chinese(low)?.takeIf { it >= 100 }?.let { high * 1_000 + it }
        }

        private const val IT = "(?:这个?|那个?|刚才那?个?|刚刚那?个?|上一?个|最后一?个|刚才的|这)?(?:的)?(?:点)?"
        private const val AWAY = "(?:撤销|撤回|撤消|取消|删除|删掉|删|不要|去掉|作废|不算|不对|错|说错|记错|重来|重说|重新说)"
        private val ORDERS = listOf(
            Order.UNDO to Regex("$AWAY$IT|(?:把)?$IT$AWAY|undo(?: that| it| the last(?: one)?)?|(?:delete|remove|cancel)(?: that| it| the last(?: one)?)?|wrong|that's wrong|scratch that|no"),
            Order.AGAIN to Regex("再?(?:说|念|来)一?[遍次]|重复(?:一[遍次])?|没听清|什么|repeat(?: that)?|(?:say )?(?:that )?again|say again|what"),
            Order.STOP to Regex("结束|停止?|完|记完|不记|退出|好|好的|行|可以|就这样|不说|关闭|stop|done|finish(?:ed)?|that's all|that is all|exit|okay|ok"),
        )
        private val CHANGES = Regex("^(?:不对(?![称应着])|错了|说错了?|记错了?|改成|改为|更正|应该是|不是的?,|wrong\\b|no,|correction\\b|change (?:it|that) to\\b|make (?:it|that)\\b).+")

        /** What [said] tells the app to do, when that is all it says; null for the words of a point. */
        fun order(said: String): Order? {
            val words = Normalizer.normalize(said, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace('’', '\'').replace('。', ',').trim().trimEnd('.', '!', '?', ',', ' ')
            // "撤销吧", "好了", "结束了啊": what a word ends in when it is spoken.
            val bare = words.trimEnd('吧', '了', '啊', '呀', '啦', '呢', '嘛', '哦')
            return ORDERS.firstOrNull { (_, all) -> all.matches(words) || (bare.isNotEmpty() && all.matches(bare)) }?.first ?: Order.CHANGE.takeIf { CHANGES.containsMatchIn(words) }
        }
    }
}
