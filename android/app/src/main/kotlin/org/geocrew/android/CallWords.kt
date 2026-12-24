package org.geocrew.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.geocrew.core.project.Shapes
import org.geocrew.core.project.WayTo
import org.geocrew.storage.CallActions

// What the calls of call.list are in words, and which of them the strip over every screen tells of.

/**
 * The calls that matter to the user right now, whatever screen is up: help
 * called for, their own first; someone late back; and a roll call to answer.
 * [calls] come in the order that matters (call.list).
 */
internal fun callsOnStrip(calls: List<JsonObject>): List<JsonObject> {
    val shown = calls.filter { c ->
        c.flag("open") && when (c.text("kind")) {
            "help" -> true
            "outing" -> c.flag("late")
            "rollcall" -> c.flag("by_me") && c.flag("late") && c.people("waiting").isNotEmpty() || c.people("waiting").any { it.flag("me") }
            else -> false
        }
    }
    return shown.sortedBy { if (it.text("kind") == "help" && it.flag("by_me")) 0 else 1 }
}

/** Where call [c] was made from, or its caller is now; null while not known. */
internal fun placeOf(c: JsonObject): Shapes.Xy? = xy(c["place"] as? JsonObject)

internal fun xy(o: JsonObject?): Shapes.Xy? {
    val lon = (o?.get("lon") as? JsonPrimitive)?.doubleOrNull ?: return null
    val lat = (o["lat"] as? JsonPrimitive)?.doubleOrNull ?: return null
    return Shapes.Xy(lon, lat)
}

/** How far call [c]'s place is from [from], in metres, when both are known. */
internal fun metresToCall(c: JsonObject, from: Shapes.Xy?): Double? = placeOf(c)?.let { to -> from?.let { WayTo.of(it, to, null).metres } }

/** A moment as a clock on the wall says it, with the day when it is another than [today]'s. */
internal fun clock(text: String?, today: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = text?.let { runCatching { Instant.parse(it) }.getOrNull() }?.atZone(zone) ?: return ""
    val pattern = if (at.toLocalDate() == today.atZone(zone).toLocalDate()) "HH:mm" else "M-d HH:mm"
    return DateTimeFormatter.ofPattern(pattern).format(at)
}

/** Who made call [c], in words. */
@Composable
internal fun callerOf(c: JsonObject): String = nameOf(c.text("by_name"), c.flag("by_me"))

@Composable
internal fun nameOf(name: String?, me: Boolean = false): String = if (me) stringResource(R.string.call_me) else name.orEmpty().ifEmpty { stringResource(R.string.call_someone) }

/** Call [c] in one line. */
@Composable
internal fun callLine(c: JsonObject): String {
    val mine = c.flag("by_me")
    return when (c.text("kind")) {
        "help" -> when {
            !mine -> stringResource(R.string.call_help_by, callerOf(c))
            // Refused, it is not tried on: walking to where there is signal would not help.
            c.text("failed") != null -> stringResource(R.string.call_help_failed, callFailure(c.text("failed").orEmpty()))
            c.text("in_the_way") != null -> callInTheWay(c.text("in_the_way"))
            c.flag("unsent") -> stringResource(R.string.call_help_unsent)
            else -> stringResource(R.string.call_help_sent) + " · " + seenBy(c)
        }
        "rollcall" -> if (mine) stringResource(R.string.call_strip_roll_late, c.people("waiting").size) else stringResource(R.string.call_strip_roll, callerOf(c))
        else -> if (mine) stringResource(R.string.call_outing_late_mine) else stringResource(R.string.call_outing_late, callerOf(c), clock(c.text("due")))
    }
}

/** Why a call for help is still on this phone though there is a network: [code] says what answers in the server's place. */
@Composable
internal fun callInTheWay(code: String?): String = stringResource(if (code == CallActions.OLD_SERVER) R.string.call_help_old_server else R.string.call_help_in_the_way)

/** Who has seen the call for help [c], and who is on the way, counted. */
@Composable
internal fun seenBy(c: JsonObject): String {
    val answers = c.people("answers")
    return if (answers.isEmpty()) stringResource(R.string.call_help_no_one) else stringResource(R.string.call_help_counts, answers.size, answers.count { it.text("state") == "coming" })
}

internal fun JsonObject.people(key: String): List<JsonObject> = (this[key] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.flag(key: String): Boolean = text(key) == "true"
