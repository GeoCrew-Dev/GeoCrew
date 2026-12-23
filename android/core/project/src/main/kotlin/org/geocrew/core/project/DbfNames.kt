package org.geocrew.core.project

import java.nio.charset.Charset

/**
 * What a Shapefile's fields are called: its .dbf takes [MOST] bytes of a name,
 * three Chinese characters in UTF-8, five in GBK. GDAL cuts by bytes, in the
 * middle of a character too, which other programs then read as nonsense.
 */
object DbfNames {
    const val MOST = 10

    /** Whether all of [names] fit as they are, in [charset]. */
    fun fit(names: List<String>, charset: Charset): Boolean = names.all { it.toByteArray(charset).size <= MOST }

    /** Each of [names] cut to whole characters that fit in [charset], those that come out alike numbered (_1, _2, ...). */
    fun of(names: List<String>, charset: Charset): List<String> {
        // One that fits keeps its name, wherever it stands: it is the longer ones that make way.
        val taken = names.filter { it.toByteArray(charset).size <= MOST }.mapTo(HashSet()) { it.lowercase() }
        return names.map { name ->
            if (name.toByteArray(charset).size <= MOST) return@map name
            generateSequence(0) { it + 1 }.map { if (it == 0) cut(name, MOST, charset) else "_$it".let { n -> cut(name, MOST - n.length, charset) + n } }
                .first { taken.add(it.lowercase()) }
        }
    }

    private fun cut(name: String, bytes: Int, charset: Charset): String {
        val out = StringBuilder()
        var size = 0
        var i = 0
        while (i < name.length) {
            // Both halves of a character of two.
            val next = String(Character.toChars(name.codePointAt(i)))
            size += next.toByteArray(charset).size
            if (size > bytes) break
            out.append(next)
            i += next.length
        }
        return out.toString()
    }
}
