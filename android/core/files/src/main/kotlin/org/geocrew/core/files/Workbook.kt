package org.geocrew.core.files

import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.zip.ZipException
import javax.xml.parsers.SAXParserFactory
import kotlin.math.floor
import kotlin.math.roundToLong
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/**
 * An Excel workbook (.xlsx) as far as its values go: every sheet that is not
 * hidden, numbers as Excel shows them in full, dates as 2026-12-24, and of a
 * formula what it came to. Of cells merged into one, the first has the value.
 */
internal object Workbook {
    fun read(file: File): List<Table?> = try {
        ZipReader(file).use { zip -> Reader(zip).sheets() }
    } catch (e: ZipException) {
        // One with a password is no zip: Office's older container, which begins so.
        val begins = file.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
        throw Tables.Unreadable(if (begins.contentEquals(OFFICE)) Tables.Problem.LOCKED else Tables.Problem.NOT_TABLE)
    } catch (e: SAXException) {
        throw (e.exception as? IOException) ?: Tables.Unreadable(Tables.Problem.NOT_TABLE)
    }

    private class Reader(private val zip: ZipReader) {
        // Some programs write the names with a slash before them, or the other way round.
        private val parts = zip.entries.associateBy { it.name.replace('\\', '/').removePrefix("/").lowercase() }
        private var left = Tables.MOST_BYTES * 5 // XML says a value in many letters

        private var from1904 = false
        private val shared = ArrayList<String>()
        private val dates = ArrayList<Kind>() // by a cell's style

        fun sheets(): List<Table?> {
            val sheets = ArrayList<Pair<String, String>>()
            parse("xl/workbook.xml") { name, a ->
                if (name == "workbookPr") from1904 = a.getValue("date1904").let { it == "1" || it == "true" }
                if (name == "sheet" && a.getValue("state").let { it == null || it == "visible" }) sheets += (a.getValue("name") ?: "") to (a.getValue("r:id") ?: relation(a) ?: "")
            } || throw Tables.Unreadable(Tables.Problem.NOT_TABLE)
            val targets = HashMap<String, String>()
            parse("xl/_rels/workbook.xml.rels") { name, a -> if (name == "Relationship") targets[a.getValue("Id") ?: ""] = a.getValue("Target") ?: "" }
            styles()
            texts()
            return sheets.mapNotNull { (name, id) -> targets[id]?.let { path -> Tables.ofRows(name, rows(if (path.startsWith("/")) path.drop(1) else "xl/$path")) } }
        }

        // The relation's id under another prefix than r.
        private fun relation(a: Attributes): String? = (0 until a.length).firstOrNull { a.getQName(it).endsWith(":id") }?.let(a::getValue)

        private fun styles() {
            val formats = HashMap<Int, String>()
            var cells = false
            parse("xl/styles.xml", ended = { if (it == "cellXfs") cells = false }) { name, a ->
                when (name) {
                    "numFmt" -> formats[a.getValue("numFmtId")?.toIntOrNull() ?: -1] = a.getValue("formatCode") ?: ""
                    "cellXfs" -> cells = true
                    "xf" -> if (cells) dates += (a.getValue("numFmtId")?.toIntOrNull() ?: 0).let { id -> kindOf(id, formats[id]) }
                }
            }
        }

        private fun texts() {
            val text = StringBuilder()
            var taking = false
            var aside = false // how a word is read aloud, over it
            parse(
                "xl/sharedStrings.xml",
                ended = { when (it) { "si" -> shared += text.toString(); "t" -> taking = false; "rPh" -> aside = false } },
                chars = { if (taking && !aside) text.append(it) },
            ) { name, _ -> when (name) { "si" -> text.setLength(0); "t" -> taking = true; "rPh" -> aside = true } }
        }

        private fun rows(path: String): List<List<String?>> {
            val rows = ArrayList<List<String?>>()
            var row = ArrayList<String?>()
            val text = StringBuilder()
            var taking = false
            var column = 0
            var type = ""
            var style = 0
            parse(
                path,
                ended = { name ->
                    when (name) {
                        "v", "t" -> taking = false
                        "row" -> rows += row
                        "c" -> {
                            while (row.size < column) row.add(null)
                            row.add(valueOf(type, dates.getOrElse(style) { Kind.PLAIN }, text.toString()))
                            column++
                        }
                    }
                },
                chars = { if (taking) text.append(it) },
            ) { name, a ->
                when (name) {
                    "row" -> {
                        row = ArrayList()
                        column = 0
                    }
                    "c" -> {
                        a.getValue("r")?.let(::columnOf)?.takeIf { it >= column }?.let { column = it }
                        if (column > MOST_COLUMNS) throw Tables.Unreadable(Tables.Problem.TOO_BIG)
                        type = a.getValue("t") ?: "n"
                        style = a.getValue("s")?.toIntOrNull() ?: 0
                        text.setLength(0)
                    }
                    "v", "t" -> taking = true
                }
            }
            return rows
        }

