package org.geocrew.core.project.gnss

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.hypot

/** How a receiver worked its position out, best last. */
enum class Solution {
    NONE,

    /** Typed in or made up by the receiver: no position to work with. */
    MANUAL, SIMULATED,

    /** Reckoned on from the last one, with no satellites. */
    ESTIMATED,

    /** By itself: metres off. */
    SINGLE,

    /** With corrections of code: a metre or less. */
    DIFFERENTIAL,

    /** With corrections of carrier phase, not yet settled: decimetres. */
    FLOAT,

    /** With them, settled: centimetres. */
    FIXED;

    /** Whether it says where the receiver is. */
    val real: Boolean get() = this >= ESTIMATED
}

/**
 * One position a receiver gave, of the antenna; with [Solution.NONE] it has no place, and the two are NaN. Heights are in metres:
 * [altitude] above the sea and [undulation] of the sea over the ellipsoid there;
 * [east], [north] and [up] how far off it may be, as standard deviations.
 */
data class ReceiverFix(
    val time: Instant,
    val longitude: Double,
    val latitude: Double,
    val solution: Solution,
    val altitude: Double? = null,
    val undulation: Double? = null,
    val satellites: Int? = null,
    val hdop: Double? = null,
    val east: Double? = null,
    val north: Double? = null,
    val up: Double? = null,
    /** How old the corrections were that it used, in seconds, and the base they came from. */
    val correctionAge: Double? = null,
    val station: String? = null,
    /** The GGA sentence it came in, as a caster wants it. */
    val gga: String? = null,
) {
    /** Above the ellipsoid, as the phone's own positions have it; null when the receiver did not say how far that is from the sea. */
    val ellipsoidal: Double? get() = if (altitude != null && undulation != null) altitude + undulation else null

    /** How far off on the ground, in metres: 68 % of positions are nearer, as Android means it. Null when the receiver did not say. */
    val accuracy: Double? get() = if (east != null && north != null) hypot(east, north) else null
}

/** A satellite as the receiver hears it: its system by the letters NMEA has for it, its number there, its signal in dB-Hz (null when it is not tracked). */
data class HeardSatellite(val system: String, val number: Int, val signal: Int?)

/**
 * Reads NMEA 0183 as bytes come from a receiver, in pieces of any size, with
 * whatever else is between the sentences: one cut short, or whose checksum is
 * wrong or missing, is left out whole. A position is given once all that
 * belongs to its moment has come ([feed]), or when no more comes for a while
 * ([flush]). [clock] is the phone's own, for the date until the receiver says it.
 */
class NmeaReader(private val clock: () -> Instant = Instant::now) {
    private val line = StringBuilder()
    private var inside = false

    // The position being put together, and whether it is of all the systems.
    private var pending: ReceiverFix? = null
    private var pendingOwn = false
    private var errors: Pair<Double, List<Double?>>? = null

    // The last moment known, by which the day of the next one is told.
    private var known: Instant? = null

    /** How many whole sentences came, and how many were spoilt on the way. */
    var good = 0
        private set
    var bad = 0
        private set

    /** The satellites heard, by system: each system's come in sentences of their own. */
    val satellites: List<HeardSatellite> get() = heard.values.flatten()
    private val heard = LinkedHashMap<String, List<HeardSatellite>>()
    private val coming = HashMap<String, ArrayList<HeardSatellite>>()

    fun feed(bytes: ByteArray, length: Int = bytes.size): List<ReceiverFix> {
        val out = ArrayList<ReceiverFix>()
        for (i in 0 until length) {
            val c = bytes[i].toInt() and 255
            when {
                c == '$'.code || c == '!'.code -> {
                    if (inside && line.isNotEmpty()) bad++
                    line.setLength(0)
                    inside = c == '$'.code
                }
                !inside -> Unit
                c == 13 || c == 10 -> {
                    sentence(line.toString())?.let { out += it }
                    line.setLength(0)
                    inside = false
                }
                // Something else begins here: binary, or a sentence that never ends.
                c < 32 || c > 126 || line.length >= LONGEST -> {
                    bad++
                    inside = false
                }
                else -> {
                    line.append(c.toChar())
                    // Some receivers send no line ends: the checksum is the end.
                    val star = line.length - 3
                    if (star >= 0 && line[star] == '*') {
                        sentence(line.toString())?.let { out += it }
                        line.setLength(0)
                        inside = false
                    }
                }
            }
        }
        return out
    }

    /** The position still being put together, when the receiver has nothing more to say for now; null when it was given already. */
    fun flush(): ReceiverFix? = pending.also { pending = null }

