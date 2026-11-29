package org.geocrew.android

import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * the update feed, offered when it is newer than this build; nightly builds
 * too when the user takes them, downloaded at once on Wi-Fi (4.1).
 * Downloaded, it is checked against the release's SHA256SUMS and for being
 * this app's newer version signed by the same key (or one it handed over
 * to), then handed to the system installer, where the user says yes. Debug
 * and development builds, and builds for a store, never look.
 */
class Updates(private val app: Application) {
    private val prefs = app.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val client by lazy { OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build() }
    private val info = app.packageManager.getPackageInfo(app.packageName, 0)
    private val installed: ReleaseVersion? = ReleaseVersion.of(info.versionName.orEmpty())

    // Downloads carry on whatever page is open.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val dir = File(app.cacheDir, DIR)

    // A checked download of an earlier run still past this build stays to be installed; one installed, given up or cut
    // short goes.
    init {
        dir.listFiles()?.forEach { f ->
            val version = ReleaseVersion.of(f.name.removePrefix("geocrew-android-").removeSuffix(".apk"))
            val mine = installed
            if (!f.name.endsWith(".apk") || version == null || mine == null || version <= mine) f.deleteRecursively()
        }
    }

    /** Whether this build looks for updates at all: a release's, versionCode 1 being a development build's. */
    val checks: Boolean = BuildConfig.CHECK_UPDATES && !BuildConfig.DEBUG && installed != null && info.longVersionCode > 1

    /** Whether it looks by itself, once a day; the user can turn that off. */
    var auto by mutableStateOf(prefs.getBoolean(AUTO, true))
        private set

    /** A release newer than this build, once a look found one. */
    var newer by mutableStateOf<Release?>(null)
        private set

    /** The version the user said not to be told of again: until a look by hand, or a newer one. */
    var ignored by mutableStateOf(prefs.getString(IGNORED, null))
        private set

    /** The newer release to tell of on the home page: none when the user said not to be told of it. */
    val toTell: Release? get() = newer?.takeIf { it.version.toString() != ignored }

    /** Whether nightly builds are offered too (releases.md 4.1); off unless the user turns it on. */
    var nightly by mutableStateOf(prefs.getBoolean(NIGHTLY, false))
        private set

    /** How far the download of [newer] is, 0 to 1, while it goes on; null otherwise. */
    var progress by mutableStateOf<Float?>(null)
        private set

    /** [newer]'s APK, downloaded and checked, to install. */
    var ready by mutableStateOf<File?>(null)
        private set

    /** Why the last download of [newer] is not to be installed; null when nothing stood in the way. */
    var problem by mutableStateOf<Reason?>(null)
        private set

    /** Whether the last download stopped with the network. */
    var cut by mutableStateOf(false)
        private set

    /** This build's version, as its About page says it. */
    val current: String = info.versionName.orEmpty()

    /** Whether this build is a nightly build (protocol/docs/releases.md 4.1). */
    val currentNightly: Boolean = installed?.nightly == true

    /** Not to be told of [release] again, or with [on] false to be told: until a look by hand, or a newer one. */
    fun ignore(release: Release, on: Boolean) {
        val version = if (on) release.version.toString() else null
        prefs.edit { if (version == null) remove(IGNORED) else putString(IGNORED, version) }
        ignored = version
    }

    /** Nightly builds offered too, or not: the next look, made at once, says which is newest. */
    fun changeNightly(on: Boolean) {
        prefs.edit { putBoolean(NIGHTLY, on) }
        nightly = on
        scope.launch { runCatching { check() }.onSuccess { fetchOnWifi() } }
    }

    fun changeAuto(on: Boolean) {
        prefs.edit { putBoolean(AUTO, on) }
        auto = on
    }

    /** The day's look, when it is due; without a network it says nothing and looks again next time. */
    suspend fun checkDaily() {
        if (!checks || !auto) return
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(CHECKED, 0) < DAY_MS) return
        runCatching { check() }.onSuccess {
            prefs.edit { putLong(CHECKED, now) }
            fetchOnWifi()
        }
    }

    // A nightly build found, on a network that does not count the data (Wi-Fi): downloaded at once (releases.md 4.1).
    private fun fetchOnWifi() {
        val release = newer ?: return
        if (!nightly || !release.version.nightly || ready != null || !unmetered()) return
        startDownload(release)
    }

    private fun unmetered(): Boolean {
        val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return false
        return connectivity.activeNetwork != null && !connectivity.isActiveNetworkMetered
    }

    /** Downloads [release] in the background, [progress] showing how far, then [ready], [problem] or [cut]. */
    fun startDownload(release: Release) {
        if (progress != null) return
        problem = null
        cut = false
        progress = 0f
        scope.launch {
            try {
                val apk = download(release) { p -> scope.launch { if (progress != null) progress = p } }
                // A look meanwhile may have found another newer one (the channel changed): this one is no more to install.
                if (newer == release) ready = apk else apk.delete()
            } catch (e: Problem) {
                problem = e.reason
            } catch (e: IOException) {
                Log.w("GeoCrew", "update download failed", e)
                cut = true
            } finally {
                progress = null
            }
        }
    }

    /** A look by hand: as [check], and a version set not to be told of is told of again. */
    suspend fun checkByHand(): Release? {
        val found = check()
        if (ignored != null) {
            prefs.edit { remove(IGNORED) }
            ignored = null
        }
        return found
    }

    /** Looks now: the release newer than this build, or null when this one is the newest. Throws when the feed cannot be read. */
    suspend fun check(): Release? {
        val found = withContext(Dispatchers.IO) { Releases.find(BuildConfig.UPDATE_FEED, PREFIX, nightly) { get(it, FEED_TYPE) } }
        val mine = installed
        val next = found?.takeIf { mine != null && it.version > mine }
        // Its APK when one came down before; another's (a nightly build after the channel was turned off) goes.
        val apk = next?.let { File(dir, apkName(it)) }
        val have = withContext(Dispatchers.IO) {
            if (progress == null) dir.listFiles()?.filter { it != apk }?.forEach { it.delete() }
            apk?.takeIf { it.isFile && ours(it) }
        }
        if (next != newer) {
            problem = null
            cut = false
        }
        newer = next
        ready = have
        return next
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
        dir.deleteRecursively()
        dir.mkdirs()
        // Under another name till it is checked: a file by the APK's name is one to install.
        val file = File(dir, "$name.part")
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
        File(dir, name).also { check(file.renameTo(it)) { "cannot keep $name" } }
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
        private const val IGNORED = "ignored"
        private const val NIGHTLY = "nightly"
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val TRIES = 5
        private const val FEED_TYPE = "application/vnd.github+json"

        /** The APK of [release], as releases.md (section 2) names it. */
        fun apkName(release: Release) = "geocrew-android-${release.version}.apk"
    }
}
