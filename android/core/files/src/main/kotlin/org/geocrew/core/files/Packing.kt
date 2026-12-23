package org.geocrew.core.files

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Who watches files being zipped or unzipped, which can take minutes: [at] is
 * told, with every piece written, which entry of how many it is (from 0), and
 * throws when the user has asked to stop; [last] is the last such look, before
 * what was written gets its name.
 */
interface PackWatch {
    fun at(index: Int, of: Int)

    fun last()

    companion object {
        val NONE: PackWatch = object : PackWatch {
            override fun at(index: Int, of: Int) {}

            override fun last() {}
        }
    }
}

/** What a zip holds is more than may be written, or more entries than are taken. */
internal class TooMuch(message: String) : Exception(message)

/**
 * The writing of zips and of what they hold (ADR 0011), into a file or folder
 * of a name of its own ([part]) that is renamed once it is whole: a zip half
 * written, or a folder half taken out, never stands under the name the user
 * looks for.
 */
internal object Packing {
    private const val BUFFER = 64 * 1024
    private val PART = Regex("""\.geocrew-(zip|unzip)-\d+\.part""")

    /** A name in [folder], hidden, for what is being written there: [kind] is zip or unzip. */
    fun part(folder: File, kind: String): File =
        generateSequence(System.nanoTime()) { it + 1 }.map { File(folder, ".geocrew-$kind-$it.part") }.first { !it.exists() }

    /** What is left in [folder] of ones the app was stopped in the middle of; [mine] are those still being written. */
    fun leftovers(folder: File, mine: Collection<File>): List<File> = folder.listFiles().orEmpty().filter { PART.matches(it.name) && it !in mine }

    /** Everything of [files], folders with what is in them, in the order it goes into a zip. */
    fun listed(files: List<File>): List<File> = files.distinct().flatMap { file -> file.walkTopDown().onEnter { !PART.matches(it.name) }.filter { !PART.matches(it.name) } }

    /** What tells whether any of [files] was changed: each one's size and last change, by path. */
    fun state(files: List<File>): Map<String, Pair<Long, Long>> =
        listed(files).filter { !it.isDirectory }.associate { it.path to (it.length() to it.lastModified()) }

    /** Writes [files], all in [folder], into the zip [to], their names from there in UTF-8. */
    fun zip(files: List<File>, folder: File, to: File, watch: PackWatch) {
        val entries = listed(files)
        ZipOutputStream(to.outputStream().buffered()).use { out ->
            for ((i, f) in entries.withIndex()) {
                val name = f.relativeTo(folder).invariantSeparatorsPath + if (f.isDirectory) "/" else ""
                watch.at(i, entries.size)
                out.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                if (f.isFile) f.inputStream().use { copy(it, out) { watch.at(i, entries.size) } }
                out.closeEntry()
            }
        }
    }

    /**
     * Takes what [zip] holds, its names in [names], out into the new folder
     * [to]; gives how many entries it left out, whose names lead out of that
     * folder. Throws [TooMuch] for more than [most] entries or [room] bytes, by
     * what the zip says and then by what is written, as the first may be false.
     */
    fun unzip(zip: File, names: Charset, to: File, room: Long, most: Int, watch: PackWatch): Int = ZipFile(zip, names).use { z ->
        val into = to.canonicalFile
        val entries = z.entries().toList()
        if (entries.size > most) throw TooMuch("${zip.path} holds ${entries.size} entries, over $most")
        val said = entries.filter { e -> File(into, slashed(e)).canonicalFile.let { it != into && within(it, into) } }.sumOf { it.size.coerceAtLeast(0) }
        if (said > room) throw TooMuch("${zip.path} holds $said bytes, over the $room there is room for")
        into.mkdirs()
        var skipped = 0
        var written = 0L
        for ((i, entry) in entries.withIndex()) {
            watch.at(i, entries.size)
            val name = slashed(entry)
            val target = File(into, name).canonicalFile
            // A name with ".." or starting with "/" would write elsewhere: it is not taken out, and is counted.
            if (!within(target, into)) {
                skipped++
                continue
            }
            if (target == into) continue
            // Gone by another app's hand: making it again would give a folder with part of the zip in it.
            if (!into.isDirectory) throw IOException("${into.path} is gone")
            if (name.endsWith("/")) {
                target.mkdirs()
                continue
            }
            target.parentFile?.mkdirs()
            z.getInputStream(entry).use { input ->
                target.outputStream().use { out ->
                    copy(input, out) { n ->
                        watch.at(i, entries.size)
                        written += n
                        if (written > room) throw TooMuch("${zip.path} unpacks to more than the $room bytes there is room for")
                    }
                }
            }
            if (entry.time >= 0) target.setLastModified(entry.time)
        }
        skipped
    }

    // Some Windows software writes "\" between the folders of a name, where a zip is to have "/".
    private fun slashed(entry: ZipEntry): String = entry.name.replace('\\', '/')

    /** Whether [file] is [folder] or in it. */
    fun within(file: File, folder: File): Boolean = file == folder || file.path.startsWith(folder.path.trimEnd(File.separatorChar) + File.separator)

    // [input] into [out], [before] each piece of n bytes is written.
    private inline fun copy(input: InputStream, out: OutputStream, before: (Int) -> Unit) {
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return
            before(n)
            out.write(buffer, 0, n)
        }
    }
}
