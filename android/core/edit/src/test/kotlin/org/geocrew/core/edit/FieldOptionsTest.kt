package org.geocrew.core.edit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome

class FieldOptionsTest {
    private val rocks = listOf("花岗岩", "灰岩")

    @Test
    fun aFieldWithOptionsTakesOneOfThemOrNothing() {
        val rock = Field("岩性", FieldType.STRING, options = rocks)
        assertTrue(rock.accepts(JsonPrimitive("灰岩")))
        assertTrue(rock.accepts(JsonNull), "nothing")
        assertFalse(rock.accepts(JsonPrimitive("砂岩")))
        assertFalse(rock.accepts(JsonPrimitive(3)), "nor a number")
        assertTrue(Field("岩性", FieldType.STRING).accepts(JsonPrimitive("砂岩")), "with none, any text")
    }

    // Options set while the layer is being edited count from the next change on, as a range does; a value from before
    // stays until it is changed.
    @Test
    fun anEditKeepsToTheOptionsTheStoreHasNow() {
        val store = Changing(FakeStore())
        val buffer = EditBuffer(store, MemoryJournal())
        val a = buffer.add(point(0, 0), json("""{"rock": "砂岩"}""")).fid
        store.fields = FIELDS.map { if (it.name == "rock") it.copy(options = rocks) else it }
        val refused = assertFailsWith<IllegalArgumentException> { buffer.changeValues(a, json("""{"rock": "页岩"}""")) }
        assertEquals("field rock takes one of [花岗岩, 灰岩], not \"页岩\"", refused.message)
        assertFailsWith<IllegalArgumentException> { buffer.add(point(0, 0), json("""{"rock": "砂岩"}""")) }
        buffer.changeValues(a, json("""{"n": 3}"""))
        assertEquals(JsonPrimitive("砂岩"), buffer.feature(a)!!.properties["rock"])
        buffer.changeValues(a, json("""{"rock": "灰岩"}"""))
        buffer.changeValues(a, json("""{"rock": null}"""))
        assertEquals(JsonNull, buffer.feature(a)!!.properties["rock"])
    }

    // A value not among the other layer's options is dropped from a move, as one out of its range is.
    @Test
    fun aMoveDropsAValueNotAmongTheOptions() = runTest {
        val points = FakeStore()
        val rocksOnly = FakeStore(fields = listOf(Field("rock", FieldType.STRING, options = rocks), Field("dip", FieldType.REAL)))
        val stores = mapOf("points" to points, "rocks" to rocksOnly)
        val project = Editing(sharedScope = "project") { layer -> EditTarget(stores.getValue(layer), MemoryJournal(), "EPSG:4490") }
        val registry = ActionRegistry().apply { project.actions.forEach(::register) }
        suspend fun run(action: String, params: String) = registry.invoke(Caller.USER, action, json(params))
        run(Editing.START, """{"layer": "points"}""")
        run(Editing.START, """{"layer": "rocks"}""")
        val stored = points.put("granite")
        run(Editing.VALUES, """{"layer": "points", "fid": $stored, "values": {"dip": 30}}""")
        val moved = run(Editing.MOVE, """{"layer": "points", "fid": $stored, "to": "rocks"}""")
        val dropped = (moved as Outcome.Done).output.jsonObject.getValue("dropped").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("rock"), dropped)
        assertEquals(JsonPrimitive(30), project.buffer("rocks")!!.features().single().properties["dip"])
    }

    // A store whose fields can change, as a field's options can.
    private class Changing(inner: FakeStore) : LayerStore by inner {
        override var fields: List<Field> = inner.fields
    }

    // A field with a dropdown takes its options as written, an empty value, and nothing else: not a near miss, not a number, not a list.
    @Test
    fun aDropdownTakesItsOptionsExactlyAndAnEmptyValue() {
        val lithology = Field("岩性", FieldType.STRING, options = listOf("灰岩", "砂岩", ""))
        assertTrue(lithology.inOptions(JsonPrimitive("灰岩")))
        assertTrue(lithology.inOptions(JsonPrimitive("")), "an empty option is an option")
        assertTrue(lithology.inOptions(JsonNull))
        assertFalse(lithology.inOptions(JsonPrimitive("灰岩 ")), "a trailing space is another word")
        assertFalse(lithology.inOptions(JsonPrimitive("灰")))
        assertFalse(lithology.inOptions(JsonPrimitive(7)))
        assertFalse(lithology.inOptions(kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("灰岩")))))
        assertTrue(Field("备注", FieldType.STRING).inOptions(JsonPrimitive(3.5)), "no options, anything")
        assertFalse(Field("空", FieldType.STRING, options = emptyList()).inOptions(JsonPrimitive("灰岩")), "an empty list leaves nothing to pick")
    }
}
