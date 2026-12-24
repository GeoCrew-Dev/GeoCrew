package org.geocrew.core.project.gnss

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A line to a receiver, open: what it sends, and what is sent to it. Closing it ends a read that waits. */
interface ReceiverPort : Closeable {
    val input: InputStream

    fun write(bytes: ByteArray, length: Int)
}

/** Why there is no line to the receiver: the phone may not, or has not got it. Only the user can mend it, and with [Why.passing] the line is then made by itself. */
class NoReceiver(val why: Why) : IOException(why.name) {
    enum class Why(val passing: Boolean) { NOT_ALLOWED(false), BLUETOOTH_OFF(true), GONE(true), NOT_SUPPORTED(false) }
}

/** How a receiver stands. Moments are nanoseconds by the clock that counts since the phone started: the wall clock may be wrong. */
data class ReceiverStatus(
    val link: Link = Link.CONNECTING,
    /** Why there is no line, with [Link.FAILED]: given up, or waiting for the user to plug it in or turn Bluetooth on. */
    val why: NoReceiver.Why? = null,
    val fix: ReceiverFix? = null,
    val fixAt: Long = 0,
    /** When the last bytes of any kind came; 0 for never. */
    val heardAt: Long = 0,
    /** Whole sentences read since it was connected: bytes without any are not NMEA. */
    val sentences: Int = 0,
    val satellites: List<HeardSatellite> = emptyList(),
    val corrections: Corrections = Corrections(),
) {
    enum class Link { CONNECTING, CONNECTED, LOST, FAILED }

    /** The position it stands for at [now]: null when there is none, or the last is over [PATIENCE_S] old. */
    fun position(now: Long): ReceiverFix? = fix?.takeIf { link == Link.CONNECTED && it.solution.real && now - fixAt <= PATIENCE_S * 1_000_000_000L }

    companion object {
        /** A receiver speaks every second or oftener: with nothing for this long, its last position is not where it is. */
        const val PATIENCE_S = 5
    }
}

/** How the corrections stand: [state], why they were refused, how many bytes came since they were turned on and when the last did. */
data class Corrections(val state: State = State.OFF, val why: Ntrip.Why? = null, val bytes: Long = 0, val at: Long = 0) {
    enum class State { OFF, CONNECTING, COMING, WAITING, REFUSED }
}

/**
 * Keeps up the line [open] makes to a receiver, reads its positions, and hands
 * on to it the corrections of [account]; connects anew when either breaks off,
 * until [close]. [onStatus] is told from threads of its own. [elapsed] is the
 * clock since the phone started.
 */
