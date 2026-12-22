package org.geocrew.core.edit

/**
 * Runs [block] between [begin] and [commit], and gives what it gives. Whatever
 * stops it, running out of memory as much as a refused value, is rolled back
 * first and then thrown on as it was: a transaction left open would fail every
 * step after it. A [rollback] that fails too does not hide why it was needed.
 */
fun <T> transaction(begin: () -> Unit, commit: () -> Unit, rollback: () -> Unit, block: () -> T): T {
    begin()
    try {
        return block().also { commit() }
    } catch (e: Throwable) {
        try {
            rollback()
        } catch (f: Throwable) {
            if (f !== e) runCatching { e.addSuppressed(f) }
        }
        throw e
    }
}

/** [block] in one transaction of this store: all of it is written, or, whatever stops it, none. */
fun <T> LayerStore.transaction(block: () -> T): T = transaction(this::begin, this::commit, this::rollback, block)
