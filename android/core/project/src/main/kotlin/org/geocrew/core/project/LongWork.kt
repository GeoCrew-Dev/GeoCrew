package org.geocrew.core.project

import java.util.concurrent.CancellationException

/**
 * One run of something slow that the user can stop, as an analysis tool's on
 * a large layer. The code doing it knows nothing of who watches: in its loops
 * it calls [check], or [at] where it can count, and before it makes the
 * change that is to happen whole or not at all, [last]. Those speak to the
 * run set as [current] on their thread, and do nothing where none is.
 *
 * [said] hears how far it is, on the working thread, a few times a second at
 * most: which one of how many it is at, counted from 1.
 */
open class LongWork(private val said: (at: Int, of: Int) -> Unit = { _, _ -> }) {
    /** What [check], [at] and [last] throw once the user has asked to stop. */
    class Stopped : CancellationException("stopped by the user")

    @Volatile private var asked = false
    @Volatile private var ending = false
    private var heard = 0L
    private var spoke = false

    /** Asks the run to stop at its next look. False when it is past stopping: it is putting away what it made, and will say so. */
    fun stop(): Boolean = synchronized(this) {
        if (!ending) asked = true
        !ending
    }

    /** Whether the run is to stop, looked at each time it asks. */
    protected open fun stopping(): Boolean = asked

    private fun look() {
        if (!ending && stopping()) throw Stopped()
    }

    private fun end() = synchronized(this) {
        look()
        ending = true
    }

    private fun say(at: Int, of: Int) {
        val now = System.nanoTime()
        if (spoke && now - heard < SAY_EVERY_NANOS) return
        spoke = true
        heard = now
        said(at, of)
    }

    companion object {
        /** The run whose code this thread is in; none for work nobody can stop. */
        val current = ThreadLocal<LongWork?>()

        private const val SAY_EVERY_NANOS = 150_000_000L

        /** Throws [Stopped] when the user has asked the run to stop. */
        fun check() {
            current.get()?.look()
        }

        /** As [check], at item [index] (from 0) of [size]. */
        fun at(index: Int, size: Int) {
            val run = current.get() ?: return
            run.look()
            run.say(index + 1, size)
        }

        /** As [check], for the last time: what comes after it is done to its end, and asking to stop does nothing any more. */
        fun last() {
            current.get()?.end()
        }
    }
}

/** What [change] makes of each, looking at each whether to stop. */
inline fun <T, R> List<T>.mapChecked(change: (T) -> R): List<R> = map { LongWork.check(); change(it) }

/** What [change] makes of each, its index with it, saying which of them it is at ([LongWork.at]). */
inline fun <T, R> List<T>.mapCounted(change: (Int, T) -> R): List<R> = mapIndexed { i, t -> LongWork.at(i, size); change(i, t) }
