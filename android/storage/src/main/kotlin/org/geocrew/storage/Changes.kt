package org.geocrew.storage

import java.util.concurrent.atomic.AtomicLong
import org.geocrew.nativelib.VectorDataset

/**
 * Which layers of an open project's file [dataset] had their saved features
 * changed, so that whoever holds a layer's features knows whether to read
 * them again ([of]). A write is taken to have changed every layer unless it
 * says otherwise: SQLite counts the rows written on the file, and a count
 * that went up with nobody answering for it moves them all on. Those who
 * answer: a layer's store, for its own layer ([wrote], [begin] and [end]),
 * and [known], for writes that change no layer's features. So a write that
 * is forgotten here costs time, and never leaves an old layer on the map.
 *
 * Not thread-safe: used inside actions, which run one at a time.
 */
internal class Changes(private val from: () -> VectorDataset) {
    private val dataset: VectorDataset get() = from()

    // A file opened again counts from nothing, and its layers may have other names and fields: all of it is new.
    private val opening = OPENINGS.incrementAndGet()
    private val layers = HashMap<String, Long>()
    private var all = 0L
    private var depth = 0
    private var seen = written()

    /** What stands for the saved features of layer [id] as they are now: the same text again only while they are the same. */
    fun of(id: String): String {
        settle()
        return "$opening.$all.${layers[id] ?: 0}"
    }

    /** A feature of layer [id] was written. */
    fun wrote(id: String) {
        layers[id] = (layers[id] ?: 0) + 1
    }

    /** The file was opened again under the same project: what it counts starts anew, and what was read of it goes. */
    fun reopened() {
        all++
        seen = written()
    }

    /** Writes that are answered for begin; [end] follows whatever happens. Within others, these count as part of them. */
    fun begin() {
        if (depth == 0) settle()
        depth++
    }

    /** They ended; not [done], what was written is not answered for. */
    fun end(done: Boolean) {
        depth--
        if (depth == 0 && done) seen = written()
    }

    /** Runs [block], which changes no features but through a layer's store: GeoCrew's own tables, or a layer that is new. */
    inline fun <T> known(block: () -> T): T {
        begin()
        var done = false
        try {
            return block().also { done = true }
        } finally {
            end(done)
        }
    }

    // Rows written that nobody answered for: any layer's may be among them.
    private fun settle() {
        if (depth > 0) return
        val now = written()
        if (now != seen) all++
        seen = now
    }

    // How many rows were ever inserted, updated or deleted through this opening of the file.
    private fun written(): Long = rows(dataset, "SELECT total_changes() AS n").firstOrNull()?.get("n")?.toDoubleOrNull()?.toLong() ?: -1

    private companion object {
        val OPENINGS = AtomicLong()
    }
}
