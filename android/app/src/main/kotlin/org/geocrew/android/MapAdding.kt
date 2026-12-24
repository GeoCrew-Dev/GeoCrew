package org.geocrew.android

import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.geocrew.core.geology.RowNumbers
import org.geocrew.core.project.Templates
import org.geocrew.storage.NO_SHAPES
import org.geocrew.storage.Workspace
import org.maplibre.android.geometry.LatLng

/**
 * Adding to the map ([edits]): which layer a new feature goes into, one of
 * [drawables], and starting to place a point or to draw there. A layer the
 * user chose to go on with is kept by project: [rememberedLayer] gives its id,
 * [rememberLayer] keeps it. [addKind] is the kind chosen last, [language] the
 * one a new layer's fields are named in, [crosshair] where the middle of the
 * map is; a new track layer goes to [onTrackLayer]. [lastNumber] is the number
 * given last on this phone in the layer of an id ([keepNumber] keeps it), and
 * [shared] whether teammates add to the project too.
 */
internal class MapAdding(
    private val edits: MapEdits,
    private val data: MapProject,
    private val adding: PlacingState,
    private val draw: DrawingState,
    private val measuring: MeasuringState,
    private val scope: CoroutineScope,
    private val drawables: List<MapLayer>,
    private val addKind: () -> LayerKind,
    private val rememberedLayer: (project: String) -> String?,
    private val rememberLayer: (project: String, layer: String?) -> Unit,
    private val language: () -> String,
    private val crosshair: suspend () -> LatLng?,
    private val onTrackLayer: (String) -> Unit,
    private val lastNumber: (layer: String) -> Pair<String, String?>? = { null },
    private val keepNumber: (layer: String, number: String, of: String?) -> Unit = { _, _, _ -> },
    private val shared: () -> Boolean = { false },
) {
    private fun idOf(layer: String): String? = data.layers.firstOrNull { it.name() == layer }?.text("id")

    /** A point with [values] goes into [layer]: the next one there goes on from its number. */
    fun numbered(layer: String, values: JsonObject) {
        val (number, of) = RowNumbers.given(fieldNames(data.collections[layer]), values) ?: return
        idOf(layer)?.let { keepNumber(it, number, of) }
    }

    /** A line, or an [area], drawn into [layer]; one tool at a time. */
    fun startDrawing(layer: String, area: Boolean) {
        adding.placing = false
        measuring.stop() // one tool at a time
        draw.start(layer, area)
        scope.launch { draw.center = crosshair() }
    }

    /** A point placed into [layer]. */
    fun startPlacing(layer: String) {
        draw.drawing = null
        adding.target = layer
        adding.accuracy = null // a fix from before is not where the crosshair is now
        measuring.stop() // one tool at a time: placing ends a measurement
        adding.placing = true
        scope.launch { draw.center = crosshair() }
    }

    /** A feature of the layer's own kind; one of mixed geometry takes the kind chosen in the add sheet. */
    fun startAdding(layer: MapLayer) {
        start(layer.name, LayerKind.of(layer.geometry) ?: addKind())
    }

    private fun start(layer: String, kind: LayerKind) = when (kind) {
        LayerKind.POINT -> startPlacing(layer)
        LayerKind.LINE -> startDrawing(layer, area = false)
        LayerKind.POLYGON -> startDrawing(layer, area = true)
    }

    // Layer [name] of the project is where later features go too.
    private fun keep(name: String) {
        val id = data.layers.firstOrNull { it.name() == name }?.text("id") ?: return
        data.id?.let { rememberLayer(it, id) }
    }

    /**
     * What a new feature of [kind] can go into (ADR 0017), in the layer list's order: every vector layer that shows, a vector
     * layer's group as one. One with no part for the kind yet gets one when picked; one whose part is hidden is left out.
     */
    fun entries(kind: LayerKind): List<AddEntry> {
        val vectors = data.groups.filter { it.text("vector") == "true" }.associateBy { it.text("id") }
        val groupOf = data.layers.mapNotNull { l -> l.name()?.let { n -> l.text("group")?.let { n to it } } }.toMap()
        val seen = HashSet<String>()
        return drawables.mapNotNull { layer ->
            val group = groupOf[layer.name]?.let { vectors[it] }
            if (group == null) {
                // A table takes rows, not places.
                if (!layer.visible || layer.geometry == NO_SHAPES) return@mapNotNull null
                return@mapNotNull AddEntry(layer.name, layer.color, layer.count.takeIf { kind.takenBy(layer.geometry) }, layer.name)
            }
            val id = group.text("id") ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            val parts = drawables.filter { groupOf[it.name] == id }
            val part = parts.firstOrNull { kind.takenBy(it.geometry) }
            val shown = parts.firstOrNull { it.visible } ?: return@mapNotNull null
            when {
                part == null -> AddEntry(group.text("name").orEmpty(), shown.color, null, shown.name)
                part.visible -> AddEntry(group.text("name").orEmpty(), part.color, part.count, part.name)
                else -> null
            }
        }
    }

    /** A feature of [kind] goes into the layer [entry] names, or into the part made for it (ADR 0017), which [remember] keeps. */
    fun pickEntry(entry: AddEntry, kind: LayerKind, remember: Boolean) {
        val layer = drawables.firstOrNull { it.name == entry.layer } ?: return
        if (entry.count != null) {
            if (remember) data.id?.let { rememberLayer(it, layer.id) }
            startAdding(layer)
            return
        }
        edits.once {
            val params = buildJsonObject {
                put("layer", layer.name)
                put("geometry", kind.geometry)
                put("language", language())
                put("color", "#%06x".format(layer.color.toArgb() and 0xffffff))
            }
            val part = edits.make(Workspace.LAYER_PART, params)?.text("part") ?: return@once
            if (remember) keep(part)
            start(part, kind)
        }
    }

    /**
     * Placing asks which layer the point goes into: not when the user chose to
     * remember one that is still there; and a project with no point layer makes one first.
     */
    fun requestPlace() {
        val id = data.id ?: return
        val remembered = rememberedLayer(id)
        // A hidden layer takes no new points (they would not show); a remembered one that is hidden asks, and is kept.
        val kept = drawables.firstOrNull { it.id == remembered && it.visible }
        if (remembered != null && drawables.none { it.id == remembered }) rememberLayer(id, null) // the layer has gone: ask again
        when {
            kept != null -> startAdding(kept)
            else -> pickLayer()
        }
    }

    /** Asks which layer to add to, or with none for a new one. */
    fun pickLayer() {
        if (drawables.isEmpty()) {
            adding.rememberNew = false
            adding.naming = true
        } else {
            adding.picking = true
        }
    }

    /** A new layer named [name] from [template], in CRS [srs]: what it takes is added to it at once. */
    fun createLayer(name: String, srs: String?, template: String? = null) = edits.once {
        val params = buildJsonObject {
            put("name", name)
            put("language", language())
            if (srs != null) put("srs", srs)
            if (template != null) put("template", template)
        }
        if (edits.make(Workspace.LAYER_CREATE, params) == null) return@once
        if (adding.rememberNew) keep(name)
        when (template) {
            "field-line" -> startDrawing(name, area = false)
            "field-polygon" -> startDrawing(name, area = true)
            Templates.TRACK.id -> onTrackLayer(name)
            else -> startPlacing(name)
        }
    }

    /**
     * The new point's form comes first: its save adds the point, its cancel leaves
     * none, the QGIS way. The point is named after the last in its layer, D001 and on.
     */
    fun place() = scope.launch {
        val layer = adding.target ?: return@launch
        val at = crosshair() ?: return@launch
        adding.placing = false
        val collection = data.collections[layer]
        val field = nameField(collection)
        // Samples, and the rows of a section or a borehole, go on from the last one in ways of their own: among all there are, not those a filter shows.
        val names = fieldNames(collection)
        val own = if (RowNumbers.knows(names)) RowNumbers.first(names, edits.all(layer), idOf(layer)?.let(lastNumber), shared()) else null
        val values = own ?: if (field == null) emptyMap() else mapOf(field to JsonPrimitive(edits.nextName(layer, field)))
        val (longitude, latitude) = round7(at.longitude) to round7(at.latitude)
        adding.draft = Draft(layer, longitude, latitude, edits.startValues(layer, point(longitude to latitude), JsonObject(values)))
    }

    /** The form of a point placed before the app was closed, again. */
    suspend fun placeAgain(layer: String, longitude: Double, latitude: Double) {
        val field = nameField(data.collections[layer])
        val values = if (field == null) emptyMap() else mapOf(field to JsonPrimitive(edits.nextName(layer, field)))
        adding.draft = Draft(layer, longitude, latitude, edits.startValues(layer, point(longitude to latitude), JsonObject(values)))
    }
}

private fun JsonObject.name(): String? = text("name")

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
