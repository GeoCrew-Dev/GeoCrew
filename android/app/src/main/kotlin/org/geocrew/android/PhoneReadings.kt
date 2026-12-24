package org.geocrew.android

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.ai.Answered
import org.geocrew.core.project.Degrees

/**
 * What the phone's own instruments say just now (ADR 0011): where it is, which way it points, the air's pressure. For the
 * assistant to ask instead of guessing; the readings are shown to the user and not sent to the model (ADR 0028).
 */
class PhoneReadings(private val context: Context, private val aside: Aside = Aside.DIRECT) : Action {
    override val spec = ActionSpec(
        ID, "Read the phone's instruments",
        "Reads what the phone's own instruments say now: position (longitude, latitude, height, how exact), heading (which way the phone points), pressure (of the air). " +
            "Give in \"what\" the ones asked for. The app shows the readings itself: you are not told them. To add a feature where the user stands, or find the nearest, use those actions, not this one",
        Json.parseToJsonElement(
            """{"type": "object", "additionalProperties": false, "required": ["what"], "properties": {"what": {"type": "array", "minItems": 1, "items": {"enum": ["position", "heading", "pressure"]}}}}""",
        ).jsonObject,
        Risk.VIEW, Stability.PREVIEW,
        examples = listOf(Json.parseToJsonElement("""{"what": ["position"]}""").jsonObject, Json.parseToJsonElement("""{"what": ["heading", "pressure"]}""").jsonObject),
    )

    override suspend fun run(caller: Caller, params: JsonObject): ActionResult {
        val what = (params["what"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        // One not there, or that says nothing in time, is null: the user is told so, and never an old reading. A position may
        // take half a minute: other actions go on meanwhile.
        return ActionResult.Done(aside.aside { runBlocking { readings(what) } })
    }

    private suspend fun readings(what: Set<String>): JsonObject {
        val position = if ("position" in what) currentFix(context)?.let { fix -> position(fix, lastLocation(context, maxAgeMs = 180_000)) } else null
        val heading = if ("heading" in what) heading() else null
        val pressure = if ("pressure" in what) read(Sensor.TYPE_PRESSURE)?.firstOrNull()?.takeIf { it > 0 } else null
        return buildJsonObject {
            if ("position" in what) put("position", position ?: JsonNull)
            if ("heading" in what) put("heading", heading ?: JsonNull)
            if ("pressure" in what) put("pressure", pressure?.let { JsonPrimitive((it * 10).roundToInt() / 10.0) } ?: JsonNull)
        }
    }

    // The height comes with the system's own position, of the same moment.
    private fun position(fix: Fix, at: Location?) = buildJsonObject {
        put("longitude", fix.longitude)
        put("latitude", fix.latitude)
        fix.accuracy?.let { put("accuracy", it) }
        at?.takeIf { it.hasAltitude() && kotlin.math.abs(it.longitude - fix.longitude) < 1e-3 && kotlin.math.abs(it.latitude - fix.latitude) < 1e-3 }?.let { put("height", (it.altitude * 10).roundToInt() / 10.0) }
    }

    private suspend fun heading(): JsonElement? {
        val values = read(Sensor.TYPE_ROTATION_VECTOR) ?: return null
        val magnetic = headingOf(context, values).toDouble()
        // From true north where the phone knows where it is; else as the needle points.
        val declination = lastLocation(context, 600_000)?.let { GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), 0f, System.currentTimeMillis()).declination }
        return buildJsonObject {
            put("degrees", (magnetic + (declination ?: 0f) + 360) % 360)
            put("true_north", declination != null)
        }
    }

    // One reading of a sensor; null when the phone has none, or it stays silent.
    private suspend fun read(type: Int): FloatArray? {
        val sensors = context.getSystemService(SensorManager::class.java) ?: return null
        val sensor = sensors.getDefaultSensor(type) ?: return null
        return withTimeoutOrNull(WAIT_MS) {
            suspendCancellableCoroutine { waiting ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent) {
                        sensors.unregisterListener(this)
                        if (waiting.isActive) waiting.resume(event.values.clone())
                    }

                    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
                }
                waiting.invokeOnCancellation { sensors.unregisterListener(listener) }
                if (!sensors.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI) && waiting.isActive) waiting.resume(null)
            }
        }
    }

    companion object {
        const val ID = "phone.read"
        private const val WAIT_MS = 3_000L
    }
}

/** The phone's readings the user asked for, each with what it is; one the phone cannot give says so. */
@Composable
fun ReadingsCard(a: Answered) {
    val none = stringResource(R.string.ai_reading_none)
    fun JsonObject.number(key: String) = (this[key] as? JsonPrimitive)?.doubleOrNull
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if ("position" in a.output) {
                val p = a.output["position"] as? JsonObject
                val (x, y) = p?.number("longitude") to p?.number("latitude")
                if (x == null || y == null) {
                    Reading(stringResource(R.string.my_position), stringResource(R.string.ai_no_position))
                } else {
                    Reading(stringResource(R.string.longitude), String.format(Locale.ROOT, "%.7f  %s", x, Degrees.dms(kotlin.math.abs(x)) + if (x < 0) "W" else "E"))
                    Reading(stringResource(R.string.latitude), String.format(Locale.ROOT, "%.7f  %s", y, Degrees.dms(kotlin.math.abs(y)) + if (y < 0) "S" else "N"))
                    p?.number("accuracy")?.let { Reading(stringResource(R.string.ai_reading_accuracy), "± ${distanceText(it)}") }
                    Reading(stringResource(R.string.ai_reading_height), p?.number("height")?.let { String.format(Locale.ROOT, "%.1f m", it) } ?: none)
                }
            }
            if ("heading" in a.output) {
                val h = a.output["heading"] as? JsonObject
                val degrees = h?.number("degrees")
                val winds = stringArrayResource(R.array.way_winds)
                val from = stringResource(if (h?.get("true_north") == JsonPrimitive(true)) R.string.ai_reading_true else R.string.ai_reading_magnetic)
                Reading(stringResource(R.string.ai_reading_heading), degrees?.let { "${winds[(it / 45).roundToInt() % 8]} ${azimuthText(it)}（$from）" } ?: none)
            }
            if ("pressure" in a.output) Reading(stringResource(R.string.ai_reading_pressure), a.output.number("pressure")?.let { "$it hPa" } ?: none)
        }
    }
}

@Composable
private fun Reading(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.weight(0.4f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.6f))
    }
}
