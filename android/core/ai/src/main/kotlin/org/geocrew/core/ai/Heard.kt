package org.geocrew.core.ai

import java.text.Normalizer
import java.util.Locale
import kotlin.math.floor
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** How much the assistant may do without asking first (ADR 0011); the strictest is what the app comes with. */
enum class Trust {
    /** Everything is asked about. */
    ASK,

    /** Not what only changes how the map looks: layers shown or hidden, and where the map is. */
    LOOK,

    /** Nor new values in the feature chosen on the map. */
    SMALL,
    ;

    /** Whether [action] may be done without asking, once two have understood the same by it ([Heard.same]). */
    fun lets(action: String): Boolean = when (action) {
        Heard.DISPLAY, Heard.SHOW_ALL, Heard.GO_TO -> this >= LOOK
        Heard.VALUES -> this >= SMALL
        else -> false
    }

    companion object {
        fun of(name: String?): Trust = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: ASK
    }
}

/** An action with its parameters, as the words were heard. */
data class Call(val action: String, val params: JsonObject)

/** What a field takes, for the values said for it. */
enum class Takes { WHOLE, NUMBER, TEXT, OTHER }

/** What the words may name: the project's [layers], [others] that go by names too (rasters, basemaps, groups), and the feature [chosen] on the map. */
class Around(val layers: List<String>, val others: Set<String> = emptySet(), val chosen: Chosen? = null) {
    /** Feature [fid] of [layer]; [known] holds, by field, the values its layer has or is offered: what these words can only mean. */
    class Chosen(val layer: String, val fid: Long, val fields: List<Pair<String, Takes>>, val known: Map<String, Set<String>> = emptyMap())
}

/**
 * Reads the few plainest things people ask for by fixed patterns, without a model: layers shown and hidden, the map
 * moved, values given to the chosen feature. Something is done without asking only when this reader and the model
 * understand the same by it (ADR 0011), so what this one gets wrong bounds what can go wrong: it reads whole
 * sentences only, every word of which it knows, and gives null for all others (a "don't", an "if", a question, a
 * name that is not there or could be two things). So a text is taken for a field only when the layer has it already,
 * is in quotes or is a number like D012: "change the name to red" may be about its colour. How often it is wrong is measured with the sentences of
 * said.tsv (HeardTest).
 */
class Heard(private val around: Around) {
    /** What [said] asks for, or null when it is not one of the plain things or not sure. */
    fun read(said: String): List<Call>? {
        val text = plain(said) ?: return null
        // Each pattern that fits all of the sentence, whichever the language; two that differ are a doubt.
        return listOfNotNull(layers(text), view(text), values(text)).distinct().singleOrNull()
    }

    // Full-width signs as plain ones, one space between words, no full stop. Null for a question, or what is too long to be plain.
    private fun plain(said: String): String? {
        val text = Normalizer.normalize(said, Normalizer.Form.NFKC).replace('’', '\'').replace(Regex("\\s+"), " ").trim().trimEnd('。', '.', '!', '~', ' ', ';')
        // Small and large letters are matched alike, place by place.
        return text.takeIf { it.isNotEmpty() && it.length <= LONGEST && '?' !in it && it.lowercase(Locale.ROOT).length == it.length }
    }

    // ---- Layers ----

    // A name as people say it: 野外点2 for "野外点 2"; the longest first, so that 野外点 is not found in it.
    private val byName: Map<String, String?> = (around.layers + around.others).groupBy(::key).mapValues { (_, same) -> same.singleOrNull()?.takeIf { it in around.layers } }
    private val anyName = byName.keys.sortedByDescending { it.length }.joinToString("|") { n -> n.map { Regex.escape(it.toString()) }.joinToString("\\s*") }.ifEmpty { "(?!)" }

