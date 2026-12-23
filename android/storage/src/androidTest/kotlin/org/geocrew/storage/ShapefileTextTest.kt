package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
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

    // A .dbf with no code page in its header (byte 29 is 0) and one text field [width] bytes wide, a row for each of
    // [texts] in [charset]: cut to the width byte by byte and filled up with spaces, as programs write them.
    private fun dbf(charset: Charset, width: Int, vararg texts: String): ByteArray {
        val header = ByteArray(65)
        header[0] = 3
        header[4] = texts.size.toByte()
        header[8] = 65 // header length: the 32 bytes, one field's 32 and the end mark
        header[10] = (1 + width).toByte() // a row: the deletion mark and the field
        "NAME".toByteArray().copyInto(header, 32)
        header[32 + 11] = 'C'.code.toByte()
        header[32 + 16] = width.toByte()
        header[64] = 0x0D
        return texts.fold(header) { all, text ->
            val bytes = text.toByteArray(charset)
            all + byteArrayOf(0x20) + ByteArray(width) { i -> if (i < bytes.size) bytes[i] else 0x20 }
        }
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

    // Zip [name]'s folders: each path's Shapefiles by what they are called, and those of them in GBK.
    private fun folders(zip: File) = ZippedShapefiles.folders(zip).map { f -> Triple(f.label, f.layers.values.toList(), ZippedShapefiles.inGbk(zip, f).map(f.layers::getValue)) }

    @Test
    fun gbkTextIsReadAsGbkAlsoInAZipWithGbkNames() {
        val loose = File(dir, "地质点.dbf").apply { writeBytes(dbf(gbk, 20, "花岗岩")) }
        File(dir, "地质点.shp").writeBytes(ByteArray(100))
        assertEquals("CP936", ShapefileText.undeclared(File(dir, "地质点.shp")))
        val old = zip("旧.zip", gbk, mapOf("地质点.shp" to ByteArray(100), "地质点.dbf" to loose.readBytes(), "产状.shp" to ByteArray(100), "产状.dbf" to dbf(Charsets.UTF_8, 20, "片麻岩")))
        assertEquals(listOf(Triple("旧", listOf("地质点", "产状"), listOf("地质点"))), folders(old))
    }

    @Test
    fun utf8OrDeclaredTextIsLeftAlone() {
        fun inGbk(name: String, names: Charset, entries: Map<String, ByteArray>) = folders(zip(name, names, entries)).single().third
        assertEquals(emptyList(), inGbk("新.zip", Charsets.UTF_8, mapOf("地质点.shp" to ByteArray(100), "地质点.dbf" to dbf(Charsets.UTF_8, 20, "花岗岩"))))
        // A .cpg says what it is.
        assertEquals(emptyList(), inGbk("说了.zip", gbk, mapOf("地质点.shp" to ByteArray(100), "地质点.dbf" to dbf(gbk, 20, "花岗岩"), "地质点.cpg" to "GBK".toByteArray())))
        // Plain ASCII reads the same either way.
        assertEquals(emptyList(), inGbk("英文.zip", Charsets.UTF_8, mapOf("points.shp" to ByteArray(100), "points.dbf" to dbf(Charsets.UTF_8, 20, "granite"))))
        assertNull(ShapefileText.undeclared(File(dir, "没有.gpkg")))
    }

    @Test
    fun utf8CutToTheFieldWidthIsStillUtf8() {
        // 灰岩灰岩 is 12 bytes in UTF-8: cut to 10, its last character is half there. 片麻岩 is filled up with a space.
        assertFalse(ShapefileText.notUtf8(dbf(Charsets.UTF_8, 10, "灰岩灰岩", "片麻岩").inputStream()))
        assertTrue(ShapefileText.notUtf8(dbf(gbk, 10, "灰岩灰岩", "片麻岩").inputStream()))
    }

    @Test
    fun inAZipEachShapefileIsLookedAtOnItsOwn() {
        val mixed = zip(
            "混合.zip", Charsets.UTF_8,
            mapOf(
                "旧/地质点.shp" to ByteArray(100), "旧/地质点.dbf" to dbf(gbk, 20, "花岗岩"),
                "旧/产状.shp" to ByteArray(100), "旧/产状.dbf" to dbf(Charsets.UTF_8, 20, "片麻岩"),
                "说了/样品.SHP" to ByteArray(100), "说了/样品.DBF" to dbf(gbk, 20, "砂岩"), "说了/样品.CPG" to "GBK".toByteArray(),
                "照片/1.jpg" to ByteArray(10), "__MACOSX/旧/._地质点.shp" to ByteArray(10), "旧/._产状.shp" to ByteArray(10),
            ),
        )
        assertEquals(listOf(Triple("旧", listOf("地质点", "产状"), listOf("地质点")), Triple("说了", listOf("样品"), emptyList())), folders(mixed))
    }

    @Test
    fun namesInAZipAreReadAsTheyWereWritten() {
        // Said to be UTF-8, in GBK with nothing said, and Latin letters that are no Chinese, whatever their bytes would be in GBK.
        for ((i, names) in listOf(Charsets.UTF_8, gbk).withIndex()) {
            assertEquals(listOf(Triple("二队", listOf("地质点"), emptyList<String>())), folders(zip("$i.zip", names, mapOf("资料/二队/地质点.shp" to ByteArray(100)))))
        }
        assertEquals(listOf(Triple("e", listOf("éé"), emptyList<String>())), folders(zip("e.zip", Charsets.UTF_8, mapOf("éé.shp" to ByteArray(100)))))
        // Not a zip, and a zip with no Shapefile.
        assertEquals(emptyList(), ZippedShapefiles.folders(File(dir, "坏.zip").apply { writeText("PK") }))
        assertEquals(emptyList(), ZippedShapefiles.folders(zip("空.zip", Charsets.UTF_8, mapOf("a.txt" to ByteArray(1)))))
    }
}
