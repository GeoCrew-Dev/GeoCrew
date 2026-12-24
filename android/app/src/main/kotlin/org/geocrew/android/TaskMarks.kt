package org.geocrew.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import java.time.Instant
import kotlin.math.ceil
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.geocrew.core.project.Goals
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource

// The team's tasks on the map (protocol v1 14): a flag where each is, over its line or area. They are no features of a
// layer: a source of their own, drawn over the layers.

/** The tasks' source, and the map layer of their flags, which a tap opens. */
internal const val TASK_SOURCE = "geocrew-tasks"
internal const val TASK_FLAGS = "$TASK_SOURCE-flag"

/** The property of a flag that says which task it is. */
internal const val TASK_ID = "task"

private const val COLOR = "_color"
private const val FLAG = "_flag"
private const val FLAG_OPACITY = "_opacity"

// Mine to do, late, and what others are on.
private const val MINE = "#7b1fa2"
private const val LATE = "#d32f2f"
private const val OTHERS = "#546e7a"

internal fun addTaskLayers(style: Style) {
    style.addSource(GeoJsonSource(TASK_SOURCE))
    style.addLayer(
        FillLayer("$TASK_SOURCE-fill", TASK_SOURCE).withProperties(
            PropertyFactory.fillColor(Expression.get(COLOR)),
            PropertyFactory.fillOpacity(0.15f),
        ).withFilter(isType("Polygon")),
    )
    style.addLayer(
        LineLayer("$TASK_SOURCE-line", TASK_SOURCE).withProperties(
            PropertyFactory.lineColor(Expression.get(COLOR)),
            PropertyFactory.lineWidth(4f),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
        ).withFilter(Expression.any(isType("LineString"), isType("Polygon"))),
    )
    // The picture and its opacity come from the feature: with constant ones MapLibre draws no icon (see CONFLICT_MARKS).
    style.addLayer(
        SymbolLayer(TASK_FLAGS, TASK_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(FLAG)),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconOpacity(Expression.get(FLAG_OPACITY)),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true),
        ).withFilter(Expression.has(FLAG)),
    )
    style.addLayer(
        SymbolLayer("$TASK_SOURCE-name", TASK_SOURCE).withProperties(
            PropertyFactory.iconImage(Expression.get(MapLabels.PROPERTY)),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_LEFT),
            PropertyFactory.iconOffset(arrayOf(14f, -14f)),
            PropertyFactory.iconOpacity(Expression.get(FLAG_OPACITY)),
        ).withFilter(Expression.has(MapLabels.PROPERTY)),
    )
}

/** Whether the map shows task [t] (as task.list gives it): one still to do, by the user or by those it was given to. */
internal fun taskShows(t: JsonObject): Boolean =
    !t.flag("closed") && !t.flag("gone") && t["geometry"] is JsonObject && (taskMine(t)?.let { it.text("step") != "done" } ?: true)

/** What the user's own part in task [t] is; null when it was not given to them. */
internal fun taskMine(t: JsonObject): JsonObject? = (t["assignees"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { it.flag("me") }

/** Whether task [t] is late at [now]: its due time gone by, and something still to do. */
internal fun taskLate(t: JsonObject, now: Instant): Boolean =
    !t.flag("closed") && t.text("due")?.let { runCatching { Instant.parse(it) }.getOrNull() }?.isBefore(now) == true

/** The first words of a task, to name it by in one line. */
internal fun taskName(t: JsonObject, longest: Int = 16): String {
    val line = t.text("text").orEmpty().lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
    // By characters as they are read: one of two halves (an emoji, a rare character) is not cut in the middle.
    return if (line.codePointCount(0, line.length) <= longest) line else line.substring(0, line.offsetByCodePoints(0, longest)) + "…"
}

/** The [tasks] still to do as the source's features: each one's line or area, and its flag; the pictures put in [pictures]. */
internal fun taskGeoJson(tasks: List<JsonObject>, now: Instant, pictures: Pictures, density: Float): JsonObject {
    val shapes = mutableListOf<JsonObject>()
    val flags = buildJsonArray {
        // The first in the list is the first to do: its flag goes on top, drawn last.
        for (t in tasks.filter(::taskShows).asReversed()) {
            val geometry = t["geometry"] as JsonObject
            val at = Goals.of(geometry) ?: continue
            val color = if (taskLate(t, now)) LATE else if (taskMine(t) != null) MINE else OTHERS
            val flag = "geocrew-task-$color"
            pictures.add(flag) { taskFlag(Color.parseColor(color), density) }
            if (geometry.text("type") != "Point" && geometry.text("type") != "MultiPoint") {
                shapes += buildJsonObject {
                    put("type", "Feature")
                    put("geometry", geometry)
                    putJsonObject("properties") { put(COLOR, color) }
                }
            }
            addJsonObject {
                put("type", "Feature")
                putJsonObject("geometry") {
                    put("type", "Point")
                    putJsonArray("coordinates") { add(JsonPrimitive(at.x)); add(JsonPrimitive(at.y)) }
                }
                putJsonObject("properties") {
                    put(TASK_ID, t.text("id"))
                    put(NAME, taskName(t))
                    put(FLAG, flag)
                    put(FLAG_OPACITY, 1.0)
                }
            }
        }
    }
    MapLabels.pictures(flags, NAME, pictures, density)
    return buildJsonObject {
        put("type", "FeatureCollection")
        put("features", JsonArray(shapes + MapLabels.label(flags, NAME)))
    }
}

private const val NAME = "name"

// A flag on its pole, the foot of the pole at the bottom middle, rimmed in white to stand out from any map.
private fun taskFlag(color: Int, density: Float): Bitmap {
    val size = ceil(30f * density).toInt()
    val bitmap = createBitmap(size, size)
    val canvas = Canvas(bitmap)
    val d = size / 30f
    val shape = Path().apply {
        moveTo(14f * d, 28f * d)
        lineTo(14f * d, 3f * d)
        lineTo(27f * d, 8.5f * d)
        lineTo(16f * d, 14f * d)
        lineTo(16f * d, 28f * d)
        close()
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f * d
        strokeJoin = Paint.Join.ROUND
    }
    canvas.drawPath(shape, paint)
    paint.style = Paint.Style.FILL
    paint.color = color
    canvas.drawPath(shape, paint)
    return bitmap
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.flag(key: String): Boolean = text(key) == "true"
