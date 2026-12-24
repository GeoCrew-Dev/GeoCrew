package org.geocrew.core.project.places

import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import java.util.Locale
import java.util.PriorityQueue
import java.util.concurrent.ConcurrentHashMap
import org.geocrew.core.project.Places

/**
 * How Chinese names are typed in Latin letters: 华山 is "hs" and "huashan".
 * [say] gives a character's reading, tones and all; null for one it has none
 * for. The phone knows one reading each: for those that places are often read
 * by another way, the first letters of both are taken ([ALSO]).
 */
class Pinyin(private val say: (Char) -> String?) {
    private val known = ConcurrentHashMap<Char, String>()

    /** What [name] may be typed as: its first letters, and its whole reading; nothing for a name without Chinese in it. */
    fun of(name: String): List<String> {
        if (name.none { it.isHan() }) return emptyList()
        var firsts = listOf("")
        val whole = StringBuilder()
        for (c in name.take(LONGEST)) {
            if (!c.isHan()) {
                if (c.isLetterOrDigit()) {
                    firsts = firsts.map { it + c.lowercaseChar() }
                    whole.append(c.lowercaseChar())
                }
                continue
            }
            val read = known.getOrPut(c) { plain(say(c)) }
            whole.append(read)
            val letters = (read.take(1) + ALSO[c].orEmpty()).toSet()
            if (letters.isEmpty()) continue
            firsts = if (firsts.size * letters.size > MOST) firsts.map { it + letters.first() } else firsts.flatMap { f -> letters.map { f + it } }
        }
        return (firsts + whole.toString()).filter { it.isNotEmpty() }.distinct()
    }

