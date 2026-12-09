package org.geocrew.core.action

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class ActionManualTest {
    private fun json(s: String): JsonObject = Json.parseToJsonElement(s).jsonObject

    private inner class Stub(id: String, stability: Stability, risk: Risk = Risk.EDIT, aliases: List<String> = emptyList()) : Action {
        override val spec = ActionSpec(
            id, "Name of $id", "Does what $id does", json("""{"type": "object", "properties": {"layer": {"type": "string"}}}"""), risk, stability,
            aliases = aliases, inputs = listOf("vector"), examples = listOf(json("""{"layer": "野外点"}""")),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = ActionResult.Done()
    }

    private val registry = ActionRegistry().apply {
        register(Stub("feature.add", Stability.STABLE))
        register(Stub("feature.delete", Stability.PREVIEW, Risk.DELETE, aliases = listOf("feature.remove")))
        register(Stub("layer.import", Stability.PREVIEW))
        register(Stub("chat.secret", Stability.INTERNAL))
    }

    @Test
    fun theOverviewListsTheGroupsAndTheCommonActions() {
        val manual = ActionManual(registry)
        val overview = manual.overview(common = listOf("feature.add", "chat.secret", "nothing.here"))
        assertTrue("- `feature` (2): add, delete" in overview, overview)
        assertTrue("- `app` (2): app.undo, app.redo" !in overview, "the registry's own undo and redo are in group app")
        assertTrue("- `app` (2): undo, redo" in overview, overview)
        assertTrue("- `feature.add` (edit): Name of feature.add. Does what feature.add does" in overview)
        assertFalse("chat" in overview, "an internal action is not the AI's to read")
        assertFalse("\"type\"" in overview, "no schema in the first layer")
    }

    @Test
    fun aGroupAndAnActionAreLoadedWhenAskedFor() {
        val manual = ActionManual(registry)
        val group = assertNotNull(manual.group("feature"))
        assertTrue("- `feature.delete` (delete): Name of feature.delete." in group, group)
        assertNull(manual.group("chat"))
        assertNull(manual.group("nothing"))

        val delete = assertNotNull(manual.action("feature.remove"), "found by its alias too")
        assertTrue(delete.startsWith("### `feature.delete`: Name of feature.delete"), delete)
        assertTrue("Risk: delete. Stability: preview." in delete)
        assertTrue("Also called: `feature.remove`." in delete)
        assertTrue("Reads: vector." in delete)
        assertTrue("\"layer\"" in delete && "{\"layer\":\"野外点\"}" in delete, "its schema and example")
        assertNull(manual.action("chat.secret"))
    }

    @Test
    fun theFullManualHasEveryOpenActionAndPluginsSeeOnlyStableOnes() {
        val full = ActionManual(registry).full()
        for (id in listOf("feature.add", "feature.delete", "layer.import", "app.undo")) assertTrue("### `$id`" in full, id)
        assertFalse("chat.secret" in full)

        val forPlugins = ActionManual(registry, Caller.PLUGIN)
        assertEquals(listOf("feature"), forPlugins.groups().keys.toList())
        assertNull(forPlugins.action("layer.import"))
        assertEquals("app", ActionManual.groupOf("undo"))
    }
}
