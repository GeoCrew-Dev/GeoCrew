package org.geocrew.core.files

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Zips as they come from elsewhere: names in GBK, over 4 GB, with something before them, broken. */
class ZipReaderTest {
    private val folder: File = Files.createTempDirectory("zips").toFile()
    private val gbk = Charset.forName("GBK")

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun zip(names: Charset, vararg entries: Pair<String, ByteArray>, stored: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out, names).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(
                    ZipEntry(name).apply {
                        time = 1_766_000_000_000
                        if (stored) {
                            method = ZipEntry.STORED
                            size = bytes.size.toLong()
                            crc = CRC32().apply { update(bytes) }.value
                        }
                    },
                )
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun <T> read(bytes: ByteArray, look: (ZipReader) -> T): T = ZipReader(File(folder, "a.zip").apply { writeBytes(bytes) }).use(look)

    private fun all(zip: ZipReader): Map<String, String> = zip.entries.associate { it.name to zip.open(it).use { s -> String(s.readBytes()) } }

    @Test
    fun namesAndWhatTheyHoldAreReadAsTheyWerePacked() {
        val big = Random(1).nextBytes(300_000)
        for (names in listOf(Charsets.UTF_8, gbk)) for (stored in listOf(false, true)) {
            read(zip(names, "资料/" to ByteArray(0), "资料/空.txt" to ByteArray(0), "资料/大.bin" to big, "读我.txt" to "说明".toByteArray(), stored = stored)) { zip ->
                assertEquals(listOf("资料/", "资料/空.txt", "资料/大.bin", "读我.txt"), zip.entries.map { it.name }, "$names")
                assertEquals(listOf(true, false, false, false), zip.entries.map { it.isDirectory })
                assertEquals(listOf(0L, 0L, 300_000L, 6L), zip.entries.map { it.size })
                assertTrue(zip.namesRead && zip.entries.all { it.readable && it.time == 1_766_000_000_000 })
                assertContentEquals(big, zip.open(zip["资料/大.bin"]!!).use { it.readBytes() })
                assertEquals("说明", zip.open(zip["读我.txt"]!!).use { String(it.readBytes()) })
                assertNull(zip["没有.txt"])
                // Two at once, by turns.
                val (one, other) = List(2) { zip.open(zip["资料/大.bin"]!!) }
                assertContentEquals(big, ByteArray(big.size) { i -> if (i % 2 == 0) other.read(); one.read().toByte() })
            }
        }
    }

    @Test
    fun namesAlikeWhenReadAsUtf8AreDifferentFiles() {
        // What Android 14 and later refuses: in GBK, the bytes of both come out as one name in UTF-8.
        val names = listOf("甲/露头.shp", "乙/露头.shp")
        assertEquals(1, names.map { String(it.toByteArray(gbk), Charsets.UTF_8) }.distinct().size)
        read(zip(gbk, names[0] to "1".toByteArray(), names[1] to "2".toByteArray())) { assertEquals(mapOf(names[0] to "1", names[1] to "2"), all(it)) }
    }

