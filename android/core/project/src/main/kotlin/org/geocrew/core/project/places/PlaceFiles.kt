package org.geocrew.core.project.places

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** A place with a name: WGS84 degrees, what kind of place it is as its file says, and the other names it goes by. */
data class PlaceName(val name: String, val longitude: Double, val latitude: Double, val kind: String = "", val others: List<String> = emptyList())

/** Which of a table's columns say what of a place. */
data class PlaceColumns(val name: Int, val longitude: Int?, val latitude: Int?, val kind: Int?, val others: List<Int>) {
    companion object {
        private val NAME = listOf("标准名称", "标准地名", "地名", "名称", "点名", "name", "placename", "place name", "title")
        private val LONGITUDE = listOf("经度", "东经", "longitude", "lon", "lng", "long", "x")
        private val LATITUDE = listOf("纬度", "北纬", "latitude", "lat", "y")
        private val KIND = listOf("地名类别", "类别", "类型", "分类", "种类", "kind", "type", "class", "fclass", "feature code", "category")
        private val OTHERS = listOf("别名", "曾用名", "又名", "英文名", "汉语拼音", "罗马字母拼写", "alternatenames", "asciiname", "name_en", "name:en", "name_zh", "name:zh", "alias")

        /** Those of the columns called [names], by the names they usually go by; null when none has the places' names. */
        fun of(names: List<String>): PlaceColumns? {
            // Brackets hold the unit or the CRS: 经度(°).
            val plain = names.map { it.trim().trim('\uFEFF', '"').lowercase().replace(Regex("[(（].*"), "").trim() }
            fun first(of: List<String>) = of.firstNotNullOfOrNull { n -> plain.indexOf(n).takeIf { it >= 0 } }
            return PlaceColumns(first(NAME) ?: return null, first(LONGITUDE), first(LATITUDE), first(KIND), OTHERS.mapNotNull { n -> plain.indexOf(n).takeIf { it >= 0 } })
        }
    }
}

/**
 * Reads files of place names the user has: GeoNames' tables (its "txt": 19
 * columns between tabs, with no head), and any table as text (CSV, or between
 * tabs or semicolons) whose first line says which column has the name, the
 * longitude and the latitude in degrees. In UTF-8 or, as Excel in Chinese
 * writes it, GB18030.
 */
object PlaceFiles {
    enum class Wrong { NO_NAME, NO_PLACE, NOTHING }

    /** The file has no places to find, and why. */
    class Unusable(val wrong: Wrong) : IOException("no places: $wrong")

    /** Gives each place in [from] to [found]; how many there were. What is no place, a row without a name or off the Earth, is passed over. */
    fun read(from: InputStream, found: (PlaceName) -> Unit): Int {
        val stream = BufferedInputStream(from, SAMPLE * 2)
        stream.mark(SAMPLE)
        val sample = ByteArray(SAMPLE)
        var had = 0
        while (had < SAMPLE) had += stream.read(sample, had, SAMPLE - had).takeIf { it > 0 } ?: break
        stream.reset()
        val reader = stream.bufferedReader(charsetOf(sample, had))
        val start = String(sample, 0, had, charsetOf(sample, had)).trimStart('\uFEFF').lineSequence().firstOrNull().orEmpty()
        val geoNames = start.split('\t').let { it.size >= GEONAMES && it[0].toLongOrNull() != null && it[4].toDoubleOrNull() != null && it[5].toDoubleOrNull() != null }
        val between = listOf('\t', ',', ';', '，').maxBy { c -> start.count { it == c } }
        val table = Table(reader, between, quoted = !geoNames)
        val columns = if (geoNames) PlaceColumns(1, 5, 4, 7, listOf(2, 3)) else PlaceColumns.of(table.row().orEmpty()) ?: throw Unusable(Wrong.NO_NAME)
        if (columns.longitude == null || columns.latitude == null) throw Unusable(Wrong.NO_PLACE)
        var count = 0
        while (true) {
            val row = table.row() ?: break
            val place = place(row, columns, geoNames) ?: continue
            found(place)
            count++
        }
        if (count == 0) throw Unusable(Wrong.NOTHING)
        return count
    }

    private fun place(row: List<String>, columns: PlaceColumns, geoNames: Boolean): PlaceName? {
        fun at(i: Int?) = i?.let(row::getOrNull)?.trim().orEmpty()
        val names = listOf(at(columns.name)) + columns.others.flatMap { at(it).split(',', '，', '、', ';', '；') }.map { it.trim() }
        val longitude = at(columns.longitude).toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        val latitude = at(columns.latitude).toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        if (names[0].isEmpty()) return null
        // GeoNames has its main names in Latin letters: one in Chinese among the others is what is looked for, and read, in China.
        val main = if (geoNames) names.firstOrNull { n -> n.any { it.isHan() } && n.none { it in 'ぁ'..'ヿ' } } ?: names[0] else names[0]
        return PlaceName(main, longitude, latitude, at(columns.kind), names.filter { it.isNotEmpty() && it != main }.distinct())
    }

    // UTF-8 when the first of it is that, all but a letter the end cuts through; else what Excel in Chinese writes.
    private fun charsetOf(bytes: ByteArray, size: Int): Charset {
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
        val wrong = decoder.decode(ByteBuffer.wrap(bytes, 0, size), CharBuffer.allocate(size + 1), false).isError
        return if (wrong) Charset.forName("GB18030") else Charsets.UTF_8
    }

    // The rows of a table as text, with "…" round what holds the separator, a line's end or, doubled, a quote, when [quoted].
    private class Table(private val from: Reader, private val between: Char, private val quoted: Boolean) {
        private var next = from.read().let { if (it == 0xFEFF) from.read() else it }

        fun row(): List<String>? {
            if (next < 0) return null
            val row = ArrayList<String>()
            val cell = StringBuilder()
            var inside = false
            while (true) {
                val c = next
                next = from.read()
                when {
                    c < 0 -> return row + cell.toString()
                    inside -> if (c != '"'.code) cell.append(c.toChar()) else if (next == '"'.code) { cell.append('"'); next = from.read() } else inside = false
                    quoted && c == '"'.code && cell.isBlank() -> { cell.clear(); inside = true }
                    c == between.code -> { row += cell.toString(); cell.clear() }
                    c == '\r'.code -> Unit
                    c == '\n'.code -> return row + cell.toString()
                    else -> cell.append(c.toChar())
                }
                // One quote never closed would take in the rest of the file.
                if (cell.length > LONGEST) inside = false
            }
        }
    }

    private const val SAMPLE = 1 shl 16
    private const val GEONAMES = 19
    private const val LONGEST = 100_000
}

internal fun Char.isHan() = this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF'
