package org.geocrew.core.files

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome

/** Zips made and taken out with the registry's lock let go: what else happens meanwhile, and stopping them. */
class PackingTest {
    private val storage: File = Files.createTempDirectory("packing").toFile().canonicalFile
    private var open: File? = null

    // At each look, what the test does; from another thread it is let in by the latches below.
    private var look: (index: Int, of: Int) -> Unit = { _, _ -> }
    private var last: () -> Unit = {}
    private val registry = ActionRegistry()

    init {
        val watch = object : PackWatch {
            override fun at(index: Int, of: Int) = look(index, of)

            override fun last() = this@PackingTest.last()
        }
        FileActions(File(storage, "GeoCrew").apply { mkdirs() }, top = { storage }, busy = { open }, aside = registry, watch = watch).actions.forEach(registry::register)
    }

    private class Stop : CancellationException("stop")

    @AfterTest
    fun cleanUp() {
        storage.deleteRecursively()
    }

    private suspend fun invoke(action: String, vararg params: Pair<String, String>): Outcome =
        registry.invoke(Caller.USER, action, buildJsonObject { for ((k, v) in params) put(k, v) })

    private suspend fun zip(vararg files: File): Outcome =
        registry.invoke(Caller.USER, FileActions.ZIP, JsonObject(mapOf("paths" to JsonArray(files.map { JsonPrimitive(it.path) }))))

    private fun made(o: Outcome): File = File(assertIs<Outcome.Done>(o, "$o").output.jsonObject.getValue("path").jsonPrimitive.content)

    private fun code(o: Outcome): String = assertIs<Outcome.Failed>(o, "$o").code

    /** Every file and folder under the storage, but the GeoCrew folder, with what is in it. */
    private fun all(): Map<String, String?> = storage.walkTopDown().drop(1).filter { it.name != "GeoCrew" }
        .associate { it.relativeTo(storage).invariantSeparatorsPath to if (it.isFile) it.readBytes().contentHashCode().toString() else null }

    // Untidy: an empty file, an empty folder, one larger than what is copied at a time, names with spaces and Chinese.
    private fun folder(): File = File(storage, "资料").apply {
        File(this, "空 的").mkdirs()
        File(this, "照片/一").mkdirs()
        File(this, "空.txt").writeText("")
        File(this, "照片/一/大.bin").writeBytes(ByteArray(200_001) { (it * 31 % 251).toByte() })
        File(this, "照片/说明 1.txt").writeText("说明")
    }

    /** [work] run until its [at]th look, where [meanwhile] is done by others, then to its end. */
    private fun during(at: Int, work: suspend () -> Outcome, meanwhile: suspend () -> Unit): Outcome = runBlocking {
        val there = CountDownLatch(1)
        val on = CountDownLatch(1)
        var looks = 0
        look = { _, _ ->
            if (++looks == at) {
                there.countDown()
                check(on.await(10, TimeUnit.SECONDS)) { "nobody let it go on" }
            }
        }
        val working = async(Dispatchers.IO) { work() }
        assertTrue(there.await(10, TimeUnit.SECONDS), "it looks $at times")
        // With the lock held these would wait for the zip, which waits for them.
        try {
            withTimeout(5_000) { meanwhile() }
        } finally {
            on.countDown()
        }
        withTimeout(10_000) { working.await() }.also { look = { _, _ -> } }
    }

    @Test
    fun othersGoOnMeanwhileButWhatIsBeingZippedStays() {
        val folder = folder()
        val before = all()
        val zip = made(
            during(3, { zip(folder) }) {
                assertEquals(emptyList(), storage.list()!!.filter { it.endsWith(".zip") }, "no half a zip under its name")
                assertIs<Outcome.Done>(invoke(FileActions.LIST, "path" to storage.path))
                assertIs<Outcome.Done>(invoke(FileActions.MAKE_FOLDER, "path" to storage.path, "name" to "资料.zip"))
                assertEquals(FileActions.PACKING, code(invoke(FileActions.DELETE, "path" to folder.path)))
                assertEquals(FileActions.PACKING, code(invoke(FileActions.RENAME, "path" to File(folder, "空.txt").path, "name" to "b.txt")))
                assertEquals(FileActions.PACKING, code(invoke(FileActions.MOVE, "path" to File(folder, "照片").path, "to" to storage.path)))
            },
        )
        assertEquals("资料 (2).zip", zip.name, "the name was taken meanwhile")
        assertEquals(before + mapOf("资料.zip" to null, zip.name to zip.readBytes().contentHashCode().toString()), all(), "and nothing else is there")
        ZipFile(zip).use { z ->
            assertEquals(setOf("资料/", "资料/空 的/", "资料/空.txt", "资料/照片/", "资料/照片/一/", "资料/照片/一/大.bin", "资料/照片/说明 1.txt"), z.entries().toList().map { it.name }.toSet())
            assertContentEquals(File(folder, "照片/一/大.bin").readBytes(), z.getInputStream(z.getEntry("资料/照片/一/大.bin")).readBytes())
        }
        // Done, they may go; and it comes out as it went in.
        runBlocking {
            assertIs<Outcome.Done>(invoke(FileActions.DELETE, "path" to folder.path))
            val out = made(invoke(FileActions.UNZIP, "path" to zip.path))
            assertEquals("资料 (2)", out.name)
            assertEquals(before, all().filterKeys { it.startsWith("${out.name}/") }.mapKeys { it.key.removePrefix("${out.name}/") })
        }
    }

