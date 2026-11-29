package org.geocrew.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Where the LAN workspace's server stands (ADR 0021). */
sealed interface LanState {
    data object Stopped : LanState
    data object Starting : LanState

    /** Answering on [PORT] of this phone's [addresses], with the certificate whose key has [fingerprint]. */
    data class Running(val fingerprint: String, val addresses: List<String>) : LanState

    /** It could not start, or stopped by itself: missing from this build ([missing]), or ended. */
    data class Failed(val missing: Boolean) : LanState
}

/**
 * The LAN workspace's server on the leader's phone (ADR 0021): the same
 * geocrew-server, packed into the app as a program in its native library
 * folder and run as a process of its own, in a foreground service so the
 * system keeps it while the screen is off. Its data, certificate included,
 * stays in the app's own files, so the phone is the workspace's server for
 * as long as the team works with it.
 */
class LanService : Service() {
    private var process: Process? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val shown = runCatching {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }.isSuccess
        if (!shown) {
            state.value = LanState.Failed(missing = false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (process != null) return START_NOT_STICKY
        val program = File(applicationInfo.nativeLibraryDir, PROGRAM)
        if (!program.canExecute()) {
            state.value = LanState.Failed(missing = true)
            stopSelf()
            return START_NOT_STICKY
        }
        state.value = LanState.Starting
        val data = File(noBackupFilesDir, "lan").apply { mkdirs() }
        val started = runCatching {
            ProcessBuilder(
                program.path, "-data", data.path, "-addr", ":$PORT", "-tls", "self",
                "-push=false", "-update-check=false", "-join-per-minute", "60", "-name", getString(R.string.lan_server_name),
            ).redirectErrorStream(true).directory(data).start()
        }.getOrNull()
        if (started == null) {
            state.value = LanState.Failed(missing = false)
            stopSelf()
            return START_NOT_STICKY
        }
        process = started
        // Held while the server runs: members sync with the screen off too. The limit is there should stopping never come.
        wakeLock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GeoCrew:lan")?.apply { acquire(WAKE_LIMIT_MS) }
        // Its log: the fingerprint it prints once listening is what members pin (ADR 0014).
        thread(name = "lan-server-log", isDaemon = true) {
            started.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    FINGERPRINT.find(line)?.let { state.value = LanState.Running(it.groupValues[1], addresses()) }
                }
            }
            // The output ends with the process: it stopped, by itself or by us.
            if (process === started) {
                state.value = LanState.Failed(missing = false)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        val p = process
        process = null
        p?.destroy()
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        if (state.value !is LanState.Failed) state.value = LanState.Stopped
        super.onDestroy()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java)
            ?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.lan_channel), NotificationManager.IMPORTANCE_LOW))
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_lan)
            .setContentTitle(getString(R.string.lan_running))
            .setContentText(getString(R.string.lan_running_text))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        /** The port the server answers on, on every address of the phone. */
        const val PORT = 8443

        private const val PROGRAM = "libgeocrew_server.so"
        private const val CHANNEL = "lan"
        private const val NOTIFICATION_ID = 7
        private const val WAKE_LIMIT_MS = 12 * 60 * 60 * 1000L
        private val FINGERPRINT = Regex("fingerprint=(\\S+)")

        private val state = MutableStateFlow<LanState>(LanState.Stopped)

        /** Where the server stands, for the screens. */
        val status: StateFlow<LanState> get() = state

        fun start(context: Context) {
            if (state.value is LanState.Failed) state.value = LanState.Stopped
            runCatching { context.startForegroundService(Intent(context, LanService::class.java)) }
                .onFailure { state.value = LanState.Failed(missing = false) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LanService::class.java))
        }

        /** This phone's addresses others on its Wi-Fi or hotspot reach it at: private IPv4 ones, Wi-Fi and hotspot first. */
        fun addresses(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan")) 0 else 1 }
                .flatMap { i -> i.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { it.isSiteLocalAddress }.map { it.hostAddress.orEmpty() } }
                .distinct()
        }.getOrDefault(emptyList())
    }
}