    private fun sentence(whole: String): ReceiverFix? {
        val star = whole.lastIndexOf('*')
        val body = if (star < 0) null else whole.substring(0, star)
        val sum = if (star < 0) null else whole.substring(star + 1).trim().takeIf { it.length == 2 }?.toIntOrNull(16)
        if (body == null || sum == null || body.fold(0) { x, c -> x xor c.code } != sum) {
            bad++
            return null
        }
        val f = body.split(',')
        // A maker's own sentence says something else by the same letters.
        if (f[0].length != 5 || f[0].startsWith("P")) return null
        good++
        val talker = f[0].take(2)
        return when (f[0].drop(2)) {
            "GGA" -> gga(f, whole, talker)
            "GNS" -> gns(f, talker)
            "GST" -> gst(f)
            "GSV" -> null.also { gsv(f, talker) }
            "RMC" -> null.also { date(f.text(1), f.text(9)?.takeIf { it.length == 6 }?.let { day(it.take(2), it.substring(2, 4), it.drop(4)) }) }
            "ZDA" -> null.also { date(f.text(1), day(f.text(2), f.text(3), f.text(4))) }
            else -> null
        }
    }

    private fun gga(f: List<String>, whole: String, talker: String): ReceiverFix? {
        val solution = when (f.text(6)) {
            "1", "3" -> Solution.SINGLE
            // 9 is how some makers say it when the corrections came from a satellite.
            "2", "9" -> Solution.DIFFERENTIAL
            "4" -> Solution.FIXED
            "5" -> Solution.FLOAT
            "6" -> Solution.ESTIMATED
            "7" -> Solution.MANUAL
            "8" -> Solution.SIMULATED
            else -> Solution.NONE
        }
        return position(
            f.text(1), angle(f.text(2), f.text(3), 90), angle(f.text(4), f.text(5), 180), solution, talker,
            satellites = f.text(7)?.toIntOrNull(), hdop = f.number(8), altitude = f.number(9), undulation = f.number(11), age = f.number(13), station = f.text(14), gga = "$$whole",
        )
    }

    private fun gns(f: List<String>, talker: String): ReceiverFix? {
        // A letter for each system, the best of them being how the position was worked out.
        val solution = f.text(6).orEmpty().map { m ->
            when (m) {
                'A', 'P' -> Solution.SINGLE
                'D' -> Solution.DIFFERENTIAL
                'F' -> Solution.FLOAT
                'R' -> Solution.FIXED
                'E' -> Solution.ESTIMATED
                'M' -> Solution.MANUAL
                'S' -> Solution.SIMULATED
                else -> Solution.NONE
            }
        }.maxOrNull() ?: Solution.NONE
        // A GGA of the same moment says more.
        if (pending?.gga != null && secondsOf(f.text(1)) == pendingSecond) return null
        return position(
            f.text(1), angle(f.text(2), f.text(3), 90), angle(f.text(4), f.text(5), 180), solution, talker,
            satellites = f.text(7)?.toIntOrNull(), hdop = f.number(8), altitude = f.number(9), undulation = f.number(10), age = f.number(11), station = f.text(12), gga = null,
        )
    }

    private var pendingSecond: Double? = null

    private fun position(
        at: String?, latitude: Double?, longitude: Double?, solution: Solution, talker: String,
        satellites: Int?, hdop: Double?, altitude: Double?, undulation: Double?, age: Double?, station: String?, gga: String?,
    ): ReceiverFix? {
        val second = secondsOf(at)
        val before = pending
        val same = before != null && second != null && second == pendingSecond
        // No satellites yet, as some receivers say it: nothing in the places for where and when.
        val lost = latitude == null || longitude == null || second == null || solution == Solution.NONE
        val fix = ReceiverFix(
            if (second == null) known ?: clock() else moment(second), longitude ?: Double.NaN, latitude ?: Double.NaN, if (lost) Solution.NONE else solution,
            altitude, undulation, satellites, hdop, correctionAge = age, station = station?.takeIf { it.isNotBlank() }, gga = gga,
        ).let { if (lost) it.copy(longitude = Double.NaN, latitude = Double.NaN, altitude = null, undulation = null) else it }
        if (same) {
            // Each system has worked out a position by itself: the one with them all (GN), else the better.
            val better = if (pendingOwn != (talker == "GN")) talker == "GN" else fix.solution > before!!.solution || (fix.solution == before.solution && gga != null && before.gga == null)
            if (better) {
                pending = withErrors(fix, second)
                pendingOwn = talker == "GN"
            }
            return null
        }
        pending = withErrors(fix, second)
        pendingSecond = second
        pendingOwn = talker == "GN"
        // Said at once what waits for nothing more: errors that came first, or never come.
        return before
    }

