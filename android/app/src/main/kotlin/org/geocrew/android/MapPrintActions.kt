package org.geocrew.android

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionRegistry
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.PrintLayout
import org.geocrew.storage.Workspace

/** The layouts kept on this phone as templates, by name, for any project: what [PrintLayout] writes. */
class PrintTemplates(context: Context) {
    private val prefs = context.getSharedPreferences("geocrew-print", Context.MODE_PRIVATE)

    /** By name, in the order of the names. */
    internal var all by mutableStateOf(read())
        private set

    private fun read(): Map<String, PrintLayout> = runCatching { Json.parseToJsonElement(prefs.getString(KEY, null) ?: "{}").jsonObject.mapValues { PrintLayout.of(it.value.jsonObject) }.toSortedMap() }.getOrDefault(emptyMap())

    internal fun put(name: String, layout: PrintLayout?) {
        val now = (if (layout == null) all - name else all + (name to layout)).toSortedMap()
        prefs.edit { putString(KEY, buildJsonObject { for ((n, l) in now) put(n, l.json()) }.toString()) }
        all = now
    }

    private companion object {
        const val KEY = "layouts"
    }
}

/**
 * Maps on paper as actions (ADR 0006, 0010): [PRINT] writes the map as a PDF
 * or pictures into [folder], with [registry]'s lock let go meanwhile; the
 * others keep layouts as [templates]. [map] gives the map on the screen.
 */