    @Test
    fun aNameIsWhatTheZipSaysItIsOrWhatItReadsAs() {
        // 露头 in GBK is UTF-8 by its bytes too, and is Chinese all the same.
        read(zip(gbk, "露头.txt" to ByteArray(0), "a.txt" to ByteArray(0))) { zip ->
            assertEquals(listOf("露头.txt", "a.txt"), zip.entries.map { it.name })
            assertEquals("¶ͷ.txt", zip.entries[0].nameIn(Charsets.UTF_8))
            assertEquals("┬╢═╖.txt", zip.entries[0].nameIn(Charset.forName("IBM437")), "as DOS has it")
        }
        // In UTF-8 with nothing said: the mark for it taken off, where the entry is and in the list.
        val quiet = zip(Charsets.UTF_8, "泉点.txt" to ByteArray(0)).also { bytes ->
            for (i in 0 until bytes.size - 9) if (bytes[i] == 'P'.code.toByte() && bytes[i + 1] == 'K'.code.toByte()) when (bytes[i + 2].toInt()) {
                3 -> bytes[i + 7] = 0
                1 -> bytes[i + 9] = 0
            }
        }
        read(quiet) { zip ->
            assertEquals("泉点.txt", zip.entries.single().name)
            assertNull(zip.entries.single().nameIn(Charsets.US_ASCII), "it does not say")
        }
        read(zip(Charsets.UTF_8, "露头.txt" to ByteArray(0))) { assertEquals("露头.txt", it.entries[0].nameIn(Charset.forName("IBM437")), "said to be UTF-8") }
        // In neither: read all the same, but whoever reads it is told.
        read(zip(Charsets.ISO_8859_1, "ÿÿ.txt" to "x".toByteArray(), "doc.kml" to "k".toByteArray())) { zip ->
            assertFalse(zip.namesRead)
            assertEquals(listOf(false, true), zip.entries.map { it.nameRead })
            assertEquals("k", zip.open(zip["doc.kml"]!!).use { String(it.readBytes()) })
        }
    }

