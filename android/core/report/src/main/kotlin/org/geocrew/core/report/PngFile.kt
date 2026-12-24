package org.geocrew.core.report

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import kotlin.math.abs

/**
 * A PNG of [width] by [height] dots written straight to [out] as its rows
 * come, from the top: a sheet of A3 for print is seventeen million dots,
 * seventy megabytes that a phone may not have to spare. [dotsPerMetre] says
 * how large it is meant to be printed.
 */
class PngFile(private val out: OutputStream, private val width: Int, private val height: Int, dotsPerMetre: Int = 0) : AutoCloseable {
    private val how = Deflater(Deflater.DEFAULT_COMPRESSION)
    private val rows = DeflaterOutputStream(Chunks(), how, 1 shl 15)
    private var before = ByteArray(width * 3)
    private var written = 0

    init {
        require(width > 0 && height > 0) { "$width by $height dots" }
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
        // Eight bits each of red, green and blue.
        chunk("IHDR", number(width) + number(height) + byteArrayOf(8, 2, 0, 0, 0))
        if (dotsPerMetre > 0) chunk("pHYs", number(dotsPerMetre) + number(dotsPerMetre) + byteArrayOf(1))
    }

    /** The next [count] rows, their dots as ARGB one after the other in [dots]. How much of one is seen is left out: a bitmap not filled with white first comes out black. */
    fun rows(dots: IntArray, count: Int) {
        require(count >= 0 && dots.size >= count * width && written + count <= height) { "$count rows more than $written of $height" }
        val row = ByteArray(width * 3)
        val ways = Array(3) { ByteArray(width * 3) }
        for (r in 0 until count) {
            for (x in 0 until width) {
                val c = dots[r * width + x]
                row[3 * x] = (c shr 16).toByte()
                row[3 * x + 1] = (c shr 8).toByte()
                row[3 * x + 2] = c.toByte()
            }
            // As it is, by what it differs from the dot before, or from the one above: whichever has the least in it.
            val sums = LongArray(3)
            for (i in row.indices) {
                ways[0][i] = row[i]
                ways[1][i] = (row[i] - if (i >= 3) row[i - 3] else 0).toByte()
                ways[2][i] = (row[i] - before[i]).toByte()
                for (w in 0..2) sums[w] += abs(ways[w][i].toInt()).toLong()
            }
            val best = sums.indices.minBy { sums[it] }
            rows.write(best)
            rows.write(ways[best])
            row.copyInto(before)
        }
        written += count
    }

    /** Writes what ends the file; all rows have to have come. */
    fun finish() {
        check(written == height) { "$written of $height rows came" }
        rows.close()
        chunk("IEND", ByteArray(0))
        out.flush()
    }

    /** Lets go of what packs the rows, written to the end or not; [out] stays open. */
    override fun close() = how.end()

    private fun chunk(name: String, bytes: ByteArray, size: Int = bytes.size) {
        val head = name.toByteArray(Charsets.ISO_8859_1)
        out.write(number(size))
        out.write(head)
        out.write(bytes, 0, size)
        out.write(number(CRC32().apply { update(head); update(bytes, 0, size) }.value.toInt()))
    }

    private fun number(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    // What is packed goes out in pieces as it fills them.
    private inner class Chunks : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len > 0) chunk("IDAT", if (off == 0) b else b.copyOfRange(off, off + len), len)
        }
    }
}
