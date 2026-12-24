package org.geocrew.storage

import java.io.File
import java.time.Instant
import kotlinx.serialization.json.JsonObject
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
        val device = NewDevice.of(m)
        if (device == null && !NewDevice.toldIn(m)) return null
        val last = last(project)
        when {
            last == null && NewDevice.toldIn(m) -> null.also { note(project, device?.at ?: Instant.EPOCH) }
            // One signed out leaves an older one as the last.
            device == null || last != null && device.at <= last -> null
            else -> device.also { note(project, it.at) }
        }
    }

    fun forget(project: String) {
        file(project).delete()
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
