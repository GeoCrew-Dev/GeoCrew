package org.geocrew.core.files

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

/**
 * Writing a user's own data file in its place (ADR 0005) without ever
 * leaving it half written: a GeoPackage, or a Shapefile with the files that go
 * with it. The change is made on copies in a folder beside it ([begin]); once
 * they are whole and on the disk, [commit] puts them in the originals' place
 * one after the other, by a list written first. The power may go at any
 * moment: before the list is there the originals are as they were, and from
 * then on [recover] puts the rest in place.
 */
object InPlace {
    /** The files a Shapefile is of, by extension; what else is beside it by its name is somebody else's. */
    private val PARTS = setOf("shp", "shx", "dbf", "prj", "cpg", "qpj", "sbn", "sbx", "qix", "cst", "ain", "aih", "atx", "fbn", "fbx", "ixs", "mxs")

    /** Of those, the ones that hold the data and say how to read it. */
    private val DATA = setOf("shp", "shx", "dbf", "prj", "cpg")

    private const val LIST = "commit"
    private const val HEAD = "geocrew 1"
    private const val END = "end"

    /** The files of [file] that are there, itself first: a GeoPackage alone, a Shapefile with its others, whatever the case of their extensions. */
    fun files(file: File): List<File> {
        if (!file.extension.equals("shp", ignoreCase = true)) return listOf(file).filter(File::isFile)
        val base = file.nameWithoutExtension
        return file.absoluteFile.parentFile.listFiles().orEmpty().filter { it.isFile && it.nameWithoutExtension == base && it.extension.lowercase() in PARTS }.sortedBy { it.name != file.name }
    }

    /** The extensions Shapefile [file] cannot do without and has not got; none for any other file. */
    fun missing(file: File): List<String> {
        if (!file.extension.equals("shp", ignoreCase = true)) return emptyList()
        val there = files(file).map { it.extension.lowercase() }
        return listOf("shx", "dbf").filter { it !in there }
    }

    /** What stands for a file as it is: its [size], when it was last [changed], and the digest of what is in it. */
    data class Stamp(val name: String, val size: Long, val changed: Long, val digest: String) {
        override fun toString() = "$size $changed $digest $name"

        companion object {
            fun of(line: String): Stamp? = line.split(' ', limit = 4).takeIf { it.size == 4 }?.let { (size, changed, digest, name) ->
                Stamp(name, size.toLongOrNull() ?: return null, changed.toLongOrNull() ?: return null, digest)
            }
        }
    }

    fun stamp(file: File): List<Stamp> = data(file).map { Stamp(it.name, it.length(), it.lastModified(), digest(it)) }

    /** Whether [file] has in it what it had when [stamps] were taken. What only looks touched, as a copy put back has another time, is read. */
    fun unchanged(file: File, stamps: List<Stamp>): Boolean {
        val now = data(file).associateBy { it.name }
        return now.keys == stamps.map { it.name }.toSet() && stamps.all { s ->
            val f = now.getValue(s.name)
            f.length() == s.size && (f.lastModified() == s.changed || digest(f) == s.digest)
        }
    }

    private fun data(file: File) = files(file).filter { it == file || it.extension.lowercase() in DATA }.sortedBy { it.name }

    /**
     * What says that another program has [file] open, or left it in the middle
     * of a change: the name of a file beside it, or its own when it is locked;
     * null when nothing does. SQLite keeps what it has not put into a
     * GeoPackage yet beside it, and ArcGIS a lock for each who reads a
     * Shapefile.
     */
    fun busy(file: File): String? {
        val folder = file.absoluteFile.parentFile
        if (file.extension.equals("shp", ignoreCase = true)) {
            val base = file.nameWithoutExtension + "."
            folder.listFiles().orEmpty().firstOrNull { it.name.startsWith(base, ignoreCase = true) && it.name.endsWith(".lock", ignoreCase = true) }?.let { return it.name }
        } else {
            for (end in listOf("-wal", "-journal")) File(folder, file.name + end).let { if (it.length() > 0) return it.name }
        }
        return files(file).firstOrNull { it.extension.lowercase() in setOf("shp", "dbf", "gpkg") && locked(it) }?.name
    }

    /** Whether [file] can be changed where it is: it can be written, and so can the folder it is in. */
    fun writable(file: File): Boolean = files(file).all(File::canWrite) && try {
        File.createTempFile(".geocrew", null, file.absoluteFile.parentFile).delete()
    } catch (_: IOException) {
        false
    }

    private fun locked(file: File): Boolean = try {
        RandomAccessFile(file, "rw").use { f -> f.channel.tryLock()?.also { it.release() } == null }
    } catch (_: OverlappingFileLockException) {
        true
    }

