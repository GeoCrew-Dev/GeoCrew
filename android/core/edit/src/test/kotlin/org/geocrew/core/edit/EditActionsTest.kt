package org.geocrew.core.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.edit.Editing.Companion.ADD
import org.geocrew.core.edit.Editing.Companion.ADD_SEVERAL
import org.geocrew.core.edit.Editing.Companion.DELETE
import org.geocrew.core.edit.Editing.Companion.DISCARD
import org.geocrew.core.edit.Editing.Companion.GEOMETRY
import org.geocrew.core.edit.Editing.Companion.SAVE
import org.geocrew.core.edit.Editing.Companion.START
import org.geocrew.core.edit.Editing.Companion.STOP
import org.geocrew.core.edit.Editing.Companion.VALUES

class EditActionsTest {
    private val stores = mapOf("points" to FakeStore(), "lines" to FakeStore())
    private val journals = stores.mapValues { MemoryJournal() }
    private val editing = Editing { layer -> EditTarget(stores.getValue(layer), journals.getValue(layer)) }
    private val registry = ActionRegistry().apply { editing.actions.forEach(::register) }

    private suspend fun run(action: String, params: String = """{"layer": "points"}""") = registry.invoke(Caller.USER, action, json(params))

    private suspend fun undo(layer: String = "points") = registry.invoke(Caller.USER, ActionRegistry.UNDO, json("""{"scope": "${Editing.scope(layer)}"}"""))

    private suspend fun redo(layer: String = "points") = registry.invoke(Caller.USER, ActionRegistry.REDO, json("""{"scope": "${Editing.scope(layer)}"}"""))

    private fun output(o: Outcome): JsonObject = (o as Outcome.Done).output.jsonObject

    @Test
    fun editThenSaveTheQgisWay() = runTest {
        val a = stores.getValue("points").put("a")
        assertEquals(Outcome.Failed("not-editing", "layer points is not being edited"), run(ADD, """{"layer": "points"}"""))
        assertEquals("nothing", (output(run(START))["recovered"] as JsonPrimitive).content)
        assertIs<Outcome.Failed>(run(START), "already being edited")

        val added = output(run(ADD, """{"layer": "points", "geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {"rock": "new"}}"""))
        assertEquals(JsonPrimitive(-1), added["fid"])
        assertIs<Outcome.Done>(run(VALUES, """{"layer": "points", "fid": $a, "values": {"rock": "a2"}}"""))
        assertIs<Outcome.Done>(run(GEOMETRY, """{"layer": "points", "fid": $a, "geometry": null}"""))
        assertEquals(1, stores.getValue("points").rows.size, "nothing written before saving")
        assertEquals(Outcome.Failed("unsaved", "save or discard the edits first"), run(STOP))

        val saved = output(run(SAVE))
        assertEquals(json("""{"-1": 2}"""), saved["fids"])
        assertNull(stores.getValue("points").rows.getValue(a).geometry)
        assertFalse(registry.canUndo(Editing.scope("points")), "saving ends the layer's undo history")
        assertIs<Outcome.Done>(run(STOP))
        assertNull(editing.buffer("points"))
    }

    @Test
    fun severalAreAddedInOneStepOrNotAtAll() = runTest {
        run(START)
        run(ADD, """{"layer": "points", "properties": {"rock": "before"}}""")
        fun rocks() = editing.buffer("points")!!.features().map { (it.properties["rock"] as JsonPrimitive).content }
        val added = output(run(ADD_SEVERAL, """{"layer": "points", "features": [{"geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {"rock": "a"}}, {"geometry": null, "properties": {"rock": "b"}}]}"""))
        assertEquals("[-2,-3]", added["fids"].toString())
        assertEquals(listOf("before", "a", "b"), rocks())
        assertIs<Outcome.Done>(undo())
        assertEquals(listOf("before"), rocks())
        assertIs<Outcome.Done>(redo())
        assertEquals(listOf("before", "a", "b"), rocks())
        // The second has a field the layer lacks: the first does not stay behind.
        assertIs<Outcome.Failed>(run(ADD_SEVERAL, """{"layer": "points", "features": [{"properties": {"rock": "c"}}, {"properties": {"moon": 1}}]}"""))
        assertEquals(listOf("before", "a", "b"), rocks())
        // Nothing asked for is nothing to undo.
        run(ADD_SEVERAL, """{"layer": "points", "features": []}""")
        undo()
        assertEquals(listOf("before"), rocks())
    }

