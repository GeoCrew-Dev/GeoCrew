package org.geocrew.core.files

import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.zip.CRC32
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException

/**
 * A zip read for what it holds, whatever its names are written in. Not
 * through the system's ZipFile: that of newer phones reads some names as
 * UTF-8 whatever they are said to be, and refuses the whole zip when two of
 * them come out alike, as names in GBK do in a zip from older Chinese
 * software; and it refuses one with ".." in a name, which whoever takes the
 * entries out has to leave out anyway.
 *
 * Reads deflated and stored entries, zips over 4 GB (ZIP64), and ones with
 * something before them. Throws an [IOException] for what is no zip.
 */
class ZipReader(val file: File) : Closeable {
    private val source = RandomAccessFile(file, "r")

    /** What it holds, in its order: files and folders. */
    val entries: List<Entry>

    /** Whether every name can be read: as the zip says, or all in UTF-8, or all in GBK. */
    val namesRead: Boolean

    init {
        try {
            val directory = directory()
            val found = parse(directory)
            // Older software writes names in GBK without saying so; some of today's write UTF-8 as quietly.
            val unsaid = found.filter { it.said == null }.map { it.raw }
            val charset = (if (Gbk.likely(unsaid.asSequence())) Gbk.CHARSET else Charsets.UTF_8).takeIf { c -> unsaid.all { Gbk.decoded(it, c) != null } }
            namesRead = charset != null
            for (e in found) {
                // In nothing they all are in, each is read on its own.
                val own = charset ?: if (Gbk.likely(sequenceOf(e.raw))) Gbk.CHARSET else Charsets.UTF_8
                val read = e.said ?: Gbk.decoded(e.raw, own)
                e.nameRead = read != null
                e.name = read ?: String(e.raw, own)
            }
            entries = found
        } catch (e: Throwable) {
            source.close()
            // What is written there makes no sense: a place outside the file, say.
            throw if (e is RuntimeException) ZipException("${file.name} is no zip that can be read: $e") else e
        }
    }

    private val byName by lazy { HashMap<String, Entry>(entries.size * 2).also { map -> for (e in entries) map.putIfAbsent(e.name, e) } }

    /** The first entry called [name]. */
    operator fun get(name: String): Entry? = byName[name]

    /**
     * A file or folder in the zip: its [name], the [size] the zip says it has
     * unpacked, and when it was last changed ([time], milliseconds; -1 when
     * that is no date).
     */
    class Entry internal constructor(
        internal val raw: ByteArray,
        internal val said: String?,
        val size: Long,
        val time: Long,
        internal val packed: Long,
        internal val method: Int,
        internal val at: Long,
        private val encrypted: Boolean,
    ) {
        /** Its name: as the zip says, or read as UTF-8 or GBK, whichever all of the zip's names are in. */
        var name: String = ""
            internal set

        /** Whether [name] is what it is called, not made of bytes that are in no encoding known here. */
        var nameRead: Boolean = true
            internal set

        val isDirectory: Boolean get() = name.endsWith("/")

        /** Whether [open] can give what it holds: not one with a password, or packed in another way. */
        val readable: Boolean get() = !encrypted && (method == STORED || method == DEFLATED)

        /** Its name where the zip says what it is written in, else read as [charset]; null when it is not in that. */
        fun nameIn(charset: Charset): String? = said ?: Gbk.decoded(raw, charset)
    }

    /** What [entry] holds, unpacked as it is read. */
    fun open(entry: Entry): InputStream {
        if (!entry.readable) throw ZipException("${entry.name} has a password or is packed in a way that is not read")
        val head = bytes(entry.at, LOCAL)
        if (head.getInt(0) != LOCAL_SIGNATURE) throw ZipException("${entry.name} is not where the zip says")
        val from = entry.at + LOCAL + head.short(26) + head.short(28)
        if (from + entry.packed > source.length()) throw ZipException("${entry.name} is cut short")
        val packed = Part(from, entry.packed)
        return if (entry.method == STORED) packed else Unpacked(packed)
    }

    override fun close() = source.close()

