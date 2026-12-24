package org.geocrew.core.project.maps

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.core.project.maps.TilePack.Wrong

/** Against files written by others: deep.pmtiles by the pmtiles package of Protomaps (3.x, Python), water.pmtiles by GDAL 3.12. */
class PmTilesTest {
    private val dir = Files.createTempDirectory("pm").toFile()

    @AfterTest
    fun clear() {
        dir.deleteRecursively()
    }

    private fun resource(name: String): File = File("src/test/resources/maps/$name").copyTo(File(dir, name), overwrite = true)
    private fun md5(bytes: ByteArray) = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    /** Against zxy_to_tileid of the pmtiles package. */
    @Test
    fun aTilesPlaceIsWhereTheFormatHasIt() {
        for ((tile, id) in listOf(
            Triple(0, 0, 0) to 0L, Triple(1, 1, 0) to 4L, Triple(2, 3, 1) to 17L, Triple(5, 26, 12) to 1161L, Triple(14, 13311, 6793) to 304114321L,
            Triple(20, 850000, 420000) to 1245957206613L, Triple(26, 67108863, 0) to 6004799503160660L,
        )) assertEquals(id, PmTiles.place(tile.first, tile.second, tile.third), "$tile")
    }

    @Test
    fun everyTileOfAnIndexInTwoLevelsIsFound() {
        PmTiles(resource("deep.pmtiles").toPath(), "x").use { pack ->
            assertEquals(
                TilePack.About("全国影像", vector = false, minZoom = 0, maxZoom = 7, bounds = listOf(73.0, 18.0, 135.0, 54.0), credit = listOf(Credit("© 甲", "https://a.example.org"))), pack.about,
            )
            fun body(z: Int, x: Int, y: Int) = pack.tile(z, x, y)?.let { String(it, 8, 2, Charsets.US_ASCII) }
            // The writer read the same tiles back with the package's own reader: which tile has which of its bodies, all 21845.
            val all = arrayOfNulls<String>(21845)
            for (z in 0..7) for (x in 0 until (1 shl z)) for (y in 0 until (1 shl z)) all[PmTiles.place(z, x, y).toInt()] = body(z, x, y) ?: "-"
            assertEquals("aaf766573a52ed93d11acaa97da1c81b", md5(all.withIndex().joinToString("") { (i, b) -> "$i:$b;" }.toByteArray()))
            assertEquals(listOf(29, 25, 39), listOf(pack.tile(0, 0, 0), pack.tile(7, 57, 115), pack.tile(7, 127, 0)).map { it?.size })
            for ((z, x, y) in listOf(Triple(8, 0, 0), Triple(1, 2, 0), Triple(1, -1, 0), Triple(-1, 0, 0), Triple(40, 0, 0))) assertNull(pack.tile(z, x, y), "$z/$x/$y")
        }
    }

    @Test
    fun shapesComeUnpackedWithTheNamesOfTheirLayers() {
        PmTiles(resource("water.pmtiles").toPath(), "x").use { pack ->
            assertEquals(listOf(true, 0, 4, listOf("water"), 512), pack.about.let { listOf(it.vector, it.minZoom, it.maxZoom, it.layers, it.tileSize) })
            assertEquals(listOf(110.0, 30.0, 120.0, 32.0), pack.about.bounds)
            assertEquals("efd7ab779738c549dbecc6311c4f22f7", md5(assertNotNull(pack.tile(4, 13, 6))))
            assertNull(pack.tile(4, 0, 0))
        }
    }

    @Test
    fun aDamagedFileSaysSoAndIsLetGoOf() {
        fun wrong(bytes: ByteArray): Wrong {
            val f = File(dir, "bad.pmtiles").apply { writeBytes(bytes) }
            return assertFailsWith<TilePack.Unusable> { PmTiles(f.toPath(), "x").close() }.wrong.also { assertTrue(f.delete()) }
        }
        val whole = resource("water.pmtiles").readBytes()
        assertEquals(Wrong.DAMAGED, wrong(ByteArray(0)))
        assertEquals(Wrong.DAMAGED, wrong("SQLite format 3".toByteArray() + ByteArray(200)))
        assertEquals(Wrong.DAMAGED, wrong(whole.copyOf(130)))
        for ((at, value) in listOf(7 to 2, 98 to 4, 99 to 5, 99 to 0)) assertEquals(Wrong.KIND, wrong(whole.copyOf().also { it[at] = value.toByte() }), "$at")
        // Anything at all in its bytes: an answer or an IOException, never a hang or a crash.
        val random = Random(7)
        repeat(3_000) {
            val bytes = whole.copyOf()
            repeat(random.nextInt(1, 6)) { bytes[random.nextInt(8, bytes.size)] = random.nextInt().toByte() }
            val f = File(dir, "odd.pmtiles").apply { writeBytes(bytes) }
            try {
                PmTiles(f.toPath(), "x").use { p -> for (z in 0..4) p.tile(z, (1 shl z) / 2, (1 shl z) / 3) }
            } catch (e: IOException) {
                // Said, not crashed.
            }
        }
        // Cut short after it was opened, or while it was copied: only the tiles past the end are missing.
        val cut = resource("deep.pmtiles").apply { writeBytes(readBytes().copyOf(32_600)) }
        PmTiles(cut.toPath(), "x").use { p -> assertFailsWith<IOException> { for (x in 0 until 128) p.tile(7, x, 5) } }
    }
}
