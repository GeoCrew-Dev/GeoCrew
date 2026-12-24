package org.geocrew.core.project.gnss

import java.io.IOException
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.ServerSocket
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReceiverRunnerTest {
    /** A receiver at the other end of a line: [say] sends, [got] is what it was sent. */
    private class Line : ReceiverPort {
        private val out = PipedOutputStream()
        override val input: InputStream = PipedInputStream(out, 65_536)
        val got = LinkedBlockingQueue<String>()
        fun say(text: String) = out.run { write(text.toByteArray()); flush() }
        fun hangUp() = out.close()
        override fun write(bytes: ByteArray, length: Int) { got += String(bytes, 0, length) }
        override fun close() = out.close()
    }

    private val now = AtomicLong(1_000_000_000_000)
    private val said = CopyOnWriteArrayList<ReceiverStatus>()
    private var runner: ReceiverRunner? = null

    @AfterTest
    fun end() { runner?.close() }

    private fun run(account: NtripAccount? = null, open: () -> ReceiverPort) =
        ReceiverRunner(open, now::get, account, { Instant.parse("2026-12-24T05:30:00Z") }, waits = listOf(20)) { said += it }.also { runner = it; it.start() }

    private fun until(what: String, met: (ReceiverStatus) -> Boolean): ReceiverStatus {
        val end = System.nanoTime() + 5_000_000_000
        while (System.nanoTime() < end) {
            said.lastOrNull()?.takeIf(met)?.let { return it }
            Thread.sleep(5)
        }
        throw AssertionError("waited for $what; it says ${said.lastOrNull()}")
    }

    private fun s(body: String) = "$" + body + "*" + "%02X".format(body.fold(0) { x, c -> x xor c.code }) + "\r\n"
    private fun gga(second: Int, solution: Int = 4) = s("GNGGA,0530%02d.00,3036.0,N,11418.0,E,$solution,18,0.7,45.1,M,-12.3,M,1.0,0123".format(second))

    @Test
    fun aPositionIsThereAtOnceAndOldAfterAWhile() {
        val line = Line()
        run { line }
        until("the line") { it.link == ReceiverStatus.Link.CONNECTED }
        line.say(gga(0) + s("GNGST,053000.00,,,,,0.012,0.016,0.03"))
        // With nothing after it.
        val status = until("a position") { it.fix != null }
        assertEquals(Solution.FIXED to 0.02, status.position(now.get())!!.let { it.solution to it.accuracy })
        assertEquals(now.get(), status.fixAt)
        assertNotNull(status.position(now.get() + 5_000_000_000))
        assertNull(status.position(now.get() + 5_100_000_000), "it stands still, or nothing comes any more")
        line.say(gga(1, 0))
        assertNull(until("none") { it.fix?.solution == Solution.NONE }.position(now.get()))
        line.say(gga(2, 7))
        assertNull(until("typed in") { it.fix?.solution == Solution.MANUAL }.position(now.get()))
    }

    @Test
    fun aBrokenLineHasNoPositionAndIsMadeAnew() {
        val lines = listOf(Line(), Line())
        var n = 0
        run { if (n == 1) { n++; throw IOException("out of reach") } else lines[if (n++ == 0) 0 else 1] }
        until("the line") { it.link == ReceiverStatus.Link.CONNECTED }
        lines[0].say(gga(0))
        until("a position") { it.fix != null }
        lines[0].hangUp()
        assertTrue(until("lost") { it.link == ReceiverStatus.Link.LOST || it.fix == null }.position(now.get()) == null)
        until("the line again") { it.link == ReceiverStatus.Link.CONNECTED }
        lines[1].say(gga(9))
        assertEquals("05:30:09", until("a position") { it.fix != null }.fix!!.time.toString().substring(11, 19))
        assertTrue(said.any { it.link == ReceiverStatus.Link.LOST })
    }

    @Test
    fun whatTryingAgainCannotMendIsSaidOnce() {
        var tries = 0
        run { tries++; throw NoReceiver(NoReceiver.Why.NOT_ALLOWED) }
        assertEquals(NoReceiver.Why.NOT_ALLOWED, until("giving up") { it.link == ReceiverStatus.Link.FAILED }.why)
        Thread.sleep(100)
        assertEquals(1, tries)
    }

    @Test
    fun aCablePulledOutAndPutBackGoesOnByItself() {
        val lines = listOf(Line(), Line())
        var n = 0
        val there = java.util.concurrent.atomic.AtomicBoolean(true)
        run { if (!there.get()) throw NoReceiver(NoReceiver.Why.GONE) else lines[n++] }
        until("the line") { it.link == ReceiverStatus.Link.CONNECTED }
        there.set(false)
        lines[0].hangUp()
        assertEquals(NoReceiver.Why.GONE, until("gone") { it.link == ReceiverStatus.Link.FAILED }.why)
        said.clear()
        Thread.sleep(200)
        assertEquals(emptyList(), said.toList(), "looking again and again, it says nothing new")
        there.set(true)
        assertNull(until("the line again") { it.link == ReceiverStatus.Link.CONNECTED }.why)
        lines[1].say(gga(9))
        assertNotNull(until("a position") { it.fix != null })
    }

    @Test
    fun aCasterThatGaveCorrectionsOnceIsTriedAgainWhateverItSaysMeanwhile() {
        ServerSocket(0).use { server ->
            fun answer(text: String) = server.accept().use { c ->
                val lines = c.getInputStream().bufferedReader()
                while (lines.readLine().isNotEmpty()) Unit
                c.getOutputStream().apply { write(text.toByteArray()); flush() }
            }
            thread(isDaemon = true) {
                runCatching {
                    answer("ICY 200 OK\r\nfirst")
                    // The base is off for a while: the list of streams in place of one; then the Wi-Fi's own page.
                    answer("SOURCETABLE 200 OK\r\nServer: x\r\n\r\nENDSOURCETABLE\r\n")
                    answer("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\n\r\n<html>")
                    while (true) answer("ICY 200 OK\r\nagain")
                }
            }
            val line = Line()
            run(NtripAccount("127.0.0.1", server.localPort, "A", "u", "p")) { line }
            val got = StringBuilder()
            val end = System.nanoTime() + 40_000_000_000
            while ("again" !in got && System.nanoTime() < end) line.got.poll(100, java.util.concurrent.TimeUnit.MILLISECONDS)?.let(got::append)
            assertTrue("first" in got && "again" in got, "got $got")
            assertTrue(said.any { it.corrections.state == Corrections.State.WAITING && it.corrections.why == Ntrip.Why.NO_STREAM })
        }
    }

    @Test
    fun correctionsGoToTheReceiverAndItsPlaceToTheCaster() {
        ServerSocket(0).use { server ->
            val told = LinkedBlockingQueue<String>()
            thread(isDaemon = true) {
                // Breaks off once; the second time refuses.
                server.accept().use { c ->
                    val lines = c.getInputStream().bufferedReader()
                    while (lines.readLine().isNotEmpty()) Unit
                    c.getOutputStream().apply { write("ICY 200 OK\r\n".toByteArray()); flush() }
                    told += lines.readLine()
                    c.getOutputStream().apply { write("rtcm".toByteArray()); flush() }
                }
                server.accept().use { c ->
                    val lines = c.getInputStream().bufferedReader()
                    while (lines.readLine().isNotEmpty()) Unit
                    c.getOutputStream().apply { write("HTTP/1.1 401 No\r\n\r\n".toByteArray()); flush() }
                }
            }
            val line = Line()
            run(NtripAccount("127.0.0.1", server.localPort, "A", "u", "p")) { line }
            line.say(gga(0))
            assertEquals(gga(0).trim(), told.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals("rtcm", line.got.poll(5, java.util.concurrent.TimeUnit.SECONDS))
            val end = until("refused") { it.corrections.state == Corrections.State.REFUSED }
            assertEquals(4L to Ntrip.Why.REFUSED, end.corrections.bytes to end.corrections.why)
            assertTrue(said.any { it.corrections.state == Corrections.State.WAITING })
            // The positions go on without them.
            assertNotNull(end.position(now.get()))
        }
    }

    @Test
    fun nothingIsSaidOnceClosed() {
        val line = Line()
        val r = run { line }
        until("the line") { it.link == ReceiverStatus.Link.CONNECTED }
        r.close()
        Thread.sleep(50)
        val n = said.size
        runCatching { line.say(gga(0)) }
        Thread.sleep(300)
        assertEquals(n, said.size)
    }
}
