package org.geocrew.core.edit

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

class ScopeAndClearTest {
    // Never opened: scopeOf only names the history, it reads no layer.
    private val none: (String) -> EditTarget = { error("no layer is opened for its scope") }

    @Test
    fun eachLayerHasItsOwnHistoryUnlessTheProjectSharesOne() {
        val apart = Editing(open = none)
        assertEquals("layer:野外点", apart.scopeOf("野外点"))
        assertEquals("layer:", apart.scopeOf(""), "even a layer with no name")
        // Names that look alike are still two histories: a space, another case, a colon.
        val names = listOf("points", "points ", "Points", "a:b", "layer:a")
        assertEquals(names.size, names.map(apart::scopeOf).toSet().size)
        assertNotEquals(apart.scopeOf("a:b"), apart.scopeOf("layer:a"))
        val shared = Editing(sharedScope = "project", open = none)
        assertEquals(setOf("project"), (names + "野外点").map(shared::scopeOf).toSet(), "one history for every layer of a project")
    }

    @Test
    fun clearingAJournalLeavesTheFilesBesideIt() {
        val dir: File = Files.createTempDirectory("journals").toFile().apply { deleteOnExit() }
        val mine = FileJournal(File(dir, "points.jsonl"))
        val other = FileJournal(File(dir, "lines.jsonl"))
        val edit = JournalEntry.Set(-1, Slot(added = Feature(-1, properties = JsonObject(emptyMap()))))
        mine.append(edit)
        other.append(edit)
        File(dir, "points.jsonl.bak").writeText("someone's copy")
        mine.clear()
        assertEquals(emptyList(), mine.entries())
        assertFalse(mine.holdsEdits())
        assertEquals(listOf(edit), other.entries(), "another layer's journal is not touched")
        assertEquals("someone's copy", File(dir, "points.jsonl.bak").readText())
        mine.clear() // nothing left to clear: no error
        mine.append(edit) // and it takes edits again
        assertEquals(listOf(edit), mine.entries())
        assertTrue(mine.holdsEdits())
        val memory = MemoryJournal().apply { append(edit); append(JournalEntry.Saving(3)) }
        memory.clear()
        assertEquals(emptyList(), memory.entries())
    }
}
