package org.geocrew.core.action

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

// Finding an action by name, in the registry and in a caller's manual (ADR 0010: a renamed action keeps its old id as an alias).
class ActionFindTest {
    private class Stub(id: String, stability: Stability, risk: Risk = Risk.EDIT, aliases: List<String> = emptyList()) : Action {
        override val spec = ActionSpec(id, "Name of $id", "Does what $id does", Json.parseToJsonElement("""{"type": "object"}""").jsonObject, risk, stability, aliases)

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = ActionResult.Done()
    }

    private val registry = ActionRegistry().apply {
        register(Stub("feature.add", Stability.STABLE))
        register(Stub("feature.delete", Stability.PREVIEW, Risk.DELETE, aliases = listOf("feature.remove", "要素.删除")))
        register(Stub("chat.secret", Stability.INTERNAL, aliases = listOf("chat.hidden")))
    }

    @Test
    fun theRegistryFindsAnActionByItsIdOrAnyAlias() {
        assertEquals("feature.add", registry.find("feature.add")?.spec?.id)
        assertEquals("feature.delete", registry.find("feature.remove")?.spec?.id)
        assertEquals("feature.delete", registry.find("要素.删除")?.spec?.id, "an alias in Chinese")
        assertEquals("chat.secret", registry.find("chat.hidden")?.spec?.id, "the registry itself hides nothing")
        // Names are matched exactly: no other case, no spaces round them, no part of one, nothing blank.
        for (name in listOf("Feature.Add", " feature.add", "feature.add ", "feature", "add", "", " ", "feature.add.x")) {
            assertNull(registry.find(name), "\"$name\"")
        }
    }

    @Test
    fun aManualFindsOnlyWhatItsCallerMayRun() {
        val ai = ActionManual(registry)
        assertEquals("feature.delete", ai.find("feature.remove")?.id)
        assertEquals("feature.add", ai.find("feature.add")?.id)
        assertNull(ai.find("chat.secret"), "an internal action is not the AI's")
        assertNull(ai.find("chat.hidden"), "nor is it by an alias")
        assertNull(ai.find("FEATURE.ADD"))
        val plugin = ActionManual(registry, Caller.PLUGIN)
        assertNull(plugin.find("feature.remove"), "a preview action is not open to plugins")
        assertEquals("feature.add", plugin.find("feature.add")?.id)
        assertEquals("chat.secret", ActionManual(registry, Caller.USER).find("chat.hidden")?.id, "the user's own screens use every action")
        assertNull(ActionManual(emptyList<ActionSpec>()).find("feature.add"), "a manual of nothing")
    }

    @Test
    fun eachRiskHasALowerCaseWord() {
        // Written out by hand: the manual's words are the protocol's (actions.md), so a renamed constant shows here.
        assertEquals(
            listOf("view", "edit", "bulk", "delete", "send", "settings"),
            Risk.entries.map(ActionManual::riskWord),
        )
    }
}
