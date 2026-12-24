package org.geocrew.android

import android.content.Context
import android.location.Location
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.project.gnss.NtripAccount
import org.geocrew.core.project.gnss.ReceiverFix
import org.geocrew.core.project.gnss.ReceiverPort
import org.geocrew.core.project.gnss.ReceiverRunner
import org.geocrew.core.project.gnss.ReceiverStatus
import org.geocrew.core.project.gnss.Solution

/** What the user set about the outside receiver; the corrections' password is apart ([Receiver]). */
data class ReceiverSettings(
    /** Whether positions come from it: then, and only then, none come from the phone. */
    val on: Boolean = false,
    val kind: Receiver.Kind? = null,
    val address: String = "",
    val name: String = "",
    /** The frame its positions are in, which is that of the corrections it gets; null until the user says. */
    val frame: Receiver.Frame? = null,
    /** From the ground to the antenna, in metres. */
    val pole: Double = 0.0,
    val fixedOnly: Boolean = false,
    val corrected: Boolean = false,
    val host: String = "",
    val port: Int = NtripAccount.PORT,
    val mount: String = "",
    val user: String = "",
    val tls: Boolean = false,
) {
    /** Whether [other] asks the same caster for the same user. */
    fun sameAccount(other: ReceiverSettings) = host == other.host && port == other.port && user == other.user

    fun json(): JsonObject = buildJsonObject {
        put("on", on)
        kind?.let { put("kind", it.name) }
        put("address", address)
        put("name", name)
        frame?.let { put("frame", it.name) }
        put("pole", pole)
        put("fixed_only", fixedOnly)
        put("corrected", corrected)
        put("host", host)
        put("port", port)
        put("mount", mount)
        put("user", user)
        put("tls", tls)
    }

    companion object {
        fun read(o: JsonObject): ReceiverSettings {
            fun text(key: String) = (o[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
            val kind = Receiver.Kind.entries.firstOrNull { it.name == text("kind") }
            return ReceiverSettings(
                on = text("on") == "true" && kind != null, kind = kind, address = text("address"), name = text("name"), frame = Receiver.Frame.entries.firstOrNull { it.name == text("frame") },
                pole = text("pole").toDoubleOrNull()?.takeIf { it in 0.0..Receiver.MOST_POLE } ?: 0.0, fixedOnly = text("fixed_only") == "true", corrected = text("corrected") == "true",
                host = text("host"), port = text("port").toIntOrNull()?.takeIf { it in 1..65535 } ?: NtripAccount.PORT, mount = text("mount"), user = text("user"), tls = text("tls") == "true",
            )
        }
    }
}

/**
 * The outside GNSS receiver the app takes its positions from while
 * [ReceiverSettings.on] (ADR 0025): [settings] and the corrections' password
 * are kept in [dir], the app's own files out of backups. It is connected while
 * the app runs, whichever page shows, as a track may be recording.
 */
class Receiver(private val context: Context, private val dir: File) {
    enum class Kind { BLUETOOTH, USB }

    /** The frames corrections come in. Those of WGS 84 and ITRF move with the plates, CGCS2000 stays as it was in 2000: up to a metre apart in China by now. */
    enum class Frame { CGCS2000, WGS84, UNKNOWN }

    var settings by mutableStateOf(readSettings())
        private set
    var status by mutableStateOf<ReceiverStatus?>(null)
        private set

    /** Whether there is a password for the corrections. */
    var hasPassword by mutableStateOf(password().isNotEmpty())
        private set

    /** How a line is made: walks through the app put a receiver of their own there. */
    var open: (ReceiverSettings) -> ReceiverPort = { s -> if (s.kind == Kind.USB) usbPort(context, s.address) else bluetoothPort(context, s.address) }

    private var runner: ReceiverRunner? = null
    private var offered: Offer? = null
    private val listeners = CopyOnWriteArraySet<(Location) -> Unit>()
    private val switched = CopyOnWriteArraySet<(Boolean) -> Unit>()

    /** Connects, if it is to be used, or anew after something changed; ends the line when it is not. */
    @Synchronized
    fun start() {
        runner?.close()
        runner = null
        val s = settings
        if (!s.on || s.kind == null) {
            status = null
            return
        }
        status = ReceiverStatus()
        val account = NtripAccount(s.host, s.port, s.mount, s.user, password(), s.tls).takeIf { s.corrected && s.host.isNotEmpty() && s.mount.isNotEmpty() }
        var last = 0L
        runner = ReceiverRunner({ open(s) }, SystemClock::elapsedRealtimeNanos, account) { now ->
            status = now
            if (now.fixAt != last) {
                last = now.fixAt
                now.position(now.fixAt)?.toLocation(now.fixAt, settings.pole)?.let { at -> for (l in listeners) l(at) }
            }
        }.also { it.start() }
    }

    // A password typed, and the account it was typed for.
    private class Offer(val host: String, val port: Int, val user: String, val password: String)

    /** Has [password] kept with the next [change] to this account, and to no other: it goes through no action, whose parameters are logged. */
    @Synchronized
    fun offer(host: String, port: Int, user: String, password: String) {
        offered = Offer(host, port, user, password)
    }

    /** Forgets what was [offer]ed, once the change it was for is over, however it went. */
    @Synchronized
    fun withdraw() {
        offered = null
    }

    /** Keeps [new]; connects anew when that is about the line or the corrections. */
    @Synchronized
    fun change(new: ReceiverSettings) {
        // A password belongs to one account on one server: with another, the old one is not sent there, but forgotten.
        val typed = offered?.takeIf { it.host == new.host && it.port == new.port && it.user == new.user }?.password
        val password = typed ?: "".takeIf { hasPassword && !new.sameAccount(settings) }
        if (typed != null) offered = null
        if (password != null) {
            write(PASSWORD, password)
            hasPassword = password.isNotEmpty()
        }
        val before = settings
        write(SETTINGS, new.json().toString())
        settings = new
        // The frame, the pole and the rule for points are only of what is done with a position.
        if (password != null || before.copy(frame = new.frame, fixedOnly = new.fixedOnly, pole = new.pole) != new) start()
        if (before.on != new.on) for (s in switched) s(new.on)
    }

    /** Where it is now; null while it has no position, or an old one. */
    fun location(): Location? = status?.let { s -> s.position(SystemClock.elapsedRealtimeNanos())?.toLocation(s.fixAt, settings.pole) }

    /** Whether a point may be put where it is now, by the user's own rule. */
    fun mayPlace(): Boolean = status?.position(SystemClock.elapsedRealtimeNanos())?.let { !settings.fixedOnly || it.solution == Solution.FIXED } == true

    /** Has [listener] given each new position, on a thread of the receiver's. */
    fun listen(listener: (Location) -> Unit) = listeners.add(listener)

    fun unlisten(listener: (Location) -> Unit) = listeners.remove(listener)

    /** Has [listener] told when positions begin to come from it, and when no longer; what this gives back ends that. */
    fun whenSwitched(listener: (Boolean) -> Unit): () -> Unit {
        switched.add(listener)
        return { switched.remove(listener) }
    }

    /** An account as typed on its page, to ask the caster what it offers: with the password kept when [password] is empty, if it is this account's. */
    fun account(host: String, port: Int, user: String, password: String, tls: Boolean) =
        NtripAccount(host, port, "", user, password.ifEmpty { if (settings.host == host && settings.port == port && settings.user == user) password() else "" }, tls)

    private fun password(): String = File(dir, PASSWORD).takeIf { it.isFile }?.let { runCatching { it.readText() }.getOrNull() }.orEmpty()

    private fun readSettings(): ReceiverSettings =
        File(dir, SETTINGS).takeIf { it.isFile }?.let { f -> runCatching { ReceiverSettings.read(Json.parseToJsonElement(f.readText()) as JsonObject) }.getOrNull() } ?: ReceiverSettings()

    // Whole or not at all.
    private fun write(name: String, text: String) {
        dir.mkdirs()
        val part = File(dir, "$name.part")
        part.writeText(text)
        check(part.renameTo(File(dir, name))) { "cannot write $name" }
    }

    companion object {
        /** The [Location.getProvider] of its positions. */
        const val PROVIDER = "receiver"

        /** The solution in a location's extras, by its name. */
        const val SOLUTION = "solution"

        /** The longest pole there is, in metres. */
        const val MOST_POLE = 50.0

        private const val SETTINGS = "receiver.json"
        private const val PASSWORD = "receiver-password"
    }
}

/** This position as the phone's own come, of the ground [pole] metres under the antenna; [at] is when it came, by the clock since the phone started. */
internal fun ReceiverFix.toLocation(at: Long, pole: Double): Location = Location(Receiver.PROVIDER).also { l ->
    l.longitude = longitude
    l.latitude = latitude
    ellipsoidal?.let { l.altitude = it - pole }
    accuracy?.let { l.accuracy = it.toFloat() }
    up?.let { l.verticalAccuracyMeters = it.toFloat() }
    l.time = time.toEpochMilli()
    l.elapsedRealtimeNanos = at
    l.extras = Bundle().apply { putString(Receiver.SOLUTION, solution.name) }
}
