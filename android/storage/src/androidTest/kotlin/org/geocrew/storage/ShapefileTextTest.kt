package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// Shapefiles that do not say their encoding: GBK text is read as GBK, in a zip whose names are GBK too (review finding 43).
@RunWith(AndroidJUnit4::class)
class ShapefileTextTest {
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "shapefile-text")
    private val gbk = Charset.forName("GBK")

    @Before
    fun setUp() {
        dir.deleteRecursively()
        dir.mkdirs()
    }

    // A .dbf with no code page in its header (byte 29 is 0) whose one row holds [text] in [charset].
    private fun dbf(text: String, charset: Charset): ByteArray {
        val header = ByteArray(33)
        header[0] = 3
        header[8] = 33 // header length: the 32 bytes and the end mark
        header[32] = 0x0D
        return header + byteArrayOf(0x20) + text.toByteArray(charset)
    }

    private fun zip(name: String, names: Charset, entries: Map<String, ByteArray>): File {
        val file = File(dir, name)
        ZipOutputStream(file.outputStream(), names).use { out ->
            for ((entry, bytes) in entries) {
                out.putNextEntry(ZipEntry(entry))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    @Test
    fun gbkTextIsReadAsGbkAlsoInAZipWithGbkNames() {
        val loose = File(dir, "地质点.dbf").apply { writeBytes(dbf("花岗岩", gbk)) }
        File(dir, "地质点.shp").writeBytes(ByteArray(100))
        assertEquals("CP936", ShapefileText.undeclared(File(dir, "地质点.shp")))
        assertEquals("CP936", ShapefileText.undeclared(zip("旧.zip", gbk, mapOf("地质点.shp" to ByteArray(100), "地质点.dbf" to loose.readBytes()))))
    }

    @Test
    fun utf8OrDeclaredTextIsLeftAlone() {
        assertNull(ShapefileText.undeclared(zip("新.zip", Charsets.UTF_8, mapOf("地质点.shp" to ByteArray(100), "地质点.dbf" to dbf("花岗岩", Charsets.UTF_8)))))
        // A .cpg says what it is.
        assertNull(ShapefileText.undeclared(zip("说了.zip", gbk, mapOf("地质点.dbf" to dbf("花岗岩", gbk), "地质点.cpg" to "GBK".toByteArray()))))
        // Plain ASCII reads the same either way.
        assertNull(ShapefileText.undeclared(zip("英文.zip", Charsets.UTF_8, mapOf("points.dbf" to dbf("granite", Charsets.UTF_8)))))
    }
}