    /**
     * Copies of [file] and its others beside them, called with [word] after
     * the name (断层.原件.shp), numbered when there are such already: the first
     * of them. Whole and read back before they get their names; none is left when that fails.
     */
    fun keep(file: File, word: String): File {
        val all = files(file)
        val folder = file.absoluteFile.parentFile
        fun named(f: File, n: Int) = File(folder, f.nameWithoutExtension + "." + word + (if (n == 1) "" else " $n") + "." + f.extension)
        val n = generateSequence(1) { it + 1 }.first { n -> all.none { named(it, n).exists() } }
        val parts = all.map { File(folder, "." + named(it, n).name + ".part") }
        val made = ArrayList<File>()
        try {
            for ((from, part) in all.zip(parts)) {
                from.copyTo(part, overwrite = true)
                sync(part)
                if (digest(part) != digest(from)) throw IOException("the copy of ${from.name} is not like it")
            }
            for ((from, part) in all.zip(parts)) {
                val to = named(from, n)
                if (!part.renameTo(to)) throw IOException("cannot name ${to.name}")
                to.setLastModified(from.lastModified())
                made += to
            }
            sync(folder)
        } catch (e: IOException) {
            (parts + made).forEach { it.delete() }
            throw e
        }
        return made.first()
    }

    /** The folder the change of [file] is made in: beside it, for only then can files be moved in one go. */
    private fun work(file: File) = File(file.absoluteFile.parentFile, ".${file.name}.geocrew")

    /** Copies of [file] and its others to change: the copy of [file], in a folder of their own, where they have the same names. */
    fun begin(file: File): File {
        recover(file)
        val work = work(file)
        if (!work.mkdirs()) throw IOException("cannot write in ${work.parent}")
        for (f in files(file)) f.copyTo(File(work, f.name))
        return File(work, file.name)
    }

    /** Gives up what [begin] began: the originals are as they were. */
    fun drop(file: File) {
        if (!File(work(file), LIST).isFile) work(file).deleteRecursively()
    }

    /**
     * Puts the copies [begin] made, changed by now and closed, in the place of
     * [file] and its others; an original that has no copy any more, as an index
     * that no longer holds, goes. [was] is what the originals were when the
     * copies were made. [said] hears of each step, for tests.
     */
    fun commit(file: File, was: List<Stamp>, said: (String) -> Unit = {}) {
        val work = work(file)
        val put = work.listFiles().orEmpty().filter(File::isFile)
        if (put.none { it.name == file.name }) throw IOException("nothing was made of ${file.name}")
        put.forEach { sync(it); said("sync ${it.name}") }
        val names = put.map { it.name }.toSet()
        val list = listOf(HEAD) + put.map { "put ${it.name}" } + files(file).filter { it.name !in names }.map { "gone ${it.name}" } + was.map { "was $it" } + END
        val part = File(work, "$LIST.part")
        part.writeText(list.joinToString("\n"))
        sync(part)
        said("list")
        if (!part.renameTo(File(work, LIST))) throw IOException("cannot write in $work")
        sync(work)
        said("listed")
        put(file, list, said)
    }

    /**
     * Ends what a change of [file] cut short left: puts the rest of it in
     * place when it was whole, else takes it away; so too when none of it was
     * put yet and somebody has changed the originals since. True when it did either.
     */
    fun recover(file: File): Boolean {
        val work = work(file)
        if (!work.exists()) return false
        val list = File(work, LIST).takeIf(File::isFile)?.readText()?.split("\n")
        val whole = list != null && list.first() == HEAD && list.last() == END
        if (whole && (begun(work, list!!) || unchanged(file, list.filter { it.startsWith("was ") }.mapNotNull { Stamp.of(it.removePrefix("was ")) }))) put(file, list) {} else work.deleteRecursively()
        return true
    }

    // Whether any of [list] is in its place already: then the rest must follow, whatever there is by now.
    private fun begun(work: File, list: List<String>) = list.any { it.startsWith("put ") && !File(work, it.removePrefix("put ")).exists() }

    private fun put(file: File, list: List<String>, said: (String) -> Unit) {
        val work = work(file)
        val folder = work.parentFile
        for (line in list) {
            val name = line.substringAfter(' ')
            if (line.startsWith("put ")) {
                // One that is not there any more was put before the power went.
                val from = File(work, name)
                if (from.exists() && !from.renameTo(File(folder, name))) throw IOException("cannot put $name in its place")
            } else if (line.startsWith("gone ")) {
                File(folder, name).let { if (it.exists() && !it.delete()) throw IOException("cannot take $name away") }
            } else {
                continue
            }
            said(line)
        }
        sync(folder)
        File(work, LIST).delete()
        said("unlisted")
        work.deleteRecursively()
    }

    private fun sync(file: File) {
        // A folder cannot be synced everywhere; a file must be.
        if (file.isDirectory) runCatching { FileChannel.open(file.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        else FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
    }

    private fun digest(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val piece = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(piece)
                if (n < 0) break
                digest.update(piece, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
