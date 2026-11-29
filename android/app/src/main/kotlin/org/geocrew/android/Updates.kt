package org.geocrew.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.geocrew.core.sync.Release
import org.geocrew.core.sync.ReleaseVersion
import org.geocrew.core.sync.Releases
import org.geocrew.core.sync.Reply

/**
 * The app's own updates, as protocol/docs/releases.md has them (sections 3
 * and 4): once a day, when the app opens, the newest android-v release on
 * the update feed, offered when it is newer than this build. Downloaded, it
 * is checked against the release's SHA256SUMS and for being this app's newer
 * version signed by the same key (or one it handed over to), then handed to
 * the system installer, where the user says yes. Debug and development
 * builds, and builds for a store, never look.
 */
class Updates(private val app: Application) {
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val client by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
    private val info = app.packageManager.getPackageInfo(app.packageName, 0)
    private val installed: ReleaseVersion? = ReleaseVersion.of(info.versionName.orEmpty())

    // An update downloaded in an earlier run was installed or given up: its file goes.
    init {
        File(app.cacheDir, DIR).deleteRecursively()
    }

    /** Whether this build looks for updates at all: a release's, versionCode 1 being a development build's. */
    val checks: Boolean = BuildConfig.CHECK_UPDATES && !BuildConfig.DEBUG && installed != null && info.longVersionCode > 1

    /** Whether it looks by itself, once a day; the user can turn that off. */
    var auto by mutableStateOf(prefs.getBoolean(AUTO, true))
        private set

    /** A release newer than this build, once a look found one. */
    var newer by mutableStateOf<Release?>(null)
        private set

    fun changeAuto(on: Boolean) {
        prefs.edit { putBoolean(AUTO, on) }
        auto = on
    }

    /** The day's look, when it is due; without a network it says nothing and looks again next time. */
    suspend fun checkDaily() {
        if (!checks || !auto) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(CHECKED, 0) < DAY_MS) return
        runCatching { check() }.onSuccess { prefs.edit { putLong(CHECKED, now) } }
    }

    /** Looks now: the release newer than this build, or null when this one is the newest. Throws when the feed cannot be read. */
    suspend fun check(): Release? {
        val found = withContext(Dispatchers.IO) { Releases.find(BuildConfig.UPDATE_FEED, PREFIX) { get(it, FEED_TYPE) } }
        val mine = installed
        newer = found?.takeIf { mine != null && it.version > mine }
        return newer
    }

    /** What stood in the way of an update. */
    class Problem(val reason: Reason) : Exception(reason.name)

    enum class Reason {
        /** The release has no SHA256SUMS line for its APK: it is not installed from here (releases.md section 2). */
        NOT_HERE,

        /** The file came down other than released: cut short, or changed on the way. */
        CHANGED,

        /** The file is not this app's newer version signed by its key. */
        NOT_OURS,
    }

    /**
     * [release]'s APK, downloaded and checked, with [progress] from 0 to 1 on
     * the way. A [Problem] when it is not to be installed, the file gone; an
     * IOException when the network fails.
     */
    suspend fun download(release: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val name = apkName(release)
        val url = release.files[name] ?: throw Problem(Reason.NOT_HERE)
        val sums = release.files[SUMS] ?: throw Problem(Reason.NOT_HERE)
        val reply = get(sums)
        if (reply.status !in 200..299) throw IOException("SHA256SUMS: ${reply.status}")
        val expected = Releases.sums(reply.body)[name] ?: throw Problem(Reason.NOT_HERE)
        val dir = File(app.cacheDir, DIR).apply { deleteRecursively(); mkdirs() }
        val file = File(dir, name)
        val digest = MessageDigest.getInstance("SHA-256")
        val total = release.sizes[name] ?: -1L
        var done = 0L
        var shown = -1L
        // A dropped connection goes on from where it stopped (Range), a few times; a server that sends the whole file
        // again starts it again.
        var attempt = 0
        while (true) {
            val request = Request.Builder().url(url).apply { if (done > 0) header("Range", "bytes=$done-") }.build()
            try {
                client.newCall(request).execute().use { r ->
                    if (!r.isSuccessful) throw HttpFailure("$name: ${r.code}")
                    if (done > 0 && r.code != 206) {
                        done = 0
                        digest.reset()
                    }
                    val body = r.body ?: throw IOException("$name: no body")
                    body.byteStream().use { input ->
                        FileOutputStream(file, done > 0).use { out ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                out.write(buffer, 0, n)
                                digest.update(buffer, 0, n)
                                done += n
                                // Each whole percent once.
                                val percent = if (total > 0) done * 100 / total else -1
                                if (percent != shown && percent >= 0) {
                                    shown = percent
                                    progress((percent / 100f).coerceAtMost(1f))
                                }
                            }
                        }
                    }
                }
                break
            } catch (e: HttpFailure) {
                throw e
            } catch (e: IOException) {
                if (++attempt >= TRIES) throw e
                Log.w("GeoCrew", "update download cut at $done bytes, going on", e)
            }
        }
        val got = digest.digest().joinToString("") { "%02x".format(it) }
        if (got != expected) Log.w("GeoCrew", "update $name: SHA-256 $got of ${file.length()} bytes, released $expected")
        val problem = when {
            got != expected -> Reason.CHANGED
            !ours(file) -> Reason.NOT_OURS
            else -> null
        }
        if (problem != null) {
            file.delete()
            throw Problem(problem)
        }
        file
    }

    /**
     * Hands [apk] to the system installer. False when this app may not
     * install apps yet: the setting for that opens instead, to come back from.
     */
    fun install(context: Context, apk: File): Boolean {
        if (!app.packageManager.canRequestPackageInstalls()) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${app.packageName}".toUri()))
            return false
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", apk)
        context.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        return true
    }

    // This app's newer version, signed by its key or by one its key handed over to (signature rotation).
    private fun ours(apk: File): Boolean {
        val pm = app.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return false
        val mine = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        if (archive.packageName != app.packageName || archive.longVersionCode <= mine.longVersionCode) return false
        val theirs = archive.signingInfo ?: return false
        val current = mine.signingInfo?.apkContentsSigners.orEmpty().toSet()
        if (current.isEmpty()) return false
        return if (theirs.hasMultipleSigners()) {
            theirs.apkContentsSigners.orEmpty().toSet() == current
        } else {
            theirs.signingCertificateHistory.orEmpty().any { it in current }
        }
    }

    // A refusal by the server, which trying again does not change.
    private class HttpFailure(message: String) : IOException(message)

    private fun get(url: String, accept: String? = null): Reply = client.newCall(Request.Builder().url(url).apply { accept?.let { header("Accept", it) } }.build()).execute().use { r ->
        Reply(r.code, r.body?.string().orEmpty(), r.headers.toMap())
    }

    companion object {
        private const val PREFIX = "android-v"
        private const val SUMS = "SHA256SUMS"
        private const val DIR = "updates"
        private const val AUTO = "auto"
        private const val CHECKED = "checked"
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val TRIES = 5
        private const val FEED_TYPE = "application/vnd.github+json"

        /** The APK of [release], as releases.md (section 2) names it. */
        fun apkName(release: Release) = "geocrew-android-${release.version}.apk"
    }
}

