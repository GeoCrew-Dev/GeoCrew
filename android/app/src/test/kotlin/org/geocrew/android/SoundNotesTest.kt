package org.geocrew.android

import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.geocrew.android.NoteTaking.Phase
import org.junit.Test

class SoundNotesTest {
    // A microphone that writes a file a recording, as MediaRecorder does; [busy], another app has it.
    private class FakeRecorder(private val dir: File, private val clock: () -> Long) : SoundRecorder {
        var busy = false
        private var under: Pair<File, Long>? = null
        private var n = 0

        override fun start(): Boolean {
            if (busy) return false
            under = File(dir, "${n++}.m4a").apply { writeText("sound") } to clock()
            return true
        }

        override fun stop(): Pair<File, Long>? {
            val (file, since) = under ?: return null
            under = null
            val ms = clock() - since
            if (ms < MIN_VOICE_MS) file.delete()
            return if (ms < MIN_VOICE_MS) null else file to ms
        }

        override fun cancel() {
            under?.first?.delete()
            under = null
        }
    }

    private fun taking(test: (NoteTaking, FakeRecorder, File, (Long) -> Unit) -> Unit) {
        val dir = Files.createTempDirectory("notes").toFile()
        try {
            var now = 5_000L
            val recorder = FakeRecorder(dir) { now }
            test(NoteTaking(recorder, { now }, maxMs = 60_000), recorder, dir) { now += it }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aNoteIsRecordedHeardAndKept() = taking { note, _, dir, wait ->
        note.begin()
        assertEquals(Phase.RECORDING, note.phase)
        wait(12_300)
        note.tick()
        assertEquals(12_300, note.elapsed)
        note.end()
        assertEquals(Phase.DONE to 12_300L, note.phase to note.elapsed)
        // Ended twice (a tap as the app leaves the screen), it is the same note.
        wait(4_000)
        note.end()
        assertEquals(Phase.DONE to 12_300L, note.phase to note.elapsed)
        val file = note.take()!!
        // Kept: closing the dialog takes nothing away.
        note.drop()
        assertTrue(file.exists())
        assertEquals(1, dir.list()!!.size)
        assertNull(note.take())
    }

    @Test
    fun whatIsNotKeptLeavesNoFile() = taking { note, recorder, dir, wait ->
        note.begin()
        wait(3_000)
        note.drop() // cancelled while recording
        assertEquals(0, dir.list()!!.size)
        note.begin()
        wait(3_000)
        note.end()
        note.begin() // recorded anew
        assertEquals(1, dir.list()!!.size)
        wait(400)
        note.end()
        assertEquals(Phase.SHORT, note.phase)
        assertEquals(0L, note.elapsed)
        recorder.busy = true
        note.begin()
        assertEquals(Phase.BUSY, note.phase)
        note.end()
        assertEquals(Phase.BUSY, note.phase, "nothing to end")
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun aNoteEndsByItselfAtItsLongest() = taking { note, _, _, wait ->
        note.begin()
        wait(59_999)
        note.tick()
        assertEquals(Phase.RECORDING, note.phase)
        wait(700)
        assertEquals(60_000, note.elapsed)
        note.tick()
        assertEquals(Phase.DONE, note.phase)
        assertFalse(note.taken == null)
    }

    @Test
    fun timesAreWrittenAsPlayersDo() {
        assertEquals(listOf("0:00", "0:05", "12:34", "59:59", "1:02:03", "0:00"), listOf(999L, 5_000L, 754_900L, 3_599_999L, 3_723_000L, -5L).map(::clockText))
    }
}