    /** A zip of one stored file, written by hand: [extra] in its list, and the places and sizes there as [wide] ZIP64 has them. */
    private fun byHand(name: ByteArray, bytes: ByteArray, extra: ByteArray = ByteArray(0), wide: Boolean = false, flags: Int = 0, method: Int = 0): ByteArray {
        val all = if (wide) extra + le(28) { putShort(1).putShort(24).putLong(bytes.size.toLong()).putLong(bytes.size.toLong()).putLong(0) } else extra
        val crc = CRC32().apply { update(bytes) }.value.toInt()
        val size = if (wide) -1 else bytes.size
        val local = le(30) { putInt(0x04034b50).putShort(20).putShort(flags.toShort()).putShort(method.toShort()).putInt(0).putInt(crc).putInt(bytes.size).putInt(bytes.size).putShort(name.size.toShort()).putShort(0) } + name + bytes
        val list = le(46) {
            putInt(0x02014b50).putShort(20).putShort(20).putShort(flags.toShort()).putShort(method.toShort()).putInt(0).putInt(crc).putInt(size).putInt(size)
            putShort(name.size.toShort()).putShort(all.size.toShort()).putShort(0).putShort(0).putShort(0).putInt(0).putInt(if (wide) -1 else 0)
        } + name + all
        val end64 = if (!wide) ByteArray(0) else {
            le(56) { putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0).putLong(1).putLong(1).putLong(list.size.toLong()).putLong(local.size.toLong()) } +
                le(20) { putInt(0x07064b50).putInt(0).putLong((local.size + list.size).toLong()).putInt(1) }
        }
        return local + list + end64 + le(22) {
            putInt(0x06054b50).putInt(0).putShort(if (wide) -1 else 1).putShort(if (wide) -1 else 1).putInt(if (wide) -1 else list.size).putInt(if (wide) -1 else local.size).putShort(0)
        }
    }

    private fun le(size: Int, write: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(write).array()

    @Test
    fun largeOnesAndThoseWithSomethingBeforeThemAreRead() {
        val file = "泉点.txt".toByteArray() to "水".toByteArray()
        for (wide in listOf(false, true)) for (before in listOf(0, 1, 5000)) {
            read(ByteArray(before) { 0x50 } + byHand(file.first, file.second, wide = wide)) { assertEquals(mapOf("泉点.txt" to "水"), all(it), "ZIP64 $wide, after $before bytes") }
        }
        // A comment after it, with what looks like another end in it.
        val end = le(22) { putInt(0x06054b50).putShort(20, 500) }
        val commented = byHand(file.first, file.second).also { it[it.size - 2] = 22 } + end
        read(commented) { assertEquals(mapOf("泉点.txt" to "水"), all(it)) }
    }

    @Test
    fun theNameInUtf8BesideTheOldOneIsTaken() {
        val old = "泉点.txt".toByteArray(gbk)
        fun beside(of: ByteArray) = "温泉.txt".toByteArray().let { name -> le(9 + name.size) { putShort(0x7075).putShort((5 + name.size).toShort()).put(1).putInt(CRC32().apply { update(of) }.value.toInt()).put(name) } }
        // Another field before it, which is passed over.
        val other = le(6) { putShort(0x9999.toShort()).putShort(2) }
        read(byHand(old, ByteArray(1), other + beside(old))) { assertEquals("温泉.txt", it.entries.single().name) }
        // The file was renamed by software that left the field as it was: it is of another name.
        read(byHand(old, ByteArray(1), beside("a".toByteArray()))) { assertEquals("泉点.txt", it.entries.single().name) }
    }

    @Test
    fun timesDoNotDependOnWhereItWasMade() {
        val name = "a".toByteArray()
        val at = 1_766_000_000L
        read(byHand(name, name, le(9) { putShort(0x5455).putShort(5).put(1).putInt(at.toInt()) })) { assertEquals(at * 1000, it.entries.single().time) }
        read(byHand(name, name, le(36) { putShort(0x000A).putShort(32).putInt(0).putShort(1).putShort(24).putLong((at + 11_644_473_600) * 10_000_000) })) { assertEquals(at * 1000, it.entries.single().time) }
        read(byHand(name, name)) { assertEquals(-1, it.entries.single().time, "no month 0, no day 0") }
    }

    @Test
    fun whatItCannotUnpackIsSaid() {
        for (zip in listOf(byHand("a".toByteArray(), ByteArray(20), flags = 1), byHand("a".toByteArray(), ByteArray(20), method = 14))) {
            read(zip) {
                assertFalse(it.entries.single().readable)
                assertFailsWith<IOException> { it.open(it.entries.single()) }
            }
        }
    }

    @Test
    fun oneThatListsLessThanItSaysIsRefused() {
        val zip = zip(gbk, *Array(5) { "$it.txt" to "x".toByteArray() })
        val lists = zip.indices.filter { it + 4 <= zip.size && zip[it] == 0x50.toByte() && zip[it + 1] == 0x4B.toByte() && zip[it + 2] == 1.toByte() && zip[it + 3] == 2.toByte() }
        assertEquals(5, lists.size)
        for (at in lists) assertFailsWith<IOException> { read(zip.copyOf().also { it[at + 2] = 9 }, ::all) }
    }

    /** Whatever a file has in it, what comes of it is an [IOException] or something read. */
    @Test
    fun brokenOnesAreRefusedAndNothingWorse() {
        val whole = zip(gbk, "资料/露头.txt" to "花岗岩花岗岩花岗岩".toByteArray(), "乙.txt" to "x".toByteArray()) to byHand("泉点.txt".toByteArray(), "水".toByteArray(), wide = true)
        for (zip in whole.toList()) {
            fun tried(bytes: ByteArray, what: String) = try {
                read(bytes, ::all)
            } catch (_: IOException) {
                null
            } catch (e: Throwable) {
                throw AssertionError("$what: $e", e)
            }
            for (length in 0 until zip.size) assertNull(tried(zip.copyOf(length), "cut to $length"), "cut to $length")
            for (i in zip.indices) for (value in listOf(0, 1, 0x7F, 0x80, 0xFF)) tried(zip.copyOf().also { it[i] = value.toByte() }, "byte $i made $value")
        }
        for (bytes in listOf(ByteArray(0), "PK".toByteArray(), Random(2).nextBytes(100_000), ByteArray(70_000) { if (it % 2 == 0) 0x50 else 0x4B })) assertFailsWith<IOException> { read(bytes, ::all) }
        read(ByteArray(0) + byteArrayOf(0x50, 0x4B, 5, 6) + ByteArray(18)) { assertEquals(emptyList(), it.entries, "a zip with nothing in it") }
    }
}