    @Test
    fun undoAndRedoStayWithTheirLayer() = runTest {
        run(START)
        run(START, """{"layer": "lines"}""")
        run(ADD, """{"layer": "points", "properties": {"rock": "p1"}}""")
        run(ADD, """{"layer": "lines", "properties": {"rock": "l1"}}""")
        run(ADD, """{"layer": "points", "properties": {"rock": "p2"}}""")
        assertIs<Outcome.Done>(undo("points"))
        assertEquals(listOf("p1"), editing.buffer("points")!!.features().map { (it.properties["rock"] as JsonPrimitive).content })
        assertEquals(1, editing.buffer("lines")!!.features().size, "the other layer is untouched")
        assertIs<Outcome.Done>(redo("points"))
        assertEquals(2, editing.buffer("points")!!.features().size)
        assertIs<Outcome.Done>(run(DISCARD))
        assertFalse(editing.buffer("points")!!.isModified)
        assertIs<Outcome.Failed>(undo("points"), "discarding ends the history too")
        assertTrue(registry.canUndo(Editing.scope("lines")))
    }

    // A project keeps one undo history for all its layers, and saves them all at once.
    @Test
    fun oneHistoryAndOneSaveForAProject() = runTest {
        val project = Editing(sharedScope = "project") { layer -> EditTarget(stores.getValue(layer), journals.getValue(layer)) }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        run(Editing.START, """{"layer": "points"}""")
        run(Editing.ADD, """{"layer": "points", "properties": {"rock": "p1"}}""")
        run(Editing.START, """{"layer": "lines"}""")
        run(Editing.ADD, """{"layer": "lines", "properties": {"rock": "l1"}}""")
        assertTrue(registry.canUndo("project"), "starting the second layer kept the first one's history")
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.UNDO, json("""{"scope": "project"}""")))
        assertEquals(0, project.buffer("lines")!!.features().size, "the latest edit, on lines, went first")
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.UNDO, json("""{"scope": "project"}""")))
        assertEquals(0, project.buffer("points")!!.features().size)
        registry.invoke(Caller.USER, ActionRegistry.REDO, json("""{"scope": "project"}"""))
        registry.invoke(Caller.USER, ActionRegistry.REDO, json("""{"scope": "project"}"""))

        val saved = output(run(Editing.SAVE_ALL, "{}"))
        assertEquals(setOf("points", "lines"), saved.keys)
        assertEquals(1, stores.getValue("points").rows.size)
        assertEquals(1, stores.getValue("lines").rows.size)
        assertFalse(registry.canUndo("project"), "saving ends the project's history")

        run(Editing.ADD, """{"layer": "points", "properties": {"rock": "p2"}}""")
        assertIs<Outcome.Done>(run(Editing.DISCARD_ALL, "{}"))
        assertFalse(project.isModified("points"))
        assertFalse(registry.canUndo("project"))
    }

    // The layer's file may have changed since its buffer was let go.
    @Test
    fun anUndoNeverReachesABufferLetGo() = runTest {
        val project = Editing(sharedScope = "project") { layer -> EditTarget(stores.getValue(layer), journals.getValue(layer)) }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        run(Editing.START, """{"layer": "points"}""")
        run(Editing.ADD, """{"layer": "points", "properties": {"rock": "p1"}}""")
        run(ActionRegistry.UNDO, """{"scope": "project"}""")
        assertTrue(project.release("points"), "nothing unsaved")
        assertIs<Outcome.Failed>(run(ActionRegistry.REDO, """{"scope": "project"}"""))
        assertFalse(registry.canRedo("project"), "the redo dropped out")
        run(Editing.START, """{"layer": "points"}""")
        assertEquals(0, project.buffer("points")!!.features().size)
    }

    // The QGIS way of cut and paste: fields of the same name carry their values.
    @Test
    fun aFeatureMovesToAnotherLayerInOneStep() = runTest {
        val springs = FakeStore(fields = listOf(Field("rock", FieldType.STRING), Field("flow", FieldType.REAL)))
        val all = stores + ("springs" to springs)
        val project = Editing(sharedScope = "project") { layer -> EditTarget(all.getValue(layer), MemoryJournal(), "EPSG:4490") }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        run(START, """{"layer": "points"}""")
        run(START, """{"layer": "springs"}""")
        val stored = stores.getValue("points").put("granite")
        run(VALUES, """{"layer": "points", "fid": $stored, "values": {"dip": 35}}""")

        val moved = output(run(Editing.MOVE, """{"layer": "points", "fid": $stored, "to": "springs"}"""))
        assertEquals(listOf("dip"), moved.getValue("dropped").jsonArray.map { it.jsonPrimitive.content }, "springs has no dip")
        assertEquals(0, project.buffer("points")!!.features().size)
        val copy = project.buffer("springs")!!.features().single()
        assertEquals(JsonPrimitive("granite"), copy.properties["rock"])
        assertEquals(point(0, 0), copy.geometry)

        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.UNDO, json("""{"scope": "project"}""")))
        assertEquals(1, project.buffer("points")!!.features().size, "one undo takes back both halves")
        assertEquals(0, project.buffer("springs")!!.features().size)
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.REDO, json("""{"scope": "project"}""")))
        assertEquals(1, project.buffer("springs")!!.features().size)

        assertEquals("same-layer", (run(Editing.MOVE, """{"layer": "springs", "fid": -1, "to": "springs"}""") as Outcome.Failed).code)
        assertEquals("not-editing", (run(Editing.MOVE, """{"layer": "springs", "fid": -1, "to": "lines"}""") as Outcome.Failed).code)
    }

    @Test
    fun movingNeedsTheSameCoordinateSystem() = runTest {
        val crs = mapOf("points" to "EPSG:4490", "lines" to "EPSG:4549")
        val project = Editing(sharedScope = "project") { layer -> EditTarget(stores.getValue(layer), journals.getValue(layer), crs.getValue(layer)) }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        run(START, """{"layer": "points"}""")
        run(START, """{"layer": "lines"}""")
        // A feature with a place: one without moves in any case, there being nothing to put into the other CRS.
        run(ADD, """{"layer": "points", "geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {"rock": "p1"}}""")
        assertEquals("crs", (run(Editing.MOVE, """{"layer": "points", "fid": -1, "to": "lines"}""") as Outcome.Failed).code)
        assertEquals(1, project.buffer("points")!!.features().size, "nothing moved")
    }

    // With a way to put positions into another CRS, a feature moves between layers of different CRSs (backlog).
    @Test
    fun movingPutsThePositionIntoTheOtherCoordinateSystem() = runTest {
        val crs = mapOf("points" to "EPSG:4490", "lines" to "EPSG:4549")
        // A stand-in for PROJ: x and y times ten; nothing for a point at 9,9.
        val reproject = { g: JsonObject, from: String, to: String ->
            assertEquals("EPSG:4490" to "EPSG:4549", from to to)
            val c = g.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
            if (c == listOf(9.0, 9.0)) null else json("""{"type": "Point", "coordinates": [${c[0] * 10}, ${c[1] * 10}]}""")
        }
        val project = Editing(sharedScope = "project", reproject = reproject) { layer ->
            EditTarget(stores.getValue(layer), journals.getValue(layer), crs.getValue(layer))
        }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        run(START, """{"layer": "points"}""")
        run(START, """{"layer": "lines"}""")
        run(ADD, """{"layer": "points", "geometry": {"type": "Point", "coordinates": [1, 2]}, "properties": {"rock": "p1"}}""")
        assertIs<Outcome.Done>(run(Editing.MOVE, """{"layer": "points", "fid": -1, "to": "lines"}"""))
        assertEquals(json("""{"type": "Point", "coordinates": [10.0, 20.0]}"""), project.buffer("lines")!!.features().single().geometry)
        run(ADD, """{"layer": "points", "geometry": {"type": "Point", "coordinates": [9, 9]}, "properties": {"rock": "p2"}}""")
        assertEquals("crs", (run(Editing.MOVE, """{"layer": "points", "fid": -2, "to": "lines"}""") as Outcome.Failed).code, "a position PROJ cannot put")
        assertEquals(1, project.buffer("points")!!.features().size)
    }

    // The rows picked in the attribute table go in one step: one undo brings them all back, and one that cannot go stops all.
    @Test
    fun severalFeaturesAreDeletedInOneStep() = runTest {
        val store = stores.getValue("points")
        val a = store.put("a")
        val b = store.put("b")
        val c = store.put("c")
        run(START)
        run(ADD, """{"layer": "points", "properties": {"rock": "new"}}""")
        val deleted = output(run(DELETE, """{"layer": "points", "fids": [$a, -1, $b]}"""))
        assertEquals(listOf(a, -1L, b), deleted.getValue("fids").jsonArray.map { it.jsonPrimitive.content.toLong() })
        assertEquals(listOf("c"), rocks("points"), "the one not picked stays")

        assertIs<Outcome.Done>(undo())
        assertEquals(listOf("a", "b", "c", "new"), rocks("points").sorted(), "one undo brings back all three")
        assertIs<Outcome.Done>(redo())
        assertEquals(listOf("c"), rocks("points"))
        assertIs<Outcome.Done>(undo())

        // A feature that is not there: none of them goes.
        assertIs<Outcome.Failed>(run(DELETE, """{"layer": "points", "fids": [$c, 99]}"""))
        assertEquals(4, rocks("points").size, "c is still there")
        assertEquals(Editing.FIDS, (run(DELETE, """{"layer": "points", "fid": $c, "fids": [$c]}""") as Outcome.Failed).code)
        assertEquals(Editing.FIDS, (run(DELETE, """{"layer": "points", "fids": []}""") as Outcome.Failed).code)
        assertEquals(Editing.FIDS, (run(DELETE, """{"layer": "points"}""") as Outcome.Failed).code)

        // One fid alone still works as before.
        assertEquals(JsonPrimitive(c), output(run(DELETE, """{"layer": "points", "fid": $c}"""))["fid"])
        assertEquals(3, store.rows.size, "nothing written before saving")
    }

    @Test
    fun severalFeaturesMoveInOneStep() = runTest {
        val crs = mapOf("points" to "EPSG:4490", "lines" to "EPSG:4549")
        // A stand-in for PROJ that cannot put a point at x 9.
        val reproject = { g: JsonObject, _: String, _: String ->
            val c = g.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
            if (c[0] == 9.0) null else json("""{"type": "Point", "coordinates": [${c[0] * 10}, ${c[1] * 10}]}""")
        }
        val project = Editing(sharedScope = "project", reproject = reproject) { layer ->
            EditTarget(stores.getValue(layer), journals.getValue(layer), crs.getValue(layer))
        }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        val points = stores.getValue("points")
        val a = points.put("a", 1)
        val b = points.put("b", 9)
        val c = points.put("c", 2)
        run(START, """{"layer": "points"}""")
        run(START, """{"layer": "lines"}""")

        assertEquals("crs", (run(Editing.MOVE, """{"layer": "points", "fids": [$a, $b], "to": "lines"}""") as Outcome.Failed).code)
        assertEquals(3, project.buffer("points")!!.features().size, "a went back when b could not move")
        assertEquals(0, project.buffer("lines")!!.features().size)
        assertFalse(registry.canUndo("project"), "nothing to undo")

        val moved = output(run(Editing.MOVE, """{"layer": "points", "fids": [$a, $c], "to": "lines"}"""))
        assertEquals(2, moved.getValue("fids").jsonArray.size)
        assertEquals(listOf("b"), project.buffer("points")!!.features().map { (it.properties["rock"] as JsonPrimitive).content })
        assertEquals(2, project.buffer("lines")!!.features().size)

        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.UNDO, json("""{"scope": "project"}""")))
        assertEquals(3, project.buffer("points")!!.features().size, "one undo takes back both moves")
        assertEquals(0, project.buffer("lines")!!.features().size)
        assertFalse(registry.canUndo("project"))
        assertIs<Outcome.Done>(registry.invoke(Caller.USER, ActionRegistry.REDO, json("""{"scope": "project"}""")))
        assertEquals(2, project.buffer("lines")!!.features().size)
    }

    // The QGIS way of copy and paste: the features stay where they are, too.
    @Test
    fun severalFeaturesAreCopiedInOneStep() = runTest {
        val crs = mapOf("points" to "EPSG:4490", "lines" to "EPSG:4549")
        // A stand-in for PROJ that cannot put a point at x 9.
        val reproject = { g: JsonObject, _: String, _: String ->
            val c = g.getValue("coordinates").jsonArray.map { it.jsonPrimitive.double }
            if (c[0] == 9.0) null else json("""{"type": "Point", "coordinates": [${c[0] * 10}, ${c[1] * 10}]}""")
        }
        // Whose features may not leave their layer: a teammate's, the first.
        var kept = emptySet<Long>()
        val project = Editing(sharedScope = "project", reproject = reproject) { layer ->
            EditTarget(stores.getValue(layer), journals.getValue(layer), crs.getValue(layer), mayCopy = { fids -> fids.none { it in kept } })
        }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        fun rocks(layer: String) = project.buffer(layer)!!.features().map { (it.properties["rock"] as JsonPrimitive).content }
        val points = stores.getValue("points")
        val a = points.put("a", 1)
        val b = points.put("b", 9)
        val c = points.put("c", 2)
        run(START, """{"layer": "points"}""")
        run(START, """{"layer": "lines"}""")
        run(VALUES, """{"layer": "points", "fid": $a, "values": {"rock": "a, changed"}}""")

        assertEquals("crs", (run(Editing.COPY, """{"layer": "points", "fids": [$a, $b], "to": "lines"}""") as Outcome.Failed).code)
        assertEquals(emptyList(), rocks("lines"), "a went again when b could not be copied")
        kept = setOf(c)
        assertEquals(Editing.NOT_COPIED, (run(Editing.COPY, """{"layer": "points", "fids": [$a, $c], "to": "lines"}""") as Outcome.Failed).code)
        assertEquals(emptyList(), rocks("lines"), "not one of them")
        kept = emptySet()
        assertEquals("same-layer", (run(Editing.COPY, """{"layer": "points", "fid": $a, "to": "points"}""") as Outcome.Failed).code)

        val copied = output(run(Editing.COPY, """{"layer": "points", "fids": [$a, $c], "to": "lines"}"""))
        assertEquals(2, copied.getValue("fids").jsonArray.size)
        assertEquals(listOf("a, changed", "c"), rocks("lines"), "as they are now, unsaved changes too")
        assertEquals(listOf("a, changed", "b", "c"), rocks("points"), "and they are still there")
        assertEquals(json("""{"type": "Point", "coordinates": [10.0, 0.0]}"""), project.buffer("lines")!!.features().first().geometry, "put into the other CRS")

        // A copy is a feature of its own: changing it leaves the one it was made from alone.
        val copy = copied.getValue("fids").jsonArray.first().jsonPrimitive.content
        run(VALUES, """{"layer": "lines", "fid": $copy, "values": {"rock": "other"}}""")
        assertEquals("a, changed", rocks("points").first())
        run(ActionRegistry.UNDO, """{"scope": "project"}""")

        assertIs<Outcome.Done>(run(ActionRegistry.UNDO, """{"scope": "project"}"""))
        assertEquals(emptyList(), rocks("lines"), "one undo takes back both copies")
        assertEquals(listOf("a, changed", "b", "c"), rocks("points"), "and only them")
        assertIs<Outcome.Done>(run(ActionRegistry.REDO, """{"scope": "project"}"""))
        assertEquals(listOf("a, changed", "c"), rocks("lines"))
        assertIs<Outcome.Done>(run(Editing.SAVE_ALL, "{}"))
        assertEquals(3, points.rows.size)
        assertEquals(2, stores.getValue("lines").rows.size)
    }

    private fun rocks(layer: String) = editing.buffer(layer)!!.features().map { (it.properties["rock"] as JsonPrimitive).content }

    @Test
    fun startingBringsBackEditsFromBeforeACrash() = runTest {
        run(START)
        run(ADD, """{"layer": "points", "properties": {"rock": "kept"}}""")
        // The app is killed; a new registry and a new Editing find the journal.
        val again = Editing { layer -> EditTarget(stores.getValue(layer), journals.getValue(layer)) }
        val registry2 = ActionRegistry().apply { again.actions.forEach(::register) }
        val started = registry2.invoke(Caller.USER, START, json("""{"layer": "points"}"""))
        assertEquals("restored", (output(started)["recovered"] as JsonPrimitive).content)
        assertEquals(1, again.buffer("points")!!.features().size)
    }

    @Test
    fun examplesFitTheirParameters() {
        for (action in editing.actions) {
            assertTrue(action.spec.examples.isNotEmpty(), action.spec.id)
            for (example in action.spec.examples) assertNull(org.geocrew.core.action.Schema.check(action.spec.params, example), action.spec.id)
        }
    }

    @Test
    fun badEditsFailWithoutHarm() = runTest {
        val a = stores.getValue("points").put("a")
        run(START)
        assertIs<Outcome.Failed>(run(VALUES, """{"layer": "points", "fid": $a, "values": {"dip": "steep"}}"""))
        assertIs<Outcome.Failed>(run(GEOMETRY, """{"layer": "points", "fid": 99, "geometry": null}"""))
        assertIs<Outcome.Failed>(run(GEOMETRY, """{"layer": "points", "fid": $a, "geometry": "here"}"""))
        // With fid and fids both optional, saying neither is a refusal by the action rather than by the schema.
        assertIs<Outcome.Failed>(run(DELETE, """{"layer": "points"}"""))
        assertFalse(editing.buffer("points")!!.isModified)
        assertFalse(registry.canUndo(Editing.scope("points")))
        assertIs<Outcome.Done>(run(DELETE, """{"layer": "points", "fid": $a}"""))
        assertTrue(registry.canUndo(Editing.scope("points")))
    }

    @Test
    fun aDeletionOfSeveralCutShortByTheJournalLeavesAllOfThem() = runTest {
        val store = FakeStore()
        val (a, b) = store.put("a") to store.put("b")
        val kept = MemoryJournal()
        var left = Int.MAX_VALUE
        var why: Throwable = java.io.IOException("no space left")
        // The second line cannot be written, as with no space left; later ones can.
        val journal = object : Journal by kept {
            override fun append(entry: JournalEntry) {
                if (--left == 0) throw why
                kept.append(entry)
            }
        }
        val registry = ActionRegistry().apply { Editing { EditTarget(store, journal) }.actions.forEach(::register) }
        registry.invoke(Caller.USER, Editing.START, json("""{"layer": "points"}"""))
        left = 2
        assertIs<Outcome.Failed>(registry.invoke(Caller.USER, Editing.DELETE, json("""{"layer": "points", "fids": [$a, $b]}""")))
        fun restarted() = EditBuffer(store, MemoryJournal().apply { rewrite(kept.entries()) }).apply { recover() }
        assertEquals(2, restarted().features().size, "neither is gone")
        assertFalse(registry.canUndo(Editing.scope("points")))
        // Nor when it is memory that runs out half way.
        left = 2
        why = OutOfMemoryError("full")
        val failed = registry.invoke(Caller.USER, Editing.DELETE, json("""{"layer": "points", "fids": [$a, $b]}"""))
        assertEquals(ActionRegistry.OUT_OF_MEMORY, assertIs<Outcome.Failed>(failed).code)
        assertEquals(2, restarted().features().size)
    }
}