    @Test
    fun filesChangedOrOfAProjectOpenedMeanwhileMakeNoZip() {
        val folder = folder()
        val changed = during(2, { zip(folder) }) { File(folder, "照片/说明 1.txt").writeText("改过的说明") }
        assertEquals(FileActions.CHANGED, code(changed))
        val before = all()
        val added = during(2, { zip(folder) }) { File(folder, "新的.txt").writeText("新") }
        assertEquals(FileActions.CHANGED, code(added))
        val opened = during(2, { zip(folder) }) { open = File(folder, "照片") }
        assertEquals(FileActions.BUSY, code(opened))
        open = null
        assertEquals(before + ("资料/新的.txt" to "新".toByteArray().contentHashCode().toString()), all(), "nothing is left of any of them")
        // Another file beside them changes nothing.
        made(during(2, { zip(File(folder, "照片")) }) { File(folder, "空.txt").writeText("不空了") })
    }

    @Test
    fun unzippingLooksAgainAtTheFolderAndTheProjectAndTakesAFreeName() {
        val folder = folder()
        val zip = made(runBlocking { zip(folder) })
        val before = all()
        val opened = during(4, { invoke(FileActions.UNZIP, "path" to zip.path) }) {
            assertEquals(before.keys, all().keys.filterNot { it.startsWith(".geocrew-unzip-") }.toSet(), "no half a folder under its name")
            assertEquals(FileActions.PACKING, code(invoke(FileActions.DELETE, "path" to zip.path)))
            open = storage
        }
        assertEquals(FileActions.BUSY, code(opened))
        open = null
        assertEquals(before, all())
        // 资料 is there and 资料 (2) comes to be meanwhile, by another unzipping of the same zip.
        var other: File? = null
        val into = made(during(4, { invoke(FileActions.UNZIP, "path" to zip.path) }) { other = made(invoke(FileActions.UNZIP, "path" to zip.path)) })
        assertEquals("资料 (2)" to "资料 (3)", other!!.name to into.name)
        assertContentEquals(File(folder, "照片/一/大.bin").readBytes(), File(into, "资料/照片/一/大.bin").readBytes())
        // The folder gone by another app's hand: said, not a crash, and nothing made again. Windows keeps a folder that is read from.
        if (File.separatorChar == '\\') return
        val away = File(storage, "搬走").apply { mkdirs() }
        val moved = zip.copyTo(File(away, "资料.zip"))
        val gone = during(4, { invoke(FileActions.UNZIP, "path" to moved.path) }) { check(away.renameTo(File(storage, "搬走了"))) }
        assertEquals(FileActions.NOT_FOUND, code(gone))
        assertTrue(!away.exists())
    }

    @Test
    fun stoppedAtAnyLookNothingIsLeftAndTheNextOneRuns() {
        val folder = folder()
        val zip = made(runBlocking { zip(folder) })
        val before = all()
        suspend fun unzip() = invoke(FileActions.UNZIP, "path" to zip.path)
        for (work in listOf<suspend () -> Outcome>({ zip(folder) }, ::unzip)) {
            var looks = 0
            val places = ArrayList<Pair<Int, Int>>()
            look = { i, of -> looks++; places += i to of }
            val whole = made(runBlocking { work() })
            whole.deleteRecursively()
            assertEquals(before, all())
            assertTrue(looks > 8, "at each of 7 entries, and at the pieces of the large one: $looks")
            assertEquals((0 until places.first().second).toSet(), places.map { it.first }.toSet(), "every entry is counted")
            for (at in 1..looks) {
                var n = 0
                look = { _, _ -> if (++n == at) throw Stop() }
                assertFailsWith<Stop> { runBlocking { work() } }
                assertEquals(before, all(), "stopped at look $at of $looks")
            }
            look = { _, _ -> }
            last = { throw Stop() }
            assertFailsWith<Stop> { runBlocking { work() } }
            assertEquals(before, all(), "stopped just before it gets its name")
            last = {}
            made(runBlocking { withTimeout(5_000) { work() } }).deleteRecursively()
        }
    }

    @Test
    fun whatAStoppedAppLeftGoesWithTheNextOneAndNothingLikeItDoes() {
        val folder = folder()
        val left = File(storage, ".geocrew-zip-123.part").apply { writeText("half") }
        val leftFolder = File(storage, ".geocrew-unzip-45.part/资料").apply { mkdirs() }
        val not = listOf(".geocrew-zip-.part", ".geocrew-zip-123.part.txt", "geocrew-zip-123.part", ".geocrew-zip-12a.part").map { File(storage, it).apply { writeText("mine") } }
        // One in the folder that is zipped is not the user's either, and does not go along.
        File(folder, ".geocrew-zip-9.part").writeText("half")
        val zip = made(runBlocking { zip(folder) })
        assertTrue(!left.exists() && !leftFolder.parentFile.exists())
        assertTrue(not.all { it.readText() == "mine" })
        assertTrue(ZipFile(zip).use { z -> z.entries().toList().none { ".part" in it.name } })
    }
}
