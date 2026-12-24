package org.geocrew.storage

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.geocrew.core.action.Action
import org.geocrew.core.action.ActionResult
import org.geocrew.core.action.ActionSpec
import org.geocrew.core.action.Caller
import org.geocrew.core.action.Risk
import org.geocrew.core.action.Stability
import org.geocrew.core.project.Attitudes
import org.geocrew.core.project.ProjectFormat
import org.geocrew.core.project.LayerColors
import org.geocrew.core.style.FittedStyle
import org.geocrew.core.style.LayerStyle
import org.geocrew.core.style.StyleFile
import org.geocrew.core.style.StyleLoss
import org.geocrew.core.style.colorOf
import org.geocrew.core.style.fittedTo
import org.geocrew.core.style.styleOf

/**
 * A layer's style on other layers (ADR 0006): copied to some of the open
 * project ([COPY]), or kept in a file in the export folder ([SAVE]) that any
 * project on any phone can take ([USE]; [FILES] lists those kept here). A
 * layer without a field the style goes by gets the rest of it, and what was
 * left out is said.
 */
class StyleActions(private val workspace: Workspace, private val folder: File) {
    val actions: List<Action> = listOf(
        action(
            COPY, "Copy style",
            "Draws the layers in to (of the open project) as layer is drawn, their own styles gone. A layer without a field the style goes by gets the rest of it: " +
                "lost says for each what was left out: field (coloured by field name, which it lacks), not_numbers (ranges of name, which holds words there), rules (count conditions it cannot use), label (the field name that labels), " +
                "label_words (an expression it cannot use). Saved in the project at once, not undone",
            Risk.EDIT, """{"type": "object", "additionalProperties": false, "required": ["layer", "to"], "properties": {"layer": {"type": "string"}, "to": {"type": "array", "items": {"type": "string"}, "minItems": 1}}}""",
            """{"layer": "断层", "to": ["次级断层"]}""",
        ) { project, p ->
            val from = p.layer()
            val to = p.getValue("to").jsonArray.map { it.jsonPrimitive.content }.distinct() - from
            (to + from).firstOrNull { n -> project.layers.none { it.name == n } }?.let { return@action ActionResult.Failed(AnalysisActions.NO_LAYER, "there is no layer $it") }
            val style = drawn(project, from)
            // Each fitted before any is changed.
            put(project, to.map { it to fitted(project, it, style) })
        },
        action(
            SAVE, "Save style to a file",
            "Writes how a layer of the open project is drawn to a new file in the export folder, named after the layer in the language given: $USE puts it on a layer, here or on another phone",
            Risk.SEND, """{"type": "object", "additionalProperties": false, "required": ["layer"], "properties": {"layer": {"type": "string"}, "language": {"type": "string", "enum": ["zh", "en"]}}}""",
            """{"layer": "断层", "language": "zh"}""",
        ) { project, p ->
            // A class's values and a rule's conditions are out of the team's data: they stay where it stays (ADR 0018).
            if (!workspace.exportable(project.name)) return@action ActionResult.Failed(Workspace.ONLINE_PROJECT, "this team's data does not leave the app")
            val layer = p.layer()
            val found = project.layers.firstOrNull { it.name == layer } ?: return@action ActionResult.Failed(AnalysisActions.NO_LAYER, "there is no layer $layer")
            folder.mkdirs()
            val name = layer.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().trimStart('.').take(60).ifEmpty { "_" } + if (p.text("language") == "en") " style" else " 样式"
            val file = generateSequence(1) { it + 1 }.map { File(folder, if (it == 1) "$name$ENDING" else "$name ($it)$ENDING") }.first { !it.exists() }
            // Whole or not at all: written beside it first.
            val part = File(folder, ".${file.name}.part")
            try {
                part.writeText(StyleFile(layer, found.geometry, drawn(project, layer)).text())
                check(part.renameTo(file)) { "cannot write $file" }
            } finally {
                part.delete()
            }
            ActionResult.Done(buildJsonObject { put("path", file.path) })
        },
        action(
            USE, "Use a style from a file",
            "Draws a layer of the open project as the file at path says, one $SAVE wrote; its own style is gone. What the layer cannot take is left out and said in lost, as $COPY does. " +
                "Fails with not_style for a file that holds none, newer_style for one of a newer version. Saved in the project at once, not undone",
            Risk.EDIT, """{"type": "object", "additionalProperties": false, "required": ["layer", "path"], "properties": {"layer": {"type": "string"}, "path": {"type": "string"}}}""",
            """{"layer": "断层", "path": "/storage/emulated/0/GeoCrew/导出/断层 样式.json"}""",
        ) { project, p ->
            val layer = p.layer()
            if (project.layers.none { it.name == layer }) return@action ActionResult.Failed(AnalysisActions.NO_LAYER, "there is no layer $layer")
            val file = File(p.text("path")!!)
            if (!file.isFile) return@action ActionResult.Failed(NO_FILE, "there is no file $file")
            val read = try {
                read(file)
            } catch (e: StyleFile.Unreadable) {
                return@action ActionResult.Failed(if (e.problem == StyleFile.Problem.NEWER) NEWER else NOT_STYLE, e.message ?: "no style")
            }
            put(project, listOf(layer to fitted(project, layer, read.style)))
        },
        action(
            FILES, "Style files", "The styles kept in files in the export folder, the newest first: each one's path, and the layer it is of with what that holds (geometry)",
            Risk.VIEW, """{"type": "object", "additionalProperties": false, "properties": {}}""", "{}",
        ) { _, _ ->
            ActionResult.Done(
                buildJsonObject {
                    putJsonArray("files") {
                        val files = folder.listFiles { f -> f.isFile && !f.name.startsWith(".") && f.name.endsWith(ENDING, ignoreCase = true) }.orEmpty().sortedByDescending { it.lastModified() }
                        for (file in files.take(MOST_FILES)) {
                            val style = runCatching { read(file) }.getOrNull() ?: continue
                            addJsonObject {
                                put("path", file.path)
                                put("layer", style.layer)
                                style.geometry?.let { put("geometry", it) }
                            }
                        }
                    }
                },
            )
        },
    )