class ReceiverRunner(
    private val open: () -> ReceiverPort,
    private val elapsed: () -> Long,
    private val account: NtripAccount? = null,
    private val clock: () -> Instant = Instant::now,
    private val ntrip: (NtripAccount) -> Ntrip = ::Ntrip,
    private val waits: List<Long> = listOf(1_000, 2_000, 5_000, 10_000, 30_000),
    private val onStatus: (ReceiverStatus) -> Unit,
) : Closeable {
    @Volatile private var closed = false
    @Volatile private var port: ReceiverPort? = null
    @Volatile private var client: Ntrip? = null
    private var status = ReceiverStatus()
    private val sleeping = Object()

    fun start() {
        thread(isDaemon = true, name = "receiver") { lines() }
        if (account != null) thread(isDaemon = true, name = "corrections") { corrections(account) }
    }

    override fun close() {
        closed = true
        client?.close()
        runCatching { port?.close() }
        synchronized(sleeping) { sleeping.notifyAll() }
    }

    @Synchronized
    private fun tell(change: (ReceiverStatus) -> ReceiverStatus) {
        if (closed) return
        val now = change(status)
        if (now == status) return
        status = now
        onStatus(now)
    }

    private fun pause(times: Int) {
        synchronized(sleeping) { if (!closed) sleeping.wait(waits[minOf(times, waits.lastIndex)]) }
    }

    private fun lines() {
        var tries = 0
        while (!closed) {
            // Looking again whether it is plugged in, it goes on saying that it is not.
            tell { if (it.why?.passing == true) it else it.copy(link = ReceiverStatus.Link.CONNECTING, fix = null, sentences = 0, satellites = emptyList()) }
            try {
                open().use { p ->
                    port = p
                    if (closed) return
                    tell { it.copy(link = ReceiverStatus.Link.CONNECTED, why = null, heardAt = 0, sentences = 0) }
                    if (read(p)) tries = 0
                }
            } catch (e: NoReceiver) {
                tell { it.copy(link = ReceiverStatus.Link.FAILED, why = e.why, fix = null) }
                if (!e.why.passing) return
                pause(PASSING_TRY)
                continue
            } catch (e: IOException) {
                // Broken off, or out of reach: tried again below.
            } finally {
                port = null
            }
            tell { it.copy(link = ReceiverStatus.Link.LOST, why = null, fix = null) }
            pause(tries++)
        }
    }

    // Reads [p] until it ends; whether anything came.
    private fun read(p: ReceiverPort): Boolean {
        val reader = NmeaReader(clock)
        // The line has no way to wait only so long: a thread of its own reads, and an empty piece says it ended.
        val pieces = ArrayBlockingQueue<ByteArray>(256)
        val pump = thread(isDaemon = true, name = "receiver-line") {
            val buffer = ByteArray(1024)
            try {
                while (true) {
                    val n = p.input.read(buffer)
                    if (n < 0) break
                    if (n > 0) pieces.put(buffer.copyOf(n))
                }
            } catch (_: IOException) {
                // Said by the empty piece.
            } catch (_: InterruptedException) {
                return@thread
            }
            runCatching { pieces.put(ByteArray(0)) }
        }
        var heard = false
        try {
            while (!closed) {
                // All of one moment comes at once; then the receiver is silent until the next.
                val piece = pieces.poll(IDLE_MS, TimeUnit.MILLISECONDS)
                val fixes = if (piece == null) listOfNotNull(reader.flush()) else if (piece.isEmpty()) break else reader.feed(piece)
                if (piece != null) heard = true
                val at = elapsed()
                if (piece != null || fixes.isNotEmpty()) {
                    tell {
                        // Several at once are what queued up behind something slow: only the last is of now.
                        val told = it.copy(heardAt = if (piece != null) at else it.heardAt, sentences = reader.good, satellites = reader.satellites)
                        fixes.lastOrNull()?.let { fix -> told.copy(fix = fix, fixAt = at) } ?: told
                    }
                }
            }
        } finally {
            pump.interrupt()
        }
        return heard
    }

    private fun corrections(account: NtripAccount) {
        var tries = 0
        var had = false
        while (!closed) {
            tell { it.copy(corrections = it.corrections.copy(state = Corrections.State.CONNECTING)) }
            val c = ntrip(account)
            client = c
            if (closed) return
            val why = try {
                c.run(gga = { synchronized(this) { status.fix?.gga } }) { bytes, n ->
                    tries = 0
                    had = true
                    // With no line to the receiver they are old before there is one.
                    port?.let { p -> try { p.write(bytes, n) } catch (_: IOException) { } }
                    val at = elapsed()
                    tell { it.copy(corrections = it.corrections.let { c -> c.copy(state = Corrections.State.COMING, why = null, bytes = c.bytes + n, at = at) }) }
                }
                null
            } catch (e: Ntrip.Failed) {
                e.why
            } catch (e: IOException) {
                Ntrip.Why.NO_ANSWER
            } finally {
                c.close()
            }
            // An account that is refused is refused again: many tries lock it. A wrong address stays wrong too; but one that
            // gave corrections before is right, and a caster starting anew, or a Wi-Fi's own page in between, will pass.
            val over = why == Ntrip.Why.REFUSED || !had && (why == Ntrip.Why.NO_STREAM || why == Ntrip.Why.NOT_A_CASTER)
            tell { it.copy(corrections = it.corrections.copy(state = if (over) Corrections.State.REFUSED else Corrections.State.WAITING, why = why)) }
            if (over) return
            pause(tries++)
        }
    }

    private companion object {
        const val IDLE_MS = 120L

        // Which of the waits comes between two looks whether a receiver is there again: two seconds.
        const val PASSING_TRY = 1
    }
}