    // The [length] bytes from [from] on, read as they are asked for; others may be read meanwhile.
    private inner class Part(private var from: Long, private var length: Long) : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (length <= 0) return -1
            val n = synchronized(source) {
                source.seek(from)
                source.read(b, off, minOf(len.toLong(), length).toInt())
            }
            if (n < 0) throw EOFException("${file.name} ends too early")
            from += n
            length -= n
            return n
        }
    }

    private class Unpacked(packed: InputStream) : InflaterInputStream(packed, Inflater(true), BUFFER) {
        private var ended = false

        // Without a zlib header, the inflater wants a byte after the last.
        override fun fill() {
            if (ended) throw EOFException("the packed bytes end too early")
            len = `in`.read(buf, 0, buf.size)
            if (len < 0) {
                buf[0] = 0
                len = 1
                ended = true
            }
            inf.setInput(buf, 0, len)
        }

        override fun close() {
            super.close()
            inf.end()
        }
    }

    // [length] bytes from [from] on.
    private fun bytes(from: Long, length: Int): ByteBuffer {
        if (from < 0 || from + length > source.length()) throw ZipException("${file.name} is cut short")
        val bytes = ByteArray(length)
        synchronized(source) {
            source.seek(from)
            source.readFully(bytes)
        }
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    }

    private class Directory(val bytes: ByteBuffer, val before: Long, val holds: (Int) -> Boolean)

    // The list of what the zip holds, which is near its end, how many bytes come before the zip proper, and whether a number of entries is the one it says.
    private fun directory(): Directory {
        val length = source.length()
        val tail = minOf(length, (END + 0xFFFF).toLong()).toInt()
        if (tail < END) throw ZipException("${file.name} is too short for a zip")
        val last = bytes(length - tail, tail)
        // The last place that says it is the end, and whose comment fits in what follows.
        val at = (tail - END downTo 0).firstOrNull { last.getInt(it) == END_SIGNATURE && it + END + last.short(it + 20) <= tail } ?: throw ZipException("${file.name} has no zip's end")
        val end = length - tail + at
        var size = last.int(at + 12)
        var from = last.int(at + 16)
        var until = end
        // Of more than fit in two bytes, some software writes what is left over.
        val few = last.short(at + 10)
        var holds = { n: Int -> n and 0xFFFF == few }
        if ((size == MAX || from == MAX || last.short(at + 10) == 0xFFFF) && end >= LOCATOR) {
            val locator = bytes(end - LOCATOR, LOCATOR)
            if (locator.getInt(0) == LOCATOR_SIGNATURE) {
                // Where it says, or just before the locator when something was put before the zip.
                val wide = listOf(locator.getLong(8), end - LOCATOR - END64).firstOrNull { it in 0..end - LOCATOR - END64 && bytes(it, END64).getInt(0) == END64_SIGNATURE }
                    ?: throw ZipException("${file.name} has no zip's end")
                val about = bytes(wide, END64)
                size = about.getLong(40)
                from = about.getLong(48)
                until = wide
                val many = about.getLong(32)
                holds = { n -> n.toLong() == many }
            }
        }
        val start = until - size
        if (size !in 0..Int.MAX_VALUE || from < 0 || start < from) throw ZipException("${file.name} says its list is where it cannot be")
        return Directory(bytes(start, size.toInt()), start - from, holds)
    }

    private fun parse(directory: Directory): List<Entry> {
        val b = directory.bytes
        val found = ArrayList<Entry>()
        var at = 0
        while (at + CENTRAL <= b.capacity() && b.getInt(at) == CENTRAL_SIGNATURE) {
            val flags = b.short(at + 8)
            val name = at + CENTRAL
            val extra = name + b.short(at + 28)
            val comment = extra + b.short(at + 30)
            val next = comment + b.short(at + 32)
            if (next > b.capacity()) throw ZipException("${file.name}'s list is cut short")
            val raw = b.array().copyOfRange(name, extra)
            var size = b.int(at + 24)
            var packed = b.int(at + 20)
            var where = b.int(at + 42)
            var said = if (flags and UTF8 != 0) String(raw, Charsets.UTF_8) else null
            var changed = time(b.short(at + 14), b.short(at + 12))
            var e = extra
            while (e + 4 <= comment) {
                val from = e + 4
                val to = from + b.short(e + 2)
                if (to > comment) break
                when (b.short(e)) {
                    // What does not fit in four bytes, in this order, each only when it is so.
                    WIDE -> {
                        var p = from
                        fun wide(narrow: Long): Long = if (narrow != MAX || p + 8 > to) narrow else b.getLong(p).also { p += 8 }
                        size = wide(size)
                        packed = wide(packed)
                        where = wide(where)
                    }
                    // The name in UTF-8 beside the one in the system's own encoding, when it is still that one's.
                    UNICODE_NAME -> if (to - from > 5 && b.get(from).toInt() == 1 && b.int(from + 1) == CRC32().apply { update(raw) }.value) {
                        said = String(b.array(), from + 5, to - from - 5, Charsets.UTF_8)
                    }
                    // Times that do not depend on where the zip was made: in seconds, and Windows' own.
                    UNIX_TIME -> if (to - from >= 5 && b.get(from).toInt() and 1 != 0) changed = b.getInt(from + 1) * 1000L
                    WINDOWS_TIME -> if (to - from >= 32 && b.short(from + 4) == 1 && b.short(from + 6) == 24) changed = b.getLong(from + 8) / 10_000 - SINCE_1601
                }
                e = to
            }
            if (size < 0 || packed < 0 || where < 0) throw ZipException("${file.name}'s list has sizes that cannot be")
            found += Entry(raw, said, size, changed, packed, b.short(at + 10), where + directory.before, flags and ENCRYPTED != 0)
            at = next
        }
        // Damaged, it would seem to hold less than it does.
        if (!directory.holds(found.size)) throw ZipException("${file.name} does not list as much as it says it holds")
        return found
    }

    // As DOS writes them, in local time, to two seconds.
    private fun time(date: Int, time: Int): Long = runCatching {
        LocalDateTime.of(1980 + (date shr 9), (date shr 5) and 15, date and 31, time shr 11, (time shr 5) and 63, minOf((time and 31) * 2, 59))
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }.getOrDefault(-1)

    private companion object {
        const val BUFFER = 64 * 1024

        const val LOCAL = 30
        const val LOCAL_SIGNATURE = 0x04034b50
        const val CENTRAL = 46
        const val CENTRAL_SIGNATURE = 0x02014b50
        const val END = 22
        const val END_SIGNATURE = 0x06054b50
        const val END64 = 56
        const val END64_SIGNATURE = 0x06064b50
        const val LOCATOR = 20
        const val LOCATOR_SIGNATURE = 0x07064b50

        const val ENCRYPTED = 1
        const val UTF8 = 1 shl 11
        const val STORED = 0
        const val DEFLATED = 8
        const val WIDE = 0x0001
        const val UNICODE_NAME = 0x7075
        const val UNIX_TIME = 0x5455
        const val WINDOWS_TIME = 0x000A

        // Milliseconds from Windows' first day to 1970.
        const val SINCE_1601 = 11_644_473_600_000L

        // What a number too large for four bytes reads as.
        const val MAX = 0xFFFFFFFFL

        fun ByteBuffer.short(at: Int): Int = getShort(at).toInt() and 0xFFFF

        fun ByteBuffer.int(at: Int): Long = getInt(at).toLong() and MAX
    }
}