    private fun key(name: String) = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT).filterNot(Char::isWhitespace)

    private val list = "((?:the )?(?:$anyName)\\s*$LAYER?(?:(?:\\s*(?:、|,(?: and )?|和|跟|与|以及| and )\\s*)(?:the )?(?:$anyName)\\s*$LAYER?)*)"
    private val one = Regex("(?:the )?($anyName)\\s*($LAYER?)", RegexOption.IGNORE_CASE)

    private fun full(pattern: String) = Regex("^$pattern$", RegexOption.IGNORE_CASE)

    private val hidden = listOf(
        "$PLEASE(?:把|将)\\s*$list\\s*都?先?(?:隐藏|关掉|关闭|关|藏|收)$DONE", "$PLEASE(?:隐藏|关掉|关闭)(?:一下|掉)?\\s*$list", "$PLEASE$list\\s*都?先?(?:隐藏|关掉|关闭|关|藏)$SOFT",
        "$PLEASE(?:不要|别)再?显示\\s*$list(?:了|吧)?", "$PLEASE$list\\s*都?先?(?:不要|别)再?显示(?:了|吧)?",
        "$KINDLY(?:hide|turn off|switch off|(?:don't|do not|stop) show(?:ing)?) $list$THANKS", "$KINDLY(?:turn|switch) $list off$THANKS",
    ).map(::full)
    private val shown = listOf(
        "$PLEASE(?:把|将)\\s*$list\\s*都?先?(?:重新)?(?:显示|打开|开|亮)$DONE", "$PLEASE(?:重新)?(?:显示|打开)(?:一下|出)?\\s*$list", "$PLEASE$list\\s*都?先?(?:重新)?(?:显示|打开|开|亮)$SOFT",
        "$KINDLY(?:show(?: me)?|turn on|switch on|unhide|bring back) $list$THANKS", "$KINDLY(?:turn|switch) $list on$THANKS",
    ).map(::full)

    private fun layers(text: String): List<Call>? {
        fun named(patterns: List<Regex>, visible: Boolean): List<Call>? {
            // Read two ways, such as with a layer called "关闭的矿井", it has to come to the same.
            val lists = patterns.mapNotNull { it.find(text) }.map { m -> namesIn(m.groupValues[1]) ?: return null }.distinct()
            return lists.singleOrNull()?.map { n -> Call(DISPLAY, buildJsonObject { put("layer", n); put("visible", visible) }) }
        }
        return listOfNotNull(named(hidden, false), named(shown, true)).singleOrNull()
    }

    private fun namesIn(said: String): List<String>? {
        val names = one.findAll(said).toList().map { m ->
            val name = key(m.groupValues[1])
            // "泉点图层" may be 泉点, or one called just so.
            if (m.groupValues[2].isNotEmpty() && name + key(m.groupValues[2]) in byName) return null
            if (ENDS.replace(name, "").let { it != name && it in byName }) return null
            byName[name] ?: return null
        }
        return names.takeIf { it.isNotEmpty() && it.distinct().size == it.size }
    }

    // ---- Where the map is ----

    private fun view(text: String): List<Call>? {
        if (ALL.any { it.matches(text) }) return listOf(Call(SHOW_ALL, JsonObject(emptyMap())))
        val (m, how) = GO.firstNotNullOfOrNull { (r, how) -> r.find(text)?.let { it to how } } ?: return null
        val (first, second) = m.groupValues.drop(1).map(String::toDouble)
        val (x, y) = if (how == NORTH_FIRST) second to first else first to second
        // Two bare numbers are longitude and latitude only where the first can be nothing else.
        if (x > 180 || y > 90 || (how == BARE && x <= 90)) return null
        return listOf(Call(GO_TO, buildJsonObject { put("longitude", x); put("latitude", y) }))
    }

    // ---- Values of the chosen feature ----

    private val fields: List<Pair<String, Takes>> = around.chosen?.fields.orEmpty().sortedByDescending { it.first.length }

    private fun values(text: String): List<Call>? {
        val chosen = around.chosen ?: return null
        val start = START.find(text) ?: return null
        val asked = start.groupValues[1].isNotEmpty()
        var rest = text.substring(start.range.last + 1)
        val said = LinkedHashMap<String, JsonPrimitive>()
        while (true) {
            // The first goes by the longest name that fits: "dip direction" is not "dip".
            val (name, takes) = fields.firstOrNull { (n, _) -> rest.startsWith(n, ignoreCase = true) && !(n.last().isAscii() && rest.getOrNull(n.length)?.let { it.isAscii() && it.isLetter() } == true) } ?: return null
            // Two that differ in case only cannot be told apart by what is said.
            if (fields.count { it.first.equals(name, ignoreCase = true) } > 1 || name in said) return null
            rest = rest.substring(name.length)
            OF_THIS.find(rest)?.let { rest = rest.substring(it.value.length) }
            val (value, left) = (if (takes == Takes.TEXT) words(name, rest) else if (takes == Takes.OTHER) null else number(name, takes, rest, asked)) ?: return null
            said[name] = value
            if (left.isEmpty()) break
            rest = left
        }
        return listOf(Call(VALUES, buildJsonObject { put("layer", chosen.layer); put("fid", chosen.fid); putJsonObject("values") { said.forEach { (k, v) -> put(k, v) } } }))
    }

    // What follows a value: nothing, or a sign or "and" and then another field, from which it goes on.
    private fun after(rest: String): String? {
        if (rest.isEmpty()) return ""
        val next = NEXT.find(rest)?.let { rest.substring(it.value.length) } ?: return null
        return next.takeIf { n -> fields.any { n.startsWith(it.first, ignoreCase = true) } }
    }

    private fun number(field: String, takes: Takes, rest: String, asked: Boolean): Pair<JsonPrimitive, String>? {
        // "set dip 35" and "dip 35" are both said, "dip to 35" is not.
        if (!asked && rest.trimStart().startsWith("to ", ignoreCase = true)) return null
        val (value, left) = numberAt(field, takes, rest) ?: return null
        return value to (after(ENDING.replace(left, "")) ?: return null)
    }

    private fun words(field: String, rest: String): Pair<JsonPrimitive, String>? {
        val m = MADE.find(rest) ?: return null
        val all = rest.substring(m.value.length)
        // In quotes it is what it is, whatever the words.
        QUOTED.find(all)?.let { q -> return JsonPrimitive(q.groupValues[1].trim()) to (after(ENDING.replace(all.substring(q.value.length), "")) ?: return null) }
        // One the layer has, the longest that is said, as it is written there; else a number like D012 or ZK2-1.
        val value = around.chosen?.known?.get(field).orEmpty().filter { it.isNotBlank() && all.startsWith(it, ignoreCase = true) }.maxByOrNull { it.length } ?: CODE.find(all)?.value ?: return null
        val left = all.substring(value.length)
        // Limestones is not limestone.
        if (value.last().isAscii() && left.firstOrNull()?.let { it.isAscii() && it.isLetterOrDigit() } == true) return null
        return JsonPrimitive(value) to (after(ENDING.replace(left, "")) ?: return null)
    }

    private fun Char.isAscii() = code < 0x80

    companion object {
        const val DISPLAY = "layer.display"
        const val SHOW_ALL = "map.show_all"
        const val GO_TO = "map.go_to"
        const val VALUES = "feature.values"

        // A plain request is short; a longer one has more in it than these patterns know.
        private const val LONGEST = 60

        private const val LAYER = "(?:图层|那层|这层|层|layers?)"
        private val ENDS = Regex("$LAYER$")
        private const val PLEASE = "(?:(?:请|麻烦|帮我|帮忙|给我|先|再)\\s*)*"
        // After 把…: 关了 is a request. After the name alone it is as likely what has happened: 泉点关了.
        private const val DONE = "(?:一下|掉|起来|出来|上|了|吧)*"
        private const val SOFT = "(?:一下|掉|起来|出来)*吧?"
        private const val KINDLY = "(?:(?:please|can you|could you|now),? )*"
        private const val THANKS = "(?:,? (?:please|now|again|for me))*"

        private val ALL = listOf(
            "$PLEASE(?:看|回到|显示|缩放到|缩到|地图显示)?全图", "$PLEASE(?:看|缩放到|缩到)全部", "${KINDLY}zoom (?:out )?to (?:everything|all|the full extent|full extent)$THANKS", "${KINDLY}fit everything(?: on the map)?$THANKS",
        ).map { Regex("^$it$", RegexOption.IGNORE_CASE) }

        private const val N = "\\d{1,3}(?:\\.\\d+)?"
        private const val TO = "(?:到|去|跳到|定位到|把?地图移到)\\s*"
        private const val EAST_FIRST = 0
        private const val NORTH_FIRST = 1
        private const val BARE = 2
        private val GO = listOf(
            "$PLEASE${TO}东经\\s*($N)\\s*(?:度|°)?[, ]*北纬\\s*($N)\\s*(?:度|°)?" to EAST_FIRST, "$PLEASE$TO($N)\\s*[, ]\\s*($N)" to BARE,
            "$KINDLY(?:go|jump|move the map) to ($N) ?°? ?N,? ($N) ?°? ?E$THANKS" to NORTH_FIRST, "$KINDLY(?:go|jump|move the map) to ($N)(?:, ?| )($N)$THANKS" to BARE,
        ).map { (p, how) -> Regex("^$p$", RegexOption.IGNORE_CASE) to how }

        // What may come before the first field: a request, and that it is this one.
        private val START = Regex("^(?:$KINDLY(set|change|make) (?:the |its |this point's )?|$PLEASE(?:把|将)?\\s*(?:(?:这个点|这条线|这个面|这里|它|该点)的?)?\\s*)", RegexOption.IGNORE_CASE)
        private val OF_THIS = Regex("^ of this (?:point|line|area|feature)", RegexOption.IGNORE_CASE)
        private const val MAKE = "改成|改为|设为|设成|设置为|填成|填为|填|写成"

        // Longer words first: 一百二十 is not 一百.
        private val NUMBER = Regex("^\\s*(?:$MAKE|是|为|:|=| to | is )?\\s*(-?\\d+(?:\\.\\d+)?(?![\\d.])|[零〇一二两三四五六七八九十百]+|(?:zero|(?:${TENS.keys.joinToString("|")})(?:[- ](?:${ONES.keys.joinToString("|")}))?|${ONES.keys.sortedByDescending { it.length }.joinToString("|")})(?![a-z]))", RegexOption.IGNORE_CASE)
        private val DEGREES = Regex("^\\s*(?:度|°|degrees?(?![a-z]))", RegexOption.IGNORE_CASE)
        private val MADE = Regex("^\\s*(?:(?:$MAKE)\\s*| to )", RegexOption.IGNORE_CASE)
        private val QUOTED = Regex("^[\"“'‘「]([^\"“”'‘’「」]{1,60})[\"”'’」]")
        private val ENDING = Regex("吧$|(?:,? (?:please|now|for me))+$", RegexOption.IGNORE_CASE)
        private val NEXT = Regex("^\\s*(?:[,、;]\\s*(?:and )?| and |)\\s*(?:把|将|the )?\\s*", RegexOption.IGNORE_CASE)
        private val CODE = Regex("^[a-z]{1,4}-?\\d{1,6}(?:-\\d{1,4})?(?![\\w-])", RegexOption.IGNORE_CASE)

        /** The number said at the beginning of [rest] for [field], as "是35度", "改成三十五" or " to 35", and what comes after it; null for none, or one the field cannot have. */
        internal fun numberAt(field: String, takes: Takes, rest: String): Pair<JsonPrimitive, String>? {
            val m = NUMBER.find(rest) ?: return null
            val said = m.groupValues[1]
            val n = said.toDoubleOrNull() ?: chinese(said) ?: english(said) ?: return null
            var left = rest.substring(m.value.length)
            DEGREES.find(left)?.let { if (most(field) == null) return null else left = left.substring(it.value.length) }
            return fits(field, takes, n)?.let { it to left }
        }

        /** [n] as a value of [field]; null for one it cannot have: a dip of 95 or a direction of 400 was heard, or said, wrong. */
        internal fun fits(field: String, takes: Takes, n: Double): JsonPrimitive? {
            val most = most(field)
            if (most != null && (n < 0 || n > most)) return null
            val whole = n == floor(n) && n in -1e15..1e15
            if (takes == Takes.WHOLE && !whole) return null
            return if (whole) JsonPrimitive(n.toLong()) else JsonPrimitive(n)
        }

        // The most an angle can be, by what its field is called; null for a field that is none.
        internal fun most(field: String): Double? {
            val f = field.lowercase(Locale.ROOT)
            return when {
                listOf("倾向", "走向", "方位", "倾伏向", "direction", "strike", "azimuth", "bearing", "trend").any { it in f } -> 360.0
                listOf("倾角", "倾伏角", "dip", "plunge").any { it in f } -> 90.0
                else -> null
            }
        }

        private const val DIGITS = "零一二三四五六七八九"

        // 三十五, 一百零五, 一百二 (120) and 一二〇, up to 999. 三五 is no 35: it may be three to five.
        internal fun chinese(said: String): Double? {
            val s = said.replace('〇', '零').replace('两', '二')
            if (s.none { it == '十' || it == '百' }) return s.map { DIGITS.indexOf(it).takeIf { d -> d >= 0 } ?: return null }.takeIf { it.size == 1 || it.size == 3 }?.joinToString("")?.toDouble()
            val m = Regex("^(?:([一二三四五六七八九])百)?(零?)(?:([一二三四五六七八九]?)(十))?([一二三四五六七八九]?)$").find(s) ?: return null
            val (hundreds, zero, tens, ten, ones) = m.destructured
            fun d(x: String) = if (x.isEmpty()) 0 else DIGITS.indexOf(x)
            // 一百五 is 150, 一百零五 is 105.
            if (hundreds.isNotEmpty() && ten.isEmpty() && zero.isEmpty() && ones.isNotEmpty()) return d(hundreds) * 100.0 + d(ones) * 10
            if (zero.isNotEmpty() && (hundreds.isEmpty() || ten.isNotEmpty() || ones.isEmpty())) return null
            return d(hundreds) * 100.0 + (if (ten.isEmpty()) 0 else if (tens.isEmpty()) 10 else d(tens) * 10) + d(ones)
        }

        private val ONES: Map<String, Int> get() = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen").mapIndexed { i, w -> w to i + 1 }.toMap()
        private val TENS: Map<String, Int> get() = listOf("twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety").mapIndexed { i, w -> w to (i + 2) * 10 }.toMap()

        private fun english(said: String): Double? {
            val s = said.lowercase(Locale.ROOT)
            if (s == "zero") return 0.0
            ONES[s]?.let { return it.toDouble() }
            val parts = s.split('-', ' ')
            val tens = TENS[parts[0]] ?: return null
            return tens + (parts.getOrNull(1)?.let { ONES[it] ?: return null } ?: 0).toDouble()
        }

        /**
         * Whether the model's [steps] are the same as what was [heard]: the same actions with the same parameters, in any
         * order, a number the same however it is written. What the model left out or put in besides is a difference.
         */
        fun same(heard: List<Call>, steps: List<Step>): Boolean {
            if (heard.size != steps.size) return false
            val left = steps.map { it.action to told(it.params) }.toMutableList()
            return heard.all { left.remove(it.action to told(it.params)) }
        }

        private fun told(params: JsonObject): Map<String, Any?> = params.mapValues { (_, v) ->
            when (v) {
                is JsonObject -> told(v)
                is JsonPrimitive -> v.contentOrNull?.let { it.trim().toDoubleOrNull()?.takeIf { n -> n.isFinite() } ?: it.trim() }
                else -> v.toString()
            }
        }
    }
}
