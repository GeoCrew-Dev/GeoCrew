package org.geocrew.android

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.gnss.Corrections
import org.geocrew.core.project.gnss.NtripAccount
import org.geocrew.core.project.gnss.ReceiverStatus

/**
 * The outside GNSS receiver (ADR 0025) as actions: what it says, using it or
 * the phone, and its settings. The password for corrections goes through none:
 * the page it is typed on [Receiver.offer]s it. [elapsed] is the clock since the phone started.
 */
class ReceiverActions(private val receiver: () -> Receiver, private val elapsed: () -> Long) {
    val actions: List<Action> = listOf(
        ReceiverAction(
            STATUS, "Outside GNSS receiver",
            "Says whether positions come from an outside GNSS (RTK) receiver or from the phone, and how the receiver stands: its line, how it worked its position out (fixed, float, differential, " +
                "single), how far off it may be in metres, its height, satellites, and how its corrections stand",
            Risk.VIEW, "{}", "{}",
        ) { ActionResult.Done(about()) },
        ReceiverAction(
            CONNECT, "Use an outside receiver",
            "Has positions come from the outside receiver at address (kind bluetooth, one paired in the phone's settings, or usb) in place of the phone's own, for points, tracks and all else. " +
                "frame is that of the corrections it gets: cgcs2000, wgs84 (or ITRF), or unknown; ask the user, it cannot be told from what the receiver says",
            Risk.SETTINGS,
            """{"kind": {"enum": ["bluetooth", "usb"]}, "address": {"type": "string"}, "name": {"type": "string"}, "frame": {"enum": ["cgcs2000", "wgs84", "unknown"]}}""",
            """{"kind": "bluetooth", "address": "00:11:22:33:44:55", "name": "GR-1", "frame": "cgcs2000"}""", listOf("kind", "address", "frame"),
        ) { p ->
            change { copy(on = true, kind = Receiver.Kind.valueOf(p.text("kind")!!.uppercase()), address = p.text("address").orEmpty(), name = p.text("name") ?: p.text("address").orEmpty(), frame = Receiver.Frame.valueOf(p.text("frame")!!.uppercase())) }
        },
        ReceiverAction(DISCONNECT, "Use the phone's own positions", "Lets the outside receiver go: positions come from the phone again, metres off", Risk.SETTINGS, "{}", "{}") { change { copy(on = false) } },
        ReceiverAction(
            SETTINGS, "Receiver settings",
            "Sets, of what is given: frame, as in $CONNECT; pole, the metres from the ground to the antenna, taken off heights; and fixed_only, whether points may be put only with a fixed solution",
            Risk.SETTINGS, """{"frame": {"enum": ["cgcs2000", "wgs84", "unknown"]}, "pole": {"type": "number", "minimum": 0, "maximum": 50}, "fixed_only": {"type": "boolean"}}""", """{"pole": 1.8, "fixed_only": true}""",
        ) { p ->
            change {
                copy(
                    frame = p.text("frame")?.let { Receiver.Frame.valueOf(it.uppercase()) } ?: frame, pole = (p["pole"] as? JsonPrimitive)?.doubleOrNull ?: pole,
                    fixedOnly = (p["fixed_only"] as? JsonPrimitive)?.booleanOrNull ?: fixedOnly,
                )
            }
        },
        ReceiverAction(
            CORRECTIONS, "Corrections for the receiver",
            "Turns on or off the corrections the phone fetches over the internet (NTRIP) for the receiver, with the caster's host, port (2101 when not given), mount and user. It is told where the receiver is every ten seconds. " +
                "With another host, port or user the password kept is forgotten, and the user has to type the new one. Never give a password: the user types it in the app",
            Risk.SETTINGS,
            """{"on": {"type": "boolean"}, "host": {"type": "string"}, "port": {"type": "integer", "minimum": 1, "maximum": 65535}, "mount": {"type": "string"}, "user": {"type": "string"}, "tls": {"type": "boolean"}}""",
            """{"on": true, "host": "rtk.example.org", "port": 2101, "mount": "RTCM32_GGB", "user": "me"}""", listOf("on"),
        ) { p ->
            val host = p.text("host")?.let { NtripAccount.host(it) ?: return@ReceiverAction ActionResult.Failed(BAD_HOST, "that is no host") }
            val now = receiver().settings
            val new = now.copy(
                corrected = (p["on"] as? JsonPrimitive)?.booleanOrNull == true, host = host?.first ?: now.host, port = (p["port"] as? JsonPrimitive)?.intOrNull ?: host?.second ?: now.port,
                mount = p.text("mount")?.trim() ?: now.mount, user = p.text("user")?.trim() ?: now.user, tls = (p["tls"] as? JsonPrimitive)?.booleanOrNull ?: now.tls,
            )
            if (new.corrected && (new.host.isEmpty() || new.mount.isEmpty())) return@ReceiverAction ActionResult.Failed(INCOMPLETE, "host and mount are needed")
            change { new }
        },
    )

    private fun change(new: ReceiverSettings.() -> ReceiverSettings): ActionResult = try {
        receiver().run { change(settings.new()) }
        ActionResult.Done(about())
    } catch (e: Exception) {
        ActionResult.Failed(MapSourceActions.NOT_KEPT, "the settings could not be written")
    }

    private fun about(): JsonObject = buildJsonObject {
        val r = receiver()
        val s = r.settings
        put("on", s.on)
        put("name", s.name)
        put("frame", s.frame?.name?.lowercase()?.let(::JsonPrimitive) ?: JsonNull)
        put("pole", s.pole)
        put("fixed_only", s.fixedOnly)
        val status = r.status ?: return@buildJsonObject
        val now = elapsed()
        put("link", status.link.name.lowercase())
        status.why?.let { put("why", it.name.lowercase()) }
        val fix = status.position(now)
        put("solution", (fix?.solution ?: status.fix?.solution?.takeIf { status.link == ReceiverStatus.Link.CONNECTED })?.name?.lowercase() ?: "none")
        fix?.let {
            put("longitude", it.longitude)
            put("latitude", it.latitude)
            it.accuracy?.let { m -> put("accuracy", m) }
            it.altitude?.let { m -> put("altitude", m - s.pole) }
            it.ellipsoidal?.let { m -> put("ellipsoidal_height", m - s.pole) }
            it.satellites?.let { n -> put("satellites", n) }
            it.correctionAge?.let { a -> put("correction_age", a) }
        }
        if (s.corrected) {
            put("corrections", status.corrections.state.name.lowercase())
            status.corrections.why?.let { put("corrections_why", it.name.lowercase()) }
            if (status.corrections.state != Corrections.State.OFF && status.corrections.at > 0) put("corrections_silent_s", ageSeconds(status.corrections.at, now))
        }
    }

    private class ReceiverAction(id: String, name: String, description: String, risk: Risk, properties: String, example: String, required: List<String> = emptyList(), private val body: (JsonObject) -> ActionResult) : Action {
        override val spec = ActionSpec(
            id, name, description, Json.parseToJsonElement("""{"type": "object", "additionalProperties": false, "required": [${required.joinToString { "\"$it\"" }}], "properties": $properties}""").jsonObject,
            risk, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement(example).jsonObject),
        )

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(params)
    }

    companion object {
        const val STATUS = "receiver.status"
        const val CONNECT = "receiver.connect"
        const val DISCONNECT = "receiver.disconnect"
        const val SETTINGS = "receiver.settings"
        const val CORRECTIONS = "receiver.corrections"

        const val BAD_HOST = "bad_host"
        const val INCOMPLETE = "incomplete"

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}
