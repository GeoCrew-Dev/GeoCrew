package org.geocrew.core.files

import java.io.File
import java.io.IOException
import java.nio.charset.Charset

/**
 * A table read from a file, all of it as text: [columns] each have a name of
 * their own, and [rows] a cell for each, null where there is nothing.
 * [words] are the columns the file itself says hold text, numbers or not, and
 * [above] is how many rows stood over the header, a title usually. Without
 * a header (not [headed]) the columns go by their numbers.
 */
class Table(val name: String, val columns: List<String>, val rows: List<List<String?>>, val words: Set<Int> = emptySet(), val above: Int = 0, val headed: Boolean = true)

/** Tables from the files people keep them in (ADR 0004): CSV and other separated text, Excel workbooks and DBF. */
object Tables {
    /** Why a file gives no table. */
    enum class Problem { NOT_TABLE, TOO_BIG, OLD_EXCEL, LOCKED }

    class Unreadable(val problem: Problem) : IOException(problem.name)

    /** Whether a file of this name is read here. */
    fun reads(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /** The tables in [file], those with nothing in them left out: one, or a workbook's sheets. */
    fun of(file: File): List<Table> {
        val name = file.nameWithoutExtension
        val found = when (file.extension.lowercase()) {
            "xlsx", "xlsm" -> Workbook.read(file)
            "xls" -> throw Unreadable(Problem.OLD_EXCEL)
            "dbf" -> listOf(Dbf.read(file))
            else -> listOf(ofRows(name, SeparatedText.rows(textOf(file))))
        }
        return found.filterNotNull().ifEmpty { throw Unreadable(Problem.NOT_TABLE) }
    }

    /**
     * [rows] as a table: the header is the first row that is about as full as
     * the fullest of the first ones, as a title over it fills one cell. One
     * that is itself a row of values, as instruments write them, stays one.
     * Null when there is nothing in it, or nothing under a header.
     */
    internal fun ofRows(name: String, rows: List<List<String?>>): Table? {
        val clean = rows.map { row -> row.map { cell -> cell?.takeIf { it.isNotBlank() } } }
        val most = clean.take(LOOKED_AT).maxOfOrNull { row -> row.count { it != null } } ?: return null
        val at = clean.indexOfFirst { row -> row.count { it != null }.let { it > 0 && it * 2 >= most } }
        if (at < 0 || most == 0) return null
        val headed = !ofValues(clean[at])
        val head = if (headed) clean[at] else emptyList()
        val body = clean.drop(if (headed) at + 1 else at).filter { row -> row.any { it != null } }
        // A column with nothing in it, the header neither, is a cell someone once touched.
        val width = maxOf(head.indexOfLast { it != null }, body.maxOfOrNull { row -> row.indexOfLast { it != null } } ?: -1) + 1
        val used = (0 until width).filter { i -> head.getOrNull(i) != null || body.any { it.getOrNull(i) != null } }
        return Table(name, names(used.map { head.getOrNull(it) }), body.map { row -> used.map(row::getOrNull) }, above = clean.take(at).count { row -> row.any { it != null } }, headed = headed)
    }

    // Whether [row], where a header should be, is of values: half of it or more numbers. Years, each once, are names all the same.
    private fun ofValues(row: List<String?>): Boolean {
        val cells = row.filterNotNull()
        val numbers = cells.mapNotNull { it.replace(",", "").toDoubleOrNull() }
        val years = numbers.all { it % 1.0 == 0.0 && it in 1900.0..2100.0 } && numbers.distinct().size == numbers.size
        return numbers.isNotEmpty() && numbers.size * 2 >= cells.size && !years
    }

    // A name for each column: its header on one line, or its number, none like another.
    internal fun names(headers: List<String?>): List<String> {
        val taken = HashSet<String>()
        return headers.mapIndexed { i, header ->
            val wanted = header?.replace(SPACES, " ")?.trim()?.take(MOST_NAME)?.ifEmpty { null } ?: "${i + 1}"
            generateSequence(1) { it + 1 }.map { n -> if (n == 1) wanted else "$wanted $n" }.first { taken.add(it.lowercase()) }
        }
    }

    // The text of [file], in what it says it is written in, or else in UTF-8 or GBK, as Excel in Chinese saves a CSV.
    private fun textOf(file: File): String {
        if (file.length() > MOST_BYTES) throw Unreadable(Problem.TOO_BIG)
        val bytes = file.readBytes()
        fun starts(vararg mark: Int) = bytes.size >= mark.size && mark.indices.all { bytes[it].toInt() and 0xFF == mark[it] }
        val text = when {
            starts(0xEF, 0xBB, 0xBF) -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            starts(0xFF, 0xFE) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            starts(0xFE, 0xFF) -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, charsetOf(bytes))
        }
        if ('\u0000' in text) throw Unreadable(Problem.NOT_TABLE)
        return text
    }

