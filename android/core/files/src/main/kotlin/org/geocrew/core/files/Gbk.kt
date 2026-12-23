package org.geocrew.core.files

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/**
 * Text that does not say what it is written in: in UTF-8, or in GBK, as older
 * software in China writes it, names in zips and tables alike.
 */
object Gbk {
    val CHARSET: Charset = Charset.forName("GBK")

    /**
     * Whether [pieces] of text, all written in the same, are more likely in
     * GBK than in UTF-8: one of them is not UTF-8 (a character cut at its end
     * does not count), or all of them that are not plain ASCII are that only
     * by chance.
     */
    fun likely(pieces: Sequence<ByteArray>): Boolean {
        var chance = false
        var utf8 = false
        for (piece in pieces) {
            if (piece.none { it < 0 }) continue
            val whole = piece.copyOf(lastWhole(piece))
            when {
                decoded(whole, Charsets.UTF_8) == null -> return true
                byChance(whole) -> chance = true
                else -> utf8 = true
            }
        }
        return chance && !utf8
    }

    /** [bytes] in [charset]; null when they are not. */
    fun decoded(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        null
    }

    /**
     * Whether [bytes], which are UTF-8, are common Chinese words in GBK as
     * well: 露头, 水 and 石 are, as ¶ͷ, ˮ and ʯ, where Chinese in UTF-8 takes
     * three bytes a character. Letters of other languages stand beside plain
     * ones, as in Zürich, and signs beside a digit, as in 30° or ±5; those are
     * not.
     */
    private fun byChance(bytes: ByteArray): Boolean {
        var any = false
        var i = 0
        while (i < bytes.size) {
            if (bytes[i] >= 0) {
                i++
                continue
            }
            if (i + 1 >= bytes.size || bytes[i].toInt() and 0xFF !in 0xC2..0xDF || bytes[i + 1].toInt() and 0xFF !in 0xA1..0xBF) return false
            if (letter(bytes, i - 1) || letter(bytes, i + 2) || sign(bytes, i)) return false
            any = true
            i += 2
        }
        return any
    }

    private fun letter(bytes: ByteArray, at: Int): Boolean = at in bytes.indices && bytes[at] in 'a'.code..'z'.code

    // Whether the two bytes from [at] on are °, which as 掳 is no word of the field, or one of ± ² ³ µ beside a digit.
    private fun sign(bytes: ByteArray, at: Int): Boolean {
        if (bytes[at].toInt() and 0xFF != 0xC2) return false
        return when (bytes[at + 1].toInt() and 0xFF) {
            0xB0 -> true
            0xB1, 0xB2, 0xB3, 0xB5 -> digit(bytes, at - 1) || digit(bytes, at + 2)
            else -> false
        }
    }

    private fun digit(bytes: ByteArray, at: Int): Boolean = at in bytes.indices && bytes[at] in '0'.code..'9'.code

    // How many bytes of [bytes] end on a whole UTF-8 character: a lead byte near the end whose character runs past it is left out.
    private fun lastWhole(bytes: ByteArray): Int {
        for (back in 1..minOf(3, bytes.size)) {
            val b = bytes[bytes.size - back].toInt() and 0xFF
            if (b and 0xC0 == 0x80) continue // a continuation byte
            val length = when {
                b and 0x80 == 0 -> 1
                b and 0xE0 == 0xC0 -> 2
                b and 0xF0 == 0xE0 -> 3
                else -> 4
            }
            return if (length > back) bytes.size - back else bytes.size
        }
        return bytes.size
    }
}