    private fun action(id: String, title: String, says: String, risk: Risk, params: String, example: String, does: suspend (Project, JsonObject) -> ActionResult): Action = object : Action {
        override val spec = ActionSpec(id, title, says, json(params), risk, Stability.PREVIEW, examples = listOf(json(example)))

        override suspend fun run(caller: Caller, params: JsonObject): ActionResult = does(workspace.current ?: return ActionResult.Failed("no_project", "no project is open"), params)
    }

    private fun read(file: File): StyleFile {
        if (file.length() > StyleFile.MOST_BYTES) throw StyleFile.Unreadable(StyleFile.Problem.NOT_STYLE)
        return StyleFile.of(file.readText())
    }

    // How [layer] is drawn: its own style, or the colour it has by its place when nobody chose one.
    private fun drawn(project: Project, layer: String): LayerStyle {
        val l = project.layers.single { it.name == layer }
        val usual = colorOf(LayerColors.of(l.made))!!
        return styleOf(JsonObject(mapOf("style" to (project.styles[l.id] ?: JsonNull))), usual)
    }

    private fun fitted(project: Project, layer: String, style: LayerStyle) = project.layerInfoFields(layer).let { fields ->
        style.fittedTo(fields.toMap(), attitudes = project.layers.single { it.name == layer }.geometry.orEmpty().contains("POINT") && Attitudes.of(fields) != null) { condition ->
            try {
                LayerFilters.checkRule(project, layer, condition)
                true
            } catch (_: BadCondition) {
                false
            }
        }.let { fit -> if (strange(project, layer, fit.style, fields.toMap())) FittedStyle(fit.style, fit.lost + StyleLoss(StyleLoss.Kind.VALUES, fit.style.field)) else fit }
    }

    // Whether [layer] has words in the field [style] goes by, and none of them is one the style has a colour for.
    private fun strange(project: Project, layer: String, style: LayerStyle, fields: Map<String, String?>): Boolean {
        val by = style.field?.takeIf { style.ranges == null && style.classes.isNotEmpty() && fields[it] == "string" } ?: return false
        val column = ProjectFormat.identifier(by)
        val from = "SELECT 1 AS one FROM ${ProjectFormat.identifier(layer)} WHERE $column"
        val known = style.classes.joinToString { ProjectFormat.quote(it.value) }
        return project.data { ds -> rows(ds, "$from <> '' LIMIT 1").isNotEmpty() && rows(ds, "$from IN ($known) LIMIT 1").isEmpty() }
    }

    private fun put(project: Project, styles: List<Pair<String, FittedStyle>>): ActionResult {
        for ((layer, fitted) in styles) workspace.style(project, layer, fitted.style.json())
        return ActionResult.Done(
            buildJsonObject {
                putJsonArray("layers") {
                    for ((layer, fitted) in styles) addJsonObject {
                        put("layer", layer)
                        putJsonArray("lost") { fitted.lost.forEach { l -> addJsonObject { put("what", what(l)); l.name?.let { put("name", it) }; if (l.count > 0) put("count", l.count) } } }
                    }
                }
            },
        )
    }

    companion object {
        const val COPY = "layer.style.copy"
        const val SAVE = "layer.style.save"
        const val USE = "layer.style.use"
        const val FILES = "style.files"

        /** Failure codes: the file holds no style; it is of a newer version of the app; it is not there. */
        const val NOT_STYLE = "not_style"
        const val NEWER = "newer_style"
        const val NO_FILE = "no_file"

        private const val ENDING = ".json"

        // No more are read for the list: each is opened to see whether it is a style.
        private const val MOST_FILES = 200

        private fun what(l: StyleLoss) = l.kind.name.lowercase()

        private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

        private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

        private fun JsonObject.layer() = getValue("layer").jsonPrimitive.content
    }
}