    private fun charsetOf(bytes: ByteArray): Charset = if (Gbk.likely(lines(bytes))) Gbk.CHARSET else Charsets.UTF_8

    // Told apart line by line: in GBK a line end is never half of a character.
    private fun lines(bytes: ByteArray): Sequence<ByteArray> = sequence {
        var from = 0
        for (i in bytes.indices) if (bytes[i] == '\n'.code.toByte()) {
            yield(bytes.copyOfRange(from, i))
            from = i + 1
        }
        yield(bytes.copyOfRange(from, bytes.size))
    }

    /** More of a file, or of a workbook unpacked, is not read: it would not fit in a phone's memory. */
    const val MOST_BYTES = 20_000_000L

    private const val LOOKED_AT = 20
    private const val MOST_NAME = 60
    private val SPACES = Regex("\\s+")
    private val EXTENSIONS = setOf("csv", "tsv", "xlsx", "xlsm", "xls", "dbf")
}

/** Rows of text with something between the cells: a comma, a tab or a semicolon, whichever the first rows have most of; cells in quotes hold any of them, and line ends. */
internal object SeparatedText {
    fun rows(text: String): List<List<String?>> {
        // Excel's own word on it, in the first line.
        val said = SAID.find(text)
        val between = said?.groupValues?.get(1)?.single() ?: separator(text)
        val rows = ArrayList<List<String?>>()
        var row = ArrayList<String?>()
        val cell = StringBuilder()
        var quoted = false
        var i = said?.value?.length ?: 0
        fun endCell() {
            row.add(cell.toString().trim().ifEmpty { null })
            cell.setLength(0)
        }
        while (i < text.length) {
            val c = text[i]
            when {
                quoted -> if (c != '"') cell.append(c) else if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ } else quoted = false
                // A quote inside a cell is one: 3" pipe.
                c == '"' && cell.isBlank() -> { cell.setLength(0); quoted = true }
                c == between -> endCell()
                c == '\n' || c == '\r' -> {
                    if (c == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                    endCell()
                    rows += row
                    row = ArrayList()
                }
                else -> cell.append(c)
            }
            i++
        }
        endCell()
        if (row.any { it != null }) rows += row
        return rows
    }

    private fun separator(text: String): Char {
        val counts = IntArray(SEPARATORS.length)
        var quoted = false
        var lines = 0
        for (c in text) {
            if (c == '"') quoted = !quoted
            if (quoted) continue
            if (c == '\n' && ++lines == 10) break
            val at = SEPARATORS.indexOf(c)
            if (at >= 0) counts[at]++
        }
        return SEPARATORS[counts.indices.maxByOrNull { counts[it] } ?: 0]
    }

    private const val SEPARATORS = ",\t;"
    private val SAID = Regex("""^sep=(.)\r?\n""")
}

/** dBASE tables, as a Shapefile keeps its values in: rows marked as deleted are left out, and memos, which are in another file. */
internal object Dbf {
    private class Column(val name: ByteArray, val type: Char, val from: Int, val length: Int)

