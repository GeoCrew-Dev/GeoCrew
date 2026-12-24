package org.geocrew.android.walk.map

import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.concurrent.thread
import org.geocrew.android.R
import org.geocrew.android.Receiver
import org.geocrew.android.ReceiverActions
import org.geocrew.android.ReceiverSettings
import org.geocrew.android.accuracyText
import org.geocrew.android.solutionName
import org.geocrew.android.walk.Look
import org.geocrew.android.walk.Sample
import org.geocrew.android.walk.Walk
import org.geocrew.core.project.gnss.ReceiverPort
import org.geocrew.core.project.gnss.Solution
import org.geocrew.storage.Workspace
import org.junit.After
import org.junit.Test

/** An outside receiver: its page, what it says while its solution settles, and points only with a fixed one. The receiver is made here; an emulator has no Bluetooth. */
class ReceiverWalk : Walk() {
    @Volatile private var solution = 5

    /** Says every half second that it stands by the sample's place, with [solution]. */
    private inner class Made : ReceiverPort {
        private val out = PipedOutputStream()
        override val input: InputStream = PipedInputStream(out, 65_536)

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val time = LocalTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("HHmmss.SS"))
                        fun s(body: String) = "$" + body + "*" + "%02X".format(body.fold(0) { x, c -> x xor c.code }) + "\r\n"
                        fun angle(v: Double, digits: Int) = v.toInt().toString().padStart(digits, '0') + "%010.7f".format(java.util.Locale.ROOT, (v - v.toInt()) * 60)
                        out.write((s("GNGGA,$time,${angle(Sample.LATITUDE + 0.004, 2)},N,${angle(Sample.LONGITUDE + 0.004, 3)},E,$solution,22,0.6,512.345,M,-28.100,M,1.0,0001") + s("GNGST,$time,,,,,0.012,0.016,0.03")).toByteArray())
                        out.flush()
                        Thread.sleep(500)
                    }
                }
            }
        }

        override fun write(bytes: ByteArray, length: Int) = Unit
        override fun close() = out.close()
    }

    @After
    fun forget() {
        // As it was before anyone chose anything, for the next look.
        graph.receiver.change(ReceiverSettings())
        graph.receiver.open = { throw java.io.IOException("none") }
    }

    private fun toReceiver() {
        tap(R.string.map_menu)
        tap(R.string.menu_location)
        tap(R.string.rtk_title)
        see(R.string.rtk_pole)
    }

    @Test
    fun aReceiverSettlesAndAPointWaitsForIt() {
        look.oneOf(Look.ZH_BIG, Look.EN_LIGHT)
        act(Workspace.CREATE, """{"name": "RTK", "language": "${if (look.chinese) "zh" else "en"}"}""")
        act(Workspace.CLOSE)
        open("RTK")
        toReceiver()
        see(R.string.rtk_pick)
        see(R.string.rtk_frame_ask)
        shot("none")
        tap(R.string.rtk_frame_wgs84)
        see(R.string.rtk_frame_off)
        shot("frame")
        type(R.string.rtk_pole, "1.8")
        shot("pole-typing")
        // Kept as it is typed: there is nothing to forget to tap.
        until("the pole kept") { graph.receiver.settings.pole == 1.8 }
        hideKeyboard()
        scrollTo(R.string.rtk_fixed_only)
        tap(R.string.rtk_fixed_only)
        until("only fixed ones") { graph.receiver.settings.fixedOnly }
        type(R.string.ntrip_host, "http://rtk.example.org:8003/")
        see("8003")
        type(R.string.ntrip_mount, "RTCM32_GGB")
        shot("corrections-typing")
        // It turns dark half way: what was typed stays.
        dark(!look.dark)
        see("RTCM32_GGB")
        dark(look.dark)
        hideKeyboard()

        // The system's own pages pair it; from there on it is as with a real one.
        graph.receiver.open = { Made() }
        act(ReceiverActions.CONNECT, """{"kind": "bluetooth", "address": "00:11:22:33:44:55", "name": "GR-1", "frame": "cgcs2000"}""")
        see(solutionName(Solution.FLOAT))
        see(words(R.string.rtk_accuracy, accuracyText(0.02f)))
        // Heights are of the ground: 512.345 − 28.1 − 1.8 and 512.345 − 1.8.
        see(words(R.string.rtk_heights, "482.445", "510.545"))
        shot("float")
        tap(R.string.close)
        // The map says so too, all the while.
        see(words(R.string.rtk_float) + " · ±" + accuracyText(0.02f) + " m")
        tap(R.string.map_place)
        tap(R.string.project_create)
        see(R.string.place_here)
        tap(R.string.my_position, beside = words(R.string.average_open))
        see(words(R.string.rtk_not_fixed, words(R.string.rtk_float)))
        shot("not-fixed")
        tap(R.string.ok)
        solution = 4
        until("a fixed solution") { graph.receiver.mayPlace() }
        tap(R.string.my_position, beside = words(R.string.average_open))
        see("±" + accuracyText(0.02f) + " m")
        shot("placing")
        back()
        gone(R.string.place_here)
        toReceiver()
        see(R.string.rtk_fixed)
        shot("fixed")
        // It falls silent: no position, and not the phone's in its place.
        graph.receiver.open = { throw java.io.IOException("out of reach") }
        graph.receiver.start()
        see(R.string.rtk_lost)
        shot("lost")
        tap(R.string.rtk_stop)
        see(R.string.rtk_pick)
        check(!graph.receiver.settings.on && graph.receiver.settings.pole == 1.8 && graph.receiver.settings.frame == Receiver.Frame.CGCS2000)
    }
}
