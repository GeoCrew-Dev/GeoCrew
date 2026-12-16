package org.geocrew.core.ai

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// An action id as the model API's tool name: letters, digits, _ and - only, at most 64 of them.
class ToolNameTest {
    @Test
    fun aDotBecomesTwoUnderscores() {
        assertEquals("layer__create", Planner.toolName("layer.create"))
        assertEquals("analysis__elevation__profile", Planner.toolName("analysis.elevation.profile"))
        assertEquals("describe", Planner.toolName("describe"), "no dot, as it is")
        assertEquals("____", Planner.toolName(".."), "dots alone")
        assertEquals("x-y_z", Planner.toolName("x-y_z"), "a hyphen and an underscore stay")
    }

    @Test
    fun aLongIdIsCutAtSixtyFourAfterItsDotsAreReplaced() {
        // 30 letters, a dot, 40 letters: 30 + 2 + 40 = 72 characters as a tool name, cut to the first 64.
        val id = "a".repeat(30) + "." + "b".repeat(40)
        val name = Planner.toolName(id)
        assertEquals(64, name.length)
        assertEquals("a".repeat(30) + "__" + "b".repeat(32), name)
        // A dot that falls on the cut leaves one underscore of its two.
        assertEquals("c".repeat(63) + "_", Planner.toolName("c".repeat(63) + ".d"))
    }

    @Test
    fun everyNameIsOneTheApiTakes() {
        val ids = listOf("project.export", "sync.field.options", "layer.filter", "app.undo", "feature.add", "x." + "y".repeat(100))
        for (id in ids) assertTrue(Regex("[A-Za-z0-9_-]{1,64}").matches(Planner.toolName(id)), id)
    }
}
