package org.geocrew.android

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.storage.NewsStep
import org.geocrew.storage.SyncActions

/**
 * Keeps the team projects the user chose connected while the app is not in
 * front (protocol v1 10): in a foreground service, with a notification that
 * says so all the while. What the team has for the user comes as
 * notifications ([TeamNotices]), and their shared position goes on. It ends
 * when no project is to stay connected.
 */
class TeamLineService : Service() {
    private val graph get() = (application as GeoCrewApplication).graph
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notices by lazy { TeamNotices(this) }

    // The projects followed, by id. Everything here is on the main thread.
    private val following = HashMap<String, Job>()
    private var names = emptyMap<String, String>()
    private val connected = HashSet<String>()
    private var sharing = emptyList<String>()
    private var listener: LocationListener? = null
    private var wakeLock: PowerManager.WakeLock? = null

    // The phone wakes from its sleep, or lets the network go again: whether the channels are still there is asked at once.
    private val awake = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = graph.wake()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        alive = true
        val filter = IntentFilter(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED).apply { addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) }
        ContextCompat.registerReceiver(this, awake, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        // The phone may sleep with a connection open and never hear what comes over it. Held a while at a time, for as long
        // as the service is there.
        val lock = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "GeoCrew:team")?.apply { setReferenceCounted(false) }
        wakeLock = lock
        scope.launch {
            while (lock != null) {
                lock.acquire(2 * HELD_MS)
                delay(HELD_MS)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started to be in the foreground: it is, before anything else, or the app is ended.
        if (!foreground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        scope.launch {
            refresh()
            if (intent?.action == ACTION_STOP_SHARING) stopSharing()
        }
        // Brought back after the system ended it for want of memory: the user still counts on it.
        return START_STICKY
    }

    private suspend fun refresh() {
        names = graph.stayConnected()
        if (names.isEmpty()) return stopSelf()
        for (gone in following.keys - names.keys) {
            following.remove(gone)?.cancel()
            connected -= gone
            notices.clear(gone)
        }
        for (id in names.keys - following.keys) following[id] = scope.launch { follow(id) }
        share()
        foreground()
    }

    private suspend fun follow(id: String) {
        while (true) {
            val listener = graph.news.of(id)
            graph.followTeam(id) { m ->
                val steps = withContext(Dispatchers.IO) { listener.heard(m) }
                withContext(Dispatchers.Main) {
                    when ((m["type"] as? JsonPrimitive)?.contentOrNull) {
                        "hello" -> if (connected.add(id)) foreground()
                        SyncActions.LIVE_LOST -> if (connected.remove(id)) foreground()
                    }
                    for (step in steps) if (step is NewsStep.Over || !seen(id, step as NewsStep.Tell)) notices.take(id, names[id].orEmpty(), step)
                }
            }
            // The server let this phone go: the next sync says so to the user. Until then it is asked now and then.
            withContext(Dispatchers.Main) { if (connected.remove(id)) foreground() }
            delay(REFUSED_MS)
        }
    }

    // On the screen already: the calls come over every page of their project, a message on its channel's.
    private fun seen(id: String, step: NewsStep.Tell): Boolean {
        if (!graph.inFront || graph.shownProject != names[id]) return false
        return if (step.news.about.startsWith("call:")) step.news.kind.rings else step.news.channel != null && step.news.channel == graph.shownChannel
    }

    // The user's position goes on to the teams they share it with, from the satellites alone, as on the map.
    @SuppressLint("MissingPermission") // mayLocate checks it
    private fun share() {
        sharing = if (mayLocate(this)) names.keys.filter(graph.settings::sharingPosition) else emptyList()
        val manager = getSystemService(LocationManager::class.java) ?: return
        if (sharing.isEmpty()) {
            listener?.let(manager::removeUpdates)
            listener = null
        } else if (listener == null) {
            val l = LocationListener { fix -> for (id in sharing) graph.lines.share(id, SHARE_EVERY_MS / 2) { positionMessage(fix) } }
            if (runCatching { manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, SHARE_EVERY_MS, 0f, l, Looper.getMainLooper()) }.isSuccess) listener = l
        }
    }

    // From the notification: no longer shared with any of them, said to each at once.
    private fun stopSharing() {
        for (id in sharing) {
            graph.settings.sharePosition(id, false)
            graph.lines.send(id, STOP_SHARING)
        }
        share()
        foreground()
    }

    /** Shows the notification that it is connected; false when the system does not let it stay. */
    private fun foreground(): Boolean {
        val shown = names.map { (id, name) -> name to (id in connected) }
        val notification: Notification = notices.standing(shown, sharing.isNotEmpty())
        fun start(type: Int) = runCatching { startForeground(NOTIFICATION_ID, notification, type) }.isSuccess
        // Brought back while the app is not in front, it may not say where the phone is, but it stays connected.
        return sharing.isNotEmpty() && start(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION) ||
            start(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    override fun onDestroy() {
        scope.cancel()
        listener?.let { l -> getSystemService(LocationManager::class.java)?.removeUpdates(l) }
        unregisterReceiver(awake)
        wakeLock?.takeIf { it.isHeld }?.release()
        names.keys.forEach(notices::clear)
        alive = false
        super.onDestroy()
    }

    companion object {
        internal const val ACTION_STOP_SHARING = "org.geocrew.android.STOP_SHARING_POSITION"
        private const val NOTIFICATION_ID = 8
        private const val HELD_MS = 30 * 60 * 1000L
        private const val REFUSED_MS = 10 * 60 * 1000L

        @Volatile
        private var alive = false

        /**
         * Has the service follow what is to stay connected now: called when
         * that may have changed, and when the app comes to the front, as only
         * from there may it start. It ends by itself when there is nothing.
         */
        fun refresh(context: Context) {
            val app = context.applicationContext as? GeoCrewApplication ?: return
            CoroutineScope(Dispatchers.Main).launch {
                if (alive || app.graph.stayConnected().isNotEmpty()) runCatching { app.startForegroundService(Intent(app, TeamLineService::class.java)) }
            }
        }

        internal fun stopSharing(context: Context): PendingIntent =
            PendingIntent.getService(context, 1, Intent(context, TeamLineService::class.java).setAction(ACTION_STOP_SHARING), PendingIntent.FLAG_IMMUTABLE)
    }
}
