package org.geocrew.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.maplibre.android.geometry.LatLng

/** A line or an area being drawn on the map: the shape, the ones before it to go back to, and what is asked about it. */
class DrawingState {
    /** The shape being drawn; null for none. */
    var drawing by mutableStateOf<Drawing?>(null)

    /** The shapes it was before each change, to go back on one at a time. */
    var history by mutableStateOf(emptyList<Drawing>())
        private set

    /** One drawn, waiting for its form. */
    var draft by mutableStateOf<Drawing?>(null)

    /** Leaving the map with a shape half drawn asks first. */
    var dropping by mutableStateOf(false)

    /** Cancelling a drawing that has changes asks first. */
    var cancelling by mutableStateOf(false)

    /** Where the crosshair is, while a shape is drawn or a point placed. */
    var center by mutableStateOf<LatLng?>(null)

    /** Where the crosshair snaps to while drawing, when it is near a vertex or an edge. */
    var snapped by mutableStateOf<LatLng?>(null)

    /** Starts a line, or an [area], in [layer]. */
    fun start(layer: String, area: Boolean) {
        history = emptyList()
        drawing = Drawing(layer, area)
    }

    /** Goes on with a shape from before the app was closed; cancelling it asks. */
    fun goOn(d: Drawing) {
        history = listOf(d.copy(vertices = emptyList()))
        drawing = d
    }

    /**
     * A tap: on a [vertex] picks it (or puts it down); on the [middle] of a
     * side puts a vertex in there, picked; elsewhere puts the pick down, or
     * with none picked adds a vertex at the end, where [at] says.
     */
    fun tap(vertex: Int?, middle: Pair<Int, LatLng>?, at: () -> LatLng) {
        val d = drawing ?: return
        when {
            vertex != null -> drawing = d.copy(picked = if (d.picked == vertex) null else vertex)
            middle != null -> {
                history = history + d.copy(picked = null)
                drawing = d.copy(vertices = d.vertices.toMutableList().apply { add(middle.first, middle.second) }, picked = middle.first)
            }
            d.picked != null -> drawing = d.copy(picked = null)
            else -> {
                history = history + d
                drawing = d.copy(vertices = d.vertices + at())
            }
        }
    }

    // A change to the shape being drawn, kept so it can be gone back on.
    private fun edit(next: Drawing) {
        drawing?.let { history = history + it.copy(picked = null, moving = false) }
        drawing = next
    }

    fun undo() {
        val last = history.lastOrNull() ?: return
        history = history.dropLast(1)
        drawing = last
    }

    /** A vertex [at] the crosshair: after the picked one (then picked itself), else at the end. */
    fun addVertex(at: LatLng) {
        val d = drawing ?: return
        val i = d.picked
        edit(if (i == null) d.copy(vertices = d.vertices + at) else d.copy(vertices = d.vertices.toMutableList().apply { add(i + 1, at) }, picked = i + 1))
    }

    /** The vertex being moved is put down at the crosshair. */
    fun putVertex() {
        val d = drawing ?: return
        val i = d.picked ?: return
        val at = snapped ?: center ?: return
        // Put down where it was, it is no change to go back on.
        if (at == d.vertices.getOrNull(i)) drawing = d.copy(moving = false) else edit(d.copy(vertices = d.vertices.toMutableList().apply { set(i, at) }, moving = false))
    }

    fun deleteVertex() {
        val d = drawing ?: return
        val i = d.picked ?: return
        edit(d.copy(vertices = d.vertices.filterIndexed { j, _ -> j != i }, picked = null))
    }

    /** The picked vertex is put down, one being moved where it was. */
    fun unpick() {
        drawing = drawing?.copy(picked = null, moving = false)
    }

    /** The vertex being moved stays where it was, and stays picked. */
    fun stopMoving() {
        drawing = drawing?.copy(moving = false)
    }

    /** Cancelling ends the drawing at once while nothing was changed; otherwise it asks first. */
    fun cancel() {
        if (history.isEmpty()) drawing = null else cancelling = true
    }

    /** Back first stops a move, then puts the pick down, then goes back one change; with nothing to go back on, the drawing ends. */
    fun back() {
        val d = drawing ?: return
        when {
            d.moving -> drawing = d.copy(moving = false)
            d.picked != null -> drawing = d.copy(picked = null)
            history.isNotEmpty() -> undo()
            else -> drawing = null
        }
    }
}

/** The measuring tool: what it measures ([mode], null when not in use) and the points tapped so far. */
class MeasuringState {
    var mode by mutableStateOf<MeasureMode?>(null)
        private set
    var points by mutableStateOf(emptyList<LatLng>())
        private set

    /** Measures [mode], from the [points] given. */
    fun start(mode: MeasureMode, points: List<LatLng> = emptyList()) {
        this.mode = mode
        this.points = points
    }

    fun stop() {
        mode = null
        points = emptyList()
    }

    /** A tap adds a point to the measurement. */
    fun tap(at: LatLng) {
        points = withPoint(mode ?: return, points, at)
    }

    fun undo() {
        points = points.dropLast(1)
    }

    fun clear() {
        points = emptyList()
    }
}
