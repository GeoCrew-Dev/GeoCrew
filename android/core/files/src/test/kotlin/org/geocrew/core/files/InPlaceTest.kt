package org.geocrew.core.files

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A user's own file is never left half written, whenever the power goes. */
class InPlaceTest {
    private val folder: File = Files.createTempDirectory("inplace").toFile()

    @AfterTest
    fun clean() {
        folder.setWritable(true)
        folder.deleteRecursively()
    }

    private val shp = File(folder, "断层.shp")

    // A Shapefile's files, each with something of its own in it, and others' files beside it.
    private fun shapefile() {
        folder.listFiles().orEmpty().forEach { it.deleteRecursively() }
        for (ext in listOf("shp", "shx", "dbf", "PRJ", "sbn")) File(folder, "断层.$ext").writeText("old $ext")
        File(folder, "断层.xlsx").writeText("somebody's")
        File(folder, "断层2.shp").writeText("another")
    }

    private fun there() = folder.listFiles().orEmpty().filter(File::isFile).associate { it.name to it.readText() }

    // The change: every part written anew, the index gone, a .cpg that was not there.
    private fun change() {
        val copy = InPlace.begin(shp)
        for (ext in listOf("shp", "shx", "dbf")) File(copy.parentFile, "断层.$ext").writeText("new $ext")
        File(copy.parentFile, "断层.sbn").delete()
        File(copy.parentFile, "断层.cpg").writeText("UTF-8")
    }

    private class PowerCut : RuntimeException()

    @Test
    fun whereverThePowerGoesItIsTheOldOneOrTheNewOne() {
        shapefile()
        val old = there()
        val new = old - "断层.sbn" + mapOf("断层.shp" to "new shp", "断层.shx" to "new shx", "断层.dbf" to "new dbf", "断层.cpg" to "UTF-8")
        var steps = 0
        change()
        InPlace.commit(shp, InPlace.stamp(shp)) { steps++ }
        assertEquals(new, there())
        assertTrue(steps > 10, "$steps")
        var left = 0
        for (at in 0 until steps) {
            shapefile()
            change()
            var n = 0
            assertFailsWith<PowerCut> { InPlace.commit(shp, InPlace.stamp(shp)) { if (n++ == at) throw PowerCut() } }
            // Mixed only while the list is there to end it by.
            if (there() != old && there() != new) assertTrue(File(folder, ".断层.shp.geocrew/commit").isFile, "step $at")
            assertTrue(InPlace.recover(shp) || there() == new, "step $at")
            assertTrue(there() == old || there() == new, "step $at: ${there()}")
            if (there() == old) left++
            assertEquals(there().size, folder.list()!!.size, "nothing of the change is left beside it")
            assertFalse(InPlace.recover(shp))
        }
        // The steps before the list is there leave the old one: a sync of each of the five files, and the list half written.
        assertEquals(6, left)
    }

    /** The power goes while the copies are made or changed: nothing was done to the originals. */
    @Test
    fun aChangeNotEndedIsNone() {
        shapefile()
        val old = there()
        change()
        assertEquals(old, there())
        assertTrue(InPlace.recover(shp))
        assertEquals(old, there())
        change()
        InPlace.drop(shp)
        assertEquals(old.keys, folder.list()!!.toSet())
        // A list cut short counts for nothing either.
        change()
        File(folder, ".断层.shp.geocrew/commit").writeText("geocrew 1\nput 断层.shp\nput 断")
        InPlace.recover(shp)
        assertEquals(old, there())
    }

    /** The list is there, none of it done yet, and somebody has saved the original since: theirs stays. */
    @Test
    fun whatSomebodyChangedSinceIsNotOverwritten() {
        shapefile()
        change()
        assertFailsWith<PowerCut> { InPlace.commit(shp, InPlace.stamp(shp)) { if (it == "listed") throw PowerCut() } }
        File(folder, "断层.dbf").writeText("theirs, newer")
        InPlace.recover(shp)
        assertEquals("theirs, newer" to "old shp", there()["断层.dbf"] to there()["断层.shp"])
        assertEquals(there().size, folder.list()!!.size)
    }

