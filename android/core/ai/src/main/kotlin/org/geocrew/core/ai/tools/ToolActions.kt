package org.geocrew.core.ai.tools

import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability

/**
 * Sums, units and dates as actions that only look (ADR 0011): the model asks for them and passes on what they give, and never
 * works anything out itself. They need no project and no signal. [now] is the phone's clock with its time zone.
 */
class ToolActions(private val now: () -> ZonedDateTime = ZonedDateTime::now) {
    val actions: List<Action> = listOf(
        Tool(
            CALCULATE, "Calculate",
            "Works out a sum exactly: + - * / ^, brackets, pi and ${Calculator.FUNCTIONS.joinToString()}. 5% is 0.05; mod(a, b) is what is left of a / b. " +
                "Angles are in degrees; azimuth(east, north) is the bearing from north of that way, atan2(y, x) the angle from east. Inside a function a comma parts two numbers. Use it for every sum, however small",
            """{"type": "object", "additionalProperties": false, "required": ["sum"], "properties": {"sum": {"type": "string"}}}""",
            """{"sum": "120 * sin(35)"}""",
        ) { p -> buildJsonObject { put("result", Calculator.work(p.text("sum").orEmpty())) } },
        Tool(
            CONVERT, "Convert units",
            "Turns a value (a number or a sum) from one unit into another of the same kind: length, area (mu 亩 too), volume, flow (L/s, m³/d), " +
                "mass, content (g/t, ppm, ppb, %), angle, pressure, speed, time, temperature. Units by name or sign, in Chinese or English",
            """{"type": "object", "additionalProperties": false, "required": ["value", "from", "to"],
                "properties": {"value": {"type": "string"}, "from": {"type": "string"}, "to": {"type": "string"}}}""",
            """{"value": "2.5", "from": "亩", "to": "m²"}""",
        ) { p ->
            val (from, to) = p.text("from").orEmpty() to p.text("to").orEmpty()
            val result = Units.convert(Calculator.value(p.text("value").orEmpty()), from, to)
            buildJsonObject { put("result", Calculator.shown(result)); put("unit", Units.of(to)!!.names[0]) }
        },
        Tool(
            DATE, "Date and time",
            "Now on this phone, or [from] (2026-12-24, 2026-12-24T08:30, 08:30 today), with years, months, days, hours and minutes added " +
                "(less than 0 to go back), its weekday, and with [until] the days by the calendar and the minutes from it to that",
            """{"type": "object", "additionalProperties": false, "properties": {"from": {"type": "string"}, "until": {"type": "string"},
                "years": {"type": "integer"}, "months": {"type": "integer"}, "days": {"type": "integer"}, "hours": {"type": "integer"}, "minutes": {"type": "integer"}}}""",
            """{"from": "2026-12-24", "days": 45}""",
        ) { p ->
            val clock = now()
            fun n(key: String) = (p[key] as? JsonPrimitive)?.longOrNull ?: 0
            val a = Days.work(clock, p.text("from"), p.text("until"), n("years"), n("months"), n("days"), n("hours"), n("minutes"))
            buildJsonObject {
                put("at", a.at.toString())
                put("weekday", a.at.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
                put("zone", clock.zone.id)
                a.until?.let { put("until", it.toString()); put("until_weekday", it.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)) }
                a.days?.let { put("days", it) }
                a.minutes?.let { put("minutes", it) }
            }
        },
    )

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    private class Tool(id: String, name: String, description: String, params: String, example: String, private val work: (JsonObject) -> JsonObject) : Action {
        override val spec = ActionSpec(
            id, name, description, Json.parseToJsonElement(params).jsonObject, Risk.VIEW, Stability.PREVIEW,
            examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = try {
            ActionResult.Done(work(params))
        } catch (e: BadSum) {
            ActionResult.Failed(BAD, e.message.orEmpty())
        }
    }

    companion object {
        const val CALCULATE = "tool.calculate"
        const val CONVERT = "tool.convert"
        const val DATE = "tool.date"

        /** A failure: the sum, the units or the date make no sense; the message says why. */
        const val BAD = "bad_sum"
    }
}