        private fun valueOf(type: String, kind: Kind, text: String): String? = when (type) {
            "s" -> text.trim().toIntOrNull()?.let(shared::getOrNull)?.trim()
            "inlineStr", "str" -> text.trim()
            "b" -> if (text.trim() == "1") "TRUE" else "FALSE"
            "e" -> null // #N/A and the like
            "d" -> text.trim()
            else -> text.trim().toDoubleOrNull()?.takeIf(Double::isFinite)?.let { n -> if (kind == Kind.PLAIN) plain(n) else dateOf(n, kind) ?: plain(n) }
        }?.ifEmpty { null }

        private fun dateOf(n: Double, kind: Kind): String? {
            if (n < 0 || n > 2_958_466) return null
            val seconds = ((n - floor(n)) * 86_400).roundToLong()
            // 1900 was no leap year, but Excel counts its 29 February: before March days are one off.
            val first = if (from1904) LocalDate.of(1904, 1, 1) else if (n < 61) LocalDate.of(1899, 12, 31) else LocalDate.of(1899, 12, 30)
            val at = first.plusDays(floor(n).toLong()).atStartOfDay().plusSeconds(seconds)
            return if (kind == Kind.TIME && n < 1) clock(at) else if (seconds == 0L && kind != Kind.DATETIME) at.toLocalDate().toString() else "${at.toLocalDate()} ${clock(at)}"
        }

        private fun clock(t: LocalDateTime) = "%02d:%02d:%02d".format(java.util.Locale.ROOT, t.hour, t.minute, t.second)

        // Goes through [path], if it is there.
        private fun parse(path: String, ended: (String) -> Unit = {}, chars: (String) -> Unit = {}, started: (String, Attributes) -> Unit): Boolean {
            val entry = parts[path.lowercase()] ?: return false
            val handler = object : DefaultHandler() {
                override fun startElement(uri: String?, local: String?, q: String, a: Attributes) = started(q.substringAfter(':'), a)
                override fun endElement(uri: String?, local: String?, q: String) = ended(q.substringAfter(':'))
                override fun characters(ch: CharArray, start: Int, length: Int) = chars(String(ch, start, length))

                // Nothing outside the file is read, whatever it names.
                override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(java.io.StringReader(""))
            }
            zip.open(entry).use { SAXParserFactory.newInstance().newSAXParser().parse(counted(it), handler) }
            return true
        }

        // A small file may unpack to one that fills the phone.
        private fun counted(input: InputStream) = object : FilterInputStream(input) {
            override fun read(): Int = super.read().also { if (it >= 0) count(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count(it) }
            private fun count(n: Int) {
                left -= n
                if (left < 0) throw Tables.Unreadable(Tables.Problem.TOO_BIG)
            }
        }
    }

    private enum class Kind { PLAIN, DATE, DATETIME, TIME }

    // What a number of format [id] ([code], when the workbook says it itself) is.
    private fun kindOf(id: Int, code: String?): Kind {
        if (code == null) return if (id in 14..17 || id in 27..31 || id == 36 || id in 50..54 || id in 57..58) Kind.DATE else if (id == 22) Kind.DATETIME else if (id in 18..21 || id in 32..35 || id in 45..47 || id in 55..56) Kind.TIME else Kind.PLAIN
        val letters = code.substringBefore(';').replace(ASIDE, "").lowercase()
        val days = letters.any { it == 'y' || it == 'd' }
        val hours = letters.any { it == 'h' || it == 's' }
        return if (days && hours) Kind.DATETIME else if (days) Kind.DATE else if (hours) Kind.TIME else Kind.PLAIN
    }

    // 1.1 is kept in the file as 1.1000000000000001.
    private fun plain(n: Double): String = if (n == floor(n) && n in -1e15..1e15) n.toLong().toString() else BigDecimal(n.toString()).toPlainString()

    // Which column, from 0, cell [cell] is in: 27 for AB12.
    private fun columnOf(cell: String): Int? = cell.takeWhile { it in 'A'..'Z' }.takeIf { it.length in 1..3 }?.fold(0) { n, c -> n * 26 + (c - 'A' + 1) }?.minus(1)

    private const val MOST_COLUMNS = 2_000
    private val ASIDE = Regex("""\[(?![hms]+])[^\]]*]|"[^"]*"|\\.|_.|\*.|general""", RegexOption.IGNORE_CASE)
    private val OFFICE = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())
}
