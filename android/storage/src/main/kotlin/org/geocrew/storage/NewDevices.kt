package org.geocrew.storage

import java.io.File
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.geocrew.core.sync.NewCode
import org.geocrew.core.sync.NewDevice

/**
 * Which devices signed in as the user they were told of already, for each
 * team project (protocol v1 10.2): the time of the last one, kept in
 * [accountsDir]. The app and its notifications tell of them each on its own
 * ([where]): a notification seen in passing does not keep the app from asking.
 */
class NewDevices(private val accountsDir: File, private val where: String) {
    private val lock = Any()

    /**
     * The device message [m] tells of when that is news in [project]; it is not
     * told again after. Of a first hello nothing is: what was there before the
     * phone began to listen is no news.
     */
    fun heard(project: String, m: JsonObject): NewDevice? = synchronized(lock) {
        // A code is no device yet, but who has it can make one: the app asks about it as about those.
        if (where == APP && NewCode.of(m) != null) keep(project, unanswered(project) + m)
        val device = NewDevice.of(m)
        if (device == null && !NewDevice.toldIn(m)) return null
        val last = last(project)
        when {
            last == null && NewDevice.toldIn(m) -> null.also { note(project, device?.at ?: Instant.EPOCH) }
            // One signed out leaves an older one as the last.
            device == null || last != null && device.at <= last -> null
            else -> device.also {
                if (where == APP) keep(project, unanswered(project) + m)
                note(project, it.at)
            }
        }
    }

    /**
     * What the app told the user of and they said nothing to yet: the phone
     * may have put the app away before they read it. Codes that have run out
     * are gone. For the app alone: a notification is told once.
     */
    fun open(project: String): Pair<List<NewDevice>, List<NewCode>> = synchronized(lock) {
        val all = unanswered(project)
        all.mapNotNull(NewDevice::of) to all.mapNotNull(NewCode::of).filter { it.until > Instant.now() }
    }

    /** The user said [device] was them, or signed it out. */
    fun answered(project: String, device: NewDevice) = synchronized(lock) { keep(project, unanswered(project).filterNot { NewDevice.of(it)?.id == device.id }) }

    /** The user read that [code] was made. */
    fun answered(project: String, code: NewCode) = synchronized(lock) { keep(project, unanswered(project).filterNot { NewCode.of(it) == code }) }

    // The messages as they came, one on each line.
    private fun unanswered(project: String): List<JsonObject> =
        waiting(project).takeIf { it.isFile }?.readLines().orEmpty().mapNotNull { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }

    private fun keep(project: String, messages: List<JsonObject>) {
        runCatching {
            if (messages.isEmpty()) {
                waiting(project).delete()
                return
            }
            accountsDir.mkdirs()
            val part = File(waiting(project).path + ".part")
            part.writeText(messages.joinToString("\n"))
            part.renameTo(waiting(project))
        }
    }

    private fun waiting(project: String) = File(file(project).path + "-open")

    fun forget(project: String) {
        file(project).delete()
        waiting(project).delete()
    }

    private fun file(project: String) = File(accountsDir, project.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".devices.$where")

    private fun last(project: String): Instant? = file(project).takeIf { it.isFile }?.let { f -> runCatching { Instant.parse(f.readText().trim()) }.getOrNull() }

    private fun note(project: String, at: Instant) {
        val last = last(project)
        if (last != null && last >= at) return
        runCatching {
            accountsDir.mkdirs()
            val part = File(file(project).path + ".part")
            part.writeText(at.toString())
            part.renameTo(file(project))
        }
    }

    companion object {
        const val APP = "app"
        const val NOTICES = "notices"

        /** The user let a device in on this very phone at [at]: nowhere news. */
        fun known(accountsDir: File, project: String, at: Instant) = listOf(APP, NOTICES).forEach { NewDevices(accountsDir, it).note(project, at) }

        /** The project is a team's no more. */
        fun forget(accountsDir: File, project: String) = listOf(APP, NOTICES).forEach { NewDevices(accountsDir, it).forget(project) }
    }
}
