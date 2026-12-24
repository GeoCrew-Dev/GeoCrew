package org.geocrew.storage

import java.io.File
import java.util.concurrent.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Aside
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.Beijing54
import org.geocrew.core.project.Datums
import org.geocrew.core.project.LongWork
import org.geocrew.core.project.Shapes

/**
 * Rasters under the open project's layers (GeoTIFF and the like, ADR 0006):
 * add one by its path, show or hide it and set its opacity, take it out. A
 * file is probed in a process of its own before it is added ([probe], ADR
 * 0003), and refused unless it is a raster that knows where it is. The AI,
 * plugins and MCP only add files in the GeoCrew folder ([geocrew], ADR 0011).
 * Making a big raster's pyramid ([Pyramids]) takes minutes: the registry's
 * lock is let go meanwhile ([aside]), and it can be stopped ([LongWork]).
 * Each action gives the project as project.current describes it.
 */
class RasterActions(
    private val workspace: Workspace,
    private val geocrew: File,
    private val aside: Aside = Aside.DIRECT,
    private val freeSpace: (File) -> Long = { it.usableSpace },
    private val probe: suspend (File) -> JsonObject,
) {
    val actions: List<Action> = listOf(
        RasterAction(
            ADD, "Add raster",
            "Adds the raster file at [path] (GeoTIFF, JPEG 2000, MBTiles and others GDAL reads) under the open project's layers, " +
                "as [name] or else the file's own name; the file stays where it is. Refused unless it is a raster with a CRS",
            Risk.EDIT, ADD_PARAMS, """{"path": "/storage/emulated/0/Download/影像.tif"}""",
        ) { caller, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val path = p.text("path")?.takeIf { it.isNotBlank() } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "no path given")
            val file = File(path).canonicalFile
            if (caller != Caller.USER && !within(file, geocrew.canonicalFile)) {
                return@RasterAction ActionResult.Failed(OUTSIDE, "${file.path} is outside ${geocrew.path}")
            }
            if (!file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${file.path} is not there")
            val info = try {
                probe(file)
            } catch (e: Exception) {
                return@RasterAction ActionResult.Failed(UNREADABLE, e.message ?: "the file cannot be read")
            }
            refusal(info, file)?.let { return@RasterAction it }
            project.addRaster(file, withVersion(info, file), p.text("name"))
            val crs = ((info["crs"] as? JsonObject)?.get("name") as? JsonPrimitive)?.contentOrNull
            // On Beijing 1954 and wholly in a place it is known in, it lies well.
            val corners = (info["extent"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 4 }?.let { (west, south, east, north) -> listOf(Shapes.Xy(west, south), Shapes.Xy(east, south), Shapes.Xy(east, north), Shapes.Xy(west, north)) }
            val known = Beijing54.on(crs) && corners?.let { Beijing54.lie(it) }?.metres != null
            val rough = Datums.rough(crs) != null && !known
            ActionResult.Done(if (rough) JsonObject(workspace.about() + (ROUGH to JsonPrimitive(1))) else workspace.about())
        },
        RasterAction(
            REFRESH, "Read raster again",
            "Probes raster [name]'s file again, as when a file of the same name took its place, and keeps what it now is, with the " +
                "lowest and highest value of a single band read from its pixels (not from GDAL's side file, which stays as it is); " +
                "refused, keeping what was known, when the file is gone or no longer a raster with a CRS",
            Risk.EDIT, NAME_PARAMS, """{"name": "影像"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            val raster = project.rasters.firstOrNull { it.name == name } ?: return@RasterAction ActionResult.Failed(NOT_FOUND, "there is no raster $name")
            val file = raster.file
            if (!file.exists()) return@RasterAction ActionResult.Failed(NOT_FOUND, "${file.path} is not there")
            // The pyramid the app made of the file that was here before shows that one: it goes before the file is read, and one
            // from elsewhere stays.
            val before = raster.info
            val another = before.text(FILE_VERSION).let { it != null && it != fileVersion(file) }
            if (another) Pyramids.forget(before, file)
            val info = try {
                probe(file)
            } catch (e: Exception) {
                return@RasterAction ActionResult.Failed(UNREADABLE, e.message ?: "the file cannot be read")
            }
            refusal(info, file)?.let { return@RasterAction it }
            val pyramid = if (another) JsonObject(emptyMap()) else JsonObject(before.filterKeys { it == Pyramids.MADE })
            project.setRasterInfo(name, JsonObject(withRange(withVersion(info, file), file) + pyramid))
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            PYRAMID, "Make a raster's pyramid",
            "Makes smaller copies of raster [name] (GDAL overviews), so the map is quick to draw a big one zoomed out: a file of its own beside " +
                "the raster, named after it with .ovr; the raster's file is only read. Takes minutes for a big one. Does nothing when there is one already",
            Risk.EDIT, NAME_PARAMS, """{"name": "影像"}""",
        ) { caller, p -> pyramid(caller, p.text("name").orEmpty()) },
        RasterAction(
            DISPLAY, "Raster display",
            "Shows or hides raster [name] of the open project, sets its opacity (0 to 1) and, for a single band such as a DEM, how it is " +
                "drawn (render: default, hillshade, relief) and where a hillshade is lit from (light: all directions, or n, ne … nw) and the colours a relief runs through " +
                "(ramp: terrain, blue_red, earth) and the heights it is broken into bands at (breaks: rising, at most 12; [] for a smooth run of colours) and whether a relief is shaded too, lit as light says (shade); " +
                "saved at once, not undone",
            Risk.EDIT, DISPLAY_PARAMS, """{"name": "影像", "opacity": 0.6}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            val name = p.text("name").orEmpty()
            project.setDisplay(
                raster = name,
                visible = (p["visible"] as? JsonPrimitive)?.booleanOrNull,
                opacity = (p["opacity"] as? JsonPrimitive)?.doubleOrNull,
            )
            val breaks = (p["breaks"] as? JsonArray)?.map { it.jsonPrimitive.double }
            val shade = (p["shade"] as? JsonPrimitive)?.booleanOrNull
            if (p.text("render") != null || p.text("light") != null || p.text("ramp") != null || breaks != null || shade != null) {
                project.setRasterLook(name, render = p.text("render"), light = p.text("light"), ramp = p.text("ramp"), breaks = breaks, shade = shade)
            }
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            MOVE, "Move raster", "Moves raster [name] of the open project to place [to] among the rasters, 0 on top (drawn over the others); " +
                "the others keep their order. Saved at once, not undone",
            Risk.EDIT, MOVE_PARAMS, """{"name": "影像", "to": 0}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            project.moveRaster(p.text("name").orEmpty(), (p["to"] as? JsonPrimitive)?.intOrNull ?: -1)
            ActionResult.Done(workspace.about())
        },
        RasterAction(
            REMOVE, "Remove raster", "Takes raster [name] out of the open project; its file stays where it is",
            Risk.EDIT, NAME_PARAMS, """{"name": "影像"}""",
        ) { _, p ->
            val project = workspace.current ?: return@RasterAction ActionResult.Failed(NO_PROJECT, "no project is open")
            project.removeRaster(p.text("name").orEmpty())
            ActionResult.Done(workspace.about())
        },
    )

    private fun pyramid(caller: Caller, name: String): ActionResult {
        val project = workspace.current ?: return ActionResult.Failed(NO_PROJECT, "no project is open")
        val raster = project.rasters.firstOrNull { it.name == name } ?: return ActionResult.Failed(NOT_FOUND, "there is no raster $name")
        val file = raster.file.canonicalFile
        if (caller != Caller.USER && !within(file, geocrew.canonicalFile)) return ActionResult.Failed(OUTSIDE, "${file.path} is outside ${geocrew.path}")
        if (!file.exists()) return ActionResult.Failed(NOT_FOUND, "${file.path} is not there")
        val pyramid = Pyramids.fileOf(file)
        if (pyramid.exists()) return ActionResult.Done(workspace.about())
        val folder = file.parentFile
        if (folder == null || !folder.canWrite()) return ActionResult.Failed(NO_WRITING, "${file.parent} cannot be written to")
        if (freeSpace(folder) < Pyramids.bytes(raster.info) + SPARE) return ActionResult.Failed(NO_SPACE, "too little space for ${pyramid.path}")
        val version = fileVersion(file)
        val palette = (raster.info["palette"] as? JsonPrimitive)?.booleanOrNull == true
        val part = try {
            aside.aside { Pyramids.make(file, palette) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ActionResult.Failed(NOT_MADE, e.message ?: "GDAL could not")
        } ?: return ActionResult.Failed(MAKING, "it is being made already")
        try {
            // Meanwhile the file may have been changed or taken away, and a pyramid made by another app.
            if (fileVersion(file) != version) return ActionResult.Failed(NOT_MADE, "${file.name} changed meanwhile")
            LongWork.last()
            if (!pyramid.exists() && !part.renameTo(pyramid)) return ActionResult.Failed(NOT_MADE, "${pyramid.path} could not be made")
        } finally {
            part.delete()
        }
        // The project may have been closed meanwhile, or the raster taken out or read again: the pyramid is whole all the same.
        val now = workspace.current?.takeIf { it === project }?.rasters?.firstOrNull { it.id == raster.id }
        if (now != null) project.setRasterInfo(now.name, JsonObject(now.info + (Pyramids.MADE to JsonPrimitive(fileVersion(pyramid)))))
        return ActionResult.Done(workspace.about())
    }

    // Why the probe's [info] of [file] is no raster to show, or null when it is one.
    private fun refusal(info: JsonObject, file: File): ActionResult.Failed? = when {
        (info["kind"] as? JsonPrimitive)?.contentOrNull != "raster" -> ActionResult.Failed(NOT_RASTER, "${file.name} is not a raster")
        // Without a CRS and an extent there is no knowing where on the map it goes.
        info["crs"] !is JsonObject || (info["extent"] as? JsonArray)?.size != 4 -> ActionResult.Failed(NO_CRS, "${file.name} does not say where it is")
        else -> null
    }

    // What the probe said, with the version of the file it read, so that a file put in its place is seen.
    private fun withVersion(info: JsonObject, file: File) = JsonObject(info + (FILE_VERSION to JsonPrimitive(fileVersion(file))))

    // The probe's [info] with the lowest and highest value of [file]'s one band, read from its pixels: GDAL's side file
    // (.aux.xml) may still give those of a file that was here before. Left as it was when there is no telling.
    private fun withRange(info: JsonObject, file: File): JsonObject {
        if ((info["bands"] as? JsonArray)?.size != 1) return info
        val range = runCatching { rangeOf(file) }.getOrNull() ?: return info
        return JsonObject(info + (RANGE to JsonArray(listOf(JsonPrimitive(range.first), JsonPrimitive(range.second)))))
    }

    private fun within(file: File, folder: File) = file == folder || file.path.startsWith(folder.path.trimEnd(File.separatorChar) + File.separator)

    private class RasterAction(
        id: String,
        name: String,
        description: String,
        risk: Risk,
        params: JsonObject,
        example: String,
        private val body: suspend (Caller, JsonObject) -> ActionResult,
    ) : Action {
        override val spec = ActionSpec(id, name, description, params, risk, Stability.PREVIEW, examples = listOf(schema(example)))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = body(caller, params)
    }

    companion object {
        /** In the result of [ADD], 1 when the raster is on a datum PROJ takes onto the map only by estimate ([Datums.rough]). */
        const val ROUGH = "rough_raster"
        const val ADD = "raster.add"
        const val DISPLAY = "raster.display"
        const val REMOVE = "raster.remove"
        const val REFRESH = "raster.refresh"
        const val MOVE = "raster.move"
        const val PYRAMID = "raster.pyramid"

        /** The key in a raster's info of the version of the file the probe read ([fileVersion]). */
        const val FILE_VERSION = "file_version"

        /** The key in a raster's info of its one band's lowest and highest value, as stored in the file, read by [REFRESH]. */
        const val RANGE = "range"

        /**
         * The lowest and highest value [file]'s first band holds, as stored
         * (before any scale and offset), counted from its pixels with no
         * data passed over; GDAL's side file is neither read for them nor
         * written. Null when it holds none.
         */
        fun rangeOf(file: File): Pair<Double, Double>? {
            val read = Json.parseToJsonElement(org.geocrew.nativelib.GeoCrewNative.run(arrayOf("raster", "info", "--format", "json", "--mm", file.path))).jsonObject
            val band = (read["bands"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
            fun number(key: String) = (band[key] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull?.takeIf(Double::isFinite)
            val min = number("computedMin") ?: return null
            val max = number("computedMax") ?: return null
            return if (min <= max) min to max else null
        }

        /** Failure codes: no project open, a file outside the GeoCrew folder (for the AI), and what is wrong with the file. */
        const val NO_PROJECT = "no_project"
        const val OUTSIDE = "outside"
        const val NOT_FOUND = "not_found"
        const val UNREADABLE = "unreadable"
        const val NOT_RASTER = "not_raster"
        const val NO_CRS = "no_crs"

        /**
         * Failure codes of [PYRAMID]: its folder takes no files, too little
         * space, GDAL could not (or the file changed), being made already.
         */
        const val NO_WRITING = "raster_no_writing"
        const val NO_SPACE = "raster_no_space"
        const val NOT_MADE = "raster_not_made"
        const val MAKING = "raster_making"

        // What is to stay free on the phone.
        private const val SPARE = 100_000_000L

        private fun schema(s: String) = Json.parseToJsonElement(s).jsonObject

        private val ADD_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["path"], "properties": {"path": {"type": "string"}, "name": {"type": "string"}}}""",
        )
        private val DISPLAY_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"],
                "properties": {"name": {"type": "string"}, "visible": {"type": "boolean"}, "opacity": {"type": "number"},
                "render": {"enum": ["default", "hillshade", "relief"]},
                "light": {"enum": ["all", "n", "ne", "e", "se", "s", "sw", "w", "nw"]},
                "ramp": {"enum": ["terrain", "blue_red", "earth"]},
                "breaks": {"type": "array", "items": {"type": "number"}},
                "shade": {"type": "boolean"}}}""",
        )
        private val MOVE_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name", "to"],
                "properties": {"name": {"type": "string"}, "to": {"type": "integer"}}}""",
        )
        private val NAME_PARAMS = schema(
            """{"type": "object", "additionalProperties": false, "required": ["name"], "properties": {"name": {"type": "string"}}}""",
        )
    }
}

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** The version of [file]: its size and when it last changed. Another version means another file in its place. */
fun fileVersion(file: File): String = "${file.length().toString(36)}-${file.lastModified().toString(36)}"
