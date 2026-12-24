package org.geocrew.core.project.maps

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.charset.Charset

/**
 * Reads XML from the internet piece by piece, as it comes, never the whole of
 * it at once: what map services say of themselves runs to tens of megabytes,
 * and may be broken or made to do harm. A document type's own entities are
 * skipped, never followed or expanded; a tag or a stretch of text of absurd
 * length, or tags too deep, end it with an [IOException]. Names come without
 * their prefix: ows:Title is Title.
 */
internal class XmlScan(input: InputStream, private val stop: () -> Boolean = { false }) {
    enum class Event { OPEN, CLOSE, TEXT, END }

    private val from: Reader = reader(input)
    private val buffer = CharArray(16 * 1024)
    private var size = 0
    private var at = 0
    private val open = ArrayDeque<String>()
    private var closeNext = false

    /** The tag just opened or closed. */
    var name = ""
        private set

    /** The attributes of the tag just opened, by their names without prefix. */
    var attributes: Map<String, String> = emptyMap()
        private set

    /** The text just read, trimmed. */
    var text = ""
        private set

    /** The tags open now, the outermost first; the one just opened is among them, the one just closed is not. */
    val path: List<String> get() = open

    private fun peek(): Int {
        if (at == size) {
            // Every few thousand characters: does anyone still want this?
            if (stop()) throw IOException("stopped")
            size = from.read(buffer)
            at = 0
            if (size <= 0) {
                size = 0
                return -1
            }
        }
        return buffer[at].code
    }

    private fun take(): Int = peek().also { if (it >= 0) at++ }

    /** What comes next. The end of a document cut short is [Event.END] too, with tags still in [path]. */
    fun next(): Event {
        if (closeNext) {
            closeNext = false
            name = open.removeLast()
            return Event.CLOSE
        }
        while (true) {
            val c = peek()
            if (c < 0) return Event.END
            if (c != '<'.code) {
                text = decode(until('<', MAX_TEXT)).trim()
                if (text.isEmpty()) continue
                return Event.TEXT
            }
            take()
            when (peek()) {
                '?'.code -> skipPast("?>")
                '!'.code -> {
                    take()
                    if (peek() == '-'.code) {
                        skipPast("-->")
                    } else if (peek() == '['.code) {
                        repeat(CDATA.length) { take() }
                        text = pastText("]]>").trim()
                        if (text.isNotEmpty()) return Event.TEXT
                    } else {
                        skipDoctype()
                    }
                }
                '/'.code -> {
                    take()
                    name = local(until('>', MAX_NAME).trim())
                    take()
                    // A tag that was never opened closes nothing; one left open inside goes with it.
                    if (name !in open) continue
                    while (open.last() != name) open.removeLast()
                    open.removeLast()
                    return Event.CLOSE
                }
                else -> {
                    openTag()
                    return Event.OPEN
                }
            }
        }
    }

    private fun openTag() {
        val word = StringBuilder()
        val had = LinkedHashMap<String, String>()
        while (true) {
            val c = peek()
            if (c < 0 || c == '>'.code || c == '/'.code || c.toChar().isWhitespace()) break
            word.append(take().toChar())
            if (word.length > MAX_NAME) throw MapService.TooMuch("a tag's name is too long")
        }
        name = local(word.toString())
        var length = 0
        while (true) {
            val c = take()
            if (c < 0) break
            if (c == '>'.code) break
            if (c == '/'.code) {
                if (peek() == '>'.code) {
                    take()
                    closeNext = true
                    break
                }
                continue
            }
            if (c.toChar().isWhitespace()) continue
            word.clear()
            word.append(c.toChar())
            while (peek() >= 0 && peek() != '='.code && peek() != '>'.code && peek() != '/'.code && !peek().toChar().isWhitespace()) {
                word.append(take().toChar())
                if (word.length > MAX_NAME) throw MapService.TooMuch("an attribute's name is too long")
            }
            while (peek() >= 0 && peek().toChar().isWhitespace()) take()
            if (peek() != '='.code) continue
            take()
            while (peek() >= 0 && peek().toChar().isWhitespace()) take()
            val quote = peek()
            if (quote != '"'.code && quote != '\''.code) continue
            take()
            val value = until(quote.toChar(), MAX_TEXT)
            take()
            length += value.length
            if (length > MAX_TEXT || had.size > MAX_ATTRIBUTES) throw MapService.TooMuch("a tag is too long")
            had[local(word.toString())] = decode(value)
        }
        attributes = had
        if (open.size >= MAX_DEPTH) throw MapService.TooMuch("tags too deep")
        open.addLast(name)
    }

