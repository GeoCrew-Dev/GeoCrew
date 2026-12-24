package org.geocrew.storage

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

// How the realtime channel comes back (protocol v1 10.1): after a drop, on another network, and after none. The server is
// this test's own: it says hello to whoever connects, and then nothing, as a dead connection does.
@RunWith(AndroidJUnit4::class)
class FollowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val accountsDir = File(context.noBackupFilesDir, "follow-test")
    private val open = CopyOnWriteArrayList<Socket>()
    private val network = MutableStateFlow<Long?>(null)
    private val wakes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    // Whether the server answers the app's ping, as one that is there does.
    @Volatile
    private var alive = false
    private lateinit var listening: ServerSocket
    private lateinit var sync: SyncActions
    private var port = 0

    @Before
    fun setUp() {
        NativeData.setup(context)
        accountsDir.deleteRecursively()
        listen(0)
        SyncAccounts(accountsDir).put("p", SyncAccount("http://127.0.0.1:$port", "w1", "m1", "t1"))
        sync = SyncActions(Workspace(Projects(File(context.filesDir, "GeoCrew-follow"), File(context.noBackupFilesDir, "journals-follow"))), accountsDir, network = network, wakes = wakes)
    }

    @After
    fun tearDown() {
        listening.close()
        open.forEach { it.close() }
    }

    private fun listen(at: Int) {
        listening = ServerSocket(at, 50, InetAddress.getByName("127.0.0.1"))
        port = listening.localPort
        val l = listening
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { l.accept() }.getOrNull() ?: break
                open += s
                // One that hangs up in the middle of it, as at the end of a test, is no news.
                thread(isDaemon = true) { runCatching { greet(s) } }
            }
        }
    }

    private fun greet(s: Socket) {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) head.append(s.getInputStream().read().also { check(it >= 0) }.toChar())
        val key = head.lines().first { it.startsWith("Sec-WebSocket-Key:") }.substringAfter(':').trim()
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
        val hello = """{"type": "hello"}""".toByteArray()
        s.getOutputStream().write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray() + byteArrayOf(0x81.toByte(), hello.size.toByte()) + hello)
        s.getOutputStream().flush()
        // Whatever comes is taken for a ping: nothing else is sent here.
        while (s.getInputStream().read() >= 0) {
            if (!alive) continue
            alive = false
            val pong = """{"type": "pong"}""".toByteArray()
            s.getOutputStream().write(byteArrayOf(0x81.toByte(), pong.size.toByte()) + pong)
            s.getOutputStream().flush()
        }
    }

    // Follows the project while [then] runs with the types of the messages that come.
    private fun following(then: suspend (Channel<String>) -> Unit) = runBlocking(Dispatchers.Default) {
        val said = Channel<String>(Channel.UNLIMITED)
        val job = launch { sync.follow("p") { said.trySend(it["type"]?.jsonPrimitive?.contentOrNull.orEmpty()) } }
        withTimeout(30_000) { then(said) }
        job.cancel()
    }

    private suspend fun Channel<String>.until(type: String) {
        while (receive() != type) Unit
    }

    @Test
    fun aDroppedConnectionComesBack() = following { said ->
        said.until("hello")
        open.single().close()
        said.until(SyncActions.LIVE_LOST)
        said.until("hello")
        assertEquals(2, open.size)
    }

    @Test
    fun anotherNetworkConnectsAnewAtOnceThoughTheOldOneSaysNothing() {
        network.value = 1
        following { said ->
            said.until("hello")
            // Nothing comes over the old connection, and nothing closes it: without the network's word it would be 75 seconds.
            val at = System.nanoTime()
            network.value = 2
            said.until("hello")
            assertTrue(System.nanoTime() - at < 5_000_000_000, "waited")
            assertEquals(2, open.size)
            // The same one said again changes nothing, nor does learning of the first.
            network.value = 2
            delay(500)
            assertEquals(2, open.size)
        }
    }

    @Test
    fun aNetworkAfterNoneIsTriedAtOnce() {
        listening.close()
        following { said ->
            // Out of reach: after three failures it waits four seconds, then eight and more.
            delay(9_000)
            listen(port)
            val at = System.nanoTime()
            network.value = 7
            said.until("hello")
            assertTrue(System.nanoTime() - at < 1_500_000_000, "waited")
        }
    }

    @Test
    fun learningOfTheNetworkItIsOnKeepsTheConnection() = following { said ->
        said.until("hello")
        network.value = 1
        delay(500)
        network.value = null
        network.value = 1
        delay(500)
        assertEquals(1, open.size)
        assertTrue(said.tryReceive().isFailure)
    }

    // The phone slept, without its network (doze, the battery saver): the connection may be dead, and nothing says so.
    @Test
    fun awakeAgainADeadConnectionIsFoundOut() = following { said ->
        said.until("hello")
        val at = System.nanoTime()
        wakes.emit(Unit)
        said.until("hello")
        assertTrue(System.nanoTime() - at < 13_000_000_000, "waited")
        assertEquals(2, open.size)
    }

    @Test
    fun awakeAgainALiveConnectionIsKept() = following { said ->
        said.until("hello")
        alive = true
        wakes.emit(Unit)
        said.until("pong")
        delay(11_000)
        assertEquals(1, open.size)
        assertTrue(said.tryReceive().isFailure)
    }

    @Test
    fun awakeAgainWithNoConnectionItTriesAtOnce() {
        listening.close()
        following { said ->
            delay(9_000)
            listen(port)
            val at = System.nanoTime()
            wakes.emit(Unit)
            said.until("hello")
            assertTrue(System.nanoTime() - at < 1_500_000_000, "waited")
        }
    }

    // The map and what listens over every page: one phone, one connection.
    @Test
    fun allWhoListenToAProjectShareOneConnection() = runBlocking(Dispatchers.Default) {
        val lines = TeamLines(this) { project, outgoing, onMessage -> sync.follow(project, outgoing, onMessage) }
        val first = Channel<String>(Channel.UNLIMITED)
        val second = Channel<String>(Channel.UNLIMITED)
        withTimeout(30_000) {
            val one = launch { lines.listen("p") { first.trySend(it["type"]?.jsonPrimitive?.contentOrNull.orEmpty()) } }
            first.until("hello")
            // Coming later, the other is told how things stand at once.
            val two = launch { lines.listen("p") { second.trySend(it["type"]?.jsonPrimitive?.contentOrNull.orEmpty()) } }
            second.until("hello")
            assertEquals(1, open.size)
            // The first gone, the other goes on; what it sends still goes.
            one.cancelAndJoin()
            alive = true
            lines.send("p", "{}")
            second.until("pong")
            assertEquals(1, open.size)
            // Both gone, nothing is left open.
            two.cancelAndJoin()
            while (open.single().getInputStream().runCatching { read() }.getOrDefault(-1) >= 0) Unit
            val three = launch { lines.listen("p") { first.trySend(it["type"]?.jsonPrimitive?.contentOrNull.orEmpty()) } }
            first.until("hello")
            assertEquals(2, open.size)
            three.cancelAndJoin()
        }
    }
}