    private fun gst(f: List<String>): ReceiverFix? {
        val second = secondsOf(f.text(1))
        errors = if (second == null) null else second to listOf(6, 7, 8).map { i -> f.number(i)?.takeIf { it >= 0 } }
        val before = pending ?: return null
        if (second == null || second != pendingSecond) return null
        pending = withErrors(before, second)
        return null
    }

    private fun withErrors(fix: ReceiverFix, second: Double?): ReceiverFix {
        val (at, s) = errors ?: return fix
        if (at != second || fix.solution == Solution.NONE) return fix
        return fix.copy(north = s[0], east = s[1], up = s[2])
    }

    private fun gsv(f: List<String>, talker: String) {
        val of = f.text(1)?.toIntOrNull() ?: return
        val n = f.text(2)?.toIntOrNull() ?: return
        val system = systemOf(talker)
        // A field over the fours of the satellites is the signal they are heard on: the first signal's sentences are enough.
        val signal = if ((f.size - 4) % 4 == 1) f.last() else ""
        val key = system + signal
        val list = if (n == 1) ArrayList<HeardSatellite>().also { coming[key] = it } else coming[key] ?: return
        for (i in 4 until f.size - 3 step 4) f.text(i)?.toIntOrNull()?.let { list += HeardSatellite(system, it, f.text(i + 3)?.toIntOrNull()) }
        if (n < of) return
        coming -= key
        // The same satellites come once for each signal: the stronger is told.
        val others = if (signal.isEmpty() || signal == firstSignal[system]) emptyList() else heard[system].orEmpty()
        firstSignal.putIfAbsent(system, signal)
        heard[system] = (others + list).groupBy { it.number }.map { (_, same) -> same.maxBy { it.signal ?: -1 } }
    }

    private val firstSignal = HashMap<String, String>()

    private fun date(at: String?, day: LocalDate?) {
        val second = secondsOf(at) ?: return
        var d = day ?: return
        // A receiver whose count of weeks went over: 1024 of them are missing, once or more.
        while (d.year < OLDEST) d = d.plusWeeks(1024)
        known = instant(d, second)
        val fix = pending ?: return
        if (second == pendingSecond) pending = fix.copy(time = known!!)
    }

    // The moment nearest to the last one known at which the clock says [second] of the day.
    private fun moment(second: Double): Instant {
        val near = known ?: clock()
        val today = near.atOffset(ZoneOffset.UTC).toLocalDate()
        return listOf(-1L, 0L, 1L).map { instant(today.plusDays(it), second) }.minBy { abs(it.toEpochMilli() - near.toEpochMilli()) }.also { if (known != null) known = it }
    }

    private companion object {
        // NMEA has it at 82; receivers send a little more.
        const val LONGEST = 200
        const val OLDEST = 2020

        fun systemOf(talker: String) = if (talker == "BD") "GB" else if (talker == "QZ") "GQ" else talker

        fun List<String>.text(i: Int): String? = getOrNull(i)?.trim()?.takeIf { it.isNotEmpty() }
        fun List<String>.number(i: Int): Double? = text(i)?.toDoubleOrNull()?.takeIf { it.isFinite() }

        fun day(d: String?, m: String?, y: String?): LocalDate? = runCatching { LocalDate.of(y!!.toInt().let { if (y.length == 2) (if (it >= 80) 1900 else 2000) + it else it }, m!!.toInt(), d!!.toInt()) }.getOrNull()

        /** hhmmss.ss as seconds of the day; 60 in a leap second. */
        fun secondsOf(t: String?): Double? {
            if (t == null || t.length < 6 || !t.take(6).all { it in '0'..'9' }) return null
            val h = t.take(2).toInt()
            val m = t.substring(2, 4).toInt()
            val s = t.drop(4).toDoubleOrNull() ?: return null
            return if (h < 24 && m < 60 && s >= 0 && s < 61) h * 3600 + m * 60 + s else null
        }

        // The clocks here know no leap second: all of it is the last thousandth of the one before.
        fun instant(day: LocalDate, second: Double): Instant {
            val leap = second >= 86400
            return day.atStartOfDay(ZoneOffset.UTC).toInstant().plusMillis(if (leap) 86_399_999 else Math.round(second * 1000))
        }

        /** ddmm.mmmm with its letter as degrees; null outside [most]. */
        fun angle(v: String?, side: String?, most: Int): Double? {
            if (v == null || side == null) return null
            val dot = v.indexOf('.').let { if (it < 0) v.length else it }
            if (dot < 3 || !v.all { it in '0'..'9' || it == '.' }) return null
            val degrees = v.take(dot - 2).toIntOrNull() ?: return null
            val minutes = v.drop(dot - 2).toDoubleOrNull()?.takeIf { it < 60 } ?: return null
            val a = degrees + minutes / 60
            if (a > most) return null
            return when (side) { "N", "E" -> a; "S", "W" -> -a; else -> null }
        }
    }
}
