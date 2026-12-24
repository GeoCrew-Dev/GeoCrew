package org.geocrew.core.ai.tools

import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Outcome
import org.geocrew.core.action.Risk

class ToolActionsTest {
    // A Thursday morning in the field.
    private val tools = ToolActions { ZonedDateTime.parse("2026-12-24T08:30:15.5+08:00[Asia/Shanghai]") }
    private val registry = ActionRegistry().apply { tools.actions.forEach(::register) }

    private fun ask(action: String, params: String): Outcome = runBlocking { registry.invoke(Caller.AI, action, Json.parseToJsonElement(params).jsonObject) }

    private fun answer(action: String, params: String, key: String): String =
        (assertIs<Outcome.Done>(ask(action, params), params).output as JsonObject).getValue(key).jsonPrimitive.content

    @Test
    fun theirOwnExamplesWork() {
        for (a in tools.actions) {
            assertEquals(Risk.VIEW, a.spec.risk)
            for (e in a.spec.examples) assertIs<Outcome.Done>(ask(a.spec.id, e.toString()), a.spec.id)
        }
        assertEquals("1666.66666667", answer(ToolActions.CONVERT, """{"value": "2.5", "from": "亩", "to": "m²"}""", "result"))
    }

    // Counted on a calendar.
    @Test
    fun countsDays() {
        assertEquals("2026-12-24T08:30:15", answer(ToolActions.DATE, "{}", "at"))
        assertEquals("Thursday", answer(ToolActions.DATE, "{}", "weekday"))
        assertEquals("2027-02-07T00:00", answer(ToolActions.DATE, """{"from": "2026-12-24", "days": 45}""", "at"))
        assertEquals("2028-02-29T00:00", answer(ToolActions.DATE, """{"from": "2028-01-31", "months": 1}""", "at"))
        assertEquals("2026-12-23T22:30:15", answer(ToolActions.DATE, """{"hours": -10}""", "at"))
        // By the calendar tomorrow is a day away, though it is 15.5 hours to its midnight.
        assertEquals("1", answer(ToolActions.DATE, """{"until": "2026-12-25"}""", "days"))
        assertEquals("90", answer(ToolActions.DATE, """{"from": "08:00", "until": "09:30"}""", "minutes"))
        assertEquals("-7", answer(ToolActions.DATE, """{"from": "2026-12-24", "until": "2026-12-17"}""", "days"))
    }

    @Test
    fun saysWhatIsWrong() {
        for ((action, params) in listOf(
            ToolActions.CALCULATE to """{"sum": "1/0"}""", ToolActions.CONVERT to """{"value": "1", "from": "m", "to": "kg"}""",
            ToolActions.DATE to """{"from": "2026-02-30"}""", ToolActions.DATE to """{"from": "next week"}""", ToolActions.DATE to """{"years": 9223372036854775807}""", ToolActions.DATE to """{"days": 99999999}""",
        )) {
            val failed = assertIs<Outcome.Failed>(ask(action, params), params)
            assertEquals(ToolActions.BAD, failed.code)
            assertTrue(failed.message.isNotEmpty())
        }
    }
}