    fun read(file: File): Table? {
        if (file.length() > Tables.MOST_BYTES) throw Tables.Unreadable(Tables.Problem.TOO_BIG)
        val b = file.readBytes()
        fun u8(at: Int) = b[at].toInt() and 0xFF
        fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
        if (b.size < 33) throw Tables.Unreadable(Tables.Problem.NOT_TABLE)
        val count = u16(4).toLong() or (u16(6).toLong() shl 16)
        val head = u16(8)
        val size = u16(10)
        if (head !in 33..b.size || size < 2) throw Tables.Unreadable(Tables.Problem.NOT_TABLE)
        val columns = ArrayList<Column>()
        var from = 1
        var at = 32
        while (at + 32 <= head && b[at] != 0x0D.toByte()) {
            val end = (at until at + 11).firstOrNull { b[it] == 0.toByte() } ?: (at + 11)
            val type = b[at + 11].toInt().toChar().uppercaseChar()
            // A text column longer than 255 keeps the rest of its length where the decimals of a number are.
            val length = u8(at + 16) + if (type == 'C') u8(at + 17) shl 8 else 0
            columns += Column(b.copyOfRange(at, end), type, from, length)
            from += length
            at += 32
        }
        if (columns.isEmpty() || from > size) throw Tables.Unreadable(Tables.Problem.NOT_TABLE)
        val kept = columns.filter { it.type in "CNFDL" }
        val rows = (0 until minOf(count, ((b.size - head) / size).toLong()).toInt()).map { head + it * size }.filter { b[it] != '*'.code.toByte() }
        fun raw(row: Int, c: Column): ByteArray {
            var end = row + c.from + c.length
            while (end > row + c.from && (b[end - 1] == ' '.code.toByte() || b[end - 1] == 0.toByte())) end--
            return b.copyOfRange(row + c.from, end)
        }
        val gbk = when (said(file, u8(29))) {
            true -> true
            false -> false
            null -> Gbk.likely(kept.asSequence().map { it.name } + rows.asSequence().take(2000).flatMap { r -> kept.filter { it.type == 'C' }.map { raw(r, it) } })
        }
        val charset = if (gbk) Gbk.CHARSET else Charsets.UTF_8
        fun cell(row: Int, c: Column): String? {
            val text = String(raw(row, c), charset).trim()
            return when (c.type) {
                'D' -> DATE.matchEntire(text)?.destructured?.let { (y, m, d) -> "$y-$m-$d" }
                'L' -> when (text) { "T", "t", "Y", "y" -> "1"; "F", "f", "N", "n" -> "0"; else -> null }
                // Zeros fill a number up to its column's decimals; stars are one too long for it.
                'N', 'F' -> text.toBigDecimalOrNull()?.let { n -> if (n.signum() == 0) "0" else n.stripTrailingZeros().toPlainString() }
                else -> text.ifEmpty { null }
            }
        }
        return Table(
            file.nameWithoutExtension, Tables.names(kept.map { String(it.name, charset).trim() }), rows.map { r -> kept.map { cell(r, it) } },
            words = kept.indices.filter { kept[it].type == 'C' }.toSet(),
        )
    }

    // Whether the table says it is in GBK, in its .cpg or its own mark; null when it says nothing. A .cpg goes by its beginning, as "UTF-8" or "936".
    private fun said(file: File, mark: Int): Boolean? {
        val beside = listOf("cpg", "CPG", "cst").map { File(file.parentFile, "${file.nameWithoutExtension}.$it") }.firstOrNull { it.isFile && it.length() < 100 }
        val name = beside?.readText(Charsets.ISO_8859_1)?.trim()?.uppercase()?.removePrefix("CP")
        return when {
            name == null -> if (mark == 0x4D || mark == 0x7A) true else null
            name.startsWith("UTF") || name == "65001" -> false
            name.startsWith("GB") || name.startsWith("936") || name.startsWith("54936") -> true
            else -> null
        }
    }

    private val DATE = Regex("""(\d{4})(\d{2})(\d{2})""")
}
