package org.geocrew.android

import kotlin.test.Test
import kotlin.test.assertEquals

class PickListTest {
    // Each expected list is written out by hand from the rule: options in order, once each, the picked one marked;
    // "none" first when offered, else a clearing line last for a pick that is not required.

    @Test
    fun aRequiredPickMarksItsOptionAndCannotBeCleared() {
        assertEquals(
            listOf(PickEntry("岩性"), PickEntry("倾角", picked = true), PickEntry("点名")),
            pickEntries(listOf("岩性", "倾角", "点名"), "倾角", required = true),
        )
    }

    @Test
    fun aPickThatIsNotRequiredCanBeClearedOnceSomethingIsPicked() {
        assertEquals(listOf(PickEntry("a", picked = true), PickEntry("b"), PickEntry(null)), pickEntries(listOf("a", "b"), "a", required = false))
        assertEquals(listOf(PickEntry("a"), PickEntry("b")), pickEntries(listOf("a", "b"), "", required = false), "nothing picked: nothing to clear")
    }

    @Test
    fun noneComesFirstAndIsMarkedWhileNothingIsPicked() {
        assertEquals(listOf(PickEntry(null, picked = true), PickEntry("点名"), PickEntry("岩性")), pickEntries(listOf("点名", "岩性"), "", required = false, none = true))
        assertEquals(listOf(PickEntry(null), PickEntry("点名"), PickEntry("岩性", picked = true)), pickEntries(listOf("点名", "岩性"), "岩性", required = false, none = true))
    }

    @Test
    fun uglyLists() {
        // A field that was deleted since it was picked: marked nowhere, still clearable.
        assertEquals(listOf(PickEntry("a"), PickEntry(null)), pickEntries(listOf("a"), "删掉的字段", required = false))
        // The same name twice (two layers both called "钻孔"): one line, so one pick cannot mark two.
        assertEquals(listOf(PickEntry("钻孔", picked = true), PickEntry("断层")), pickEntries(listOf("钻孔", "断层", "钻孔"), "钻孔", required = true))
        // A field with an empty name is no pick: picking it would read as clearing.
        assertEquals(listOf(PickEntry(""), PickEntry("x")), pickEntries(listOf("", "x"), "", required = true))
        // Names that differ only by a trailing space or by case are different options.
        assertEquals(listOf(PickEntry("Rock"), PickEntry("Rock ", picked = true), PickEntry("rock")), pickEntries(listOf("Rock", "Rock ", "rock"), "Rock ", required = true))
        // Nothing to pick from: no lines at all, not even "none".
        assertEquals(emptyList(), pickEntries(emptyList(), "", required = false, none = true))
        assertEquals(emptyList(), pickEntries(emptyList(), "旧的", required = false))
    }

    @Test
    fun whatIsPickedIsTheOneOfThatNameAndNothingOnceItHasGone() {
        val layers = listOf("a1" to "野外点", "b2" to "钻孔", "c3" to " 钻孔")
        assertEquals("b2", layers.pickedBy("钻孔") { it.second }?.first)
        assertEquals("c3", layers.pickedBy(" 钻孔") { it.second }?.first, "a space before it makes it another")
        assertEquals(null, layers.pickedBy("") { it.second }, "ask each time")
        assertEquals(null, layers.pickedBy("删掉的") { it.second })
        assertEquals(null, emptyList<Pair<String, String>>().pickedBy("钻孔") { it.second })
    }
}
