package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.geocrew.core.project.LongWork
import org.junit.Test
import org.junit.runner.RunWith

/** GDAL in a process of its own, ended when the user stops it. Needs a phone: there is no other process on a computer's JVM. */
@RunWith(AndroidJUnit4::class)
class GdalProcessTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.filesDir, "gdal-process").apply { deleteRecursively(); mkdirs() }
    private val gdal = GdalProcess(context)

    // The app sees its own processes there.
    private fun running(): Boolean = File("/proc").listFiles { f -> f.name.all(Char::isDigit) }.orEmpty()
        .any { p -> runCatching { File(p, "cmdline").readText().trim('\u0000', ' ').endsWith(":gdal") }.getOrDefault(false) }

    private fun gone() = (0 until 50).any { !running().also { r -> if (r) Thread.sleep(100) } }

    // 12000 by 12000 numbers with decimals, pressed to little.
    private fun big() = File(folder, "big.tif").also { file ->
        gdal.session { run -> run(arrayOf("raster", "create", "--size", "12000,12000", "--band-count", "1", "--ot", "Float32", "--crs", "EPSG:4547", "--bbox", "500000,3300000,860000,3660000", "--burn", "7", "--co", "COMPRESS=DEFLATE", "--co", "TILED=YES", file.path)) }
    }

    @Test
    fun itAnswersAndSaysWhatGdalSays() {
        val said = gdal.session { run ->
            run(arrayOf("raster", "create", "--size", "10,10", "--band-count", "1", "--ot", "Byte", File(folder, "small.tif").path))
            run(arrayOf("raster", "info", "--format", "json", File(folder, "small.tif").path))
        }
        assertTrue("\"size\"" in said, said)
        val failure = assertFailsWith<RuntimeException> { gdal.session { run -> run(arrayOf("raster", "info", "/nowhere.tif")) } }
        assertTrue("nowhere" in failure.message.orEmpty(), failure.message)
        assertTrue(gone(), "it goes with the session")
    }

    @Test
    fun stoppedItEndsThereAndThenAndTheNextRunIsAsEver() {
        val file = big()
        val work = LongWork()
        LongWork.current.set(work)
        try {
            thread {
                Thread.sleep(1500)
                work.stop()
            }
            val began = System.nanoTime()
            assertFailsWith<LongWork.Stopped> {
                gdal.session { run ->
                    // Hours, if it were let: each new pixel weighs thousands.
                    run(arrayOf("raster", "resize", "--size", "11000,11000", "--resampling", "lanczos", "--output-format", "GTiff", file.path, File(folder, "a.tif").path))
                    run(arrayOf("raster", "fill-nodata", "--smoothing-iterations", "500", "--output-format", "GTiff", file.path, File(folder, "b.tif").path))
                }
            }
            assertTrue(System.nanoTime() - began < 5_000_000_000, "${(System.nanoTime() - began) / 1_000_000} ms")
        } finally {
            LongWork.current.remove()
        }
        assertTrue(gone(), "GDAL's process is ended")
        assertEquals(1, gdal.session { run -> Regex("\"size\"").findAll(run(arrayOf("raster", "info", "--format", "json", file.path))).count().coerceAtMost(1) })
    }
}
