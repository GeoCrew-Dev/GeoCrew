package org.geocrew.storage

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.PixelRuns

/** The most pixels [readWindow] reads at once: eight megabytes of numbers. */
const val MAX_BLOCK_PIXELS = 1_000_000

/** The real values of a raster's pixels in columns [left] and on, [width] of them, of lines [top] and on, [height] of them. */
internal class Block(val left: Int, val top: Int, val width: Int, val height: Int, private val values: DoubleArray) {
    /** The value at [column], [line] of the raster, within the block; NaN where it has no data. */
    operator fun get(column: Int, line: Int): Double = values[(line - top) * width + column - left]
}

/** [s] as it is written in XML. */
private fun xml(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/**
 * The first band of [raster] in [width] by [height] pixels from [column],
 * [line] (from the top left of its file, all on it, [MAX_BLOCK_PIXELS] at
 * most), with the band's scale and offset applied, as [singleReads] reads
 * them. GDAL writes the block as plain numbers of one type to a file that is
 * gone again whatever happens (a VRT of the block to ENVI: see
 * GdalWindowTest for the other ways).
 */
internal fun readWindow(raster: Project.Raster, grid: RasterGrid, column: Int, line: Int, width: Int, height: Int): Block {
    require(width > 0 && height > 0 && width.toLong() * height <= MAX_BLOCK_PIXELS) { "$width by $height pixels" }
    require(column >= 0 && line >= 0 && column + width <= grid.width && line + height <= grid.height) { "on the raster" }
    val folder = Files.createTempDirectory("geocrew-block").toFile()
    try {
        val vrt = File(folder, "block.vrt")
        vrt.writeText(
            """<VRTDataset rasterXSize="$width" rasterYSize="$height"><VRTRasterBand dataType="Float64" band="1"><SimpleSource>""" +
                """<SourceFilename relativeToVRT="0">${xml(raster.file.path)}</SourceFilename><SourceBand>1</SourceBand>""" +
                """<SrcRect xOff="$column" yOff="$line" xSize="$width" ySize="$height"/>""" +
                """<DstRect xOff="0" yOff="0" xSize="$width" ySize="$height"/></SimpleSource></VRTRasterBand></VRTDataset>""",
        )
        val out = File(folder, "block.img")
        gdal(arrayOf("raster", "convert", "--of", "ENVI", vrt.path, out.path))
        if (out.length() != 8L * width * height) throw IOException("${raster.name}: ${out.length()} bytes for $width by $height pixels")
        val values = DoubleArray(width * height)
        val row = ByteArray(8 * width)
        val numbers = ByteBuffer.wrap(row).order(ByteOrder.LITTLE_ENDIAN).asDoubleBuffer()
        out.inputStream().use { file ->
            for (l in 0 until height) {
                LongWork.check()
                var read = 0
                while (read < row.size) {
                    val n = file.read(row, read, row.size - read)
                    if (n < 0) throw IOException("${raster.name}: the block ends early")
                    read += n
                }
                for (c in 0 until width) {
                    val raw = numbers.get(c)
                    val value = raw * grid.scale + grid.offset
                    values[l * width + c] = if (raw != grid.noData && value.isFinite()) value else Double.NaN
                }
            }
        }
        return Block(column, line, width, height, values)
    } finally {
        folder.deleteRecursively()
    }
}

/** Takes the [value] (NaN for no data) at [column], [line] of a raster, for [owner]. */
internal fun interface PixelTaker {
    fun take(owner: Int, column: Int, line: Int, value: Double)
}

// How many pixels to read one by one before they are handed over: what is held at once stays small.
private const val SINGLES_AT_ONCE = 5_000

/**
 * Reads the pixels [runs] wants of [raster] and hands each to [taker], once
 * for each owner that wants it, square by square: a square in one block, or
 * its pixels one by one where they are few and far apart.
 */
internal fun readRuns(raster: Project.Raster, grid: RasterGrid, runs: PixelRuns, taker: PixelTaker) {
    val singles = ArrayList<PixelRuns.Square>()
    fun readSingles() {
        val at = LinkedHashMap<Pair<Int, Int>, Int>()
        for (square in singles) square.forEach { _, line, from, to -> for (c in from..to) at.getOrPut(c to line) { at.size } }
        val values = singleReads(raster, grid, at.keys.toList())
        for (square in singles) square.forEach { owner, line, from, to ->
            for (c in from..to) taker.take(owner, c, line, values[at.getValue(c to line)] ?: Double.NaN)
        }
        singles.clear()
    }
    val squares = runs.squares
    for ((k, square) in squares.withIndex()) {
        LongWork.at(k, squares.size)
        if (!square.asBlock) {
            singles += square
            if (singles.sumOf { it.size } >= SINGLES_AT_ONCE) readSingles()
            continue
        }
        val block = readWindow(raster, grid, square.left, square.top, square.right - square.left + 1, square.bottom - square.top + 1)
        square.forEach { owner, line, from, to -> for (c in from..to) taker.take(owner, c, line, block[c, line]) }
    }
    if (singles.isNotEmpty()) readSingles()
}
