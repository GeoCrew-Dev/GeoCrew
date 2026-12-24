package org.geocrew.android

import android.annotation.SuppressLint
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.geocrew.storage.NewsStep
import org.geocrew.storage.SyncActions
import org.geocrew.storage.TaskActions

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
    private val connected = HashMap<String, TeamNotices.Line>()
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
        // Ended by the phone, or off with it, and back only now: the user must know that nothing reached them meanwhile.
        val seen = graph.settings.lineAlive
        val now = System.currentTimeMillis()
        if (seen != null && now - seen > UNWATCHED_MS) notices.gap(seen, now)
        scope.launch {
            while (true) {
                lock?.acquire(HELD_MS)
                graph.settings.lineAlive = System.currentTimeMillis()
                delay(BEAT_MS)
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
        if (names.isEmpty()) {
            // By the user's own wish: no one is to be told of the time without it.
            graph.settings.lineAlive = null
            return stopSelf()
        }
        for (gone in following.keys - names.keys) {
            following.remove(gone)?.cancel()
            connected.remove(gone)
            notices.clear(gone)
        }
        for (id in names.keys - following.keys) following[id] = scope.launch { follow(id) }
        share()
        foreground()
    }

    private suspend fun follow(id: String): Unit = coroutineScope {
        while (true) {
            val listener = graph.news.of(id)
            var up = false
            var reading: Job? = null
            graph.followTeam(id) { m ->
                // What it noted as told is told, whatever ends meanwhile.
                withContext(NonCancellable) {
                    val steps = withContext(Dispatchers.IO) { listener.heard(m) }
                    withContext(Dispatchers.Main) { tell(id, steps) }
                }
                withContext(Dispatchers.Main) {
                    val type = (m["type"] as? JsonPrimitive)?.contentOrNull
                    if (type == SyncActions.LIVE_LOST) {
                        up = false
                        line(id, null)
                    }
                    // Connected anew: what was missed is read at once, not when the pause of the last try is over.
                    if (type == "hello") {
                        up = true
                        reading?.cancel()
                    }
                    if (listener.behind && reading?.isActive != true) {
                        reading = launch {
                            listener.keepUp { steps, behind ->
                                withContext(Dispatchers.Main) {
                                    tell(id, steps)
                                    // Not said to be connected while a call for help may still be unread.
                                    if (behind) line(id, TeamNotices.Line.READING)
                                }
                            }
                            if (up) line(id, TeamNotices.Line.ON)
                            // The server answers: what the user reported without signal goes, with the app out of sight too.
                            scope.launch { graph.invoke(TaskActions.FLUSH) }
                        }
                    }
                }
            }
            reading?.cancel()
            // The server let this phone go: the next sync says so to the user. Until then it is asked now and then.
            withContext(Dispatchers.Main) { line(id, null) }
            delay(REFUSED_MS)
        }
    }

    // How project [id]'s channel stands, null for not connected: the notification says so.
    private fun line(id: String, now: TeamNotices.Line?) {
        val was = if (now == null) connected.remove(id) else connected.put(id, now)
        if (was != now) foreground()
    }

    private fun tell(id: String, steps: List<NewsStep>) {
        for (step in steps) if (step is NewsStep.Over || !seen(id, step as NewsStep.Tell)) notices.take(id, names[id].orEmpty(), step)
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
        for (id in names.keys.filter(graph.settings::sharingPosition)) {
            graph.settings.sharePosition(id, false)
            graph.lines.send(id, STOP_SHARING)
        }
        share()
        foreground()
    }

    /** Shows the notification that it is connected; false when the system does not let it stay. */
    private fun foreground(): Boolean {
        val shown = names.map { (id, name) -> name to connected[id] }
        fun start(how: TeamNotices.Sharing, type: Int) = runCatching { startForeground(NOTIFICATION_ID, notices.standing(shown, how), type) }.isSuccess
        // Brought back while the app is not in front, it may not say where the phone is, but it stays connected: and it must
        // not say that the team sees the user.
        if (sharing.isNotEmpty() && start(TeamNotices.Sharing.ON, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)) return true
        val wanted = names.keys.any(graph.settings::sharingPosition)
        return start(if (wanted) TeamNotices.Sharing.STOPPED else TeamNotices.Sharing.OFF, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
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
        private const val BEAT_MS = 5 * 60 * 1000L
        private const val UNWATCHED_MS = 20 * 60 * 1000L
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