    // hàn is han, and lǜ is lv as it is typed.
    private fun plain(read: String?): String = Normalizer.normalize(read.orEmpty().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace("u\u0308", "v").replace(Regex("u(\\p{M})\u0308|u\u0308"), "v").filter { it in 'a'..'z' }

    private companion object {
        const val LONGEST = 40
        const val MOST = 8

        // The first letters of a character's readings in names of places: 重庆 and 重山, 长安 and 长子, 乐山 and 乐清, 番禺, 蚌埠, 六安, 东阿, 莘县, 单县…
        val ALSO = mapOf(
            '重' to "cz", '长' to "cz", '厦' to "xs", '乐' to "ly", '行' to "hx", '朝' to "cz", '蚌' to "b", '单' to "ds", '番' to "pf", '阿' to "ae",
            '车' to "cj", '尉' to "wy", '蔚' to "wy", '召' to "zs", '泊' to "bp", '浚' to "jx", '莘' to "xs", '陂' to "bp", '埔' to "pb", '堡' to "bp",
            '铅' to "qy", '歙' to "xs", '涡' to "gw", '枞' to "zc", '藏' to "zc", '卡' to "kq", '尾' to "wy", '六' to "l", '台' to "t", '解' to "jx",
            '洗' to "x", '荥' to "xy", '亳' to "b", '郯' to "t", '浒' to "hx", '氏' to "sz", '柏' to "b", '繁' to "fp", '会' to "hk", '盛' to "sc",
            '曾' to "zc", '沈' to "sc", '石' to "s", '勒' to "l", '丽' to "l", '龟' to "gq", '枸' to "gj", '汤' to "ts", '率' to "ls", '什' to "s",
            '调' to "dt", '弹' to "dt", '降' to "jx", '校' to "xj", '贾' to "jg", '仇' to "qc", '区' to "qo", '圩' to "wx", '咀' to "zj", '沱' to "t",
        )
    }
}

/**
 * Many places by name in a file that is looked through as it lies, a line to
 * a place, what it may be typed as first: a million of them take some tens of
 * megabytes on the storage and nothing in memory.
 */
object PlaceIndex {
    /** Writes [place] to [out], to be found as [pinyin] reads it too. */
    fun write(out: OutputStream, place: PlaceName, pinyin: Pinyin) {
        val names = listOf(place.name) + place.others
        val keys = (names + names.flatMap(pinyin::of)).map { clean(it).lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.distinct()
        out.write("|${keys.joinToString("|")}|\t${clean(place.name)}\t${clean(place.kind)}\t${place.longitude}\t${place.latitude}\n".toByteArray())
    }

    private fun clean(text: String) = text.map { if (it == '|' || it < ' ') ' ' else it }.joinToString("").trim()

    /** A place [find] found, how well its name fits what was typed: the name itself (0), its beginning (1), or somewhere in it (2). */
    data class Hit(val place: PlaceName, val fit: Int)

    /**
     * The [most] places of [indexes] that best fit [text]: the name itself
     * before those that begin so, and these before those with it somewhere;
     * among as good ones, the nearest to [near] (longitude and latitude). All
     * the words of [text] must be there. [go] is asked now and then, and false
     * ends it with what there is.
     */
    fun find(indexes: List<InputStream>, text: String, near: Pair<Double, Double>?, most: Int, go: () -> Boolean = { true }): List<Hit> {
        val words = text.lowercase(Locale.ROOT).split(' ', '　', ',', '，').map { clean(it).toByteArray() }.filter { it.isNotEmpty() }
        if (words.isEmpty() || most < 1) return emptyList()
        class Found(val hit: Hit, val away: Double)
        val order = compareBy<Found>({ it.hit.fit }, { it.away }, { it.hit.place.name.length })
        val best = PriorityQueue(most + 1, order.reversed())
        for (index in indexes) lines(index, go) { bytes, from, to ->
            val fit = fit(bytes, from, to, words)
            if (fit >= 0) {
                val place = read(String(bytes, from, to - from, Charsets.UTF_8))
                if (place != null) {
                    best += Found(Hit(place, fit), near?.let { (x, y) -> Places.metresBetween(x, y, place.longitude, place.latitude) } ?: 0.0)
                    if (best.size > most) best.poll()
                }
            }
        }
        return best.sortedWith(order).map { it.hit }
    }

    // Gives [take] each line of [from], as where it is in some bytes: they are read a piece at a time.
    private inline fun lines(from: InputStream, go: () -> Boolean, take: (ByteArray, Int, Int) -> Unit) {
        var bytes = ByteArray(PIECE)
        var had = 0
        while (go()) {
            if (had == bytes.size) bytes = bytes.copyOf(bytes.size * 2)
            val more = from.read(bytes, had, bytes.size - had)
            if (more < 0) break
            val size = had + more
            var start = 0
            for (i in had until size) if (bytes[i] == END) {
                take(bytes, start, i)
                start = i + 1
            }
            bytes.copyInto(bytes, 0, start, size)
            had = size - start
        }
    }

    // How well the names in a line, those before its first tab, fit [words]: -1 for not.
    private fun fit(bytes: ByteArray, from: Int, to: Int, words: List<ByteArray>): Int {
        var fit = -1
        for ((w, word) in words.withIndex()) {
            var found = -1
            var i = from
            while (i < to && bytes[i] != TAB) {
                if (bytes[i] == word[0] && i + word.size < to) {
                    var j = 1
                    while (j < word.size && bytes[i + j] == word[j]) j++
                    if (j == word.size) {
                        val begins = bytes[i - 1] == BAR
                        val now = if (begins && bytes[i + j] == BAR) 0 else if (begins) 1 else 2
                        if (found < 0 || now < found) found = now
                        if (found == 0) break
                    }
                }
                i++
            }
            if (found < 0) return -1
            // The first word counts for how well it fits, a name of several words as a whole not.
            if (w == 0) fit = if (words.size > 1) maxOf(found, 1) else found
        }
        return fit
    }

    private fun read(line: String): PlaceName? {
        val parts = line.split('\t')
        if (parts.size < 5) return null
        // The names it goes by besides, those it was given, are in the keys among how it is typed: not told apart, so not said.
        return PlaceName(parts[1], parts[3].toDoubleOrNull() ?: return null, parts[4].toDoubleOrNull() ?: return null, parts[2])
    }

    private const val PIECE = 1 shl 20
    private const val END = '\n'.code.toByte()
    private const val TAB = '\t'.code.toByte()
    private const val BAR = '|'.code.toByte()
}
