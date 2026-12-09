package org.geocrew.android

import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrashesTest {
    @Test
    fun aReportSaysWhatAndWhere() {
        val text = Crashes.report("0.3.0", "samsung SM-S921", "15 (API 35)", "main", IllegalStateException("no project is open"), 0L)
        assertTrue(text.startsWith("GeoCrew 0.3.0\n"), text)
        assertTrue("Phone: samsung SM-S921" in text)
        assertTrue("Time: 1970-01-01 00:00:00 UTC" in text)
        assertTrue("java.lang.IllegalStateException: no project is open" in text, "the error")
        assertTrue("CrashesTest" in text, "where in the code")
    }

    @Test
    fun onlyTheNewestAreKeptAndPacked() {
        val dir = Files.createTempDirectory("crashes").toFile()
        assertNull(Crashes.pack(dir, dir.resolve("out/none.zip")), "nothing to pack")
        repeat(Crashes.KEEP + 2) { Crashes.write(dir, "crash $it") }
        val kept = Crashes.reports(dir)
        assertEquals(Crashes.KEEP, kept.size)
        assertEquals("crash 2", kept.first().readText(), "the two oldest went")
        assertEquals("crash ${Crashes.KEEP + 1}", kept.last().readText())
        val zip = Crashes.pack(dir, dir.resolve("out/crashes.zip"))!!
        ZipFile(zip).use { z -> assertEquals(kept.map { it.name }.toSet(), z.entries().toList().map { it.name }.toSet()) }
        dir.deleteRecursively()
    }
}
