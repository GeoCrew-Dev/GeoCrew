package org.geocrew.android

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * What the app wrote down when it closed by itself: one small text file for
 * each crash, in the app's own folder (not shared, not sent anywhere), the newest
 * [KEEP] kept. The About page packs them into one zip for the user to send
 * by hand. A report holds the app's and Android's versions, the phone's model
 * and the error with where in the code it happened; no project data.
 */
internal object Crashes {
    /** How many reports are kept, the newest. */
    const val KEEP = 5

    private const val PREFIX = "crash-"

    /** Where the reports are, under the app's own files. */
    fun dir(context: Context) = File(context.filesDir, "crashes")

    /** Writes a report when the app is about to close on an error, then lets the system close it as before. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val version = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
                write(dir(app), report(version, "${Build.MANUFACTURER} ${Build.MODEL}", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", thread.name, error, System.currentTimeMillis()))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** A report of [error] on [thread] at [now] (milliseconds since 1970), with the app's [version], the [phone] and its [android]. */
    internal fun report(version: String, phone: String, android: String, thread: String, error: Throwable, now: Long): String {
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        return buildString {
            appendLine("GeoCrew $version")
            appendLine("Phone: $phone")
            appendLine("Android: $android")
            appendLine("Time: ${utc(now)}")
            appendLine("Thread: $thread")
            appendLine()
            append(trace)
        }
    }

    /** Keeps [text] as the newest report in [dir], and only the newest [KEEP]. */
    internal fun write(dir: File, text: String) {
        dir.mkdirs()
        // Named by the time it was written, so they sort oldest first; a second one in the same millisecond gets the next name.
        var at = System.currentTimeMillis()
        while (File(dir, "$PREFIX$at.txt").exists()) at++
        File(dir, "$PREFIX$at.txt").writeText(text)
        reports(dir).dropLast(KEEP).forEach { it.delete() }
    }

    /** The reports in [dir], oldest first. */
    fun reports(dir: File): List<File> = dir.listFiles { f -> f.isFile && f.name.startsWith(PREFIX) && f.name.endsWith(".txt") }.orEmpty()
        .sortedBy { it.name.removePrefix(PREFIX).removeSuffix(".txt").toLongOrNull() ?: 0L }

    /** The reports in [dir] packed into the zip [out], replacing it; null when there are none. */
    internal fun pack(dir: File, out: File): File? {
        val reports = reports(dir)
        if (reports.isEmpty()) return null
        out.parentFile?.mkdirs()
        ZipOutputStream(out.outputStream()).use { zip ->
            for (r in reports) {
                zip.putNextEntry(ZipEntry(r.name))
                r.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        return out
    }

    private fun utc(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))
}
