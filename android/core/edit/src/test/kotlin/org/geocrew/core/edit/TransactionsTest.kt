package org.geocrew.core.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlinx.serialization.json.JsonPrimitive

class TransactionsTest {
    private val steps = mutableListOf<String>()

    private fun <T> run(commit: () -> Unit = {}, rollback: () -> Unit = {}, block: () -> T): T =
        transaction({ steps += "begin" }, { steps += "commit"; commit() }, { steps += "rollback"; rollback() }, block)

    @Test
    fun whatStopsItIsRolledBackAndThrownOnAsItWas() {
        assertEquals(7, run { 7 })
        assertEquals(listOf("begin", "commit"), steps)
        // An Error as much as an Exception: running out of memory is one.
        for (e in listOf(OutOfMemoryError("full"), StackOverflowError(), IllegalStateException("refused"))) {
            steps.clear()
            assertSame(e, assertFailsWith<Throwable> { run { throw e } })
            assertEquals(listOf("begin", "rollback"), steps, "$e")
        }
        steps.clear()
        assertEquals("disk full", assertFailsWith<IllegalStateException> { run(commit = { error("disk full") }) { } }.message)
        assertEquals(listOf("begin", "commit", "rollback"), steps, "a commit that fails")
    }

    @Test
    fun aRollbackThatFailsTooHidesNothing() {
        val first = OutOfMemoryError("full")
        assertSame(first, assertFailsWith<Throwable> { run(rollback = { error("no transaction") }) { throw first } })
        // The same one twice, as memory that ran out once and is still out.
        assertSame(first, assertFailsWith<Throwable> { run(rollback = { throw first }) { throw first } })
    }

    @Test
    fun aSaveThatRunsOutOfMemoryWritesNothingAndKeepsEveryEdit() {
        for (step in listOf("update", "delete", "add", "saved", "commit")) {
            val store = FakeStore()
            val journal = MemoryJournal()
            val buffer = EditBuffer(store, journal)
            val a = store.put("a")
            val b = store.put("b")
            buffer.changeValues(a, json("""{"rock": "a2"}"""))
            buffer.delete(b)
            buffer.add(point(1, 1), json("""{"rock": "c"}"""))
            val view = buffer.features()
            val before = store.rows.toMap()
            store.failOn = step
            store.failure = { OutOfMemoryError(it) }
            assertFailsWith<OutOfMemoryError>(step) { buffer.save() }
            assertEquals(before, store.rows.toMap(), "$step: rolled back")
            assertEquals(view, buffer.features(), "$step: the edits stay")
            assertEquals(JournalEntry.Failed, journal.entries().last(), "$step: a recovery sees the save failed")
            // The next save goes through: no transaction was left open.
            store.failOn = null
            buffer.save()
            assertEquals(listOf("a2", "c"), store.rows.values.map { (it.properties["rock"] as JsonPrimitive).content }, step)
            assertFalse(buffer.isModified)
        }
    }

    @Test
    fun withoutTransactionsWhatWasWrittenLeavesTheBufferAfterAnErrorToo() {
        val store = FakeStore(Capabilities(add = true, update = true, delete = true, transactions = false))
        val buffer = EditBuffer(store, MemoryJournal())
        val a = store.put("a")
        buffer.changeValues(a, json("""{"rock": "a2"}"""))
        buffer.add(point(1, 1), json("""{"rock": "c"}"""))
        store.failOn = "add"
        store.failure = { OutOfMemoryError(it) }
        assertFailsWith<OutOfMemoryError> { buffer.save() }
        store.rows[a] = store.rows.getValue(a).copy(geometry = null)
        store.failOn = null
        store.writes.clear()
        buffer.save()
        assertEquals(listOf("add"), store.writes, "the change was written the first time, and is not again")
    }
}