/** [release], newer than this build: its notes, and downloading, checking and installing it. */
@Composable
fun UpdateDialog(updates: Updates, release: Release, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var progress by remember { mutableStateOf<Float?>(null) }
    var apk by remember { mutableStateOf<File?>(null) }
    var problem by remember { mutableStateOf<Int?>(null) }
    var allowFirst by remember { mutableStateOf(false) }
    val busy = progress != null && apk == null && problem == null
    val notHere = problem == R.string.update_not_here
    fun install(file: File) {
        allowFirst = !updates.install(context, file)
    }
    AppDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.update_title, release.version.toString())) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                release.sizes[Updates.apkName(release)]?.let { bytes ->
                    Text(stringResource(R.string.update_size, (bytes + 999_999) / 1_000_000), style = MaterialTheme.typography.bodyMedium)
                }
                Text(readable(release.notes), style = MaterialTheme.typography.bodySmall)
                progress?.takeIf { busy }?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                problem?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                if (allowFirst) Text(stringResource(R.string.update_allow_first), color = MaterialTheme.colorScheme.primary)
            }
        },
        confirmButton = {
            val file = apk
            when {
                file != null -> TextButton(onClick = { install(file) }) { Text(stringResource(R.string.update_install)) }
                notHere -> TextButton(onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, release.page.toUri())) }) {
                    Text(stringResource(R.string.update_open_page))
                }
                else -> TextButton(
                    enabled = !busy,
                    onClick = {
                        problem = null
                        progress = 0f
                        scope.launch {
                            try {
                                val got = updates.download(release) { p -> scope.launch { progress = p } }
                                apk = got
                                install(got)
                            } catch (e: Updates.Problem) {
                                problem = when (e.reason) {
                                    Updates.Reason.NOT_HERE -> R.string.update_not_here
                                    Updates.Reason.CHANGED -> R.string.update_changed
                                    Updates.Reason.NOT_OURS -> R.string.update_not_ours
                                }
                            } catch (e: IOException) {
                                Log.w("GeoCrew", "update download failed", e)
                                problem = R.string.update_failed
                            }
                        }
                    },
                ) { Text(stringResource(R.string.update_download)) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.update_later)) } },
    )
}

// Release notes as plain text: Markdown's headings and bold marks off, a long list cut short.
private fun readable(notes: String): String {
    val text = notes.lineSequence().map { it.trimEnd().replace(Regex("""^#+\s*"""), "").replace("**", "") }
        .joinToString("\n").replace(Regex("""\n{3,}"""), "\n\n").trim()
    return if (text.length <= NOTES_SHOWN) text else text.take(NOTES_SHOWN).substringBeforeLast('\n') + "\n…"
}

private const val NOTES_SHOWN = 1500
