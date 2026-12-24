package org.geocrew.storage

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import org.geocrew.core.project.LongWork
import org.geocrew.nativelib.GeoCrewNative

/** A failure: GDAL's process ended while it worked, most often because the phone had no memory left for it. */
class GdalGone : Exception("GDAL's process ended")

/** Runs GDAL for work that may take minutes. */
interface GdalRunner {
    /** Runs [work], which runs GDAL as often as it likes with what it is given: GDAL's arguments to what it prints. Stopped ([LongWork]), it leaves GDAL doing nothing more. */
    fun <T> session(work: (run: (Array<String>) -> String) -> T): T

    companion object {
        /** In this process, where one run of GDAL cannot be cut short: for tests, and for work that is soon done. */
        val HERE = object : GdalRunner {
            override fun <T> session(work: (run: (Array<String>) -> String) -> T): T = work(::gdal)
        }
    }
}

/**
 * Runs GDAL in a process of its own ([GdalService]): when the user stops the
 * work, that process is ended there and then, wherever GDAL is. One session at
 * a time; the process goes with it, and the memory GDAL took. Not to be called
 * on the main thread, which hears the answers.
 */
class GdalProcess(private val context: Context) : GdalRunner {
    private val one = ReentrantLock()

    override fun <T> session(work: (run: (Array<String>) -> String) -> T): T {
        while (!one.tryLock(LOOK_EVERY_MS, TimeUnit.MILLISECONDS)) LongWork.check()
        try {
            Link().use { link -> return work { args -> link.run(args) } }
        } finally {
            one.unlock()
        }
    }

    private class Answer(val pid: Int = 0, val said: String? = null, val error: String? = null, val gone: Boolean = false)

    private inner class Link : AutoCloseable {
        private val answers = LinkedBlockingQueue<Answer>()
        private val replies = Messenger(
            Handler(Looper.getMainLooper()) { m ->
                answers += when (m.what) {
                    GdalService.STARTED -> Answer(pid = m.arg1)
                    else -> Answer(said = m.data.getString(GdalService.SAID), error = m.data.getString(GdalService.ERROR))
                }
                true
            },
        )
        private val connected = LinkedBlockingQueue<IBinder>()
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                connected += binder
                runCatching { binder.linkToDeath({ answers += Answer(gone = true) }, 0) }.onFailure { answers += Answer(gone = true) }
            }

            override fun onServiceDisconnected(name: ComponentName) {
                answers += Answer(gone = true)
            }
        }
        private val bound = context.bindService(Intent(context, GdalService::class.java), connection, Context.BIND_AUTO_CREATE)
        private var pid = 0
        private var to: Messenger? = null

        // The next of [queue], looking now and then whether to stop; null when none comes in time.
        private fun <A : Any> next(queue: LinkedBlockingQueue<A>, seconds: Long = Long.MAX_VALUE): A? {
            var waited = 0L
            while (waited < seconds.coerceAtMost(Long.MAX_VALUE / 1000) * 1000) {
                LongWork.check()
                queue.poll(LOOK_EVERY_MS, TimeUnit.MILLISECONDS)?.let { return it }
                waited += LOOK_EVERY_MS
            }
            return null
        }

        fun run(args: Array<String>): String {
            LongWork.check()
            if (!bound) throw GdalGone()
            val service = to ?: (next(connected, START_SECONDS)?.let(::Messenger) ?: throw GdalGone()).also { to = it }
            val ask = Message.obtain(null, GdalService.RUN).apply {
                data = Bundle().apply { putStringArray(GdalService.ARGS, args) }
                replyTo = replies
            }
            try {
                service.send(ask)
            } catch (_: android.os.RemoteException) {
                throw GdalGone()
            }
            while (true) {
                val answer = next(answers) ?: throw GdalGone()
                when {
                    answer.gone -> throw GdalGone()
                    answer.pid != 0 -> pid = answer.pid
                    answer.said != null -> return answer.said.also { LongWork.check() }
                    else -> throw RuntimeException(answer.error)
                }
            }
        }

        override fun close() {
            runCatching { context.unbindService(connection) }
            // Unbound first, or Android starts it again.
            if (pid == 0) return
            Process.killProcess(pid)
            // Until it is gone, the next session could be given the one that is dying.
            runCatching { repeat(GONE_WITHIN) { if (answers.poll(LOOK_EVERY_MS, TimeUnit.MILLISECONDS)?.gone == true) return } }
        }
    }

    private companion object {
        const val LOOK_EVERY_MS = 100L
        const val START_SECONDS = 30L

        /** How many looks to wait for the process to be gone. */
        const val GONE_WITHIN = 20
    }
}

/** Where [GdalProcess] runs GDAL: a service in a process of its own (":gdal"), one run after another on a thread of its own. */
class GdalService : Service() {
    private val thread = HandlerThread("gdal").apply { start() }

    private val messenger = Messenger(
        Handler(thread.looper) { ask ->
            // Which process to end, before the work it may have to be ended in.
            runCatching { ask.replyTo?.send(Message.obtain(null, STARTED, Process.myPid(), 0)) }
            val answer = Bundle()
            try {
                NativeData.setup(applicationContext)
                answer.putString(SAID, GeoCrewNative.run(ask.data.getStringArray(ARGS) ?: emptyArray<String>()))
            } catch (e: Exception) {
                answer.putString(ERROR, e.message ?: e.toString())
            }
            runCatching { ask.replyTo?.send(Message.obtain(null, DONE).apply { data = answer }) }
            true
        },
    )

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    internal companion object {
        const val RUN = 1
        const val STARTED = 2
        const val DONE = 3
        const val ARGS = "args"
        const val SAID = "said"
        const val ERROR = "error"
    }
}