internal class MapPrintActions(private val context: Context, private val registry: ActionRegistry, private val workspace: Workspace, private val folder: File, private val templates: PrintTemplates, private val map: () -> MapControl?) {
    val actions: List<Action> = listOf(
        action(
            PRINT, "Print map",
            "Draws the shown layers and rasters of the open project on paper: a PDF, or PNG pictures (several go in a zip), in the export folder. The ground is view (west, south, east, north in WGS84 degrees), " +
                "else what the map on the screen shows. scale is the number after 1:, the biggest round one that fits when left out; split is one (sheet), grid (as many sheets of that scale as cover the ground) or " +
                "features (a sheet for each feature of layer that its filter lets through, at most ${PrintLayout.MOST}). size is A4 or A3, srs a projected CRS in metres (one for the place when left out), block a title block with " +
                "number, unit, author and checker, locator the corner for a small map of where the sheet lies, layers only those of the shown ones. template starts from a layout kept by $SAVE. Basemaps are never printed",
            Risk.SEND, """{"type": "object", "additionalProperties": false, "properties": {"title": {"type": "string", "maxLength": 100}, "template": {"type": "string"},
                "view": {"type": "array", "items": {"type": "number"}, "minItems": 4, "maxItems": 4}, "zoom": {"type": "number"}, "layers": {"type": "array", "items": {"type": "string"}}, $LAYOUT}}""",
            """{"title": "北坡测区地质图", "size": "A3", "scale": 10000, "block": true, "locator": "top_right"}""", ::print,
        ),
        action(
            LIST, "Map layouts", "The layouts for maps on paper kept as templates on this phone, by name", Risk.VIEW,
            """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) { _, _ -> ActionResult.Done(buildJsonObject { for ((n, l) in templates.all) put(n, l.json()) }) },
        action(
            SAVE, "Keep map layout", "Keeps a layout for maps on paper as a template called name on this phone, in place of one of that name", Risk.EDIT,
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"name": {"type": "string", "minLength": 1, "maxLength": 60}, $LAYOUT}}""",
            """{"name": "A3 图签", "size": "A3", "block": true, "unit": "某地质队"}""",
        ) { _, p ->
            templates.put(p.word("name")!!.trim(), PrintLayout.of(p))
            ActionResult.Done()
        },
        action(
            REMOVE, "Remove map layout", "Removes the template called name", Risk.DELETE,
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"name": {"type": "string"}}}""", """{"name": "A3 图签"}""",
        ) { _, p ->
            if (p.word("name") !in templates.all) return@action ActionResult.Failed(NO_TEMPLATE, "there is no template ${p.word("name")}")
            templates.put(p.word("name")!!, null)
            ActionResult.Done()
        },
    )

    private suspend fun print(caller: Caller, p: JsonObject): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed("no_project", "no project is open")
        if (workspace.isOnline(project.name) && !workspace.exportable(project.name)) return ActionResult.Failed(Workspace.ONLINE_PROJECT, "this team's data does not leave the app")
        val base = p.word("template")?.let { t -> templates.all[t] ?: return ActionResult.Failed(NO_TEMPLATE, "there is no template $t") } ?: PrintLayout()
        val layout = PrintLayout.of(JsonObject(base.json() + p))
        // A scale or a fineness there is none of is not passed over.
        for ((key, taken) in listOf("scale" to (layout.scale != null), "dots" to ((p["dots"] as? JsonPrimitive)?.doubleOrNull == layout.dots.toDouble()))) if (key in p && !taken) return ActionResult.Failed(MapActions.INVALID, "$key is ${p[key]}: scale is 10 to 2500000, dots 72 to 600")
        val view = (p["view"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: Double.NaN }
        if (view != null && !(view[0] < view[2] && view[1] < view[3] && view[0] >= -180 && view[2] <= 180 && view[1] >= -90 && view[3] <= 90)) return ActionResult.Failed(MapActions.INVALID, "view is west, south, east, north in degrees")
        // What each gets a sheet of is where it is, whatever the screen shows.
        val (ground, zoom) = view?.let { it to (p["zoom"] as? JsonPrimitive)?.doubleOrNull } ?: map()?.view() ?: if (layout.split == PrintLayout.Split.FEATURES) listOf(0.0, 0.0, 0.0, 0.0) to null else return ActionResult.Failed(MapActions.NO_MAP, "the map is not on the screen: say which view")
        val only = (p["layers"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
        val title = p.word("title")?.trim().orEmpty()
        return registry.aside {
            val printer = MapPrint(context, { id, params -> registry.invoke(caller, id, params) })
            try {
                val plan = runBlocking { printer.plan(PrintPlace(project.name, cornersOf(ground), zoom), layout, only) }
                val made = printer.write(plan, layout, title, project.name, folder, workspace.isOnline(project.name))
                ActionResult.Done(
                    buildJsonObject {
                        put("path", made.file.path)
                        put("sheets", made.sheets)
                        put("empty", made.empty)
                        put("scale", plan.leaves.first().sheet.scale)
                        putJsonArray("without") { made.without.forEach { add(it) } }
                        put("withheld", made.withheld)
                    },
                )
            } catch (e: Unprinted) {
                ActionResult.Failed(e.code, "the map could not be printed: ${e.code}" + if (e.count > 0) " (${e.count})" else "")
            }
        }
    }

    private fun JsonObject.word(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun action(id: String, name: String, about: String, risk: Risk, params: String, example: String, body: suspend (Caller, JsonObject) -> ActionResult): Action = object : Action {
        override val spec = ActionSpec(id, name, about, Json.parseToJsonElement(params).jsonObject, risk, Stability.PREVIEW, examples = listOf(Json.parseToJsonElement(example).jsonObject))
        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(caller, params)
    }

    companion object {
        const val PRINT = "map.print"
        const val LIST = "map.layout.list"
        const val SAVE = "map.layout.save"
        const val REMOVE = "map.layout.remove"

        const val TOO_WIDE = "too_wide"
        const val TOO_MANY = "too_many"
        const val NO_SCALE = "no_scale"
        const val NO_FEATURES = "no_features"
        const val OUTSIDE = "outside"
        const val BAD_CRS = "bad_crs"
        const val EMPTY = "nothing_to_print"
        const val WITHHELD = "all_withheld"
        const val NOT_WRITTEN = "not_written"
        const val NO_TEMPLATE = "no_template"

        /** The corners of a view (west, south, east, north), as [PrintPlace] has them. */
        fun cornersOf(view: List<Double>): List<Pair<Double, Double>> = view.let { (w, s, e, n) -> listOf(w to s, e to s, e to n, w to n) }

        // What PrintLayout reads.
        private val LAYOUT = """"size": {"enum": ["A4", "A3"]}, "landscape": {"type": "boolean"}, "scale": {"type": "integer", "minimum": 10, "maximum": 2500000}, "srs": {"type": "string"},
                "rasters": {"type": "boolean"}, "block": {"type": "boolean"}, "number": {"type": "string", "maxLength": 100}, "unit": {"type": "string", "maxLength": 100}, "author": {"type": "string", "maxLength": 100},
                "checker": {"type": "string", "maxLength": 100}, "locator": {"enum": ["none", "top_left", "top_right", "bottom_left", "bottom_right"]}, "split": {"enum": ["one", "grid", "features"]},
                "layer": {"type": "string"}, "format": {"enum": ["pdf", "png"]}, "dots": {"type": "integer", "minimum": 72, "maximum": 600}"""
    }
}
