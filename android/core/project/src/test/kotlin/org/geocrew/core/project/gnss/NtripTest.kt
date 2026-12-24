package org.geocrew.core.project.gnss

import java.io.ByteArrayOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Against a caster made here, that answers as the real ones do. */
class NtripTest {
    private val server = ServerSocket(0)
    private val asked = LinkedBlockingQueue<String>()

    @AfterTest
    fun stop() = server.close()

    // Answers each connection in turn with one of [answers]: what was asked goes to [asked], up to the empty line.
    private fun caster(vararg answers: (Socket) -> Unit) = thread(isDaemon = true) {
        for (answer in answers) runCatching {
            server.accept().use { s ->
                val said = StringBuilder()
                while (!said.endsWith("\r\n\r\n")) said.append(s.getInputStream().read().also { if (it < 0) return@use }.toChar())
                asked += said.toString()
                answer(s)
            }
        }
    }

    private fun say(vararg parts: Any): (Socket) -> Unit = { s -> for (p in parts) s.getOutputStream().apply { write(if (p is ByteArray) p else p.toString().toByteArray()); flush() } }
    private fun ntrip(mount: String = "VRS32") = Ntrip(NtripAccount("127.0.0.1", server.localPort, mount, "me", "p:w"))
    private fun got(ntrip: Ntrip, gga: () -> String? = { null }): ByteArray = ByteArrayOutputStream().also { out -> ntrip.run(gga = gga) { b, n -> out.write(b, 0, n) } }.toByteArray()
    private fun why(block: () -> Unit) = assertFailsWith<Ntrip.Failed> { block() }.why
    private val data = Random(1).nextBytes(20_000)

    @Test
    fun anOldCastersDataComeWholeFromTheFirstByte() {
        caster(say("ICY 200 OK\r\n", data))
        assertContentEquals(data, got(ntrip()))
        val request = asked.poll(1, TimeUnit.SECONDS)!!
        assertTrue(request.startsWith("GET /VRS32 HTTP/1.1\r\n") && "Ntrip-Version: Ntrip/2.0\r\n" in request)
        // "me:p:w" in base 64, by the shell.
        assertTrue("Authorization: Basic bWU6cDp3\r\n" in request)
    }

    @Test
    fun aNewCastersChunksArePutTogether() {
        val pieces = data.toList().chunked(777).flatMap { listOf<Any>("%x;x=1\r\n".format(it.size), it.toByteArray(), "\r\n") }
        caster(say("HTTP/1.1 200 OK\r\nNtrip-Version: Ntrip/2.0\r\nContent-Type: gnss/data\r\nTransfer-Encoding: chunked\r\n\r\n", *pieces.toTypedArray(), "0\r\n\r\n"))
        assertContentEquals(data, got(ntrip()))
    }

    @Test
    fun aCasterThatHangsUpAtNewWordsIsAskedInOldOnes() {
        caster({ }, say("ICY 200 OK\r\n", data))
        assertContentEquals(data, got(ntrip()))
        asked.poll()
        assertTrue(asked.poll(1, TimeUnit.SECONDS)!!.startsWith("GET /VRS32 HTTP/1.0\r\n"))
    }

    @Test
    fun thePlaceIsToldAtFirstAndThenNowAndAgain() {
        val told = LinkedBlockingQueue<String>()
        caster({ s ->
            s.getOutputStream().apply { write("ICY 200 OK\r\n".toByteArray()); flush() }
            val lines = s.getInputStream().bufferedReader()
            repeat(2) { told += lines.readLine() }
            s.getOutputStream().write(7)
        })
        var place: String? = null
        val out = ByteArrayOutputStream()
        thread { Thread.sleep(300); place = "\$GPGGA,1*00" }
        ntrip().run(everyMs = 100, gga = { place }) { b, n -> out.write(b, 0, n) }
        assertEquals(listOf("\$GPGGA,1*00", "\$GPGGA,1*00"), told.toList())
        assertContentEquals(byteArrayOf(7), out.toByteArray())
    }