    /** What comes before [end], which stays. */
    private fun until(end: Char, most: Int): String {
        val out = StringBuilder()
        while (true) {
            if (peek() < 0) return out.toString()
            var to = at
            while (to < size && buffer[to] != end) to++
            out.append(buffer, at, to - at)
            at = to
            if (out.length > most) throw MapService.TooMuch("a stretch of text is too long")
            if (to < size) return out.toString()
        }
    }

    private fun pastText(end: String): String {
        val out = StringBuilder()
        while (!out.endsWith(end)) {
            val c = take()
            if (c < 0) return out.toString()
            out.append(c.toChar())
            if (out.length > MAX_TEXT) throw MapService.TooMuch("a stretch of text is too long")
        }
        return out.substring(0, out.length - end.length)
    }

    private fun skipPast(end: String) {
        val last = StringBuilder()
        while (true) {
            val c = take()
            if (c < 0) return
            last.append(c.toChar())
            if (last.length > end.length) last.deleteCharAt(0)
            if (last.contentEquals(end)) return
        }
    }

    // <!DOCTYPE ... [ ... ]>: skipped whole, its brackets and quotes minded.
    private fun skipDoctype() {
        var inside = 0
        while (true) {
            when (take()) {
                -1 -> return
                '['.code -> inside++
                ']'.code -> inside--
                '"'.code -> while (peek() >= 0 && take() != '"'.code) Unit
                '\''.code -> while (peek() >= 0 && take() != '\''.code) Unit
                '>'.code -> if (inside <= 0) return
            }
        }
    }

    private fun local(name: String) = name.substringAfterLast(':')

    private fun decode(text: String): String {
        if ('&' !in text) return text
        return ENTITY.replace(text) { m ->
            val e = m.groupValues[1]
            when {
                e == "amp" -> "&"
                e == "lt" -> "<"
                e == "gt" -> ">"
                e == "quot" -> "\""
                e == "apos" -> "'"
                e.startsWith("#") -> {
                    val code = if (e.startsWith("#x", ignoreCase = true)) e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull()
                    if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else m.value
                }
                else -> m.value
            }
        }
    }

    companion object {
        private const val CDATA = "[CDATA["
        private const val MAX_NAME = 500
        private const val MAX_TEXT = 1_000_000
        private const val MAX_ATTRIBUTES = 200
        private const val MAX_DEPTH = 100
        private val ENTITY = Regex("&(#?[A-Za-z0-9]+);")
        private val ENCODING = Regex("""encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""")

        /** [input] as text, in the encoding its first line says, or its byte order mark; UTF-8 when neither does. */
        private fun reader(input: InputStream): Reader {
            val buffered = BufferedInputStream(input, 64 * 1024)
            buffered.mark(FIRST)
            val first = ByteArray(FIRST)
            var had = 0
            while (had < FIRST) {
                val n = buffered.read(first, had, FIRST - had)
                if (n < 0) break
                had += n
            }
            buffered.reset()
            fun starts(vararg bytes: Int) = had >= bytes.size && bytes.indices.all { first[it] == bytes[it].toByte() }
            val charset = when {
                starts(0xEF, 0xBB, 0xBF) -> Charsets.UTF_8.also { repeat(3) { buffered.read() } }
                starts(0xFE, 0xFF) || starts(0xFF, 0xFE) -> Charsets.UTF_16
                else -> {
                    val said = ENCODING.find(String(first, 0, had, Charsets.ISO_8859_1).substringBefore("?>"))?.groupValues?.get(1)
                    // What says GB2312 often has names only GB18030 holds; it reads both.
                    if (said != null && (said.startsWith("gb", ignoreCase = true))) Charset.forName("GB18030")
                    else said?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
                }
            }
            return InputStreamReader(buffered, charset)
        }

        private const val FIRST = 256
    }
}