    @Test
    fun theOriginalsAreKeptOnce() {
        shapefile()
        val old = there()
        File(folder, "断层.原件.dbf").writeText("somebody's own")
        val kept = InPlace.keep(shp, "原件")
        assertEquals("断层.原件 2.shp", kept.name)
        for (ext in listOf("shp", "shx", "dbf", "PRJ", "sbn")) assertEquals("old $ext", File(folder, "断层.原件 2.$ext").readText())
        assertEquals("somebody's own", File(folder, "断层.原件.dbf").readText())
        assertEquals(old, there().filterKeys { "原件" !in it })
        assertEquals(old.size + 1 + 5, folder.list()!!.size)
    }

    @Test
    fun aFolderThatCannotBeWrittenLeavesAllAsItIs() {
        shapefile()
        val old = there()
        // In place of a folder without permission, which a test run as root would write in: a file where the work is to go.
        File(folder, ".断层.shp.geocrew").writeText("x")
        File(folder, ".断层.shp.geocrew").setWritable(false)
        assertTrue(InPlace.writable(shp))
        if (!folder.setWritable(false) || File(folder, "probe").createNewFile()) return
        assertFalse(InPlace.writable(shp))
        assertFailsWith<IOException> { InPlace.begin(shp) }
        assertFailsWith<IOException> { InPlace.keep(shp, "原件") }
        folder.setWritable(true)
        assertEquals(old, there() - ".断层.shp.geocrew")
    }

    @Test
    fun itIsKnownWhetherSomebodyElseChangedIt() {
        shapefile()
        val stamps = InPlace.stamp(shp)
        assertEquals(stamps, stamps.map { InPlace.Stamp.of(it.toString())!! })
        assertTrue(InPlace.unchanged(shp, stamps))
        // Copied away and back: another time, the same in it.
        shp.setLastModified(1_700_000_000_000)
        assertTrue(InPlace.unchanged(shp, stamps))
        File(folder, "断层.xlsx").writeText("saved again")
        assertTrue(InPlace.unchanged(shp, stamps))
        // As long as before, and not the same.
        File(folder, "断层.dbf").writeText("OLD dbf")
        File(folder, "断层.dbf").setLastModified(1_700_000_000_000)
        assertFalse(InPlace.unchanged(shp, stamps))
        shapefile()
        File(folder, "断层.cpg").writeText("GBK")
        assertFalse(InPlace.unchanged(shp, stamps))
        assertNull(InPlace.Stamp.of("1 2"))
    }

    @Test
    fun somebodyElseHasItOpen() {
        shapefile()
        assertNull(InPlace.busy(shp))
        File(folder, "断层2.shp.PC1.12.34.sr.lock").writeText("")
        assertNull(InPlace.busy(shp))
        File(folder, "断层.shp.PC1.12.34.sr.lock").writeText("")
        assertEquals("断层.shp.PC1.12.34.sr.lock", InPlace.busy(shp))
        val gpkg = File(folder, "图.gpkg").apply { writeText("x") }
        assertNull(InPlace.busy(gpkg))
        val wal = File(folder, "图.gpkg-wal").apply { writeText("") }
        assertNull(InPlace.busy(gpkg), "an empty one has nothing that is not in the file")
        wal.writeText("not in the file yet")
        assertEquals("图.gpkg-wal", InPlace.busy(gpkg))
        wal.delete()
        java.io.RandomAccessFile(gpkg, "rw").use { f ->
            f.channel.lock().use { assertEquals("图.gpkg", InPlace.busy(gpkg)) }
        }
        assertNull(InPlace.busy(gpkg))
    }

    @Test
    fun whatAShapefileCannotDoWithout() {
        shapefile()
        assertEquals(emptyList(), InPlace.missing(shp))
        File(folder, "断层.dbf").delete()
        assertEquals(listOf("dbf"), InPlace.missing(shp))
        File(folder, "断层.shx").delete()
        assertEquals(listOf("shx", "dbf"), InPlace.missing(shp))
        assertEquals(emptyList(), InPlace.missing(File(folder, "图.gpkg")))
    }
}