    @Test
    fun eachRefusalSaysWhatIsWrong() {
        for ((answer, why) in listOf(
            "HTTP/1.1 401 Unauthorized\r\n\r\n" to Ntrip.Why.REFUSED,
            "ERROR - Bad Password\r\n" to Ntrip.Why.REFUSED,
            "HTTP/1.1 404 Not Found\r\n\r\n" to Ntrip.Why.NO_STREAM,
            "SOURCETABLE 200 OK\r\nServer: x\r\n\r\nSTR;A;B;RTCM 3.2;;;GPS\r\nENDSOURCETABLE\r\n" to Ntrip.Why.NO_STREAM,
            "HTTP/1.1 200 OK\r\nContent-Type: gnss/sourcetable\r\n\r\n" to Ntrip.Why.NO_STREAM,
            "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\n\r\n<html>" to Ntrip.Why.NOT_A_CASTER,
            "SSH-2.0-OpenSSH_9.6\r\n" to Ntrip.Why.NOT_A_CASTER,
            "ERROR - User already connected\r\n" to Ntrip.Why.TURNED_DOWN,
            "HTTP/1.1 503 Busy\r\n\r\n" to Ntrip.Why.TURNED_DOWN,
        )) {
            // Both times it is asked, if it is.
            val both = caster(say(answer), say(answer))
            assertEquals(why, why { got(ntrip()) }, answer)
            // The next answer's turn comes once this one's are used up.
            both.join(200)
            if (both.isAlive) runCatching { Socket("127.0.0.1", server.localPort).use { it.getOutputStream().write("\r\n\r\n".toByteArray()); both.join(500) } }
        }
        server.close()
        assertEquals(Ntrip.Why.NO_ANSWER, why { got(ntrip()) })
    }

    @Test
    fun whatACasterOffersIsListed() {
        caster(
            say(
                "SOURCETABLE 200 OK\r\nServer: NTRIP Caster 2.0\r\nContent-Type: text/plain\r\nContent-Length: 1\r\n\r\n",
                "CAS;x;2101;a;b;0;CHN;0;0;0;0;none\r\nNET;n\r\n",
                "STR;RTCM32_GGB;武汉;RTCM 3.2;1005(1),1074(1);2;GPS+GLO+BDS;SGNET;CHN;30.60;114.30;1;1;sNTRIP;none;B;N;9600;\r\nSTR;SHORT;x\r\nSTR;OLD;B;RTCM 2.3;1;2;GPS\r\nENDSOURCETABLE\r\nSTR;after;x;y;z;\r\n",
            ),
        )
        assertEquals(
            listOf(NtripStream("RTCM32_GGB", "武汉".toByteArray().map { (it.toInt() and 255).toChar() }.joinToString(""), "RTCM 3.2", "GPS+GLO+BDS", 30.6, 114.3, true), NtripStream("OLD", "B", "RTCM 2.3", "GPS", null, null, false)),
            ntrip("").streams(),
        )
        assertTrue(asked.poll()!!.startsWith("GET / HTTP/1.1\r\n"))
    }

    @Test(timeout = 10_000)
    fun closingEndsIt() {
        caster({ s -> s.getOutputStream().apply { write("ICY 200 OK\r\n".toByteArray()); flush() }; Thread.sleep(8_000) })
        val ntrip = ntrip()
        thread { Thread.sleep(300); ntrip.close() }
        runCatching { got(ntrip) }
        assertEquals(Ntrip.Why.NO_ANSWER, why { got(ntrip) }, "once closed it stays so")
    }

    @Test
    fun aHostIsReadFromWhatPeoplePaste() {
        assertEquals("rtk.example.cn" to null, NtripAccount.host(" rtk.example.cn "))
        assertEquals("rtk.example.cn" to 8002, NtripAccount.host("http://rtk.example.cn:8002/RTCM32"))
        assertEquals("203.107.45.154" to 8003, NtripAccount.host("203.107.45.154:8003"))
        for (bad in listOf("", "a b", "a:99999", "a:x", "http://")) assertNull(NtripAccount.host(bad), bad)
        assertFalse("secret" in NtripAccount("h", 1, "m", "u", "secret").toString())
    }
}
