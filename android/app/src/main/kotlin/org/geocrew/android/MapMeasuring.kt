package org.geocrew.android

import org.maplibre.android.geometry.LatLng

/** Measuring on the map with [measuring]: one tool at a time, so it ends placing a point ([adding]) and drawing ([draw]). */
internal class MapMeasuring(private val adding: PlacingState, private val draw: DrawingState, private val measuring: MeasuringState) {
    fun start(mode: MeasureMode, points: List<LatLng> = emptyList()) {
        adding.placing = false
        draw.drawing = null // one tool at a time
        measuring.start(mode, points)
    }

    /** A measuring tool, or the same one again to stop it, as from the toolbar. */
    fun startOrStop(mode: MeasureMode) {
        if (measuring.mode == mode) measuring.stop() else start(mode)
    }

    /**
     * A measurement asked for as an action: shown with the measuring tool, as if tapped point by point; its length (m),
     * area (m²) or azimuth (°), or null while a point is being placed or a shape drawn, which it would throw away.
     */
    fun show(mode: MeasureMode, points: List<LatLng>): Double? {
        if (adding.placing || draw.drawing != null) return null
        start(mode, points)
        return when (mode) {
            MeasureMode.DISTANCE -> lengthOf(points)
            MeasureMode.AREA, MeasureMode.CIRCLE -> areaOf(points)
            MeasureMode.AZIMUTH -> azimuthOf(points[0], points[1])
            MeasureMode.PICK, MeasureMode.TASK_POINT, MeasureMode.TASK_LINE, MeasureMode.TASK_AREA -> 0.0
        }
    }
}
