package org.geocrew.core.project.maps

import java.io.ByteArrayOutputStream
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Letters as MapLibre takes them: it draws the words on vector tiles only from
 * sets of 256 letters it asks for by address, each letter a picture of how far
 * every pixel is from its outline. This app makes them from the phone's own
 * fonts, so names show with no connection and in any script (see Fonts in the
 * app, which draws the letters).
 */
object Glyphs {
    /** How big letters are drawn for this, in pixels. */
    const val SIZE = 24

    /** The clear edge round each letter, in pixels. */
    const val EDGE = 3

    // How far from the outline is told apart, in pixels, and how much of that is inside the letter: what MapLibre reckons with.
    private const val RADIUS = 8.0
    private const val INSIDE = 0.25

    /**
     * One letter, [code] its Unicode number: how dark each of its [width] by [height] pixels is ([alpha], 0 to 255, empty for a
     * space); [left] and [top] where its picture begins from the pen, [top] up from the line it stands on; and how far the pen goes on.
     */
    class Letter(val code: Int, val alpha: ByteArray, val width: Int, val height: Int, val left: Int, val top: Int, val advance: Int)

    /** The set of [letters] from [first] to 255 more, for [font], as the format has it (a glyphs message of protocol buffers). */
    fun encode(font: String, first: Int, letters: List<Letter>): ByteArray {
        val stack = Message().text(1, font).text(2, "$first-${first + 255}")
        for (l in letters) {
            val m = Message().number(1, l.code)
            if (l.width > 0 && l.height > 0) m.bytes(2, distances(l.alpha, l.width, l.height))
            // The top is counted from 27 above the line, as in the sets made from Open Sans that MapLibre's layout was made for.
            m.number(3, l.width).number(4, l.height).signed(5, l.left).signed(6, l.top - 27).number(7, l.advance)
            stack.bytes(3, m.whole())
        }
        return Message().bytes(1, stack.whole()).whole()
    }

    /** How far each pixel of a letter, with [EDGE] more round it, is from its outline: 191 on it, more inside, less outside. */
    internal fun distances(alpha: ByteArray, width: Int, height: Int): ByteArray {
        val w = width + 2 * EDGE
        val h = height + 2 * EDGE
        val outside = DoubleArray(w * h) { FAR }
        val inside = DoubleArray(w * h)
        for (y in 0 until height) for (x in 0 until width) {
            val a = (alpha[y * width + x].toInt() and 255) / 255.0
            if (a == 0.0) continue
            val i = (y + EDGE) * w + x + EDGE
            if (a == 1.0) {
                outside[i] = 0.0
                inside[i] = FAR
            } else {
                // A pixel partly covered: its outline runs that far from its middle.
                val d = 0.5 - a
                outside[i] = if (d > 0) d * d else 0.0
                inside[i] = if (d < 0) d * d else 0.0
            }
        }
        spread(outside, w, h)
        spread(inside, w, h)
        return ByteArray(w * h) { i ->
            floor(255 - 255 * ((sqrt(outside[i]) - sqrt(inside[i])) / RADIUS + INSIDE) + 0.5).coerceIn(0.0, 255.0).toInt().toByte()
        }
    }

    private const val FAR = 1e20

    // Each value the least of the others plus the square of how far they are: by columns, then by rows (Felzenszwalb and Huttenlocher).
    private fun spread(grid: DoubleArray, w: Int, h: Int) {
        val most = maxOf(w, h)
        val f = DoubleArray(most)
        val v = IntArray(most)
        val z = DoubleArray(most + 1)
        fun line(at: Int, step: Int, n: Int) {
            for (q in 0 until n) f[q] = grid[at + q * step]
            var k = 0
            v[0] = 0
            z[0] = -FAR
            z[1] = FAR
            for (q in 1 until n) {
                var s: Double
                do {
                    val r = v[k]
                    s = (f[q] - f[r] + q.toDouble() * q - r.toDouble() * r) / (q - r) / 2
                } while (s <= z[k] && --k > -1)
                k++
                v[k] = q
                z[k] = s
                z[k + 1] = FAR
            }
            k = 0
            for (q in 0 until n) {
                while (z[k + 1] < q) k++
                val d = (q - v[k]).toDouble()
                grid[at + q * step] = f[v[k]] + d * d
            }
        }
        for (x in 0 until w) line(x, w, h)
        for (y in 0 until h) line(y * w, 1, w)
    }

    // A message of protocol buffers, field by field.
    private class Message {
        private val out = ByteArrayOutputStream()

        private fun varint(value: Int) {
            var v = value
            while (v and 0x7f.inv() != 0) {
                out.write(v and 0x7f or 0x80)
                v = v ushr 7
            }
            out.write(v)
        }

        fun number(field: Int, value: Int) = apply {
            varint(field shl 3)
            varint(value)
        }

        fun signed(field: Int, value: Int) = number(field, (value shl 1) xor (value shr 31))

        fun bytes(field: Int, value: ByteArray) = apply {
            varint(field shl 3 or 2)
            varint(value.size)
            out.write(value)
        }

        fun text(field: Int, value: String) = bytes(field, value.toByteArray())

        fun whole(): ByteArray = out.toByteArray()
    }
}
